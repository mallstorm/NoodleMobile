package pro.noodle.mobile.core.portal

import android.content.Context
import org.json.JSONObject
import pro.noodle.mobile.core.adapter.AdapterDefinition
import pro.noodle.mobile.core.engine.runtime.EngineParsing
import pro.noodle.mobile.core.model.VideoItem
import pro.noodle.mobile.core.network.NetworkPolicy
import pro.noodle.mobile.core.network.SecureHttpClient
import pro.noodle.mobile.core.search.SourceSearchError
import pro.noodle.mobile.core.studio.StudioSecretVault
import java.net.URI
import java.util.Locale

/** A user-authorized token for an approved VK app; never included in backups or used by other sources. */
internal object VkVideoConnection {
    private const val KEY = "credential"
    private val vault by lazy { StudioSecretVault("noodle_vk_video_v1") }
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("noodle_vk_video", Context.MODE_PRIVATE)
    fun hasToken(c: Context) = prefs(c).contains(KEY)
    fun valid(token: String): Boolean = token.length in 16..2048 &&
        token.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "_-." }

    @Synchronized
    fun save(c: Context, token: String): Boolean = runCatching {
        val raw = token.trim()
        valid(raw) && prefs(c).edit().putString(KEY, vault.encrypt(raw)).commit()
    }.getOrDefault(false)

    @Synchronized
    fun token(c: Context): String? = runCatching {
        prefs(c).getString(KEY, null)?.let(vault::decrypt)?.takeIf(::valid)
    }.getOrNull()

    @Synchronized
    fun clear(c: Context): Boolean = prefs(c).edit().remove(KEY).commit()
}

internal class VkVideoSearch(private val context: Context, private val http: SecureHttpClient) {
    suspend fun search(a: AdapterDefinition, q: String, page: Int, max: Int): Pair<List<VideoItem>, SourceSearchError?> {
        val token = VkVideoConnection.token(context) ?: return if (page > 0) emptyList<VideoItem>() to null
        else VkVideoProtocol.failed(a, "VK_CONNECT_REQUIRED", "Для поиска в приложении подключите VK Видео в настройках.")
        val count = max.coerceIn(1, 100)
        val net = http.requestText(
            url = "https://api.vk.com/method/video.search",
            policy = NetworkPolicy(listOf("api.vk.com"), maxResponseBytes = 2 * 1024 * 1024, maxRedirects = 0),
            sourceKey = "vk-video-authorized",
            method = "POST",
            form = mapOf("access_token" to token, "v" to "5.199", "q" to q, "sort" to "2",
                "count" to count.toString(), "offset" to VkVideoProtocol.offset(page).toString()),
            strictOrigin = true,
        )
        if (!net.success) return VkVideoProtocol.failed(a, "VK_HTTP_ERROR",
            if (net.statusCode > 0) "VK API не ответил результатом (HTTP ${net.statusCode})." else "Не удалось связаться с VK API.")
        return VkVideoProtocol.parse(a, net.text, count)
    }
}

internal object VkVideoProtocol {
    const val INITIAL_COUNT = 40
    const val PAGE_COUNT = 24
    fun offset(page: Int): Int = if (page <= 0) 0 else INITIAL_COUNT + (page.coerceAtMost(10_000) - 1) * PAGE_COUNT
    fun searchUrl(q: String) = "https://vkvideo.ru/?q=${EngineParsing.encodedQuery(q)}"
    fun failed(a: AdapterDefinition, code: String, message: String) =
        emptyList<VideoItem>() to SourceSearchError(a.id, a.name, code, message)

    fun parse(a: AdapterDefinition, json: String, count: Int): Pair<List<VideoItem>, SourceSearchError?> {
        val root = runCatching { JSONObject(json) }.getOrNull()
            ?: return failed(a, "VK_BAD_RESPONSE", "VK вернул неожиданный ответ.")
        root.optJSONObject("error")?.let { err ->
            // Never surface the raw VK error: request_params can contain tokens or search terms.
            return when (val code = err.optInt("error_code")) {
                5, 27, 28 -> failed(a, "VK_AUTH_EXPIRED", "VK не принял токен. Подключите VK заново.")
                7, 15, 20, 23 -> failed(a, "VK_ACCESS_DENIED", "У токена или приложения нет доступа к поиску видео VK.")
                6, 9, 29 -> failed(a, "VK_RATE_LIMIT", "VK ограничил частоту запросов. Повторите позже.")
                14, 17 -> failed(a, "VK_CONFIRMATION_REQUIRED", "VK требует подтверждения в официальном клиенте.")
                else -> failed(a, "VK_API_ERROR", "VK вернул ошибку №$code.")
            }
        }
        val items = root.optJSONObject("response")?.optJSONArray("items")
            ?: return failed(a, "VK_BAD_RESPONSE", "В ответе VK нет списка видео.")
        return (0 until items.length()).asSequence().mapNotNull { i ->
            val o = items.optJSONObject(i) ?: return@mapNotNull null
            val owner = o.optLong("owner_id")
            val id = o.optLong("id")
            if (owner == 0L || id <= 0 || o.optInt("is_private") == 1 || o.optBoolean("is_private")) return@mapNotNull null
            val key = "${owner}_$id"
            val watch = "https://vkvideo.ru/video$key"
            val title = o.optString("title").trim().ifBlank { return@mapNotNull null }
            val duration = o.optLong("duration").let { sec ->
                when {
                    sec <= 0 -> ""
                    sec < 3600 -> "%d:%02d".format(Locale.ROOT, sec / 60, sec % 60)
                    else -> "%d:%02d:%02d".format(Locale.ROOT, sec / 3600, sec / 60 % 60, sec % 60)
                }
            }
            val images = o.optJSONArray("image")
            val thumbnail = (0 until (images?.length() ?: 0)).asSequence().mapNotNull { j ->
                images?.optJSONObject(j)?.let { img -> img.optInt("width") to img.optString("url") }
            }.filter { (_, url) -> runCatching {
                val u = URI(url)
                u.scheme.equals("https", true) && !u.host.isNullOrBlank() && u.userInfo == null
            }.getOrDefault(false) }.maxByOrNull { it.first }?.second.orEmpty()
            VideoItem(id = "${a.id}|$key", remoteId = key, title = title, watchUrl = watch,
                playerPageUrl = watch, thumbnailUrl = thumbnail, duration = duration,
                views = o.optLong("views").takeIf { it > 0 }?.let { "$it просмотров" }.orEmpty(),
                sourceName = a.name, sourceBaseUrl = a.baseUrl, sourceEngine = a.engine, favoriteKey = "${a.id}|$key")
        }.distinctBy { it.remoteId }.take(count.coerceIn(1, 100)).toList() to null
    }
}
