package pro.noodle.cinema.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import pro.noodle.cinema.data.ContentEntity
import pro.noodle.cinema.data.ReleaseRow
import pro.noodle.cinema.ui.HomeVM
import pro.noodle.cinema.ui.common.*
import pro.noodle.cinema.ui.theme.C
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

private val catIcons: Map<String, ImageVector> = mapOf(
    "movies" to Icons.Outlined.Movie, "series" to Icons.Outlined.Tv, "animation" to Icons.Outlined.Animation, "anime" to Icons.Outlined.AutoAwesome,
    "dorama" to Icons.Outlined.TheaterComedy, "documentary" to Icons.Outlined.Videocam, "tvshow" to Icons.Outlined.OndemandVideo,
)

@Composable
fun HomeScreen(vm: HomeVM, onOpen: (Long) -> Unit, onCategory: (String?) -> Unit, onCalendar: () -> Unit, onNew: () -> Unit = {}) {
    val premieres by vm.premieres.collectAsState(); val popular by vm.popular.collectAsState(); val latest by vm.latest.collectAsState()
    val total by vm.total.collectAsState()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
        val banners = ((premieres ?: emptyList()) + (popular ?: emptyList())).distinctBy { it.id }.filter { it.backdropUrl != null || it.posterUrl != null }.take(5)
        if (banners.isNotEmpty()) Banner(banners, onOpen)
        TextButton(onNew) { Text("Новые видео →", color = C.Link, fontWeight = FontWeight.SemiBold) }
        else if (total == 0) {
            Flat(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Text("Каталог пуст", color = C.Text, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text("Источники ещё не загружены. Нужно подключение к сети — при первом запуске каталог заполняется автоматически.", color = C.Muted, fontSize = 13.sp, modifier = Modifier.padding(vertical = 6.dp))
                    Button(onClick = vm::refresh, colors = ButtonDefaults.buttonColors(containerColor = C.Accent)) { Text("Обновить каталог") }
                }
            }
        }
        val cats = vm.categories
        val tiles = cats.map { Triple(it.id, it.title, catIcons[it.id] ?: Icons.Outlined.Movie) } + Triple<String?, String, ImageVector>(null, "Все жанры", Icons.Outlined.GridView)
        Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            tiles.chunked(4).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    row.forEach { (id, title, icon) ->
                        val all = id == null
                        Flat(Modifier.weight(1f).height(57.dp), brush = C.CatGradient, onClick = { onCategory(id) }) {
                            Column(Modifier.fillMaxSize().padding(2.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                                Icon(icon, null, tint = if (all) C.Accent else C.Muted, modifier = Modifier.size(24.dp))
                                Text(title, color = if (all) C.Accent else C.Text, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Clip, textAlign = TextAlign.Center)
                            }
                        }
                    }
                }
            }
        }
        val prem = premieres.orEmpty()
        if (prem.isNotEmpty()) { SectionHeader("Премьеры", "Все премьеры") { onCategory("premieres") }; PosterRow(prem, onOpen) }
        val rel = latest.orEmpty()
        if (rel.isNotEmpty()) { SectionHeader("Новые серии", "Календарь релизов", onCalendar); Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { rel.forEach { EpisodeRow(it, onOpen) } } }
        val pop = popular.orEmpty()
        if (pop.isNotEmpty()) { SectionHeader("Популярное", "Все популярные") { onCategory("popular") }; PosterRow(pop, onOpen) }
        Spacer(Modifier.height(12.dp))
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun Banner(items: List<ContentEntity>, onOpen: (Long) -> Unit) {
    val pager = rememberPagerState { items.size }
    Box(Modifier.fillMaxWidth().aspectRatio(2.85f).clip(RoundedCornerShape(8.dp))) {
        HorizontalPager(pager, Modifier.fillMaxSize()) { i ->
            val c = items[i]
            Box(Modifier.fillMaxSize().clickable { onOpen(c.id) }) {
                Poster(c.backdropUrl ?: c.posterUrl, Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Color(0xE60D141E), Color(0x330D141E), Color.Transparent))))
                Column(Modifier.align(Alignment.CenterStart).padding(start = 16.dp, end = 120.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(if (c.kind == "SERIES") "Сериал" else "Фильм", color = Color(0xFF1B1203), fontSize = 10.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.clip(RoundedCornerShape(3.dp)).background(C.Accent).padding(horizontal = 6.dp, vertical = 1.dp))
                    Text(c.title.uppercase(), color = Color.White, fontWeight = FontWeight.Black, fontSize = 20.sp, lineHeight = 22.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(c.year?.toString(), c.quality).joinToString(" · "), color = C.Muted, fontSize = 12.sp)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = { onOpen(c.id) }, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp), modifier = Modifier.height(32.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = C.Accent, contentColor = Color(0xFF1B1203))) {
                            Icon(Icons.Filled.PlayArrow, null, modifier = Modifier.size(18.dp)); Text("Смотреть", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                        Icon(Icons.Outlined.Info, "О фильме", tint = Color.White, modifier = Modifier.size(24.dp))
                    }
                }
            }
        }
        if (items.size > 1) Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(items.size) { Box(Modifier.size(7.dp).clip(CircleShape).background(if (pager.currentPage == it) C.Accent else Color(0x88FFFFFF))) }
        }
    }
}

@Composable
fun PosterRow(items: List<ContentEntity>, onOpen: (Long) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(horizontal = 0.dp)) {
        items(items, key = { it.id }) { c -> PosterCard(c, Modifier.width(112.dp)) { onOpen(c.id) } }
    }
}

private val dayFmt = DateTimeFormatter.ofPattern("d MMM", Locale("ru"))
fun dayLabel(ms: Long): String {
    val d = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate(); val today = LocalDate.now()
    val f = d.format(dayFmt).replace(".", "")
    return when (d) { today -> "Сегодня, $f"; today.minusDays(1) -> "Вчера, $f"; else -> f }
}

@Composable
fun EpisodeRow(r: ReleaseRow, onOpen: (Long) -> Unit) {
    Flat(Modifier.fillMaxWidth().height(52.dp), brush = C.EpGradient, onClick = { onOpen(r.contentId) }) {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Poster(r.stillUrl ?: r.posterUrl, Modifier.width(76.dp).fillMaxHeight())
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(r.title, color = C.Text, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("S%02dE%02d · %s".format(r.seasonNumber, r.number, r.episodeTitle), color = C.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(Modifier.padding(end = 6.dp), horizontalAlignment = Alignment.End) {
                r.publishedAt?.let { Text(dayLabel(it), color = C.Muted, fontSize = 11.sp) }
                r.voiceover?.let { Text(it, color = C.Muted, fontSize = 13.sp, maxLines = 1) }
            }
            Icon(Icons.Outlined.PlayCircle, null, tint = C.Text, modifier = Modifier.padding(end = 8.dp).size(26.dp))
        }
    }
}
