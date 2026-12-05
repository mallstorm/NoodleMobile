package pro.noodle.cinema.playback

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import pro.noodle.cinema.FakeFetcher
import pro.noodle.cinema.adapters.contract.StreamFormat
import java.io.IOException

class NativeMediaTest {
    private val domains = setOf("series.example", "media.example")
    private val page = "https://series.example/episode/3"
    private val safeHls = "#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:5,\nsegment.ts\n#EXT-X-ENDLIST"
    private val keyed = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXTINF:5,\nsegment.ts"
    private val mp4Header = "\u0000\u0000\u0000\u0018ftypmp42\u0000\u0000\u0000\u0000mp42isom"

    private fun response(request: Request, body: String, mime: String, code: Int = 200) =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
            .header("Content-Type", mime).body(body.toResponseBody(mime.toMediaType())).build()

    @Test fun exactEpisodePublishesAPlayableAdaptiveUrl() = runBlocking {
        val hits = mutableListOf<String>()
        val base = OkHttpClient.Builder().addInterceptor { c ->
            hits += c.request().url.toString()
            assertEquals(page, c.request().header("Referer"))
            response(c.request(), safeHls, "application/vnd.apple.mpegurl")
        }.build()
        // The resolver pins allowed domains; test content uses the same production checks before a synthetic transport.
        val html = FakeFetcher(mapOf(page to """<video><source src="https://media.example/episode-3.m3u8"></video>"""))
        val result = NativeMedia.resolve(base, html, page, domains, "auto")
        assertEquals(StreamFormat.HLS, result?.format)
        assertEquals("https://media.example/episode-3.m3u8", result?.url)
        assertEquals(listOf(page), html.requested)
        assertEquals(listOf("https://media.example/episode-3.m3u8"), hits)
    }

    @Test fun hlsMustBeClearAndDashMustNotDeclareProtection() {
        assertTrue(NativeMedia.isClearManifest(StreamFormat.HLS, safeHls))
        assertFalse(NativeMedia.isClearManifest(StreamFormat.HLS, keyed))
        assertFalse(NativeMedia.isClearManifest(StreamFormat.HLS, "<html>Войдите</html>"))
        assertTrue(NativeMedia.isClearManifest(StreamFormat.DASH, "<?xml version=\"1.0\"?><MPD></MPD>"))
        assertFalse(NativeMedia.isClearManifest(StreamFormat.DASH, "<MPD><ContentProtection/></MPD>"))
    }

    @Test fun rejectsForeignHostsPreviewsAndScriptOnlyPlayers() {
        val html = """<video src="https://other.invalid/main.mp4"></video>
            <div data-preview><video src="/prelude.mp4"></video></div>
            <video src="/preview.mp4"></video>
            <script>const file='https://media.example/hidden.mp4'</script>
            <iframe src="https://media.example/player"></iframe>"""
        assertTrue(NativeMedia.declared(html, page, domains).isEmpty())
    }

    @Test fun playerNetworkRejectsForeignSegmentsAndEncryptedChildPlaylist() {
        val seen = mutableListOf<String>()
        val base = OkHttpClient.Builder().addInterceptor { c ->
            seen += c.request().url.toString()
            response(c.request(), keyed, "application/vnd.apple.mpegurl")
        }.build()
        val net = NativeMedia.client(base, domains)
        val foreign = Request.Builder().url("https://foreign.invalid/segment.ts").build()
        assertTrue(runCatching { net.newCall(foreign).execute() }.exceptionOrNull() is IOException)
        assertTrue(seen.isEmpty())
        val nested = Request.Builder().url("https://media.example/child.m3u8").build()
        assertTrue(runCatching { net.newCall(nested).execute() }.exceptionOrNull() is IOException)
        assertEquals(1, seen.size)
    }

    @Test fun supportedPublicMp4CanBePassedDirectlyButNotAnHtmlLoginPage() = runBlocking {
        val fetcher = FakeFetcher(emptyMap())
        val base = OkHttpClient.Builder().addInterceptor { c ->
            val good = c.request().url.encodedPath == "/episode.mp4"
            response(c.request(), if (good) mp4Header else "<html>Login</html>", if (good) "video/mp4" else "text/html")
        }.build()
        assertEquals(StreamFormat.MP4, NativeMedia.resolve(base, fetcher, "https://media.example/episode.mp4", domains, "auto")?.format)
        assertNull(NativeMedia.resolve(base, fetcher, "https://media.example/login.mp4", domains, "auto"))
        assertTrue(fetcher.requested.isEmpty())
    }
}
