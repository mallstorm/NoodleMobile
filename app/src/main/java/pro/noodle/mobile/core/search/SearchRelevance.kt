package pro.noodle.mobile.core.search

import java.net.URI
import java.text.Normalizer
import java.util.Locale
import pro.noodle.mobile.core.engine.runtime.EngineParsing
import pro.noodle.mobile.core.source.SourceNames

/** Guard heuristic catalogues and fallback URLs from passing an unfiltered catalogue as search results. */
internal object SearchRelevance {
    private val tokens = Regex("[\\p{L}\\p{N}]+")
    private val marks = Regex("\\p{M}+")
    private val queryKeys = setOf("q", "s", "query", "search", "searchquery", "search_query", "st.q", "term", "keyword", "keywords", "text")
    private val common = setOf("a", "an", "the", "and", "of", "in", "for", "и", "в", "на", "по", "с", "от", "для", "из")

    private fun words(value: String): List<String> = tokens.findAll(
        Normalizer.normalize(value.take(2_000), Normalizer.Form.NFKD).replace(marks, "").lowercase(Locale.ROOT)
    ).map { it.value }.toList()

    private fun forms(query: String) = listOfNotNull(query, SourceNames.altQuery(query))
        .map(::words).filter { it.isNotEmpty() }.distinct()

    fun urlHasQuery(url: String, query: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val values = uri.rawQuery.orEmpty().split('&').mapNotNull { pair ->
            val key = EngineParsing.urlDecode(pair.substringBefore('=')).lowercase(Locale.ROOT)
            pair.substringAfter('=', "").takeIf { key in queryKeys }?.let(EngineParsing::urlDecode)
        }
        val fields = (values + uri.rawPath.orEmpty().split('/').map(EngineParsing::urlDecode)).map(::words)
        return forms(query).any { needle -> fields.any { hay ->
            hay.size >= needle.size && (0..hay.size - needle.size).any { i -> hay.subList(i, i + needle.size) == needle }
        } }
    }

    fun matches(query: String, title: String, watchUrl: String = ""): Boolean {
        val slug = runCatching { URI(watchUrl).rawPath.orEmpty().trimEnd('/').substringAfterLast('/') }
            .getOrDefault("").let(EngineParsing::urlDecode)
        val candidates = listOf(title, slug).map(::words).filter { it.isNotEmpty() }
        return forms(query).any { variant ->
            val wanted = variant.filterNot { it in common }.ifEmpty { variant }.distinct()
            val minimum = if (wanted.size <= 2) wanted.size else (wanted.size * 2 + 2) / 3
            candidates.any { candidate -> wanted.count { n -> candidate.any { equivalent(n, it) } } >= minimum }
        }
    }

    private fun equivalent(a: String, b: String): Boolean {
        if (a == b) return true
        if (a.length < 4 || b.length < 4 || a.any(Char::isDigit) || b.any(Char::isDigit)) return false
        if (a.matches(Regex("[a-z]+")) && b.matches(Regex("[a-z]+"))) {
            return a == b + "s" || b == a + "s" || a == b + "es" || b == a + "es"
        }
        if (a.first() !in 'а'..'я' || b.first() !in 'а'..'я') return false
        val prefix = a.zip(b).takeWhile { it.first == it.second }.size
        return prefix >= 4 && prefix * 4 >= maxOf(a.length, b.length) * 3 && maxOf(a.length, b.length) - prefix <= 3
    }
}
