package pro.noodle.cinema.studio

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLEncoder

data class Sample(val title: String, val href: String, val poster: String?)

data class SiteAnalysis(
    val pageUrl: String, val title: String, val language: String, val generator: String,
    val itemSelector: String?, val linkSelector: String?, val titleSelector: String?, val posterSelector: String?, val nextSelector: String,
    val itemCount: Int, val listUrlTemplate: String, val searchUrlTemplate: String?,
    val samples: List<Sample>, val posterHosts: Set<String>, val cardHtml: List<String>, val searchFormHtml: String?, val notes: List<String>,
)

data class DetailInfo(val descriptionSelector: String?, val streamRegex: String?, val streamHost: String?, val notes: List<String>, val series: JSONObject? = null)

/** Local (no AI) analysis of a site: repeated-card detection, search-route discovery, pagination, known-engine hints, stream detection. */
object SiteAnalyzer {
    private val IDENT = Regex("^[a-zA-Z][a-zA-Z0-9_-]{0,40}$")
    private val SECOND_LEVEL = setOf("co", "com", "org", "net", "gov", "edu")

    fun baseDomain(host: String): String {
        val h = host.lowercase().removePrefix("www."); val l = h.split('.')
        return if (l.size >= 3 && l[l.size - 1].length == 2 && l[l.size - 2] in SECOND_LEVEL) l.takeLast(3).joinToString(".") else l.takeLast(2).joinToString(".")
    }

    private fun sameSite(url: String, base: String) = runCatching { URI(url).host?.let { baseDomain(it) } }.getOrNull() == base
    private fun poster(el: Element): String? = el.selectFirst("img")?.let { i -> i.absUrl("src").ifEmpty { i.absUrl("data-src") } }?.takeIf { it.startsWith("https://") }

    fun analyze(html: String, pageUrl: String): SiteAnalysis {
        val doc = Jsoup.parse(html, pageUrl)
        val base = baseDomain(URI(pageUrl).host)
        val notes = ArrayList<String>()
        val generator = doc.selectFirst("meta[name=generator]")?.attr("content")?.takeIf { it.isNotBlank() }
            ?: when { html.contains("wp-content") -> "WordPress"; html.contains("DataLife Engine", true) -> "DataLife Engine"; else -> "" }
        val language = doc.selectFirst("html[lang]")?.attr("lang")?.take(2)?.lowercase()?.takeIf { it.length == 2 } ?: "ru"

        class Cand(val els: List<Element>, val selector: String, val score: Double)
        var best: Cand? = null
        for (parent in doc.body().allElements) {
            val kids = parent.children(); if (kids.size < 6) continue
            if (parent.parents().any { it.tagName() in setOf("nav", "header", "footer") } || parent.tagName() in setOf("nav", "header", "footer", "ul") && parent.className().contains("menu", true)) continue
            for ((_, els) in kids.groupBy { it.tagName() + "." + it.classNames().filter { c -> IDENT.matches(c) }.sorted().joinToString(".") }) {
                if (els.size < 6) continue
                if (els.first().classNames().any { it.contains("menu", true) || it.contains("nav", true) }) continue
                val ok = els.filter { el -> el.selectFirst("a[href]")?.absUrl("href")?.let { sameSite(it, base) } == true }
                if (ok.size < els.size * 0.7) continue
                val titles = ok.mapNotNull { it.text().trim().takeIf { t -> t.length in 2..200 } }.distinct().size
                val withPoster = ok.count { poster(it) != null }
                val score = ok.size + withPoster * 0.5 + titles * 0.5
                val first = els.first(); val cls = first.classNames().filter { IDENT.matches(it) }.sorted()
                var sel = if (cls.isNotEmpty()) first.tagName() + cls.joinToString("") { ".$it" } else parent.cssSelector() + " > " + first.tagName()
                if (doc.select(sel).size < els.size * 0.7) sel = parent.cssSelector() + " > " + first.tagName()
                if (best == null || score > best!!.score) best = Cand(els, sel, score)
            }
        }
        var itemSel: String? = null; var linkSel: String? = null; var titleSel: String? = null; var posterSel: String? = null
        val samples = ArrayList<Sample>(); val cardHtml = ArrayList<String>(); val posterHosts = LinkedHashSet<String>()
        best?.let { c ->
            itemSel = c.selector; val cards = c.els
            fun share(f: (Element) -> Boolean) = cards.count(f).toDouble() / cards.size
            linkSel = listOf("h2 a", "h3 a", "h4 a", ".title a", "a[class*=title]", "a[href]").firstOrNull { s ->
                share { el -> el.selectFirst(s)?.absUrl("href")?.let { sameSite(it, base) } == true } >= 0.8
            } ?: "a[href]"
            titleSel = listOf("h2", "h3", "h4", ".title", "[class*=title]", "[class*=name]", "a[href]").firstOrNull { s ->
                share { el -> el.selectFirst(s)?.text()?.isNotBlank() == true } >= 0.8
            } ?: "a[href]"
            if (share { poster(it) != null } >= 0.5) posterSel = "img"
            for (el in cards.take(5)) {
                val href = el.selectFirst(linkSel!!)?.absUrl("href") ?: continue
                val t = el.selectFirst(titleSel!!)?.text()?.trim().orEmpty(); if (t.isEmpty()) continue
                val p = poster(el); samples += Sample(t, href, p)
                p?.let { runCatching { URI(it).host }.getOrNull() }?.let { posterHosts += it.lowercase() }
            }
            cards.take(3).forEach { cardHtml += it.outerHtml().take(1400) }
        } ?: notes.add("Повторяющиеся карточки не найдены — страница, вероятно, строится скриптами; нужен AI или другая страница каталога.")

        val nextEl = listOf("a[rel=next]", "link[rel=next]", "a.next", "li.next a", ".nextpostslink", ".pagination a.next", ".pagination .next a", ".pages a.next").firstNotNullOfOrNull { doc.selectFirst(it) }
        val nextSel = listOf("a[rel=next]", "link[rel=next]", "a.next", "li.next a", ".nextpostslink", ".pagination a.next", ".pagination .next a", ".pages a.next").firstOrNull { doc.selectFirst(it) != null } ?: "a[rel=next]"
        val nextHref = nextEl?.absUrl("href").orEmpty()
        val template = when {
            Regex("/page/\\d+").containsMatchIn(nextHref) -> nextHref.replaceFirst(Regex("/page/\\d+"), "/page/{page}")
            Regex("([?&](?:page|p|paged|PAGEN_1))=\\d+").containsMatchIn(nextHref) -> nextHref.replace(Regex("([?&](?:page|p|paged|PAGEN_1))=\\d+"), "$1={page}")
            else -> null
        }
        if (template == null) notes.add("Пагинация не распознана: будет загружаться только первая страница списка.")

        var searchForm: String? = null
        val search = doc.select("form").firstNotNullOfOrNull { f ->
            if (f.attr("method").equals("post", true)) return@firstNotNullOfOrNull null
            val input = f.selectFirst("input[type=search],input[name=s],input[name=q],input[name=query],input[name=search],input[name=story],input[name=text]") ?: return@firstNotNullOfOrNull null
            val name = input.attr("name").ifBlank { return@firstNotNullOfOrNull null }
            val action = f.absUrl("action").ifBlank { pageUrl }
            if (!action.startsWith("https://") || !sameSite(action, base)) return@firstNotNullOfOrNull null
            searchForm = f.outerHtml().take(900)
            val hidden = f.select("input[type=hidden][name]").map { it.attr("name") to it.attr("value") }
            fun enc(v: String) = URLEncoder.encode(v, "UTF-8")
            action + (if ("?" in action) "&" else "?") + (hidden + (name to "{q}")).joinToString("&") { (k, v) -> "${enc(k)}=${if (v == "{q}") v else enc(v)}" }
        } ?: if (generator.contains("WordPress", true)) "https://" + URI(pageUrl).host + "/?s={q}" else null
        if (search == null) notes.add("GET-форма поиска не найдена — раздел search не будет создан.")
        if (generator.isNotBlank()) notes.add("Движок сайта: $generator")

        return SiteAnalysis(pageUrl, doc.title().trim(), language, generator, itemSel, linkSel, titleSel, posterSel, nextSel, best?.els?.size ?: 0,
            template ?: pageUrl, search, samples, posterHosts, cardHtml, searchForm, notes)
    }

    fun analyzeDetail(html: String, pageUrl: String): DetailInfo {
        val doc = Jsoup.parse(html, pageUrl); val base = baseDomain(URI(pageUrl).host); val notes = ArrayList<String>()
        val desc = listOf("[itemprop=description]", ".description", "[class*=descr]", ".full-text", ".entry-content p", "article p")
            .firstOrNull { (doc.selectFirst(it)?.text()?.length ?: 0) >= 60 }
        val m = Regex("(https?:(?:\\\\?/){2}[^\"'\\s<>\\\\]+?\\.(?:m3u8|mpd|mp4)[^\"'\\s<>\\\\]*)").find(html)
        var regex: String? = null; var host: String? = null
        if (m != null) {
            val url = m.groupValues[1].replace("\\/", "/"); host = runCatching { URI(url).host?.lowercase() }.getOrNull()
            if (url.startsWith("https://") && host != null && baseDomain(host) == base) regex = STREAM_REGEX
            else notes.add("Прямой поток найден на стороннем/небезопасном адресе (${host ?: "?"}) — он не добавлен; доступно только внешнее воспроизведение.")
        } else notes.add("Прямой поток (m3u8/mpd/mp4) в разметке страницы не найден — воспроизведение будет через официальную страницу.")
        val series = detectSeries(doc)
        if (series != null) notes.add("В разметке найдены явные номера сезонов и серий. Черновик проверит их отдельно.")
        return DetailInfo(desc, regex, host, notes, series)
    }

    /** Infer only explicit semantic groups, never number episodes by DOM position. */
    private fun detectSeries(doc: Element): JSONObject? {
        val seasonAttrs = listOf("data-season-number", "data-season")
        val episodeAttrs = listOf("data-episode-number", "data-episode")
        val seasonTitles = listOf("[data-season-title]", ".season-title")
        val episodeTitles = listOf("[data-episode-title]", ".episode-title")
        fun valid(row: Element, attr: String, min: Int) = row.attr(attr).toIntOrNull()?.let { it in min..9999 } == true
        for (sa in seasonAttrs) for (ea in episodeAttrs) {
            val groups = doc.select("[$sa]:has([$ea])").take(100)
                .filter { s -> valid(s, sa, 0) && s.select("[$ea]").any { valid(it, ea, 1) } }
            if (groups.isEmpty() || groups.size != doc.select("[$sa]").size) continue
            val rows = groups.flatMap { it.select("[$ea]").take(100).filter { ep -> valid(ep, ea, 1) } }
            if (rows.isEmpty()) continue
            fun section(attr: String, elements: List<Element>, titles: List<String>, episode: Boolean): JSONObject =
                JSONObject().put("item", "[$attr]").put("numberAttr", attr).apply {
                    titles.firstOrNull { sel -> elements.all { !it.selectFirst(sel)?.text().isNullOrBlank() } }?.let { put("title", it) }
                    if (episode && elements.all { it.`is`("a[href]") }) put("link", "a[href]")
                }
            return JSONObject().put("seasons", section(sa, groups, seasonTitles, false))
                .put("episodes", section(ea, rows, episodeTitles, true))
        }
        return null
    }

    const val STREAM_REGEX = """(https://[^"'\s<>\\]+?\.(?:m3u8|mpd|mp4)[^"'\s<>\\]*)"""

    /** Builds a Noodle SNP v1 package from the analysis. */
    fun draft(a: SiteAnalysis, detail: DetailInfo?, name: String?): JSONObject {
        val host = URI(a.pageUrl).host.lowercase(); val base = baseDomain(host)
        val o = JSONObject()
            .put("schema", "noodle.snp/1").put("id", "user." + base.replace('.', '-')).put("name", name?.takeIf { it.isNotBlank() } ?: a.title.ifBlank { base }.take(60))
            .put("version", "1.0.0").put("contractVersion", "1.0").put("homepage", "https://$host/")
            .put("domains", JSONArray(listOf(base))).put("languages", JSONArray(listOf(a.language))).put("kinds", JSONArray(listOf("MOVIE", "SERIES")))
            .put("minIntervalMs", 1500)
        val imgs = a.posterHosts.filter { baseDomain(it) != base }.map { baseDomain(it) }.distinct()
        if (imgs.isNotEmpty()) o.put("imageDomains", JSONArray(imgs))
        fun sel(url: String) = JSONObject().put("url", url).put("item", a.itemSelector ?: "article").put("link", a.linkSelector ?: "a[href]").put("title", a.titleSelector ?: "a[href]").apply {
            a.posterSelector?.let { put("poster", it) }; put("next", a.nextSelector); put("yearRegex", "((?:19|20)\\d\\d)")
        }
        o.put("list", sel(a.listUrlTemplate))
        a.searchUrlTemplate?.let { o.put("search", sel(it)) }
        detail?.descriptionSelector?.let { o.put("detail", JSONObject().put("description", it)) }
        detail?.series?.let { o.put("series", it) }
        detail?.streamRegex?.let { o.put("stream", JSONObject().put("regex", it).put("downloadable", false)) }
        return o
    }
}
