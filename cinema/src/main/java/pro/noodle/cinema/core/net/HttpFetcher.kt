package pro.noodle.cinema.core.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import pro.noodle.cinema.adapters.contract.AdapterError
import pro.noodle.cinema.adapters.contract.NetworkLimits
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

class AdapterException(val error: AdapterError) : IOException(error.message)

data class HttpResponse(val url: String, val status: Int, val contentType: String?, val body: String)

interface HttpFetcher {
    suspend fun get(url: String, accept: String = ACCEPT_ANY): HttpResponse

    companion object {
        const val ACCEPT_ANY = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
    }
}

object SharedHttp {
    @Volatile private var cache: Cache? = null
    fun cache(dir: File): Cache = cache ?: synchronized(this) { cache ?: Cache(File(dir, "http"), 32L * 1024 * 1024).also { cache = it } }

    /** Base client: standard TLS verification, SafeDns, bounded timeouts. Shared pool/cache. */
    fun baseClient(cacheDir: File?): OkHttpClient = OkHttpClient.Builder()
        .dns(SafeDns())
        .followRedirects(true).followSslRedirects(true)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).callTimeout(60, TimeUnit.SECONDS)
        .apply { if (cacheDir != null) cache(cache(cacheDir)) }
        .build()
}

/**
 * Polite fetcher: per-host rate limiting, bounded parallelism, exponential backoff on 429/5xx,
 * allow-list on every redirect hop, MIME and size validation, cancellation propagates to the call.
 */
class OkHttpFetcher(
    base: OkHttpClient,
    private val policy: HostPolicy,
    private val limits: NetworkLimits = NetworkLimits(),
    private val userAgent: String = "NoodleCinema/1.0 (Android; +https://github.com/mallstorm/NoodleMobile)",
    private val isOnline: () -> Boolean = { true },
) : HttpFetcher {
    private val client: OkHttpClient = base.newBuilder()
        .readTimeout(limits.timeoutSec.toLong(), TimeUnit.SECONDS).callTimeout(limits.timeoutSec.toLong() + 25, TimeUnit.SECONDS)
        .addNetworkInterceptor { chain -> policy.check(chain.request().url); chain.proceed(chain.request()) }
        .build()
    private val parallel = Semaphore(limits.maxParallel)
    private val gate = Mutex()
    private var lastAt = 0L

    private suspend fun pace() = gate.withLock {
        val wait = lastAt + limits.minIntervalMs - System.currentTimeMillis()
        if (wait > 0) delay(wait)
        lastAt = System.currentTimeMillis()
    }

    override suspend fun get(url: String, accept: String): HttpResponse {
        val httpUrl = url.toHttpUrlOrNull() ?: throw AdapterException(AdapterError.ParseError("Некорректный URL"))
        try { policy.check(httpUrl) } catch (e: PolicyViolation) { throw AdapterException(AdapterError.AccessRestricted(e.message ?: "URL отклонён")) }
        if (!isOnline()) throw AdapterException(AdapterError.Offline())
        var attempt = 0
        while (true) {
            pace()
            val result = parallel.withPermit { once(httpUrl.toString(), accept) }
            when {
                result.status == 429 && attempt < 3 -> { delay(backoff(attempt, result.retryAfter)); attempt++ }
                result.status in 500..599 && attempt < 2 -> { delay(backoff(attempt, null)); attempt++ }
                result.status == 429 -> throw AdapterException(AdapterError.RateLimited(retryAfterSec = result.retryAfter?.toInt()))
                result.status == 401 -> throw AdapterException(AdapterError.AuthenticationRequired())
                result.status == 403 || result.status == 451 -> throw AdapterException(AdapterError.AccessRestricted("HTTP ${result.status}"))
                result.status !in 200..299 -> throw AdapterException(AdapterError.SourceUnavailable("HTTP ${result.status}", result.status))
                else -> return HttpResponse(result.finalUrl, result.status, result.contentType, result.body)
            }
        }
    }

    private fun backoff(attempt: Int, retryAfter: Long?): Long =
        ((retryAfter?.times(1000)) ?: (1000L shl attempt)).coerceIn(500L, 30_000L)

    private class Raw(val finalUrl: String, val status: Int, val contentType: String?, val body: String, val retryAfter: Long?)

    private suspend fun once(url: String, accept: String): Raw {
        val request = Request.Builder().url(url).header("User-Agent", userAgent).header("Accept", accept)
            .header("Accept-Language", "ru,en;q=0.8").build()
        val call = client.newCall(request)
        val done = CompletableDeferred<Response>()
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { done.completeExceptionally(e) }
            override fun onResponse(call: Call, response: Response) { done.complete(response) }
        })
        val response = try { done.await() } catch (e: CancellationException) { call.cancel(); throw e }
        catch (e: Throwable) { throw mapFailure(e) }
        return withContext(Dispatchers.IO) {
            response.use { r ->
                val ct = r.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
                val retry = r.header("Retry-After")?.toLongOrNull()
                if (r.code !in 200..299) return@use Raw(r.request.url.toString(), r.code, ct, "", retry)
                if (ct != null && ct !in ALLOWED_MIME) throw AdapterException(AdapterError.ParseError("Неподдерживаемый MIME: $ct"))
                val body = r.body ?: throw AdapterException(AdapterError.ParseError("Пустой ответ"))
                val declared = body.contentLength()
                if (declared > limits.maxBodyBytes) throw AdapterException(AdapterError.ParseError("Ответ слишком большой: $declared"))
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                body.byteStream().use { s ->
                    while (true) {
                        val n = s.read(buf); if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > limits.maxBodyBytes) throw AdapterException(AdapterError.ParseError("Ответ превышает лимит ${limits.maxBodyBytes} байт"))
                    }
                }
                val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
                Raw(r.request.url.toString(), r.code, ct, out.toString(charset.name()), retry)
            }
        }
    }

    private fun mapFailure(e: Throwable): Throwable = when (e) {
        is AdapterException -> e
        is PolicyViolation -> AdapterException(AdapterError.AccessRestricted(e.message ?: "URL отклонён"))
        is UnknownHostException -> AdapterException(if (isOnline()) AdapterError.NetworkError("Хост недоступен: ${e.message}") else AdapterError.Offline())
        is SocketTimeoutException -> AdapterException(AdapterError.NetworkError("Тайм-аут"))
        is javax.net.ssl.SSLException -> AdapterException(AdapterError.NetworkError("Ошибка TLS: ${e.message}"))
        is IOException -> AdapterException(AdapterError.NetworkError(e.message ?: "Ошибка сети"))
        else -> e
    }

    companion object {
        val ALLOWED_MIME = setOf(
            "text/html", "application/xhtml+xml", "application/xml", "text/xml", "application/rss+xml",
            "application/atom+xml", "application/json", "application/ld+json", "text/plain", "application/octet-stream",
        )
    }
}
