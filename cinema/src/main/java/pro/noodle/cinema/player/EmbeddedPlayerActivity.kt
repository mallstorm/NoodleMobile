package pro.noodle.cinema.player

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.*
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Shows the source's own official player page inside the app, only for video (not the app UI).
 * No stream extraction: the site's player runs as the site intends. Navigation is limited to the source's domains over HTTPS.
 */
class EmbeddedPlayerActivity : ComponentActivity() {
    private lateinit var web: WebView
    private var custom: View? = null
    private var customCb: WebChromeClient.CustomViewCallback? = null

    private fun allowed(u: android.net.Uri, domains: Set<String>): Boolean =
        u.scheme == "https" && u.host?.lowercase()?.let { h -> domains.any { h == it || h.endsWith(".$it") } } == true

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra("url") ?: return finish()
        val domains = intent.getStringArrayExtra("domains")?.map { it.lowercase() }?.toSet().orEmpty()
        if (!allowed(android.net.Uri.parse(url), domains)) return finish()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        web = WebView(this).apply {
            settings.javaScriptEnabled = true; settings.domStorageEnabled = true; settings.mediaPlaybackRequiresUserGesture = false
            settings.allowFileAccess = false; settings.allowContentAccess = false; settings.javaScriptCanOpenWindowsAutomatically = false
            settings.setSupportMultipleWindows(false)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = !allowed(r.url, domains)
                override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? = null
            }
            webChromeClient = object : WebChromeClient() {
                override fun onShowCustomView(view: View, cb: CustomViewCallback) {
                    custom = view; customCb = cb; root.addView(view, ViewGroup.LayoutParams(-1, -1)); web.visibility = View.GONE
                    WindowInsetsControllerCompat(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())
                    requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                }
                override fun onHideCustomView() { leaveFullscreen() }
            }
            loadUrl(url)
        }
        root.addView(web, ViewGroup.LayoutParams(-1, -1)); setContentView(root)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { when { custom != null -> leaveFullscreen(); web.canGoBack() -> web.goBack(); else -> finish() } }
        })
    }

    private fun leaveFullscreen() {
        custom?.let { (it.parent as? ViewGroup)?.removeView(it) }; custom = null; customCb?.onCustomViewHidden(); customCb = null
        web.visibility = View.VISIBLE
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        WindowInsetsControllerCompat(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
    }

    override fun onPause() { web.onPause(); super.onPause() }
    override fun onResume() { super.onResume(); web.onResume() }
    override fun onDestroy() { (web.parent as? ViewGroup)?.removeView(web); web.destroy(); super.onDestroy() }
}
