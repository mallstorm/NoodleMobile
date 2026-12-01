package pro.noodle.cinema.adapters.seasonvar

import pro.noodle.cinema.adapters.contract.*
import pro.noodle.cinema.adapters.guarded
import pro.noodle.cinema.catalog.TextNorm
import pro.noodle.cinema.core.net.HttpFetcher

/**
 * seasonvar.ru adapter. Uses ONLY paths that robots.txt allows: /rss.php, /?mode=allSeasons, /serial-*.html.
 * Disallowed (never requested): /search, /playls2/, /ajax.php, /?mode=top, /?mode=soon.
 * The site player loads playlists from /playls2/, so playback is delegated to the official page.
 */
class SeasonVarAdapter(
    private val http: HttpFetcher,
    private val now: () -> Long = System::currentTimeMillis,
) : BaseCinemaAdapter() {
    override val manifest = MANIFEST

    private data class IndexCache(val at: Long, val entries: List<SvIndexEntry>)
    @Volatile private var cache: IndexCache? = null

    suspend fun loadIndex(force: Boolean = false): List<SvIndexEntry> {
        val c = cache
        if (!force && c != null && now() - c.at < INDEX_TTL_MS) return c.entries
        val parsed = SeasonVarParser.parseIndex(http.get("$SEASONVAR_BASE/?mode=allSeasons").body)
        if (parsed.isEmpty()) throw pro.noodle.cinema.core.net.AdapterException(AdapterError.ParseError("Индекс сериалов пуст — разметка источника изменилась"))
        cache = IndexCache(now(), parsed)
        return parsed
    }

    override suspend fun healthCheck(): AdapterHealth {
        val t = System.currentTimeMillis()
        return try {
            val r = http.get("$SEASONVAR_BASE/rss.php", "application/rss+xml,application/xml;q=0.9,*/*;q=0.8")
            val n = SeasonVarParser.parseRss(r.body).size
            AdapterHealth(n > 0, System.currentTimeMillis() - t, if (n > 0) "RSS: $n записей" else "RSS пуст")
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            AdapterHealth(false, System.currentTimeMillis() - t, e.message ?: "ошибка")
        }
    }

    override suspend fun getCapabilities() = AdapterCapabilities(manifest.capabilities, mapOf(
        Capability.SEARCH to "По индексу ?mode=allSeasons: страница /search запрещена robots.txt",
        Capability.PLAYBACK_EXTERNAL to "Плейлисты /playls2/ запрещены robots.txt — открывается официальная страница",
        Capability.EPISODES to "Список серий строится по счётчику опубликованных серий; названия и даты серий источник не публикует",
    ))

    override suspend fun getCategories(): AdapterResult<List<SourceCategory>> =
        AdapterResult.Success(listOf(SourceCategory("series", "Сериалы", CategoryKind.TYPE, url = "$SEASONVAR_BASE/", order = 0)))

    private fun slice(items: List<SourceItem>, page: Int, size: Int): CatalogPage {
        val from = ((page - 1) * size).coerceAtLeast(0)
        val to = (from + size).coerceAtMost(items.size)
        return CatalogPage(if (from >= items.size) emptyList() else items.subList(from, to), page, to < items.size, items.size)
    }

    override suspend fun browse(request: CatalogRequest): AdapterResult<CatalogPage> = guarded {
        if (request.categoryId != null && request.categoryId != "series")
            return@guarded AdapterResult.Success(CatalogPage(emptyList(), request.page, false, 0))
        val first = loadIndex().filter { it.season == 1 }
        val items = first.map(SeasonVarParser::indexItem).let { l ->
            request.year?.let { y -> l.filter { it.year == y } } ?: l
        }
        AdapterResult.Success(slice(items, request.page, request.pageSize))
    }

    override suspend fun search(request: SearchRequest): AdapterResult<CatalogPage> = guarded {
        val q = TextNorm.normalize(request.text)
        if (q.isBlank()) return@guarded AdapterResult.Success(CatalogPage(emptyList(), 1, false, 0))
        val hits = loadIndex().filter { TextNorm.normalize(it.title).contains(q) }.map(SeasonVarParser::indexItem)
        AdapterResult.Success(slice(hits, request.page, request.pageSize))
    }

    override suspend fun getDetails(contentId: String): AdapterResult<ContentDetails> = guarded {
        val p = SeasonVarParser.parsePage(http.get(SeasonVarParser.pageUrl(contentId)).body, contentId)
            ?: return@guarded AdapterResult.Failure(AdapterError.ParseError("Не удалось разобрать страницу сериала $contentId"))
        AdapterResult.Success(p.details)
    }

    override suspend fun getSeasons(contentId: String): AdapterResult<List<Season>> = guarded {
        val p = SeasonVarParser.parsePage(http.get(SeasonVarParser.pageUrl(contentId)).body, contentId)
            ?: return@guarded AdapterResult.Failure(AdapterError.ParseError("Не удалось разобрать страницу сериала $contentId"))
        AdapterResult.Success(p.seasons.map { Season(it.season.toString(), it.season, "Сезон ${it.season}", null, it.totalCount ?: it.publishedCount, it.contentId) })
    }

    override suspend fun getEpisodes(contentId: String, seasonId: String): AdapterResult<List<Episode>> = guarded {
        val season = seasonId.toIntOrNull() ?: return@guarded AdapterResult.Failure(AdapterError.ParseError("Некорректный сезон"))
        val page = SeasonVarParser.parsePage(http.get(SeasonVarParser.pageUrl(contentId)).body, contentId)
            ?: return@guarded AdapterResult.Failure(AdapterError.ParseError("Не удалось разобрать страницу сериала $contentId"))
        val link = page.seasons.firstOrNull { it.season == season } ?: return@guarded AdapterResult.Success(emptyList())
        val published = link.publishedCount ?: return@guarded AdapterResult.Unsupported(Capability.EPISODES, "Источник не сообщает число опубликованных серий")
        AdapterResult.Success((1..published).map { n ->
            Episode("s${season}e$n", season, n, "Серия $n", derived = true)
        })
    }

    override suspend fun getLatestEpisodes(request: PageRequest): AdapterResult<EpisodePage> = guarded {
        val rss = SeasonVarParser.parseRss(http.get("$SEASONVAR_BASE/rss.php", "application/rss+xml,application/xml;q=0.9,*/*;q=0.8").body)
        if (rss.isEmpty()) return@guarded AdapterResult.Failure(AdapterError.ParseError("RSS не содержит записей"))
        val from = (request.page - 1) * request.pageSize
        val to = (from + request.pageSize).coerceAtMost(rss.size)
        AdapterResult.Success(EpisodePage(if (from >= rss.size) emptyList() else rss.subList(from, to), request.page, to < rss.size))
    }

    override suspend fun getPlaybackOptions(request: PlaybackRequest): AdapterResult<PlaybackOptions> =
        AdapterResult.Success(PlaybackOptions(listOf(PlaybackOption.External(SeasonVarParser.pageUrl(request.contentId), "Открыть на seasonvar.ru"))))

    companion object {
        private const val INDEX_TTL_MS = 6 * 60 * 60 * 1000L
        val MANIFEST = CinemaAdapterManifest(
            id = SEASONVAR_ID, name = "SeasonVar", version = "1.0.0", homepage = "$SEASONVAR_BASE/",
            domains = setOf("seasonvar.ru"), imageDomains = setOf("cdn.svstat.net", "seasonvar.ru"),
            capabilities = setOf(
                Capability.CATEGORIES, Capability.BROWSE, Capability.SEARCH, Capability.DETAILS, Capability.SEASONS,
                Capability.EPISODES, Capability.LATEST_EPISODES, Capability.PLAYBACK_EXTERNAL,
            ),
            languages = setOf("ru"), contentKinds = setOf(ContentKind.SERIES),
            categorySchema = "seasonvar.flat.v1", pagination = PaginationSpec(pageSize = 24),
            refreshPolicy = RefreshPolicy(catalogTtlMin = 360, latestTtlMin = 15),
            limits = NetworkLimits(minIntervalMs = 1500, maxParallel = 1, timeoutSec = 55, maxBodyBytes = 24_000_000),
        )
    }
}
