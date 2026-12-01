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
import pro.noodle.cinema.settings.SettingsStore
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
        settings.flow.first().also { repo.autoClassify = it.autoCategorize; SyncScheduler.apply(app, it) }
        ready = true
        if (db.content().count() == 0) SyncScheduler.syncNow(app, initial = true)
        settings.flow.collect { repo.autoClassify = it.autoCategorize; SyncScheduler.apply(app, it) }
    }
}

class CinemaApp : Application() {
    lateinit var container: AppContainer; private set
    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.start()
    }
}
