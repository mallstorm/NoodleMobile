package pro.noodle.mobile.core.resolver

import pro.noodle.mobile.core.engine.EngineRegistry
import pro.noodle.mobile.core.engine.runtime.*
import pro.noodle.mobile.core.model.*

data class ResolverDocument(val text: String, val effectiveUrl: String)

fun interface ResolverFetcher {
    fun fetch(url: String): String?

    /** HTTP callers should preserve the response URL after a successfully validated redirect. */
    fun fetchDocument(url: String): ResolverDocument? = fetch(url)?.let { ResolverDocument(it, url) }

    companion object {
        fun withEffectiveUrl(load: (String) -> ResolverDocument?): ResolverFetcher = object : ResolverFetcher {
            override fun fetch(url: String): String? = load(url)?.text
            override fun fetchDocument(url: String): ResolverDocument? = load(url)
        }
    }
}

data class ResolverLimits(
    val maxHlsManifests: Int = 6,
    val maxDashManifests: Int = 4,
    val maxFollowUpPages: Int = 8,
    val maxIframeDepth: Int = 3,
)

object ResolverPipeline {
    fun resolve(
        initialText: String,
        pageUrl: String,
        primaryEngine: String,
        strategies: List<String>,
        fetcher: ResolverFetcher? = null,
        limits: ResolverLimits = ResolverLimits(),
    ): EngineResolveResult {
        val pipelineFetcher = fetcher
        val strategyList = mutableListOf<String>()
        val seenStrategies = linkedSetOf<String>()
        val seenPages = linkedSetOf(pageUrl)
        val seenManifests = linkedSetOf<String>()
        val pages = ArrayDeque<Pair<String, Int>>()

        fun normalize(value: String): String {
            val key = value.trim().lowercase()
            return when (key) {
                "html5", "open_graph", "video_object", "generic" -> "generic_html5"
                "player_config", "js_player" -> "generic_player_config"
                "hls", "m3u8", "hls_master", "hls_playlist" -> "hls_manifest"
                "dash", "mpd", "mpeg_dash" -> "dash_manifest"
                "jwplayer", "jw_player" -> "jwplayer_config"
                "videojs", "video_js" -> "videojs_config"
                "iframe", "iframes", "embed_chain" -> "iframe_chain"
                "oembed", "official_embed" -> "oembed_provider"
                else -> EngineRegistry.normalizeId(key)
            }
        }

        fun addStrategy(value: String) {
            val normalized = normalize(value)
            if (normalized.isNotBlank() && seenStrategies.add(normalized)) {
                strategyList += normalized
            }
        }

        addStrategy(primaryEngine)
        strategies.forEach(::addStrategy)
        listOf(
            "jwplayer_config",
            "videojs_config",
            "generic_player_config",
            "generic_html5",
            "oembed_provider",
            "iframe_chain",
        ).forEach(::addStrategy)

        if (initialText.trimStart().startsWith("#EXTM3U", true) || pageUrl.contains(".m3u8", true)) {
            addStrategy("hls_manifest")
        }
        if (initialText.contains("<mpd", true) || pageUrl.contains(".mpd", true)) {
            addStrategy("dash_manifest")
        }

        var result = EngineResolveResult()

        fun merge(source: EngineResolveResult, referrer: String) {
            if (!source.handled) return
            val mergedSources = (result.sources + source.sources).distinctBy { it.url }
            val mergedVariants = (result.variants + source.variants)
                .distinctBy { "${it.id}|${it.label}|${it.bandwidth}".lowercase() }
            val mergedAudio = (result.audioTracks + source.audioTracks)
                .distinctBy { "${it.id}|${it.language}|${it.label}".lowercase() }
            val mergedTracks = (result.tracks + source.tracks).distinctBy { it.url }
            val mergedFollowUps = (result.followUpPages + source.followUpPages).distinct()
            val mediaReferrers = LinkedHashMap(result.mediaReferrers)
            source.sources.forEach { mediaReferrers.putIfAbsent(it.url, referrer) }
            result = result.copy(
                handled = true,
                success = result.success || source.success,
                title = result.title.ifBlank { source.title },
                thumbnailUrl = result.thumbnailUrl.ifBlank { source.thumbnailUrl },
                playerPageUrl = if (result.sources.isEmpty() && source.sources.isNotEmpty()) referrer
                    else result.playerPageUrl.ifBlank { source.playerPageUrl },
                mediaReferrers = mediaReferrers,
                sources = mergedSources,
                variants = mergedVariants,
                audioTracks = mergedAudio,
                tracks = mergedTracks,
                followUpPages = mergedFollowUps,
                errorCode = result.errorCode.ifBlank { source.errorCode },
                errorMessage = result.errorMessage.ifBlank { source.errorMessage },
            )
        }

        fun queue(url: String, depth: Int) {
            if (url.isBlank() || depth > limits.maxIframeDepth) return
            if (seenPages.add(url)) pages += url to depth
        }

        fun runStrategies(body: String, url: String, depth: Int) {
            strategyList.forEach { strategy ->
                val engine = RuntimeEngineRegistry.find(strategy) ?: return@forEach
                val step = engine.resolvePlayback(body, url)
                if (step.handled) {
                    merge(step, url)
                    step.followUpPages.forEach { queue(it, depth + 1) }
                }
            }
        }

        fun removeSource(url: String) {
            result = result.copy(
                sources = result.sources.filterNot { it.url.equals(url, true) },
                success = result.sources.any { !it.url.equals(url, true) } || result.variants.isNotEmpty(),
            )
        }

        fun expand(
            engineId: String,
            max: Int,
            drmCode: String,
            isCandidate: (MediaSource) -> Boolean,
        ) {
            val activeFetcher = pipelineFetcher ?: return
            val engine = RuntimeEngineRegistry.find(engineId) ?: return
            val candidates = result.sources
                .filter(isCandidate)
                .map { it.url }
                .filter { seenManifests.add("$engineId|$it") }
                .take(max)
            for (url in candidates) {
                val doc = activeFetcher.fetchDocument(url) ?: continue
                val effective = doc.effectiveUrl.ifBlank { url }
                seenManifests.add("$engineId|${effective}")
                val step = engine.resolvePlayback(doc.text, effective)
                if (step.handled) {
                    if (step.errorCode.equals(drmCode, true)) removeSource(url)
                    merge(step, result.mediaReferrers[url] ?: pageUrl)
                }
            }
        }

        fun expandAdaptive() {
            expand("hls_manifest", limits.maxHlsManifests, "HLS_DRM_UNSUPPORTED") {
                it.protocol.equals("hls", true) ||
                    it.mimeType.contains("mpegurl", true) ||
                    it.url.contains(".m3u8", true)
            }
            expand("dash_manifest", limits.maxDashManifests, "DASH_DRM_UNSUPPORTED") {
                it.protocol.equals("dash", true) ||
                    it.mimeType.contains("dash+xml", true) ||
                    it.url.contains(".mpd", true)
            }
        }

        runStrategies(initialText, pageUrl, 0)
        expandAdaptive()

        var followed = 0
        while (pipelineFetcher != null && pages.isNotEmpty() && followed < limits.maxFollowUpPages) {
            val (url, depth) = pages.removeFirst()
            followed++
            val doc = pipelineFetcher.fetchDocument(url) ?: continue
            if (doc.text.isBlank()) continue
            val effective = doc.effectiveUrl.ifBlank { url }
            if (effective != url && !seenPages.add(effective)) continue
            runStrategies(doc.text, effective, depth)
            expandAdaptive()
        }

        result = when {
            result.success &&
                !result.errorCode.equals("HLS_DRM_UNSUPPORTED", true) &&
                !result.errorCode.equals("DASH_DRM_UNSUPPORTED", true) -> result.copy(
                errorCode = "",
                errorMessage = "",
            )
            result.handled && result.errorCode.isBlank() -> result.copy(
                errorCode = "RESOLVER_PIPELINE_EMPTY",
                errorMessage = "Ни одна стратегия не вернула воспроизводимый источник.",
            )
            else -> result
        }
        return result
    }
}
