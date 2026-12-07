package pro.noodle.mobile.core.backup

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import pro.noodle.mobile.core.model.VideoItem
import pro.noodle.mobile.core.settings.noodleSettingsStore
import pro.noodle.mobile.core.source.RuntimeAdapterRepository
import pro.noodle.mobile.core.source.AdapterZipManager
import pro.noodle.mobile.core.source.AdapterPackageManager
import pro.noodle.mobile.core.source.AdapterCompatibility
import pro.noodle.mobile.core.adapter.AdapterValidator
import pro.noodle.mobile.core.studio.StudioAiRouter
import pro.noodle.mobile.core.storage.UserMediaRepository
import pro.noodle.mobile.core.version.BuildIdentity
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class BackupResult(val ok: Boolean, val message: String)

internal data class PreparedBackup(val file: File, val summary: String)

class BackupService(context: Context) {
    private val app = context.applicationContext
    private val user by lazy { UserMediaRepository(app) }
    private val adapters by lazy { RuntimeAdapterRepository(app) }

    internal suspend fun prepare(password: CharArray): PreparedBackup = withContext(Dispatchers.IO) {
        gate.withLock {
            val dir = app.cacheDir.resolve("noodle-backup").apply { mkdirs() }
            val result = File.createTempFile("sealed-", ".noodlebackup", dir)
            try {
                val favorites = user.favorites().first()
                val history = user.history().first()
                val settings = app.noodleSettingsStore.data.first().asMap().filterKeys { it.name != "download_folder_uri" }
                val custom = adapters.listAll().filterNot { it.bundled }
                val configuredDirs = adapters.paths.custom.listFiles().orEmpty().count { it.isDirectory }
                check(custom.size == configuredDirs) { "Есть нечитаемые адаптеры. Исправьте их перед резервным копированием." }
                val studio = StudioAiRouter(app).portableBackup()
                val packed = ByteArrayOutputStream()
                var expanded = 0L
                ZipOutputStream(packed).use { zip ->
                    fun put(name: String, bytes: ByteArray) {
                        expanded += bytes.size
                        require(expanded <= BackupEnvelope.maxPayload) { "Резервная копия слишком большая." }
                        zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
                    }
                    put("manifest.json", JSONObject().put("format", 2).put("app", BuildIdentity.VERSION_NAME).put("created", System.currentTimeMillis()).toString().toByteArray())
                    put("favorites.json", JSONArray().also { a -> favorites.forEach { a.put(videoJson(it)) } }.toString().toByteArray())
                    put("history.json", JSONArray().also { a -> history.forEach { h ->
                        a.put(JSONObject().put("video", videoJson(h.video)).put("pos", h.positionMs).put("dur", h.durationMs).put("at", h.updatedAt))
                    } }.toString().toByteArray())
                    put("settings.json", settingsJson(settings).toString().toByteArray())
                    put("studio.json", studio.toString().toByteArray())
                    for (name in portablePrefs) {
                        val values = app.getSharedPreferences(name, Context.MODE_PRIVATE).all
                        put("prefs/$name.json", prefsJson(values).toString().toByteArray())
                    }
                    for (adapter in custom) {
                        val id = adapter.definition.id
                        check(id.matches(adapterId)) { "Некорректный идентификатор адаптера." }
                        val tmp = File.createTempFile("adapter-", ".zip", dir)
                        try {
                            check(adapters.exportAdapter(id, tmp) && tmp.length() > 0) { "Не удалось сохранить один из адаптеров." }
                            require(tmp.length() + expanded <= BackupEnvelope.maxPayload) { "Резервная копия слишком большая." }
                            put("adapters/$id.zip", tmp.readBytes())
                        } finally { tmp.delete() }
                    }
                }
                val plain = packed.toByteArray()
                val sealed = try { BackupEnvelope.seal(plain, password) } finally { plain.fill(0) }
                result.writeBytes(sealed)
                check(result.length() == sealed.size.toLong()) { "Не удалось подготовить резервную копию." }
                val contents = BackupEnvelope.open(result.readBytes(), password)
                try { check(BackupArchive.readEntries(contents).getValue("manifest.json").isNotEmpty()) } finally { contents.fill(0) }
                PreparedBackup(result, "Избранное: ${favorites.size}, история: ${history.size}, адаптеры: ${custom.size}.")
            } catch (e: Exception) {
                result.delete()
                throw e
            }
        }
    }

    internal suspend fun save(target: Uri, prepared: PreparedBackup): BackupResult = withContext(Dispatchers.IO) {
        gate.withLock {
            guarded("Не удалось записать проверенную копию") {
                val expected = prepared.file.inputStream().use(::digest)
                val resolver = app.contentResolver
                val out = resolver.openOutputStream(target, "w") ?: error("Не удалось открыть файл для записи.")
                out.use { output -> prepared.file.inputStream().use { it.copyTo(output) } }
                val actual = resolver.openInputStream(target)?.use(::digest) ?: error("Не удалось проверить сохранённый файл.")
                check(actual.first == expected.first && MessageDigest.isEqual(expected.second, actual.second)) {
                    "Запись неполная. Этот файл не является резервной копией."
                }
                BackupResult(true, "Копия сохранена и проверена. ${prepared.summary}")
            }
        }
    }

    internal suspend fun isEncrypted(source: Uri): Boolean = withContext(Dispatchers.IO) {
        val input = app.contentResolver.openInputStream(source) ?: error("Не удалось открыть файл.")
        input.use {
            val prefix = ByteArray(8)
            val count = java.io.DataInputStream(it)
            for (i in prefix.indices) {
                val next = count.read()
                if (next < 0) error(if (i == 0) "Файл пуст (0 байт). Восстанавливать нечего." else "Файл слишком короткий.")
                prefix[i] = next.toByte()
            }
            BackupEnvelope.encrypted(prefix)
        }
    }

    suspend fun restore(source: Uri, password: CharArray = charArrayOf()): BackupResult = withContext(Dispatchers.IO) {
        gate.withLock {
            guarded("Не удалось восстановить") {
                val input = app.contentResolver.openInputStream(source) ?: error("Не удалось открыть файл.")
                val stored = input.use { BackupArchive.readBounded(it, BackupEnvelope.maxFile) }
                require(stored.isNotEmpty()) { "Файл пуст (0 байт). Восстанавливать нечего." }
                val locked = BackupEnvelope.encrypted(stored)
                val raw = if (locked) BackupEnvelope.open(stored, password) else stored
                val entries = try { BackupArchive.readEntries(raw) } finally { raw.fill(0) }
                fun obj(name: String) = entries[name]?.let { JSONObject(String(it, Charsets.UTF_8)) }
                fun arr(name: String) = entries[name]?.let { JSONArray(String(it, Charsets.UTF_8)) }
                val manifest = obj("manifest.json") ?: error("Это не резервная копия Noodle (нет manifest.json).")
                require(manifest.optInt("format") == (if (locked) 2 else 1)) { "Неподдерживаемый формат копии." }
                if (locked) {
                    listOf("favorites.json", "history.json", "settings.json", "studio.json").forEach {
                        require(it in entries) { "В полной копии отсутствует обязательный раздел." }
                    }
                }
                // Parse the complete archive before writing any app data.
                val favorites = arr("favorites.json")?.let { a -> (0 until a.length()).map { videoFrom(a.getJSONObject(it)) } }.orEmpty()
                val history = arr("history.json")?.let { a -> (0 until a.length()).map {
                    val o = a.getJSONObject(it)
                    Triple(videoFrom(o.getJSONObject("video")), o.optLong("pos"), o.optLong("dur"))
                } }.orEmpty()
                val settings = arr("settings.json")?.let(::decodeValues).orEmpty().filterKeys { it != "download_folder_uri" }
                val prefs = portablePrefs.mapNotNull { name ->
                    val entry = "prefs/$name.json"
                    if (locked) arr(entry)?.let { name to decodeValues(it) }
                    else if (name == "noodle_stream_rules") obj(entry)?.let { o ->
                        name to o.keys().asSequence().associateWith { o.getString(it) }
                    } else null
                }
                val studio = if (locked) StudioAiRouter(app) else null
                val connectionPlan = obj("studio.json")?.takeIf { locked }?.let {
                    checkNotNull(studio).preparePortableRestore(it)
                }.orEmpty()
                val packages = entries.filterKeys { it.startsWith("adapters/") }.toList()
                val dir = java.nio.file.Files.createTempDirectory(app.cacheDir.toPath(), "noodle-restore-").toFile()
                try {
                    val ids = mutableSetOf<String>()
                    val staged = packages.mapIndexed { index, (name, bytes) ->
                        val id = name.removePrefix("adapters/").removeSuffix(".zip")
                        require(name.endsWith(".zip") && id.matches(adapterId) && ids.add(id.lowercase())) { "Некорректный или повторный адаптер в копии." }
                        val tmp = dir.resolve("$index.zip").apply { writeBytes(bytes) }
                        val preview = AdapterZipManager.extractPackage(tmp, dir.resolve("check-$index"))
                        val root = preview.root?.takeIf { preview.success } ?: error("Один из адаптеров в копии повреждён.")
                        val result = AdapterValidator.validate(root.resolve("adapter.json").readText())
                        val def = result.definition?.takeIf { result.isValid } ?: error("Некорректный адаптер в копии.")
                        require(def.id.equals(id, true)) { "Идентификатор адаптера не совпадает с архивом." }
                        require(AdapterCompatibility.evaluate(def.minAppVersion, def.maxAppVersion).compatible) { "Копия содержит несовместимый адаптер." }
                        if (root.resolve("snp-package.json").isFile) require(AdapterPackageManager.verifyDirectory(root).valid) { "Проверка целостности адаптера не пройдена." }
                        tmp
                    }
                    var ad = 0
                    val failures = mutableListOf<String>()
                    for (tmp in staged) {
                        if (adapters.importCustomZip(tmp).success) ad++ else failures += "не установлен адаптер"
                    }
                    favorites.forEach { user.addFavorite(it) }
                    history.forEach { (v, pos, dur) -> user.saveHistory(v, pos, dur) }
                    for ((name, values) in prefs) {
                        if (!applyPrefs(name, values)) failures += "не записан раздел настроек"
                    }
                    applySettings(settings)
                    val connections = if (connectionPlan.isNotEmpty()) checkNotNull(studio).commitPortableRestore(connectionPlan) else 0
                    val counts = "Избранное: ${favorites.size}, история: ${history.size}, адаптеры: $ad из ${staged.size}, настройки: ${settings.size}, подключения: $connections."
                    if (failures.isNotEmpty()) BackupResult(false, "Восстановлено частично. $counts Ошибок: ${failures.size}.")
                    else BackupResult(true, "Восстановлено. $counts Перезапустите приложение. Папку загрузок выберите заново.")
                } finally { dir.deleteRecursively() }
            }
        }
    }

    private fun digest(input: InputStream): Pair<Long, ByteArray> {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        var count = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            count += n
            require(count <= BackupEnvelope.maxFile) { "Сохранённый файл слишком большой." }
            md.update(buf, 0, n)
        }
        require(count > 0) { "Файл записан пустым (0 байт)." }
        return count to md.digest()
    }

    private suspend fun guarded(label: String, block: suspend () -> BackupResult): BackupResult = try {
        block()
    } catch (e: CancellationException) { throw e }
    catch (e: Exception) {
        val detail = when (e) {
            is org.json.JSONException -> "Некорректный раздел данных."
            is java.util.zip.ZipException -> "Повреждённый ZIP."
            is java.io.IOException, is SecurityException -> "Ошибка чтения или записи файла. Проверьте доступное место и выберите локальную папку."
            is IllegalArgumentException, is IllegalStateException -> e.message?.takeIf { it.none { ch -> ch == '\n' } && it.length < 180 }
            else -> null
        }
        BackupResult(false, "$label: ${detail ?: "операция не завершена."}")
    }

    companion object {
        private val gate = Mutex()
        private val adapterId = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,126}")
        private val portablePrefs = listOf("noodle_stream_rules", "noodle_eq", "noodle_new_videos", "noodle_mirrors",
            "noodle_dead_cards", "noodle_portals", "noodle_source_watch", "noodle_referers", "noodle_search_history")
    }

    private fun videoJson(v: VideoItem) = JSONObject()
        .put("id", v.id).put("remoteId", v.remoteId).put("watchUrl", v.watchUrl).put("title", v.title)
        .put("thumb", v.thumbnailUrl).put("duration", v.duration).put("views", v.views)
        .put("source", v.sourceName).put("base", v.sourceBaseUrl).put("engine", v.sourceEngine)
        .put("player", v.playerPageUrl).put("fav", v.favoriteKey).put("note", v.note)
        .put("tags", JSONArray(v.tags)).put("favTs", v.favoriteTimestamp)

    private fun videoFrom(o: JSONObject) = VideoItem(
        id = o.optString("id"), remoteId = o.optString("remoteId"), watchUrl = o.optString("watchUrl"), title = o.optString("title"),
        thumbnailUrl = o.optString("thumb"), duration = o.optString("duration"), views = o.optString("views"),
        sourceName = o.optString("source"), sourceBaseUrl = o.optString("base"), sourceEngine = o.optString("engine"),
        playerPageUrl = o.optString("player"), favoriteKey = o.optString("fav"), note = o.optString("note"),
        tags = o.optJSONArray("tags")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
        favoriteTimestamp = o.optLong("favTs"),
    )

    private fun settingsJson(map: Map<Preferences.Key<*>, Any>) =
        prefsJson(map.mapKeys { it.key.name })

    private fun prefsJson(map: Map<String, *>): JSONArray {
        val arr = JSONArray()
        map.forEach { (name, v) ->
            val o = JSONObject().put("k", name)
            when (v) {
                is Boolean -> o.put("t", "b").put("v", v)
                is Int -> o.put("t", "i").put("v", v)
                is Long -> o.put("t", "l").put("v", v)
                is Float -> o.put("t", "f").put("v", v.toDouble())
                is Double -> o.put("t", "d").put("v", v)
                is String -> o.put("t", "s").put("v", v)
                is Set<*> -> o.put("t", "ss").put("v", JSONArray(v.map { it.toString() }))
                else -> error("Неизвестный тип настройки.")
            }
            arr.put(o)
        }
        return arr
    }

    private fun decodeValues(arr: JSONArray): Map<String, Any> = buildMap {
        require(arr.length() <= 16384) { "Слишком много настроек." }
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val name = o.getString("k")
            require(name.isNotEmpty() && name.length <= 4096 && name !in this) { "Некорректная или повторная настройка." }
            val value = when (o.getString("t")) {
                "b" -> o.getBoolean("v")
                "i" -> o.getInt("v")
                "l" -> o.getLong("v")
                "f" -> o.getDouble("v").toFloat()
                "d" -> o.getDouble("v")
                "s" -> o.getString("v")
                "ss" -> o.getJSONArray("v").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
                else -> error("Неизвестный тип настройки.")
            }
            put(name, value)
        }
    }

    private suspend fun applySettings(values: Map<String, Any>) {
        app.noodleSettingsStore.edit { p ->
            values.forEach { (name, v) ->
                when (v) {
                    is Boolean -> p[booleanPreferencesKey(name)] = v
                    is Int -> p[intPreferencesKey(name)] = v
                    is Long -> p[longPreferencesKey(name)] = v
                    is Float -> p[floatPreferencesKey(name)] = v
                    is Double -> p[androidx.datastore.preferences.core.doublePreferencesKey(name)] = v
                    is String -> p[stringPreferencesKey(name)] = v
                    is Set<*> -> p[stringSetPreferencesKey(name)] = v.filterIsInstance<String>().toSet()
                }
            }
        }
    }

    private fun applyPrefs(name: String, values: Map<String, Any>): Boolean {
        require(name != "adapter_studio_ai" && name in portablePrefs)
        val edit = app.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
        values.forEach { (k, v) ->
            when (v) {
                is Boolean -> edit.putBoolean(k, v)
                is Int -> edit.putInt(k, v)
                is Long -> edit.putLong(k, v)
                is Float -> edit.putFloat(k, v)
                is Double -> edit.putFloat(k, v.toFloat())
                is String -> edit.putString(k, v)
                is Set<*> -> edit.putStringSet(k, v.filterIsInstance<String>().toSet())
            }
        }
        return edit.commit()
    }
}
