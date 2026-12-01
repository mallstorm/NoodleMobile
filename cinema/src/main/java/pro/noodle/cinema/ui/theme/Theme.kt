package pro.noodle.cinema.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

class Palette(
    val id: String, val title: String, val light: Boolean,
    val bg: Color, val text: Color, val accent: Color, val heading: Color, val link: Color, val muted: Color,
    val nav: Color, val panel: Color, val border: Color, val onAccent: Color, val grad: List<Color>, val top: List<Color>, val cat: List<Color>, val ep: List<Color>,
)

object Themes {
    val all = listOf(
        Palette("cinema", "Cinema", false, Color(0xFF0D141E), Color(0xFFF3F5FA), Color(0xFFFF9B20), Color(0xFFFF921B), Color(0xFFB6A7EF), Color(0xFFB7C9DF), Color(0xFF121C28), Color(0xFF192432), Color(0xFF303C4B), Color(0xFF1B1203),
            listOf(Color(0xFF101A28), Color(0xFF0D141E), Color(0xFF111A24)), listOf(Color(0xFF101722), Color(0xFF142C4C)), listOf(Color(0xFF293544), Color(0xFF1C2531)), listOf(Color(0xFF202B39), Color(0xFF141D28))),
        Palette("noodle_neon", "Noodle Neon", false, Color(0xFF0B0712), Color(0xFFF7F2FF), Color(0xFFFF3D81), Color(0xFFFF5C9A), Color(0xFF3FE0FF), Color(0xFFC9B8E6), Color(0xFF130C1E), Color(0xFF1C1230), Color(0xFF3B2A57), Color(0xFF2A0614),
            listOf(Color(0xFF150B24), Color(0xFF0B0712), Color(0xFF12091D)), listOf(Color(0xFF150B24), Color(0xFF2A1148)), listOf(Color(0xFF2E1D4A), Color(0xFF1C1230)), listOf(Color(0xFF241640), Color(0xFF150C26))),
        Palette("blue_glass", "Blue Glass", false, Color(0xFF07121F), Color(0xFFEFF6FF), Color(0xFF4DA3FF), Color(0xFF6DB6FF), Color(0xFF9AD0FF), Color(0xFFAFC6E0), Color(0xFF0C1B2D), Color(0xFF122A44), Color(0xFF244766), Color(0xFF031325),
            listOf(Color(0xFF0B1B30), Color(0xFF07121F), Color(0xFF0A1726)), listOf(Color(0xFF0B1B30), Color(0xFF123B66)), listOf(Color(0xFF1B3A5C), Color(0xFF122A44)), listOf(Color(0xFF173352), Color(0xFF0E2238))),
        Palette("emerald_pulse", "Emerald Pulse", false, Color(0xFF07140F), Color(0xFFEFFAF4), Color(0xFF2FE08F), Color(0xFF4FEAA3), Color(0xFF9BE8C7), Color(0xFFA9CDBB), Color(0xFF0B1D16), Color(0xFF112B20), Color(0xFF225240), Color(0xFF03150C),
            listOf(Color(0xFF0B2018), Color(0xFF07140F), Color(0xFF0A1A13)), listOf(Color(0xFF0B2018), Color(0xFF105038)), listOf(Color(0xFF1B4533), Color(0xFF112B20)), listOf(Color(0xFF173B2C), Color(0xFF0E2218))),
        Palette("graphite_pro", "Graphite Pro", false, Color(0xFF111214), Color(0xFFEDEEF0), Color(0xFFFFB300), Color(0xFFFFC233), Color(0xFFB0BEC5), Color(0xFFA7ADB4), Color(0xFF17181B), Color(0xFF212328), Color(0xFF383B42), Color(0xFF1B1300),
            listOf(Color(0xFF17181B), Color(0xFF111214), Color(0xFF15161A)), listOf(Color(0xFF17181B), Color(0xFF2A2C32)), listOf(Color(0xFF30333A), Color(0xFF212328)), listOf(Color(0xFF282A30), Color(0xFF1A1B1F))),
        Palette("aurora_light", "Aurora Light", true, Color(0xFFF2F5FA), Color(0xFF14202E), Color(0xFFD9480F), Color(0xFFC2410C), Color(0xFF5B4BC4), Color(0xFF52627A), Color(0xFFFFFFFF), Color(0xFFFFFFFF), Color(0xFFD5DCE8), Color(0xFFFFFFFF),
            listOf(Color(0xFFF7F9FD), Color(0xFFF2F5FA), Color(0xFFEDF1F8)), listOf(Color(0xFFFFFFFF), Color(0xFFE6EEFB)), listOf(Color(0xFFE9EEF7), Color(0xFFDDE5F2)), listOf(Color(0xFFF1F4FA), Color(0xFFE6EBF4))),
    )
    var current by mutableStateOf(all[0]); private set
    fun select(id: String) { val p = all.firstOrNull { it.id == id } ?: all[0]; if (p !== current) current = p }
}

object C {
    val Bg get() = Themes.current.bg; val Text get() = Themes.current.text; val Accent get() = Themes.current.accent; val Heading get() = Themes.current.heading
    val Link get() = Themes.current.link; val Muted get() = Themes.current.muted; val Nav get() = Themes.current.nav; val Panel get() = Themes.current.panel; val Border get() = Themes.current.border
    val AppGradient get() = Brush.verticalGradient(Themes.current.grad)
    val TopGradient get() = Brush.horizontalGradient(Themes.current.top)
    val CatGradient get() = Brush.verticalGradient(Themes.current.cat)
    val EpGradient get() = Brush.horizontalGradient(Themes.current.ep)
}

private val Roboto = FontFamily.SansSerif // Roboto is the Android system sans-serif

@Composable
fun CinemaTheme(content: @Composable () -> Unit) {
    val p = Themes.current
    val scheme = (if (p.light) lightColorScheme(
        primary = p.accent, onPrimary = p.onAccent, background = p.bg, onBackground = p.text, surface = p.panel, onSurface = p.text,
        surfaceVariant = p.panel, onSurfaceVariant = p.muted, outline = p.border, secondary = p.link, error = Color(0xFFB3261E),
    ) else darkColorScheme(
        primary = p.accent, onPrimary = p.onAccent, background = p.bg, onBackground = p.text, surface = p.panel, onSurface = p.text,
        surfaceVariant = p.panel, onSurfaceVariant = p.muted, outline = p.border, secondary = p.link, error = Color(0xFFFF6B6B),
    ))
    val base = Typography()
    val t = Typography(
        titleLarge = TextStyle(fontFamily = Roboto, fontWeight = FontWeight.Bold, fontSize = 22.sp),
        titleMedium = TextStyle(fontFamily = Roboto, fontWeight = FontWeight.Bold, fontSize = 17.sp),
        bodyLarge = TextStyle(fontFamily = Roboto, fontSize = 15.sp), bodyMedium = TextStyle(fontFamily = Roboto, fontSize = 14.sp),
        bodySmall = TextStyle(fontFamily = Roboto, fontSize = 12.sp), labelMedium = TextStyle(fontFamily = Roboto, fontSize = 12.sp),
        labelSmall = TextStyle(fontFamily = Roboto, fontSize = 11.sp),
    )
    MaterialTheme(colorScheme = scheme, typography = t, content = content)
}
