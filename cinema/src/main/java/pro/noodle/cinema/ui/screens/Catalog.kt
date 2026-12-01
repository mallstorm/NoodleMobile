package pro.noodle.cinema.ui.screens

import androidx.compose.foundation.*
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
import pro.noodle.cinema.catalog.repository.CatalogFilter
import pro.noodle.cinema.catalog.repository.CatalogSort
import pro.noodle.cinema.catalog.taxonomy.CategoryRegistry
import pro.noodle.cinema.ui.CatalogVM
import pro.noodle.cinema.ui.common.*
import pro.noodle.cinema.ui.theme.C

private val sortTitles = mapOf(CatalogSort.POPULARITY to "Популярные", CatalogSort.ADDED to "Новые в каталоге", CatalogSort.YEAR to "По году",
    CatalogSort.RATING to "По рейтингу", CatalogSort.TITLE to "По названию", CatalogSort.UPDATED to "Обновлённые")

@Composable
fun CatalogScreen(vm: CatalogVM, initialCategory: String?, onOpen: (Long) -> Unit) {
    LaunchedEffect(initialCategory) {
        val wanted = when (initialCategory) { "premieres", "popular" -> CatalogFilter(collection = initialCategory); null -> null; else -> CatalogFilter(categoryId = initialCategory) }
        if (wanted != null) vm.applyFilter(wanted) else if (vm.items.isEmpty()) vm.reload()
    }
    val f = vm.filter; val facets = vm.facets
    val grid = rememberLazyGridState()
    val nearEnd by remember { derivedStateOf { val l = grid.layoutInfo; (l.visibleItemsInfo.lastOrNull()?.index ?: 0) >= l.totalItemsCount - 6 } }
    LaunchedEffect(nearEnd, vm.items.size) { if (nearEnd) vm.loadMore() }
    Column(Modifier.fillMaxSize()) {
        LazyRow(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(horizontal = 8.dp)) {
            item { Chip("Все", f.categoryId == null && f.collection == null) { vm.applyFilter(f.copy(categoryId = null, collection = null)) } }
            items(CategoryRegistry.GLOBAL, key = { it.id }) { c -> Chip(c.title, f.categoryId == c.id) { vm.applyFilter(f.copy(categoryId = c.id, collection = null)) } }
            facets?.let { fc ->
                if (fc.genres.isNotEmpty()) item { Menu("Жанр", f.genreId?.let { id -> fc.genres.firstOrNull { it.id == id }?.title }, fc.genres.map { it.id to it.title }) { vm.applyFilter(f.copy(genreId = it)) } }
                if (fc.years.isNotEmpty()) item { Menu("Год", f.year?.toString(), fc.years.map { it.toString() to it.toString() }) { vm.applyFilter(f.copy(year = it?.toInt())) } }
                if (fc.countries.isNotEmpty()) item { Menu("Страна", f.country, fc.countries.map { it to it }) { vm.applyFilter(f.copy(country = it)) } }
                if (fc.qualities.isNotEmpty()) item { Menu("Качество", f.quality, fc.qualities.map { it to it }) { vm.applyFilter(f.copy(quality = it)) } }
                if (fc.voiceovers.isNotEmpty()) item { Menu("Озвучка", f.voiceover, fc.voiceovers.map { it to it }) { vm.applyFilter(f.copy(voiceover = it)) } }
                if (fc.sources.size > 1) item { Menu("Источник", f.sourceId, fc.sources.map { it to it.substringAfterLast('.') }) { vm.applyFilter(f.copy(sourceId = it)) } }
                if (fc.hasRatings) item { Menu("Рейтинг", f.minRating?.let { "от ${it.toInt()}" }, listOf(5, 6, 7, 8).map { "$it.0" to "от $it" }) { vm.applyFilter(f.copy(minRating = it?.toDouble())) } }
            }
            item { Menu("Сортировка", sortTitles[f.sort], sortTitles.entries.map { it.key.name to it.value }, allowClear = false) { vm.applyFilter(f.copy(sort = CatalogSort.valueOf(it ?: "POPULARITY"))) } }
        }
        when (val s = vm.state) {
            is UiState.Content<*> -> LazyVerticalGrid(GridCells.Fixed(3), state = grid, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(vm.items, key = { it.id }) { PosterCard(it) { onOpen(it.id) } }
            }
            else -> StateMessage(s, onRetry = vm::reload)
        }
    }
}

@Composable
fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(selected, onClick, label = { Text(text, fontSize = 12.sp) }, colors = FilterChipDefaults.filterChipColors(
        containerColor = C.Panel, labelColor = C.Text, selectedContainerColor = C.Accent, selectedLabelColor = androidx.compose.ui.graphics.Color(0xFF1B1203)),
        border = FilterChipDefaults.filterChipBorder(true, selected, borderColor = C.Border, selectedBorderColor = C.Accent))
}

@Composable
private fun Menu(title: String, current: String?, options: List<Pair<String, String>>, allowClear: Boolean = true, onPick: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Chip(if (current != null) "$title: ${options.firstOrNull { it.first == current }?.second ?: current}" else title, current != null && allowClear) { open = true }
        DropdownMenu(open, { open = false }, containerColor = C.Panel) {
            if (allowClear && current != null) DropdownMenuItem(text = { Text("Сбросить", color = C.Accent) }, onClick = { onPick(null); open = false })
            options.forEach { (k, v) -> DropdownMenuItem(text = { Text(v, color = C.Text) }, onClick = { onPick(k); open = false }) }
        }
    }
}
