package pro.noodle.cinema.ui.screens

import pro.noodle.cinema.ui.common.CI

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import pro.noodle.cinema.BuildConfig
import pro.noodle.cinema.data.*
import pro.noodle.cinema.ui.*
import pro.noodle.cinema.ui.common.*
import pro.noodle.cinema.ui.theme.C
import java.text.DateFormat
import java.time.*
import java.util.Date

@Composable
fun SearchScreen(vm: SearchVM, onBack: () -> Unit, onOpen: (Long) -> Unit) {
    val history by vm.history.collectAsState()
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
            IconButton(onBack) { Icon(Icons.Filled.ArrowBack, "Назад", tint = C.Text) }
            val focus = remember { androidx.compose.ui.focus.FocusRequester() }
            TextField(vm.query, vm::onQuery, Modifier.weight(1f).focusRequester(focus), singleLine = true, placeholder = { Text("Фильмы и сериалы", color = C.Muted) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { vm.onQuery(vm.query) }),
                colors = TextFieldDefaults.colors(focusedContainerColor = C.Panel, unfocusedContainerColor = C.Panel, focusedTextColor = C.Text, unfocusedTextColor = C.Text,
                    focusedIndicatorColor = C.Accent, unfocusedIndicatorColor = C.Border, cursorColor = C.Accent),
                trailingIcon = { if (vm.query.isNotEmpty()) IconButton({ vm.onQuery("") }) { Icon(Icons.Filled.Close, "Очистить", tint = C.Muted) } })
            LaunchedEffect(Unit) { focus.requestFocus() }
        }
        if (vm.loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.Accent, trackColor = C.Panel)
        vm.errors.forEach { Text("⚠ $it", color = androidx.compose.ui.graphics.Color(0xFFFFB4A9), fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)) }
        when {
            vm.query.isBlank() -> if (history.isNotEmpty()) Column(Modifier.padding(12.dp)) {
                Text("Недавние запросы", color = C.Muted, fontSize = 12.sp)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) { items(history) { h -> Chip(h, false) { vm.onQuery(h) } } }
            }
            vm.results.isEmpty() && vm.searched && !vm.loading -> StateMessage(UiState.Empty("Ничего не найдено", "Проверьте запрос или подключённые источники"))
            else -> LazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxSize(), contentPadding = PaddingValues(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(vm.results, key = { it.id }) { PosterCard(it) { onOpen(it.id) } }
            }
        }
    }
}

@Composable
fun CalendarScreen(vm: CalendarVM, onOpen: (Long) -> Unit) {
    val rel = vm.releases
    if (rel == null) { StateMessage(UiState.Loading); return }
    if (rel.isEmpty() && vm.upcoming.isEmpty()) { StateMessage(UiState.Empty("Релизов пока нет", "Источники, поддерживающие новые серии, заполнят календарь при синхронизации")); return }
    val zone = ZoneId.systemDefault()
    val byDay = rel.groupBy { Instant.ofEpochMilli(it.publishedAt!!).atZone(zone).toLocalDate() }.toSortedMap(compareByDescending { it })
    LazyColumn(contentPadding = PaddingValues(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (vm.upcoming.isNotEmpty()) {
            item { SectionHeader("Ожидаются") }
            items(vm.upcoming) { r -> Flat(Modifier.fillMaxWidth(), onClick = { onOpen(r.contentId) }) {
                Column(Modifier.padding(10.dp)) { Text(r.title, color = C.Text, fontWeight = FontWeight.Bold); Text("S%02dE%02d · %s".format(r.seasonNumber, r.number, r.airDate ?: ""), color = C.Muted, fontSize = 12.sp) } } }
        }
        byDay.forEach { (day, list) ->
            item { SectionHeader(dayLabel(day.atStartOfDay(zone).toInstant().toEpochMilli())) }
            items(list, key = { "${it.contentId}-${it.seasonNumber}-${it.number}-${it.voiceover}" }) { EpisodeRow(it, onOpen) }
        }
    }
}

@Composable
fun SourcesScreen(vm: SourcesVM, onStudio: () -> Unit = {}) {
    val adapters by vm.adapters.collectAsState(); val sources by vm.sources.collectAsState(); val followed by vm.followed.collectAsState()
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.import(context, uri) }
    LazyColumn(contentPadding = PaddingValues(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Button({ picker.launch(arrayOf("application/json", "text/plain", "*/*")) }, colors = ButtonDefaults.buttonColors(containerColor = C.Accent, contentColor = androidx.compose.ui.graphics.Color(0xFF1B1203))) {
                Icon(Icons.Filled.Add, null); Text("Добавить адаптер (SNP)", fontWeight = FontWeight.Bold)
            }
            OutlinedButton(onStudio, Modifier.padding(top = 6.dp)) { Icon(CI.AutoAwesome, null, tint = C.Accent); Spacer(Modifier.width(6.dp)); Text("Cinema Studio — создать адаптер для сайта", color = C.Text) }
            vm.message?.let { Text(it, color = C.Accent, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }
        }
        items(adapters, key = { it.id }) { a ->
            val s = sources.firstOrNull { it.adapterId == a.id }
            Flat(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(a.name, color = C.Text, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                            Text("v${a.version} · контракт ${a.contractVersion} · ${if (a.builtIn) "встроенный" else "импортирован"}", color = C.Muted, fontSize = 12.sp)
                        }
                        IconToggleButton(a.id in followed, { vm.follow(a.id, it) }) { Icon(if (a.id in followed) Icons.Filled.Notifications else CI.NotificationsNone, "Следить за новинками", tint = if (a.id in followed) C.Accent else C.Muted) }
                        Switch(s?.enabled ?: false, { vm.toggle(a.id, it) }, Modifier.scale(0.75f), colors = SwitchDefaults.colors(checkedTrackColor = C.Accent))
                    }
                    Text("Записей: ${s?.itemCount ?: 0}" + (s?.lastSyncAt?.let { " · обновлено ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it))}" } ?: " · ещё не синхронизирован"), color = C.Muted, fontSize = 12.sp)
                    s?.lastError?.let { Text("Ошибка: $it", color = androidx.compose.ui.graphics.Color(0xFFFFB4A9), fontSize = 12.sp) }
                    a.healthOk?.let { Text((if (it) "✔ " else "✖ ") + (a.healthMessage ?: ""), color = if (it) androidx.compose.ui.graphics.Color(0xFF7BD88F) else androidx.compose.ui.graphics.Color(0xFFFFB4A9), fontSize = 12.sp) }
                    val busy = a.id in vm.busy
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.Accent, trackColor = C.Panel)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton({ vm.check(a.id) }, enabled = !busy) { Text("Проверить", color = C.Link) }
                        TextButton({ vm.refresh(a.id) }, enabled = !busy) { Text("Обновить", color = C.Link) }
                        TextButton({ vm.diagnose(a.id) }, enabled = !busy) { Text("Диагностика", color = C.Link) }
                        TextButton({ vm.showCategories(a.id) }) { Text("Категории", color = C.Link) }
                        if (!a.builtIn) TextButton({ vm.remove(a.id) }) { Text("Удалить", color = androidx.compose.ui.graphics.Color(0xFFFF8A80)) }
                    }
                }
            }
        }
    }
    vm.categories?.let { (id, cats) ->
        AlertDialog({ vm.categories = null }, confirmButton = { TextButton({ vm.categories = null }) { Text("Закрыть", color = C.Accent) } }, containerColor = C.Panel,
            title = { Text("Категории источника", color = C.Text) },
            text = { LazyColumn { items(cats) { c -> Text("${c.title} — ${c.kind.lowercase()}" + (c.globalCategoryId?.let { " → $it" } ?: ""), color = C.Text, fontSize = 13.sp, modifier = Modifier.padding(vertical = 2.dp)) }
                if (cats.isEmpty()) item { Text("Источник не публикует категории", color = C.Muted) } } })
    }
}

@Composable
fun LibraryScreen(vm: LibraryVM, onOpen: (Long) -> Unit) {
    val tabs = listOf("Избранное", "Позже", "Продолжить", "История", "Просмотрено", "Сериалы")
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val lists = listOf(vm.favorites, vm.later, null, vm.history, vm.watched, vm.saved)
    Column(Modifier.fillMaxSize()) {
        ScrollableTabRow(tab, containerColor = androidx.compose.ui.graphics.Color.Transparent, edgePadding = 4.dp, indicator = {}, divider = {}) {
            tabs.forEachIndexed { i, t -> Tab(tab == i, { tab = i }) { Text(t, color = if (tab == i) C.Accent else C.Muted, fontWeight = if (tab == i) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.padding(10.dp)) } }
        }
        if (tab == 2) {
            val cont by vm.cont.collectAsState()
            if (cont.isEmpty()) StateMessage(UiState.Empty("Нечего продолжать", "Начатые просмотры появятся здесь"))
            else LazyColumn(contentPadding = PaddingValues(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(cont, key = { it.contentId }) { p -> Flat(Modifier.fillMaxWidth(), brush = C.EpGradient, onClick = { onOpen(p.contentId) }) {
                    Column(Modifier.padding(10.dp)) {
                        Text(p.title, color = C.Text, fontWeight = FontWeight.Bold)
                        Text(if (p.seasonNumber > 0) "S%02dE%02d".format(p.seasonNumber, p.episodeNumber) else "Фильм", color = C.Muted, fontSize = 12.sp)
                        if (p.durationMs > 0) LinearProgressIndicator(progress = { (p.positionMs.toFloat() / p.durationMs).coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(top = 4.dp), color = C.Accent, trackColor = C.Panel)
                    } } }
            }
        } else {
            val items by lists[tab]!!.collectAsState()
            if (items.isEmpty()) StateMessage(UiState.Empty("Пока пусто", "Добавляйте фильмы и сериалы из карточки"))
            else LazyVerticalGrid(GridCells.Fixed(3), contentPadding = PaddingValues(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(items, key = { it.id }) { PosterCard(it) { onOpen(it.id) } }
            }
        }
    }
}

@Composable
fun DownloadsScreen(vm: DownloadsVM) {
    val list by vm.items.collectAsState(); val ctx = LocalContext.current
    if (list.isEmpty()) { StateMessage(UiState.Empty("Загрузок нет", "Загрузка доступна только для прямых потоков, которые источник явно разрешает скачивать. Подключённые сейчас источники такие потоки не предоставляют.")); return }
    LazyColumn(contentPadding = PaddingValues(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(list, key = { it.id }) { d ->
            Flat(Modifier.fillMaxWidth()) { Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(d.title, color = C.Text, fontWeight = FontWeight.Bold)
                val size = if (d.bytesTotal > 0) Formatter.formatShortFileSize(ctx, d.bytesDone) + " / " + Formatter.formatShortFileSize(ctx, d.bytesTotal) else Formatter.formatShortFileSize(ctx, d.bytesDone)
                Text("${stateRu(d.state)} · $size" + (if (d.speedBps > 0) " · ${Formatter.formatShortFileSize(ctx, d.speedBps)}/с" else ""), color = C.Muted, fontSize = 12.sp)
                d.error?.let { Text(it, color = androidx.compose.ui.graphics.Color(0xFFFFB4A9), fontSize = 12.sp) }
                if (d.bytesTotal > 0) LinearProgressIndicator(progress = { (d.bytesDone.toFloat() / d.bytesTotal).coerceIn(0f, 1f) }, Modifier.fillMaxWidth(), color = C.Accent, trackColor = C.Panel)
                Row { when (d.state) {
                    "RUNNING", "QUEUED" -> TextButton({ vm.pause(d.id) }) { Text("Пауза", color = C.Link) }
                    "PAUSED", "FAILED" -> TextButton({ vm.resume(d.id) }) { Text("Продолжить", color = C.Link) }
                    else -> {}
                }
                    TextButton({ vm.remove(d.id) }) { Text("Удалить", color = androidx.compose.ui.graphics.Color(0xFFFF8A80)) } }
            } }
        }
    }
}
private fun stateRu(s: String) = mapOf("QUEUED" to "В очереди", "RUNNING" to "Загрузка", "PAUSED" to "Пауза", "COMPLETED" to "Готово", "FAILED" to "Ошибка")[s] ?: s

@Composable
fun SettingsScreen(vm: SettingsVM) {
    val s by vm.settings.collectAsState(); val sources by vm.sources.collectAsState()
    @Composable fun Sw(title: String, sub: String?, v: Boolean, f: (Boolean) -> Unit) = Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title, color = C.Text, fontSize = 15.sp); if (sub != null) Text(sub, color = C.Muted, fontSize = 12.sp) }
        Switch(v, f, Modifier.scale(0.75f), colors = SwitchDefaults.colors(checkedTrackColor = C.Accent))
    }
    LazyColumn(contentPadding = PaddingValues(12.dp)) {
        item {
            SectionHeader("Интерфейс")
            Text("Тема", color = C.Text, fontSize = 14.sp)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { items(pro.noodle.cinema.ui.theme.Themes.all) { t -> Chip(t.title, s.theme == t.id) { vm.update { it.copy(theme = t.id) } } } }
            Text("Масштаб интерфейса: ${s.uiScalePercent}%", color = C.Text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text("100% — базовый компактный размер. Меньше — мельче, больше — крупнее.", color = C.Muted, fontSize = 12.sp)
            Slider(s.uiScalePercent.toFloat(), { raw -> val v = when { raw >= 105f -> 110; raw >= 95f -> 100; raw >= 85f -> 90; else -> 80 }; if (v != s.uiScalePercent) vm.update { it.copy(uiScalePercent = v) } },
                valueRange = 80f..110f, steps = 2, modifier = Modifier.height(28.dp), colors = SliderDefaults.colors(thumbColor = C.Accent, activeTrackColor = C.Accent, inactiveTrackColor = C.Border))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { listOf("80%", "90%", "100%", "110%").forEach { Text(it, color = C.Muted, fontSize = 11.sp) } }
            Text("Похожие видео в карточке: ${s.relatedVideosColumns} колонк${if (s.relatedVideosColumns == 1) "а" else "и"}", color = C.Text, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { items(listOf(1, 2)) { n -> Chip("$n", s.relatedVideosColumns == n) { vm.update { it.copy(relatedVideosColumns = n) } } } }
            SectionHeader("Каталог")
            Sw("Автокатегоризация", "Определять категории по правилам, если источник их не указал", s.autoCategorize) { v -> vm.update { it.copy(autoCategorize = v) } }
            Sw("Фоновое обновление", "Периодическая синхронизация каталога", s.backgroundSync) { v -> vm.update { it.copy(backgroundSync = v) } }
            Sw("Только по Wi-Fi", "Фоновая синхронизация без мобильной сети", s.wifiOnlySync) { v -> vm.update { it.copy(wifiOnlySync = v) } }
            Text("Интервал обновления: ${s.syncIntervalHours} ч", color = C.Text, fontSize = 14.sp)
            Slider(s.syncIntervalHours.toFloat(), { v -> vm.update { it.copy(syncIntervalHours = v.toInt()) } }, valueRange = 1f..24f, modifier = Modifier.height(28.dp), colors = SliderDefaults.colors(thumbColor = C.Accent, activeTrackColor = C.Accent, inactiveTrackColor = C.Border))
            Sw("Загружать превью", "Постеры и баннеры (экономит трафик)", s.loadPreviews) { v -> vm.update { it.copy(loadPreviews = v) } }
            SectionHeader("Загрузки и воспроизведение")
            Sw("Загрузки только по Wi-Fi", null, s.wifiOnlyDownloads) { v -> vm.update { it.copy(wifiOnlyDownloads = v) } }
            Text("Параллельные загрузки: ${s.parallelDownloads}", color = C.Text, fontSize = 14.sp)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { items(listOf(1, 2, 3)) { n -> Chip("$n", s.parallelDownloads == n) { vm.update { it.copy(parallelDownloads = n) } } } }
            Sw("Следующая серия автоматически", null, s.autoNextEpisode) { v -> vm.update { it.copy(autoNextEpisode = v) } }
            Sw("Запоминать позицию воспроизведения", "Продолжать с места остановки",  s.resumePlayback) { v -> vm.update { it.copy(resumePlayback = v) } }
            Sw("Картинка в картинке", null, s.pictureInPicture) { v -> vm.update { it.copy(pictureInPicture = v) } }
            Text("Предпочитаемое качество", color = C.Text, fontSize = 14.sp)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { items(listOf("auto", "4K", "1080p", "720p", "480p")) { q -> Chip(if (q == "auto") "Авто" else q, s.preferredQuality == q) { vm.update { it.copy(preferredQuality = q) } } } }
            Text("Скорость по умолчанию: ${s.playbackSpeed}x", color = C.Text, fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { items(listOf(0.75f, 1f, 1.25f, 1.5f, 2f)) { v -> Chip("${v}x", s.playbackSpeed == v) { vm.update { it.copy(playbackSpeed = v) } } } }
            SectionHeader("Мониторинг источников")
            val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
            Sw("Фоновый мониторинг адаптеров", "Проверка структуры сайтов и работоспособности адаптеров, поиск новых видео. Уведомления — по источникам с колокольчиком на вкладке «Источники».", s.backgroundMonitoring) { v ->
                vm.update { it.copy(backgroundMonitoring = v) }
                if (v && android.os.Build.VERSION.SDK_INT >= 33) notifPerm.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
            if (s.backgroundMonitoring) {
                Text("Интервал проверки: ${s.monitoringIntervalHours} ч", color = C.Text, fontSize = 14.sp)
                Slider(s.monitoringIntervalHours.toFloat(), { v -> vm.update { it.copy(monitoringIntervalHours = ((v / 6f).toInt() * 6).coerceIn(6, 168)) } }, valueRange = 6f..168f, modifier = Modifier.height(28.dp), colors = SliderDefaults.colors(thumbColor = C.Accent, activeTrackColor = C.Accent, inactiveTrackColor = C.Border))
            }
            TextButton({ vm.maintenanceNow() }) { Text("Проверить источники сейчас", color = C.Link) }
            SectionHeader("Защита приложения")
            pro.noodle.cinema.security.AppLockSettingsCard(s) { mode, secret -> vm.setLock(mode, secret) }
            SectionHeader("Данные")
            Row { TextButton({ vm.clearHistory() }) { Text("Очистить историю", color = C.Link) }; TextButton({ vm.clearHttpCache() }) { Text("Очистить кэш", color = C.Link) } }
            vm.message?.let { Text(it, color = C.Accent, fontSize = 13.sp) }
            SectionHeader("О приложении")
            Text("Noodle Mobile Pro — Cinema Edition", color = C.Text, fontWeight = FontWeight.Bold)
            Text("Версия ${BuildConfig.VERSION_NAME} · ${BuildConfig.APPLICATION_ID}", color = C.Muted, fontSize = 13.sp)
            Sw("Диагностика", "Показывать состояние синхронизации источников", s.diagnostics) { v -> vm.update { it.copy(diagnostics = v) } }
            if (s.diagnostics) sources.forEach { Text("${it.adapterId}: записей ${it.itemCount}, ${if (it.lastSyncOk == true) "ок" else it.lastError ?: "не синхронизирован"}", color = C.Muted, fontSize = 12.sp) }
        }
    }
}
