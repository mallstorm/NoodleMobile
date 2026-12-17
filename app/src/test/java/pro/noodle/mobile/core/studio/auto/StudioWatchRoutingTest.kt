package pro.noodle.mobile.core.studio.auto

import org.junit.Assert.assertEquals
import org.junit.Test

class StudioWatchRoutingTest {
    private val home = "catalog.example"
    private val watch = "https://www.catalog.example/watch/42"

    @Test fun crossSiteWatchRedirectReportsOnlyItsHost() {
        assertEquals("player.example", StudioWatchRouting.externalHost(home, watch, "https://player.example/video?id=session"))
        assertEquals("catalog.example.other", StudioWatchRouting.externalHost(home, watch, "https://catalog.example.other/view"))
    }

    @Test fun canonicalAndUnvalidatedRoutesDoNotCount() {
        assertEquals("", StudioWatchRouting.externalHost(home, watch, "https://m.catalog.example/watch/42"))
        assertEquals("", StudioWatchRouting.externalHost(home, "https://somewhere.example/watch/42", "https://player.example/video"))
        assertEquals("", StudioWatchRouting.externalHost(home, watch, "http://player.example/video"))
        assertEquals("", StudioWatchRouting.externalHost(home, watch, "https://catalog.example@player.example/video"))
    }

    @Test fun onlyConsistentEvidenceStopsTheAutomaticRetry() {
        assertEquals(listOf("first.example", "second.example"), StudioWatchRouting.unverifiedHosts(
            listOf(false to "second.example", false to "first.example", false to "second.example"),
        ))
        assertEquals(emptyList<String>(), StudioWatchRouting.unverifiedHosts(listOf(false to "first.example")))
        assertEquals(emptyList<String>(), StudioWatchRouting.unverifiedHosts(listOf(false to "first.example", false to "")))
        assertEquals(emptyList<String>(), StudioWatchRouting.unverifiedHosts(listOf(false to "first.example", true to "second.example")))
    }
}
