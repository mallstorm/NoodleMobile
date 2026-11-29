package pro.noodle.cinema.core

import java.net.URI
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

/** Discovery uses the received document, never a guessed search endpoint. */
data class SearchRoute(val url: String, val method: String, val queryField: String, val fields: Map<String, String>)
data class DiscoveredPage(val titles: List<CinemaTitle>, val search: SearchRoute?, val document: Document)
class SourceDiscovery(private val source: SourceDescriptor) {
    fun trustedUrl(candidate: String, base: String = source.origin): String? = runCatching {
        val url = URI(base).resolve(candidate)
        val origin = URI(source.origin)
        require(url.scheme == "https" && url.host.equals(origin.host, true))
        require(url.userInfo == null && (url.port == -1 || url.port == 443))
        url.toASCIIString()
    }.getOrNull()

    fun inspect(html: String, finalUrl: String): DiscoveredPage {
        require(trustedUrl(finalUrl) != null)
        val doc = Jsoup.parse(html, finalUrl)
        val titles = doc.select("a[href]").mapNotNull { anchor ->
            val url = trustedUrl(anchor.attr("href"), finalUrl) ?: return@mapNotNull null
            val path = URI(url).path.orEmpty()
            val matches = when (source.id) {
                "seasonvar" -> Regex("/serial-\\d+[^/]*\\.html").containsMatchIn(path)
                else -> Regex("/(film|movie|serial|series|films|serials)[/-][^/?#]+").containsMatchIn(path) ||
                    Regex("#/(films|serials)/[^/?#]+").containsMatchIn(url)
            }
            if (!matches) return@mapNotNull null
            val container = anchor.closest("article, .poster, .card, .film, .serial") ?: anchor.parent()
            val image = anchor.selectFirst("img") ?: container?.selectFirst("img")
            val name = anchor.attr("title").ifBlank { anchor.text() }.ifBlank { image?.attr("alt").orEmpty() }.trim()
            if (name.isBlank()) return@mapNotNull null
            CinemaTitle(
                TitleId(source.id, url), name, url,
                Category.classify(name + " " + container?.attr("data-category").orEmpty(), if (source.id == "seasonvar") Category.SERIES else null),
                Regex("\\b(19\\d{2}|20\\d{2})\\b").find(container?.text().orEmpty())?.value?.toIntOrNull(),
                genres = container?.select("[itemprop=genre], [data-genre]")?.map { it.text().trim() }?.filter { it.isNotBlank() }?.toSet().orEmpty(),
                posterUrl = image?.let { trustedUrl(it.attr("data-src").ifBlank { it.attr("src") }, finalUrl) },
            )
        }.distinctBy { it.id }.take(200)
        val search = doc.select("form").firstNotNullOfOrNull { form ->
            val field = form.select("input[name]").firstOrNull {
                it.attr("type") == "search" || it.attr("name").lowercase() in setOf("q", "query", "search", "searchword", "story")
            } ?: return@firstNotNullOfOrNull null
            val action = trustedUrl(form.attr("action"), finalUrl) ?: return@firstNotNullOfOrNull null
            val method = form.attr("method").ifBlank { "GET" }.uppercase()
            if (method !in setOf("GET", "POST")) return@firstNotNullOfOrNull null
            SearchRoute(action, method, field.attr("name"), form.select("input[type=hidden][name]").associate { it.attr("name") to it.attr("value") })
        }
        return DiscoveredPage(titles, search, doc)
    }

    fun details(title: CinemaTitle, html: String): TitleDetails {
        val page = inspect(html, title.pageUrl)
        val doc = page.document
        val description = doc.selectFirst("[itemprop=description], .pgs-sinfo-info, .description")?.text().orEmpty()
        val seasons = page.titles.filter { "сезон" in it.name.lowercase() }.map {
            val number = Regex("(\\d+)\\s*сезон", RegexOption.IGNORE_CASE).find(it.name)?.groupValues?.get(1)?.toIntOrNull()
            Season(it.id.value, it.name, number, emptyList())
        }.distinctBy { it.id }
        // Episode/translation options are exposed only when present in the received page.
        val episodes = doc.select("a[data-episode]").mapNotNull {
            val url = trustedUrl(it.attr("href"), title.pageUrl) ?: return@mapNotNull null
            Episode(url, it.text(), it.attr("data-episode").toIntOrNull(), url)
        }.distinctBy { it.id }
        val translations = doc.select("select[name*=trans] option[value], select[name*=dubbing] option[value]")
            .map { Translation(it.attr("value"), it.text()) }.distinctBy { it.id }
        return TitleDetails(title.copy(description = description), seasons +
            if (episodes.isEmpty()) emptyList() else listOf(Season(title.id.value, "Серии", null, episodes)), translations)
    }

    fun streams(html: String, base: String): List<PlaybackTarget> = Jsoup.parse(html, base)
        .select("video[src], video source[src], audio source[src]").mapNotNull {
            // Cross-origin CDN URLs require a separate verified host policy; do not silently trust them.
            val url = trustedUrl(it.attr("src"), base) ?: return@mapNotNull null
            PlaybackTarget(url, it.attr("type").ifBlank { null })
        }.distinctBy { it.url }
}
