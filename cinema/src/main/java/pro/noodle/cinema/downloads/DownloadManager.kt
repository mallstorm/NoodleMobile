package pro.noodle.cinema.downloads

import android.os.StatFs
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import pro.noodle.cinema.core.net.HostPolicy
import pro.noodle.cinema.data.CinemaDatabase
import pro.noodle.cinema.data.DownloadEntity
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap

/** Persistent download queue. Only for sources' direct, explicitly downloadable streams. Supports pause/resume (HTTP Range). */
class DownloadManager(
    private val dir: File, private val db: CinemaDatabase, private val client: OkHttpClient, private val scope: CoroutineScope,
    private val wifiOnly: () -> Boolean, private val unmetered: () -> Boolean, private val clock: () -> Long = System::currentTimeMillis,
) {
    private val dao = db.user()
    private val jobs = ConcurrentHashMap<Long, Job>()
    private val gate = Gate(2)
    /** 1..3 simultaneous downloads (setting "Параллельные загрузки"). */
    var maxParallel: Int get() = gate.limit; set(v) { gate.limit = v.coerceIn(1, 3) }

    suspend fun enqueue(contentId: Long?, title: String, url: String, allowedDomains: Set<String>, quality: String?): Long {
        val u = url.toHttpUrlOrNull() ?: error("Некорректная ссылка")
        require(u.scheme == "https") { "Только HTTPS" }
        require(HostPolicy(allowedDomains).isAllowedHost(u.host)) { "Хост не входит в домены источника" }
        val name = (title.replace(Regex("[^\\p{L}\\p{N}._-]+"), "_").take(60).ifEmpty { "video" }) + "_" + clock() + ".bin"
        val id = dao.insertDownload(DownloadEntity(contentId = contentId, title = title, url = url, fileName = name, state = "QUEUED",
            quality = quality, wifiOnly = wifiOnly(), createdAt = clock(), updatedAt = clock()))
        start(id, allowedDomains.toSet()); return id
    }

    suspend fun restore(domainsFor: suspend (String) -> Set<String>) {
        for (d in dao.activeDownloads()) {
            val host = runCatching { java.net.URI(d.url).host }.getOrNull() ?: continue
            dao.updateDownload(d.copy(state = "QUEUED"))
            start(d.id, setOf(host))
        }
    }

    fun start(id: Long, domains: Set<String>) {
        jobs[id]?.cancel()
        jobs[id] = scope.launch(Dispatchers.IO) { gate.with { run(id, domains) } }
    }

    private suspend fun set(id: Long, f: (DownloadEntity) -> DownloadEntity) { dao.download(id)?.let { dao.updateDownload(f(it).copy(updatedAt = clock())) } }

    private suspend fun run(id: Long, domains: Set<String>) {
        val d = dao.download(id) ?: return
        if (d.wifiOnly && !unmetered()) { set(id) { it.copy(state = "PAUSED", error = "Ожидание Wi-Fi") }; return }
        val file = File(dir, d.fileName).also { it.parentFile?.mkdirs() }
        try {
            val have = if (file.exists()) file.length() else 0L
            set(id) { it.copy(state = "RUNNING", error = null) }
            val req = Request.Builder().url(d.url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
            client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                if (!HostPolicy(domains).isAllowedHost(r.request.url.host)) error("Редирект на недопустимый хост")
                val resumed = r.code == 206
                val start = if (resumed) have else 0L
                val total = r.body!!.contentLength().let { if (it >= 0) it + start else -1L }
                val need = if (total > 0) total - start else 0L
                val free = StatFs(dir.apply { mkdirs() }.path).availableBytes
                if (need > 0 && free < need + 50L * 1024 * 1024) error("Недостаточно места: нужно ${need / 1048576} МБ, свободно ${free / 1048576} МБ")
                RandomAccessFile(file, "rw").use { out ->
                    if (!resumed) out.setLength(0)
                    out.seek(start)
                    val buf = ByteArray(64 * 1024); var done = start; var last = clock(); var lastBytes = done
                    r.body!!.byteStream().use { inp ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = inp.read(buf); if (n < 0) break
                            out.write(buf, 0, n); done += n
                            val now = clock()
                            if (now - last >= 700) {
                                val speed = (done - lastBytes) * 1000 / (now - last); last = now; lastBytes = done
                                set(id) { it.copy(bytesDone = done, bytesTotal = total, speedBps = speed) }
                                if (d.wifiOnly && !unmetered()) { set(id) { it.copy(state = "PAUSED", error = "Ожидание Wi-Fi", speedBps = 0) }; return }
                            }
                        }
                    }
                    set(id) { it.copy(bytesDone = done, bytesTotal = done, state = "COMPLETED", speedBps = 0) }
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { set(id) { it.copy(state = "FAILED", error = e.message ?: e.javaClass.simpleName, speedBps = 0) } }
    }

    suspend fun pause(id: Long) { jobs.remove(id)?.cancelAndJoin(); set(id) { if (it.state == "COMPLETED") it else it.copy(state = "PAUSED", speedBps = 0) } }
    suspend fun resume(id: Long) { val d = dao.download(id) ?: return; val host = runCatching { java.net.URI(d.url).host }.getOrNull() ?: return; start(id, setOf(host)) }
    suspend fun cancel(id: Long) {
        jobs.remove(id)?.cancelAndJoin()
        dao.download(id)?.let { File(dir, it.fileName).delete() }
        dao.deleteDownload(id)
    }
}

private class Gate(@Volatile var limit: Int) {
    private val running = java.util.concurrent.atomic.AtomicInteger(0)
    suspend fun <T> with(b: suspend () -> T): T {
        while (true) { val r = running.get(); if (r < limit && running.compareAndSet(r, r + 1)) break; delay(250) }
        try { return b() } finally { running.decrementAndGet() }
    }
}
