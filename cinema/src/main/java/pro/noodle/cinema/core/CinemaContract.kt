package pro.noodle.cinema.core

/** Stable, provider-neutral contract. IDs are source-scoped; unknown metadata stays unknown. */
enum class Category(val title: String) {
    FILM("Фильмы"), SERIES("Сериалы"), CARTOON("Мультфильмы"), ANIME("Аниме"),
    DORAMA("Дорамы"), DOCUMENTARY("Документальные"), TV_SHOW("ТВ-шоу");
    companion object {
        fun classify(labels: String, fallback: Category? = null): Category? {
            val text = labels.lowercase()
            return when {
                "аниме" in text || "anime" in text -> ANIME
                "дорам" in text -> DORAMA
                "мульт" in text || "animation" in text -> CARTOON
                "документ" in text || "documentary" in text -> DOCUMENTARY
                "тв-шоу" in text || "tvshow" in text -> TV_SHOW
                "сериал" in text || "tvseries" in text -> SERIES
                "фильм" in text || "movie" in text -> FILM
                else -> fallback
            }
        }
    }
}
data class TitleId(val source: String, val value: String) {
    val key: String get() = "$source:$value"
}
data class CinemaTitle(
    val id: TitleId, val name: String, val pageUrl: String,
    val category: Category? = null, val year: Int? = null,
    val genres: Set<String> = emptySet(), val posterUrl: String? = null,
    val description: String = "",
)
data class CatalogQuery(val text: String = "", val category: Category? = null, val year: Int? = null, val genre: String? = null) {
    fun accepts(title: CinemaTitle): Boolean =
        (text.isBlank() || title.name.contains(text.trim(), ignoreCase = true)) &&
        (category == null || category == title.category) &&
        (year == null || year == title.year) && (genre == null || title.genres.any { it.equals(genre, true) })
}
data class Episode(val id: String, val name: String, val number: Int?, val pageUrl: String)
data class Season(val id: String, val name: String, val number: Int?, val episodes: List<Episode>)
data class Translation(val id: String, val name: String)
data class TitleDetails(val title: CinemaTitle, val seasons: List<Season> = emptyList(), val translations: List<Translation> = emptyList())
data class PlaybackRequest(val title: TitleId, val episodeId: String? = null, val translationId: String? = null)
data class PlaybackTarget(val url: String, val mimeType: String? = null)
data class SourceDescriptor(val id: String, val name: String, val origin: String)
data class DiscoveryReport(val source: SourceDescriptor, val cardCount: Int, val searchAvailable: Boolean, val evidence: List<String>)
enum class FailureCode { NETWORK, HTTP, DISCOVERY, UNSUPPORTED, INVALID_URL, NOT_FOUND }
sealed interface CinemaResult<out T> {
    data class Success<T>(val value: T) : CinemaResult<T>
    data class Failure(val code: FailureCode, val message: String) : CinemaResult<Nothing>
}
interface CinemaAdapter {
    val source: SourceDescriptor
    suspend fun discover(): CinemaResult<DiscoveryReport>
    suspend fun catalog(query: CatalogQuery = CatalogQuery()): CinemaResult<List<CinemaTitle>>
    suspend fun details(id: TitleId): CinemaResult<TitleDetails>
    suspend fun resolve(request: PlaybackRequest): CinemaResult<List<PlaybackTarget>>
}
