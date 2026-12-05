package pro.noodle.cinema.ui.screens

import pro.noodle.cinema.ui.common.CI

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import pro.noodle.cinema.AppContainer
import pro.noodle.cinema.adapters.contract.*
import pro.noodle.cinema.data.*
import pro.noodle.cinema.catalog.repository.CatalogFilter
import pro.noodle.cinema.player.PlayerActivity
import pro.noodle.cinema.player.EmbeddedPlayerActivity
import pro.noodle.cinema.playback.*
import pro.noodle.cinema.ui.common.*
import pro.noodle.cinema.ui.theme.C

class DetailsVM(val c: AppContainer, val id: Long) : ViewModel() {
    val content = c.repo.observeContent(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val seasons = c.repo.seasons(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val lists = c.db.user().listsOf(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val progress = c.db.user().progressOf(id).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    var season by mutableStateOf<Int?>(null)
    var loading by mutableStateOf(true); var problems by mutableStateOf<List<String>>(emptyList())
    var sources by mutableStateOf<List<SourceContentEntity>>(emptyList())
    var genres by mutableStateOf<List<String>>(emptyList()); var voiceovers by mutableStateOf<List<String>>(emptyList())
    var message by mutableStateOf<String?>(null)
    var related by mutableStateOf<List<ContentEntity>>(emptyList())
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val episodes = snapshotFlow { season }.flatMapLatest { s -> if (s == null) flowOf(emptyList()) else c.repo.episodes(id, s) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init { load() }

    fun load() = viewModelScope.launch {
        loading = true
        reloadLocal()
        problems = if (c.online()) c.sync.refreshTitle(id) else listOf("Нет сети — показаны сохранённые данные")
        reloadLocal(); loading = false
    }

    private suspend fun reloadLocal() {
        sources = c.repo.sourcesOf(id); genres = c.repo.genresOf(id).map { it.title }; voiceovers = c.repo.voiceoversOf(id)
        if (season == null) season = c.db.series().seasonsNow(id).firstOrNull()?.number
        if (related.isEmpty()) c.repo.genresOf(id).firstOrNull()?.let { g ->
            related = runCatching { c.repo.catalog(CatalogFilter(genreId = g.id, kind = content.value?.kind), 1, 13) }.getOrDefault(emptyList()).filter { it.id != id }.take(12)
        }
    }

    fun toggle(list: String) = viewModelScope.launch { c.repo.toggleLibrary(id, list, list !in lists.value) }
    fun watched(s: Int, e: Int, v: Boolean) = viewModelScope.launch { c.repo.setWatched(id, s, e, v) }
    fun split(sc: SourceContentEntity) = viewModelScope.launch { c.repo.unmerge(sc.sourceId, sc.sourceContentId); message = "Источник отделён в отдельную карточку"; reloadLocal() }

    var manualPlayback by mutableStateOf<WebPlaybackTarget?>(null)
        private set

    fun playManually(context: Context) {
        val page = manualPlayback ?: return
        manualPlayback = null
        EmbeddedPlayerActivity.open(context, page)
    }

    /** Prefer clear public media; otherwise load the official player without extracting protected streams. */
    fun play(context: Context, s: Int?, e: Int?) = viewModelScope.launch {
        if (resolvingPlayback) return@launch
        resolvingPlayback = true
        message = "Ищу доступный плеер…"
        manualPlayback = null
        try {
            var fallback: WebPlaybackTarget? = null
            for (sc in sources) {
                val adapter = c.registry.get(sc.sourceId) ?: continue
                val contentKey = s?.let { n -> c.db.series().seasonsNow(id)
                    .firstOrNull { it.number == n && it.sourceId == sc.sourceId }?.sourceContentId } ?: sc.sourceContentId
                val domains = adapter.manifest.domains
                val options = adapter.getPlaybackOptions(PlaybackRequest(contentKey, s, e)).valueOrNull()?.options.orEmpty()
                val web = webTarget(options, domains, e != null)
                if (fallback == null) fallback = web
                if (e != null && manualPlayback == null && isWebPlaybackUrl(sc.pageUrl, domains)) {
                    manualPlayback = WebPlaybackTarget(sc.pageUrl, domains)
                }
                val page = options.filterIsInstance<PlaybackOption.External>()
                    .firstOrNull { !it.officialFrame && (e == null || it.exactEpisode) }?.url
                    ?: if (e == null) options.filterIsInstance<PlaybackOption.Direct>().firstOrNull()?.url else null
                if (page == null) continue
                val stream = try {
                    kotlinx.coroutines.withTimeoutOrNull(6_000) {
                        pro.noodle.cinema.playback.NativeMedia.resolve(c.http, c.registry.fetcher(adapter.manifest),
                            page, domains, c.current.preferredQuality)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: java.io.IOException) { null }
                if (stream != null) {
                    c.repo.markOpened(id, null, s, e)
                    context.startActivity(Intent(context, PlayerActivity::class.java).putExtra("url", stream.url)
                        .putExtra("format", stream.format.name).putExtra("referer", stream.referer)
                        .putExtra("domains", domains.toTypedArray())
                        .putExtra("contentId", id).putExtra("season", s ?: 0).putExtra("episode", e ?: 0)
                        .putExtra("title", content.value?.title ?: ""))
                    message = null
                    manualPlayback = null
                    return@launch
                }
            }
            if (fallback != null) {
                manualPlayback = null
                message = null
                EmbeddedPlayerActivity.open(context, fallback)
            } else {
                message = if (manualPlayback != null) "У источника нет отдельной ссылки на эту серию. Её можно выбрать в плеере источника."
                else "У источников нет доступного плеера для этой карточки."
            }
        } finally { resolvingPlayback = false }
    }

    private var resolvingPlayback = false

    class Factory(private val c: AppContainer, private val id: Long) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>) = DetailsVM(c, id) as T
    }
}

@Composable
fun DetailsScreen(vm: DetailsVM, onBack: () -> Unit, onOpenSource: () -> Unit, onOpenRelated: (Long) -> Unit = {}) {
    val context = LocalContext.current
    val c by vm.content.collectAsState(); val seasons by vm.seasons.collectAsState(); val eps by vm.episodes.collectAsState()
    val lists by vm.lists.collectAsState(); val prog by vm.progress.collectAsState()
    val content = c
    if (content == null) { StateMessage(UiState.Loading); return }
    val isSeries = content.kind == "SERIES"
    val watchedSet = prog.filter { it.watched }.map { it.seasonNumber to it.episodeNumber }.toSet()
    val cont = prog.filter { !it.watched }.maxByOrNull { it.updatedAt }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Box(Modifier.fillMaxWidth().height(210.dp)) {
                Poster(content.backdropUrl ?: content.posterUrl, Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color(0x550D141E), Color(0xFF0D141E)))))
                IconButton(onBack, Modifier.padding(4.dp)) { Icon(Icons.Filled.ArrowBack, "Назад", tint = Color.White) }
            }
        }
        item {
            Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(content.title, color = C.Text, fontWeight = FontWeight.Bold, fontSize = 22.sp)
                content.originalTitle?.let { Text(it, color = C.Muted, fontSize = 13.sp) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (isSeries) "Сериал" else "Фильм", color = C.Muted, fontSize = 13.sp)
                    content.year?.let { Text("$it", color = C.Muted, fontSize = 13.sp) }
                    content.runtimeMin?.let { Text("$it мин", color = C.Muted, fontSize = 13.sp) }
                    content.ageRating?.let { Badge(it) }
                    content.quality?.let { Badge(it) }
                    content.rating?.let { Icon(Icons.Filled.Star, null, tint = C.Accent, modifier = Modifier.size(14.dp)); Text("%.1f".format(it), color = C.Text, fontSize = 13.sp) }
                }
                if (vm.genres.isNotEmpty()) Text(vm.genres.joinToString(" · "), color = C.Link, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val label = when { cont != null && isSeries -> "Продолжить S%02dE%02d".format(cont.seasonNumber, cont.episodeNumber); cont != null -> "Продолжить"; else -> "Смотреть" }
                    Button({ vm.play(context, if (isSeries) (cont?.seasonNumber ?: eps.firstOrNull()?.seasonNumber ?: seasons.firstOrNull()?.number) else null,
                        if (isSeries) (cont?.episodeNumber ?: eps.firstOrNull()?.number) else null) },
                        colors = ButtonDefaults.buttonColors(containerColor = C.Accent, contentColor = Color(0xFF1B1203))) {
                        Icon(Icons.Filled.PlayArrow, null); Text(label, fontWeight = FontWeight.Bold)
                    }
                    ToggleBtn("Избранное", "favorite" in lists, Icons.Outlined.FavoriteBorder, Icons.Filled.Favorite) { vm.toggle("favorite") }
                    ToggleBtn("Позже", "watch_later" in lists, CI.BookmarkBorder, CI.Bookmark) { vm.toggle("watch_later") }
                    if (isSeries) ToggleBtn("Сериал", "saved_series" in lists, CI.AddCircleOutline, Icons.Filled.CheckCircle) { vm.toggle("saved_series") }
                }
                if (vm.loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.Accent, trackColor = C.Panel)
                vm.problems.forEach { Text(it, color = Color(0xFFFFB4A9), fontSize = 12.sp) }
                vm.message?.let { Text(it, color = C.Accent, fontSize = 13.sp) }
                if (vm.manualPlayback != null && vm.message?.startsWith("У источника нет отдельной") == true) {
                    OutlinedButton({ vm.playManually(context) }) { Text("Выбрать серию в плеере источника") }
                }
                content.description?.let { Text(it, color = C.Text, fontSize = 14.sp, lineHeight = 20.sp) }
            }
        }
        if (isSeries && seasons.isNotEmpty()) {
            item {
                SectionHeader("Сезоны")
                androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(horizontal = 12.dp)) {
                    items(seasons, key = { it.number }) { s -> Chip(if (s.number == 0) "Спецвыпуски" else "Сезон ${s.number}", vm.season == s.number) { vm.season = s.number } }
                }
            }
            if (eps.isEmpty()) item { Text("Список серий источник не предоставил.", color = C.Muted, fontSize = 13.sp, modifier = Modifier.padding(12.dp)) }
            items(eps, key = { "${it.seasonNumber}-${it.number}" }) { e ->
                val w = (e.seasonNumber to e.number) in watchedSet
                Flat(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp), brush = C.EpGradient, onClick = { vm.play(context, e.seasonNumber, e.number) }) {
                    Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${e.number}. ${e.title}", color = if (w) C.Muted else C.Text, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val meta = listOfNotNull(e.airDate, e.voiceover, if (e.derived) "по счётчику источника" else null, if (e.special) "спецвыпуск" else null)
                            if (meta.isNotEmpty()) Text(meta.joinToString(" · "), color = C.Muted, fontSize = 11.sp)
                        }
                        IconButton({ vm.watched(e.seasonNumber, e.number, !w) }) { Icon(if (w) Icons.Filled.CheckCircle else CI.CheckCircleOutline, "Просмотрено", tint = if (w) C.Accent else C.Muted) }
                    }
                }
            }
        }
        if (vm.voiceovers.isNotEmpty()) item { SectionHeader("Озвучки"); Text(vm.voiceovers.joinToString(", "), color = C.Muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 12.dp)) }
        if (vm.related.isNotEmpty()) {
            val cols = vm.c.current.relatedVideosColumns.coerceIn(1, 2)
            item { SectionHeader("Похожие") }
            items(vm.related.chunked(cols)) { row ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    row.forEach { r -> PosterCard(r, Modifier.weight(1f)) { onOpenRelated(r.id) } }
                    repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        item {
            SectionHeader("Доступно в источниках")
            Column(Modifier.padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                vm.sources.forEach { sc ->
                    Flat(Modifier.fillMaxWidth(), onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(sc.pageUrl))) }) {
                        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(sc.sourceId.substringAfterLast('.').replaceFirstChar(Char::uppercase), color = C.Text, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                Text(sc.title + (sc.mergeReason?.let { " · объединено ($it)" } ?: ""), color = C.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (vm.sources.size > 1) TextButton({ vm.split(sc) }) { Text("Разделить", color = C.Link, fontSize = 12.sp) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToggleBtn(label: String, on: Boolean, off: androidx.compose.ui.graphics.vector.ImageVector, onIcon: androidx.compose.ui.graphics.vector.ImageVector, click: () -> Unit) {
    IconButton(click) { Icon(if (on) onIcon else off, label, tint = if (on) C.Accent else C.Muted) }
}
