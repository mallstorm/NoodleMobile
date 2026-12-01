package pro.noodle.cinema.adapters.seasonvar

import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import pro.noodle.cinema.adapters.contract.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

const val SEASONVAR_ID = "cinema.seasonvar"
const val SEASONVAR_BASE = "https://seasonvar.ru"

data class SvIndexEntry(val contentId: String, val title: String, val season: Int)
data class SvSeasonLink(val contentId: String, val season: Int, val title: String, val publishedCount: Int?, val totalCount: Int?, val lastDate: LocalDate?, val current: Boolean)
data class SvPage(
    val details: ContentDetails, val seasons: List<SvSeasonLink>,
)

/**
 * Parses allowed public SeasonVar pages: /rss.php, ?mode=allSeasons and /serial-ID-slug.html.
 * contentId = "<id>-<slug>" (the part between "serial-" and ".html").
 */
object SeasonVarParser {
    private val serialHref = Regex("^(?:https?://seasonvar\\.ru)?/serial-([0-9]+-[^/?#]+?)\\.html$")
    private val seasonInSlug = Regex("-([0-9]+)-season$")
    private val rssTitle = Regex("^(.*?)(?:\\s*\\((\\d+)\\s*сезон\\))?,\\s*(\\d+)(?:\\s*-\\s*(\\d+))?\\s*серия(?:\\s*\\(([^)]+)\\))?\\s*$", RegexOption.IGNORE_CASE)
    private val specialWord = Regex("спецвыпуск|special|спэшл", RegexOption.IGNORE_CASE)
    private val rfc1123: DateTimeFormatter = DateTimeFormatter.RFC_1123_DATE_TIME.withLocale(Locale.ENGLISH)

    fun pageUrl(contentId: String) = "$SEASONVAR_BASE/serial-$contentId.html"
    fun numericId(contentId: String) = contentId.substringBefore('-')
    fun seasonOf(contentId: String): Int = seasonInSlug.find(contentId)?.groupValues?.get(1)?.toIntOrNull() ?: 1
    fun posterUrl(contentId: String, small: Boolean = true) = "https://cdn.svstat.net/oblojka/${if (small) "small/" else ""}${numericId(contentId)}.jpg"

    fun contentIdFromHref(href: String): String? = serialHref.matchEntire(href.trim())?.groupValues?.get(1)

    private fun itemOf(contentId: String, title: String, year: Int? = null) = SourceItem(
        sourceId = SEASONVAR_ID, contentId = contentId, title = title, kind = ContentKind.SERIES, year = year,
        posterUrl = posterUrl(contentId), categoryIds = listOf("series"), pageUrl = pageUrl(contentId),
        externalIds = mapOf("sv.season" to seasonOf(contentId).toString(), "sv.id" to numericId(contentId)),
    )

    /** `?mode=allSeasons`: every season page of the catalog, grouped alphabetically by the source. */
    fun parseIndex(html: String): List<SvIndexEntry> {
        val doc = Jsoup.parse(html, SEASONVAR_BASE)
        val seen = HashSet<String>()
        val out = ArrayList<SvIndexEntry>(40_000)
        for (a in doc.select("a[data-id][href^=/serial-]")) {
            val id = contentIdFromHref(a.attr("href")) ?: continue
            val t = a.text().trim()
            if (t.isBlank() || !seen.add(id)) continue
            out += SvIndexEntry(id, t, seasonOf(id))
        }
        return out
    }

    fun indexItem(e: SvIndexEntry): SourceItem {
        val title = if (e.season >= 2) "${e.title} (${e.season} сезон)" else e.title
        return itemOf(e.contentId, title, Regex("\\(((?:19|20)\\d{2})\\)").find(e.title)?.groupValues?.get(1)?.toIntOrNull())
    }

    /** `/rss.php`: latest published episodes. pubDate is the site publication time, NOT the air date. */
    fun parseRss(xml: String): List<EpisodeRelease> {
        val doc = Jsoup.parse(xml, "", Parser.xmlParser())
        val out = ArrayList<EpisodeRelease>()
        for (it in doc.select("item")) {
            val raw = it.selectFirst("title")?.text()?.trim() ?: continue
            val id = contentIdFromHref(it.selectFirst("link")?.text()?.trim() ?: continue) ?: continue
            val published = it.selectFirst("pubDate")?.text()?.trim()?.let { s -> runCatching { ZonedDateTime.parse(s, rfc1123).toInstant() }.getOrNull() }
            val m = rssTitle.matchEntire(raw) ?: continue
            val name = m.groupValues[1].trim()
            val season = m.groupValues[2].toIntOrNull() ?: seasonOf(id)
            val first = m.groupValues[3].toInt()
            val last = m.groupValues[4].toIntOrNull()
            val voice = m.groupValues[5].takeIf { v -> v.isNotBlank() }
            val number = last ?: first
            val year = Regex("\\(((?:19|20)\\d{2})\\)").find(name)?.groupValues?.get(1)?.toIntOrNull()
            out += EpisodeRelease(
                item = itemOf(id, if (season >= 2) "$name ($season сезон)" else name, year),
                episode = Episode(
                    id = "s${season}e$number", seasonNumber = season, number = number, title = "Серия $number",
                    publishedAt = published, voiceover = voice, voiceoverPublishedAt = if (voice != null) published else null,
                    special = specialWord.containsMatchIn(raw),
                ),
                lastEpisodeInRange = last?.let { first },
            )
        }
        return out
    }

    private val labels = "Оригинал|Жанр|Ограничение|Страна|Вышел|Режиссер|Режиссёр|Актеры|Актёры|В ролях|Топ|IMDB|Кинопоиск"

    fun parsePage(html: String, contentId: String): SvPage? {
        val doc = Jsoup.parse(html, SEASONVAR_BASE)
        val h1 = doc.selectFirst("h1.pgs-sinfo-title")?.text()?.trim() ?: return null
        val info = doc.selectFirst(".pgs-sinfo") ?: return null
        val text = info.select(".pgs-sinfo_list").joinToString(" ") { it.text() }
        fun field(label: String): String? =
            Regex("$label:\\s*(.*?)\\s*(?=(?:$labels)[: ]|$)").find(text)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotBlank() }
        val cleaned = h1.removePrefix("Сериал").trim().removeSuffix("онлайн").trim()
        val titles = cleaned.split('/', limit = 2)
        val original = field("Оригинал") ?: titles.getOrNull(1)?.trim()
        val title = titles[0].trim().let { t -> if (seasonOf(contentId) >= 2 && !t.contains("сезон")) "$t (${seasonOf(contentId)} сезон)" else t }
        val genres = field("Жанр")?.split(',')?.map { it.trim() }?.filter { it.isNotBlank() } ?: emptyList()
        val countries = field("Страна")?.split(',')?.map { it.trim() }?.filter { it.isNotBlank() } ?: emptyList()
        val year = field("Вышел")?.let { Regex("(19|20)\\d{2}").find(it)?.value?.toIntOrNull() }
        val imdb = Regex("IMDB:\\s*([0-9]+(?:\\.[0-9]+)?)").find(text)?.groupValues?.get(1)?.toDoubleOrNull()
        val director = field("Режиссер") ?: field("Режиссёр")
        val poster = info.selectFirst(".pgs-sinfo-img img")?.attr("src")?.let { if (it.startsWith("//")) "https:$it" else it } ?: posterUrl(contentId, small = false)
        val description = info.selectFirst(".pgs-sinfo-info p")?.text()?.trim()

        val seasons = ArrayList<SvSeasonLink>()
        for (li in doc.select(".pgs-seaslist .tabs-result li")) {
            val a = li.selectFirst("a[href]") ?: continue
            val id = contentIdFromHref(a.attr("href")) ?: continue
            val meta = Regex("\\((\\d{2})\\.(\\d{2})\\.(\\d{4})\\s+(\\d+)\\s+серия\\s+из\\s+(\\d+)\\)").find(li.text())
            seasons += SvSeasonLink(
                id, seasonOf(id), a.ownText().replace(">>>", "").trim().ifBlank { a.text().substringBefore('(').replace(">>>", "").trim() },
                meta?.groupValues?.get(4)?.toIntOrNull(), meta?.groupValues?.get(5)?.toIntOrNull(),
                meta?.let { runCatching { LocalDate.of(it.groupValues[3].toInt(), it.groupValues[2].toInt(), it.groupValues[1].toInt()) }.getOrNull() },
                li.hasClass("act"),
            )
        }
        val item = SourceItem(
            sourceId = SEASONVAR_ID, contentId = contentId, title = title, originalTitle = original?.takeIf { it != title },
            kind = ContentKind.SERIES, year = year, posterUrl = poster, rating = imdb,
            categoryIds = listOf("series"), genres = genres, countries = countries, pageUrl = pageUrl(contentId),
            externalIds = mapOf("sv.season" to seasonOf(contentId).toString(), "sv.id" to numericId(contentId)),
        )
        return SvPage(
            ContentDetails(
                item, description, null, null, field("Ограничение"), imdb?.let { mapOf("IMDb" to it) } ?: emptyMap(),
                director?.let { listOf(Person(it, "director")) } ?: emptyList(), null, emptyList(), seasons.size.takeIf { it > 0 },
            ),
            seasons,
        )
    }

    fun instantToLocal(i: Instant, zone: ZoneId = ZoneId.systemDefault()): LocalDate = i.atZone(zone).toLocalDate()
}
