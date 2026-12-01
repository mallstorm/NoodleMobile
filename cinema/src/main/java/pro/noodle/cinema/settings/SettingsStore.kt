package pro.noodle.cinema.settings

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.store by preferencesDataStore("cinema_settings")

data class CinemaSettings(
    // catalog
    val autoCategorize: Boolean = true,
    val backgroundSync: Boolean = true,
    val loadPreviews: Boolean = true,
    val wifiOnlySync: Boolean = true,
    val syncIntervalHours: Int = 6,
    // interface (ported from Noodle Mobile)
    val theme: String = "cinema",
    val uiScalePercent: Int = 100,
    val relatedVideosColumns: Int = 2,
    // playback / downloads
    val wifiOnlyDownloads: Boolean = true,
    val parallelDownloads: Int = 2,
    val preferredQuality: String = "auto",
    val preferredVoiceover: String = "",
    val autoNextEpisode: Boolean = true,
    /** "Запоминать позицию воспроизведения" */
    val resumePlayback: Boolean = true,
    val pictureInPicture: Boolean = true,
    val playbackSpeed: Float = 1f,
    // source monitoring (ported): fingerprint + breakage monitor + new-video scan
    val backgroundMonitoring: Boolean = false,
    val monitoringIntervalHours: Int = 24,
    val followedSources: Set<String> = emptySet(),
    // app protection (ported)
    val lockMode: String = "none",
    val lockSalt: String = "",
    val lockHash: String = "",
    val diagnostics: Boolean = false,
)

class SettingsStore(private val context: Context) {
    private object K {
        val auto = booleanPreferencesKey("auto_categorize"); val bg = booleanPreferencesKey("background_sync")
        val previews = booleanPreferencesKey("previews"); val wifiSync = booleanPreferencesKey("wifi_sync")
        val interval = intPreferencesKey("sync_interval"); val theme = stringPreferencesKey("theme")
        val scale = intPreferencesKey("ui_scale"); val related = intPreferencesKey("related_columns")
        val wifiDl = booleanPreferencesKey("wifi_downloads"); val parallel = intPreferencesKey("parallel_downloads")
        val quality = stringPreferencesKey("quality"); val voice = stringPreferencesKey("voiceover")
        val next = booleanPreferencesKey("auto_next"); val resume = booleanPreferencesKey("resume")
        val pip = booleanPreferencesKey("pip"); val speed = floatPreferencesKey("speed")
        val monitoring = booleanPreferencesKey("background_monitoring"); val monitorInterval = intPreferencesKey("monitoring_interval_hours")
        val followed = stringSetPreferencesKey("followed_sources")
        val lockMode = stringPreferencesKey("lock_mode"); val lockSalt = stringPreferencesKey("lock_salt"); val lockHash = stringPreferencesKey("lock_hash")
        val diag = booleanPreferencesKey("diagnostics")
    }

    private fun read(p: Preferences): CinemaSettings {
        val d = CinemaSettings()
        return CinemaSettings(
            autoCategorize = p[K.auto] ?: d.autoCategorize, backgroundSync = p[K.bg] ?: d.backgroundSync,
            loadPreviews = p[K.previews] ?: d.loadPreviews, wifiOnlySync = p[K.wifiSync] ?: d.wifiOnlySync,
            syncIntervalHours = (p[K.interval] ?: d.syncIntervalHours).coerceIn(1, 48),
            theme = p[K.theme] ?: d.theme, uiScalePercent = (p[K.scale] ?: d.uiScalePercent).coerceIn(80, 110),
            relatedVideosColumns = if ((p[K.related] ?: 2) == 1) 1 else 2,
            wifiOnlyDownloads = p[K.wifiDl] ?: d.wifiOnlyDownloads, parallelDownloads = (p[K.parallel] ?: d.parallelDownloads).coerceIn(1, 3),
            preferredQuality = p[K.quality] ?: d.preferredQuality, preferredVoiceover = p[K.voice] ?: d.preferredVoiceover,
            autoNextEpisode = p[K.next] ?: d.autoNextEpisode, resumePlayback = p[K.resume] ?: d.resumePlayback,
            pictureInPicture = p[K.pip] ?: d.pictureInPicture, playbackSpeed = p[K.speed] ?: d.playbackSpeed,
            backgroundMonitoring = p[K.monitoring] ?: d.backgroundMonitoring,
            monitoringIntervalHours = (p[K.monitorInterval] ?: d.monitoringIntervalHours).coerceIn(6, 168),
            followedSources = p[K.followed] ?: emptySet(),
            lockMode = p[K.lockMode] ?: "none", lockSalt = p[K.lockSalt] ?: "", lockHash = p[K.lockHash] ?: "",
            diagnostics = p[K.diag] ?: d.diagnostics,
        )
    }

    val flow: Flow<CinemaSettings> = context.store.data.map(::read)

    suspend fun update(f: (CinemaSettings) -> CinemaSettings) {
        context.store.edit { p ->
            val n = f(read(p))
            p[K.auto] = n.autoCategorize; p[K.bg] = n.backgroundSync; p[K.previews] = n.loadPreviews; p[K.wifiSync] = n.wifiOnlySync
            p[K.interval] = n.syncIntervalHours.coerceIn(1, 48); p[K.theme] = n.theme; p[K.scale] = n.uiScalePercent.coerceIn(80, 110)
            p[K.related] = if (n.relatedVideosColumns == 1) 1 else 2; p[K.wifiDl] = n.wifiOnlyDownloads
            p[K.parallel] = n.parallelDownloads.coerceIn(1, 3); p[K.quality] = n.preferredQuality; p[K.voice] = n.preferredVoiceover
            p[K.next] = n.autoNextEpisode; p[K.resume] = n.resumePlayback; p[K.pip] = n.pictureInPicture; p[K.speed] = n.playbackSpeed
            p[K.monitoring] = n.backgroundMonitoring; p[K.monitorInterval] = n.monitoringIntervalHours.coerceIn(6, 168)
            p[K.followed] = n.followedSources
            p[K.lockMode] = n.lockMode
            if (n.lockSalt.isBlank()) p.remove(K.lockSalt) else p[K.lockSalt] = n.lockSalt
            if (n.lockHash.isBlank()) p.remove(K.lockHash) else p[K.lockHash] = n.lockHash
            p[K.diag] = n.diagnostics
        }
    }
}
