package pro.noodle.mobile.ui.backup

import android.app.Application
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import pro.noodle.mobile.core.backup.BackupService
import pro.noodle.mobile.core.backup.PreparedBackup

internal class BackupViewModel(app: Application) : AndroidViewModel(app) {
    private val service = BackupService(app)
    private var staged: PreparedBackup? = null
    var busy by mutableStateOf(false)
        private set
    var needsDestination by mutableStateOf(false)
        private set
    var importUri by mutableStateOf<Uri?>(null)
        private set
    var message by mutableStateOf("")
        private set

    fun prepare(password: CharArray) {
        if (busy) { password.fill('\u0000'); return }
        perform("Не удалось подготовить копию") {
            try {
                staged?.file?.delete()
                staged = service.prepare(password)
                needsDestination = true
                message = "Архив подготовлен. Выберите, куда его сохранить."
            } finally { password.fill('\u0000') }
        }
    }

    fun destinationLaunched() { needsDestination = false }

    fun save(uri: Uri?) {
        val backup = staged ?: return
        if (uri == null) {
            staged = null
            backup.file.delete()
            message = "Сохранение отменено. Копия не создана."
            return
        }
        perform("Ошибка записи") {
            try { message = service.save(uri, backup).message }
            finally { staged = null; backup.file.delete() }
        }
    }

    fun selectSource(uri: Uri?) {
        if (uri == null) return
        perform("Не удалось открыть копию") {
            if (service.isEncrypted(uri)) importUri = uri
            else message = service.restore(uri).message
        }
    }

    fun cancelImport() { importUri = null }

    fun restore(password: CharArray) {
        val uri = importUri
        if (uri == null || busy) { password.fill('\u0000'); return }
        importUri = null
        perform("Восстановление не завершено") {
            try {
                val result = service.restore(uri, password)
                message = result.message
                if (!result.ok && result.message.contains("Неверный пароль")) importUri = uri
            } finally { password.fill('\u0000') }
        }
    }

    private fun perform(label: String, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = ""
        viewModelScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val detail = if (e is IllegalArgumentException || e is IllegalStateException) e.message else null
                message = "$label: ${detail ?: "проверьте доступ к файлам и свободное место."}"
            } finally { busy = false }
        }
    }

    override fun onCleared() { staged?.file?.delete(); super.onCleared() }
}

@Composable
internal fun BackupFilePickers(vm: BackupViewModel): () -> Unit {
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream"), vm::save)
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), vm::selectSource)
    LaunchedEffect(vm.needsDestination) {
        if (vm.needsDestination) {
            vm.destinationLaunched()
            export.launch("NoodleMobile-${System.currentTimeMillis()}.noodlebackup")
        }
    }
    return { importPicker.launch(arrayOf("*/*")) }
}

@Composable
internal fun BackupCard(vm: BackupViewModel, pickSource: () -> Unit) {
    var askExport by remember { mutableStateOf(false) }
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Резервная копия", fontWeight = FontWeight.SemiBold)
            Text("Настройки, добавленные сайты, история, избранное и подключения Studio. Копия защищена паролем. Без пароля восстановить её нельзя.", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { askExport = true }, enabled = !vm.busy) { Text("Экспорт") }
                OutlinedButton(onClick = pickSource, enabled = !vm.busy) { Text("Импорт") }
            }
            if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (vm.message.isNotBlank()) Text(vm.message, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (askExport || vm.importUri != null) {
        val creating = askExport
        var password by remember(creating) { mutableStateOf("") }
        var confirm by remember(creating) { mutableStateOf("") }
        val dismiss = {
            password = ""; confirm = ""
            if (creating) askExport = false else vm.cancelImport()
        }
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(if (creating) "Пароль резервной копии" else "Открыть резервную копию") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (creating) "Придумайте пароль не короче 12 символов и сохраните его отдельно." else "Введите пароль этой копии. Восстановление объединит данные и заменит настройки из архива.")
                    if (!creating && vm.message.isNotBlank()) Text(vm.message, color = MaterialTheme.colorScheme.error)
                    OutlinedTextField(password, { if (it.length <= 256) password = it }, label = { Text("Пароль") },
                        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), singleLine = true)
                    if (creating) OutlinedTextField(confirm, { if (it.length <= 256) confirm = it }, label = { Text("Повторите пароль") },
                        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), singleLine = true)
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !vm.busy && if (creating) password.length >= 12 && password == confirm else password.isNotEmpty(),
                    onClick = {
                        val chars = password.toCharArray()
                        if (creating) { dismiss(); vm.prepare(chars) }
                        else { password = ""; confirm = ""; vm.restore(chars) }
                    },
                ) { Text(if (creating) "Подготовить" else "Восстановить") }
            },
            dismissButton = { TextButton(onClick = dismiss) { Text("Отмена") } },
        )
    }
}
