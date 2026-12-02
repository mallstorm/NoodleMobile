package pro.noodle.cinema.ui.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** The few icons the app needs beyond Material's core set (replaces material-icons-extended, ~10 MB of unused vectors). Drawn on a 24×24 grid. */
object CI {
    private fun icon(name: String, d: String, filled: Boolean = false): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            addPath(PathParser().parsePathString(d).toNodes(), fill = if (filled) SolidColor(Color.Black) else null,
                stroke = if (filled) null else SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
        }.build()
    val Movie: ImageVector by lazy { icon("Movie", "M4 8h16v11H4z M4 8l3-4h3l-3 4 M11 8l3-4h3l-3 4") }
    val GridView: ImageVector by lazy { icon("GridView", "M4 4h6v6H4z M14 4h6v6h-6z M4 14h6v6H4z M14 14h6v6h-6z") }
    val Fingerprint: ImageVector by lazy { icon("Fingerprint", "M12 4a8 8 0 0 0-8 8 M12 8a4 4 0 0 0-4 4v2 M12 4a8 8 0 0 1 8 8v2 M12 8a4 4 0 0 1 4 4v3 M12 12v4a3 3 0 0 1-1 3") }
    val Videocam: ImageVector by lazy { icon("Videocam", "M3 7h12v10H3z M15 11l6-4v10l-6-4z") }
    val Tv: ImageVector by lazy { icon("Tv", "M3 7h18v12H3z M8 3l4 4 4-4") }
    val TheaterComedy: ImageVector by lazy { icon("TheaterComedy", "M4 5h9v7a4.5 4.5 0 0 1-9 0z M6.5 9h.01 M10.5 9h.01 M6.5 13c1 1 3 1 4 0 M15 9h5v5a2.5 2.5 0 0 1-5 0z") }
    val Science: ImageVector by lazy { icon("Science", "M9 3h6 M10 3v6l-5 9a2 2 0 0 0 2 3h10a2 2 0 0 0 2-3l-5-9V3") }
    val PlayCircle: ImageVector by lazy { icon("PlayCircle", "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18z M10 8.5l6 3.5-6 3.5z") }
    val OpenInBrowser: ImageVector by lazy { icon("OpenInBrowser", "M5 5h7 M5 5v14h14v-7 M13 11l7-7 M15 4h5v5") }
    val OndemandVideo: ImageVector by lazy { icon("OndemandVideo", "M3 5h18v12H3z M10 8.5l5 2.5-5 2.5z M8 21h8") }
    val Login: ImageVector by lazy { icon("Login", "M10 4h9v16h-9 M4 12h10 M10 8l4 4-4 4") }
    val Layers: ImageVector by lazy { icon("Layers", "M12 3l9 5-9 5-9-5z M3 13l9 5 9-5") }
    val Gesture: ImageVector by lazy { icon("Gesture", "M4 15c3-9 5-9 7 0s4 9 9-6") }
    val FolderOpen: ImageVector by lazy { icon("FolderOpen", "M3 7h6l2 2h10v10H3z") }
    val Download: ImageVector by lazy { icon("Download", "M12 4v11 M7 11l5 5 5-5 M5 20h14") }
    val CloudOff: ImageVector by lazy { icon("CloudOff", "M7 18h10a4 4 0 0 0 .5-8A6 6 0 0 0 6.5 9 4.5 4.5 0 0 0 7 18z M4 4l16 16") }
    val CheckCircleOutline: ImageVector by lazy { icon("CheckCircleOutline", "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18z M8 12l3 3 5-6") }
    val BookmarkBorder: ImageVector by lazy { icon("BookmarkBorder", "M6 4h12v17l-6-4-6 4z") }
    val AutoAwesome: ImageVector by lazy { icon("AutoAwesome", "M12 3l1.8 5.2L19 10l-5.2 1.8L12 17l-1.8-5.2L5 10l5.2-1.8z M19 16l.8 2.2L22 19l-2.2.8L19 22l-.8-2.2L16 19l2.2-.8z") }
    val Animation: ImageVector by lazy { icon("Animation", "M4 4h10v10H4z M10 10h10v10H10z") }
    val AddCircleOutline: ImageVector by lazy { icon("AddCircleOutline", "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18z M12 8v8 M8 12h8") }
    val NotificationsNone: ImageVector by lazy { icon("NotificationsNone", "M6 17V11a6 6 0 0 1 12 0v6l2 2H4z M10 21h4") }
    val Bookmark: ImageVector by lazy { icon("Bookmark", "M6 4h12v17l-6-4-6 4z", filled = true) }
}
