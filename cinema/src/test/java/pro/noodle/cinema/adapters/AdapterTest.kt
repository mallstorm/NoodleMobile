package pro.noodle.cinema.adapters

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import pro.noodle.cinema.*
import pro.noodle.cinema.adapters.contract.*
import pro.noodle.cinema.adapters.kinobox.KinoboxAdapter
import pro.noodle.cinema.adapters.seasonvar.SeasonVarAdapter
import java.time.LocalDate

class AdapterTest {
    private val kb = "https://kinobox.io"
    private val sv = "https://seasonvar.ru"

    @Test fun kinoboxBrowseBuildsRealUrlsAndFiltersYear() = runTest {
        val f = FakeFetcher(mapOf("$kb/movies?page=2&genre=drama&decade=2010&sort=recent" to KB_LIST_HTML))
        val a = KinoboxAdapter(f)
        val r = a.browse(CatalogRequest(page = 2, categoryId = "movies", genreId = "drama", year = 2011, sort = SortOrder.ADDED))
        r as AdapterResult.Success
        assertEquals(listOf("movie/1-1-2011"), r.value.items.map { it.contentId })
        assertEquals("$kb/movies?page=2&genre=drama&decade=2010&sort=recent", f.requested.single())
    }

    @Test fun kinoboxGenreWithoutCategoryUsesGenrePage() = runTest {
        val f = FakeFetcher(mapOf("$kb/genre/drama" to KB_LIST_HTML))
        assertTrue(KinoboxAdapter(f).browse(CatalogRequest(genreId = "drama")) is AdapterResult.Success)
    }

    @Test fun kinoboxSearchEncodesQuery() = runTest {
        val f = FakeFetcher(mapOf("$kb/search?q=%D0%BC%D0%B0%D1%82%D1%80%D0%B8%D1%86%D0%B0" to KB_LIST_HTML))
        assertTrue(KinoboxAdapter(f).search(SearchRequest("матрица")) is AdapterResult.Success)
    }

    @Test fun kinoboxPremieresKeepOnlyCurrentOrFutureYears() = runTest {
        val f = FakeFetcher(mapOf("$kb/new" to KB_LIST_HTML))
        val r = KinoboxAdapter(f, today = { LocalDate.of(2026, 12, 1) }).getPremieres(PageRequest()) as AdapterResult.Success
        assertEquals(listOf("tv/bez-nazvaniya-2026"), r.value.items.map { it.contentId })
    }

    @Test fun kinoboxEpisodesAreUnsupportedWhenSeasonParamIgnored() = runTest {
        val f = FakeFetcher(mapOf("$kb/tv/rik-i-morti-2013?season=3" to nextPage("", KB_TV_RSC)))
        val r = KinoboxAdapter(f).getEpisodes("tv/rik-i-morti-2013", "3")
        assertTrue(r is AdapterResult.Unsupported) // page returned season 2: we do not relabel it as season 3
    }

    @Test fun kinoboxEpisodesWhenSeasonMatches() = runTest {
        val f = FakeFetcher(mapOf("$kb/tv/rik-i-morti-2013?season=2" to nextPage("", KB_TV_RSC)))
        val r = KinoboxAdapter(f).getEpisodes("tv/rik-i-morti-2013", "2") as AdapterResult.Success
        assertEquals(2, r.value.size)
    }

    @Test fun kinoboxPlaybackIsExternalPageWithEpisodeParams() = runTest {
        val f = FakeFetcher(mapOf("$kb/tv/rik-i-morti-2013" to nextPage("", KB_TV_RSC)))
        val r = KinoboxAdapter(f).getPlaybackOptions(PlaybackRequest("tv/rik-i-morti-2013", 2, 5)) as AdapterResult.Success
        val o = r.value.options.single() as PlaybackOption.External
        assertEquals("$kb/tv/rik-i-morti-2013?season=2&episode=5", o.url); assertEquals("FullHD", o.quality)
    }

    @Test fun kinoboxFailureIsTypedNotThrown() = runTest {
        val r = KinoboxAdapter(FakeFetcher(emptyMap())).browse(CatalogRequest(categoryId = "movies"))
        assertTrue(r is AdapterResult.Failure && r.error is AdapterError.SourceUnavailable)
    }

    @Test fun kinoboxParseFailureIsTyped() = runTest {
        val r = KinoboxAdapter(FakeFetcher(mapOf("$kb/tv/x" to "<html></html>"))).getDetails("tv/x")
        assertTrue(r is AdapterResult.Failure && r.error is AdapterError.ParseError)
    }

    @Test fun seasonvarOnlyRequestsAllowedPaths() = runTest {
        val f = FakeFetcher(mapOf(
            "$sv/?mode=allSeasons" to fixture("seasonvar_index.html"), "$sv/rss.php" to fixture("seasonvar_rss.xml"),
            "$sv/serial-10063-VVS_Sekrety_Superbrendov_pshjkux.html" to fixture("seasonvar_serial.html"),
        ))
        val a = SeasonVarAdapter(f)
        a.browse(CatalogRequest()); a.search(SearchRequest("сеня")); a.getLatestEpisodes(PageRequest())
        a.getDetails("10063-VVS_Sekrety_Superbrendov_pshjkux"); a.getPlaybackOptions(PlaybackRequest("10063-x"))
        val disallowed = listOf("/search", "/playls", "/ajax.php", "/autocomplete.php", "mode=top", "mode=soon", "/serialinfo/", "/jsonMark.php")
        assertTrue(f.requested.none { u -> disallowed.any { u.contains(it) } })
    }

    @Test fun seasonvarBrowseHidesSeasonContinuationsAndSearchFindsThem() = runTest {
        val a = SeasonVarAdapter(FakeFetcher(mapOf("$sv/?mode=allSeasons" to fixture("seasonvar_index.html"))))
        val b = (a.browse(CatalogRequest()) as AdapterResult.Success).value
        assertEquals(3, b.items.size); assertFalse(b.hasNext)
        val s = (a.search(SearchRequest("СЕНЯфедя")) as AdapterResult.Success).value
        assertEquals(2, s.items.size) // search sees every season page
    }

    @Test fun seasonvarIndexIsCachedWithinTtl() = runTest {
        val f = FakeFetcher(mapOf("$sv/?mode=allSeasons" to fixture("seasonvar_index.html")))
        val a = SeasonVarAdapter(f, now = { 1000L })
        a.browse(CatalogRequest()); a.search(SearchRequest("дети")); a.browse(CatalogRequest(page = 1))
        assertEquals(1, f.requested.size)
    }

    @Test fun seasonvarEmptyIndexIsParseErrorNotEmptyCatalog() = runTest {
        val a = SeasonVarAdapter(FakeFetcher(mapOf("$sv/?mode=allSeasons" to "<html><body></body></html>")))
        val r = a.browse(CatalogRequest())
        assertTrue(r is AdapterResult.Failure && r.error is AdapterError.ParseError)
    }

    @Test fun seasonvarEpisodesAreDerivedFromPublishedCounterAndFlagged() = runTest {
        val f = FakeFetcher(mapOf("$sv/serial-10064-VVS_Sekrety_Superbrendov_pshjkux-2-season.html" to fixture("seasonvar_serial.html")))
        val r = SeasonVarAdapter(f).getEpisodes("10064-VVS_Sekrety_Superbrendov_pshjkux-2-season", "2") as AdapterResult.Success
        assertEquals(3, r.value.size); assertTrue(r.value.all { it.derived && it.airDate == null && it.publishedAt == null })
    }

    @Test fun optionalMethodsReturnTypedUnsupportedNotFakeData() = runTest {
        val a = SeasonVarAdapter(FakeFetcher(emptyMap()))
        assertTrue(a.getPremieres(PageRequest()) is AdapterResult.Unsupported)
        assertTrue(a.getPopular(PageRequest()) is AdapterResult.Unsupported)
        assertTrue(a.getGenres() is AdapterResult.Unsupported)
        val k = KinoboxAdapter(FakeFetcher(emptyMap()))
        assertTrue(k.getLatestEpisodes(PageRequest()) is AdapterResult.Unsupported)
    }

    @Test fun manifestsDeclareOnlyWhatIsImplemented() {
        assertFalse(Capability.LATEST_EPISODES in KinoboxAdapter.MANIFEST.capabilities)
        assertFalse(Capability.PREMIERES in SeasonVarAdapter.MANIFEST.capabilities)
        assertFalse(Capability.PLAYBACK_DIRECT in KinoboxAdapter.MANIFEST.capabilities)
        assertEquals(CONTRACT_VERSION, KinoboxAdapter.MANIFEST.contractVersion)
    }
}
