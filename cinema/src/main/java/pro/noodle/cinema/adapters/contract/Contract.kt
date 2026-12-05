package pro.noodle.cinema.adapters.contract

import java.time.Instant
import java.time.LocalDate

/** Cinema Adapter API 1.0 — provider-neutral, versioned contract. */
const val CONTRACT_VERSION = "1.0"

enum class Capability {
    CATEGORIES, GENRES, BROWSE, SEARCH, DETAILS, SEASONS, EPISODES,
    LATEST_EPISODES, PREMIERES, POPULAR, PLAYBACK_DIRECT, PLAYBACK_EXTERNAL, DOWNLOAD
}

/** Structural type of a work. Not a genre and not a category. */
enum class ContentKind { MOVIE, SERIES }

enum class SortOrder { DEFAULT, POPULARITY, ADDED, YEAR, RATING, TITLE, UPDATED }

data class PaginationSpec(val pageSize: Int, val firstPage: Int = 1, val maxPages: Int = 100)
data class NetworkLimits(
    val minIntervalMs: Long = 800, val maxParallel: Int = 2,
    val timeoutSec: Int = 25, val maxBodyBytes: Int = 6_000_000,
)
data class RefreshPolicy(val catalogTtlMin: Int = 180, val latestTtlMin: Int = 30)

data class CinemaAdapterManifest(
    val id: String,
    val name: String,
    val version: String,
    val contractVersion: String = CONTRACT_VERSION,
    val homepage: String,
    val domains: Set<String>,
    val imageDomains: Set<String> = emptySet(),
    val capabilities: Set<Capability>,
    val languages: Set<String>,
    val contentKinds: Set<ContentKind>,
    val categorySchema: String,
    val pagination: PaginationSpec,
    val refreshPolicy: RefreshPolicy = RefreshPolicy(),
    val limits: NetworkLimits = NetworkLimits(),
    val packageSha256: String? = null,
    val builtIn: Boolean = true,
)

sealed interface AdapterError {
    val message: String
    data class Offline(override val message: String = "Нет подключения к сети") : AdapterError
    data class SourceUnavailable(override val message: String, val status: Int? = null) : AdapterError
    data class AuthenticationRequired(override val message: String = "Источник требует авторизацию") : AdapterError
    data class RateLimited(override val message: String = "Источник ограничил частоту запросов", val retryAfterSec: Int? = null) : AdapterError
    data class AccessRestricted(override val message: String = "Доступ к ресурсу ограничен источником") : AdapterError
    data class ParseError(override val message: String) : AdapterError
    data class NetworkError(override val message: String) : AdapterError
}

sealed interface AdapterResult<out T> {
    data class Success<T>(val value: T) : AdapterResult<T>
    /** Optional capability that the adapter does not provide. Never filled with fake data. */
    data class Unsupported(val capability: Capability, val reason: String) : AdapterResult<Nothing>
    data class Failure(val error: AdapterError) : AdapterResult<Nothing>
}

inline fun <T, R> AdapterResult<T>.map(f: (T) -> R): AdapterResult<R> = when (this) {
    is AdapterResult.Success -> AdapterResult.Success(f(value))
    is AdapterResult.Unsupported -> this
    is AdapterResult.Failure -> this
}

fun <T> AdapterResult<T>.valueOrNull(): T? = (this as? AdapterResult.Success)?.value

data class AdapterHealth(val ok: Boolean, val latencyMs: Long, val message: String, val checkedAt: Instant = Instant.now())
data class AdapterCapabilities(val supported: Set<Capability>, val notes: Map<Capability, String> = emptyMap())

enum class CategoryKind { TYPE, GENRE, COLLECTION }
data class SourceCategory(
    val id: String, val title: String, val kind: CategoryKind = CategoryKind.TYPE,
    val parentId: String? = null, val url: String? = null, val order: Int = 0, val locale: String = "ru",
)
data class SourceGenre(val id: String, val title: String)

data class CatalogRequest(
    val page: Int = 1, val pageSize: Int = 24,
    val categoryId: String? = null, val genreId: String? = null,
    val year: Int? = null, val decade: Int? = null,
    val sort: SortOrder = SortOrder.DEFAULT,
)
data class SearchRequest(val text: String, val page: Int = 1, val pageSize: Int = 24)
data class PageRequest(val page: Int = 1, val pageSize: Int = 24)

data class SourceItem(
    val sourceId: String,
    val contentId: String,
    val title: String,
    val originalTitle: String? = null,
    val kind: ContentKind? = null,
    val year: Int? = null,
    val posterUrl: String? = null,
    val rating: Double? = null,
    val categoryIds: List<String> = emptyList(),
    val genres: List<String> = emptyList(),
    val countries: List<String> = emptyList(),
    val pageUrl: String,
    val externalIds: Map<String, String> = emptyMap(),
)
data class CatalogPage(val items: List<SourceItem>, val page: Int, val hasNext: Boolean, val total: Int? = null)

data class Person(val name: String, val role: String)
data class Voiceover(val id: String, val name: String)

data class ContentDetails(
    val item: SourceItem,
    val description: String? = null,
    val backdropUrl: String? = null,
    val runtimeMin: Int? = null,
    val ageRating: String? = null,
    val ratings: Map<String, Double> = emptyMap(),
    val people: List<Person> = emptyList(),
    val quality: String? = null,
    val voiceovers: List<Voiceover> = emptyList(),
    /** Number of seasons/episodes the source itself reports; null if unknown. */
    val seasonCount: Int? = null,
)

data class Season(
    val id: String, val number: Int, val title: String,
    val airDate: LocalDate? = null, val episodeCount: Int? = null, val sourceContentId: String? = null,
)

/**
 * airDate  = date the episode premiered (from the source's metadata)
 * publishedAt = moment the source published it on its site (not the premiere date!)
 * voiceoverPublishedAt = moment a specific voice-over appeared
 */
data class Episode(
    val id: String, val seasonNumber: Int, val number: Int, val title: String,
    val airDate: LocalDate? = null, val publishedAt: Instant? = null,
    val voiceover: String? = null, val voiceoverPublishedAt: Instant? = null,
    val stillUrl: String? = null, val runtimeMin: Int? = null,
    /** true when the episode record is derived from a published-episode counter, not from a listing. */
    val derived: Boolean = false,
    val special: Boolean = false,
)

data class EpisodeRelease(val item: SourceItem, val episode: Episode, val lastEpisodeInRange: Int? = null)
data class EpisodePage(val items: List<EpisodeRelease>, val page: Int, val hasNext: Boolean)

data class PlaybackRequest(
    val contentId: String, val seasonNumber: Int? = null, val episodeNumber: Int? = null, val voiceoverId: String? = null,
)

enum class StreamFormat { MP4, HLS, DASH }

sealed interface PlaybackOption {
    val quality: String?
    val voiceover: String?
    /** Stream that Media3 can play directly and the source permits to play. */
    data class Direct(
        val url: String, val format: StreamFormat, override val quality: String? = null,
        override val voiceover: String? = null, val downloadable: Boolean = false,
    ) : PlaybackOption
    /** Official HTTPS page/player of the source. */
    data class External(
        val url: String, val label: String, override val quality: String? = null, override val voiceover: String? = null,
        /** Legacy field retained for compatibility. */
        val browserOnly: Boolean = false,
        /** The adapter verified this URL identifies the requested episode. */
        val exactEpisode: Boolean = false,
        val officialFrame: Boolean = false,
    ) : PlaybackOption
}
data class PlaybackOptions(val options: List<PlaybackOption>)

interface CinemaAdapter {
    val manifest: CinemaAdapterManifest
    suspend fun healthCheck(): AdapterHealth
    suspend fun getCapabilities(): AdapterCapabilities
    suspend fun getCategories(): AdapterResult<List<SourceCategory>>
    suspend fun getGenres(): AdapterResult<List<SourceGenre>>
    suspend fun browse(request: CatalogRequest): AdapterResult<CatalogPage>
    suspend fun search(request: SearchRequest): AdapterResult<CatalogPage>
    suspend fun getDetails(contentId: String): AdapterResult<ContentDetails>
    suspend fun getSeasons(contentId: String): AdapterResult<List<Season>>
    suspend fun getEpisodes(contentId: String, seasonId: String): AdapterResult<List<Episode>>
    suspend fun getLatestEpisodes(request: PageRequest): AdapterResult<EpisodePage>
    suspend fun getPremieres(request: PageRequest): AdapterResult<CatalogPage>
    suspend fun getPopular(request: PageRequest): AdapterResult<CatalogPage>
    suspend fun getPlaybackOptions(request: PlaybackRequest): AdapterResult<PlaybackOptions>
}

/** Convenience base that answers every optional method with a typed Unsupported. */
abstract class BaseCinemaAdapter : CinemaAdapter {
    protected fun <T> unsupported(c: Capability, why: String): AdapterResult<T> = AdapterResult.Unsupported(c, why)
    override suspend fun getCapabilities() = AdapterCapabilities(manifest.capabilities)
    override suspend fun getCategories(): AdapterResult<List<SourceCategory>> = unsupported(Capability.CATEGORIES, "Источник не публикует таксономию")
    override suspend fun getGenres(): AdapterResult<List<SourceGenre>> = unsupported(Capability.GENRES, "Источник не публикует жанры")
    override suspend fun search(request: SearchRequest): AdapterResult<CatalogPage> = unsupported(Capability.SEARCH, "Поиск не поддерживается")
    override suspend fun getSeasons(contentId: String): AdapterResult<List<Season>> = unsupported(Capability.SEASONS, "Сезоны не поддерживаются")
    override suspend fun getEpisodes(contentId: String, seasonId: String): AdapterResult<List<Episode>> = unsupported(Capability.EPISODES, "Эпизоды не поддерживаются")
    override suspend fun getLatestEpisodes(request: PageRequest): AdapterResult<EpisodePage> = unsupported(Capability.LATEST_EPISODES, "Новые серии не поддерживаются")
    override suspend fun getPremieres(request: PageRequest): AdapterResult<CatalogPage> = unsupported(Capability.PREMIERES, "Премьеры не поддерживаются")
    override suspend fun getPopular(request: PageRequest): AdapterResult<CatalogPage> = unsupported(Capability.POPULAR, "Популярное не поддерживается")
    override suspend fun getPlaybackOptions(request: PlaybackRequest): AdapterResult<PlaybackOptions> = unsupported(Capability.PLAYBACK_EXTERNAL, "Воспроизведение не поддерживается")
}
