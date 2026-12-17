package pro.noodle.mobile.core.resolver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EffectiveProviderUrlTest {
    @Test fun nestedRedirectUsesEffectiveBaseAndVerifiedPageReferrer() {
        val watch = "https://catalog.example/watch/42"
        val start = "https://catalog.example/out/42"
        val provider = "https://play.example/path/sub/player.html"
        val result = ResolverPipeline.resolve(
            "<iframe src='/out/42'></iframe>", watch, "generic_html5", emptyList(),
            ResolverFetcher.withEffectiveUrl { url ->
                if (url == start) ResolverDocument("<video src='../Movie.mp4'></video>", provider) else null
            },
        )
        val stream = "https://play.example/path/Movie.mp4"
        assertTrue(result.sources.any { it.url == stream })
        assertEquals(provider, result.mediaReferrers[stream])
        assertEquals(provider, result.playerPageUrl)
        assertFalse(result.sources.any { "catalog.example" in it.url })
    }

    @Test fun redirectedManifestUsesEffectiveCdnButPreservesThePlayerReferrer() {
        val watch = "https://play.example/page/1"
        val result = ResolverPipeline.resolve(
            "<video src='/stream/master.m3u8'></video>", watch, "generic_html5", emptyList(),
            ResolverFetcher.withEffectiveUrl { url ->
                if (url == "https://play.example/stream/master.m3u8") ResolverDocument(
                    "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=300000,RESOLUTION=640x360\nchild.m3u8\n",
                    "https://cdn.example/current/manifest/master.m3u8",
                ) else null
            },
        )
        val child = "https://cdn.example/current/manifest/child.m3u8"
        assertTrue(result.sources.any { it.url == child })
        assertEquals(watch, result.mediaReferrers[child])
    }

    @Test fun legacyBodyOnlyFetcherKeepsCompatibility() {
        val watch = "https://catalog.example/watch/42"
        val result = ResolverPipeline.resolve(
            "<iframe src='/out/42'></iframe>", watch, "generic_html5", emptyList(),
            ResolverFetcher { url -> if (url.endsWith("/out/42")) "<video src='clip.mp4'></video>" else null },
        )
        assertEquals("https://catalog.example/out/42", result.mediaReferrers["https://catalog.example/out/clip.mp4"])
    }

    @Test fun repeatedAliasToSameDocumentDoesNotWalkRedirectCycle() {
        var fetches = 0
        val watch = "https://catalog.example/watch/42"
        val result = ResolverPipeline.resolve(
            "<iframe src='/out/42'></iframe>", watch, "generic_html5", emptyList(),
            ResolverFetcher.withEffectiveUrl {
                fetches++
                ResolverDocument("<iframe src='/out/42'></iframe>", watch)
            },
        )
        assertEquals(1, fetches)
        assertTrue(result.sources.isEmpty())
    }
}
