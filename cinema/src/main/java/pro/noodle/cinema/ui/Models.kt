package pro.noodle.cinema.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import pro.noodle.cinema.AppContainer
import pro.noodle.cinema.adapters.contract.*
import pro.noodle.cinema.catalog.repository.*
import pro.noodle.cinema.catalog.taxonomy.CategoryRegistry
import pro.noodle.cinema.data.*
import pro.noodle.cinema.settings.CinemaSettings
import pro.noodle.cinema.sync.SyncMode
import pro.noodle.cinema.sync.SyncScheduler
import pro.noodle.cinema.ui.common.UiState

class Factory(private val c: AppContainer) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = when (modelClass) {
        HomeVM::class.java -> HomeVM(c); CatalogVM::class.java -> CatalogVM(c); SearchVM::class.java -> SearchVM(c)
        SourcesVM::class.java -> SourcesVM(c); LibraryVM::class.java -> LibraryVM(c); SettingsVM::class.java -> SettingsVM(c); pro.noodle.cinema.studio.StudioVM::class.java -> pro.noodle.cinema.studio.StudioVM(c); pro.noodle.cinema.ui.screens.NewVideosVM::class.java -> pro.noodle.cinema.ui.screens.NewVideosVM(c)
        CalendarVM::class.java -> CalendarVM(c); DownloadsVM::class.java -> DownloadsVM(c)
        else -> error("unknown VM")
    } as T
}

class HomeVM(val c: AppContainer) : ViewModel() {
    val premieres = c.repo.collection("premieres", 12).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val popular = c.repo.collection("popular", 15).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val latest = c.repo.latestReleases(3).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val total = flow { while (true) { emit(c.db.content().count()); delay(2000) } }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val sources = c.db.sources().sources().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    fun refresh() = SyncScheduler.syncNow(c.app)
    val categories = CategoryRegistry.GLOBAL
}

class CatalogVM(val c: AppContainer) : ViewModel() {
    var filter by androidx.compose.runtime.mutableStateOf(CatalogFilter())
    val items = androidx.compose.runtime.mutableStateListOf<ContentEntity>()
    var state by androidx.compose.runtime.mutableStateOf<UiState<Unit>>(UiState.Loading)
    var facets by androidx.compose.runtime.mutableStateOf<FilterFacets?>(null)
    private var page = 1; private var end = false; private var job: Job? = null
    val pageSize = 24

    fun applyFilter(f: CatalogFilter) { filter = f; reload() }

    fun reload() {
        job?.cancel(); page = 1; end = false
        job = viewModelScope.launch {
            state = UiState.Loading
            facets = c.repo.facets()
            val first = c.repo.catalog(filter, 1, pageSize)
            items.clear(); items.addAll(first); end = first.size < pageSize
            state = if (first.isEmpty()) UiState.Empty("Здесь пока ничего нет", "Каталог наполняется при синхронизации источников") else UiState.Content(Unit)
        }
    }

    fun loadMore() {
        if (end || state !is UiState.Content<*> || job?.isActive == true) return
        job = viewModelScope.launch {
            val next = c.repo.catalog(filter, page + 1, pageSize); page++
            items.addAll(next.filter { n -> items.none { it.id == n.id } }); end = next.size < pageSize
        }
    }
}

class SearchVM(val c: AppContainer) : ViewModel() {
    var query by androidx.compose.runtime.mutableStateOf("")
    val results = androidx.compose.runtime.mutableStateListOf<ContentEntity>()
    val errors = androidx.compose.runtime.mutableStateListOf<String>()
    var loading by androidx.compose.runtime.mutableStateOf(false)
    var searched by androidx.compose.runtime.mutableStateOf(false)
    val history = c.db.user().searches(8).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private var job: Job? = null

    fun onQuery(q: String) {
        query = q; job?.cancel()
        if (q.isBlank()) { results.clear(); errors.clear(); loading = false; searched = false; return }
        job = viewModelScope.launch {
            delay(400)
            loading = true; searched = true; errors.clear()
            results.clear(); results.addAll(c.repo.search(q))
            val adapters = c.registry.enabled().filter { Capability.SEARCH in it.manifest.capabilities }
            coroutineScope {
                adapters.map { a -> async {
                    when (val r = a.search(SearchRequest(q))) {
                        is AdapterResult.Success -> { c.repo.ingest(a.manifest.id, r.value.items) }
                        is AdapterResult.Failure -> errors += "${a.manifest.name}: ${r.error.message}"
                        is AdapterResult.Unsupported -> {}
                    }
                } }.awaitAll()
            }
            val merged = c.repo.search(q)
            results.clear(); results.addAll(merged)
            c.db.user().saveSearch(SearchHistoryEntity(q.trim(), System.currentTimeMillis()))
            loading = false
        }
    }
}

class SourcesVM(val c: AppContainer) : ViewModel() {
    val adapters = c.db.sources().adapters().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val sources = c.db.sources().sources().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    var message by androidx.compose.runtime.mutableStateOf<String?>(null)
    var busy by androidx.compose.runtime.mutableStateOf<Set<String>>(emptySet())
    var categories by androidx.compose.runtime.mutableStateOf<Pair<String, List<SourceCategoryEntity>>?>(null)

    private fun launchBusy(id: String, block: suspend () -> Unit) = viewModelScope.launch {
        busy = busy + id; try { block() } finally { busy = busy - id }
    }
    fun toggle(id: String, on: Boolean) = viewModelScope.launch { c.registry.setEnabled(id, on) }
    fun check(id: String) = launchBusy(id) { val h = c.registry.check(id); message = (if (h.ok) "Источник отвечает" else "Проверка не пройдена") + ": ${h.message} (${h.latencyMs} мс)" }
    fun refresh(id: String) = launchBusy(id) {
        val r = c.sync.syncSource(id, SyncMode.INITIAL)
        message = if (r.ok) "Обновлено: ${r.items} записей" else "Ошибки: " + r.errors.joinToString("; ")
    }
    fun follow(id: String, on: Boolean) = viewModelScope.launch { c.settings.update { it.copy(followedSources = if (on) it.followedSources + id else it.followedSources - id) } }
    val followed = c.settings.flow.map { it.followedSources }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())
    fun diagnose(id: String) = launchBusy(id) {
        val store = pro.noodle.cinema.monitor.MonitorStore(c.app)
        val f = pro.noodle.cinema.monitor.SiteFingerprintMonitor(c.registry, store).checkOne(id)
        val b = pro.noodle.cinema.monitor.AdapterBreakageMonitor(c.registry, store, null).checkOne(id)
        message = "Структура: ${f.status.wire} (${f.message}). Работоспособность: ${b.status.name.lowercase()} (${b.message})"
    }
    fun remove(id: String) = viewModelScope.launch { message = if (c.registry.remove(id)) "Адаптер удалён" else "Встроенный адаптер удалить нельзя" }
    fun showCategories(id: String) = viewModelScope.launch { categories = id to c.db.sources().sourceCategories(id) }
    fun import(context: Context, uri: android.net.Uri) = viewModelScope.launch(Dispatchers.IO) {
        message = try {
            val bytes = context.contentResolver.openInputStream(uri)?.use { readCapped(it, pro.noodle.cinema.adapters.runtime.SnpImporter.MAX_BYTES + 1) } ?: error("Файл недоступен")
            val m = c.registry.importSnp(bytes)
            "Адаптер «${m.name}» добавлен. Домены: ${m.domains.joinToString()}"
        } catch (e: pro.noodle.cinema.adapters.runtime.SnpException) { "Импорт отклонён: ${e.message}" }
        catch (e: Exception) { "Не удалось прочитать файл: ${e.message}" }
    }
}

class LibraryVM(val c: AppContainer) : ViewModel() {
    private fun <T> Flow<T>.st(init: T) = stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), init)
    val favorites = c.db.user().library("favorite").st(emptyList())
    val later = c.db.user().library("watch_later").st(emptyList())
    val saved = c.db.user().library("saved_series").st(emptyList())
    val cont = c.db.user().continueWatching().st(emptyList())
    val history = c.db.user().history(100).st(emptyList())
    val watched = c.db.user().watched().st(emptyList())
}

class CalendarVM(val c: AppContainer) : ViewModel() {
    var releases by androidx.compose.runtime.mutableStateOf<List<ReleaseRow>?>(null)
    var upcoming by androidx.compose.runtime.mutableStateOf<List<ReleaseRow>>(emptyList())
    init { viewModelScope.launch {
        releases = c.repo.releases(200, 0)
        upcoming = c.repo.upcoming(java.time.LocalDate.now().toString(), 100)
    } }
}

class DownloadsVM(val c: AppContainer) : ViewModel() {
    val items = c.db.user().downloads().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    fun remove(id: Long) = viewModelScope.launch { c.downloads.cancel(id) }
    fun pause(id: Long) = viewModelScope.launch { c.downloads.pause(id) }
    fun resume(id: Long) = viewModelScope.launch { c.downloads.resume(id) }
}

class SettingsVM(val c: AppContainer) : ViewModel() {
    val settings = c.settings.flow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), CinemaSettings())
    val sources = c.db.sources().sources().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    var message by androidx.compose.runtime.mutableStateOf<String?>(null)
    fun update(f: (CinemaSettings) -> CinemaSettings) = viewModelScope.launch { c.settings.update(f) }
    fun setLock(mode: String, secret: String = "") = viewModelScope.launch {
        when (mode) {
            "pin", "pattern" -> { val salt = pro.noodle.cinema.security.AppLockCrypto.newSalt(); c.settings.update { it.copy(lockMode = mode, lockSalt = salt, lockHash = pro.noodle.cinema.security.AppLockCrypto.hash(secret, salt)) } }
            "biometric" -> c.settings.update { it.copy(lockMode = "biometric", lockSalt = "", lockHash = "") }
            else -> c.settings.update { it.copy(lockMode = "none", lockSalt = "", lockHash = "") }
        }
    }
    fun maintenanceNow() { pro.noodle.cinema.monitor.MaintenanceScheduler.runNow(c.app); message = "Проверка источников запущена в фоне" }
    fun clearHistory() = viewModelScope.launch { c.db.user().clearHistory(); c.db.user().clearSearches(); message = "История очищена" }
    fun clearHttpCache() = viewModelScope.launch(Dispatchers.IO) { runCatching { c.http.cache?.evictAll() }; message = "Кэш сетевых ответов очищен" }
}

private fun readCapped(i: java.io.InputStream, max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(8192)
    while (out.size() < max) { val n = i.read(buf, 0, minOf(buf.size, max - out.size())); if (n < 0) break; out.write(buf, 0, n) }
    return out.toByteArray()
}
