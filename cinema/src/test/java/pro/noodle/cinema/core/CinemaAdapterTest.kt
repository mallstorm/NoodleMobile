package pro.noodle.cinema.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class CinemaAdapterTest {
    private val source = SeasonVarAdapter.SOURCE
    private val parser = SourceDiscovery(source)
    private val html = """
        <form action="/find" method="post"><input type="hidden" name="scope" value="all"><input name="q" type="search"></form>
        <div>2024 <a href="/serial-12-Test.html" title="Тест 1 сезон"><img src="/poster.jpg"></a></div>
        <a href="/serial-12-Test.html">Тест 1 сезон</a>
        <a href="https://other.example/serial-13-No.html">Чужой домен</a>
    """.trimIndent()
    @Test fun discoversCardsAndSearchWithoutEndpointConfiguration() {
        val page = parser.inspect(html, source.origin)
        assertEquals(1, page.titles.size)
        assertEquals("Тест 1 сезон", page.titles.single().name)
        assertEquals(Category.SERIES, page.titles.single().category)
        assertEquals(2024, page.titles.single().year)
        val route = requireNotNull(page.search)
        assertEquals("https://seasonvar.ru/find", route.url)
        assertEquals("POST", route.method)
        assertEquals("all", route.fields["scope"])
    }
    @Test fun rejectsUntrustedAndDowngradeUrls() {
        listOf("http://seasonvar.ru/", "https://evil.example/", "javascript:alert(1)", "https://seasonvar.ru@evil.example/",
            "https://seasonvar.ru:8443/", "https://user:password@seasonvar.ru/", "//evil.example/serial-1.html").forEach {
            assertNull(it, parser.trustedUrl(it))
        }
        assertEquals("https://seasonvar.ru/serial-1.html", parser.trustedUrl("/serial-1.html"))
    }
    @Test fun unknownCategoryDoesNotBecomeFilm() {
        assertNull(Category.classify("какой-то текст"))
        assertEquals(Category.ANIME, Category.classify("сериал аниме"))
        assertEquals(Category.DORAMA, Category.classify("Дорама сериал"))
    }
    @Test fun filtersComposeWithoutLosingCategory() {
        val title = parser.inspect(html, source.origin).titles.single()
        assertTrue(CatalogQuery("тест", Category.SERIES, 2024).accepts(title))
        assertFalse(CatalogQuery("тест", Category.FILM, 2024).accepts(title))
        assertFalse(CatalogQuery(year = 2023).accepts(title))
        assertFalse(CatalogQuery(genre = "Драма").accepts(title))
    }
    @Test fun normalizesSeasonsEpisodesAndTranslations() {
        val title = parser.inspect(html, source.origin).titles.single()
        val detail = parser.details(title, html + """
            <div itemprop="description">Описание</div>
            <a href="/episode/1" data-episode="1">Серия 1</a>
            <select name="translation"><option value="original">Оригинал</option></select>
        """)
        assertEquals("Описание", detail.title.description)
        assertEquals(1, detail.seasons.first().number)
        assertEquals(1, detail.seasons.flatMap { it.episodes }.single().number)
        assertEquals("original", detail.translations.single().id)
    }
    @Test fun findsOnlyDirectStreamsWithinSourcePolicy() {
        val streams = parser.streams("""<video><source src="/v/test.m3u8" type="application/x-mpegURL"></video>
            <video src="https://evil.example/test.mp4"></video><iframe src="/player"></iframe>""", source.origin)
        assertEquals("https://seasonvar.ru/v/test.m3u8", streams.single().url)
    }
    @Test fun bothProvidersImplementSameContract() = runTest {
        val season: CinemaAdapter = SeasonVarAdapter(CinemaTransport { _, _, _ -> SourcePage(html, source.origin) })
        val kino: CinemaAdapter = KinoboxAdapter(CinemaTransport { _, _, _ -> SourcePage(
            """<a href="/films/42">Фильм</a>""", KinoboxAdapter.SOURCE.origin) })
        for (adapter in listOf(season, kino)) {
            assertTrue(adapter.discover() is CinemaResult.Success)
            val catalog = (adapter.catalog() as CinemaResult.Success).value
            assertEquals(adapter.source.id, catalog.single().id.source)
        }
    }
    @Test fun searchUsesDiscoveredRouteAndPassesQueryUnmodified() = runTest {
        val requests = mutableListOf<Triple<String, SearchRoute?, String>>()
        val adapter = SeasonVarAdapter(CinemaTransport { url, route, query ->
            requests += Triple(url, route, query); SourcePage(html, source.origin)
        })
        assertTrue(adapter.catalog(CatalogQuery("Тест & 1")) is CinemaResult.Success)
        assertEquals("https://seasonvar.ru/find", requests.last().first)
        assertEquals("q", requests.last().second!!.queryField)
        assertEquals("Тест & 1", requests.last().third)
    }
    @Test fun unavailableSourcesProduceFailureNotDemoData() = runTest {
        val adapter = KinoboxAdapter(CinemaTransport { _, _, _ -> throw DiscoveryException(FailureCode.HTTP, "HTTP 404") })
        val result = adapter.catalog()
        assertEquals(FailureCode.HTTP, (result as CinemaResult.Failure).code)
    }
    @Test fun javascriptShellIsReportedAsDiscoveryFailure() = runTest {
        val adapter = KinoboxAdapter(CinemaTransport { _, _, _ -> SourcePage("<div id='app'></div>", KinoboxAdapter.SOURCE.origin) })
        assertEquals(FailureCode.DISCOVERY, (adapter.discover() as CinemaResult.Failure).code)
    }
    @Test fun cancellationPropagates() = runTest {
        val adapter = SeasonVarAdapter(CinemaTransport { _, _, _ -> throw CancellationException("cancelled") })
        try { adapter.discover(); fail("Cancellation was swallowed") } catch (_: CancellationException) { }
    }
    @Test fun wrongSourceIdCannotResolve() = runTest {
        val adapter = SeasonVarAdapter(CinemaTransport { _, _, _ -> error("Must not fetch") })
        val result = adapter.details(TitleId("kinobox", "https://seasonvar.ru/serial-12-Test.html"))
        assertEquals(FailureCode.INVALID_URL, (result as CinemaResult.Failure).code)
    }
}
