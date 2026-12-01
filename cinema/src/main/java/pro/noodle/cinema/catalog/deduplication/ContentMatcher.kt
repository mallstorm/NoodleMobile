package pro.noodle.cinema.catalog.deduplication

import pro.noodle.cinema.catalog.TextNorm
import kotlin.math.abs

data class MatchCandidate(
    val kind: String, val title: String, val originalTitle: String?, val year: Int?,
    val countries: List<String> = emptyList(), val runtimeMin: Int? = null, val externalIds: Map<String, String> = emptyMap(),
)
data class ExistingContent(
    val id: Long, val kind: String, val normTitle: String, val normOriginal: String?, val year: Int?,
    val countries: Set<String>, val runtimeMin: Int?,
)
data class Match(val contentId: Long, val reason: String)

interface MatchIndex {
    suspend fun byExternal(namespace: String, value: String): Long?
    suspend fun byOriginalYear(norm: String, year: Int, kind: String, except: Long): List<ExistingContent>
    suspend fun byTitleYear(norm: String, year: Int, kind: String, except: Long): List<ExistingContent>
}

/**
 * Identification order (spec §20): verified external ids → original title + year → normalized title + year
 * corroborated by other metadata. A bare title match never merges. Ambiguity never merges.
 */
class ContentMatcher(private val index: MatchIndex) {
    suspend fun find(c: MatchCandidate, excluding: Long = -1): Match? {
        for ((ns, v) in externalKeys(c.externalIds)) index.byExternal(ns, v)?.let { if (it != excluding) return Match(it, "ext:$ns") }
        val year = c.year ?: return null
        val nTitle = TextNorm.titleKey(c.title)
        val nOrig = TextNorm.titleKey(c.originalTitle)
        if (nOrig.isNotEmpty()) {
            val hits = index.byOriginalYear(nOrig, year, c.kind, excluding).filter { it.kind == c.kind }
            if (hits.size == 1) return Match(hits[0].id, "orig+year")
            if (hits.size > 1) return null
        }
        if (nTitle.isNotEmpty()) {
            val countries = c.countries.map(TextNorm::normalize).toSet()
            val hits = index.byTitleYear(nTitle, year, c.kind, excluding).filter { it.kind == c.kind }.filter { e ->
                (countries.isNotEmpty() && e.countries.any { it in countries }) ||
                    (c.runtimeMin != null && e.runtimeMin != null && abs(c.runtimeMin - e.runtimeMin) <= 5) ||
                    (nOrig.isNotEmpty() && e.normOriginal == nOrig)
            }
            if (hits.size == 1) return Match(hits[0].id, "title+year+meta")
        }
        return null
    }

    companion object {
        /** Splits adapter external ids into (namespace, value); "key" = "tmdb_tv:60625" carries its own namespace. */
        fun externalKeys(ids: Map<String, String>): List<Pair<String, String>> {
            val out = ArrayList<Pair<String, String>>()
            ids["key"]?.let { k -> if (':' in k) out += k.substringBefore(':') to k.substringAfter(':') }
            for ((n, v) in ids) if (n != "key" && n != "tmdb" && !n.startsWith("sv.") && v.isNotBlank()) out += n to v
            return out
        }
    }
}
