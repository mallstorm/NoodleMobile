package pro.noodle.cinema.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Installed adapter (built-in or imported) with its manifest snapshot. */
@Entity(tableName = "adapter")
data class AdapterEntity(
    @PrimaryKey val id: String,
    val name: String,
    val version: String,
    val contractVersion: String,
    val builtIn: Boolean,
    val manifestJson: String,
    val packageSha256: String?,
    val importedAt: Long,
    val healthOk: Boolean? = null,
    val healthMessage: String? = null,
    val healthAt: Long? = null,
)

/** Per-adapter runtime state of the catalog source (enabled flag, sync status, counters). */
@Entity(tableName = "source")
data class SourceEntity(
    @PrimaryKey val adapterId: String,
    val enabled: Boolean = true,
    val lastSyncAt: Long? = null,
    val lastSyncOk: Boolean? = null,
    val lastError: String? = null,
    val itemCount: Int = 0,
)

@Entity(
    tableName = "content",
    indices = [Index("normTitle"), Index("normOriginal"), Index("year"), Index("kind"), Index("rating"), Index("updatedAt"), Index("firstSeenAt"), Index("hidden")],
)
data class ContentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    val title: String,
    val originalTitle: String? = null,
    val normTitle: String,
    val normOriginal: String? = null,
    val year: Int? = null,
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val description: String? = null,
    val runtimeMin: Int? = null,
    val ageRating: String? = null,
    val rating: Double? = null,
    /** Countries delimited by '|' on both sides, e.g. "|США|Франция|" (LIKE-friendly). */
    val countries: String = "",
    val quality: String? = null,
    val peopleJson: String? = null,
    val firstSeenAt: Long,
    val updatedAt: Long,
    /** Season continuation pages (2+) stay out of catalog lists but remain searchable and openable. */
    val hidden: Boolean = false,
    val detailsAt: Long? = null,
)

/** FTS4 index over content titles (external-content: kept in sync by Room triggers). */
@Fts4(contentEntity = ContentEntity::class)
@Entity(tableName = "content_fts")
data class ContentFts(val normTitle: String, val normOriginal: String?)

@Entity(
    tableName = "source_content",
    primaryKeys = ["sourceId", "sourceContentId"],
    foreignKeys = [ForeignKey(ContentEntity::class, ["id"], ["contentId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("contentId"), Index("lastSeenAt")],
)
data class SourceContentEntity(
    val sourceId: String,
    val sourceContentId: String,
    val contentId: Long,
    val title: String,
    val pageUrl: String,
    val posterUrl: String? = null,
    val rating: Double? = null,
    val seasonNumber: Int? = null,
    val firstSeenAt: Long,
    val lastSeenAt: Long,
    val detailsAt: Long? = null,
    /** Why this source record was merged into an existing content ("ext:tmdb", "orig+year", ...). null = own content. */
    val mergeReason: String? = null,
    /** User undid a merge: never auto-merge this record again. */
    val userSplit: Boolean = false,
)

@Entity(tableName = "external_id", primaryKeys = ["namespace", "value"], indices = [Index("contentId")])
data class ExternalIdEntity(val namespace: String, val value: String, val contentId: Long)

@Entity(tableName = "category", indices = [Index("normTitle")])
data class CategoryEntity(
    @PrimaryKey val id: String,
    val title: String,
    val normTitle: String,
    val parentId: String? = null,
    val sortOrder: Int = 100,
    /** "global" for the built-in taxonomy, otherwise the adapter id that introduced it. */
    val origin: String = "global",
    val userHidden: Boolean = false,
    val userOrder: Int? = null,
)

@Entity(tableName = "source_category", primaryKeys = ["sourceId", "categoryId"], indices = [Index("globalCategoryId")])
data class SourceCategoryEntity(
    val sourceId: String,
    val categoryId: String,
    val title: String,
    val normTitle: String,
    val kind: String,
    val parentId: String? = null,
    val url: String? = null,
    val sortOrder: Int = 0,
    val locale: String = "ru",
    val globalCategoryId: String? = null,
)

@Entity(tableName = "genre")
data class GenreEntity(@PrimaryKey val id: String, val title: String)

@Entity(
    tableName = "content_category", primaryKeys = ["contentId", "categoryId"],
    foreignKeys = [ForeignKey(ContentEntity::class, ["id"], ["contentId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("categoryId")],
)
data class ContentCategoryCrossRef(val contentId: Long, val categoryId: String, val confirmed: Boolean)

@Entity(
    tableName = "content_genre", primaryKeys = ["contentId", "genreId"],
    foreignKeys = [ForeignKey(ContentEntity::class, ["id"], ["contentId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("genreId")],
)
data class ContentGenreCrossRef(val contentId: Long, val genreId: String)

@Entity(tableName = "classification", primaryKeys = ["contentId", "categoryId"])
data class ClassificationEntity(
    val contentId: Long, val categoryId: String, val confidence: Double,
    val features: String, val classifierVersion: Int, val classifiedAt: Long,
)

@Entity(
    tableName = "season", primaryKeys = ["contentId", "number"],
    foreignKeys = [ForeignKey(ContentEntity::class, ["id"], ["contentId"], onDelete = ForeignKey.CASCADE)],
)
data class SeasonEntity(
    val contentId: Long, val number: Int, val title: String, val airDate: String? = null,
    val episodeCount: Int? = null, val sourceId: String, val sourceContentId: String? = null,
)

@Entity(
    tableName = "episode", primaryKeys = ["contentId", "seasonNumber", "number"],
    foreignKeys = [ForeignKey(ContentEntity::class, ["id"], ["contentId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("publishedAt")],
)
data class EpisodeEntity(
    val contentId: Long, val seasonNumber: Int, val number: Int, val title: String,
    val airDate: String? = null, val publishedAt: Long? = null,
    val voiceover: String? = null, val voiceoverPublishedAt: Long? = null,
    val stillUrl: String? = null, val derived: Boolean = false, val special: Boolean = false,
    val sourceId: String,
)

/** A voice-over/audio track that was seen for an episode, with the moment it first appeared. */
@Entity(
    tableName = "audio_track", primaryKeys = ["contentId", "seasonNumber", "number", "name"],
    foreignKeys = [ForeignKey(ContentEntity::class, ["id"], ["contentId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("name")],
)
data class AudioTrackEntity(
    val contentId: Long, val seasonNumber: Int, val number: Int, val name: String,
    val firstSeenAt: Long?, val sourceId: String,
)

@Entity(
    tableName = "playback_option",
    foreignKeys = [ForeignKey(ContentEntity::class, ["id"], ["contentId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("contentId")],
)
data class PlaybackOptionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val contentId: Long, val sourceId: String, val seasonNumber: Int? = null, val episodeNumber: Int? = null,
    val kind: String, val url: String, val format: String? = null, val label: String? = null,
    val quality: String? = null, val voiceover: String? = null, val downloadable: Boolean = false, val fetchedAt: Long,
)

@Entity(tableName = "rating", primaryKeys = ["contentId", "provider"])
data class RatingEntity(val contentId: Long, val provider: String, val value: Double)

@Entity(tableName = "watch_history", indices = [Index("contentId"), Index("watchedAt")])
data class WatchHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val contentId: Long, val seasonNumber: Int? = null, val episodeNumber: Int? = null,
    val sourceId: String? = null, val watchedAt: Long, val kind: String = "opened",
)

@Entity(tableName = "watch_progress", primaryKeys = ["contentId", "seasonNumber", "episodeNumber"])
data class WatchProgressEntity(
    val contentId: Long,
    /** 0 for movies / unspecified season. */
    val seasonNumber: Int = 0,
    val episodeNumber: Int = 0,
    val positionMs: Long = 0, val durationMs: Long = 0,
    val watched: Boolean = false, val updatedAt: Long,
)

@Entity(tableName = "library", primaryKeys = ["contentId", "list"], indices = [Index("list")])
data class LibraryEntity(val contentId: Long, val list: String, val addedAt: Long)

@Entity(tableName = "download", indices = [Index("state")])
data class DownloadEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val contentId: Long? = null, val title: String, val url: String, val mime: String? = null,
    val fileName: String, val state: String, val bytesTotal: Long = -1, val bytesDone: Long = 0,
    val quality: String? = null, val wifiOnly: Boolean = true, val error: String? = null,
    val speedBps: Long = 0, val createdAt: Long, val updatedAt: Long,
)

@Entity(tableName = "sync_state")
data class SyncStateEntity(
    @PrimaryKey val key: String, val lastRunAt: Long? = null, val lastOkAt: Long? = null,
    val itemCount: Int = 0, val error: String? = null,
)

/** Ordered source-provided collections shown on Home ("premieres", "popular"). */
@Entity(tableName = "collection_entry", primaryKeys = ["collection", "sourceId", "contentId"], indices = [Index("collection", "position")])
data class CollectionEntryEntity(
    val collection: String, val sourceId: String, val contentId: Long, val position: Int, val updatedAt: Long,
)

@Entity(tableName = "search_history")
data class SearchHistoryEntity(@PrimaryKey val query: String, val usedAt: Long)
