package pro.noodle.cinema.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import pro.noodle.cinema.AppContainer
import pro.noodle.cinema.catalog.repository.CatalogFilter
import pro.noodle.cinema.catalog.repository.CatalogSort
import pro.noodle.cinema.data.ContentEntity
import pro.noodle.cinema.ui.common.PosterCard
import pro.noodle.cinema.ui.theme.C
import java.text.SimpleDateFormat
import java.util.*

/** Everything the scanner found, newest first. Opening a title leads to the native player (details → «Смотреть»). */
class NewVideosVM(val c: AppContainer) : ViewModel() {
    private val prefs = c.app.getSharedPreferences("cinema_ui", android.content.Context.MODE_PRIVATE)
    val lastVisit = prefs.getLong("new_videos_visit", 0L)
    var sourceId by mutableStateOf<String?>(null); private set
    val items = mutableStateListOf<ContentEntity>()
    var loading by mutableStateOf(false); private set
    private var page = 1; private var end = false
    val sources = c.db.sources().sources().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val followed = c.settings.flow.let { f -> kotlinx.coroutines.flow.flow { f.collect { emit(it.followedSources) } } }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    init { more() }
    fun name(id: String) = c.registry.get(id)?.manifest?.name ?: id
    fun select(id: String?) { sourceId = id; items.clear(); page = 1; end = false; more() }
    fun more() { if (loading || end) return; loading = true; viewModelScope.launch {
        val r = runCatching { c.repo.catalog(CatalogFilter(sourceId = sourceId, sort = CatalogSort.ADDED), page, 30) }.getOrDefault(emptyList())
        items += r.filter { a -> items.none { it.id == a.id } }; end = r.size < 30; page++; loading = false } }
    fun markSeen() { prefs.edit().putLong("new_videos_visit", System.currentTimeMillis()).apply() }
}

@Composable
fun NewVideosScreen(vm: NewVideosVM, onOpen: (Long) -> Unit) {
    val sources by vm.sources.collectAsState(); val followed by vm.followed.collectAsState()
    DisposableEffect(Unit) { onDispose { vm.markSeen() } }
    val fmt = remember { SimpleDateFormat("d MMMM", Locale("ru")) }
    val today = remember { Calendar.getInstance().get(Calendar.DAY_OF_YEAR) to Calendar.getInstance().get(Calendar.YEAR) }
    fun day(ts: Long): String { val c = Calendar.getInstance().apply { timeInMillis = ts }; val d = c.get(Calendar.DAY_OF_YEAR) to c.get(Calendar.YEAR)
        return when { d == today -> "Сегодня"; d.second == today.second && today.first - d.first == 1 -> "Вчера"; else -> fmt.format(Date(ts)) } }
    Column(Modifier.fillMaxSize()) {
        Text("Новые видео", color = C.Heading, fontWeight = FontWeight.Bold, fontSize = 20.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
        LazyRow(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item { Chip("Все", vm.sourceId == null) { vm.select(null) } }
            items(sources.filter { it.enabled }) { s -> Chip((if (s.adapterId in followed) "🔔 " else "") + vm.name(s.adapterId), vm.sourceId == s.adapterId) { vm.select(s.adapterId) } }
        }
        if (vm.items.isEmpty() && !vm.loading) Text("Пока ничего нет. Каталог пополняется при синхронизации и в фоновом мониторинге.", color = C.Muted, modifier = Modifier.padding(16.dp))
        LazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxSize().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            var last = ""
            vm.items.forEachIndexed { i, it ->
                val d = day(it.firstSeenAt)
                if (d != last) { last = d; item(key = "h$d$i", span = { GridItemSpan(maxLineSpan) }) { Text(d, color = C.Accent, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp)) } }
                item(key = it.id) {
                    Box { PosterCard(it, Modifier.fillMaxWidth()) { onOpen(it.id) }
                        if (it.firstSeenAt > vm.lastVisit) Surface(Modifier.align(Alignment.TopStart).padding(4.dp), shape = MaterialTheme.shapes.extraSmall, color = C.Accent) { Text("NEW", color = MaterialTheme.colorScheme.onPrimary, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)) } }
                    if (i >= vm.items.size - 6) LaunchedEffect(vm.items.size) { vm.more() }
                }
            }
        }
    }
}
