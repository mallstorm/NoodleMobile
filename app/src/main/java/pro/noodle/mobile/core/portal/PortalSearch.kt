package pro.noodle.mobile.core.portal

import android.content.Context
import org.json.JSONObject
import pro.noodle.mobile.core.adapter.AdapterDefinition
import pro.noodle.mobile.core.engine.impl.AutoCards
import pro.noodle.mobile.core.engine.runtime.EngineParsing
import pro.noodle.mobile.core.model.VideoItem
import pro.noodle.mobile.core.network.NetworkPolicy
import pro.noodle.mobile.core.network.SecureHttpClient
import pro.noodle.mobile.core.search.ServiceCardFilter
import pro.noodle.mobile.core.search.SourceSearchError
import pro.noodle.mobile.core.web.SandboxedWebExtractor
import java.util.concurrent.ConcurrentHashMap

/** Включение/выключение поиска по порталам (Настройки). По умолчанию включены. */
object PortalPrefs {
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("noodle_portals", Context.MODE_PRIVATE)
    fun enabled(c: Context, id: String) = prefs(c).getBoolean("on_$id", true)
    fun setEnabled(c: Context, id: String, on: Boolean) { prefs(c).edit().putBoolean("on_$id", on).apply() }
    fun status(c: Context, id: String): String = prefs(c).getString("status_$id", "").orEmpty()
    fun setStatus(c: Context, id: String, text: String) { prefs(c).edit().putString("status_$id", text.take(400)).apply() }
}

/**
 * Поиск по текстовому запросу на видеопорталах. Rutube отдаёт публичный JSON API; VK/OK/Mail.ru — SPA без
 * публичного API, поэтому страницу поиска открывает скрытый браузер, а карточки берутся из готового DOM.
 */
class PortalSearch(private val context: Context, private val http: SecureHttpClient) {
    private val web = SandboxedWebExtractor(context.applicationContext)
    private val backoffUntil = ConcurrentHashMap<String, Long>()

    private class Spec(val urls: (String) -> List<String>, val linkPattern: String)

    private fun enc(q: String) = EngineParsing.encodedQuery(q)

    private val specs = mapOf(
        "portal-vk" to Spec({ q -> listOf("https://vkvideo.ru/?q=${enc(q)}") }, """^/(?:video|clip)-?\d+_\d+"""),
        "portal-ok" to Spec({ q -> listOf("https://ok.ru/video/search?st.q=${enc(q)}") }, """^/video/\d{5,}"""),
        "portal-mailru" to Spec({ q -> listOf("https://my.mail.ru/video/search?q=${enc(q)}") }, """/video/.+\d+\.html"""),
    )

    suspend fun search(a: AdapterDefinition, q: String, page: Int, max: Int): Pair<List<VideoItem>, SourceSearchError?> {
        fun err(code: String, msg: String) = SourceSearchError(a.id, a.name, code, msg)
        if (a.id == "portal-rutube") return rutube(a, q, page, max)
        val spec = specs[a.id] ?: return emptyList<VideoItem>() to err("PORTAL_UNKNOWN", "Неизвестный портал.")
        if (page >= 0) return emptyList<VideoItem>() to null // бесконечная прокрутка на порталах не поддерживается
        val until = backoffUntil[a.id] ?: 0L
        if (System.currentTimeMillis() < until) return emptyList<VideoItem>() to err("PORTAL_BACKOFF", "${a.name}: недавно не ответил, повтор позже.")
        var login = false
        var lastErr: String? = null
        for (url in spec.urls(q)) {
            val res = web.extract(url, a, timeoutMs = 8_000, sniff = false, spa = true, settleMs = 4_500L)
            if (!res.success) { lastErr = res.errorMessage.ifBlank { res.errorCode }; continue }
            val base = runCatching { val u = java.net.URI(res.finalUrl.ifBlank { url }); "${u.scheme}://${u.host}" }.getOrDefault(a.baseUrl)
            val cards = AutoCards.extract(res.html, base, Regex(spec.linkPattern, RegexOption.IGNORE_CASE), max.coerceAtLeast(1))
            val items = cards.mapNotNull { c ->
                val watch = EngineParsing.absolute(c.watchPath, base)
                val m = PortalHosts.match(watch)
                val cardId = m?.cardId ?: c.remoteId.ifBlank { watch }
                val canonical = m?.canonicalUrl ?: watch
                VideoItem(
                    id = "${a.id}|$cardId", remoteId = cardId, watchUrl = canonical,
                    title = c.title.ifBlank { "${a.name} · $cardId" }, thumbnailUrl = c.thumbnailUrl,
                    duration = c.durationText, views = c.viewsText, sourceName = a.name, sourceBaseUrl = a.baseUrl,
                    sourceEngine = a.engine, playerPageUrl = canonical, favoriteKey = "${a.id}|$cardId",
                )
            }.distinctBy { it.watchUrl.lowercase() }.let { ServiceCardFilter.filterBatch(it) }.take(max.coerceAtLeast(1))
            if (items.isNotEmpty()) { backoffUntil.remove(a.id); return items to null }
            val low = res.html.lowercase()
            val title = Regex("<title[^>]*>(.*?)</title>", RegexOption.IGNORE_CASE).find(res.html)?.groupValues?.get(1)?.trim().orEmpty()
            val anchors = Regex("<a\\b").findAll(res.html).count()
            lastErr = "страница ${res.finalUrl.ifBlank { url }.take(70)}; DOM ${res.html.length} симв.; ссылок ${anchors}; заголовок «${title.take(60)}»"

            if (("войти" in low || "log in" in low || "sign in" in low) && ("пароль" in low || "password" in low || "телефон" in low)) login = true
        }
        backoffUntil[a.id] = System.currentTimeMillis() + 10 * 60_000L
        return emptyList<VideoItem>() to if (login) err("PORTAL_LOGIN_REQUIRED", "${a.name}: поиск требует входа в аккаунт.")
        else err("PORTAL_NO_CARDS", "${a.name}: ${lastErr ?: "карточки не найдены (поиск изменился или нужен вход)"}")
    }

    private suspend fun rutube(a: AdapterDefinition, q: String, page: Int, max: Int): Pair<List<VideoItem>, SourceSearchError?> {
        val p = if (page < 0) 1 else (page + 1).coerceAtLeast(2)
        val url = "https://rutube.ru/api/search/video/?query=${enc(q)}&page=$p"
        val net = http.fetchText(url, NetworkPolicy(listOf("rutube.ru", "*.rutube.ru"), allowCookies = false), a.id)
        if (!net.success) return emptyList<VideoItem>() to SourceSearchError(a.id, a.name, net.errorCode, net.errorMessage)
        val arr = runCatching { JSONObject(net.text).optJSONArray("results") }.getOrNull()
            ?: return emptyList<VideoItem>() to SourceSearchError(a.id, a.name, "PORTAL_BAD_JSON", "Rutube вернул неожиданный ответ.")
        val items = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id").lowercase().takeIf { it.length == 32 } ?: return@mapNotNull null
            if (o.optBoolean("is_hidden") || o.optBoolean("is_deleted")) return@mapNotNull null
            val watch = "https://rutube.ru/video/$id/"
            val sec = o.optLong("duration", 0)
            val dur = if (sec <= 0) "" else if (sec >= 3600) "%d:%02d:%02d".format(sec / 3600, sec % 3600 / 60, sec % 60) else "%d:%02d".format(sec / 60, sec % 60)
            val hits = o.optLong("hits", 0)
            VideoItem(
                id = "${a.id}|$id", remoteId = id, watchUrl = watch, title = o.optString("title").ifBlank { "Rutube · $id" },
                thumbnailUrl = o.optString("thumbnail_url"), duration = dur, views = if (hits > 0) "$hits просмотров" else "",
                sourceName = a.name, sourceBaseUrl = a.baseUrl, sourceEngine = a.engine, playerPageUrl = watch, favoriteKey = "${a.id}|$id",
            )
        }.take(max.coerceAtLeast(1))
        return items to null
    }
}
