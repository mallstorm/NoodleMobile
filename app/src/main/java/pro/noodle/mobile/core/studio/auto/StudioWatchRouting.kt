package pro.noodle.mobile.core.studio.auto

import java.net.URI
import java.util.Locale

/** Classifies repeated cross-site watch redirects, not links to an iframe or media CDN. */
internal object StudioWatchRouting {
    const val EXTERNAL_PROVIDER_REQUIRED = "AUTO_EXTERNAL_PROVIDER_REQUIRED"

    fun externalHost(siteHost: String, requestedUrl: String, finalUrl: String): String {
        val site = siteHost.lowercase(Locale.ROOT).trimEnd('.')
        val requested = host(requestedUrl)
        val final = host(finalUrl)
        if (site.isBlank() || requested.isBlank() || final.isBlank() || requested == final) return ""
        if (!withinSite(requested, site) || withinSite(final, site)) return ""
        return final
    }

    /** Single failures, mixed routing and sampled media candidates are inconclusive. */
    fun unverifiedHosts(samples: List<Pair<Boolean, String>>): List<String> {
        if (samples.size < 2 || samples.any { (candidate, host) -> candidate || host.isBlank() }) return emptyList()
        return samples.map { it.second }.distinct().sorted().take(6)
    }

    private fun withinSite(host: String, site: String) = host == site || host.endsWith(".$site")

    private fun host(url: String) = runCatching {
        val uri = URI(url)
        if (!uri.scheme.equals("https", true) || uri.rawUserInfo != null) ""
        else uri.host.orEmpty().lowercase(Locale.ROOT).trimEnd('.')
    }.getOrDefault("")
}
