package pro.noodle.cinema.sync

import android.content.Context
import androidx.work.*
import pro.noodle.cinema.CinemaApp
import pro.noodle.cinema.settings.CinemaSettings
import java.util.concurrent.TimeUnit

class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = (applicationContext as CinemaApp).container
        val mode = if (inputData.getBoolean(KEY_INITIAL, false)) SyncMode.INITIAL else SyncMode.INCREMENTAL
        val reports = c.sync.syncAll(mode)
        // A transient failure of every source is retried by WorkManager with backoff; partial success is final.
        return if (reports.isNotEmpty() && reports.none { it.ok } && runAttemptCount < 3) Result.retry() else Result.success()
    }
    companion object { const val KEY_INITIAL = "initial" }
}

object SyncScheduler {
    private const val PERIODIC = "cinema-periodic-sync"
    private const val ONCE = "cinema-sync-now"

    private fun constraints(wifiOnly: Boolean) = Constraints.Builder()
        .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build()

    /** Applies the settings: enables/disables background sync and re-plans the interval. */
    fun apply(context: Context, s: CinemaSettings) {
        val wm = WorkManager.getInstance(context)
        if (!s.backgroundSync) { wm.cancelUniqueWork(PERIODIC); return }
        val req = PeriodicWorkRequestBuilder<SyncWorker>(s.syncIntervalHours.toLong(), TimeUnit.HOURS)
            .setConstraints(constraints(s.wifiOnlySync)).setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES).build()
        wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    /** User-triggered refresh ("Обновить каталог"): runs now on any network. */
    fun syncNow(context: Context, initial: Boolean = false) {
        val req = OneTimeWorkRequestBuilder<SyncWorker>().setInputData(workDataOf(SyncWorker.KEY_INITIAL to initial))
            .setConstraints(constraints(false)).build()
        WorkManager.getInstance(context).enqueueUniqueWork(ONCE, ExistingWorkPolicy.KEEP, req)
    }

    fun observeRunning(context: Context) = WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(ONCE)
}
