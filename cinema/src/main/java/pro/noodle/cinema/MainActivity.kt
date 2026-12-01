package pro.noodle.cinema

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import pro.noodle.cinema.security.AppLockGate
import pro.noodle.cinema.settings.CinemaSettings
import pro.noodle.cinema.ui.AppRoot
import pro.noodle.cinema.ui.theme.CinemaTheme
import pro.noodle.cinema.ui.theme.Themes

class MainActivity : ComponentActivity() {
    private var relock: (() -> Unit)? = null

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) relock?.invoke()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = (application as CinemaApp).container
        setContent {
            val loaded by c.settings.flow.collectAsState(initial = null as CinemaSettings?)
            val s = loaded ?: return@setContent
            Themes.select(s.theme)
            val light = Themes.current.light
            LaunchedEffect(light) {
                val t = android.graphics.Color.TRANSPARENT
                enableEdgeToEdge(
                    statusBarStyle = if (light) SystemBarStyle.light(t, t) else SystemBarStyle.dark(t),
                    navigationBarStyle = if (light) SystemBarStyle.light(t, t) else SystemBarStyle.dark(t),
                )
            }
            var unlocked by remember { mutableStateOf(false) }
            LaunchedEffect(s.lockMode) { if (s.lockMode == "none") unlocked = true }
            DisposableEffect(s.lockMode) {
                relock = if (s.lockMode == "none") null else ({ unlocked = false })
                onDispose { relock = null }
            }
            if (s.lockMode == "none" || unlocked) AppRoot(c)
            else CinemaTheme { AppLockGate(s) { unlocked = true } }
        }
    }
}
