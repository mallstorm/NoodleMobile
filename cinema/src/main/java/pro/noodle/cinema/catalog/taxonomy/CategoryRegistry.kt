package pro.noodle.cinema.catalog.taxonomy

import pro.noodle.cinema.catalog.TextNorm

data class GlobalCategory(val id: String, val title: String, val order: Int, val synonyms: Set<String>) {
    val normalizedSynonyms: Set<String> = (synonyms + title + id).map(TextNorm::normalize).toSet()
}

/**
 * Global taxonomy. Source category titles are normalized to these ids so that
 * "Movies / Films / Кино" never become three different categories.
 */
object CategoryRegistry {
    val GLOBAL: List<GlobalCategory> = listOf(
        GlobalCategory("movies", "Фильмы", 0, setOf("movies", "movie", "films", "film", "кино", "фильмы", "фильм", "полнометражные фильмы")),
        GlobalCategory("series", "Сериалы", 1, setOf("tv series", "series", "tv-series", "tvseries", "сериалы", "сериал", "tv series online")),
        GlobalCategory("animation", "Мультфильмы", 2, setOf("animation", "cartoon", "cartoons", "мультфильмы", "мультфильм", "мультсериалы", "мультики")),
        GlobalCategory("anime", "Аниме", 3, setOf("anime", "аниме")),
        GlobalCategory("dorama", "Дорамы", 4, setOf("dorama", "k-drama", "kdrama", "asian drama", "дорамы", "дорама", "азиатские сериалы")),
        GlobalCategory("documentary", "Документальные", 5, setOf("documentary", "documentaries", "документальные", "документальное кино", "документальный", "документалистика")),
        GlobalCategory("tvshow", "ТВ-шоу", 6, setOf("tv show", "tv shows", "tv-show", "tvshow", "шоу", "тв-шоу", "телешоу", "передачи", "реалити")),
    )

    private val byId = GLOBAL.associateBy { it.id }
    private val bySynonym: Map<String, GlobalCategory> = GLOBAL.flatMap { g -> g.normalizedSynonyms.map { it to g } }.toMap()

    fun byId(id: String): GlobalCategory? = byId[id]
    fun isGlobal(id: String) = id in byId

    /** Exact (normalized) match of a source category title to a global category, or null. */
    fun match(title: String): GlobalCategory? = bySynonym[TextNorm.normalize(title)]

    /** Stable id for a category that has no global counterpart yet. */
    fun dynamicId(sourceId: String, title: String): String =
        "x.${sourceId.substringAfterLast('.')}.${TextNorm.normalize(title).replace(' ', '-')}"
}
