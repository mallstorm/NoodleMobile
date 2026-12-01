package pro.noodle.cinema.ui.common

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import pro.noodle.cinema.data.ContentEntity
import pro.noodle.cinema.ui.theme.C

val LocalPreviews = compositionLocalOf { true }

/** Typed screen states required by the spec. */
sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Content<T>(val value: T, val partialErrors: List<String> = emptyList()) : UiState<T>
    data class Empty(val message: String, val hint: String? = null) : UiState<Nothing>
    data object Offline : UiState<Nothing>
    data class SourceUnavailable(val message: String) : UiState<Nothing>
    data class AuthenticationRequired(val message: String) : UiState<Nothing>
    data class RateLimited(val message: String) : UiState<Nothing>
    data class UnsupportedCapability(val message: String) : UiState<Nothing>
    data class AccessRestricted(val message: String) : UiState<Nothing>
    data class ParseError(val message: String) : UiState<Nothing>
    data class NetworkError(val message: String) : UiState<Nothing>
}

@Composable
fun StateMessage(state: UiState<*>, onRetry: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    val (title, text) = when (state) {
        is UiState.Loading -> "Загрузка…" to null
        is UiState.Empty -> state.message to state.hint
        is UiState.Offline -> "Нет подключения к сети" to "Показаны только сохранённые данные"
        is UiState.SourceUnavailable -> "Источник недоступен" to state.message
        is UiState.AuthenticationRequired -> "Нужна авторизация" to state.message
        is UiState.RateLimited -> "Источник ограничил запросы" to state.message
        is UiState.UnsupportedCapability -> "Источник не поддерживает это" to state.message
        is UiState.AccessRestricted -> "Доступ ограничен источником" to state.message
        is UiState.ParseError -> "Не удалось разобрать ответ источника" to state.message
        is UiState.NetworkError -> "Ошибка сети" to state.message
        is UiState.Content<*> -> return
    }
    Column(modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state is UiState.Loading) CircularProgressIndicator(color = C.Accent, modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
        Text(title, color = C.Text, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        if (text != null) Text(text, color = C.Muted, fontSize = 13.sp)
        if (onRetry != null && state !is UiState.Loading) OutlinedButton(onClick = onRetry) { Text("Повторить", color = C.Accent) }
    }
}

@Composable
fun SectionHeader(title: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(4.dp).height(22.dp).clip(RoundedCornerShape(2.dp)).background(C.Heading))
        Spacer(Modifier.width(8.dp))
        Text(title, color = C.Text, fontWeight = FontWeight.Bold, fontSize = 20.sp, modifier = Modifier.weight(1f))
        if (action != null) Text("$action ›", color = C.Link, fontSize = 13.sp, modifier = Modifier.clickable(onClick = onAction).padding(4.dp))
    }
}

@Composable
fun Poster(url: String?, modifier: Modifier = Modifier, scale: ContentScale = ContentScale.Crop) {
    Box(modifier.background(C.Panel)) {
        if (url != null && LocalPreviews.current) AsyncImage(model = url, contentDescription = null, contentScale = scale, modifier = Modifier.fillMaxSize())
    }
}

@Composable
fun PosterCard(c: ContentEntity, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.aspectRatio(0.66f).clip(RoundedCornerShape(6.dp)).border(1.dp, C.Border, RoundedCornerShape(6.dp)).clickable(onClick = onClick)) {
        Poster(c.posterUrl, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xDD0D141E)), startY = 120f)))
        c.quality?.let { Badge(it, Modifier.align(Alignment.TopEnd).padding(4.dp)) }
        Column(Modifier.align(Alignment.BottomStart).padding(6.dp)) {
            Text(c.title, color = C.Text, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 15.sp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                c.rating?.let {
                    Icon(Icons.Filled.Star, null, tint = C.Accent, modifier = Modifier.size(12.dp))
                    Text("%.1f".format(it), color = C.Text, fontSize = 11.sp, modifier = Modifier.padding(start = 2.dp))
                }
                Spacer(Modifier.weight(1f))
                c.year?.let { Text("$it", color = C.Muted, fontSize = 11.sp) }
            }
        }
    }
}

@Composable
fun Badge(text: String, modifier: Modifier = Modifier) {
    Text(text, color = C.Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold,
        modifier = modifier.clip(RoundedCornerShape(3.dp)).background(Color(0xCC0D141E)).border(1.dp, C.Accent, RoundedCornerShape(3.dp)).padding(horizontal = 4.dp, vertical = 1.dp))
}

@Composable
fun Flat(modifier: Modifier = Modifier, brush: Brush = Brush.verticalGradient(listOf(C.Panel, C.Panel)), onClick: (() -> Unit)? = null, content: @Composable BoxScope.() -> Unit) {
    val shape = RoundedCornerShape(6.dp)
    Box(modifier.clip(shape).background(brush).border(1.dp, C.Border, shape).let { if (onClick != null) it.clickable(onClick = onClick) else it }, content = content)
}
