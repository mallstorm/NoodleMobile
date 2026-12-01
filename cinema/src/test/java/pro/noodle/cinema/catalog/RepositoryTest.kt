package pro.noodle.cinema.catalog

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import pro.noodle.cinema.adapters.contract.*
import pro.noodle.cinema.catalog.repository.CatalogFilter
import pro.noodle.cinema.catalog.repository.CatalogRepository
import pro.noodle.cinema.catalog.repository.CatalogSort
import pro.noodle.cinema.data.CinemaDatabase
import pro.noodle.cinema.data.SourceEntity
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RepositoryTest {
    private lateinit var db: CinemaDatabase
    private lateinit var repo: CatalogRepository
    private var now = 1_000L
    private val kb = "cinema.kinobox"; private val sv = "cinema.seasonvar"

    @Before fun setUp() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, CinemaDatabase::class.java).allowMainThreadQueries().build()
        repo = CatalogRepository(db) { now++ }
        repo.bootstrap()
        db.sources().upsertSource(SourceEntity(kb)); db.sources().upsertSource(SourceEntity(sv))
        repo.saveSourceCategories(kb, listOf(
            SourceCategory("movies", "Фильмы"), SourceCategory("series", "Сериалы"), SourceCategory("anime", "Аниме"),
            SourceCategory("new", "Новинки", CategoryKind.COLLECTION), SourceCategory("sport", "Спортивные трансляции")))
        repo.saveSourceCategories(sv, listOf(SourceCategory("series", "Сериалы")))
    }

    @After fun tearDown() { db.close() }

    private fun kbItem(slug: String, title: String, year: Int?, kind: ContentKind = ContentKind.MOVIE, cats: List<String> = listOf("movies"),
                       orig: String? = null, rating: Double? = null, key: String? = null, genres: List<String> = emptyList(), countries: List<String> = emptyList()) =
        SourceItem(kb, "${if (kind == ContentKind.SERIES) "tv" else "movie"}/$slug", title, orig, kind, year, "https://kinobox.io/p/$slug.jpg", rating, cats, genres, countries,
            "https://kinobox.io/$slug", key?.let { mapOf("key" to it) } ?: emptyMap())

    private fun svItem(id: String, title: String, season: Int = 1, year: Int? = null) = SourceItem(sv, id, title, null, ContentKind.SERIES, year, null, null,
        listOf("series"), emptyList(), emptyList(), "https://seasonvar.ru/serial-$id.html", mapOf("sv.season" to season.toString(), "sv.id" to id.substringBefore('-')))

    @Test fun ingestStoresItemsAndConfirmedCategoriesOnlyThroughRealMappings() = runBlocking {
        repo.ingest(kb, listOf(kbItem("a-2020", "Альфа", 2020), kbItem("b-2021", "Бета", 2021, cats = listOf("sport"))))
        val all = repo.catalog(CatalogFilter(sort = CatalogSort.TITLE), 1, 10)
        assertEquals(listOf("Альфа", "Бета"), all.map { it.title })
        val movies = repo.catalog(CatalogFilter(categoryId = "movies"), 1, 10)
        assertEquals(listOf("Альфа"), movies.map { it.title })
        // "Спортивные трансляции" became a dynamic category, not a global one, and the item is linked to it.
        val dyn = db.taxonomy().categoriesNow().first { it.origin == kb }
        assertEquals("x.kinobox.спортивные-трансляции", dyn.id)
        assertEquals(listOf("Бета"), repo.catalog(CatalogFilter(categoryId = dyn.id), 1, 10).map { it.title })
        // COLLECTION kinds never become categories.
        assertTrue(db.taxonomy().categoriesNow().none { it.title == "Новинки" })
    }

    @Test fun sameWorkFromTwoSourcesIsOneGlobalCardWithBothSources() = runBlocking {
        repo.ingest(kb, listOf(kbItem("rik-2013", "Рик и Морти", 2013, ContentKind.SERIES, listOf("series"), key = "tmdb_tv:60625", orig = "Rick and Morty")))
        // second source reports the same verified external id
        val other = svItem("50-Rik", "Рик и Морти (SV)", 1, 2013).copy(externalIds = mapOf("key" to "tmdb_tv:60625"))
        repo.ingest(sv, listOf(other))
        val list = repo.catalog(CatalogFilter(), 1, 10)
        assertEquals(1, list.size)
        val sources = repo.sourcesOf(list[0].id)
        assertEquals(setOf(kb, sv), sources.map { it.sourceId }.toSet())
        assertEquals("ext:tmdb_tv", sources.first { it.sourceId == sv }.mergeReason)
    }

    @Test fun sameTitleWithoutVerifiedIdentityStaysSeparate() = runBlocking {
        repo.ingest(kb, listOf(kbItem("dune-1984", "Дюна", 1984, orig = "Dune"), kbItem("dune-2021", "Дюна", 2021, orig = "Dune")))
        assertEquals(2, repo.catalog(CatalogFilter(), 1, 10).size)
    }

    @Test fun detailsRevealingOriginalAndYearMergeAndUnmergeIsReversible() = runBlocking {
        repo.ingest(kb, listOf(kbItem("matrix-1999", "Матрица", 1999, orig = "The Matrix")))
        repo.ingest(sv, listOf(svItem("77-Matrix", "Матрица")))
        assertEquals(2, repo.catalog(CatalogFilter(), 1, 10).size) // no year known for the SV record yet
        val detail = ContentDetails(svItem("77-Matrix", "Матрица", 1, 1999).copy(kind = ContentKind.MOVIE, originalTitle = "The Matrix", genres = listOf("фантастика")), description = "Описание")
        val cid = repo.ingestDetails(sv, detail)
        val after = repo.catalog(CatalogFilter(), 1, 10)
        assertEquals(1, after.size); assertEquals(cid, after[0].id)
        assertEquals(2, repo.sourcesOf(cid).size)
        // user disagrees → split, and it must not merge again on the next refresh
        val newId = repo.unmerge(sv, "77-Matrix")!!
        assertNotEquals(cid, newId)
        assertEquals(2, repo.catalog(CatalogFilter(), 1, 10).size)
        repo.ingestDetails(sv, detail)
        assertEquals(2, repo.catalog(CatalogFilter(), 1, 10).size)
    }

    @Test fun mergeKeepsUserLibraryOnTheSurvivingContent() = runBlocking {
        repo.ingest(kb, listOf(kbItem("matrix-1999", "Матрица", 1999, orig = "The Matrix")))
        val svId = repo.ingest(sv, listOf(svItem("77-Matrix", "Матрица")))[0]
        repo.toggleLibrary(svId, "favorite", true)
        val cid = repo.ingestDetails(sv, ContentDetails(svItem("77-Matrix", "Матрица", 1, 1999).copy(kind = ContentKind.MOVIE, originalTitle = "The Matrix")))
        assertEquals(2, repo.sourcesOf(cid).size)
        assertEquals(listOf(cid), db.user().libraryIds("favorite"))
        assertNotNull(repo.content(cid))
    }

    @Test fun seasonContinuationsAreHiddenFromCatalogButSearchable() = runBlocking {
        repo.ingest(sv, listOf(svItem("1-Show", "Шоу"), svItem("2-Show-2-season", "Шоу (2 сезон)", 2)))
        assertEquals(listOf("Шоу"), repo.catalog(CatalogFilter(), 1, 10).map { it.title })
        assertEquals(2, repo.search("шоу").size)
    }

    @Test fun ftsSearchUsesPrefixAndNormalization() = runBlocking {
        repo.ingest(kb, listOf(kbItem("matrix-1999", "Матрица", 1999, orig = "The Matrix"), kbItem("elka-2010", "Ёлки", 2010)))
        assertEquals(listOf("Матрица"), repo.search("матр").map { it.title })
        assertEquals(listOf("Матрица"), repo.search("MATRIX").map { it.title })
        assertEquals(listOf("Ёлки"), repo.search("елки").map { it.title })
        assertTrue(repo.search("   ").isEmpty())
    }

    @Test fun filtersSortingAndPagination() = runBlocking {
        val items = (1..30).map { kbItem("m$it-${2000 + it % 5}", "Фильм %02d".format(it), 2000 + it % 5, rating = it / 4.0, countries = if (it % 2 == 0) listOf("США") else listOf("Франция"), genres = if (it % 3 == 0) listOf("Драма") else listOf("Комедия")) }
        repo.ingest(kb, items)
        assertEquals(24, repo.catalog(CatalogFilter(sort = CatalogSort.TITLE), 1, 24).size)
        assertEquals(6, repo.catalog(CatalogFilter(sort = CatalogSort.TITLE), 2, 24).size)
        assertEquals("Фильм 30", repo.catalog(CatalogFilter(sort = CatalogSort.RATING), 1, 1)[0].title)
        assertEquals(6, repo.catalog(CatalogFilter(year = 2003), 1, 50).size)
        assertTrue(repo.catalog(CatalogFilter(country = "США"), 1, 50).all { it.countries.contains("|США|") })
        assertEquals(10, repo.catalog(CatalogFilter(genreId = "драма"), 1, 50).size)
        assertTrue(repo.catalog(CatalogFilter(minRating = 7.0), 1, 50).all { (it.rating ?: 0.0) >= 7.0 })
        assertEquals(30, repo.catalog(CatalogFilter(yearFrom = 2000, yearTo = 2004), 1, 50).size)
        val f = repo.facets()
        assertEquals(listOf("Франция", "США"), f.countries.sortedByDescending { it.length }.take(2).sortedBy { if (it == "Франция") 0 else 1 })
        assertTrue(f.hasRatings); assertEquals(setOf(kb, sv), f.sources.toSet())
    }

    @Test fun disabledSourceHidesCatalogButNotLibraryContent() = runBlocking {
        val id = repo.ingest(kb, listOf(kbItem("a-2020", "Альфа", 2020)))[0]
        repo.toggleLibrary(id, "favorite", true)
        db.sources().setEnabled(kb, false)
        assertTrue(repo.catalog(CatalogFilter(), 1, 10).isEmpty()); assertTrue(repo.search("альфа").isEmpty())
        assertEquals(listOf("Альфа"), db.user().library("favorite").first().map { it.title }) // user data survives
        db.sources().setEnabled(kb, true)
        assertEquals(1, repo.catalog(CatalogFilter(), 1, 10).size)
    }

    @Test fun releasesKeepPublicationAndVoiceoverDatesSeparatelyFromAirDate() = runBlocking {
        val t1 = Instant.parse("2026-12-01T20:00:00Z"); val t2 = Instant.parse("2026-12-01T22:00:00Z")
        fun rel(n: Int, v: String?, t: Instant) = EpisodeRelease(svItem("9-Show-2-season", "Шоу (2 сезон)", 2),
            Episode("s2e$n", 2, n, "Серия $n", publishedAt = t, voiceover = v, voiceoverPublishedAt = if (v != null) t else null))
        repo.saveReleases(sv, listOf(rel(3, "RuDub", t2), rel(3, "LostFilm", t1), rel(2, null, t1.minusSeconds(3600))))
        val r = repo.releases(10, 0)
        assertEquals(listOf(3, 2), r.map { it.number })
        assertNull(r[0].airDate)
        assertEquals(t2.toEpochMilli(), r[0].publishedAt)
        val cid = r[0].contentId
        val audio = db.series().audioOf(cid)
        assertEquals(setOf("RuDub", "LostFilm"), audio.map { it.name }.toSet())
        assertEquals(t1.toEpochMilli(), audio.first { it.name == "LostFilm" }.firstSeenAt)
        assertEquals(listOf("LostFilm", "RuDub"), db.series().voiceoversOf(cid))
    }

    @Test fun derivedEpisodesDoNotOverwriteRealDates() = runBlocking {
        val cid = repo.ingest(sv, listOf(svItem("1-Show", "Шоу")))[0]
        repo.saveEpisodes(cid, sv, listOf(Episode("s1e1", 1, 1, "Серия 1", publishedAt = Instant.ofEpochMilli(5000))))
        repo.saveEpisodes(cid, sv, listOf(Episode("s1e1", 1, 1, "Серия 1", derived = true)))
        val e = db.series().episode(cid, 1, 1)!!
        assertEquals(5000L, e.publishedAt); assertFalse(e.derived)
    }

    @Test fun collectionKeepsSourceOrderAndFollowsEnabledSources() = runBlocking {
        repo.setCollection("premieres", kb, listOf(kbItem("z-2026", "Зет", 2026), kbItem("a-2026", "Альфа", 2026)))
        assertEquals(listOf("Зет", "Альфа"), repo.collection("premieres", 10).first().map { it.title })
        db.sources().setEnabled(kb, false)
        assertTrue(repo.collection("premieres", 10).first().isEmpty())
    }

    @Test fun progressMarksWatchedNearTheEndAndResetsPosition() = runBlocking {
        val id = repo.ingest(kb, listOf(kbItem("a-2020", "Альфа", 2020)))[0]
        repo.saveProgress(id, 0, 0, 30_000, 100_000)
        assertEquals(30_000L, repo.progress(id, 0, 0)!!.positionMs); assertFalse(repo.progress(id, 0, 0)!!.watched)
        repo.saveProgress(id, 0, 0, 95_000, 100_000)
        assertTrue(repo.progress(id, 0, 0)!!.watched); assertEquals(0L, repo.progress(id, 0, 0)!!.positionMs)
    }

    @Test fun classifierIsAppliedOnlyWhereSourceGaveNoCategory() = runBlocking {
        val noCat = kbItem("x-2020", "Икс", 2020, cats = emptyList(), genres = listOf("Мультфильм"))
        val id = repo.ingest(kb, listOf(noCat))[0]
        val cats = repo.categoriesOf(id)
        assertTrue("animation" in cats && "movies" in cats)
        assertTrue(repo.classificationsOf(id).all { it.classifierVersion == 1 && it.confidence > 0 && it.features.isNotEmpty() })
    }

    @Test fun unclassifiedItemsGetNoRandomCategory() = runBlocking {
        val item = svItem("5-X", "Икс").copy(kind = null, categoryIds = emptyList())
        val id = repo.ingest(sv, listOf(item))[0]
        assertTrue(repo.categoriesOf(id).isEmpty())
        assertEquals(1, db.taxonomy().unclassifiedCount())
    }
}
