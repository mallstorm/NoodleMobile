package pro.noodle.cinema.adapters.kinobox

import org.json.JSONObject
import org.jsoup.Jsoup
import pro.noodle.cinema.adapters.contract.*
import pro.noodle.cinema.core.net.*
import java.time.LocalDate

const val KINOBOX_ID = "cinema.kinobox"
const val KINOBOX_BASE = "https://kinobox.io"

data class KinoboxList(val items: List<SourceItem>, val page: Int, val total: Int?, val hasNext: Boolean)
data class KinoboxEpisodes(val seasonNumber: Int, val episodes: List<Episode>)
data class KinoboxDetail(
    val details: ContentDetails,
    val seasons: List<Season>,
    val initialSeason: KinoboxEpisodes?,
)

/** Parses server-rendered kinobox.io pages (public HTML; /api/ is disallowed by robots.txt and never used). */
object KinoboxParser {
    private val itemHref = Regex("^/(movie|tv)/([^/?#]+)$")

    fun contentId(path: String) = path.trim('/')
    fun pageUrl(contentId: String) = "$KINOBOX_BASE/$contentId"

    fun parseList(html: String, categoryId: String?, requestedPage: Int, pageSize: Int): KinoboxList {
        val rsc = EmbeddedJson.extractRsc(html)
        val meta = HashMap<String, JSONObject>()
        for (o in EmbeddedJson.objectsStartingWith(rsc, "{\"slug\":\"")) {
            val slug = o.str("slug") ?: continue
            if (o.has("kind") && !meta.containsKey(slug)) meta[slug] = o
        }
        val doc = Jsoup.parse(html, KINOBOX_BASE)
        val root = doc.selectFirst("main") ?: doc.body()
        val seen = LinkedHashSet<String>()
        val items = ArrayList<SourceItem>()
        for (a in root.select("a[href]")) {
            val m = itemHref.matchEntire(a.attr("href")) ?: continue
            val type = m.groupValues[1]; val slug = m.groupValues[2]
            if (!seen.add("$type/$slug")) continue
            val o = meta[slug]
            val kind = if (type == "tv") ContentKind.SERIES else ContentKind.MOVIE
            val title = o?.str("title") ?: o?.str("originalTitle") ?: a.text().trim().ifBlank { slug }
            items += SourceItem(
                sourceId = KINOBOX_ID, contentId = "$type/$slug", title = title,
                originalTitle = o?.str("originalTitle")?.takeIf { it != title },
                kind = kind, year = o?.int("releaseYear") ?: yearFromSlug(slug),
                posterUrl = o?.str("posterUrl") ?: posterFromImg(a),
                rating = o?.dbl("imdbRating"),
                categoryIds = listOfNotNull(categoryId),
                pageUrl = pageUrl("$type/$slug"),
                externalIds = o?.str("contentKey")?.let { mapOf("key" to it) } ?: emptyMap(),
            )
        }
        val page = lastInt(rsc, "\"page\":") ?: requestedPage
        val total = lastInt(rsc, "\"total\":")
        val nextLink = root.select("a[href*=page=]").any { Regex("[?&]page=${page + 1}(&|$)").containsMatchIn(it.attr("href")) }
        val hasNext = nextLink || (total != null && page * pageSize < total)
        return KinoboxList(items, page, total, hasNext && items.isNotEmpty())
    }

    private fun lastInt(text: String, key: String): Int? {
        val i = text.lastIndexOf(key); if (i < 0) return null
        var j = i + key.length; val s = j
        while (j < text.length && text[j].isDigit()) j++
        return text.substring(s, j).toIntOrNull()
    }

    private fun yearFromSlug(slug: String): Int? = Regex("-((?:19|20)\\d{2})$").find(slug)?.groupValues?.get(1)?.toIntOrNull()

    private fun posterFromImg(a: org.jsoup.nodes.Element): String? {
        val src = a.selectFirst("img[src], img[srcset]") ?: return null
        val raw = src.attr("srcset").substringBefore(' ').ifBlank { src.attr("src") }
        val enc = Regex("[?&]url=([^&]+)").find(raw)?.groupValues?.get(1) ?: return null
        return runCatching { java.net.URLDecoder.decode(enc, "UTF-8") }.getOrNull()
    }

    /** Genre links (slug → name) from any page that has /genre/<slug> anchors. */
    fun parseGenres(html: String): List<SourceGenre> {
        val doc = Jsoup.parse(html, KINOBOX_BASE)
        val out = LinkedHashMap<String, String>()
        for (a in doc.select("a[href^=/genre/]")) {
            val slug = a.attr("href").removePrefix("/genre/").substringBefore('?')
            val name = a.text().trim()
            if (slug.isNotBlank() && name.isNotBlank()) out.putIfAbsent(slug, name)
        }
        return out.map { SourceGenre(it.key, it.value) }
    }

    fun parseDetail(html: String, contentId: String): KinoboxDetail? {
        val rsc = EmbeddedJson.extractRsc(html)
        val keyIdx = rsc.indexOf("\"playbackSources\"")
        val doc = Jsoup.parse(html, KINOBOX_BASE)
        val located = if (keyIdx >= 0) EmbeddedJson.enclosing(rsc, keyIdx) else null
        val content = located?.obj
        val parent = located?.let { EmbeddedJson.enclosing(rsc, it.end, it.start) }?.obj
        val type = contentId.substringBefore('/')
        val kind = if (type == "tv") ContentKind.SERIES else ContentKind.MOVIE

        val ogTitle = doc.selectFirst("meta[property=og:title]")?.attr("content")?.substringBefore(" (")?.trim()
        val h1 = doc.selectFirst("main h1")?.text()?.trim()
        val title = content?.str("title") ?: h1?.takeIf { it.isNotBlank() } ?: ogTitle ?: return null
        val description = content?.str("description") ?: doc.selectFirst("meta[name=description]")?.attr("content")
        val genres = content?.optJSONArray("genres")?.mapObjects { it.str("name")?.replaceFirstChar(Char::uppercase) } ?: emptyList()
        val countries = content?.optJSONArray("countries")?.mapObjects { it.str("name") } ?: emptyList()
        val images = content?.optJSONArray("images")
        fun image(kind: String): String? = images?.mapObjects { if (it.str("kind") == kind) it.str("url") else null }?.firstOrNull()
        val poster = image("poster") ?: doc.selectFirst("meta[property=og:image]")?.attr("content")
        val backdrop = parent?.str("backdrop") ?: image("backdrop") ?: doc.selectFirst("meta[property=og:image]")?.attr("content")
        val ratings = buildMap {
            content?.dbl("kpRating")?.let { put("Кинопоиск", it) }
            content?.dbl("imdbRating")?.let { put("IMDb", it) }
        }
        val ext = buildMap {
            content?.str("contentKey")?.let { put("key", it) }
            content?.int("tmdbId")?.let { put("tmdb", it.toString()) }
        }
        val people = ArrayList<Person>()
        if (content != null) for (k in content.keys()) {
            val arr = content.optJSONArray(k) ?: continue
            val first = arr.optJSONObject(0) ?: continue
            if (first.has("role") && first.has("name")) arr.mapObjects { p ->
                val n = p.str("name"); val r = p.str("role")
                if (n != null && r != null) people += Person(n, r)
            }
        }
        val sources = content?.optJSONArray("playbackSources")
        val quality = sources?.mapObjects { it.str("quality") }?.firstOrNull()
        val voices = LinkedHashSet<String>()
        sources?.mapObjects { s -> s.optJSONArray("voiceovers")?.let { va -> for (i in 0 until va.length()) va.optString(i).trim().takeIf { v -> v.isNotBlank() }?.let(voices::add) } }

        val seasons = content?.optJSONArray("seasons")?.mapObjects { s ->
            val n = s.int("number") ?: return@mapObjects null
            Season(id = n.toString(), number = n, title = s.str("name")?.trim() ?: "Сезон $n",
                airDate = s.str("airDate")?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
                episodeCount = s.int("episodeCount"))
        } ?: emptyList()

        val init = (parent?.optJSONObject("initialSeason") ?: content?.optJSONObject("initialSeason"))?.let { parseSeasonObject(it) }

        val item = SourceItem(
            sourceId = KINOBOX_ID, contentId = contentId, title = title,
            originalTitle = content?.str("originalTitle")?.takeIf { it != title } ?: doc.selectFirst("main h1 + p")?.text()?.takeIf { it.isNotBlank() && it != title },
            kind = kind, year = content?.int("releaseYear") ?: yearFromSlug(contentId.substringAfter('/')),
            posterUrl = poster, rating = content?.dbl("imdbRating") ?: content?.dbl("kpRating"),
            genres = genres, countries = countries, pageUrl = pageUrl(contentId), externalIds = ext,
        )
        return KinoboxDetail(
            ContentDetails(item, description, backdrop, content?.int("runtime"), content?.str("ageRating"), ratings,
                people, quality, voices.map { Voiceover(it, it) }, seasons.size.takeIf { it > 0 }),
            seasons, init,
        )
    }

    fun parseSeasonObject(o: JSONObject): KinoboxEpisodes? {
        val sn = o.int("number") ?: return null
        val eps = o.optJSONArray("episodes")?.mapObjects { e ->
            val n = e.int("number") ?: return@mapObjects null
            Episode(
                id = "s${sn}e$n", seasonNumber = sn, number = n, title = e.str("name")?.trim() ?: "Серия $n",
                airDate = e.str("airDate")?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
                stillUrl = e.str("stillUrl"), runtimeMin = e.int("runtime"),
                voiceover = e.optJSONArray("playback")?.mapObjects { it.str("voiceover") }?.firstOrNull(),
            )
        } ?: emptyList()
        return KinoboxEpisodes(sn, eps)
    }
}
