package pro.noodle.cinema.playback

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import pro.noodle.cinema.adapters.contract.StreamFormat
import pro.noodle.cinema.core.net.HttpFetcher
import pro.noodle.cinema.studio.SiteAnalyzer

data class ResolvedStream(val url: String, val format: StreamFormat, val quality: String?, val referer: String)

object BrowserLikeUa { const val VALUE = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36 NoodleMobilePro/1.0" }

data class Extracted(val streams: List<Candidate>, val iframes: List<String>, val drm: Boolean)
data class Candidate(val url: String, val quality: String?)

/**
 * Static extraction of publicly referenced media from a page: <video>/<source>, og:video, JSON-LD, player configs ("file":"…", "[720p]https://…").
 * It never executes scripts, never decodes obfuscated code and drops anything that signals DRM.
 */
object StreamExtractor {
    private val MEDIA = Regex("""https://[^\s"'<>\\()\[\]]+?\.(?:m3u8|mpd|mp4)(?:\?[^\s"'<>\\()\[\]]*)?""", RegexOption.IGNORE_CASE)
    private val TAGGED = Regex("""\[(\d{3,4})p?]\s*(https://[^\s"'<>\\,\[\]]+)""", RegexOption.IGNORE_CASE)
    private val ADS = Regex("""preroll|/ads?/|adserver|doubleclick|googlesyndication|/promo/|trailer""", RegexOption.IGNORE_CASE)
    private val DRM = Regex("""widevine|playready|fairplay|"keySystem"|drmConfig|"drm"\s*:\s*\{""", RegexOption.IGNORE_CASE)
    private val Q = Regex("""(2160|1440|1080|720|480|360|240)p?""")

    fun extract(rawHtml: String, pageUrl: String): Extracted {
        val html = rawHtml.replace("\\/", "/").replace("\\u0026", "&").replace("&amp;", "&")
        val found = LinkedHashMap<String, String?>()
        fun add(u: String, q: String? = null) { if (u.startsWith("https://") && !ADS.containsMatchIn(u)) { val k = u.trimEnd('.', ',', ';'); if (k !in found || (found[k] == null && q != null)) found[k] = q ?: Q.find(k.substringAfter("://").substringAfter('/'))?.groupValues?.get(1)?.let { "${it}p" } } }
        TAGGED.findAll(html).forEach { m -> if (MEDIA.matches(m.groupValues[2]) || m.groupValues[2].contains(Regex("\\.(m3u8|mpd|mp4)"))) add(m.groupValues[2], m.groupValues[1] + "p") }
        val doc = Jsoup.parse(html, pageUrl)
        doc.select("video[src], video source[src], source[src]").forEach { add(it.absUrl("src")) }
        doc.select("meta[property=og:video], meta[property=og:video:url], meta[property=og:video:secure_url]").forEach { add(it.attr("content")) }
        MEDIA.findAll(html).forEach { add(it.value) }
        val iframes = doc.select("iframe[src], iframe[data-src]").map { it.absUrl("src").ifEmpty { it.absUrl("data-src") } }.filter { it.startsWith("https://") && !ADS.containsMatchIn(it) }.distinct().take(3)
        return Extracted(found.map { Candidate(it.key, it.value) }, iframes, DRM.containsMatchIn(html))
    }
}

/** Finds a direct stream behind an official page and verifies it (HLS/DASH playlists are checked for DRM, MP4 by HEAD). Honours robots.txt for every page it fetches. */
class StreamResolver(private val client: OkHttpClient, private val fetcherFor: (Set<String>) -> HttpFetcher) {

    suspend fun resolve(pageUrl: String): List<ResolvedStream> {
        val seen = HashSet<String>(); val queue = ArrayDeque<Pair<String, Int>>(); queue += pageUrl to 0
        var pages = 0
        while (queue.isNotEmpty() && pages < 5) {
            val (u, depth) = queue.removeFirst(); if (!seen.add(u)) continue
            val host = u.toHttpUrlOrNull()?.host ?: continue
            val html = try { fetcherFor(setOf(SiteAnalyzer.baseDomain(host))).get(u).body } catch (e: CancellationException) { throw e } catch (e: Exception) { continue }
            pages++
            val ex = StreamExtractor.extract(html, u)
            if (ex.drm) continue
            val ok = ex.streams.take(6).mapNotNull { probe(it, u) }
            if (ok.isNotEmpty()) return ok
            if (depth < 2) ex.iframes.forEach { queue += it to depth + 1 }
        }
        return emptyList()
    }

    /** Verifies candidates found by other means (e.g. the WebView sniffer). */
    suspend fun verify(urls: List<String>, referer: String): List<ResolvedStream> = urls.distinct().take(6).mapNotNull { probe(Candidate(it, null), referer) }

    private suspend fun probe(c: Candidate, referer: String): ResolvedStream? = withContext(Dispatchers.IO) {
        val u = c.url.toHttpUrlOrNull() ?: return@withContext null
        if (u.scheme != "https") return@withContext null
        try { pro.noodle.cinema.core.net.SafeDns().lookup(u.host) } catch (e: Exception) { return@withContext null }
        fun req(method: String) = Request.Builder().url(u).header("Referer", referer).header("User-Agent", BrowserLikeUa.VALUE)
            .apply { if (method == "HEAD") head() else header("Range", "bytes=0-524287") }.build()
        val path = u.encodedPath.lowercase()
        try {
            when {
                path.endsWith(".m3u8") -> client.newCall(req("GET")).execute().use { r ->
                    if (!r.isSuccessful) return@use null
                    val body = r.body?.source()?.let { s -> s.request(512 * 1024); s.buffer.clone().readUtf8() } ?: return@use null
                    if (!body.trimStart().startsWith("#EXTM3U")) return@use null
                    if (body.contains("SAMPLE-AES", true) || body.contains("com.apple.streamingkeydelivery", true) || body.contains("widevine", true) || body.contains("playready", true)) return@use null
                    val q = Regex("RESOLUTION=\\d+x(\\d+)").findAll(body).mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull()?.let { "${it}p" }
                    ResolvedStream(c.url, StreamFormat.HLS, q ?: c.quality, referer)
                }
                path.endsWith(".mpd") -> client.newCall(req("GET")).execute().use { r ->
                    if (!r.isSuccessful) return@use null
                    val body = r.body?.source()?.let { s -> s.request(512 * 1024); s.buffer.clone().readUtf8() } ?: return@use null
                    if (!body.contains("<MPD", true) || body.contains("ContentProtection", true)) return@use null
                    ResolvedStream(c.url, StreamFormat.DASH, c.quality, referer)
                }
                else -> client.newCall(req("HEAD")).execute().use { r ->
                    val ct = r.header("Content-Type").orEmpty().lowercase()
                    if (r.isSuccessful && (ct.startsWith("video/") || ct.contains("octet-stream") || ct.contains("mp4"))) ResolvedStream(c.url, StreamFormat.MP4, c.quality, referer) else null
                }
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
    }

    companion object {
        /** Picks the stream closest to the preferred quality ("auto" → best). */
        fun pick(list: List<ResolvedStream>, preferred: String): ResolvedStream? {
            if (list.isEmpty()) return null
            fun h(s: ResolvedStream) = s.quality?.filter { it.isDigit() }?.toIntOrNull() ?: 0
            val want = preferred.filter { it.isDigit() }.toIntOrNull()
            return if (want == null) list.sortedByDescending { if (it.format == StreamFormat.HLS) 100000 else h(it) }.first()
            else list.minByOrNull { if (h(it) == 0) Int.MAX_VALUE - 1 else kotlin.math.abs(h(it) - want) }
        }
    }
}
