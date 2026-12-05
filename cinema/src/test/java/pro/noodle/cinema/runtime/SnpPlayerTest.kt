package pro.noodle.cinema.runtime

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import pro.noodle.cinema.adapters.contract.*
import pro.noodle.cinema.adapters.runtime.DeclarativeAdapter
import pro.noodle.cinema.adapters.runtime.SnpImporter
import pro.noodle.cinema.core.net.HttpFetcher
import pro.noodle.cinema.core.net.HttpResponse
import pro.noodle.cinema.playback.webTarget
import pro.noodle.cinema.studio.checkStudioPackage

class SnpPlayerTest {
    private val origin = "https://example.com"
    private val spec = SnpImporter.parse("""{
        "schema":"noodle.snp/1", "id":"user.example", "name":"Example", "contractVersion":"1.0",
        "homepage":"https://example.com/", "domains":["example.com"],
        "list":{"url":"https://example.com/", "item":".card", "link":"a", "title":"a"},
        "player":{"iframe":"iframe#player[src]"}
    }""".toByteArray())
    private val domains = spec.manifest.domains

    private fun external(url: String, exact: Boolean = false, frame: Boolean = false) =
        PlaybackOption.External(url, "Example", exactEpisode = exact, officialFrame = frame)

    @Test fun webFallbackDoesNotPretendThatSeriesPageIsExactEpisode() {
        val page = external("$origin/title/1")
        assertEquals(page.url, webTarget(listOf(page), domains, episode = false)?.url)
        assertNull(webTarget(listOf(page), domains, episode = true))
        val exact = external("$origin/title/1/episode/2", exact = true)
        val iframe = external("$origin/embed/2", exact = true, frame = true)
        val result = webTarget(listOf(page, exact, iframe), domains, episode = true)
        assertEquals(iframe.url, result?.url)
        assertEquals(exact.url, result?.sourcePage)
    }

    @Test fun invalidNavigationAndForeignIframeFallBackSafely() {
        val invalid = listOf("https://example.com.evil.test/x", "http://example.com/x",
            "https://name@example.com/x", "https://example.com:8443/x", "$origin/video.m3u8")
        for (url in invalid) assertNull(url, webTarget(listOf(external(url)), domains, false))
        val page = external("$origin/title/1")
        assertEquals(page.url, webTarget(listOf(page, external("https://widget.example.com/frame", frame = true)), domains, false)?.url)
    }

    @Test fun studioSeparatesIframeEvidenceFromActualPlayback() = runBlocking {
        val adapter = adapter("""<iframe id="player" src="/embed/1"></iframe>""")
        val tested = checkStudioPackage(spec, adapter)
        assertEquals("healthy", tested.status)
        assertEquals("$origin/embed/1", tested.preview?.url)
        assertTrue(tested.lines.any { it.contains("Воспроизведение не запускалось") })
    }

    @Test fun invalidIframeDoesNotPassValidationButOfficialPageStillAvailable() = runBlocking {
        for (html in listOf(
            """<iframe id="player" src="https://outside.example.net/1"></iframe>""",
            """<iframe id="player" sandbox src="/embed/1"></iframe>""",
            """<div id="player" src="/embed/1"></div>"""
        )) {
            val tested = checkStudioPackage(spec, adapter(html))
            assertEquals("degraded", tested.status)
            assertEquals("$origin/title/1", tested.preview?.url)
        }
    }

    private fun adapter(markup: String) = DeclarativeAdapter(spec, object : HttpFetcher {
        override suspend fun get(url: String, accept: String): HttpResponse =
            HttpResponse(url, 200, "text/html", if (url == "$origin/") """<div class="card"><a href="/title/1">Example</a></div>""" else markup)
    })
}
