package pro.noodle.cinema.adapters.runtime

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import pro.noodle.cinema.adapters.contract.*
import pro.noodle.cinema.adapters.guarded
import pro.noodle.cinema.core.net.HttpFetcher
import java.net.URI
import java.security.MessageDigest

/**
 * Noodle Source Package (SNP) v1: a declarative JSON adapter for sites that permit automated access.
 * It contains NO code: only a manifest and CSS selectors. Compatibility: the importer accepts schema "noodle.snp/1"
 * and contractVersion with major "1"; unknown fields are ignored so newer minor packages stay importable.
 */
data class Selectors(val url: String, val item: String, val link: String, val title: String, val poster: String? = null, val year: String? = null, val next: String? = null)
data class SnpSpec(
    val manifest: CinemaAdapterManifest, val list: Selectors?, val search: Selectors?,
    val detailDescription: String?, val raw: String, val stream: StreamSpec? = null, val series: SeriesSpec? = null,
    val playerSelector: String? = null,
)

/** Direct stream discovery on the title page: first https URL matching [regex] (group 1 or whole match) inside the allowed domains. */
data class StreamSpec(val regex: String, val downloadable: Boolean = false)

class SnpException(message: String) : Exception(message)

object SnpImporter {
    const val SCHEMA = "noodle.snp/1"
    const val MAX_BYTES = 256 * 1024
    private val ID = Regex("^[a-z0-9]+(\\.[a-z0-9-]+){1,4}$")
    private val DOMAIN = Regex("^([a-z0-9-]+\\.)+[a-z]{2,}$")
    private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun parse(bytes: ByteArray, expectedSha256: String? = null, reservedIds: Set<String> = emptySet()): SnpSpec {
        if (bytes.size > MAX_BYTES) throw SnpException("Пакет больше ${MAX_BYTES / 1024} КБ")
        val hash = sha256(bytes)
        if (expectedSha256 != null && !expectedSha256.equals(hash, true)) throw SnpException("SHA-256 не совпадает")
        val text = bytes.toString(Charsets.UTF_8)
        val o = try { JSONObject(text) } catch (e: Exception) { throw SnpException("Некорректный JSON") }
        if (o.optString("schema") != SCHEMA) throw SnpException("Неподдерживаемая схема (нужна $SCHEMA)")
        val id = o.optString("id"); if (!ID.matches(id)) throw SnpException("Некорректный id")
        if (id in reservedIds) throw SnpException("id занят встроенным адаптером")
        val contract = o.optString("contractVersion", ""); if (contract.substringBefore('.') != CONTRACT_VERSION.substringBefore('.'))
            throw SnpException("Несовместимая версия контракта: $contract (нужна $CONTRACT_VERSION.x)")
        val name = o.optString("name").trim().ifEmpty { throw SnpException("Нет name") }
        val domains = strings(o.optJSONArray("domains")).map { it.lowercase() }.toSet()
        if (domains.isEmpty()) throw SnpException("Нужен хотя бы один домен")
        for (d in domains) if (!DOMAIN.matches(d) || IPV4.matches(d) || d == "localhost") throw SnpException("Недопустимый домен: $d")
        val images = strings(o.optJSONArray("imageDomains")).map { it.lowercase() }.toSet()
        for (d in images) if (!DOMAIN.matches(d) || IPV4.matches(d)) throw SnpException("Недопустимый домен изображений: $d")
        val homepage = o.optString("homepage"); requireHttps(homepage, domains)
        val kinds = strings(o.optJSONArray("kinds")).mapNotNull { runCatching { ContentKind.valueOf(it) }.getOrNull() }.toSet().ifEmpty { setOf(ContentKind.MOVIE, ContentKind.SERIES) }
        val list = o.optJSONObject("list")?.let { selectors(it, domains, needsQuery = false) }
        val search = o.optJSONObject("search")?.let { selectors(it, domains, needsQuery = true) }
        if (list == null && search == null) throw SnpException("Нужен раздел list или search")
        val stream = o.optJSONObject("stream")?.let { st ->
            val rx = st.optString("regex").ifEmpty { throw SnpException("В stream нужен regex") }
            try { Regex(rx) } catch (e: Exception) { throw SnpException("Некорректный regex потока") }
            StreamSpec(rx, st.optBoolean("downloadable", false))
        }
        val series = if (!o.has("series")) null else SnpSeries.read(
            o.optJSONObject("series") ?: throw SnpException("series должен быть объектом"), ::validateCss)
        if (series != null && ContentKind.SERIES !in kinds) throw SnpException("Раздел series требует SERIES в kinds")
        val caps = buildSet {
            if (list != null) add(Capability.BROWSE); if (search != null) add(Capability.SEARCH)
            if (series != null || o.optJSONObject("detail")?.optString("description").isNullOrEmpty().not()) add(Capability.DETAILS)
            if (series != null) { add(Capability.SEASONS); add(Capability.EPISODES) }
            add(Capability.PLAYBACK_EXTERNAL); if (stream != null) add(Capability.PLAYBACK_DIRECT)
        }
        val manifest = CinemaAdapterManifest(
            id = id, name = name, version = o.optString("version", "1.0.0"), contractVersion = contract, homepage = homepage,
            domains = domains, imageDomains = images + domains, capabilities = caps, languages = strings(o.optJSONArray("languages")).toSet().ifEmpty { setOf("ru") },
            contentKinds = kinds, categorySchema = "snp.v1", pagination = PaginationSpec(pageSize = 24),
            limits = NetworkLimits(minIntervalMs = maxOf(1000L, o.optLong("minIntervalMs", 1500)), maxParallel = 1),
            packageSha256 = hash, builtIn = false,
        )
        val player = if (!o.has("player")) null else
            (o.optJSONObject("player")?.optString("iframe")?.takeIf { it.isNotBlank() && it.length <= 180 }
                ?: throw SnpException("player.iframe должен быть CSS-селектором")).also(::validateCss)
        return SnpSpec(manifest, list, search, o.optJSONObject("detail")?.optString("description")?.takeIf { it.isNotEmpty() }, text, stream, series, player)
    }

    private fun strings(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { a.getString(it) }

    private fun requireHttps(url: String, domains: Set<String>) {
        val u = try { URI(url) } catch (e: Exception) { throw SnpException("Некорректный URL: $url") }
        val host = u.host?.lowercase() ?: throw SnpException("URL без хоста: $url")
        if (u.scheme != "https" || u.userInfo != null || (u.port != -1 && u.port != 443)) throw SnpException("Разрешён только https без учётных данных: $url")
        if (domains.none { host == it || host.endsWith(".$it") }) throw SnpException("Хост вне списка доменов: $host")
    }

    private fun selectors(o: JSONObject, domains: Set<String>, needsQuery: Boolean): Selectors {
        val url = o.optString("url")
        requireHttps(url.replace("{page}", "1").replace("{q}", "x"), domains)
        if (needsQuery && "{q}" !in url) throw SnpException("В search.url нужен {q}")
        fun req(k: String) = o.optString(k).ifEmpty { throw SnpException("Нет селектора $k") }.also { validateCss(it) }
        fun opt(k: String) = o.optString(k).takeIf { it.isNotEmpty() }?.also { validateCss(it) }
        return Selectors(url, req("item"), req("link"), req("title"), opt("poster"), o.optString("yearRegex").takeIf { it.isNotEmpty() }?.also { Regex(it) }, opt("next"))
    }

    private fun validateCss(q: String) { try { Jsoup.parse("<a></a>").select(q) } catch (e: Exception) { throw SnpException("Некорректный селектор: $q") } }
}

class DeclarativeAdapter(private val spec: SnpSpec, private val http: HttpFetcher) : BaseCinemaAdapter() {
    override val manifest = spec.manifest
    private val origin = spec.manifest.homepage.substringBefore("://") + "://" + spec.manifest.homepage.substringAfter("://").substringBefore('/')

    private data class CachedTitle(val id: String, val fetchedAt: Long, val page: Document)
    @Volatile private var cachedTitle: CachedTitle? = null

    override suspend fun healthCheck(): AdapterHealth {
        val t = System.currentTimeMillis()
        return try { val r = http.get(manifest.homepage); AdapterHealth(r.status == 200, System.currentTimeMillis() - t, "HTTP ${r.status}") }
        catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; AdapterHealth(false, System.currentTimeMillis() - t, e.message ?: "ошибка") }
    }

    private suspend fun load(sel: Selectors, page: Int, q: String?, categoryId: String?): CatalogPage {
        val url = sel.url.replace("{page}", page.toString()).replace("{q}", java.net.URLEncoder.encode(q ?: "", "UTF-8"))
        val r = http.get(url)
        val doc = Jsoup.parse(r.body, r.url)
        val items = doc.select(sel.item).mapNotNull { el ->
            val href = el.selectFirst(sel.link)?.absUrl("href")?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val u = runCatching { URI(href) }.getOrNull() ?: return@mapNotNull null
            if (u.scheme != "https" || manifest.domains.none { d -> u.host?.lowercase()?.let { it == d || it.endsWith(".$d") } == true }) return@mapNotNull null
            val title = el.selectFirst(sel.title)?.text()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val poster = sel.poster?.let { p -> el.selectFirst(p)?.let { it.absUrl("src").ifEmpty { it.absUrl("data-src") } } }?.takeIf { it.startsWith("https://") }
            val year = sel.year?.let { Regex(it).find(el.text())?.let { m -> (m.groupValues.getOrNull(1) ?: m.value).toIntOrNull() } }
            SourceItem(manifest.id, (u.rawPath ?: "/") + (u.rawQuery?.let { "?$it" } ?: ""), title, null, manifest.contentKinds.singleOrNull(), year, poster, null, listOfNotNull(categoryId), emptyList(), emptyList(), href)
        }.distinctBy { it.contentId }
        val hasNext = sel.next?.let { doc.selectFirst(it) != null } ?: items.isNotEmpty()
        return CatalogPage(items, page, hasNext && items.isNotEmpty())
    }

    override suspend fun browse(request: CatalogRequest) = guarded {
        val sel = spec.list ?: return@guarded AdapterResult.Unsupported(Capability.BROWSE, "Пакет не описывает список")
        AdapterResult.Success(load(sel, request.page, null, request.categoryId))
    }

    override suspend fun search(request: SearchRequest) = guarded {
        val sel = spec.search ?: return@guarded AdapterResult.Unsupported(Capability.SEARCH, "Пакет не описывает поиск")
        AdapterResult.Success(load(sel, request.page, request.text, null))
    }

    override suspend fun getDetails(contentId: String): AdapterResult<ContentDetails> = guarded {
        val css = spec.detailDescription
        if (css == null && spec.series == null) return@guarded AdapterResult.Unsupported(Capability.DETAILS, "Пакет не описывает карточку")
        val doc = if (spec.series != null) loadTitle(contentId) else {
            val url = origin + contentId
            Jsoup.parse(http.get(url).body, url)
        }
        val url = doc.location()
        val seasons = spec.series?.let { SnpSeries.seasons(doc, it) }.orEmpty()
        val title = doc.selectFirst("h1")?.text()?.trim() ?: doc.title()
        AdapterResult.Success(ContentDetails(
            SourceItem(manifest.id, contentId, title,
                kind = if (seasons.isNotEmpty()) ContentKind.SERIES else manifest.contentKinds.singleOrNull(), pageUrl = url),
            description = css?.let { doc.selectFirst(it)?.text()?.trim()?.takeIf(String::isNotEmpty) },
            seasonCount = seasons.size.takeIf { it > 0 },
        ))
    }

    override suspend fun getSeasons(contentId: String): AdapterResult<List<Season>> = guarded {
        val series = spec.series ?: return@guarded AdapterResult.Unsupported(Capability.SEASONS, "Пакет не описывает сезоны")
        AdapterResult.Success(SnpSeries.seasons(loadTitle(contentId), series).map { it.value })
    }

    override suspend fun getEpisodes(contentId: String, seasonId: String): AdapterResult<List<Episode>> = guarded {
        val series = spec.series ?: return@guarded AdapterResult.Unsupported(Capability.EPISODES, "Пакет не описывает серии")
        val season = SnpSeries.seasons(loadTitle(contentId), series).firstOrNull { it.value.id == seasonId }
            ?: return@guarded AdapterResult.Success(emptyList())
        AdapterResult.Success(episodeRows(season, series).map { it.value })
    }

    private fun sameOrigin(raw: String): String? {
        val u = runCatching { URI(raw) }.getOrNull() ?: return null
        val home = URI(origin)
        return raw.takeIf { u.scheme.equals("https", true) && u.host.equals(home.host, true) &&
            (u.port == -1 || u.port == 443) && u.userInfo == null }
    }

    private suspend fun loadTitle(id: String): Document {
        if (!id.startsWith("/") || id.startsWith("//")) throw SnpException("Некорректный идентификатор карточки")
        cachedTitle?.takeIf { it.id == id && (System.nanoTime() - it.fetchedAt) < 20_000_000_000L }?.let { return it.page }
        return loadSeriesPage(origin + id).also { cachedTitle = CachedTitle(id, System.nanoTime(), it) }
    }

    private suspend fun loadSeriesPage(raw: String): Document {
        val url = sameOrigin(raw) ?: throw SnpException("Страница сериала должна быть на исходном HTTPS-домене")
        val r = http.get(url)
        val finalUrl = sameOrigin(r.url) ?: throw SnpException("Страница сериала перенаправлена на другой домен")
        return Jsoup.parse(r.body, finalUrl)
    }

    private suspend fun episodeRows(season: SnpSeries.PickedSeason, series: SeriesSpec): List<SnpSeries.PickedEpisode> {
        val scope = if (series.seasons.link == null) season.row else {
            val url = SnpSeries.link(season.row, series.seasons) ?: return emptyList()
            loadSeriesPage(url)
        }
        return SnpSeries.episodes(scope, season.value, series)
    }

    // Only an iframe published on the requested page. Leave cross-origin widgets inside
    // the site's own page; never execute adapter scripts or infer a missing episode.
    private suspend fun playerFrame(page: String, exactEpisode: Boolean): PlaybackOption.External? {
        val selector = spec.playerSelector ?: return null
        val doc = try {
            val response = http.get(page)
            Jsoup.parse(response.body, response.url)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { return null }
        val frame = doc.select(selector).firstOrNull { it.normalName() == "iframe" } ?: return null
        val target = sameOrigin(frame.absUrl("src")) ?: return null
        if (target == page || frame.hasAttr("srcdoc") || frame.hasAttr("sandbox")) return null
        return PlaybackOption.External(target, "Встроенный плеер ${manifest.name}", exactEpisode = exactEpisode, officialFrame = true)
    }

    override suspend fun getPlaybackOptions(request: PlaybackRequest): AdapterResult<PlaybackOptions> = guarded {
        val page = origin + request.contentId
        val series = spec.series
        if (series != null && (request.seasonNumber != null || request.episodeNumber != null)) {
            val s = request.seasonNumber
            val e = request.episodeNumber
            if (s == null || e == null || request.voiceoverId != null) return@guarded unsupported(
                Capability.PLAYBACK_EXTERNAL, "Нет подтверждённой ссылки для этого варианта серии")
            val season = SnpSeries.seasons(loadTitle(request.contentId), series).firstOrNull { it.value.number == s }
            val episode = season?.let { episodeRows(it, series).firstOrNull { row -> row.value.number == e } }
            val href = episode?.let { SnpSeries.link(it.row, series.episodes) }?.let(::sameOrigin)
                ?: return@guarded unsupported(Capability.PLAYBACK_EXTERNAL, "У выбранной серии нет допустимой внешней ссылки")
            return@guarded AdapterResult.Success(PlaybackOptions(listOf(
                PlaybackOption.External(href, "Открыть серию на ${manifest.name}", browserOnly = true, exactEpisode = true),
            ) + listOfNotNull(playerFrame(href, exactEpisode = true))))
        }
        val opts = ArrayList<PlaybackOption>()
        spec.stream?.let { st ->
            val body = http.get(page).body
            val m = Regex(st.regex).find(body)
            val url = m?.let { it.groupValues.getOrNull(1)?.takeIf { g -> g.startsWith("http") } ?: it.value }?.replace("\\/", "/")
            val host = url?.let { runCatching { URI(it) }.getOrNull() }
            if (url != null && host?.scheme == "https" && manifest.domains.any { d -> host.host?.lowercase()?.let { it == d || it.endsWith(".$d") } == true }) {
                val fmt = when { url.contains(".m3u8") -> StreamFormat.HLS; url.contains(".mpd") -> StreamFormat.DASH; else -> StreamFormat.MP4 }
                opts += PlaybackOption.Direct(url, fmt, downloadable = st.downloadable)
            }
        }
        opts += PlaybackOption.External(page, "Открыть на ${manifest.name}")
        playerFrame(page, exactEpisode = false)?.let { opts += it }
        AdapterResult.Success(PlaybackOptions(opts))
    }
}
