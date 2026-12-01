package pro.noodle.cinema.adapters.runtime

import org.json.JSONObject
import pro.noodle.cinema.adapters.contract.*
import pro.noodle.cinema.adapters.kinobox.KinoboxAdapter
import pro.noodle.cinema.adapters.seasonvar.SeasonVarAdapter
import pro.noodle.cinema.core.net.HostPolicy
import pro.noodle.cinema.core.net.HttpFetcher
import pro.noodle.cinema.core.net.OkHttpFetcher
import pro.noodle.cinema.data.AdapterEntity
import pro.noodle.cinema.data.CinemaDatabase
import pro.noodle.cinema.data.SourceEntity
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap

/** Holds live adapter instances, persists their registration and runs enable/check/import/remove. */
class AdapterRegistry(
    private val db: CinemaDatabase,
    private val client: OkHttpClient,
    private val isOnline: () -> Boolean = { true },
    private val clock: () -> Long = System::currentTimeMillis,
    private val fetcherFactory: ((CinemaAdapterManifest) -> HttpFetcher)? = null,
) {
    private val live = ConcurrentHashMap<String, CinemaAdapter>()
    private val dao = db.sources()
    val builtInIds = setOf(KinoboxAdapter.MANIFEST.id, SeasonVarAdapter.MANIFEST.id)

    val robots = pro.noodle.cinema.core.net.RobotsChecker(client)

    /** Imported (declarative) adapters additionally honour robots.txt of their site. */
    fun fetcher(m: CinemaAdapterManifest): HttpFetcher = fetcherFactory?.invoke(m)
        ?: OkHttpFetcher(client, HostPolicy(m.domains), m.limits, isOnline = isOnline).let { f -> if (m.builtIn) f else pro.noodle.cinema.core.net.RobotsAwareFetcher(f, robots) }

    suspend fun load() {
        register(KinoboxAdapter(fetcher(KinoboxAdapter.MANIFEST)))
        register(SeasonVarAdapter(fetcher(SeasonVarAdapter.MANIFEST)))
        for (e in dao.adaptersNow().filter { !it.builtIn }) {
            runCatching { SnpImporter.parse(e.manifestJson.toByteArray(), e.packageSha256, builtInIds) }
                .onSuccess { live[it.manifest.id] = DeclarativeAdapter(it, fetcher(it.manifest)) }
                .onFailure { dao.setHealth(e.id, false, "Пакет повреждён или несовместим: ${it.message}", clock()) }
        }
    }

    private suspend fun register(a: CinemaAdapter) {
        val m = a.manifest
        live[m.id] = a
        val old = dao.adapter(m.id)
        dao.upsertAdapter(AdapterEntity(m.id, m.name, m.version, m.contractVersion, m.builtIn, manifestJson(m), m.packageSha256, old?.importedAt ?: clock(), old?.healthOk, old?.healthMessage, old?.healthAt))
        if (dao.source(m.id) == null) dao.upsertSource(SourceEntity(m.id))
    }

    fun manifestJson(m: CinemaAdapterManifest) = JSONObject().put("id", m.id).put("name", m.name).put("version", m.version)
        .put("domains", org.json.JSONArray(m.domains.toList())).put("capabilities", org.json.JSONArray(m.capabilities.map { it.name })).toString()

    fun get(id: String): CinemaAdapter? = live[id]
    /** Raw SNP JSON of an imported adapter (null for built-ins). */
    suspend fun rawPackage(id: String): String? = dao.adapter(id)?.takeIf { !it.builtIn }?.manifestJson
    fun all(): List<CinemaAdapter> = live.values.sortedBy { it.manifest.name }

    suspend fun enabled(): List<CinemaAdapter> {
        val on = dao.sourcesNow().filter { it.enabled }.map { it.adapterId }.toSet()
        return all().filter { it.manifest.id in on }
    }

    suspend fun setEnabled(id: String, enabled: Boolean) = dao.setEnabled(id, enabled)

    /** Validates and installs an SNP package. Throws [SnpException] with a user-readable reason. */
    suspend fun importSnp(bytes: ByteArray, expectedSha256: String? = null): CinemaAdapterManifest {
        val spec = SnpImporter.parse(bytes, expectedSha256, builtInIds)
        val m = spec.manifest
        val old = dao.adapter(m.id)
        if (old != null && old.builtIn) throw SnpException("id занят встроенным адаптером")
        live[m.id] = DeclarativeAdapter(spec, fetcher(m))
        dao.upsertAdapter(AdapterEntity(m.id, m.name, m.version, m.contractVersion, false, spec.raw, m.packageSha256, old?.importedAt ?: clock()))
        if (dao.source(m.id) == null) dao.upsertSource(SourceEntity(m.id))
        return m
    }

    /** Removes an imported adapter; its catalog records disappear from lists, user data (library, history) stays. */
    suspend fun remove(id: String): Boolean {
        if (dao.deleteImported(id) == 0) return false
        live.remove(id); dao.disableAndForget(id); db.content().deleteOrphans(); return true
    }

    suspend fun check(id: String): AdapterHealth {
        val a = live[id] ?: return AdapterHealth(false, 0, "Адаптер не найден")
        val h = a.healthCheck()
        dao.setHealth(id, h.ok, h.message, clock())
        return h
    }
}
