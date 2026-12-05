package pro.noodle.cinema.player

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.*
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import pro.noodle.cinema.playback.WebPlaybackTarget
import pro.noodle.cinema.playback.isWebPlaybackUrl

/** Displays only the site's own player. No bridge, sniffing, injected JS or decryption. */
class EmbeddedPlayerActivity : ComponentActivity() {
    private lateinit var web: WebView
    private lateinit var chrome: LinearLayout
    private var custom: View? = null
    private var customCb: WebChromeClient.CustomViewCallback? = null

    companion object {
        fun open(context: Context, target: WebPlaybackTarget) {
            context.startActivity(Intent(context, EmbeddedPlayerActivity::class.java)
                .putExtra("url", target.url).putExtra("page", target.sourcePage)
                .putExtra("domains", target.domains.toTypedArray()))
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra("url") ?: return finish()
        val domains = intent.getStringArrayExtra("domains")?.toSet().orEmpty()
        if (!isWebPlaybackUrl(url, domains)) return finish()
        val source = intent.getStringExtra("page")?.takeIf { isWebPlaybackUrl(it, domains) } ?: url
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        chrome = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(chrome, ViewGroup.LayoutParams(-1, -1))
        setContentView(root)
        val header = LinearLayout(this)
        chrome.addView(header)
        header.addView(Button(this).apply { text = "Закрыть"; setOnClickListener { finish() } })
        if (source != url) header.addView(Button(this).apply { text = "Страница источника"; setOnClickListener { if (::web.isInitialized) web.loadUrl(source) } })
        val status = TextView(this).apply { setTextColor(Color.WHITE); text = "Загружаю плеер источника…" }
        chrome.addView(status)
        web = try { WebView(this) } catch (_: RuntimeException) {
            status.text = "Android System WebView недоступен. Проверьте, что он включён и обновлён."
            return
        }
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = true
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                if (r.isForMainFrame && !isWebPlaybackUrl(r.url.toString(), domains)) {
                    status.visibility = View.VISIBLE
                    status.text = "Переход за пределы источника заблокирован."
                    return true
                }
                return r.url.scheme != "https" && r.url.toString() != "about:blank"
            }
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                if (!isWebPlaybackUrl(url, domains)) { view.stopLoading(); return }
                status.visibility = View.VISIBLE
                status.text = "Загружаю плеер источника…"
            }
            override fun onPageFinished(view: WebView, url: String) {
                if (status.text == "Загружаю плеер источника…") status.visibility = View.GONE
            }
            override fun onReceivedError(v: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) failure("Не удалось загрузить страницу источника.")
            }
            override fun onReceivedHttpError(v: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame) failure("Источник вернул HTTP ${response.statusCode}.")
            }
            private fun failure(message: String) { status.text = message; status.visibility = View.VISIBLE }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, cb: CustomViewCallback) {
                if (custom != null) { cb.onCustomViewHidden(); return }
                custom = view; customCb = cb
                root.addView(view, ViewGroup.LayoutParams(-1, -1))
                chrome.visibility = View.GONE
                WindowInsetsControllerCompat(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())
            }
            override fun onHideCustomView() { leaveFullscreen() }
        }
        chrome.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { when { custom != null -> leaveFullscreen(); web.canGoBack() -> web.goBack(); else -> finish() } }
        })
        if (savedInstanceState == null || web.restoreState(savedInstanceState) == null) web.loadUrl(url)
    }

    private fun leaveFullscreen() {
        val v = custom ?: return
        (v.parent as? ViewGroup)?.removeView(v)
        custom = null
        val cb = customCb; customCb = null; cb?.onCustomViewHidden()
        chrome.visibility = View.VISIBLE
        WindowInsetsControllerCompat(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::web.isInitialized) web.saveState(outState)
        super.onSaveInstanceState(outState)
    }
    override fun onPause() { if (::web.isInitialized) web.onPause(); super.onPause() }
    override fun onResume() { super.onResume(); if (::web.isInitialized) web.onResume() }
    override fun onDestroy() {
        leaveFullscreen()
        if (::web.isInitialized) { (web.parent as? ViewGroup)?.removeView(web); web.destroy() }
        super.onDestroy()
    }
}
