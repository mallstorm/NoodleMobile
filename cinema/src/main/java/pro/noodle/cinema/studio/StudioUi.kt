package pro.noodle.cinema.studio

import pro.noodle.cinema.ui.common.CI

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import pro.noodle.cinema.ui.theme.C

@Composable
fun StudioScreen(vm: StudioVM, onClose: () -> Unit, onSaved: () -> Unit) {
    val s = vm.ui; val ctx = LocalContext.current
    var modelMenu by remember { mutableStateOf(false) }
    val tf = OutlinedTextFieldDefaults.colors(focusedTextColor = C.Text, unfocusedTextColor = C.Text, focusedBorderColor = C.Accent, unfocusedBorderColor = C.Border, focusedLabelColor = C.Accent, unfocusedLabelColor = C.Muted, cursorColor = C.Accent)
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Cinema Studio", color = C.Heading, fontWeight = FontWeight.Bold, fontSize = 22.sp, modifier = Modifier.weight(1f))
            TextButton(onClose) { Text("Закрыть", color = C.Link) }
        }
        Text("URL + задание → анализ сайта с учётом robots.txt → SNP v1 → проверка → AI-доводка → ручной запуск плеера. Установка — только после вашего подтверждения, адаптер сохраняется выключенным.", color = C.Muted, fontSize = 12.sp)
        OutlinedTextField(s.url, vm::setUrl, Modifier.fillMaxWidth(), label = { Text("HTTPS URL каталога или главной") }, singleLine = true, colors = tf)
        OutlinedTextField(s.task, vm::setTask, Modifier.fillMaxWidth(), label = { Text("Что должен делать адаптер") },
            placeholder = { Text("Каталог, поиск, сезоны, серии и официальный плеер") }, minLines = 3, maxLines = 6, colors = tf)
        Text("Нейросеть для доводки", color = C.Text, fontWeight = FontWeight.SemiBold)
        Text("Сначала адаптер строится локально и проверяется. Выбранная модель сверяет черновик с сайтом и уточняет правила каталога, серий и плеера. «Без AI» — только локально.", color = C.Muted, fontSize = 11.sp)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(StudioAiProvider.entries.toList()) { p -> FilterChip(s.provider == p, { vm.setProvider(p) }, label = { Text(p.title) }) }
        }
        if (s.provider != StudioAiProvider.LOCAL) {
            ElevatedCard(Modifier.fillMaxWidth(), colors = CardDefaults.elevatedCardColors(containerColor = C.Panel)) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (s.connected) Icons.Outlined.CheckCircle else CI.CloudOff, null, tint = C.Accent)
                        Spacer(Modifier.width(7.dp))
                        Column(Modifier.weight(1f)) {
                            Text(if (s.connected) "${s.provider.title} подключён" else "${s.provider.title} не подключён", color = C.Text, fontWeight = FontWeight.SemiBold)
                            if (s.account.isNotBlank()) Text(s.account, color = C.Muted, fontSize = 12.sp)
                        }
                        if (s.connected) TextButton(vm::disconnect, enabled = !s.authBusy) { Text("Выйти", color = C.Link) }
                        else Button(vm::login, enabled = !s.authBusy, colors = ButtonDefaults.buttonColors(containerColor = C.Accent)) { Icon(CI.Login, null); Spacer(Modifier.width(5.dp)); Text("Войти") }
                    }
                    if (s.loginUrl.isNotBlank()) {
                        if (s.loginCode.isNotBlank()) Text("Код: ${s.loginCode}", color = C.Text, fontWeight = FontWeight.SemiBold)
                        OutlinedButton({ runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(s.loginUrl))) } }) { Icon(CI.OpenInBrowser, null); Spacer(Modifier.width(5.dp)); Text("Открыть страницу входа") }
                    }
                    if (s.connected) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Модель", Modifier.weight(1f), color = C.Text)
                            TextButton(vm::refreshModels, enabled = !s.authBusy) { Icon(Icons.Outlined.Refresh, null); Spacer(Modifier.width(4.dp)); Text("Обновить") }
                        }
                        if (s.models.isNotEmpty()) Text("Всего ${s.models.size} • Free ${s.models.count { it.isFree }}" + s.models.count { it.isAuto }.let { if (it > 0) " • Auto $it" else "" }, color = C.Muted, fontSize = 11.sp)
                        OutlinedButton({ modelMenu = true }, Modifier.fillMaxWidth(), enabled = s.models.isNotEmpty() && !s.authBusy) {
                            Text(s.model.ifBlank { if (s.authBusy) "Загрузка моделей…" else "Модель не выбрана" }, maxLines = 1)
                        }
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(vm::generate, enabled = !s.busy && !s.authBusy && s.url.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = C.Accent)) { Icon(CI.Science, null); Spacer(Modifier.width(5.dp)); Text("Создать адаптер") }
        }
        if (s.busy || s.authBusy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.Accent, trackColor = C.Panel)
        if (s.message.isNotBlank()) Text(s.message, color = C.Accent, fontSize = 13.sp)
        if (s.error.isNotBlank()) Text(s.error, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
        if (s.testStatus.isNotBlank()) {
            ElevatedCard(Modifier.fillMaxWidth(), colors = CardDefaults.elevatedCardColors(containerColor = C.Panel)) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("Live-тест: ${s.testStatus}", fontWeight = FontWeight.SemiBold, color = if (s.testStatus == "healthy") C.Accent else MaterialTheme.colorScheme.error)
                    if (s.attempts > 0) Text("AI-попыток: ${s.attempts}", color = C.Muted, fontSize = 11.sp)
                    s.preview?.let { target ->
                        OutlinedButton({ pro.noodle.cinema.player.EmbeddedPlayerActivity.open(ctx, target) }, enabled = !s.busy) {
                            Text("Проверить плеер вручную")
                        }
                    }
                    s.testLines.forEach { Text(it, color = C.Text, fontSize = 12.sp) }
                    s.notes.forEach { Text("• $it", color = C.Muted, fontSize = 12.sp) }
                }
            }
        }
        if (s.json.isNotBlank()) {
            Text("SNP v1 — можно проверить и отредактировать до установки", color = C.Text, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(s.json, vm::setJson, Modifier.fillMaxWidth().height(300.dp), textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp), label = { Text("adapter.json") }, colors = tf)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(vm::retest, enabled = !s.busy) { Text("Live-тест") }
                Button({ vm.save(onSaved) }, enabled = !s.busy, colors = ButtonDefaults.buttonColors(containerColor = C.Accent)) { Text("Сохранить адаптер") }
            }
            Text("Новый адаптер сохраняется выключенным; включите его на вкладке «Источники». AI не может установить или включить источник сам.", color = C.Muted, fontSize = 11.sp)
        }
        Spacer(Modifier.height(24.dp))
    }
    if (modelMenu) StudioModelPickerDialog(s.provider, s.models, s.model, { modelMenu = false }) { vm.setModel(it); modelMenu = false }
}

private enum class StudioModelFilter {
    ALL,
    FREE,
    AUTO,
    PAID,
}

@Composable
private fun StudioModelPickerDialog(
    provider: StudioAiProvider,
    models: List<StudioAiModel>,
    selected: String,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    var query by remember(provider) { mutableStateOf("") }
    var filter by remember(provider) {
        mutableStateOf(if (provider == StudioAiProvider.KILO) StudioModelFilter.FREE else StudioModelFilter.ALL)
    }
    val filtered = remember(models, query, filter) {
        val needle = query.trim().lowercase()
        models.filter { model ->
            val matchesFilter = when (filter) {
                StudioModelFilter.ALL -> true
                StudioModelFilter.FREE -> model.isFree
                StudioModelFilter.AUTO -> model.isAuto
                StudioModelFilter.PAID -> !model.isFree
            }
            val matchesQuery = needle.isBlank() ||
                model.id.lowercase().contains(needle) ||
                model.name.lowercase().contains(needle) ||
                model.provider.lowercase().contains(needle)
            matchesFilter && matchesQuery
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
        title = { Text("Выбор модели") },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 620.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Поиск модели") },
                    placeholder = { Text("openrouter, deepseek, gemini…") },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    FilterChip(
                        selected = filter == StudioModelFilter.ALL,
                        onClick = { filter = StudioModelFilter.ALL },
                        label = { Text("Все") },
                    )
                    FilterChip(
                        selected = filter == StudioModelFilter.FREE,
                        onClick = { filter = StudioModelFilter.FREE },
                        label = { Text("Free") },
                    )
                    if (models.any { it.isAuto }) {
                        FilterChip(
                            selected = filter == StudioModelFilter.AUTO,
                            onClick = { filter = StudioModelFilter.AUTO },
                            label = { Text("Auto") },
                        )
                    }
                    FilterChip(
                        selected = filter == StudioModelFilter.PAID,
                        onClick = { filter = StudioModelFilter.PAID },
                        label = { Text("Платные") },
                    )
                }
                Text(
                    "Показано ${filtered.size} из ${models.size}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 430.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (filtered.isEmpty()) {
                        item { Text("По этому фильтру моделей нет.", style = MaterialTheme.typography.bodySmall) }
                    }
                    items(filtered, key = { it.id }) { model ->
                        TextButton(
                            onClick = { onSelect(model.id) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f), horizontalAlignment = Alignment.Start) {
                                    Text(
                                        model.name.ifBlank { model.id },
                                        fontWeight = if (model.id == selected) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 2,
                                    )
                                    if (model.name.isNotBlank() && model.name != model.id) {
                                        Text(
                                            model.id,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                        )
                                    }
                                }
                                if (model.isAuto) {
                                    Text(
                                        "AUTO",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.tertiary,
                                        modifier = Modifier.padding(horizontal = 4.dp),
                                    )
                                }
                                if (model.isFree) {
                                    Text(
                                        "FREE",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
    )
}
