package pro.noodle.mobile.core.search

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import pro.noodle.mobile.core.adapter.AdapterDefinition
import pro.noodle.mobile.core.engine.impl.AutoCards
import pro.noodle.mobile.core.engine.runtime.SearchUrls
import pro.noodle.mobile.core.engine.runtime.EngineParsing
import pro.noodle.mobile.core.engine.runtime.searchRequest
import pro.noodle.mobile.core.engine.runtime.RuntimeEngineRegistry
import pro.noodle.mobile.core.model.VideoItem
import pro.noodle.mobile.core.network.NetworkPolicy
import pro.noodle.mobile.core.network.SecureHttpClient
import pro.noodle.mobile.core.security.UrlPolicy
import pro.noodle.mobile.core.settings.SourceOverridesRepository
import pro.noodle.mobile.core.source.RuntimeAdapterRepository
import pro.noodle.mobile.core.source.SourceRuntimeDiagnosticsStore
import java.net.URI

data class SourceSearchError(val sourceId: String, val sourceName: String, val errorCode: String, val message: String)
data class SearchBatch(val items: List<VideoItem>, val errors: List<SourceSearchError>)

class BundledSearchRepository(
    context: Context,
    private val http: SecureHttpClient = SecureHttpClient(),
    private val parallelism: Int = 4,
) {
    private val runtimeRepo = RuntimeAdapterRepository(context.applicationContext)
    private val overrides = SourceOverridesRepository(context.applicationContext)
    private val diagnostics = SourceRuntimeDiagnosticsStore(context.applicationContext)

    // Shared by every search call, including pagination. Keep the socket/parser fan-out modest on
    // memory-sensitive Android devices rather than allowing page bursts to multiply allocations.
    private val networkSemaphore = Semaphore(parallelism.coerceIn(1, 4))

    /**
     * RuntimeAdapterRepository verifies package integrity by hashing every file. adapterFor() is
     * called repeatedly while ranking cards and loading thumbnails, so doing a fresh listAll() for
     * each card turns result rendering into a disk/SHA storm. Refresh once at search start and use
     * the verified definitions as an in-memory snapshot for the rest of that result generation.
     */
    @Volatile
    private var adapterSnapshot: List<AdapterDefinition> = emptyList()

    private val appContext = context.applicationContext
    private val portalSearch = pro.noodle.mobile.core.portal.PortalSearch(appContext, http)

    fun hasAdapters(): Boolean = runtimeRepo.listAll().isNotEmpty() ||
        pro.noodle.mobile.core.portal.PortalHosts.searchable().any { pro.noodle.mobile.core.portal.PortalPrefs.enabled(appContext, it.id) }

    private fun allAdapters(): List<AdapterDefinition> {
        val cached = adapterSnapshot
        if (cached.isNotEmpty()) return cached
        return runtimeRepo.listAll().map { it.definition }.also { adapterSnapshot = it }
    }

    private suspend fun activeAdapters(): List<AdapterDefinition> {
        val disabled = overrides.disabledSourceIds.first()
        val forced = overrides.forceEnabledSourceIds.first()
        val solo = overrides.soloSourceId.first()
        val runtime = runtimeRepo.listAll()
        adapterSnapshot = runtime.map { it.definition }
        return runtime
            .filter { it.compatibility.compatible && it.packageInfo.valid }
            .map { it.definition }
            .filter { d ->
                val id = d.id.lowercase()
                val enabled = (d.enabled || id in forced) && id !in disabled
                enabled && (solo.isBlank() || id == solo)
            }
    }

    suspend fun search(query: String, page: Int = -1, maxPerSource: Int = 20): SearchBatch = coroutineScope {
        if (query.isBlank()) return@coroutineScope SearchBatch(emptyList(), emptyList())
        val adapters = activeAdapters()
        directUrlResult(query, adapters)?.let { return@coroutineScope enrichDirect(it) }
        // Запрос ищем в двух написаниях: «Анна Бали» + «Anna Bali», «ne snimaya» + «не снимая».
        val queries = listOfNotNull(query, pro.noodle.mobile.core.source.SourceNames.altQuery(query))
        // Порталы (VK/OK/Mail.ru/Rutube): отдельный список, у них свой таймаут (скрытый браузер медленнее обычного запроса).
        val portalDeferred = pro.noodle.mobile.core.portal.PortalHosts.searchable()
            .filter { pro.noodle.mobile.core.portal.PortalPrefs.enabled(appContext, it.id) }
            .map { portal ->
                async {
                    try {
                        val r = withTimeoutOrNull(PORTAL_SEARCH_TIMEOUT_MS) { portalSearch.search(portal, query, page, maxPerSource) }
                            ?: (emptyList<VideoItem>() to SourceSearchError(portal.id, portal.name, "SEARCH_TIMEOUT", "${portal.name} не ответил вовремя."))
                        if (page < 0) pro.noodle.mobile.core.portal.PortalPrefs.setStatus(appContext, portal.id,
                            if (r.first.isNotEmpty()) "последний поиск: найдено ${r.first.size}" else "последний поиск: ${r.second?.message ?: "ничего не найдено"}")
                        r
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (e: Exception) {
                        emptyList<VideoItem>() to SourceSearchError(portal.id, portal.name, "SEARCH_SOURCE_EXCEPTION", e.message ?: e.javaClass.simpleName)
                    }
                }
            }
        val parts = adapters.map { adapter ->
            async {
                val perQuery = queries.map { q ->
                    async {
                        networkSemaphore.withPermit {
                            try {
                                withTimeoutOrNull(SOURCE_SEARCH_TIMEOUT_MS) {
                                    searchOne(adapter, q, page, maxPerSource)
                                } ?: (emptyList<VideoItem>() to SourceSearchError(
                                    adapter.id,
                                    pro.noodle.mobile.core.source.SourceNames.short(adapter.name, adapter.baseUrl),
                                    "SEARCH_TIMEOUT",
                                    "Источник не ответил за ${SOURCE_SEARCH_TIMEOUT_MS / 1000} с.",
                                ))
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (e: Exception) {
                                emptyList<VideoItem>() to SourceSearchError(
                                    adapter.id,
                                    pro.noodle.mobile.core.source.SourceNames.short(adapter.name, adapter.baseUrl),
                                    "SEARCH_SOURCE_EXCEPTION",
                                    e.message ?: e.javaClass.simpleName,
                                )
                            }
                        }
                    }
                }.awaitAll()
                val items = perQuery.flatMap { it.first }
                // Ошибка латинского варианта не важна, если что-то нашлось; ошибку берём у основного запроса.
                items to (if (items.isNotEmpty()) null else perQuery.firstOrNull()?.second)
            }
        }.awaitAll()
        val allParts = parts + portalDeferred.awaitAll()
        SearchBatch(
            allParts.flatMap { it.first }
                .distinctBy(VideoCardIdentity::displayKey),
            allParts.mapNotNull { it.second },
        )
    }

    /** Fast watch-page path: load related cards only from the current SNP first. */
    suspend fun searchSameSource(
        video: VideoItem,
        query: String,
        page: Int = -1,
        maxPerSource: Int = 8,
    ): SearchBatch {
        if (query.isBlank()) return SearchBatch(emptyList(), emptyList())
        val adapter = adapterFor(video)
            ?: return SearchBatch(emptyList(), listOf(SourceSearchError(
                "related",
                video.sourceName,
                "RELATED_SOURCE_NOT_FOUND",
                "SNP текущего источника не найден.",
            )))
        val result = try {
            networkSemaphore.withPermit {
                withTimeoutOrNull(RELATED_SEARCH_TIMEOUT_MS) {
                    searchOne(adapter, query, page, maxPerSource.coerceIn(4, 32))
                }
            } ?: (emptyList<VideoItem>() to SourceSearchError(
                adapter.id,
                pro.noodle.mobile.core.source.SourceNames.short(adapter.name, adapter.baseUrl),
                "RELATED_TIMEOUT",
                "Похожие видео загружались слишком долго.",
            ))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            emptyList<VideoItem>() to SourceSearchError(
                adapter.id,
                pro.noodle.mobile.core.source.SourceNames.short(adapter.name, adapter.baseUrl),
                "RELATED_SOURCE_EXCEPTION",
                e.message ?: e.javaClass.simpleName,
            )
        }
        return SearchBatch(result.first, listOfNotNull(result.second))
    }


    /** Fetch related watch-page cards through the current source's validated parser/host policy. */
    suspend fun relatedFromWatchPage(video: VideoItem, maxPerSource: Int = 12): SearchBatch {
        val adapter = adapterFor(video) ?: return SearchBatch(emptyList(), emptyList())
        val watch = normalizeAllowed(video.watchUrl, adapter) ?: return SearchBatch(emptyList(), emptyList())
        val net = try {
            withTimeoutOrNull(RELATED_SEARCH_TIMEOUT_MS) {
                networkSemaphore.withPermit {
                    http.fetchText(watch, NetworkPolicy(adapter.allowedHosts, allowCookies = adapter.allowCookies), adapter.id)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return SearchBatch(emptyList(), emptyList())
        if (!net.success) return SearchBatch(emptyList(), emptyList())

        val engine = RuntimeEngineRegistry.find(adapter.engine) ?: return SearchBatch(emptyList(), emptyList())
        val finalUrl = net.finalUrl.ifBlank { watch }
        val finalBase = originOf(finalUrl, adapter.baseUrl)
        val maximum = maxPerSource.coerceIn(4, 40)
        val parsed = runCatching {
            val request = adapter.searchRequest("", -1, maximum)
            val inferred = engine.parseSearch(net.text, request.copy(baseUrl = finalBase))
            val learned = adapter.linkPattern.takeIf { it.isNotBlank() }
                ?.let { Regex(it, RegexOption.IGNORE_CASE) }
                ?.let { AutoCards.extract(net.text, finalUrl, it, maximum) }
                .orEmpty()
            CardEnricher.enrich(learned + inferred, net.text, finalUrl, adapter)
        }.getOrDefault(emptyList())

        val items = parsed.mapNotNull { card ->
            val url = normalizeAllowed(card.watchPath, adapter, baseUrl = finalBase) ?: return@mapNotNull null
            if (url.equals(watch, true)) return@mapNotNull null
            val thumb = normalizeAllowed(card.thumbnailUrl, adapter, allowBlank = true, baseUrl = finalBase).orEmpty()
            val remote = card.remoteId.ifBlank { url }
            val stableId = VideoCardIdentity.storageId(adapter.id, card.remoteId, url)
            VideoItem(
                id = stableId,
                remoteId = card.remoteId,
                watchUrl = url,
                title = card.title.ifBlank { remote.substringAfterLast('/') },
                thumbnailUrl = thumb,
                duration = card.durationText,
                views = card.viewsText,
                sourceName = pro.noodle.mobile.core.source.SourceNames.short(adapter.name, adapter.baseUrl),
                sourceBaseUrl = adapter.baseUrl,
                sourceEngine = adapter.engine,
                playerPageUrl = url,
                favoriteKey = stableId,
            )
        }.distinctBy(VideoCardIdentity::displayKey).let { ServiceCardFilter.filterBatch(it) }.take(maximum)
        return SearchBatch(items, emptyList())
    }

    /** Для вставленной ссылки подтягиваем настоящее название и превью со страницы (не дольше 8 с). */
    private suspend fun enrichDirect(batch: SearchBatch): SearchBatch {
        val v = batch.items.singleOrNull() ?: return batch
        val a = adapterFor(v) ?: return batch
        val net = withTimeoutOrNull(8_000L) {
            http.fetchText(v.watchUrl, NetworkPolicy(a.allowedHosts, allowCookies = a.allowCookies, maxResponseBytes = 512 * 1024), a.id)
        }?.takeIf { it.success } ?: return batch
        val title = EngineParsing.titleFromHtml(net.text).replace(Regex("\\s+[-|–—]\\s+(?:смотреть|watch).*$", RegexOption.IGNORE_CASE), "").trim()
        val pageUrl = EngineParsing.baseHref(net.text, net.finalUrl.ifBlank { v.watchUrl })
        val thumb = EngineParsing.imageFromHtml(net.text, pageUrl).ifBlank {
            // Нет og:image — ищем превью в других типичных местах: twitter:image, image_src, JSON-LD, poster/ImageURL плеера.
            val raw = listOf(
                "<meta[^>]+(?:property|name)=[\"']twitter:image(?::src)?[\"'][^>]+content=[\"']([^\"']+)[\"']",
                "<meta[^>]+content=[\"']([^\"']+)[\"'][^>]+(?:property|name)=[\"']twitter:image[\"']",
                "<link[^>]+rel=[\"']image_src[\"'][^>]+href=[\"']([^\"']+)[\"']",
                "\"thumbnailUrl\"\\s*:\\s*\\[?\\s*\"([^\"]+)\"",
                "(?:ImageURL|poster|thumbnail|thumb)\\w*\\s*[:=]\\s*[\"']((?:https?:)?//[^\"']+\\.(?:jpe?g|png|webp)[^\"']*)[\"']",
                "<video[^>]+poster=[\"']([^\"']+)[\"']",
            ).firstNotNullOfOrNull { re -> EngineParsing.first(net.text, re).takeIf { it.isNotBlank() } }.orEmpty()
            if (raw.isBlank()) "" else EngineParsing.absolute(raw.replace("\\/", "/"), pageUrl)
        }
        val genericTitle = Regex("^(?:vk\\s*видео|вконтакте|vk|видео|ok\\.ru|одноклассники|rutube|mail\\.ru.*)$", RegexOption.IGNORE_CASE).matches(title.trim())
        return SearchBatch(listOf(v.copy(
            title = if (genericTitle) v.title else title.ifBlank { v.title },
            thumbnailUrl = normalizeAllowed(thumb, a, allowBlank = true, baseUrl = originOf(net.finalUrl, a.baseUrl)).orEmpty(),
        )), batch.errors)
    }

    private fun directUrlResult(query: String, adapters: List<AdapterDefinition>): SearchBatch? {
        val raw = query.trim()
        if (!raw.startsWith("https://", true) && !raw.startsWith("http://", true)) return null
        val decision = UrlPolicy.evaluateNavigation(raw, allowHttp = false, resolveDns = false)
        if (!decision.allowed) return SearchBatch(
            emptyList(),
            listOf(SourceSearchError("direct-url", "Прямая ссылка", decision.errorCode, decision.reason)),
        )
        val host = runCatching { URI(decision.normalizedUrl).host.orEmpty() }.getOrDefault("")
        val portal = pro.noodle.mobile.core.portal.PortalHosts.match(decision.normalizedUrl)
        val adapter = adapters.firstOrNull { a -> a.allowedHosts.isEmpty() || UrlPolicy.isHostAllowed(host, a.allowedHosts) }
            ?: portal?.adapter
            ?: return SearchBatch(
                emptyList(),
                listOf(SourceSearchError("direct-url", "Прямая ссылка", "DIRECT_URL_SOURCE_NOT_FOUND", "Для этого домена нет включённого SNP.")),
            )
        val usePortal = portal != null && adapter.id == portal.adapter.id
        val watch = if (usePortal) portal!!.canonicalUrl else decision.normalizedUrl
        val id = if (usePortal) portal!!.cardId else decision.normalizedUrl.substringBefore('?').trimEnd('/').substringAfterLast('/')
            .ifBlank { decision.normalizedUrl.hashCode().toUInt().toString(16) }
        return SearchBatch(
            listOf(
                VideoItem(
                    id = "${adapter.id}|$id",
                    remoteId = id,
                    watchUrl = watch,
                    title = if (usePortal) "${adapter.name} · $id" else id.replace(Regex("\\.(?:html?|php|aspx?)$", RegexOption.IGNORE_CASE), "").replace(Regex("[-_]\\d+$"), "").replace('-', ' ').replace('_', ' '),
                    sourceName = pro.noodle.mobile.core.source.SourceNames.short(adapter.name, adapter.baseUrl),
                    sourceBaseUrl = adapter.baseUrl,
                    sourceEngine = adapter.engine,
                    playerPageUrl = watch,
                    favoriteKey = "${adapter.id}|$id",
                ),
            ),
            emptyList(),
        )
    }

    /** Existing favorite/history items may still resolve after the source is disabled for search. */
    fun adapterFor(video: VideoItem): AdapterDefinition? {
        if (video.id.startsWith("portal-")) pro.noodle.mobile.core.portal.PortalHosts.byId(video.id.substringBefore('|'))?.let { return it }
        val adapters = allAdapters()
        // Two SNPs may share the same site. The card's ID identifies the actual provider.
        val sourceId = video.id.substringBefore('|').takeIf { '|' in video.id }.orEmpty()
        return adapters.firstOrNull { it.id.equals(sourceId, true) }
            ?: adapters.firstOrNull {
                it.baseUrl.equals(video.sourceBaseUrl, true) || it.name.equals(video.sourceName, true)
            }
    }

    private val mirrorStore = pro.noodle.mobile.core.source.MirrorStore(context.applicationContext)

    private suspend fun searchOne(
        a: AdapterDefinition,
        q: String,
        page: Int,
        max: Int,
        mirrorDepth: Int = 0,
    ): Pair<List<VideoItem>, SourceSearchError?> {
        val engine = RuntimeEngineRegistry.find(a.engine)
            ?: return emptyList<VideoItem>() to SourceSearchError(a.id, pro.noodle.mobile.core.source.SourceNames.short(a.name, a.baseUrl), "ENGINE_NOT_IMPLEMENTED", "Runtime engine ${a.engine} отсутствует.")
        val req = a.searchRequest(q, page, max)
        val primary = SearchUrls.candidates(engine, req)
        val candidates = searchCandidates(primary, a.baseUrl, q, page, legacyFallbacks = engine.id != "auto_catalog")
        if (candidates.isEmpty()) return emptyList<VideoItem>() to SourceSearchError(a.id, pro.noodle.mobile.core.source.SourceNames.short(a.name, a.baseUrl), "SEARCH_URL_EMPTY", "Engine не сформировал search URL.")
        var lastError: SourceSearchError? = null
        var hadSuccessfulResponse = false
        var sawUnmatchedCards = false
        var pastLastPage = false
        for (url in candidates) {
            val started = System.currentTimeMillis()
            var net = http.fetchText(url, NetworkPolicy(a.allowedHosts, allowCookies = a.allowCookies), a.id)
            // Сбой связи, «слишком часто» (429) или 5xx — одна повторная попытка после паузы.
            if (!net.success && (net.errorCode == "HTTP_IO_ERROR" || net.statusCode == 429 || net.statusCode in 500..599)) {
                kotlinx.coroutines.delay(if (net.statusCode == 429) 2_500L else 1_200L)
                net = http.fetchText(url, NetworkPolicy(a.allowedHosts, allowCookies = a.allowCookies), a.id)
            }
            val elapsed = System.currentTimeMillis() - started
            if (!net.success) {
                diagnostics.recordSearch(a.id, a.engine, net.finalUrl.ifBlank { url }, net.statusCode, elapsed, 0, net.errorCode)
                // Многие сайты отвечают 404/410 на страницу за последней: это конец выдачи, а не поломка источника.
                if (page >= 1 && (net.statusCode == 404 || net.statusCode == 410)) { pastLastPage = true; continue }
                lastError = SourceSearchError(a.id, pro.noodle.mobile.core.source.SourceNames.short(a.name, a.baseUrl), net.errorCode, net.errorMessage)
                continue
            }
            hadSuccessfulResponse = true
            val finalBase = originOf(net.finalUrl, a.baseUrl)
            val responseUrl = net.finalUrl.ifBlank { url }
            val weakSearch = engine.id == "auto_catalog" || url !in primary ||
                !SearchRelevance.urlHasQuery(url, q) || !SearchRelevance.urlHasQuery(responseUrl, q)
            val parseReq = req.copy(baseUrl = finalBase, maxItems = if (weakSearch) max.coerceIn(1, 40) * 3 else max)
            val parsed = CardEnricher.enrich(engine.parseSearch(net.text, parseReq), net.text, responseUrl, a)
            val valid = parsed.mapNotNull { p ->
                val watch = normalizeAllowed(p.watchPath, a, baseUrl = finalBase) ?: return@mapNotNull null
                val thumb = normalizeAllowed(p.thumbnailUrl, a, allowBlank = true, baseUrl = finalBase).orEmpty()
                val stableId = VideoCardIdentity.storageId(a.id, p.remoteId, watch)
                VideoItem(
                    id = stableId,
                    remoteId = p.remoteId,
                    watchUrl = watch,
                    title = p.title.ifBlank { p.remoteId.ifBlank { "Без названия" } },
                    thumbnailUrl = thumb,
                    duration = p.durationText,
                    views = p.viewsText,
                    sourceName = pro.noodle.mobile.core.source.SourceNames.short(a.name, a.baseUrl),
                    sourceBaseUrl = a.baseUrl,
                    sourceEngine = a.engine,
                    playerPageUrl = watch,
                    favoriteKey = stableId,
                )
            }.distinctBy(VideoCardIdentity::displayKey).let { ServiceCardFilter.filterBatch(it) }
            val items = (if (weakSearch) valid.filter { SearchRelevance.matches(q, it.title, it.watchUrl) } else valid)
                .take(max.coerceAtLeast(1))
            if (weakSearch && valid.isNotEmpty() && items.isEmpty()) sawUnmatchedCards = true
            diagnostics.recordSearch(a.id, a.engine, net.finalUrl.ifBlank { url }, net.statusCode, elapsed, items.size)
            if (items.isNotEmpty()) return items to null
        }
        if (page >= 2 && (pastLastPage || hadSuccessfulResponse)) return emptyList<VideoItem>() to null
        // Основной домен не отвечает вовсе: пробуем уже проверенное зеркало этого же сайта и переключаемся на него.
        if (!hadSuccessfulResponse && mirrorDepth == 0 && page < 2) {
            val own = pro.noodle.mobile.core.source.MirrorStore.originOf(a.baseUrl)
            val alt = mirrorStore.known(a.id).firstOrNull { !it.equals(own, true) }
            if (alt != null) {
                val moved = searchOne(mirrorStore.preview(a, alt), q, page, max, mirrorDepth = 1)
                if (moved.first.isNotEmpty()) {
                    mirrorStore.switchTo(a.id, own, alt, "основной домен не отвечал, включено зеркало ${pro.noodle.mobile.core.source.MirrorStore.hostOf(alt)}")
                    adapterSnapshot = emptyList()
                    return moved
                }
            }
        }
        if (sawUnmatchedCards) return emptyList<VideoItem>() to null
        if (hadSuccessfulResponse) return emptyList<VideoItem>() to SourceSearchError(a.id, pro.noodle.mobile.core.source.SourceNames.short(a.name, a.baseUrl), "SEARCH_PARSED_ZERO", "Источник ответил, но текущий SNP не распознал ни одной видеокарточки.")
        return emptyList<VideoItem>() to (lastError ?: SourceSearchError(a.id, pro.noodle.mobile.core.source.SourceNames.short(a.name, a.baseUrl), "SEARCH_FAILED", "Не удалось получить результаты поиска."))
    }

    /**
     * Adapter/engine template always wins. For legacy SNPs we additionally probe the common page
     * conventions used by KVS, WordPress, DLE and simple catalogs. This lets infinite scroll move
     * beyond page one even when the old SNP did not encode an explicit {page} placeholder.
     */
    private fun searchCandidates(primary: List<String>, baseUrl: String, query: String, page: Int, legacyFallbacks: Boolean): List<String> {
        val b = baseUrl.trimEnd('/')
        val q = pro.noodle.mobile.core.engine.runtime.EngineParsing.encodedQuery(query)
        val out = linkedSetOf<String>()
        primary.filter { it.isNotBlank() }.forEach { out += it }
        if (legacyFallbacks && b.isNotBlank() && q.isNotBlank()) {
            if (page < 0) {
                out += "$b/search/?q=$q"
                out += "$b/search/$q/"
                out += "$b/?s=$q"
            } else {
                val p = (page + 1).coerceAtLeast(2)
                out += "$b/search/$p/?q=$q"
                out += "$b/search/?q=$q&page=$p"
                out += "$b/search/?q=$q&p=$p"
                out += "$b/search/$q/page/$p/"
                out += "$b/search/$q/$p/"
                out += "$b/page/$p/?s=$q"
                out += "$b/?s=$q&paged=$p"
                out += "$b/?q=$q&page=$p"
            }
        }
        return out.take(MAX_SEARCH_CANDIDATES)
    }

    private fun originOf(url: String, fallback: String): String = runCatching {
        val u = URI(url)
        if (u.scheme.isNullOrBlank() || u.host.isNullOrBlank()) fallback
        else "${u.scheme}://${u.host}${if (u.port >= 0) ":${u.port}" else ""}"
    }.getOrDefault(fallback)

    private fun normalizeAllowed(raw: String, a: AdapterDefinition, allowBlank: Boolean = false, baseUrl: String = a.baseUrl): String? {
        if (raw.isBlank()) return if (allowBlank) "" else null
        val url = pro.noodle.mobile.core.engine.runtime.EngineParsing.absolute(raw, baseUrl)
        val d = UrlPolicy.evaluateNavigation(url, allowHttp = false, resolveDns = false)
        if (!d.allowed) return null
        val host = runCatching { URI(d.normalizedUrl).host.orEmpty() }.getOrDefault("")
        // Covers (allowBlank=true callers) live on image CDNs outside the adapter host list; they are
        // fetched later by ThumbnailFetcher, which still enforces https + public addresses.
        if (!allowBlank && a.allowedHosts.isNotEmpty() && !UrlPolicy.isHostAllowed(host, a.allowedHosts)) return null
        return d.normalizedUrl
    }

    companion object {
        private const val SOURCE_SEARCH_TIMEOUT_MS = 14_000L
        private const val PORTAL_SEARCH_TIMEOUT_MS = 24_000L
        private const val RELATED_SEARCH_TIMEOUT_MS = 6_000L
        private const val MAX_SEARCH_CANDIDATES = 10
    }
}
