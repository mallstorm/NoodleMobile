package pro.noodle.mobile.core.portal

import pro.noodle.mobile.core.adapter.AdapterDefinition
import java.net.URI
import java.net.URLDecoder

/**
 * Встроенные «порталы» — большие видеохосты (VK Видео, OK, Mail.ru Видео, Rutube), у которых нет
 * собственного SNP-адаптера, но чьи ссылки умеет воспроизводить обычный конвейер приложения
 * (разбор страницы → iframe-цепочка → скрытый браузер с перехватом потоков).
 *
 * Это НЕ источники поиска: они не появляются в «Источниках». Работают для вставленной в поиск ссылки,
 * ссылок из избранного/истории и результатов «Поиска по кадру».
 */
object PortalHosts {
    private val strategies = listOf(
        "generic_player_config", "jwplayer_config", "videojs_config", "generic_html5", "oembed_provider",
        "iframe_chain", "hls_manifest", "dash_manifest", "playlist_json", "open_graph",
    )

    private fun def(id: String, name: String, base: String) = AdapterDefinition(
        schemaVersion = 3, id = id, name = name, adapterVersion = "1.0.0", publisher = "Noodle built-in resolver",
        homepage = base, baseUrl = base, engine = "generic_html5", engineDependencies = strategies, enabled = true,
        capabilities = listOf("direct_url", "embedded_playback"),
        // Пустой список = любые публичные https-хосты (CDN у этих порталов постоянно меняются); защита по IP/схеме остаётся.
        allowedHosts = emptyList(), allowJavaScript = true, allowCookies = true, viewStrategies = strategies,
        healthQuery = "video", healthRequirePlayback = false,
    )

    private val vk = def("portal-vk", "VK Видео", "https://vkvideo.ru")
    private val ok = def("portal-ok", "OK Видео", "https://ok.ru")
    private val mail = def("portal-mailru", "Mail.ru Видео", "https://my.mail.ru")
    private val rutube = def("portal-rutube", "Rutube", "https://rutube.ru")
    private val all = listOf(vk, ok, mail, rutube)

    fun searchable(): List<AdapterDefinition> = all

    fun byId(id: String): AdapterDefinition? = all.firstOrNull { it.id.equals(id, true) }

    data class Match(val adapter: AdapterDefinition, val cardId: String, val canonicalUrl: String)

    private val vkHosts = setOf("vk.com", "m.vk.com", "vk.ru", "m.vk.ru", "vkvideo.ru", "m.vkvideo.ru", "vkontakte.ru")
    private val okHosts = setOf("ok.ru", "m.ok.ru", "odnoklassniki.ru")
    private val vkIdRe = Regex("""video(-?\d+)_(\d+)""")
    private val clipRe = Regex("""clip(-?\d+)_(\d+)""")
    private val okRe = Regex("""/(?:video|videoembed|live)/(\d{5,})""")
    private val rutubeRe = Regex("""/(?:video|play/embed|shorts)/([0-9a-f]{32})""", RegexOption.IGNORE_CASE)
    private val mailRe = Regex("""/video/|/v/[^/]+/video/|/mail/[^/]+/video/|/video/embed/""")

    private fun queryParams(uri: URI): Map<String, String> =
        uri.rawQuery.orEmpty().split('&').mapNotNull { p ->
            val i = p.indexOf('=')
            if (i <= 0) null else p.substring(0, i) to runCatching { URLDecoder.decode(p.substring(i + 1), "UTF-8") }.getOrDefault(p.substring(i + 1))
        }.toMap()

    /** Узнаёт ссылку на ролик портала. null — это не портал или не страница ролика. */
    fun match(url: String): Match? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return null
        val path = uri.path.orEmpty()
        val q = queryParams(uri)
        return when {
            host in vkHosts -> {
                val oid = q["oid"]; val id = q["id"]
                val m = if (path.contains("video_ext.php") && oid != null && id != null) "$oid" to id
                else (vkIdRe.find(path) ?: vkIdRe.find(q["z"].orEmpty()) ?: vkIdRe.find(q["w"].orEmpty()) ?: clipRe.find(path))
                    ?.let { it.groupValues[1] to it.groupValues[2] }
                m?.let { (o, i) ->
                    val hash = q["hash"]
                    Match(vk, "${o}_$i", "https://vkvideo.ru/video${o}_$i" + (if (hash != null) "?hash=$hash" else ""))
                }
            }
            host in okHosts -> okRe.find(path)?.let { Match(ok, it.groupValues[1], "https://ok.ru/video/${it.groupValues[1]}") }
            host == "my.mail.ru" || host == "videoapi.my.mail.ru" || host == "video.mail.ru" ->
                if (mailRe.containsMatchIn(path)) Match(mail, path.trim('/').replace('/', '_').takeLast(60).ifBlank { "mail" }, url.trim().substringBefore('#')) else null
            host == "rutube.ru" || host == "www.rutube.ru" -> rutubeRe.find(path)?.let { Match(rutube, it.groupValues[1].lowercase(), "https://rutube.ru/video/${it.groupValues[1].lowercase()}/") }
            else -> null
        }
    }

    /** Адрес, с которого лучше начинать воспроизведение: встраиваемый плеер вместо тяжёлой страницы-SPA. */
    fun playbackEntry(url: String): String {
        val m = match(url) ?: return url
        return when (m.adapter.id) {
            "portal-vk" -> {
                val (oid, id) = m.cardId.split('_', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
                val hash = queryParams(URI(m.canonicalUrl))["hash"]
                "https://vk.com/video_ext.php?oid=$oid&id=$id" + (if (hash != null) "&hash=$hash" else "")
            }
            "portal-ok" -> "https://ok.ru/videoembed/${m.cardId}"
            "portal-rutube" -> "https://rutube.ru/play/embed/${m.cardId}"
            else -> url
        }
    }

    /**
     * Rutube отдаёт ссылку на HLS через публичный API плеера (страница ролика — SPA без потока в HTML).
     * Возвращает «страницу» с готовым <source>, которую дальше разбирает обычный конвейер.
     */
    suspend fun rutubePage(http: pro.noodle.mobile.core.network.SecureHttpClient, watchUrl: String): pro.noodle.mobile.core.network.TextFetchResult {
        val id = match(watchUrl)?.takeIf { it.adapter.id == "portal-rutube" }?.cardId
            ?: return pro.noodle.mobile.core.network.TextFetchResult(false, watchUrl, errorCode = "RUTUBE_BAD_URL", errorMessage = "Не удалось определить ролик Rutube.")
        val api = "https://rutube.ru/api/play/options/$id/?no_404=true&referer=https%3A%2F%2Frutube.ru%2F&pver=v2&client=wdp"
        val net = http.fetchText(api, pro.noodle.mobile.core.network.NetworkPolicy(listOf("rutube.ru", "*.rutube.ru"), allowCookies = false), "portal-rutube")
        if (!net.success) return net
        val json = runCatching { org.json.JSONObject(net.text) }.getOrNull()
            ?: return pro.noodle.mobile.core.network.TextFetchResult(false, api, errorCode = "RUTUBE_BAD_JSON", errorMessage = "Rutube вернул неожиданный ответ.")
        val balancer = json.optJSONObject("video_balancer")
        val m3u8 = (balancer?.optString("m3u8").orEmpty().ifBlank { balancer?.optString("default").orEmpty() }).replace("\\/", "/")
        if (m3u8.isBlank()) {
            val why = json.optString("detail").ifBlank { json.optString("message") }.ifBlank { "видео недоступно (возрастное, закрытое или только для вашего региона)" }
            return pro.noodle.mobile.core.network.TextFetchResult(false, api, errorCode = "RUTUBE_UNAVAILABLE", errorMessage = "Rutube: $why")
        }
        val title = json.optString("title").replace("<", "").replace(">", "")
        val poster = json.optString("thumbnail_url")
        val html = "<html><head><title>$title</title>" + (if (poster.isNotBlank()) "<meta property=\"og:image\" content=\"$poster\">" else "") +
            "</head><body><video poster=\"$poster\"><source src=\"$m3u8\" type=\"application/x-mpegURL\"></video></body></html>"
        return pro.noodle.mobile.core.network.TextFetchResult(true, "https://rutube.ru/video/$id/", 200, "text/html", html)
    }
}
