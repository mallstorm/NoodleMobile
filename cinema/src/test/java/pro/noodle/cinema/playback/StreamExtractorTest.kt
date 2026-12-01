package pro.noodle.cinema.playback

import org.junit.Assert.*
import org.junit.Test
import pro.noodle.cinema.adapters.contract.StreamFormat

class StreamExtractorTest {
    @Test fun findsVideoTagPlayerConfigAndTaggedQualities() {
        val html = """<video><source src="https://cdn.example.net/v/film_720.mp4" type="video/mp4"></video>
            <script>var cfg={"file":"https:\/\/cdn.example.net\/hls\/master.m3u8?t=1&e=2","poster":"x"};
            var pl="[360p]https://cdn.example.net/a360.mp4,[1080p]https://cdn.example.net/a1080.mp4";</script>
            <iframe src="https://player.example.org/embed/1"></iframe><iframe src="https://ads.doubleclick.net/x"></iframe>"""
        val e = StreamExtractor.extract(html, "https://example.com/film/1")
        val urls = e.streams.map { it.url }
        assertTrue("https://cdn.example.net/hls/master.m3u8?t=1&e=2" in urls)
        assertTrue("https://cdn.example.net/v/film_720.mp4" in urls)
        assertEquals("1080p", e.streams.first { it.url.endsWith("a1080.mp4") }.quality)
        assertEquals(listOf("https://player.example.org/embed/1"), e.iframes)
        assertFalse(e.drm)
    }

    @Test fun dropsAdsInsecureAndFlagsDrm() {
        val e = StreamExtractor.extract("""<script>a="http://x.com/a.mp4";b="https://x.com/preroll/a.mp4";c="https://x.com/trailer.m3u8";keySystem="com.widevine.alpha"</script>"""
            .replace("keySystem=", "\"keySystem\":"), "https://x.com/")
        assertTrue(e.streams.isEmpty()); assertTrue(e.drm)
    }

    @Test fun pickRespectsPreferredQuality() {
        val l = listOf(ResolvedStream("https://a/1.mp4", StreamFormat.MP4, "480p", "r"), ResolvedStream("https://a/2.mp4", StreamFormat.MP4, "1080p", "r"), ResolvedStream("https://a/3.mp4", StreamFormat.MP4, "720p", "r"))
        assertEquals("https://a/2.mp4", StreamResolver.pick(l, "auto")!!.url)
        assertEquals("https://a/3.mp4", StreamResolver.pick(l, "720p")!!.url)
        assertEquals("https://a/1.mp4", StreamResolver.pick(l, "360p")!!.url)
        assertNull(StreamResolver.pick(emptyList(), "auto"))
    }
}
