package pro.noodle.cinema.playback

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import pro.noodle.cinema.adapters.contract.PlaybackOption
import pro.noodle.cinema.core.net.HostPolicy

data class WebPlaybackTarget(val url: String, val domains: Set<String>, val sourcePage: String = url)

internal fun isWebPlaybackUrl(url: String, domains: Set<String>): Boolean {
    val value = url.toHttpUrlOrNull() ?: return false
    return domains.isNotEmpty() && runCatching { HostPolicy(domains).check(value) }.isSuccess &&
        NativeMedia.format(value) == null
}

internal fun webTarget(options: List<PlaybackOption>, domains: Set<String>, episode: Boolean): WebPlaybackTarget? {
    val pages = options.filterIsInstance<PlaybackOption.External>()
        .filter { !episode || it.exactEpisode }
        .filter { isWebPlaybackUrl(it.url, domains) }
    val page = pages.firstOrNull { !it.officialFrame } ?: return null
    val frame = pages.firstOrNull { it.officialFrame && it.url.toHttpUrlOrNull()?.host == page.url.toHttpUrlOrNull()?.host }
    return WebPlaybackTarget(frame?.url ?: page.url, domains, page.url)
}
