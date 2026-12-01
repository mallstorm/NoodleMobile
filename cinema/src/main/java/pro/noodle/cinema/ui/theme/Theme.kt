package pro.noodle.cinema.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object C {
    val Bg = Color(0xFF0D141E); val Text = Color(0xFFF3F5FA); val Accent = Color(0xFFFF9B20); val Heading = Color(0xFFFF921B)
    val Link = Color(0xFFB6A7EF); val Muted = Color(0xFFB7C9DF); val Nav = Color(0xFF121C28); val Panel = Color(0xFF192432); val Border = Color(0xFF303C4B)
    val AppGradient = Brush.verticalGradient(listOf(Color(0xFF101A28), Color(0xFF0D141E), Color(0xFF111A24)))
    val TopGradient = Brush.horizontalGradient(listOf(Color(0xFF101722), Color(0xFF142C4C)))
    val CatGradient = Brush.verticalGradient(listOf(Color(0xFF293544), Color(0xFF1C2531)))
    val EpGradient = Brush.horizontalGradient(listOf(Color(0xFF202B39), Color(0xFF141D28)))
}

private val Roboto = FontFamily.SansSerif // Roboto is the Android system sans-serif

@Composable
fun CinemaTheme(content: @Composable () -> Unit) {
    val scheme = darkColorScheme(
        primary = C.Accent, onPrimary = Color(0xFF1B1203), background = C.Bg, onBackground = C.Text, surface = C.Panel, onSurface = C.Text,
        surfaceVariant = C.Panel, onSurfaceVariant = C.Muted, outline = C.Border, secondary = C.Link, error = Color(0xFFFF6B6B),
    )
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
