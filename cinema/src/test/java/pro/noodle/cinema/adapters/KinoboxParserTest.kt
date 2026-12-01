package pro.noodle.cinema.adapters

import org.junit.Assert.*
import org.junit.Test
import pro.noodle.cinema.*
import pro.noodle.cinema.adapters.contract.*
import pro.noodle.cinema.adapters.kinobox.*
import pro.noodle.cinema.core.net.EmbeddedJson

class KinoboxParserTest {
    @Test fun rscChunksAreConcatenatedAndUnescaped() {
        val t = EmbeddedJson.extractRsc(nextPage("", "a\"b", "{\"x\":1}"))
        assertEquals("a\"b{\"x\":1}", t)
    }

    @Test fun listUsesHtmlOrderDedupesAndMergesRscMetadata() {
        val l = KinoboxParser.parseList(KB_LIST_HTML, "movies", 2, 24)
        assertEquals(listOf("movie/1-1-2011", "tv/rik-i-morti-2013", "tv/bez-nazvaniya-2026"), l.items.map { it.contentId })
        val a = l.items[0]
        assertEquals("1+1", a.title); assertEquals("Intouchables", a.originalTitle); assertEquals(2011, a.year)
        assertEquals(8.5, a.rating!!, 0.0); assertEquals(ContentKind.MOVIE, a.kind)
        assertEquals("https://kinobox.io/api/img/tmdb/w342/a.jpg", a.posterUrl)
        assertEquals(listOf("movies"), a.categoryIds)
        assertEquals("tmdb_movie:77338", a.externalIds["key"])
        assertEquals(ContentKind.SERIES, l.items[1].kind)
        assertEquals("Untitled", l.items[2].title) // blank title falls back to the original title
        assertEquals(2, l.page); assertEquals(60, l.total); assertTrue(l.hasNext)
        assertFalse(l.items.any { it.contentId.contains("carousel") })
    }

    @Test fun listOnLastPageHasNoNext() {
        val html = nextPage("""<a href="/movie/x-2020">X</a>""", """{"slug":"x-2020","kind":"movie","title":"X"},"page":3,"total":60""")
        assertFalse(KinoboxParser.parseList(html, null, 3, 24).hasNext) // 3*24 >= 60 and no page=4 link
    }

    @Test fun emptyOrBrokenPageGivesEmptyList() {
        val l = KinoboxParser.parseList("<html><body>nothing</body></html>", null, 1, 24)
        assertTrue(l.items.isEmpty()); assertFalse(l.hasNext)
    }

    @Test fun genresFromAnchors() {
        val g = KinoboxParser.parseGenres(KB_LIST_HTML)
        assertEquals(listOf(SourceGenre("drama", "Драма")), g)
    }

    @Test fun seriesDetailWithSeasonsEpisodesPeopleAndVoiceovers() {
        val d = KinoboxParser.parseDetail(nextPage("", KB_TV_RSC), "tv/rik-i-morti-2013")!!
        val i = d.details.item
        assertEquals("Рик и Морти", i.title); assertEquals("Rick and Morty", i.originalTitle)
        assertEquals(2013, i.year); assertEquals(ContentKind.SERIES, i.kind)
        assertEquals(listOf("Комедия", "Фантастика"), i.genres); assertEquals(listOf("США"), i.countries)
        assertEquals("tmdb_tv:60625", i.externalIds["key"]); assertEquals("60625", i.externalIds["tmdb"])
        assertEquals(23, d.details.runtimeMin); assertEquals("18+", d.details.ageRating)
        assertEquals(8.8, d.details.ratings["Кинопоиск"]!!, 0.0)
        assertEquals("https://kinobox.io/api/img/tmdb/w1280/bd.jpg", d.details.backdropUrl)
        assertEquals("FullHD", d.details.quality)
        assertEquals(listOf("ColdFilm", "RuDub"), d.details.voiceovers.map { it.name }) // blank voiceover dropped
        assertTrue(d.details.people.any { it.name == "Джастин Ройланд" && it.role == "actor" })
        assertEquals(2, d.seasons.size); assertEquals(11, d.seasons[0].episodeCount)
        assertEquals(java.time.LocalDate.of(2013, 12, 2), d.seasons[0].airDate)
        val init = d.initialSeason!!
        assertEquals(2, init.seasonNumber); assertEquals(2, init.episodes.size)
        assertEquals("Рик-потенциал", init.episodes[0].title)
        assertEquals("Серия 2", init.episodes[1].title) // blank episode name gets a neutral label
        assertEquals(java.time.LocalDate.of(2015, 8, 2), init.episodes[1].airDate)
        assertEquals("ColdFilm", init.episodes[0].voiceover)
    }

    @Test fun detailWithoutRscFallsBackToHtmlMeta() {
        val html = """<html><head><meta property="og:title" content="Фильм (2020) — смотреть онлайн"><meta name="description" content="Описание"></head><body><main><h1>Фильм</h1></main></body></html>"""
        val d = KinoboxParser.parseDetail(html, "movie/film-2020")!!
        assertEquals("Фильм", d.details.item.title); assertEquals("Описание", d.details.description); assertEquals(2020, d.details.item.year)
        assertTrue(d.seasons.isEmpty()); assertNull(d.initialSeason)
    }

    @Test fun garbageDetailReturnsNullNotCrash() {
        assertNull(KinoboxParser.parseDetail("<html></html>", "movie/x"))
    }
}
