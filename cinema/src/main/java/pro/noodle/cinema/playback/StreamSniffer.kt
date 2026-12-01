package pro.noodle.cinema.playback

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import pro.noodle.cinema.core.net.RobotsChecker
import pro.noodle.cinema.core.net.SafeDns

/**
 * For players that assemble the stream with JavaScript: loads the OFFICIAL page in an invisible WebView exactly like a browser would
 * (https only, robots.txt of the page respected, no cookies shared with the app) and records media requests the page itself makes.
 * Nothing is bypassed: DRM streams, logins and captchas are not handled — such pages simply yield no stream and the visible player is used.
 */
object StreamSniffer {
    private val MEDIA = Regex("""\.(m3u8|mpd|mp4)(\?|$)""", RegexOption.IGNORE_CASE)
    private val ADS = Regex("""preroll|/ads?/|adserver|doubleclick|googlesyndication|trailer""", RegexOption.IGNORE_CASE)
    private const val CLICK_JS = "(function(){var s=['video','.jw-icon-display','.vjs-big-play-button','[class*=play-button]','[class*=play_btn]','[class*=btn-play]','.play'];for(var i=0;i<s.length;i++){var e=document.querySelector(s[i]);if(e){try{if(e.tagName=='VIDEO'){e.muted=true;e.play();}else{e.click();}}catch(x){}}}})();"

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun sniff(ctx: Context, pageUrl: String, robots: RobotsChecker, timeoutMs: Long = 22_000): List<String> {
        val u = pageUrl.toHttpUrlOrNull() ?: return emptyList()
        if (u.scheme != "https") return emptyList()
        val allowed = withContext(Dispatchers.IO) { try { SafeDns().lookup(u.host); robots.allowed(pageUrl) } catch (e: Exception) { false } }
        if (!allowed) return emptyList()
        val found = LinkedHashSet<String>(); val done = CompletableDeferred<Unit>()
        val handler = Handler(Looper.getMainLooper()); var web: WebView? = null
        withContext(Dispatchers.Main) {
            val w = WebView(ctx.applicationContext); web = w
            CookieManager.getInstance().setAcceptThirdPartyCookies(w, false)
            w.settings.apply { javaScriptEnabled = true; domStorageEnabled = true; mediaPlaybackRequiresUserGesture = false; allowFileAccess = false; allowContentAccess = false; userAgentString = BrowserLikeUa.VALUE }
            w.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val url = request.url.toString()
                    if (request.url.scheme != "https") return WebResourceResponse("text/plain", "utf-8", null)
                    if (MEDIA.containsMatchIn(request.url.path.orEmpty()) && !ADS.containsMatchIn(url)) synchronized(found) { found += url; handler.postDelayed({ if (!done.isCompleted) done.complete(Unit) }, 1500) }
                    return null
                }
                override fun onPageFinished(view: WebView, url: String?) { handler.postDelayed({ view.evaluateJavascript(CLICK_JS, null) }, 2000); handler.postDelayed({ view.evaluateJavascript(CLICK_JS, null) }, 6000) }
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.url.scheme != "https"
            }
            w.loadUrl(pageUrl)
        }
        withTimeoutOrNull(timeoutMs) { done.await() }
        withContext(Dispatchers.Main) { web?.apply { stopLoading(); loadUrl("about:blank"); destroy() } }
        return synchronized(found) { found.toList() }
    }
}
