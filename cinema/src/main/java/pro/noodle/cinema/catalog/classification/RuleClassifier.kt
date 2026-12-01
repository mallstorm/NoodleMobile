package pro.noodle.cinema.catalog.classification

import pro.noodle.cinema.adapters.contract.ContentKind
import pro.noodle.cinema.catalog.TextNorm

data class ClassifierInput(
    val kind: ContentKind?,
    val title: String,
    val originalTitle: String? = null,
    val description: String? = null,
    val genres: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val countries: List<String> = emptyList(),
    val url: String? = null,
    val runtimeMin: Int? = null,
    val seasonCount: Int? = null,
    val hasSubtitles: Boolean? = null,
    val hasPreview: Boolean? = null,
)

data class ClassificationResult(val categoryId: String, val confidence: Double, val features: List<String>)

/** Optional extension points (levels 3 and 4). No implementation ships with the app: nothing leaves the device. */
interface SemanticClassifier { suspend fun classify(input: ClassifierInput): List<ClassificationResult> }
interface AiClassifier { val requiresUserConsent: Boolean; suspend fun classify(input: ClassifierInput): List<ClassificationResult> }

/**
 * Level 1 (structure) + level 2 (rules) of the hybrid classifier.
 * Group weights follow the spec (title 30, description 25, tags/metadata 20, URL 10, subtitles 10, preview 5);
 * missing groups are removed and the remaining weights re-normalized.
 * An exact genre/tag label that names a category ("аниме", "документальный") is treated as confirmed metadata.
 */
object RuleClassifier {
    const val VERSION = 1
    const val THRESHOLD = 0.35
    private const val STRONG_TAG = 0.8
    private const val W_TITLE = 0.30; private const val W_DESC = 0.25; private const val W_TAGS = 0.20
    private const val W_URL = 0.10; private const val W_SUBS = 0.10; private const val W_PREVIEW = 0.05

    private class Rule(val id: String, val keywords: Regex, val exactLabels: Set<String>)

    private fun r(id: String, kw: String, vararg labels: String) =
        Rule(id, Regex(kw, RegexOption.IGNORE_CASE), labels.map(TextNorm::normalize).toSet())

    private val rules = listOf(
        r("animation", "мульт|анимац|animation|cartoon", "мультфильм", "мультфильмы", "анимация", "мультсериал", "animation", "cartoon"),
        r("anime", "аниме|anime", "аниме", "anime"),
        r("dorama", "дорам|[kjc]-?drama|dorama", "дорама", "дорамы", "k-drama", "kdrama"),
        r("documentary", "документальн|documentary|docuseries", "документальный", "документальные", "документальное", "документалистика", "documentary"),
        r("tvshow", "ток-?шоу|talk ?show|реалити|reality (tv|show)|тв-?шоу|телешоу|game ?show", "тв-шоу", "шоу", "реалити", "ток-шоу", "телешоу", "tv show", "reality"),
    )
    private val asiaDrama = setOf("южная корея", "корея южная", "корея", "япония", "китай", "тайвань", "таиланд", "south korea", "korea", "japan", "china", "taiwan", "thailand").map(TextNorm::normalize).toSet()
    private val dramaGenres = setOf("драма", "мелодрама", "romance", "drama").map(TextNorm::normalize).toSet()
    private val japan = setOf("япония", "japan").map(TextNorm::normalize).toSet()

    fun classify(input: ClassifierInput): List<ClassificationResult> {
        val out = LinkedHashMap<String, ClassificationResult>()
        fun put(id: String, conf: Double, vararg f: String) {
            val old = out[id]
            if (old == null || conf > old.confidence) out[id] = ClassificationResult(id, conf.coerceAtMost(1.0), f.toList() + (old?.features ?: emptyList()))
        }
        // Level 1: structure
        when (input.kind) {
            ContentKind.MOVIE -> put("movies", 0.9, "kind=movie")
            ContentKind.SERIES -> put("series", 0.9, "kind=series")
            null -> if ((input.seasonCount ?: 0) > 0) put("series", 0.8, "has-seasons")
        }
        val title = listOfNotNull(input.title, input.originalTitle).joinToString(" ")
        val tagLabels = (input.genres + input.tags).map(TextNorm::normalize).filter { it.isNotEmpty() }
        val tagText = (input.genres + input.tags).joinToString(" ")
        val groups = buildList {
            add(W_TITLE to title)
            if (!input.description.isNullOrBlank()) add(W_DESC to input.description)
            if (tagText.isNotBlank()) add(W_TAGS to tagText)
            if (!input.url.isNullOrBlank()) add(W_URL to input.url)
            if (input.hasSubtitles != null) add(W_SUBS to if (input.hasSubtitles) "subtitles" else "")
            if (input.hasPreview != null) add(W_PREVIEW to if (input.hasPreview) "preview" else "")
        }
        val total = groups.sumOf { it.first }
        // Level 2: dictionaries / regular expressions
        for (rule in rules) {
            val feats = ArrayList<String>()
            var score = 0.0
            for ((w, text) in groups) if (text.isNotBlank() && rule.keywords.containsMatchIn(text)) { score += w; feats += "kw:${labelOf(w)}" }
            val conf = score / total
            val strong = tagLabels.any { it in rule.exactLabels }
            if (strong) { feats += "genre-label"; put(rule.id, maxOf(conf, STRONG_TAG), *feats.toTypedArray()) }
            else if (conf >= THRESHOLD) put(rule.id, conf, *feats.toTypedArray())
        }
        // Compound structural rules
        val countries = input.countries.map(TextNorm::normalize)
        if ("animation" in out && countries.any { it in japan } && "anime" !in out) put("anime", 0.7, "animation+japan")
        if (input.kind == ContentKind.SERIES && "animation" !in out && "anime" !in out &&
            countries.any { it in asiaDrama } && tagLabels.any { it in dramaGenres }) put("dorama", 0.6, "series+asia+drama")
        return out.values.filter { it.confidence >= THRESHOLD }.sortedByDescending { it.confidence }
    }

    private fun labelOf(w: Double) = when (w) { W_TITLE -> "title"; W_DESC -> "description"; W_TAGS -> "tags"; W_URL -> "url"; W_SUBS -> "subtitles"; else -> "preview" }
}
