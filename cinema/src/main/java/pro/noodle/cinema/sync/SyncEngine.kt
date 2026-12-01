package pro.noodle.cinema.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import pro.noodle.cinema.adapters.contract.*
import pro.noodle.cinema.adapters.runtime.AdapterRegistry
import pro.noodle.cinema.catalog.repository.CatalogRepository
import pro.noodle.cinema.data.CinemaDatabase
import pro.noodle.cinema.data.SyncStateEntity

enum class SyncMode(val pagesPerCategory: Int) { INITIAL(4), INCREMENTAL(1) }

data class SourceSyncReport(val sourceId: String, val ok: Boolean, val items: Int, val errors: List<String>, val skipped: List<String>)

/** Fills and refreshes the local catalog. One source failing never blocks the others. */
class SyncEngine(
    private val registry: AdapterRegistry,
    private val repo: CatalogRepository,
    private val db: CinemaDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun syncAll(mode: SyncMode): List<SourceSyncReport> = coroutineScope {
        repo.bootstrap()
        registry.enabled().map { a -> async { syncSource(a.manifest.id, mode) } }.awaitAll()
    }

    suspend fun syncSource(id: String, mode: SyncMode): SourceSyncReport {
        val a = registry.get(id) ?: return SourceSyncReport(id, false, 0, listOf("Адаптер не найден"), emptyList())
        val errors = ArrayList<String>(); val skipped = ArrayList<String>(); var items = 0
        suspend fun <T> step(name: String, r: AdapterResult<T>, use: suspend (T) -> Unit) = when (r) {
            is AdapterResult.Success -> use(r.value)
            is AdapterResult.Unsupported -> { skipped += name }
            is AdapterResult.Failure -> { errors += "$name: ${r.error.message}" }
        }
        try {
            step("categories", a.getCategories()) { repo.saveSourceCategories(id, it) }
            step("genres", a.getGenres()) { repo.saveGenres(it) }
            val cats = db.sources().sourceCategories(id).filter { it.kind == CategoryKind.TYPE.name }
            val caps = a.manifest.capabilities
            if (Capability.BROWSE in caps) {
                val targets = cats.map { it.categoryId }.ifEmpty { listOf<String?>(null) }
                for (cat in targets) for (p in 1..mode.pagesPerCategory) {
                    var next = false
                    step("browse", a.browse(CatalogRequest(page = p, pageSize = a.manifest.pagination.pageSize, categoryId = cat as String?))) {
                        repo.ingest(id, it.items); items += it.items.size; next = it.hasNext
                    }
                    if (!next) break
                }
            }
            if (Capability.PREMIERES in caps) step("premieres", a.getPremieres(PageRequest())) { repo.setCollection("premieres", id, it.items); items += it.items.size }
            if (Capability.POPULAR in caps) step("popular", a.getPopular(PageRequest())) { repo.setCollection("popular", id, it.items); items += it.items.size }
            if (Capability.LATEST_EPISODES in caps) step("latest", a.getLatestEpisodes(PageRequest())) { repo.saveReleases(id, it.items); items += it.items.size }
            if (Capability.DETAILS in caps) enrichBanners(a, id, errors)
        } catch (e: CancellationException) { throw e } catch (e: Exception) { errors += (e.message ?: e.javaClass.simpleName) }
        val ok = errors.isEmpty()
        db.sources().markSync(id, clock(), ok, errors.firstOrNull())
        db.sources().upsertSync(SyncStateEntity("source:$id", clock(), if (ok) clock() else db.sources().sync("source:$id")?.lastOkAt, items, errors.firstOrNull()))
        return SourceSyncReport(id, ok, items, errors, skipped)
    }

    /** Loads full metadata (description, backdrop) for the first popular/premiere titles so Home can show real banners. */
    private suspend fun enrichBanners(a: CinemaAdapter, id: String, errors: MutableList<String>) {
        val candidates = (repo.collectionNow("premieres", 12) + repo.collectionNow("popular", 12)).distinctBy { it.id }
            .filter { it.backdropUrl == null && it.detailsAt == null }.take(6)
        for (c in candidates) {
            val sc = repo.sourcesOf(c.id).firstOrNull { it.sourceId == id } ?: continue
            when (val r = a.getDetails(sc.sourceContentId)) {
                is AdapterResult.Success -> repo.ingestDetails(id, r.value)
                is AdapterResult.Failure -> { errors += "details: ${r.error.message}"; return }
                is AdapterResult.Unsupported -> return
            }
        }
    }

    /** Loads details + seasons + episodes for one title on demand (opening a card). */
    suspend fun refreshTitle(contentId: Long): List<String> {
        val problems = ArrayList<String>()
        for (sc in repo.sourcesOf(contentId)) {
            val a = registry.get(sc.sourceId) ?: continue
            var cid = contentId
            when (val r = a.getDetails(sc.sourceContentId)) {
                is AdapterResult.Success -> cid = repo.ingestDetails(sc.sourceId, r.value)
                is AdapterResult.Failure -> { problems += "${a.manifest.name}: ${r.error.message}"; continue }
                is AdapterResult.Unsupported -> {}
            }
            when (val s = a.getSeasons(sc.sourceContentId)) {
                is AdapterResult.Success -> {
                    repo.saveSeasons(cid, sc.sourceId, s.value)
                    for (season in s.value) when (val e = a.getEpisodes(sc.sourceContentId, season.id)) {
                        is AdapterResult.Success -> repo.saveEpisodes(cid, sc.sourceId, e.value)
                        is AdapterResult.Failure -> problems += "${a.manifest.name}: ${e.error.message}"
                        is AdapterResult.Unsupported -> {}
                    }
                }
                is AdapterResult.Failure -> problems += "${a.manifest.name}: ${s.error.message}"
                is AdapterResult.Unsupported -> {}
            }
        }
        return problems
    }
}
