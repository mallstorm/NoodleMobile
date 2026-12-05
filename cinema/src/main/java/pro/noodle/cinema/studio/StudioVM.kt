package pro.noodle.cinema.studio

import pro.noodle.cinema.playback.WebPlaybackTarget
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pro.noodle.cinema.AppContainer

data class StudioUiState(
    val url: String = "", val task: String = "", val provider: StudioAiProvider = StudioAiProvider.LOCAL, val connected: Boolean = false, val account: String = "",
    val loginUrl: String = "", val loginCode: String = "", val models: List<StudioAiModel> = emptyList(), val model: String = "",
    val busy: Boolean = false, val authBusy: Boolean = false, val message: String = "", val error: String = "",
    val json: String = "", val testStatus: String = "", val testLines: List<String> = emptyList(), val notes: List<String> = emptyList(), val attempts: Int = 0, val preview: WebPlaybackTarget? = null,
)

class StudioVM(private val c: AppContainer) : ViewModel() {
    private val ai = StudioAiRouter(c.app)
    private val service = StudioService(c.http, ai, c.registry, c::online)
    var ui by mutableStateOf(StudioUiState())
        private set

    init { selectProviderState(ai.selectedProvider()) }

    private fun selectProviderState(p: StudioAiProvider) {
        val st = if (p == StudioAiProvider.LOCAL) null else ai.status(p)
        ui = ui.copy(provider = p, connected = st?.connected == true, account = st?.accountLabel.orEmpty(), model = if (p == StudioAiProvider.LOCAL) "" else ai.selectedModel(p), models = emptyList(), loginUrl = "", loginCode = "", error = "")
        if (st?.connected == true) refreshModels()
    }

    fun setUrl(v: String) { ui = ui.copy(url = v) }
    fun setTask(v: String) { ui = ui.copy(task = v) }
    fun setJson(v: String) { ui = ui.copy(json = v, preview = null, testStatus = "", testLines = emptyList()) }
    fun setProvider(p: StudioAiProvider) { ai.selectProvider(p); selectProviderState(p) }
    fun setModel(m: String) { ai.selectModel(ui.provider, m); ui = ui.copy(model = m) }
    fun disconnect() { ai.disconnect(ui.provider); selectProviderState(ui.provider) }

    fun login() = viewModelScope.launch {
        val p = ui.provider
        ui = ui.copy(authBusy = true, error = "", message = "")
        try {
            val l = ai.beginLogin(p)
            ui = ui.copy(loginUrl = l.verificationUrl, loginCode = l.userCode, message = "Откройте страницу входа и подтвердите код.")
            val st = ai.awaitLogin(l)
            ui = ui.copy(connected = st.connected, account = st.accountLabel, loginUrl = "", loginCode = "", message = if (st.connected) "Подключено" else "")
            if (st.connected) refreshModels()
        } catch (e: CancellationException) { throw e } catch (e: Exception) { ui = ui.copy(error = e.message ?: "Ошибка входа") }
        ui = ui.copy(authBusy = false)
    }

    fun refreshModels() = viewModelScope.launch {
        val p = ui.provider; if (p == StudioAiProvider.LOCAL) return@launch
        ui = ui.copy(authBusy = true, error = "")
        try {
            val list = ai.modelCatalog(p)
            val cur = ui.model.ifBlank { list.firstOrNull { it.isFree }?.id ?: list.firstOrNull()?.id.orEmpty() }
            if (cur.isNotBlank()) ai.selectModel(p, cur)
            ui = ui.copy(models = list, model = cur)
        } catch (e: CancellationException) { throw e } catch (e: Exception) { ui = ui.copy(error = e.message ?: "Не удалось получить список моделей") }
        ui = ui.copy(authBusy = false)
    }

    fun generate() = viewModelScope.launch {
        ui = ui.copy(busy = true, error = "", message = "", testStatus = "", testLines = emptyList(), notes = emptyList(), attempts = 0, preview = null)
        try {
            val useAi = ui.provider != StudioAiProvider.LOCAL && ui.connected && ui.model.isNotBlank()
            val r = service.generate(ui.url, ui.task, null, if (useAi) ui.provider else StudioAiProvider.LOCAL, ui.model) { m -> ui = ui.copy(message = m) }
            ui = ui.copy(json = r.json, testStatus = r.test?.status.orEmpty(), testLines = r.test?.lines.orEmpty(), notes = r.notes, attempts = r.attempts, preview = r.test?.preview,
                message = when {
                    r.test?.status == "healthy" && r.attempts == 0 -> "Готово: локальный анализ справился, тест пройден. Проверьте JSON и сохраните."
                    r.test?.status == "healthy" -> "Готово: адаптер доработан моделью (${r.model ?: ui.model}), тест пройден."
                    useAi -> "Локально и с моделью полностью не получилось — проверьте результат и тест."
                    ui.provider != StudioAiProvider.LOCAL -> "Локально тест не пройден. Подключите модель (войти и выбрать), и Studio доработает адаптер сама."
                    else -> "Черновик создан, но тест не полностью пройден — проверьте результат."
                })
        } catch (e: CancellationException) { throw e } catch (e: Exception) { ui = ui.copy(error = e.message ?: e.javaClass.simpleName, message = "") }
        ui = ui.copy(busy = false)
    }

    fun retest() = viewModelScope.launch {
        ui = ui.copy(busy = true, error = "", message = "Live-тест…")
        val t = service.test(ui.json)
        ui = ui.copy(busy = false, testStatus = t.status, testLines = t.lines, preview = t.preview, message = "")
    }

    fun save(done: () -> Unit) = viewModelScope.launch {
        ui = ui.copy(busy = true, error = "")
        try { val m = service.save(ui.json); ui = ui.copy(message = "Адаптер «${m.name}» сохранён выключенным."); done() }
        catch (e: CancellationException) { throw e } catch (e: Exception) { ui = ui.copy(error = e.message ?: "Не удалось сохранить") }
        ui = ui.copy(busy = false)
    }
}
