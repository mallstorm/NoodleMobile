package pro.noodle.cinema.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.concurrent.TimeUnit

data class SourcePage(val html: String, val url: String)
fun interface CinemaTransport {
    suspend fun fetch(url: String, route: SearchRoute?, query: String): SourcePage
}
class DiscoveryException(val failure: FailureCode, message: String) : Exception(message)

/** No cookies, JavaScript, global host grants or automatic cross-host redirects. */
class SourceHttpTransport(private val source: SourceDescriptor) : CinemaTransport {
    private val policy = SourceDiscovery(source)
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(12, TimeUnit.SECONDS).readTimeout(18, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS).build()
    override suspend fun fetch(url: String, route: SearchRoute?, query: String): SourcePage = withContext(Dispatchers.IO) {
        var current = policy.trustedUrl(url) ?: throw DiscoveryException(FailureCode.INVALID_URL, "Адрес вне домена источника")
        var post = route?.method == "POST"
        val fields = route?.fields.orEmpty() + if (route == null) emptyMap() else mapOf(route.queryField to query)
        if (route != null && !post) current = current.toHttpUrl().newBuilder().apply {
            fields.forEach { (key, value) -> setQueryParameter(key, value) }
        }.build().toString()
        repeat(4) {
            val builder = Request.Builder().url(current).header("User-Agent", "NoodleCinema/0.1 Android")
            if (post) builder.post(FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build())
            client.newCall(builder.build()).execute().use { response ->
                if (response.code in listOf(301, 302, 303, 307, 308)) {
                    current = response.header("Location")?.let { policy.trustedUrl(it, current) }
                        ?: throw DiscoveryException(FailureCode.INVALID_URL, "Перенаправление за пределы домена")
                    if (response.code == 303 || response.code in listOf(301, 302)) post = false
                } else {
                    if (!response.isSuccessful) throw DiscoveryException(FailureCode.HTTP, "Источник вернул HTTP ${response.code}")
                    val body = response.body ?: throw DiscoveryException(FailureCode.DISCOVERY, "Пустой ответ")
                    val output = java.io.ByteArrayOutputStream()
                    val input = body.byteStream()
                    val buffer = ByteArray(8192)
                    while (output.size() <= 2_000_000) {
                        val count = input.read(buffer, 0, minOf(buffer.size, 2_000_001 - output.size()))
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                    val bytes = output.toByteArray()
                    if (bytes.size > 2_000_000) throw DiscoveryException(FailureCode.DISCOVERY, "Страница превышает лимит 2 МБ")
                    val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
                    return@withContext SourcePage(String(bytes, charset), current)
                }
            }
        }
        throw DiscoveryException(FailureCode.HTTP, "Слишком много перенаправлений")
    }
}
open class DiscoveredCinemaAdapter(
    final override val source: SourceDescriptor,
    private val transport: CinemaTransport = SourceHttpTransport(source),
) : CinemaAdapter {
    private val parser = SourceDiscovery(source)
    private val known = mutableMapOf<TitleId, CinemaTitle>()
    private suspend fun landing(): DiscoveredPage {
        val response = transport.fetch(source.origin, null, "")
        return parser.inspect(response.html, response.url).also { p -> p.titles.forEach { known[it.id] = it } }
    }
    private suspend fun <T> guarded(block: suspend () -> T): CinemaResult<T> = try {
        CinemaResult.Success(block())
    } catch (cancelled: CancellationException) { throw cancelled
    } catch (error: DiscoveryException) { CinemaResult.Failure(error.failure, error.message.orEmpty())
    } catch (error: Exception) { CinemaResult.Failure(FailureCode.NETWORK, "Не удалось прочитать источник. Проверьте доступность и повторите.") }

    override suspend fun discover(): CinemaResult<DiscoveryReport> = guarded {
        val page = landing()
        if (page.titles.isEmpty()) throw DiscoveryException(FailureCode.DISCOVERY,
            "Карточки не обнаружены. Возможно, сайт требует JavaScript, API или авторизацию.")
        DiscoveryReport(source, page.titles.size, page.search != null,
            listOf("HTTPS: ${source.origin}", "Карточек: ${page.titles.size}", "Поиск: ${page.search?.method ?: "локальный"}"))
    }
    override suspend fun catalog(query: CatalogQuery): CinemaResult<List<CinemaTitle>> = guarded {
        val page = landing()
        val route = page.search
        val titles = if (query.text.isNotBlank() && route != null) {
            val response = transport.fetch(route.url, route, query.text.trim())
            parser.inspect(response.html, response.url).titles
        } else page.titles
        if (page.titles.isEmpty() && titles.isEmpty()) throw DiscoveryException(FailureCode.DISCOVERY, "Источник не предоставил читаемый каталог")
        titles.forEach { known[it.id] = it }
        titles.filter(query::accepts)
    }
    override suspend fun details(id: TitleId): CinemaResult<TitleDetails> = guarded {
        if (id.source != source.id || parser.trustedUrl(id.value) == null)
            throw DiscoveryException(FailureCode.INVALID_URL, "Карточка принадлежит другому источнику")
        val page = transport.fetch(id.value, null, "")
        val document = org.jsoup.Jsoup.parse(page.html, page.url)
        val title = known[id] ?: CinemaTitle(id,
            document.selectFirst("h1")?.text()?.takeIf { it.isNotBlank() }
                ?: document.selectFirst("meta[property=og:title]")?.attr("content")?.takeIf { it.isNotBlank() }
                ?: source.name, page.url,
            Category.classify(document.selectFirst("h1")?.text().orEmpty(), if (source.id == "seasonvar") Category.SERIES else null))
        known[id] = title
        parser.details(title.copy(pageUrl = page.url), page.html)
    }
    override suspend fun resolve(request: PlaybackRequest): CinemaResult<List<PlaybackTarget>> = guarded {
        if (request.title.source != source.id || parser.trustedUrl(request.title.value) == null)
            throw DiscoveryException(FailureCode.INVALID_URL, "Карточка принадлежит другому источнику")
        val detail = details(request.title)
        val info = when (detail) {
            is CinemaResult.Success -> detail.value
            is CinemaResult.Failure -> throw DiscoveryException(detail.code, detail.message)
        }
        if (request.translationId != null) throw DiscoveryException(FailureCode.UNSUPPORTED, "Выбор озвучки в плеере сайта пока не поддерживается")
        val url = if (request.episodeId == null) info.title.pageUrl else info.seasons.flatMap { it.episodes }
            .find { it.id == request.episodeId }?.pageUrl ?: throw DiscoveryException(FailureCode.NOT_FOUND, "Серия не найдена")
        val page = transport.fetch(url, null, "")
        parser.streams(page.html, page.url).ifEmpty {
            throw DiscoveryException(FailureCode.UNSUPPORTED, "Прямой поток не найден. Встроенный JS/iframe-плеер требует отдельного resolver.")
        }
    }
}
class KinoboxAdapter(transport: CinemaTransport? = null) : DiscoveredCinemaAdapter(SOURCE, transport ?: SourceHttpTransport(SOURCE)) {
    companion object { val SOURCE = SourceDescriptor("kinobox", "Kinobox", "https://kinobox.tv/") }
}
class SeasonVarAdapter(transport: CinemaTransport? = null) : DiscoveredCinemaAdapter(SOURCE, transport ?: SourceHttpTransport(SOURCE)) {
    companion object { val SOURCE = SourceDescriptor("seasonvar", "SeasonVar", "https://seasonvar.ru/") }
}
