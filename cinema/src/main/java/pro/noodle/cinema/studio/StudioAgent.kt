package pro.noodle.cinema.studio

import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import org.jsoup.Jsoup
import pro.noodle.cinema.core.net.AdapterException
import pro.noodle.cinema.core.net.HttpFetcher

/**
 * AI agent for the case when the local analysis did not produce a healthy adapter. The model cannot browse, so the app exposes READ-ONLY tools
 * (all robots.txt-compliant, https, same registrable domain as the target) and runs the loop itself:
 * model → one JSON action {"tool","args"} → app executes → observation goes back. The result is accepted only after the real live test.
 */
class StudioAgent(
    private val ai: StudioAiRouter,
    private val fetcherFor: (Set<String>) -> HttpFetcher,
    private val test: suspend (String) -> StudioCheckResult,
    private val system: String,
) {
    data class Out(val json: String?, val test: StudioCheckResult?, val steps: Int, val model: String?)

    companion object {
        const val MAX_STEPS = 14
        private const val PROTOCOL = """
You work in a loop. Every reply must be exactly ONE JSON object {"tool":"...","args":{...}} and nothing else. Tools (read-only):
 fetch  {"url"}               -> page title, local analysis (detected cards, selectors, search form, pagination) and cleaned HTML (scripts removed, truncated)
 select {"url","css"}         -> number of elements matched by a CSS selector and the first 3 outerHTML samples
 test   {"json":{...}}        -> run the app's live test (list → search → details → playback) on your SNP package
 finish {"json":{...}}        -> submit the final SNP package; it is accepted only if the live test passes
Only fetch public pages of the target site. Start from the local draft and its test, fix only what the evidence supports, test, then finish."""
    }

    private fun rank(t: StudioCheckResult) = when (t.status) { "healthy" -> 2; "degraded" -> 1; else -> 0 }

    private suspend fun obs(tool: String, args: JSONObject, base: String): String {
        val url = args.optString("url")
        if (tool == "fetch" || tool == "select") {
            if (!url.startsWith("https://") || SiteAnalyzer.baseDomain(runCatching { java.net.URI(url).host }.getOrNull() ?: "") != base) return "Отказ: разрешены только https-страницы сайта $base"
            val page = try { fetcherFor(setOf(base)).get(url) } catch (e: AdapterException) { return "Ошибка: ${e.error.message}" } catch (e: CancellationException) { throw e } catch (e: Exception) { return "Ошибка: ${e.message}" }
            return when (tool) {
                "fetch" -> {
                    val a = SiteAnalyzer.analyze(page.body, page.url)
                    val doc = Jsoup.parse(page.body, page.url); doc.select("script,style,svg,noscript,form,input").remove()
                    "title: ${a.title}\nengine: ${a.generator}\ncards: ${a.itemCount} item=${a.itemSelector} link=${a.linkSelector} title=${a.titleSelector} poster=${a.posterSelector}\nnext=${a.nextSelector} listUrl=${a.listUrlTemplate}\nsearch=${a.searchUrlTemplate}\nHTML:\n" + (doc.body()?.html() ?: "").take(6000)
                }
                "select" -> {
                    val css = args.optString("css"); val els = try { Jsoup.parse(page.body, page.url).apply { select("script,style,form,input").remove() }.select(css.take(180)) } catch (e: Exception) { return "Некорректный селектор: ${e.message}" }
                    "совпадений: ${els.size}\n" + els.take(3).joinToString("\n---\n") { it.outerHtml().take(700) }
                }
                else -> "Неизвестный инструмент"
            }
        }
        return ""
    }

    internal fun candidateOnSite(json: String, base: String): Boolean = runCatching {
        val spec = pro.noodle.cinema.adapters.runtime.SnpImporter.parse(json.toByteArray())
        spec.manifest.domains.all { it == base || it.endsWith(".$base") } &&
            spec.manifest.imageDomains.all { it == base || it.endsWith(".$base") }
    }.getOrDefault(false)

    private fun jsonArg(args: JSONObject): String? = when (val v = args.opt("json")) { is JSONObject -> v.toString(2); is String -> runCatching { JSONObject(v).toString(2) }.getOrNull(); else -> null }

    suspend fun run(provider: StudioAiProvider, model: String, url: String, task: String, a: SiteAnalysis, startJson: String, startTest: StudioCheckResult, onStep: (String) -> Unit): Out {
        val base = SiteAnalyzer.baseDomain(runCatching { java.net.URI(url).host }.getOrNull() ?: "")
        val msgs = ArrayList<Pair<String, String>>()
        msgs += "system" to (system + "\n" + PROTOCOL)
        msgs += "user" to buildString {
            appendLine("Site: $url"); appendLine("Task: ${task.ifBlank { "каталог, поиск, карточка, поток" }}")
            appendLine("Local analysis notes: ${a.notes.joinToString(" | ")}")
            appendLine("Local draft:"); appendLine(startJson); appendLine("Live test of the draft (${startTest.status}):"); appendLine(startTest.lines.joinToString("\n"))
        }
        var best: String? = null; var bestTest: StudioCheckResult? = null; var usedModel: String? = null; var steps = 0; var finishes = 0
        fun consider(j: String, t: StudioCheckResult) { if (bestTest == null || rank(t) > rank(bestTest!!) || (t.ok && !bestTest!!.ok)) { best = j; bestTest = t } }
        while (steps < MAX_STEPS) {
            steps++; onStep("Модель анализирует сайт: шаг $steps из $MAX_STEPS…")
            val reply = try { ai.chat(provider, model, if (msgs.size > 14) listOf(msgs[0], msgs[1]) + msgs.takeLast(12) else msgs, maxTokens = 4000) }
            catch (e: CancellationException) { throw e } catch (e: Exception) { if (steps >= 2 || best != null) break else throw e }
            usedModel = reply.model; msgs += "assistant" to reply.json
            val action = StudioAiRouter.extractJsonObject(reply.json)?.let { runCatching { JSONObject(it) }.getOrNull() }
            if (action == null) { msgs += "user" to "Ответьте одним JSON-объектом {\"tool\":...,\"args\":{...}}."; continue }
            val tool = action.optString("tool"); val args = action.optJSONObject("args") ?: JSONObject()
            val result = when (tool) {
                "test", "finish" -> {
                    val j = jsonArg(args)
                    if (j == null) "args.json должен быть JSON-объектом"
                    else {
                        val t = if (candidateOnSite(j, base)) test(j) else StudioCheckResult(false, "invalid", listOf("Пакет модели выходит за пределы исходного сайта"))
                        if (t.ok) consider(j, t)
                        if (tool == "finish") { finishes++; if (t.status == "healthy" || finishes >= 3) return Out(best, bestTest, steps, usedModel) }
                        "Live-тест (${t.status}):\n" + t.lines.joinToString("\n")
                    }
                }
                "fetch", "select" -> obs(tool, args, base)
                else -> "Неизвестный инструмент «$tool»"
            }
            msgs += "user" to "Результат $tool:\n${result.take(7000)}"
        }
        return Out(best, bestTest, steps, usedModel)
    }
}
