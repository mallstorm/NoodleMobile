package pro.noodle.cinema.playback

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import pro.noodle.cinema.adapters.contract.StreamFormat
import pro.noodle.cinema.core.net.HostPolicy
import pro.noodle.cinema.core.net.HttpFetcher
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Plain, publicly declared media only. No script execution, cookies, DRM or opaque sniffed URLs. */
internal object NativeMedia {
    private const val MANIFEST_LIMIT = 512L * 1024
    private val protected = Regex("""widevine|playready|fairplay|keysystem|drmconfig|contentprotection""", RegexOption.IGNORE_CASE)
    private val preview = Regex("""(?:^|[/_.-])(?:preroll|ad|ads|promo|preview|trailer)(?:$|[/_.-])""", RegexOption.IGNORE_CASE)
    private val mediaExtensions = setOf("mp4", "m3u8", "mpd", "m4s", "ts", "aac", "mp3", "vtt", "webvtt", "cmfv", "cmfa", "m4a", "m4v")
    private val protectedMp4 = Regex("pssh|encv|enca|sinf")

    fun format(url: HttpUrl): StreamFormat? = when (url.encodedPath.lowercase(Locale.ROOT).substringAfterLast('.')) {
        "m3u8" -> StreamFormat.HLS
        "mpd" -> StreamFormat.DASH
        "mp4" -> StreamFormat.MP4
        else -> null
    }

    private fun allowed(value: String, policy: HostPolicy): HttpUrl? =
        value.toHttpUrlOrNull()?.takeIf { runCatching { policy.check(it) }.isSuccess }

    fun declared(html: String, page: String, domains: Set<String>): List<Candidate> {
        if (protected.containsMatchIn(html)) return emptyList()
        val policy = HostPolicy(domains)
        val doc = Jsoup.parse(html, page)
        return doc.select("video[src], video source[src]").asSequence()
            .filterNot { it.closest("[data-preview], [data-trailer], [data-drm]") != null }
            .mapNotNull { el ->
                val url = allowed(el.absUrl("src"), policy) ?: return@mapNotNull null
                if (format(url) == null || preview.containsMatchIn(url.encodedPath)) return@mapNotNull null
                val q = el.attr("data-quality").takeIf { it.matches(Regex("[0-9]{3,4}p?")) }
                Candidate(url.toString(), q?.let { it.trimEnd('p') + "p" })
            }.distinctBy { it.url }.take(6).toList()
    }

    fun isClearManifest(type: StreamFormat, body: String): Boolean {
        val text = body.trimStart('\uFEFF', ' ', '\r', '\n', '\t')
        return when (type) {
            StreamFormat.HLS -> text.startsWith("#EXTM3U") && !protected.containsMatchIn(text) &&
                text.lineSequence().none {
                    val line = it.trim()
                    (line.startsWith("#EXT-X-KEY:", true) || line.startsWith("#EXT-X-SESSION-KEY:", true)) &&
                        !Regex("""(?:^|[:,])\s*METHOD=NONE\s*(?:$|,)""", RegexOption.IGNORE_CASE).containsMatchIn(line)
                }
            StreamFormat.DASH -> Regex("""<(?:(?:[\w-]+):)?MPD\b""", RegexOption.IGNORE_CASE).containsMatchIn(text) &&
                !protected.containsMatchIn(text) && !Regex("(?i)<!DOCTYPE|cenc:").containsMatchIn(text)
            StreamFormat.MP4 -> false
        }
    }

    private fun responseFormat(url: HttpUrl, contentType: String?): StreamFormat? = when (contentType?.substringBefore(';')?.lowercase(Locale.ROOT)) {
        "application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl" -> StreamFormat.HLS
        "application/dash+xml" -> StreamFormat.DASH
        else -> format(url)
    }

    /** Applies to the URL itself and to every Media3 segment/child playlist. Redirects fail closed. */
    fun client(base: OkHttpClient, domains: Set<String>): OkHttpClient {
        val policy = HostPolicy(domains)
        return base.newBuilder().cache(null).cookieJar(CookieJar.NO_COOKIES)
            .followRedirects(false).followSslRedirects(false).callTimeout(18, TimeUnit.SECONDS).apply {
            interceptors().add(0, okhttp3.Interceptor { chain ->
                val req = chain.request()
                policy.check(req.url)
                if (req.url.encodedPath.substringAfterLast('.').lowercase(Locale.ROOT) !in mediaExtensions)
                    throw IOException("Неподдерживаемый тип ресурса потока")
                val response = chain.proceed(req)
                try {
                    val type = responseFormat(req.url, response.header("Content-Type"))
                    if (response.isSuccessful && req.method == "GET" && (type == StreamFormat.HLS || type == StreamFormat.DASH)) {
                        val check = response.peekBody(MANIFEST_LIMIT + 1)
                        if (check.contentLength() > MANIFEST_LIMIT || !isClearManifest(type, check.string()))
                            throw IOException("Закрытый или неподдерживаемый манифест")
                    }
                    response
                } catch (e: Exception) {
                    response.close()
                    throw e
                }
            })
        }.build()
    }

    suspend fun resolve(base: OkHttpClient, fetcher: HttpFetcher, page: String, domains: Set<String>, preferred: String): ResolvedStream? {
        val policy = HostPolicy(domains)
        val url = allowed(page, policy) ?: return null
        val referer: String
        val candidates: List<Candidate>
        if (format(url) != null) {
            if (preview.containsMatchIn(url.encodedPath)) return null
            candidates = listOf(Candidate(url.toString(), null))
            referer = ""
        } else {
            val html = fetcher.get(url.toString())
            referer = allowed(html.url, policy)?.toString() ?: return null
            candidates = declared(html.body, referer, domains)
        }
        // Try requested quality first, and adaptive formats first for Auto.
        val ranked = candidates.mapNotNull { c ->
            format(c.url.toHttpUrlOrNull() ?: return@mapNotNull null)?.let { ResolvedStream(c.url, it, c.quality, referer) }
        }.toMutableList()
        val net = client(base, domains)
        return withContext(Dispatchers.IO) {
            while (ranked.isNotEmpty()) {
                ensureActive()
                val next = StreamResolver.pick(ranked, preferred) ?: break
                ranked.remove(next)
                val b = Request.Builder().url(next.url).header("User-Agent", "NoodleCinema/1.0")
                if (referer.isNotEmpty()) b.header("Referer", referer)
                if (next.format == StreamFormat.MP4) b.header("Range", "bytes=0-65535")
                val good = try {
                    net.newCall(b.build()).execute().use { r ->
                        if (!r.isSuccessful) false
                        else if (next.format != StreamFormat.MP4) true // checked by the client above
                        else {
                            val ct = r.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
                            val header = r.peekBody(65536).bytes().toString(Charsets.ISO_8859_1)
                            (ct.startsWith("video/mp4") || ct.startsWith("application/octet-stream")) &&
                                header.length >= 12 && header.substring(4, 8) == "ftyp" && !protectedMp4.containsMatchIn(header)
                        }
                    }
                } catch (e: CancellationException) { throw e } catch (_: IOException) { false }
                if (good) return@withContext next
            }
            null
        }
    }
}
