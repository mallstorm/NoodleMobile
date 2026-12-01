package pro.noodle.cinema

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.room.Room
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import pro.noodle.cinema.adapters.runtime.AdapterRegistry
import pro.noodle.cinema.catalog.repository.CatalogRepository
import pro.noodle.cinema.core.net.SharedHttp
import pro.noodle.cinema.data.CinemaDatabase
import pro.noodle.cinema.settings.CinemaSettings
import pro.noodle.cinema.settings.SettingsStore
import pro.noodle.cinema.downloads.DownloadManager
import pro.noodle.cinema.core.net.HostPolicy
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import java.io.IOException
import pro.noodle.cinema.sync.SyncEngine
import pro.noodle.cinema.sync.SyncMode
import pro.noodle.cinema.sync.SyncScheduler

class AppContainer(val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val db: CinemaDatabase = Room.databaseBuilder(app, CinemaDatabase::class.java, "cinema.db")
        .addMigrations(*CinemaDatabase.MIGRATIONS).build()
    val settings = SettingsStore(app)
    val repo = CatalogRepository(db)
    val http = SharedHttp.baseClient(app.cacheDir)
    val registry = AdapterRegistry(db, http, isOnline = ::online)
    val sync = SyncEngine(registry, repo, db)
    @Volatile var current = CinemaSettings()
    val downloads = DownloadManager(java.io.File(app.filesDir, "downloads"), db, http, scope, { current.wifiOnlyDownloads }, ::unmetered)

    /** Images are fetched only over HTTPS from domains that registered adapters declare (SSRF-safe: SafeDns + per-hop host check). */
    val imageClient = http.newBuilder().addNetworkInterceptor { chain ->
        val host = chain.request().url.host
        val allowed = registry.all().flatMap { it.manifest.imageDomains + it.manifest.domains }.toSet()
        if (chain.request().url.scheme != "https" || !HostPolicy(allowed).isAllowedHost(host)) throw IOException("Домен изображения не разрешён: $host")
        chain.proceed(chain.request())
    }.build()
    val imageLoader = ImageLoader.Builder(app).components { add(OkHttpNetworkFetcherFactory(callFactory = { imageClient })) }.build()

    fun online(): Boolean {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun unmetered(): Boolean {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    }

    @Volatile var ready = false; private set

    fun start() = scope.launch {
        repo.bootstrap(); registry.load()
        settings.flow.first().also { current = it; repo.autoClassify = it.autoCategorize; SyncScheduler.apply(app, it); downloads.maxParallel = it.parallelDownloads; pro.noodle.cinema.monitor.MaintenanceScheduler.apply(app, it) }
        ready = true
        downloads.restore { emptySet() }
        if (db.content().count() == 0) SyncScheduler.syncNow(app, initial = true)
        settings.flow.collect { current = it; repo.autoClassify = it.autoCategorize; SyncScheduler.apply(app, it); downloads.maxParallel = it.parallelDownloads; pro.noodle.cinema.monitor.MaintenanceScheduler.apply(app, it) }
    }
}

class CinemaApp : Application(), SingletonImageLoader.Factory {
    override fun newImageLoader(context: coil3.PlatformContext): ImageLoader = container.imageLoader
    lateinit var container: AppContainer; private set
    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        pro.noodle.cinema.monitor.Notifier.ensureChannels(this)
        container.start()
    }
}
