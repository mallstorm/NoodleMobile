package pro.noodle.cinema.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import pro.noodle.cinema.R
import pro.noodle.cinema.core.*

private val Orange = Color(0xFFFF9B20)
private val posters = listOf(R.drawable.mock_prem_0, R.drawable.mock_prem_1, R.drawable.mock_prem_2, R.drawable.mock_prem_3,
    R.drawable.mock_prem_4, R.drawable.mock_pop_0, R.drawable.mock_pop_1, R.drawable.mock_pop_2, R.drawable.mock_pop_3, R.drawable.mock_pop_4, R.drawable.mock_eps_0, R.drawable.mock_eps_1, R.drawable.mock_eps_2)
private val navNames = listOf("Главная", "Каталог", "Источники", "Загрузки", "Библиотека", "Настройки")
private val navIcons = listOf(Icons.Outlined.Home, Icons.Outlined.GridView, Icons.Outlined.Layers,
    Icons.Outlined.Download, Icons.Outlined.Folder, Icons.Outlined.Settings)
private val catIcons = listOf(Icons.Outlined.Movie, Icons.Outlined.Tv, Icons.Outlined.Theaters, Icons.Outlined.AutoAwesome,
    Icons.Outlined.TheaterComedy, Icons.Outlined.Videocam, Icons.Outlined.LiveTv, Icons.Outlined.GridView)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CinemaApp(vm: CinemaViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableIntStateOf(0) }
    var search by rememberSaveable { mutableStateOf(false) }
    var text by rememberSaveable { mutableStateOf("") }
    var categoryName by rememberSaveable { mutableStateOf("") }
    var year by rememberSaveable { mutableStateOf("") }
    var genre by rememberSaveable { mutableStateOf("") }
    var collection by rememberSaveable { mutableStateOf("") }
    var calendar by rememberSaveable { mutableStateOf(false) }
    val category = Category.entries.find { it.name == categoryName }
    val context = LocalContext.current
    fun catalog(c: Category? = null, section: String = "") {
        categoryName = c?.name.orEmpty(); collection = section; year = ""; genre = ""; page = 1; search = false
    }
    BackHandler(state.details != null || page != 0 || search || calendar) {
        if (state.details != null) vm.close() else { page = 0; search = false; calendar = false }
    }
    LaunchedEffect(search, text, state.demo) {
        if (!state.demo) { if (search) kotlinx.coroutines.delay(450); vm.refresh(CatalogQuery(text = if (search) text else "")) }
    }
    MaterialTheme(colorScheme = darkColorScheme(primary = Orange, secondary = Color(0xFFB6A7EF),
        background = Color(0xFF0D141E), surface = Color(0xFF121C28), surfaceVariant = Color(0xFF202B39), onPrimary = Color(0xFF15171B))) {
        Scaffold(topBar = {
            TopAppBar(title = { Image(painterResource(R.drawable.mock_logo_0), "Noodle Mobile Pro",
                Modifier.widthIn(max = 260.dp).height(42.dp), contentScale = ContentScale.Fit) }, actions = {
                IconButton(onClick = { search = !search; text = ""; if (!search) vm.refresh() }) { Icon(Icons.Outlined.Search, "Поиск") }
                var menu by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "Меню") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text("Обновить каталог") }, onClick = { vm.refresh(); menu = false })
                        DropdownMenuItem(text = { Text("Календарь релизов") }, onClick = { calendar = true; menu = false })
                    }
                }
            })
        }, bottomBar = {
            Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).navigationBarsPadding()) {
                navNames.forEachIndexed { i, name ->
                    Column(Modifier.weight(1f).clickable { page = i; search = false; calendar = false }
                        .padding(vertical = 10.dp).heightIn(min = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(navIcons[i], name, tint = if (page == i && !search) Orange else Color(0xFFCDD7E5))
                        Text(name, fontSize = 9.sp, maxLines = 1, color = if (page == i && !search) Orange else Color(0xFFCDD7E5))
                        if (page == i && !search) Box(Modifier.padding(top = 5.dp).width(35.dp).height(2.dp).background(Orange))
                    }
                }
            }
        }) { padding ->
            Column(Modifier.padding(padding).fillMaxSize().padding(horizontal = 8.dp)) {
                if (state.demo) Text("Демо по макету · живые источники в настройках", fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.secondary, modifier = Modifier.padding(vertical = 4.dp))
                if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (state.message.isNotEmpty()) Text(state.message, color = Orange, fontSize = 12.sp)
                when {
                    calendar -> { Section("Календарь релизов"); Text("${if (state.demo) "Демонстрационные серии" else "Нет подтверждённых дат релиза"}"); if (state.demo) DemoEpisodes(vm::open) }
                    search || page == 1 -> {
                        Section(if (search) "Поиск" else collection.ifBlank { "Каталог" })
                        if (search) OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), singleLine = true,
                            placeholder = { Text("Название фильма или сериала") })
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            item { FilterChip(category == null, { categoryName = "" }, label = { Text("Все категории") }) }
                            items(Category.entries) { c -> FilterChip(category == c, { categoryName = c.name }, label = { Text(c.title) }) }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Choice(year, listOf("") + state.titles.mapNotNull { it.year?.toString() }.distinct().sortedDescending(), "Все годы", { year = it }, Modifier.weight(1f))
                            Choice(genre, listOf("") + state.titles.flatMap { it.genres }.distinct().sorted(), "Все жанры", { genre = it }, Modifier.weight(1f))
                        }
                        val query = CatalogQuery(if (search) text else "", category, year.toIntOrNull(), genre.ifBlank { null })
                        val titles = state.titles.filter(query::accepts).filter {
                            if (!state.demo || collection.isEmpty()) true else if (collection == "Премьеры") (it.year ?: 0) == 2026 else it.id.value.toIntOrNull() in 5..9
                        }
                        if (titles.isEmpty()) Empty(if (state.loading) "Загружаем каталог…" else "Материалов по выбранным фильтрам нет")
                        else LazyVerticalGrid(GridCells.Adaptive(100.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(titles, key = { it.id.key }) { Poster(it, Modifier.fillMaxWidth(), vm::open) }
                        }
                    }
                    page == 0 -> LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 12.dp)) {
                        item { if (state.demo) Hero { vm.open(CinemaTitle(TitleId("demo", "hero"), "Горизонты Земли", "", Category.DOCUMENTARY, description = "Демонстрационный сериал · 1 сезон · 8 серий")) } else { Section("Cinema Core"); Text("Каталог включённых источников", color = MaterialTheme.colorScheme.secondary) } }
                        item { CategoryButtons { catalog(it) } }
                        if (state.demo) {
                            item { Section("Премьеры", "Все премьеры") { catalog(section = "Премьеры") }; Rail(state.titles.take(5), vm::open) }
                            item { Section("Новые серии", "Календарь релизов") { calendar = true }; DemoEpisodes(vm::open) }
                            item { Section("Популярное", "Все популярные") { catalog(section = "Популярное") }; Rail(state.titles.drop(5).take(5), vm::open) }
                        } else {
                            item { Section("Каталог", "Все материалы") { catalog() }; Rail(state.titles, vm::open) }
                            items(state.sourceStatus.toList()) { (id, status) -> Text("${if (id == "kinobox") "Kinobox" else "SeasonVar"}: $status", fontSize = 12.sp) }
                            if (!state.loading && state.titles.isEmpty()) item { Empty("Не удалось получить каталог. Проверьте источники и повторите обновление.") }
                        }
                    }
                    page == 2 -> LazyColumn {
                        item { Section("Источники и адаптеры"); Text("Автообнаружение карточек и формы поиска по странице сайта.", fontSize = 12.sp) }
                        items(listOf(KinoboxAdapter.SOURCE, SeasonVarAdapter.SOURCE)) { source ->
                            Card(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                                Column(Modifier.padding(12.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) { Text(source.name, fontWeight = FontWeight.Bold); Text(source.origin, fontSize = 12.sp) }
                                        Switch(source.id in state.enabled, { vm.enabled(source.id, it) })
                                    }
                                    Text(if (state.demo) "Демо-режим · сеть не используется" else state.sourceStatus[source.id] ?: "Отключён", fontSize = 12.sp)
                                }
                            }
                        }
                        item { Button(onClick = { vm.demo(false) }, enabled = !state.loading) { Text("Обнаружить адаптеры и обновить") } }
                    }
                    page == 3 -> { Section("Загрузки"); Empty("Офлайн-загрузка будет доступна после подключения resolver потоков. Заданий пока нет.") }
                    page == 4 -> {
                        Section("Библиотека")
                        if (state.saved.isEmpty()) Empty("Пока пусто. Добавьте фильм из карточки.")
                        else LazyVerticalGrid(GridCells.Adaptive(100.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(state.saved, key = { it.id.key }) { Poster(it, Modifier.fillMaxWidth(), vm::open) }
                        }
                    }
                    else -> {
                        Section("Настройки")
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Демонстрационный каталог", Modifier.weight(1f)); Switch(state.demo, vm::demo)
                        }
                        Text("Noodle Cinema · Cinema Core 0.1\nДемо использует изображения утверждённого макета. В живом режиме ошибки источников показываются без подмены данных.", fontSize = 13.sp)
                    }
                }
            }
        }
        state.details?.let { detail ->
            var episode by remember(detail.title.id) { mutableStateOf<String?>(null) }
            AlertDialog(onDismissRequest = vm::close, title = { Text(detail.title.name) }, text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Text(listOfNotNull(detail.title.category?.title, detail.title.year?.toString()).joinToString(" · ")) }
                    item { Text(detail.title.description.ifBlank { if (state.demo) "Демонстрационная карточка" else "Описание не предоставлено источником" }) }
                    items(detail.seasons) { season ->
                        Text(season.name, fontWeight = FontWeight.Bold)
                        season.episodes.forEach { ep ->
                            FilterChip(episode == ep.id, { episode = ep.id }, label = { Text(ep.name) })
                        }
                    }
                    if (detail.translations.isNotEmpty()) item { Text("Озвучки на сайте: " + detail.translations.joinToString { it.name }) }
                    if (state.message.isNotEmpty()) item { Text(state.message, color = Orange) }
                }
            }, confirmButton = {
                Button(onClick = { vm.play(episode) { target ->
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(target.url), target.mimeType ?: "video/*")) }
                        .onFailure { vm.message("Не найден Android-плеер для этого потока") }
                } }) { Text("Смотреть") }
            }, dismissButton = {
                TextButton(onClick = { vm.save(detail.title) }) { Text(if (state.saved.any { it.id == detail.title.id }) "Убрать из библиотеки" else "В библиотеку") }
            })
        }
    }
}
@Composable private fun Choice(value: String, options: List<String>, placeholder: String, change: (String) -> Unit, modifier: Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedButton({ open = true }, Modifier.fillMaxWidth()) { Text(value.ifBlank { placeholder }, maxLines = 1) }
        DropdownMenu(open, { open = false }) { options.forEach { item ->
            DropdownMenuItem(text = { Text(item.ifBlank { placeholder }) }, onClick = { change(item); open = false })
        } }
    }
}
@Composable private fun Section(title: String, action: String = "", click: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(4.dp).height(16.dp).background(Orange, RoundedCornerShape(3.dp)))
        Text(title, Modifier.padding(start = 8.dp).weight(1f), fontSize = 18.sp, fontWeight = FontWeight.Bold)
        if (action.isNotEmpty()) TextButton(click, contentPadding = PaddingValues(0.dp)) { Text("$action ›", fontSize = 11.sp, color = MaterialTheme.colorScheme.secondary) }
    }
}
@Composable private fun CategoryButtons(click: (Category?) -> Unit) {
    val categories = Category.entries.map { it as Category? } + listOf(null)
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        categories.chunked(4).forEachIndexed { row, entries -> Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            entries.forEachIndexed { i, category ->
                Surface(onClick = { click(category) }, shape = RoundedCornerShape(5.dp), color = Color(0xFF253140), modifier = Modifier.weight(1f)) {
                    Column(Modifier.heightIn(min = 63.dp).padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Icon(catIcons[row * 4 + i], null, tint = if (category == null) Orange else Color(0xFFD9E5F4))
                        Text(category?.title ?: "Все жанры", fontSize = 9.sp, maxLines = 1)
                    }
                }
            }
        } }
    }
}
@Composable private fun Hero(open: () -> Unit) {
    var index by rememberSaveable { mutableIntStateOf(0) }
    Box {
        Image(painterResource(if (index == 0) R.drawable.mock_hero_0 else posters[index - 1]), if (index == 0) "Анонс: Горизонты Земли" else demoTitles[index - 1].name,
            Modifier.fillMaxWidth().aspectRatio(2.85f).clickable(onClick = open), contentScale = ContentScale.Crop)
        Row(Modifier.matchParentSize(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            IconButton({ index = (index + 3) % 4 }) { Icon(Icons.Outlined.ChevronLeft, "Предыдущий анонс") }
            IconButton({ index = (index + 1) % 4 }) { Icon(Icons.Outlined.ChevronRight, "Следующий анонс") }
        }
    }
}
@Composable private fun Poster(title: CinemaTitle, modifier: Modifier, open: (CinemaTitle) -> Unit) {
    Column(modifier.clickable { open(title) }) {
        val resource = if (title.id.source == "demo") title.id.value.toIntOrNull()?.let { posters.getOrNull(it) } else null
        if (resource != null) Image(painterResource(resource), title.name, Modifier.fillMaxWidth().aspectRatio(0.66f), contentScale = ContentScale.Crop)
        else Box(Modifier.fillMaxWidth().aspectRatio(0.66f).background(Color(0xFF253140)), contentAlignment = Alignment.Center) { Icon(Icons.Outlined.Movie, title.name) }
        Text(title.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 11.sp)
    }
}
@Composable private fun Rail(titles: List<CinemaTitle>, open: (CinemaTitle) -> Unit) {
    BoxWithConstraints {
        val width = ((maxWidth - 20.dp) / 5).coerceAtLeast(65.dp)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) { items(titles, key = { it.id.key }) { Poster(it, Modifier.width(width), open) } }
    }
}
@Composable private fun DemoEpisodes(open: (CinemaTitle) -> Unit) {
    val images = listOf(R.drawable.mock_eps_0, R.drawable.mock_eps_1, R.drawable.mock_eps_2)
    listOf("Основание", "Ведьмак", "Последние из нас").forEachIndexed { i, title ->
        Row(Modifier.fillMaxWidth().clickable { open(demoEpisodeTitles[i]) }.padding(vertical = 2.dp).background(Color(0xFF202B39), RoundedCornerShape(6.dp)), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(images[i]), title, Modifier.width(75.dp).height(48.dp), contentScale = ContentScale.Crop)
            Column(Modifier.weight(1f).padding(start = 7.dp)) {
                Text(title, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text(listOf("S03E07 · Эпизод 7", "S04E02 · Серия 2", "S02E05 · Серия 5")[i], fontSize = 10.sp)
            }
            Text(listOf("Дубляж", "LostFilm", "Amedia")[i], fontSize = 9.sp, modifier = Modifier.padding(6.dp))
            Icon(Icons.Outlined.PlayCircle, null, Modifier.padding(end = 5.dp).size(20.dp))
        }
    }
}
@Composable private fun Empty(text: String) { Text(text, Modifier.padding(vertical = 20.dp), color = Color(0xFF9DAEC2), fontSize = 13.sp) }
