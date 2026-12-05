package pro.noodle.cinema.runtime

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import pro.noodle.cinema.FakeFetcher
import pro.noodle.cinema.adapters.contract.*
import pro.noodle.cinema.adapters.runtime.*
import pro.noodle.cinema.studio.SiteAnalyzer
import pro.noodle.cinema.studio.checkStudioPackage

internal const val SERIES_HOST = "https://series.example"
internal const val SERIES_ITEMS = """<article><a href="/film">Отдельный фильм</a></article>
    <article><a href="/show">Синий берег</a></article>"""
internal const val SERIES_DETAIL = """<h1>Синий берег</h1>
    <section data-season="2"><h2 class="season-title">Второй сезон</h2>
      <a data-episode="2" href="/watch/s2e2"><span class="episode-title">Встреча</span></a>
      <a data-episode="1" href="/watch/s2e1"><span class="episode-title">Возвращение</span></a></section>
    <section data-season="1"><h2 class="season-title">Первый сезон</h2>
      <a data-episode="1" href="/watch/s1e1"><span class="episode-title">Начало</span></a></section>"""

internal fun seriesPackage() = JSONObject("""{
  "schema":"noodle.snp/1","id":"demo.series","name":"Пример сериалов","contractVersion":"1.0",
  "homepage":"$SERIES_HOST/","domains":["series.example"],"kinds":["MOVIE","SERIES"],
  "list":{"url":"$SERIES_HOST/catalog","item":"article","link":"a","title":"a"},
  "series":{
    "seasons":{"item":"section[data-season]","numberAttr":"data-season","title":".season-title"},
    "episodes":{"item":"[data-episode]","numberAttr":"data-episode","title":".episode-title","link":"a[href]"}
  }}""")

class SnpSeriesTest {
    private fun parse(json: JSONObject = seriesPackage()) = SnpImporter.parse(json.toString().toByteArray())
    private fun pages(detail: String = SERIES_DETAIL) = FakeFetcher(mapOf(
        "$SERIES_HOST/catalog" to SERIES_ITEMS, "$SERIES_HOST/film" to "<h1>Отдельный фильм</h1>", "$SERIES_HOST/show" to detail))
    private fun adapter(detail: String = SERIES_DETAIL) = DeclarativeAdapter(parse(), pages(detail))

    @Test fun explicitRowsAreSortedAndKeepTheirCorrectSeason() = runBlocking {
        val a = adapter()
        assertTrue(a.manifest.capabilities.containsAll(setOf(Capability.SEASONS, Capability.EPISODES)))
        val seasons = a.getSeasons("/show").valueOrNull()!!
        assertEquals(listOf(1, 2), seasons.map { it.number })
        assertEquals("Второй сезон", seasons[1].title)
        val eps = a.getEpisodes("/show", seasons[1].id).valueOrNull()!!
        assertEquals(listOf("Возвращение", "Встреча"), eps.map { it.title })
        assertEquals(listOf(2, 2), eps.map { it.seasonNumber })
        assertEquals(ContentKind.SERIES, a.getDetails("/show").valueOrNull()!!.item.kind)
        assertNull(a.getDetails("/film").valueOrNull()!!.item.kind)
    }

    @Test fun selectedEpisodeUsesOnlyItsExactOfficialPage() = runBlocking {
        val a = adapter()
        val p = a.getPlaybackOptions(PlaybackRequest("/show", 2, 2)).valueOrNull()!!.options.single() as PlaybackOption.External
        assertEquals("$SERIES_HOST/watch/s2e2", p.url)
        assertTrue(p.browserOnly)
        assertTrue(a.getPlaybackOptions(PlaybackRequest("/show", 1, 2)) is AdapterResult.Unsupported)
        assertTrue(a.getPlaybackOptions(PlaybackRequest("/show", 2, 2, "wrong")) is AdapterResult.Unsupported)
        val foreign = adapter(SERIES_DETAIL.replace("/watch/s2e2", "https://elsewhere.example/s2e2"))
        assertTrue(foreign.getPlaybackOptions(PlaybackRequest("/show", 2, 2)) is AdapterResult.Unsupported)
    }

    @Test fun separateSeasonPageMustStayOnTheExactOrigin() = runBlocking {
        val json = seriesPackage()
        json.getJSONObject("series").getJSONObject("seasons").put("link", "a.season")
        val detail = """<section data-season="1"><a class="season" href="/show/s1">Сезон</a></section>
            <section data-season="2"><a class="season" href="https://sub.series.example/s2">Чужой сезон</a></section>"""
        val proxy = FakeFetcher(mapOf("$SERIES_HOST/show" to detail,
            "$SERIES_HOST/show/s1" to """<a data-episode="3" href="/watch/3">Третья серия</a>"""))
        val a = DeclarativeAdapter(parse(json), proxy)
        assertEquals(3, a.getEpisodes("/show", "s1").valueOrNull()!!.single().number)
        assertTrue(a.getEpisodes("/show", "s2") is AdapterResult.Failure)
        assertTrue(proxy.requested.none { "sub.series" in it })
    }

    @Test fun seriesCanBeOmittedButMalformedConfigsAreRejected() {
        val old = seriesPackage().also { it.remove("series") }
        assertNull(parse(old).series)
        val bad = seriesPackage()
        bad.getJSONObject("series").getJSONObject("episodes").put("numberAttr", "data=number")
        assertTrue(runCatching { parse(bad) }.exceptionOrNull() is SnpException)
    }

    @Test fun studioLearnsExplicitNumbersAndChecksCatalogWithoutStartingPlayer() = runBlocking {
        val detail = SiteAnalyzer.analyzeDetail(SERIES_DETAIL, "$SERIES_HOST/show")
        assertNotNull(detail.series)
        assertNull(SiteAnalyzer.analyzeDetail("<a href='/watch'>4032 просмотров</a>", "$SERIES_HOST/show").series)
        val spec = parse(seriesPackage().put("series", detail.series))
        val log = checkStudioPackage(spec, DeclarativeAdapter(spec, pages())).lines
        assertTrue(log.any { it.contains("Сезоны «Синий берег»: найдено 2") })
        assertTrue(log.any { it.contains("Серии, сезон 2: 2") })
        assertTrue(log.any { it.contains("Воспроизведение не запускалось") })
    }

    @Test fun studioDoesNotMarkBrokenSeriesSchemaHealthy() = runBlocking {
        val spec = parse()
        val missing = checkStudioPackage(spec, DeclarativeAdapter(spec, pages("<h1>Сериал</h1>")))
        assertEquals("degraded", missing.status)
        assertTrue(missing.lines.any { it.contains("Сезоны: не подтверждены") })
    }
}
