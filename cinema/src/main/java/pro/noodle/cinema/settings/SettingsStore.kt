package pro.noodle.cinema.settings

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.store by preferencesDataStore("cinema_settings")

data class CinemaSettings(
    val autoCategorize: Boolean = true,
    val backgroundSync: Boolean = true,
    val loadPreviews: Boolean = true,
    val wifiOnlySync: Boolean = true,
    val wifiOnlyDownloads: Boolean = true,
    val syncIntervalHours: Int = 6,
    val preferredQuality: String = "auto",
    val preferredVoiceover: String = "",
    val autoNextEpisode: Boolean = true,
    val resumePlayback: Boolean = true,
    val pictureInPicture: Boolean = true,
    val playbackSpeed: Float = 1f,
    val diagnostics: Boolean = false,
    val uiScalePercent: Int = 100,
)

class SettingsStore(private val context: Context) {
    private object K {
        val auto = booleanPreferencesKey("auto_categorize"); val bg = booleanPreferencesKey("background_sync")
        val previews = booleanPreferencesKey("previews"); val wifiSync = booleanPreferencesKey("wifi_sync")
        val wifiDl = booleanPreferencesKey("wifi_downloads"); val interval = intPreferencesKey("sync_interval")
        val quality = stringPreferencesKey("quality"); val voice = stringPreferencesKey("voiceover")
        val next = booleanPreferencesKey("auto_next"); val resume = booleanPreferencesKey("resume")
        val scale = intPreferencesKey("ui_scale"); val pip = booleanPreferencesKey("pip"); val speed = floatPreferencesKey("speed"); val diag = booleanPreferencesKey("diagnostics")
    }

    val flow: Flow<CinemaSettings> = context.store.data.map { p ->
        val d = CinemaSettings()
        CinemaSettings(
            p[K.auto] ?: d.autoCategorize, p[K.bg] ?: d.backgroundSync, p[K.previews] ?: d.loadPreviews,
            p[K.wifiSync] ?: d.wifiOnlySync, p[K.wifiDl] ?: d.wifiOnlyDownloads, (p[K.interval] ?: d.syncIntervalHours).coerceIn(1, 48),
            p[K.quality] ?: d.preferredQuality, p[K.voice] ?: d.preferredVoiceover, p[K.next] ?: d.autoNextEpisode,
            p[K.resume] ?: d.resumePlayback, p[K.pip] ?: d.pictureInPicture, p[K.speed] ?: d.playbackSpeed, p[K.diag] ?: d.diagnostics, (p[K.scale] ?: d.uiScalePercent).coerceIn(80, 110),
        )
    }

    suspend fun update(f: (CinemaSettings) -> CinemaSettings) {
        context.store.edit { p ->
            val cur = CinemaSettings(
                p[K.auto] ?: true, p[K.bg] ?: true, p[K.previews] ?: true, p[K.wifiSync] ?: true, p[K.wifiDl] ?: true,
                p[K.interval] ?: 6, p[K.quality] ?: "auto", p[K.voice] ?: "", p[K.next] ?: true, p[K.resume] ?: true,
                p[K.pip] ?: true, p[K.speed] ?: 1f, p[K.diag] ?: false, p[K.scale] ?: 100,
            )
            val n = f(cur)
            p[K.auto] = n.autoCategorize; p[K.bg] = n.backgroundSync; p[K.previews] = n.loadPreviews
            p[K.wifiSync] = n.wifiOnlySync; p[K.wifiDl] = n.wifiOnlyDownloads; p[K.interval] = n.syncIntervalHours.coerceIn(1, 48)
            p[K.quality] = n.preferredQuality; p[K.voice] = n.preferredVoiceover; p[K.next] = n.autoNextEpisode
            p[K.resume] = n.resumePlayback; p[K.pip] = n.pictureInPicture; p[K.speed] = n.playbackSpeed; p[K.diag] = n.diagnostics; p[K.scale] = n.uiScalePercent.coerceIn(80, 110)
        }
    }
}
