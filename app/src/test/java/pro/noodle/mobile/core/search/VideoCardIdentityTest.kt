package pro.noodle.mobile.core.search

import org.junit.Assert.*
import org.junit.Test
import pro.noodle.mobile.core.model.VideoItem

class VideoCardIdentityTest {
    private val first = "https://example.com/out1797490680613/?l=Clip-A"
    private val second = "https://example.com/out1797490680613/?l=clip-a"
    private val shared = "example.com|out1797490680613"

    @Test fun repeatedParserIdCanRepresentDifferentCardsWithoutComposeKeyCollision() {
        val a = VideoItem(id = shared, watchUrl = first, title = "First fixture")
        val b = a.copy(watchUrl = second)
        val mirrorOfA = a.copy(watchUrl = first.replace("example.com", "EXAMPLE.COM:443") + "#preview")
        assertEquals(2, listOf(a, b, mirrorOfA).distinctBy(VideoCardIdentity::displayKey).size)
        assertNotEquals(VideoCardIdentity.displayKey(a), VideoCardIdentity.displayKey(b))
        assertNotEquals(
            VideoCardIdentity.storageId("example.com", "out1797490680613", first),
            VideoCardIdentity.storageId("example.com", "out1797490680613", second),
        )
    }
    @Test fun preservesOldVideoIdentityAndDoesNotModifyOpaqueUrls() {
        assertEquals("portal|AbC", VideoCardIdentity.storageId("portal", "AbC", "https://example.com/videos/AbC?utm_source=foo"))
        assertEquals(first, VideoCardIdentity.normalizedWatch(first + "#preview"))
        assertTrue(VideoCardIdentity.storageId("example.com", "out1797490680613", first).startsWith("example.com|route|"))
    }

    @Test fun dottedVideoPathsDoNotCollapseEvenWithTheSameParserId() {
        val a = "https://example.com/video.Ab12/_"
        val b = "https://example.com/video.Ab13/_"
        val aWithSlug = "https://example.com/video.Ab12/readable-title"
        fun id(url: String) = VideoCardIdentity.storageId("demo", "video", url)
        assertNotEquals(id(a), id(b))
        assertEquals(id(a), id(aWithSlug))
        assertEquals(id(a), VideoCardIdentity.storageId("demo", "_", a))
    }
}
