package pro.noodle.cinema.runtime

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import pro.noodle.cinema.adapters.contract.*
import pro.noodle.cinema.adapters.runtime.*
import pro.noodle.cinema.catalog.repository.CatalogFilter
import pro.noodle.cinema.catalog.repository.CatalogRepository
import pro.noodle.cinema.core.net.HttpFetcher
import pro.noodle.cinema.core.net.HttpResponse
import pro.noodle.cinema.data.CinemaDatabase
import pro.noodle.cinema.sync.SyncEngine
import pro.noodle.cinema.sync.SyncMode

private const val SNP = """{"schema":"noodle.snp/1","id":"demo.site","name":"Demo","version":"1.0.0","contractVersion":"1.0",
"homepage":"https://films.example/","domains":["films.example"],"languages":["ru"],
"list":{"url":"https://films.example/catalog?page={page}","item":".card","link":"a","title":".t","poster":"img","yearRegex":"((?:19|20)\\d\\d)","next":"a.next"},
"search":{"url":"https://films.example/s?q={q}","item":".card","link":"a","title":".t"},
"detail":{"description":".desc"}}"""

private class PageFetcher(val pages: Map<String, String>) : HttpFetcher {
    val requested = ArrayList<String>()
    override suspend fun get(url: String, accept: String): HttpResponse {
        requested += url
        val body = pages[url] ?: pages.entries.firstOrNull { url.startsWith(it.key) }?.value ?: return HttpResponse(url, 404, "text/html", "")
        return HttpResponse(url, 200, "text/html", body)
    }
}

class SnpImporterTest {
    private fun parse(s: String, sha: String? = null) = SnpImporter.parse(s.toByteArray(), sha)
    private fun fails(s: String, part: String) { val e = runCatching { parse(s) }.exceptionOrNull(); assertTrue("$e", e is SnpException && e.message!!.contains(part)) }

    @Test fun validPackageIsAccepted() {
        val spec = parse(SNP)
        assertEquals("demo.site", spec.manifest.id); assertFalse(spec.manifest.builtIn)
        assertTrue(Capability.BROWSE in spec.manifest.capabilities && Capability.SEARCH in spec.manifest.capabilities && Capability.DETAILS in spec.manifest.capabilities)
        assertNotNull(spec.manifest.packageSha256)
    }

    @Test fun shaMismatchIsRejectedAndMatchAccepted() {
        assertTrue(runCatching { parse(SNP, "00") }.exceptionOrNull() is SnpException)
        parse(SNP, SnpImporter.sha256(SNP.toByteArray()))
    }

    @Test fun rejectsBadSchemaContractIdAndDomains() {
        fails(SNP.replace("noodle.snp/1", "noodle.snp/9"), "схема")
        fails(SNP.replace("\"contractVersion\":\"1.0\"", "\"contractVersion\":\"2.0\""), "контракта")
        fails(SNP.replace("demo.site", "Bad Id"), "id")
        fails(SNP.replace("\"domains\":[\"films.example\"]", "\"domains\":[\"10.0.0.1\"]"), "домен")
        fails(SNP.replace("\"domains\":[\"films.example\"]", "\"domains\":[\"localhost\"]"), "домен")
    }

    @Test fun rejectsHttpOtherHostsCredentialsAndBadSelectors() {
        fails(SNP.replace("https://films.example/catalog", "http://films.example/catalog"), "https")
        fails(SNP.replace("https://films.example/catalog", "https://evil.example/catalog"), "домен")
        fails(SNP.replace("https://films.example/catalog", "https://u:p@films.example/catalog"), "https")
        fails(SNP.replace("\"item\":\".card\",\"link\":\"a\",\"title\":\".t\",\"poster\"", "\"item\":\"[[\",\"link\":\"a\",\"title\":\".t\",\"poster\""), "селектор")
        fails(SNP.replace("{q}", "x"), "{q}")
    }

    @Test fun rejectsOversizeAndNonJsonAndBuiltInIds() {
        assertTrue(runCatching { SnpImporter.parse(ByteArray(SnpImporter.MAX_BYTES + 1)) }.exceptionOrNull() is SnpException)
        fails("not json", "JSON")
        val e = runCatching { SnpImporter.parse(SNP.replace("demo.site", "cinema.kinobox").toByteArray(), null, setOf("cinema.kinobox")) }.exceptionOrNull()
        assertTrue(e is SnpException)
    }

    @Test fun streamSectionGivesDirectOptionOnlyInsideAllowedDomains() = runBlocking {
        val withStream = SNP.replace("\"detail\":", "\"stream\":{\"regex\":\"(https://[^\\\"']+\\\\.m3u8)\",\"downloadable\":false},\"detail\":")
        val spec = parse(withStream)
        assertTrue(Capability.PLAYBACK_DIRECT in spec.manifest.capabilities)
        val ok = DeclarativeAdapter(spec, PageFetcher(mapOf("https://films.example/m/1" to "<video src='https://cdn.films.example/v/a.m3u8'>")))
        val o = (ok.getPlaybackOptions(PlaybackRequest("/m/1")) as AdapterResult.Success).value.options
        assertTrue(o[0] is PlaybackOption.Direct && (o[0] as PlaybackOption.Direct).format == StreamFormat.HLS)
        val foreign = DeclarativeAdapter(spec, PageFetcher(mapOf("https://films.example/m/1" to "<video src='https://evil.example/a.m3u8'>")))
        val o2 = (foreign.getPlaybackOptions(PlaybackRequest("/m/1")) as AdapterResult.Success).value.options
        assertTrue(o2.size == 1 && o2[0] is PlaybackOption.External)
        assertTrue(runCatching { parse(SNP.replace("\"detail\":", "\"stream\":{\"regex\":\"(\"},\"detail\":")) }.exceptionOrNull() is SnpException)
    }

    @Test fun declarativeAdapterParsesListSearchAndDetails() = runBlocking {
        val html = """<div class=card><a href="/m/1"><span class=t>Фильм Один</span><img src="/p1.jpg"> 2021</a></div>
            <div class=card><a href="https://evil.example/x"><span class=t>Чужой</span></a></div>
            <div class=card><a href="/m/2"><span class=t>Фильм Два</span></a></div><a class=next href="?page=2">next</a>"""
        val f = PageFetcher(mapOf("https://films.example/catalog?page=1" to html, "https://films.example/m/1" to "<h1>Фильм Один</h1><div class=desc>Описание</div>"))
        val a = DeclarativeAdapter(parse(SNP), f)
        val page = (a.browse(CatalogRequest()) as AdapterResult.Success).value
        assertEquals(listOf("Фильм Один", "Фильм Два"), page.items.map { it.title }) // foreign host filtered out
        assertEquals(2021, page.items[0].year); assertEquals("https://films.example/p1.jpg", page.items[0].posterUrl); assertTrue(page.hasNext)
        assertEquals("/m/1", page.items[0].contentId)
        val d = (a.getDetails("/m/1") as AdapterResult.Success).value
        assertEquals("Описание", d.description)
        assertTrue(a.getSeasons("/m/1") is AdapterResult.Unsupported)
        val pb = (a.getPlaybackOptions(PlaybackRequest("/m/1")) as AdapterResult.Success).value.options[0]
        assertTrue(pb is PlaybackOption.External && pb.url == "https://films.example/m/1")
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncEngineTest {
    private lateinit var db: CinemaDatabase
    private lateinit var repo: CatalogRepository
    private lateinit var registry: AdapterRegistry
    private val fetchers = HashMap<String, PageFetcher>()

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), CinemaDatabase::class.java).allowMainThreadQueries().build()
        repo = CatalogRepository(db)
        registry = AdapterRegistry(db, OkHttpClient(), fetcherFactory = { m -> fetchers.getOrPut(m.id) { PageFetcher(emptyMap()) } })
    }
    @After fun tearDown() { db.close() }

    @Test fun importedAdapterSyncsIntoCatalogAndRemovalKeepsUserData() = runBlocking {
        registry.load()
        fetchers["demo.site"] = PageFetcher(mapOf("https://films.example/catalog?page=1" to
            """<div class=card><a href="/m/1"><span class=t>Фильм Один</span> 2021</a></div>"""))
        registry.importSnp(SNP.toByteArray())
        // the registry created a fetcher lazily during import; replace with ours through a fresh load
        registry = AdapterRegistry(db, OkHttpClient(), fetcherFactory = { m -> fetchers.getOrPut(m.id) { PageFetcher(emptyMap()) } }); registry.load()
        val engine = SyncEngine(registry, repo, db)
        db.sources().setEnabled("cinema.kinobox", false); db.sources().setEnabled("cinema.seasonvar", false)
        val r = engine.syncSource("demo.site", SyncMode.INITIAL)
        assertTrue(r.errors.toString(), r.ok)
        val items = repo.catalog(CatalogFilter(), 1, 10)
        assertEquals(listOf("Фильм Один"), items.map { it.title })
        repo.toggleLibrary(items[0].id, "favorite", true)
        assertTrue(registry.remove("demo.site"))
        assertTrue(repo.catalog(CatalogFilter(), 1, 10).isEmpty())
        assertEquals(1, db.user().libraryIds("favorite").size)
        assertFalse(registry.remove("cinema.kinobox")) // built-ins can't be removed
    }

    @Test fun declarativeSeriesPopulatesTheExistingRoomEpisodeScreenModel() = runBlocking {
        registry.load()
        fetchers["demo.series"] = PageFetcher(mapOf("$SERIES_HOST/catalog" to SERIES_ITEMS, "$SERIES_HOST/show" to SERIES_DETAIL))
        registry.importSnp(seriesPackage().toString().toByteArray())
        val sync = SyncEngine(registry, repo, db)
        val report = sync.syncSource("demo.series", SyncMode.INITIAL)
        assertTrue(report.errors.toString(), report.ok)
        val item = repo.catalog(CatalogFilter(), 1, 10).single { it.title == "Синий берег" }
        assertEquals("UNKNOWN", item.kind)
        assertTrue(sync.refreshTitle(item.id).isEmpty())
        assertEquals("SERIES", db.content().get(item.id)?.kind)
        assertEquals(listOf(1, 2), db.series().seasonsNow(item.id).map { it.number })
        assertEquals("Встреча", db.series().episode(item.id, 2, 2)?.title)
    }

    @Test fun oneFailingSourceDoesNotBlockTheOthers() = runBlocking {
        registry.load()
        fetchers["demo.site"] = PageFetcher(mapOf("https://films.example/catalog?page=1" to """<div class=card><a href="/m/1"><span class=t>Живой</span></a></div>"""))
        registry.importSnp(SNP.toByteArray())
        registry = AdapterRegistry(db, OkHttpClient(), fetcherFactory = { m -> fetchers.getOrPut(m.id) { PageFetcher(emptyMap()) } }); registry.load()
        val reports = SyncEngine(registry, repo, db).syncAll(SyncMode.INCREMENTAL).associateBy { it.sourceId }
        assertTrue(reports.getValue("demo.site").ok)
        assertFalse(reports.getValue("cinema.kinobox").ok) // fake fetcher answers 404 → typed error, not a crash
        assertTrue(repo.catalog(CatalogFilter(), 1, 10).any { it.title == "Живой" })
        assertNotNull(db.sources().source("cinema.kinobox")!!.lastError)
    }

    @Test fun checkStoresHealth() = runBlocking {
        registry.load()
        val h = registry.check("cinema.kinobox")
        assertFalse(h.ok)
        assertEquals(false, db.sources().adapter("cinema.kinobox")!!.healthOk)
    }
}
