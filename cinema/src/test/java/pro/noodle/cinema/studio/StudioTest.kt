package pro.noodle.cinema.studio

import org.junit.Assert.*
import org.junit.Test
import pro.noodle.cinema.adapters.runtime.SnpImporter
import pro.noodle.cinema.core.net.RobotsRules
import pro.noodle.cinema.monitor.FingerprintMath
import pro.noodle.cinema.monitor.FingerprintStatus

class StudioTest {
    private fun card(i: Int) = """<div class="card"><a href="/film/$i/"><img src="https://img.example.com/p$i.jpg"></a><h3><a href="/film/$i/">Фильм номер $i 2020</a></h3></div>"""
    private val page = """<html lang="ru"><head><title>Кино Тест</title><meta name="generator" content="WordPress 6"></head><body>
        <nav><ul><li><a href="/a">a</a></li></ul></nav>
        <form method="get" action="https://example.com/"><input type="search" name="s"><input type="hidden" name="post_type" value="movie"></form>
        <main>${(1..8).joinToString("") { card(it) }}</main>
        <a class="next" href="https://example.com/page/2/">next</a></body></html>"""

    @Test fun robotsLongestMatchAndWildcards() {
        val r = RobotsRules.parse("User-agent: *\nDisallow: /private\nAllow: /private/open\nDisallow: /*.json$\n")
        assertFalse(r.allowed("/private/x")); assertTrue(r.allowed("/private/open/y")); assertFalse(r.allowed("/a/b.json")); assertTrue(r.allowed("/a/b.html"))
    }

    @Test fun robotsSpecificAgentWins() {
        val r = RobotsRules.parse("User-agent: *\nDisallow:\n\nUser-agent: NoodleMobilePro\nDisallow: /\n")
        assertFalse(r.allowed("/anything"))
        assertTrue(RobotsRules.parse("User-agent: *\nDisallow:\n").allowed("/x"))
        assertFalse(RobotsRules.disallowAll("x").allowed("/"))
    }

    @Test fun analyzerFindsCardsSearchAndPagination() {
        val a = SiteAnalyzer.analyze(page, "https://example.com/films/")
        assertEquals("div.card", a.itemSelector); assertEquals(8, a.itemCount)
        assertEquals("https://example.com/page/{page}/", a.listUrlTemplate)
        assertTrue(a.searchUrlTemplate!!.contains("s={q}") && a.searchUrlTemplate!!.contains("post_type=movie"))
        assertEquals("img", a.posterSelector); assertEquals("ru", a.language); assertTrue(a.samples.first().title.startsWith("Фильм"))
    }

    @Test fun draftIsValidSnpAndRespectsDomains() {
        val a = SiteAnalyzer.analyze(page, "https://example.com/films/")
        val json = SiteAnalyzer.draft(a, DetailInfo(".description", SiteAnalyzer.STREAM_REGEX, "cdn.example.com", emptyList()), null).toString()
        val spec = SnpImporter.parse(json.toByteArray())
        assertEquals(setOf("example.com"), spec.manifest.domains); assertEquals("user.example-com", spec.manifest.id)
        assertNotNull(spec.list); assertNotNull(spec.search); assertNotNull(spec.stream)
        assertTrue(spec.manifest.imageDomains.contains("img.example.com") || spec.manifest.domains.contains("example.com"))
    }

    @Test fun detailAnalysisRejectsForeignStreamHost() {
        val d = SiteAnalyzer.analyzeDetail("""<p>x</p><script>var u="https://video.other-cdn.net/a/master.m3u8";</script>""", "https://example.com/film/1/")
        assertNull(d.streamRegex)
        val ok = SiteAnalyzer.analyzeDetail("""<script>var u="https://s.example.com/a/master.m3u8?t=1";</script>""", "https://example.com/film/1/")
        assertNotNull(ok.streamRegex)
        assertEquals("https://s.example.com/a/master.m3u8?t=1", Regex(ok.streamRegex!!).find("\"https://s.example.com/a/master.m3u8?t=1\"")!!.groupValues[1])
    }

    @Test fun fingerprintScoring() {
        val a = FingerprintMath.metrics("<div class='a'><a href='/'>x</a></div>")
        assertEquals(a.hash, FingerprintMath.metrics("<div class='a'><a href='/'>y</a></div><!-- c -->").hash)
        val b = FingerprintMath.metrics("<section class='z'><video></video><form></form><img></section>")
        val score = FingerprintMath.score(a, b)
        assertEquals(FingerprintStatus.CRITICAL_CHANGE, FingerprintMath.classify(score))
        assertEquals(FingerprintStatus.MINOR_CHANGE, FingerprintMath.classify(0.05)); assertEquals(FingerprintStatus.MAJOR_CHANGE, FingerprintMath.classify(0.2))
    }
}

class StudioAgentTest {
    @Test fun extractsJsonActionFromFencedReply() {
        val a = StudioAiRouter.extractJsonObject("Думаю...\n```json\n{\"tool\":\"fetch\",\"args\":{\"url\":\"https://example.com/\"}}\n```")
        assertEquals("fetch", org.json.JSONObject(a!!).getString("tool"))
    }
    @Test fun providersMatchOriginalFive() {
        assertEquals(listOf("Без AI", "Kilo Code", "Cline", "ChatGPT", "Grok"), StudioAiProvider.entries.map { it.title })
    }
}
