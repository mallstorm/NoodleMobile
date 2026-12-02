package pro.noodle.cinema.monitor

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import pro.noodle.cinema.CinemaApp
import pro.noodle.cinema.MainActivity
import pro.noodle.cinema.R
import pro.noodle.cinema.adapters.contract.*
import pro.noodle.cinema.adapters.runtime.AdapterRegistry
import pro.noodle.cinema.settings.CinemaSettings
import pro.noodle.cinema.studio.StudioAiProvider
import pro.noodle.cinema.studio.StudioAiRouter
import pro.noodle.cinema.studio.StudioService
import pro.noodle.cinema.sync.SyncMode
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max

enum class FingerprintStatus(val wire: String) { BASELINE_CREATED("baseline_created"), UNCHANGED("unchanged"), MINOR_CHANGE("minor_change"), MAJOR_CHANGE("major_change"), CRITICAL_CHANGE("critical_change"), UNAVAILABLE("unavailable") }
data class FingerprintResult(val adapterId: String, val status: FingerprintStatus, val changeScore: Double = 0.0, val message: String = "")
data class FingerprintMetrics(val hash: String, val tags: Int, val links: Int, val images: Int, val videos: Int, val forms: Int, val scripts: Int)

/** Structural fingerprint maths ported from Noodle Mobile's SiteFingerprintMonitor (same metrics, weights and thresholds). */
object FingerprintMath {
    private val OPT = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    fun metrics(html: String): FingerprintMetrics {
        var n = html.replace(Regex("<!--.*?-->", OPT), "")
        n = n.replace(Regex("<script\\b[^>]*>.*?</script>", OPT), "<script></script>").replace(Regex("<style\\b[^>]*>.*?</style>", OPT), "<style></style>")
        val tags = Regex("<([a-zA-Z][a-zA-Z0-9:-]*)([^>]*)>").findAll(n).toList()
        var links = 0; var images = 0; var videos = 0; var forms = 0; var scripts = 0
        val sig = StringBuilder()
        tags.forEachIndexed { i, m ->
            val tag = m.groupValues[1].lowercase()
            when (tag) { "a" -> links++; "img" -> images++; "video" -> videos++; "form" -> forms++; "script" -> scripts++ }
            if (i < 1600) {
                sig.append('<').append(tag)
                Regex("\\bclass\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE).find(m.groupValues[2])?.groupValues?.get(1).orEmpty()
                    .split(Regex("\\s+")).filter { Regex("^[a-zA-Z0-9_-]{1,64}$").matches(it) }.forEach { sig.append('.').append(it.lowercase()) }
                sig.append('>')
            }
        }
        val hash = MessageDigest.getInstance("SHA-256").digest(sig.toString().toByteArray()).joinToString("") { "%02x".format(it) }
        return FingerprintMetrics(hash, tags.size, links, images, videos, forms, scripts)
    }
    private fun delta(a: Int, b: Int) = abs(a - b).toDouble() / max(max(a, b), 1).toDouble()
    fun score(o: FingerprintMetrics, n: FingerprintMetrics) = (delta(o.tags, n.tags) * 2 + delta(o.links, n.links) + delta(o.images, n.images) + delta(o.videos, n.videos) * 2 + delta(o.forms, n.forms) + delta(o.scripts, n.scripts)) / 8.0
    fun classify(score: Double) = when { score < 0.12 -> FingerprintStatus.MINOR_CHANGE; score < 0.35 -> FingerprintStatus.MAJOR_CHANGE; else -> FingerprintStatus.CRITICAL_CHANGE }
}

class MonitorStore(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("cinema_monitor", Context.MODE_PRIVATE)
    fun s(id: String, k: String, d: String = "") = p.getString("$id.$k", d) ?: d
    fun i(id: String, k: String, d: Int = 0) = p.getInt("$id.$k", d)
    fun l(id: String, k: String, d: Long = 0) = p.getLong("$id.$k", d)
    fun put(id: String, vararg kv: Pair<String, Any>) = p.edit().apply { kv.forEach { (k, v) -> when (v) { is String -> putString("$id.$k", v); is Int -> putInt("$id.$k", v); is Long -> putLong("$id.$k", v) } } }.apply()
}

class SiteFingerprintMonitor(private val registry: AdapterRegistry, private val store: MonitorStore) {
    suspend fun checkOne(id: String): FingerprintResult {
        val a = registry.get(id) ?: return FingerprintResult(id, FingerprintStatus.UNAVAILABLE, message = "Адаптер не найден")
        val html = try { registry.fetcher(a.manifest).get(a.manifest.homepage).body }
        catch (e: CancellationException) { throw e } catch (e: Exception) { return FingerprintResult(id, FingerprintStatus.UNAVAILABLE, message = e.message ?: "сеть") }
        val m = FingerprintMath.metrics(html)
        val old = store.s(id, "hash")
        fun save() = store.put(id, "hash" to m.hash, "tags" to m.tags, "links" to m.links, "images" to m.images, "videos" to m.videos, "forms" to m.forms, "scripts" to m.scripts)
        if (old.isEmpty()) { save(); return FingerprintResult(id, FingerprintStatus.BASELINE_CREATED, message = "Создан baseline структуры сайта") }
        if (old.equals(m.hash, true)) return FingerprintResult(id, FingerprintStatus.UNCHANGED, message = "Структура не изменилась")
        val prev = FingerprintMetrics(old, store.i(id, "tags"), store.i(id, "links"), store.i(id, "images"), store.i(id, "videos"), store.i(id, "forms"), store.i(id, "scripts"))
        val score = FingerprintMath.score(prev, m); val st = FingerprintMath.classify(score)
        if (st == FingerprintStatus.MINOR_CHANGE) save()
        return FingerprintResult(id, st, score, "Изменение DOM: ${"%.1f".format(score * 100)}%" + if (st == FingerprintStatus.MINOR_CHANGE) ". Baseline обновлён." else ". Прежний baseline сохранён.")
    }
}

enum class BreakageStatus { HEALTHY, DEGRADED, BROKEN, REPAIR_SUCCEEDED, QUARANTINED, SKIPPED, INVALID }
data class BreakageResult(val adapterId: String, val status: BreakageStatus, val failures: Int = 0, val message: String = "")

/** Counts consecutive probe failures; custom adapters are repaired by Cinema Studio (if an AI is connected) and quarantined (disabled) when repair fails. */
class AdapterBreakageMonitor(
    private val registry: AdapterRegistry, private val store: MonitorStore,
    private val repair: (suspend (String) -> Boolean)? = null, private val threshold: Int = 3, private val cooldownMs: Long = 6 * 3_600_000L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun checkOne(id: String): BreakageResult {
        val a = registry.get(id) ?: return BreakageResult(id, BreakageStatus.INVALID, message = "Адаптер не найден")
        val (healthy, msg, offline) = try {
            when (val r = a.browse(CatalogRequest(page = 1, pageSize = a.manifest.pagination.pageSize))) {
                is AdapterResult.Success -> Triple(r.value.items.isNotEmpty(), if (r.value.items.isEmpty()) "список пуст" else "ок", false)
                is AdapterResult.Unsupported -> a.healthCheck().let { Triple(it.ok, it.message, false) }
                is AdapterResult.Failure -> Triple(false, r.error.message, r.error is AdapterError.Offline || r.error is AdapterError.NetworkError)
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { Triple(false, e.message ?: "ошибка", false) }
        if (offline) return BreakageResult(id, BreakageStatus.SKIPPED, store.i(id, "failures"), "Нет сети: проверка пропущена")
        if (healthy) { store.put(id, "failures" to 0); return BreakageResult(id, BreakageStatus.HEALTHY, 0, msg) }
        val failures = store.i(id, "failures") + 1; store.put(id, "failures" to failures)
        if (failures < threshold) return BreakageResult(id, BreakageStatus.DEGRADED, failures, msg)
        if (a.manifest.builtIn) return BreakageResult(id, BreakageStatus.BROKEN, failures, msg)
        val now = clock()
        if (repair != null && now - store.l(id, "lastRepair") >= cooldownMs) {
            store.put(id, "lastRepair" to now)
            if (try { repair.invoke(id) } catch (e: CancellationException) { throw e } catch (e: Exception) { false }) { store.put(id, "failures" to 0); return BreakageResult(id, BreakageStatus.REPAIR_SUCCEEDED, 0, "Адаптер исправлен Cinema Studio") }
        }
        registry.setEnabled(id, false)
        return BreakageResult(id, BreakageStatus.QUARANTINED, failures, "$msg. Адаптер отключён до ручной проверки.")
    }
}

object Notifier {
    const val CH_NEW = "cinema_new"; const val CH_ALERT = "cinema_alert"
    fun ensureChannels(c: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_NEW, "Новые видео", NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(CH_ALERT, "Состояние источников", NotificationManager.IMPORTANCE_LOW))
    }
    fun notify(c: Context, id: Int, channel: String, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val pi = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java).putExtra("route", if (channel == CH_NEW) "new" else "sources"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(c, channel).setSmallIcon(R.drawable.ic_stat_cinema).setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setContentIntent(pi).setAutoCancel(true).build()
        runCatching { NotificationManagerCompat.from(c).notify(id, n) }
    }
}

/** Periodic source maintenance: fingerprint + breakage check → incremental scan for new videos → notifications for followed sources. */
class SourceMaintenanceWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as CinemaApp).container
        var waited = 0; while (!c.ready && waited < 60) { delay(500); waited++ }
        if (!c.ready) return Result.retry()
        val s = c.settings.flow.first()
        if (!s.backgroundMonitoring && !inputData.getBoolean(KEY_MANUAL, false)) return Result.success()
        val store = MonitorStore(applicationContext)
        val ai = StudioAiRouter(applicationContext)
        val studio = StudioService(c.http, ai, c.registry, c::online)
        val repair: (suspend (String) -> Boolean)? = ai.selectedProvider().takeIf { it != StudioAiProvider.LOCAL && ai.status(it).connected }
            ?.let { p -> { id: String -> studio.repair(id, p, ai.selectedModel(p)) } }
        val fp = SiteFingerprintMonitor(c.registry, store); val br = AdapterBreakageMonitor(c.registry, store, repair)
        Notifier.ensureChannels(applicationContext)
        var anyOk = false
        for ((idx, a) in c.registry.enabled().withIndex()) {
            val id = a.manifest.id; val name = a.manifest.name
            val f = fp.checkOne(id)
            if (f.status == FingerprintStatus.MAJOR_CHANGE || f.status == FingerprintStatus.CRITICAL_CHANGE)
                Notifier.notify(applicationContext, 1000 + idx, Notifier.CH_ALERT, "«$name»: сайт изменился", f.message)
            val b = br.checkOne(id)
            if (b.status == BreakageStatus.BROKEN || b.status == BreakageStatus.QUARANTINED)
                Notifier.notify(applicationContext, 2000 + idx, Notifier.CH_ALERT, "«$name» не работает", b.message)
            if (b.status == BreakageStatus.QUARANTINED) continue
            val before = c.db.sources().countFor(id)
            val r = c.sync.syncSource(id, SyncMode.INCREMENTAL); if (r.ok) anyOk = true
            val added = c.db.sources().countFor(id) - before
            if (added > 0 && id in s.followedSources) Notifier.notify(applicationContext, 3000 + idx, Notifier.CH_NEW, "Новое в «$name»", "Добавлено новых видео: $added")
        }
        return if (!anyOk && runAttemptCount < 2) Result.retry() else Result.success()
    }
    companion object { const val KEY_MANUAL = "manual" }
}

object MaintenanceScheduler {
    private const val PERIODIC = "cinema-maintenance"; private const val ONCE = "cinema-maintenance-now"
    fun apply(c: Context, s: CinemaSettings) {
        val wm = WorkManager.getInstance(c)
        if (!s.backgroundMonitoring) { wm.cancelUniqueWork(PERIODIC); return }
        val req = PeriodicWorkRequestBuilder<SourceMaintenanceWorker>(s.monitoringIntervalHours.toLong(), TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.MINUTES).build()
        wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, req)
    }
    fun runNow(c: Context) {
        val req = OneTimeWorkRequestBuilder<SourceMaintenanceWorker>().setInputData(workDataOf(SourceMaintenanceWorker.KEY_MANUAL to true))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork(ONCE, ExistingWorkPolicy.KEEP, req)
    }
}
