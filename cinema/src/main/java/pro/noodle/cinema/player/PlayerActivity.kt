package pro.noodle.cinema.player

import android.app.PictureInPictureParams
import android.content.res.Configuration
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import pro.noodle.cinema.CinemaApp

/** Plays direct MP4/HLS/DASH streams provided by adapters. Saves resume position, supports speed, tracks selection and PiP. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlayerActivity : ComponentActivity() {
    private var player: ExoPlayer? = null
    private var contentId = 0L; private var season = 0; private var episode = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply { hide(WindowInsetsCompat.Type.systemBars()); systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE }
        val url = intent.getStringExtra("url") ?: return finish()
        contentId = intent.getLongExtra("contentId", 0); season = intent.getIntExtra("season", 0); episode = intent.getIntExtra("episode", 0)
        val c = (application as CinemaApp).container
        val format = intent.getStringExtra("format")
        val item = MediaItem.Builder().setUri(url).setMediaMetadata(MediaMetadata.Builder().setTitle(intent.getStringExtra("title")).build())
            .apply { when (format) { "HLS" -> setMimeType(MimeTypes.APPLICATION_M3U8); "DASH" -> setMimeType(MimeTypes.APPLICATION_MPD) } }.build()
        val referer = intent.getStringExtra("referer")
        val domains = intent.getStringArrayExtra("domains")?.toSet()
        val mediaClient = domains?.let { pro.noodle.cinema.playback.NativeMedia.client(c.http, it) } ?: c.http
        var playbackError by mutableStateOf(false)
        val http = androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(mediaClient)
            .setDefaultRequestProperties(buildMap { if (!referer.isNullOrEmpty()) { put("Referer", referer); put("User-Agent", if (domains != null) "NoodleCinema/1.0" else pro.noodle.cinema.playback.BrowserLikeUa.VALUE) } })
        val p = ExoPlayer.Builder(this).setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(this).setDataSourceFactory(http)).build().also { player = it }
        lifecycleScope.launch {
            val s = c.settings.flow.first()
            p.setMediaItem(item)
            if (s.resumePlayback) c.repo.progress(contentId, season, episode)?.takeIf { it.positionMs > 0 }?.let { p.seekTo(it.positionMs) }
            p.setPlaybackSpeed(s.playbackSpeed); p.prepare(); p.playWhenReady = true
            while (true) { delay(5000); save() }
        }
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) { playbackError = true }
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) { save(); if (!isInPictureInPictureMode) finish() } }
        })
        setContent {
            MaterialTheme {
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    if (playbackError) AlertDialog(
                        onDismissRequest = { finish() },
                        title = { Text("Не удалось воспроизвести") },
                        text = { Text("Источник не отдал доступный поток или соединение прервалось.") },
                        confirmButton = { TextButton(onClick = { finish() }) { Text("Назад") } }
                    )
                    AndroidView({ ctx -> PlayerView(ctx).apply { player = p; setShowSubtitleButton(true); controllerShowTimeoutMs = 3000 } }, Modifier.fillMaxSize())
                }
            }
        }
    }

    private fun save() {
        val p = player ?: return; if (contentId == 0L) return
        val dur = p.duration.takeIf { it > 0 } ?: return
        val c = (application as CinemaApp).container
        c.scope.launch { c.repo.saveProgress(contentId, season, episode, p.currentPosition, dur) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val c = (application as CinemaApp).container
        if (c.current.pictureInPicture && player?.isPlaying == true) enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build())
    }

    override fun onStop() { save(); if (!isInPictureInPictureMode) player?.pause(); super.onStop() }
    override fun onDestroy() { save(); player?.release(); player = null; super.onDestroy() }
    override fun onPictureInPictureModeChanged(inPip: Boolean, newConfig: Configuration) { super.onPictureInPictureModeChanged(inPip, newConfig) }
}
