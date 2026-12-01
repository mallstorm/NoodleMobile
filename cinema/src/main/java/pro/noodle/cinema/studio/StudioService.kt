package pro.noodle.cinema.studio

import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import pro.noodle.cinema.adapters.contract.*
import pro.noodle.cinema.adapters.runtime.*
import pro.noodle.cinema.core.net.*
import okhttp3.OkHttpClient

data class StudioTest(val ok: Boolean, val status: String, val lines: List<String>)
data class StudioResult(val json: String, val test: StudioTest?, val notes: List<String>, val attempts: Int, val model: String? = null)

/**
 * Cinema Studio: URL + task → local analysis (robots.txt-compliant) → SNP v1 draft → optional AI refinement → live test → repair loop.
 * Nothing is installed here: [save] is called only after the user's explicit confirmation and always stores the adapter DISABLED.
 */
class StudioService(
    private val client: OkHttpClient, private val ai: StudioAiRouter, private val registry: AdapterRegistry,
    private val isOnline: () -> Boolean = { true },
) {
    companion object {
        const val MAX_AI_ATTEMPTS = 3
        private const val SYSTEM = """You generate a declarative adapter ("SNP v1") for a video catalog website for the Android app Noodle Mobile Pro.
Return ONE JSON object and nothing else. Schema:
{"schema":"noodle.snp/1","id":"user.<site-with-dashes>","name":"...","version":"1.0.0","contractVersion":"1.0","homepage":"https://host/",
 "domains":["registrable-domain.tld"],"imageDomains":["cdn-domain.tld"],"languages":["ru"],"kinds":["MOVIE","SERIES"],"minIntervalMs":1500,
 "list":{"url":"https://host/path/page/{page}/","item":"CSS","link":"CSS (anchor inside item)","title":"CSS","poster":"CSS img","yearRegex":"((?:19|20)\\d\\d)","next":"CSS of next-page link"},
 "search":{"url":"https://host/?s={q}", ...same selector keys...},
 "detail":{"description":"CSS"},
 "stream":{"regex":"(https://...\\.(?:m3u8|mpd|mp4)[^\"'\\s<>\\\\]*)","downloadable":false}}
Rules: only https; only CSS selectors (jsoup syntax) and regex, NO scripts/code; every url host must be inside "domains"; "{page}" and "{q}" are the only placeholders;
omit sections you cannot support from the evidence (never invent selectors); never target login/paywall/captcha/DRM-protected content; "stream" only if a direct public m3u8/mpd/mp4 URL is visible in the page markup, and "downloadable" must stay false unless the site explicitly allows downloads."""
    }

    private fun polite(domains: Set<String>): HttpFetcher = RobotsAwareFetcher(
        OkHttpFetcher(client, HostPolicy(domains), NetworkLimits(minIntervalMs = 1200, maxParallel = 1, timeoutSec = 30, maxBodyBytes = 3_000_000), isOnline = isOnline), registry.robots)

    private fun hostOf(url: String) = java.net.URI(url).host?.lowercase() ?: error("Некорректный URL")

    /** Local analysis. Throws with a readable message when the URL is not https or robots.txt forbids access. */
    suspend fun analyze(url: String, name: String?): Pair<SiteAnalysis, JSONObject> {
        val u = url.trim()
        require(u.startsWith("https://")) { "Нужен адрес https://…" }
        val host = hostOf(u); val base = SiteAnalyzer.baseDomain(host)
        val f = polite(setOf(base))
        val page = try { f.get(u) } catch (e: AdapterException) { error(e.error.message) }
        var a = SiteAnalyzer.analyze(page.body, page.url)
        var detail: DetailInfo? = null
        a.samples.firstOrNull()?.href?.let { first ->
            try { val d = f.get(first); detail = SiteAnalyzer.analyzeDetail(d.body, d.url) } catch (e: CancellationException) { throw e } catch (e: Exception) { a = a.copy(notes = a.notes + "Карточка не загружена: ${e.message}") }
        }
        a = a.copy(notes = a.notes + (detail?.notes ?: emptyList()))
        return a to SiteAnalyzer.draft(a, detail, name)
    }

    /** Live test of a package through the real DeclarativeAdapter (browse → search → details → playback). */
    suspend fun test(json: String): StudioTest {
        val spec = try { SnpImporter.parse(json.toByteArray(), null, registry.builtInIds) } catch (e: SnpException) { return StudioTest(false, "invalid", listOf("Пакет не прошёл проверку: ${e.message}")) }
        val ad = DeclarativeAdapter(spec, polite(spec.manifest.domains))
        val lines = ArrayList<String>(); var ok = true; var degraded = false
        val list = spec.list?.let { ad.browse(CatalogRequest(page = 1)) }
        var first: SourceItem? = null
        when (list) {
            is AdapterResult.Success -> { first = list.value.items.firstOrNull(); if (first == null) { ok = false; lines += "list: 0 карточек — селекторы не совпали" } else lines += "list: ${list.value.items.size} карточек, пример «${first.title}»" }
            is AdapterResult.Failure -> { ok = false; lines += "list: ${list.error.message}" }
            else -> {}
        }
        if (spec.search != null) {
            val q = first?.title?.split(' ')?.firstOrNull { it.length >= 3 } ?: "a"
            when (val r = ad.search(SearchRequest(q))) {
                is AdapterResult.Success -> if (r.value.items.isEmpty()) { degraded = true; lines += "search «$q»: 0 результатов" } else lines += "search «$q»: ${r.value.items.size} результатов"
                is AdapterResult.Failure -> { degraded = true; lines += "search: ${r.error.message}" }
                else -> {}
            }
        }
        if (first != null && Capability.DETAILS in spec.manifest.capabilities) {
            when (val r = ad.getDetails(first.contentId)) {
                is AdapterResult.Success -> lines += "detail: описание " + (if (r.value.description.isNullOrBlank()) "не найдено" else "найдено").also { if (r.value.description.isNullOrBlank()) degraded = true }
                is AdapterResult.Failure -> { degraded = true; lines += "detail: ${r.error.message}" }
                else -> {}
            }
        }
        if (first != null) when (val r = ad.getPlaybackOptions(PlaybackRequest(first.contentId))) {
            is AdapterResult.Success -> { val d = r.value.options.count { it is PlaybackOption.Direct }; lines += "playback: прямых потоков $d, внешних ${r.value.options.size - d}"; if (spec.stream != null && d == 0) { degraded = true; lines += "stream: regex не нашёл поток на тестовой карточке" } }
            is AdapterResult.Failure -> { degraded = true; lines += "playback: ${r.error.message}" }
            else -> {}
        }
        return StudioTest(ok, if (!ok) "broken" else if (degraded) "degraded" else "healthy", lines)
    }

    private fun userPrompt(url: String, task: String, a: SiteAnalysis, draft: String, prev: StudioTest?, prevJson: String?): String = buildString {
        appendLine("Site: $url"); appendLine("Task: ${task.ifBlank { "каталог, поиск, карточка, поток" }}")
        appendLine("Engine: ${a.generator.ifBlank { "unknown" }}; language: ${a.language}; detected cards: ${a.itemCount}; notes: ${a.notes.joinToString(" | ")}")
        appendLine("Sample cards (outerHTML):"); a.cardHtml.forEach { appendLine(it) }
        a.searchFormHtml?.let { appendLine("Search form:"); appendLine(it) }
        appendLine("Local draft:"); appendLine(draft)
        if (prev != null) { appendLine("The previous attempt failed the live test:"); appendLine(prev.lines.joinToString("\n")); appendLine("Previous JSON:"); appendLine(prevJson) ; appendLine("Fix only what the evidence supports.") }
    }

    suspend fun generate(url: String, task: String, name: String?, provider: StudioAiProvider, model: String, progress: (String) -> Unit): StudioResult {
        progress("Анализ сайта (robots.txt, карточки, поиск, пагинация)…")
        val (analysis, draftObj) = analyze(url, name)
        var json = draftObj.toString(2)
        progress("Live-тест локального черновика…")
        var test = test(json); var attempts = 0; var usedModel: String? = null
        if (provider != StudioAiProvider.LOCAL) {
            var prev: StudioTest? = null; var prevJson: String? = null
            while (attempts < MAX_AI_ATTEMPTS && (attempts == 0 || test.status != "healthy")) {
                attempts++; progress("AI-попытка $attempts из $MAX_AI_ATTEMPTS…")
                try {
                    val reply = ai.complete(provider, model, SYSTEM, userPrompt(url, task, analysis, draftObj.toString(), prev, prevJson))
                    usedModel = reply.model
                    val candidate = JSONObject(reply.json).toString(2)
                    val t = test(candidate)
                    if (t.ok && (t.status == "healthy" || !test.ok || test.status != "healthy" && rank(t) >= rank(test)) ) { json = candidate; test = t }
                    prev = t; prevJson = candidate
                } catch (e: CancellationException) { throw e } catch (e: Exception) { prev = StudioTest(false, "ai_error", listOf("AI: ${e.message}")); if (attempts >= MAX_AI_ATTEMPTS) break }
            }
        }
        return StudioResult(json, test, analysis.notes, attempts, usedModel)
    }

    private fun rank(t: StudioTest) = when (t.status) { "healthy" -> 2; "degraded" -> 1; else -> 0 }

    /** Installs the package DISABLED. Only called after the user pressed the save button. */
    suspend fun save(json: String): CinemaAdapterManifest {
        val m = registry.importSnp(json.toByteArray())
        registry.setEnabled(m.id, false)
        return m
    }

    /** Automatic repair of a custom adapter (used by the breakage monitor). Returns true if a healthier package was installed. */
    suspend fun repair(adapterId: String, provider: StudioAiProvider, model: String): Boolean {
        if (provider == StudioAiProvider.LOCAL) return false
        val ad = registry.get(adapterId) ?: return false
        val raw = registry.rawPackage(adapterId) ?: return false
        val (analysis, draftObj) = try { analyze(ad.manifest.homepage, ad.manifest.name) } catch (e: CancellationException) { throw e } catch (e: Exception) { return false }
        val before = test(raw)
        if (before.status == "healthy") return false
        repeat(MAX_AI_ATTEMPTS) { i ->
            val reply = try { ai.complete(provider, model, SYSTEM, userPrompt(ad.manifest.homepage, "Исправь адаптер ${ad.manifest.name}: сайт изменил вёрстку", analysis, draftObj.toString(), before, raw)) } catch (e: CancellationException) { throw e } catch (e: Exception) { return false }
            val cand = try { JSONObject(reply.json).put("id", ad.manifest.id).put("version", bump(ad.manifest.version)).toString(2) } catch (e: Exception) { return@repeat }
            val t = test(cand)
            if (t.ok && rank(t) > rank(before)) { registry.importSnp(cand.toByteArray()); return true }
        }
        return false
    }

    private fun bump(v: String): String { val p = v.split('.').toMutableList(); p[p.lastIndex] = ((p.last().toIntOrNull() ?: 0) + 1).toString(); return p.joinToString(".") }
}
