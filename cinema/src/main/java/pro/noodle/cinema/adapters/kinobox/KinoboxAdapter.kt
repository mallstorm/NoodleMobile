package pro.noodle.cinema.adapters.kinobox

import pro.noodle.cinema.adapters.guarded
import pro.noodle.cinema.adapters.contract.*
import pro.noodle.cinema.core.net.HttpFetcher
import java.net.URLEncoder
import java.time.LocalDate

/**
 * kinobox.io adapter. Reads only public server-rendered HTML (robots.txt allows pages, forbids /api/).
 * Playback on kinobox.io is a third-party embedded widget, so the only honest playback option is the official page.
 */
class KinoboxAdapter(
    private val http: HttpFetcher,
    private val today: () -> LocalDate = { LocalDate.now() },
) : BaseCinemaAdapter() {

    override val manifest = MANIFEST

    private val categoryPaths = mapOf("movies" to "/movies", "series" to "/series", "animation" to "/animation", "anime" to "/anime", "new" to "/new")

    override suspend fun healthCheck(): AdapterHealth {
        val t = System.currentTimeMillis()
        return try {
            val r = http.get("$KINOBOX_BASE/")
            AdapterHealth(r.status == 200, System.currentTimeMillis() - t, "HTTP ${r.status}")
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            AdapterHealth(false, System.currentTimeMillis() - t, e.message ?: "ошибка")
        }
    }

    override suspend fun getCategories(): AdapterResult<List<SourceCategory>> = AdapterResult.Success(listOf(
        SourceCategory("movies", "Фильмы", CategoryKind.TYPE, url = "$KINOBOX_BASE/movies", order = 0),
        SourceCategory("series", "Сериалы", CategoryKind.TYPE, url = "$KINOBOX_BASE/series", order = 1),
        SourceCategory("animation", "Мультфильмы", CategoryKind.TYPE, url = "$KINOBOX_BASE/animation", order = 2),
        SourceCategory("anime", "Аниме", CategoryKind.TYPE, url = "$KINOBOX_BASE/anime", order = 3),
        SourceCategory("new", "Новинки", CategoryKind.COLLECTION, url = "$KINOBOX_BASE/new", order = 4),
    ))

    override suspend fun getGenres(): AdapterResult<List<SourceGenre>> = guarded {
        val genres = KinoboxParser.parseGenres(http.get("$KINOBOX_BASE/").body)
        if (genres.isEmpty()) AdapterResult.Failure(AdapterError.ParseError("Жанры не найдены на главной странице")) else AdapterResult.Success(genres)
    }

    private fun listUrl(r: CatalogRequest): Pair<String, String?> {
        val cat = r.categoryId?.takeIf { it in categoryPaths }
        val params = ArrayList<String>()
        if (r.page > 1) params += "page=${r.page}"
        val base = when {
            cat != null -> { r.genreId?.let { params += "genre=$it" }; categoryPaths.getValue(cat) }
            r.genreId != null -> "/genre/${r.genreId}"
            else -> "/new"
        }
        val decade = r.decade ?: r.year?.let { if (it < 1980) 0 else it / 10 * 10 }
        if (decade != null && (cat != null)) params += "decade=${if (decade == 0) "old" else decade.toString()}"
        if (r.sort == SortOrder.ADDED || r.sort == SortOrder.UPDATED) params += "sort=recent"
        return KINOBOX_BASE + base + (if (params.isEmpty()) "" else "?" + params.joinToString("&")) to cat
    }

    override suspend fun browse(request: CatalogRequest): AdapterResult<CatalogPage> = guarded {
        val (url, cat) = listUrl(request)
        val list = KinoboxParser.parseList(http.get(url).body, cat, request.page, manifest.pagination.pageSize)
        val items = request.year?.let { y -> list.items.filter { it.year == null || it.year == y } } ?: list.items
        AdapterResult.Success(CatalogPage(items, request.page, list.hasNext, list.total))
    }

    override suspend fun search(request: SearchRequest): AdapterResult<CatalogPage> = guarded {
        val q = URLEncoder.encode(request.text.trim(), "UTF-8")
        val url = "$KINOBOX_BASE/search?q=$q" + if (request.page > 1) "&page=${request.page}" else ""
        val list = KinoboxParser.parseList(http.get(url).body, null, request.page, manifest.pagination.pageSize)
        AdapterResult.Success(CatalogPage(list.items, request.page, list.hasNext, list.total))
    }

    override suspend fun getDetails(contentId: String): AdapterResult<ContentDetails> = guarded {
        val d = KinoboxParser.parseDetail(http.get(KinoboxParser.pageUrl(contentId)).body, contentId)
            ?: return@guarded AdapterResult.Failure(AdapterError.ParseError("Не удалось разобрать карточку $contentId"))
        AdapterResult.Success(d.details)
    }

    override suspend fun getSeasons(contentId: String): AdapterResult<List<Season>> = guarded {
        if (!contentId.startsWith("tv/")) return@guarded AdapterResult.Success(emptyList())
        val d = KinoboxParser.parseDetail(http.get(KinoboxParser.pageUrl(contentId)).body, contentId)
            ?: return@guarded AdapterResult.Failure(AdapterError.ParseError("Не удалось разобрать карточку $contentId"))
        AdapterResult.Success(d.seasons)
    }

    override suspend fun getEpisodes(contentId: String, seasonId: String): AdapterResult<List<Episode>> = guarded {
        val n = seasonId.toIntOrNull() ?: return@guarded AdapterResult.Failure(AdapterError.ParseError("Некорректный сезон: $seasonId"))
        val d = KinoboxParser.parseDetail(http.get("${KinoboxParser.pageUrl(contentId)}?season=$n").body, contentId)
            ?: return@guarded AdapterResult.Failure(AdapterError.ParseError("Не удалось разобрать карточку $contentId"))
        val init = d.initialSeason
        if (init == null || init.seasonNumber != n) AdapterResult.Unsupported(Capability.EPISODES, "Страница не вернула список серий сезона $n")
        else AdapterResult.Success(init.episodes)
    }

    override suspend fun getPremieres(request: PageRequest): AdapterResult<CatalogPage> = guarded {
        val r = http.get("$KINOBOX_BASE/new" + if (request.page > 1) "?page=${request.page}" else "")
        val list = KinoboxParser.parseList(r.body, null, request.page, manifest.pagination.pageSize)
        val year = today().year
        // «Новинки» источника, ограниченные текущим и будущими годами выхода.
        AdapterResult.Success(CatalogPage(list.items.filter { (it.year ?: 0) >= year }, request.page, list.hasNext, null))
    }

    override suspend fun getPopular(request: PageRequest): AdapterResult<CatalogPage> = guarded {
        val r = http.get("$KINOBOX_BASE/movies" + if (request.page > 1) "?page=${request.page}" else "")
        val list = KinoboxParser.parseList(r.body, "movies", request.page, manifest.pagination.pageSize)
        AdapterResult.Success(CatalogPage(list.items, request.page, list.hasNext, list.total))
    }

    override suspend fun getPlaybackOptions(request: PlaybackRequest): AdapterResult<PlaybackOptions> = guarded {
        val base = KinoboxParser.pageUrl(request.contentId)
        val url = buildString {
            append(base)
            val q = listOfNotNull(request.seasonNumber?.let { "season=$it" }, request.episodeNumber?.let { "episode=$it" })
            if (q.isNotEmpty()) append('?').append(q.joinToString("&"))
        }
        val quality = KinoboxParser.parseDetail(http.get(base).body, request.contentId)?.details?.quality
        AdapterResult.Success(PlaybackOptions(listOf(PlaybackOption.External(url, "Открыть на kinobox.io", quality))))
    }

    companion object {
        val MANIFEST = CinemaAdapterManifest(
            id = KINOBOX_ID, name = "Kinobox", version = "1.0.0", homepage = "$KINOBOX_BASE/",
            domains = setOf("kinobox.io"), imageDomains = setOf("kinobox.io"),
            capabilities = setOf(
                Capability.CATEGORIES, Capability.GENRES, Capability.BROWSE, Capability.SEARCH, Capability.DETAILS,
                Capability.SEASONS, Capability.EPISODES, Capability.PREMIERES, Capability.POPULAR, Capability.PLAYBACK_EXTERNAL,
            ),
            languages = setOf("ru"), contentKinds = setOf(ContentKind.MOVIE, ContentKind.SERIES),
            categorySchema = "kinobox.paths.v1", pagination = PaginationSpec(pageSize = 24),
            refreshPolicy = RefreshPolicy(catalogTtlMin = 180, latestTtlMin = 60),
            limits = NetworkLimits(minIntervalMs = 900, maxParallel = 2),
        )
    }
}
