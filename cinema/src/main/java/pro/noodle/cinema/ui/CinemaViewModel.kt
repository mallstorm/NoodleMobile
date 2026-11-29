package pro.noodle.cinema.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import pro.noodle.cinema.core.*

data class CinemaState(
    val demo: Boolean = true, val loading: Boolean = false,
    val titles: List<CinemaTitle> = emptyList(), val saved: List<CinemaTitle> = emptyList(),
    val enabled: Set<String> = setOf("kinobox", "seasonvar"),
    val sourceStatus: Map<String, String> = emptyMap(), val message: String = "",
    val details: TitleDetails? = null,
)
class CinemaViewModel(app: Application) : AndroidViewModel(app) {
    private val preferences = app.getSharedPreferences("cinema-core", 0)
    private val adapters = listOf(KinoboxAdapter(), SeasonVarAdapter())
    private val mutable = MutableStateFlow(CinemaState(
        demo = preferences.getBoolean("demo", true), saved = readLibrary(),
        enabled = preferences.getStringSet("enabled", setOf("kinobox", "seasonvar"))!!.toSet(),
    ))
    val state = mutable.asStateFlow()
    private var request: kotlinx.coroutines.Job? = null
    private var detailRequest: kotlinx.coroutines.Job? = null
    init { refresh() }
    fun demo(value: Boolean) {
        preferences.edit().putBoolean("demo", value).apply()
        mutable.update { it.copy(demo = value, details = null) }; refresh()
    }
    fun enabled(id: String, value: Boolean) {
        mutable.update { it.copy(enabled = if (value) it.enabled + id else it.enabled - id) }
        preferences.edit().putStringSet("enabled", mutable.value.enabled).apply()
        refresh()
    }
    fun refresh(query: CatalogQuery = CatalogQuery()) {
        request?.cancel(); detailRequest?.cancel()
        request = viewModelScope.launch {
            val snapshot = mutable.value
            if (snapshot.demo) {
                mutable.update { it.copy(titles = (demoTitles + demoEpisodeTitles).filter(query::accepts), loading = false, message = "", details = null) }; return@launch
            }
            mutable.update { it.copy(loading = true, message = "", titles = emptyList(), details = null) }
            val results = coroutineScope {
                adapters.filter { it.source.id in snapshot.enabled }.map { adapter -> async {
                    val discovery = adapter.discover()
                    val result: CinemaResult<List<CinemaTitle>> = when (discovery) {
                        is CinemaResult.Success -> adapter.catalog(query)
                        is CinemaResult.Failure -> discovery
                    }
                    adapter.source.id to result
                } }.awaitAll()
            }
            val titles = results.flatMap { (_, r) ->
                (r as? CinemaResult.Success)?.value.orEmpty()
            }
            mutable.update { it.copy(loading = false, titles = titles, sourceStatus = results.associate { (id, result) ->
                id to when (result) {
                    is CinemaResult.Failure -> result.message
                    is CinemaResult.Success -> "Подключён · ${result.value.size} карточек"
                }
            }, message = if (snapshot.enabled.isEmpty()) "Включите источник в разделе «Источники»" else "") }
        }
    }
    fun open(title: CinemaTitle) {
        detailRequest?.cancel()
        mutable.update { it.copy(details = TitleDetails(title), message = "") }
        if (title.id.source == "demo") {
            val index = title.id.value.toIntOrNull()?.minus(10)
            if (index != null && index in 0..2) {
                val number = listOf(7, 2, 5)[index]
                mutable.update { it.copy(details = TitleDetails(title,
                    listOf(Season("demo-season-$index", "Сезон ${listOf(3, 4, 2)[index]}", listOf(3, 4, 2)[index],
                        listOf(Episode("demo-episode-$index", "Серия $number", number, "")))),
                    listOf(Translation("demo-translation-$index", listOf("Дубляж", "LostFilm", "Amedia")[index])))) }
            }
            return
        }
        detailRequest = viewModelScope.launch {
            val result = adapters.firstOrNull { it.source.id == title.id.source }?.details(title.id)
            if (mutable.value.details?.title?.id != title.id) return@launch
            mutable.update { when (result) {
                is CinemaResult.Success -> it.copy(details = result.value)
                is CinemaResult.Failure -> it.copy(message = result.message)
                else -> it
            } }
        }
    }
    fun message(value: String) { mutable.update { it.copy(message = value) } }
    fun close() { detailRequest?.cancel(); mutable.update { it.copy(details = null, message = "") } }
    fun save(title: CinemaTitle) {
        mutable.update { it.copy(saved = if (it.saved.any { s -> s.id == title.id }) it.saved.filterNot { s -> s.id == title.id } else it.saved + title) }
        preferences.edit().putString("library", JSONArray().apply {
            mutable.value.saved.forEach { title -> put(JSONObject().apply {
                put("source", title.id.source); put("id", title.id.value); put("name", title.name)
                put("url", title.pageUrl); put("category", title.category?.name); put("year", title.year)
            }) }
        }.toString()).apply()
    }
    private fun readLibrary(): List<CinemaTitle> = runCatching {
        val array = JSONArray(preferences.getString("library", "[]"))
        (0 until array.length()).map { index -> array.getJSONObject(index).let {
            CinemaTitle(TitleId(it.getString("source"), it.getString("id")), it.getString("name"), it.getString("url"),
                Category.entries.find { c -> c.name == it.optString("category") }, it.optInt("year").takeIf { y -> y > 0 })
        } }
    }.getOrDefault(emptyList())
    fun play(episodeId: String?, onTarget: (PlaybackTarget) -> Unit) {
        val title = mutable.value.details?.title ?: return
        if (title.id.source == "demo") {
            mutable.update { it.copy(message = "Демонстрационная карточка: видеопоток не подключён") }; return
        }
        detailRequest?.cancel()
        detailRequest = viewModelScope.launch {
            when (val result = adapters.first { it.source.id == title.id.source }.resolve(PlaybackRequest(title.id, episodeId))) {
                is CinemaResult.Success -> result.value.firstOrNull()?.let(onTarget)
                is CinemaResult.Failure -> mutable.update { it.copy(message = result.message) }
            }
        }
    }
}
val demoTitles = listOf("Орбита 2357", "Тень Альфы", "Замки Европы", "Топ авто 2026", "Северный рубеж",
    "Интерстеллар", "Дюна. Часть 2", "Оппенгеймер", "Аватар: Путь воды", "Гладиатор II").mapIndexed { i, name ->
    CinemaTitle(TitleId("demo", i.toString()), name, "", when (i) { 2 -> Category.DOCUMENTARY; 3 -> Category.TV_SHOW; else -> Category.FILM },
        if (i < 5) 2026 else listOf(2014, 2024, 2023, 2022, 2024)[i - 5],
        setOf(listOf("Фантастика", "Боевик", "История", "Автомобили", "Триллер", "Фантастика", "Фантастика", "Драма", "Фантастика", "История")[i]))
}

val demoEpisodeTitles = listOf("Основание", "Ведьмак", "Последние из нас").mapIndexed { i, name ->
    CinemaTitle(TitleId("demo", (10 + i).toString()), name, "", Category.SERIES)
}
