package pro.noodle.mobile.core.search

import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import pro.noodle.mobile.core.model.VideoItem

/** A provider's parser ID is not a unique item ID on redirect-list catalogues. */
object VideoCardIdentity {
    private val outbound = Regex("^(?:out|go|redirect|link)(?:[-_0-9].*)?$", RegexOption.IGNORE_CASE)

    private val dottedVideoPath = Regex("""^video\.([A-Za-z0-9]+)$""", RegexOption.IGNORE_CASE)

    /** Keep opaque routing values, path case and query order; only strip fragments. */
    fun normalizedWatch(raw: String): String {
        val clean = raw.trim().substringBefore('#')
        return runCatching {
            val uri = URI(clean)
            val host = uri.host ?: return@runCatching clean
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return@runCatching clean
            val port = uri.port.takeIf { it != -1 && !(scheme == "https" && it == 443) && !(scheme == "http" && it == 80) }
            "$scheme://${host.lowercase(Locale.ROOT)}${port?.let { ":$it" }.orEmpty()}" +
                uri.rawPath.orEmpty().ifBlank { "/" } + uri.rawQuery?.let { "?$it" }.orEmpty()
        }.getOrDefault(clean)
    }

    /** Preserve historic IDs for ordinary video pages, including IDs used by playback templates. */
    fun storageId(sourceId: String, remoteId: String, watchUrl: String): String {
        val normalized = normalizedWatch(watchUrl)
        val uri = runCatching { URI(normalized) }.getOrNull()
        val path = uri?.path.orEmpty().trim('/').substringBefore('/')
        // Some catalogues use /video.<opaque id>/<slug>. The generic parser
        // reports "video" for all these paths rather than the actual clip ID.
        val opaqueId = dottedVideoPath.matchEntire(path)?.groupValues?.get(1)
        if (opaqueId != null && (remoteId.isBlank() || remoteId == "video" || remoteId == "_")) {
            return "$sourceId|opaque-video|$opaqueId"
        }
        val routing = outbound.matches(path) && !uri?.rawQuery.isNullOrBlank()
        return if (routing) "$sourceId|route|${sha256(normalized)}"
        else "$sourceId|${remoteId.ifBlank { watchUrl }}"
    }

    /** Works for newly parsed cards and older cached rows with colliding stored IDs. */
    fun displayKey(video: VideoItem): String {
        val source = video.id.substringBefore('|', "").ifBlank {
            video.sourceBaseUrl.ifBlank { video.sourceName }
        }
        val watch = normalizedWatch(video.watchUrl.ifBlank { video.playerPageUrl })
        val page = watch.ifBlank { video.id.ifBlank { video.title } }
        return "video|${source.length}:$source|$page"
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
}
