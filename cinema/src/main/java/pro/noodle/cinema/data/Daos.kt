package pro.noodle.cinema.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow

data class CountRow(val key: String, val n: Int)
data class ReleaseRow(
    val contentId: Long, val title: String, val posterUrl: String?, val sourceId: String,
    val seasonNumber: Int, val number: Int, val episodeTitle: String, val publishedAt: Long?, val airDate: String?,
    val voiceover: String?, val voiceoverPublishedAt: Long?, val stillUrl: String?, val derived: Boolean,
)
data class ProgressRow(
    val contentId: Long, val title: String, val posterUrl: String?, val seasonNumber: Int, val episodeNumber: Int,
    val positionMs: Long, val durationMs: Long, val watched: Boolean, val updatedAt: Long,
)

@Dao
interface ContentDao {
    @Insert suspend fun insert(c: ContentEntity): Long
    @Update suspend fun update(c: ContentEntity)
    @Query("SELECT * FROM content WHERE id = :id") suspend fun get(id: Long): ContentEntity?
    @Query("SELECT * FROM content WHERE id = :id") fun observe(id: Long): Flow<ContentEntity?>
    @Query("SELECT * FROM content WHERE id IN (:ids)") suspend fun getMany(ids: List<Long>): List<ContentEntity>
    @Query("SELECT * FROM content WHERE normTitle = :n AND year = :y AND kind = :kind AND id != :except LIMIT 8")
    suspend fun byTitleYear(n: String, y: Int, kind: String, except: Long = -1): List<ContentEntity>
    @Query("SELECT * FROM content WHERE (normOriginal = :n OR normTitle = :n) AND year = :y AND kind = :kind AND id != :except LIMIT 8")
    suspend fun byOriginalYear(n: String, y: Int, kind: String, except: Long = -1): List<ContentEntity>
    @RawQuery suspend fun raw(q: SupportSQLiteQuery): List<ContentEntity>
    @RawQuery(observedEntities = [ContentEntity::class, CollectionEntryEntity::class, SourceEntity::class, SourceContentEntity::class])
    fun rawFlow(q: SupportSQLiteQuery): Flow<List<ContentEntity>>
    @Query("SELECT DISTINCT countries FROM content WHERE countries != '' AND hidden = 0") suspend fun countryStrings(): List<String>
    @RawQuery suspend fun rawCounts(q: SupportSQLiteQuery): List<CountRow>
    @Query("SELECT content.* FROM content JOIN content_fts ON content.id = content_fts.rowid WHERE content_fts MATCH :q LIMIT :n")
    suspend fun fts(q: String, n: Int): List<ContentEntity>
    @Query("SELECT COUNT(*) FROM content") suspend fun count(): Int
    @Query("SELECT DISTINCT year FROM content WHERE year IS NOT NULL AND hidden = 0 ORDER BY year DESC") suspend fun years(): List<Int>
    @Query("SELECT DISTINCT quality FROM content WHERE quality IS NOT NULL AND hidden = 0 ORDER BY quality") suspend fun qualities(): List<String>
    @Query("DELETE FROM content WHERE id NOT IN (SELECT contentId FROM source_content) AND id NOT IN (SELECT contentId FROM library) AND id NOT IN (SELECT contentId FROM watch_progress) AND id NOT IN (SELECT contentId FROM watch_history)")
    suspend fun deleteOrphans(): Int
}

@Dao
interface SourceDao {
    @Upsert suspend fun upsertAdapter(a: AdapterEntity)
    @Query("SELECT * FROM adapter ORDER BY builtIn DESC, name") fun adapters(): Flow<List<AdapterEntity>>
    @Query("SELECT * FROM adapter ORDER BY builtIn DESC, name") suspend fun adaptersNow(): List<AdapterEntity>
    @Query("SELECT * FROM adapter WHERE id = :id") suspend fun adapter(id: String): AdapterEntity?
    @Query("DELETE FROM adapter WHERE id = :id AND builtIn = 0") suspend fun deleteImported(id: String): Int
    @Query("DELETE FROM source_content WHERE sourceId = :id") suspend fun deleteSourceContents(id: String)
    @Query("DELETE FROM source WHERE adapterId = :id") suspend fun deleteSource(id: String)
    @Query("DELETE FROM source_category WHERE sourceId = :id") suspend fun deleteSourceCategories(id: String)
    @Query("DELETE FROM collection_entry WHERE sourceId = :id") suspend fun deleteCollections(id: String)
    @Transaction suspend fun disableAndForget(id: String) {
        deleteSourceContents(id); deleteSourceCategories(id); deleteCollections(id); deleteSource(id)
    }
    @Query("UPDATE adapter SET healthOk = :ok, healthMessage = :msg, healthAt = :at WHERE id = :id")
    suspend fun setHealth(id: String, ok: Boolean, msg: String, at: Long)

    @Upsert suspend fun upsertSource(s: SourceEntity)
    @Query("SELECT * FROM source") fun sources(): Flow<List<SourceEntity>>
    @Query("SELECT * FROM source") suspend fun sourcesNow(): List<SourceEntity>
    @Query("SELECT * FROM source WHERE adapterId = :id") suspend fun source(id: String): SourceEntity?
    @Query("UPDATE source SET enabled = :enabled WHERE adapterId = :id") suspend fun setEnabled(id: String, enabled: Boolean)
    @Query("UPDATE source SET lastSyncAt = :at, lastSyncOk = :ok, lastError = :err, itemCount = (SELECT COUNT(*) FROM source_content WHERE sourceId = :id) WHERE adapterId = :id")
    suspend fun markSync(id: String, at: Long, ok: Boolean, err: String?)

    @Query("SELECT * FROM source_content WHERE sourceId = :s AND sourceContentId = :c") suspend fun sourceContent(s: String, c: String): SourceContentEntity?
    @Query("SELECT * FROM source_content WHERE sourceId = :s AND sourceContentId IN (:ids)") suspend fun sourceContents(s: String, ids: List<String>): List<SourceContentEntity>
    @Query("SELECT * FROM source_content WHERE contentId = :id") suspend fun sourceContentsOf(id: Long): List<SourceContentEntity>
    @Upsert suspend fun upsertSourceContent(s: SourceContentEntity)
    @Query("UPDATE source_content SET contentId = :contentId, mergeReason = :reason, userSplit = :split WHERE sourceId = :s AND sourceContentId = :c")
    suspend fun relink(s: String, c: String, contentId: Long, reason: String?, split: Boolean)
    @Query("SELECT COUNT(*) FROM source_content WHERE sourceId = :s") suspend fun countFor(s: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertExternalId(e: ExternalIdEntity): Long
    @Query("SELECT contentId FROM external_id WHERE namespace = :ns AND value = :v") suspend fun contentByExternal(ns: String, v: String): Long?
    @Query("UPDATE external_id SET contentId = :to WHERE contentId = :from") suspend fun moveExternalIds(from: Long, to: Long)

    @Upsert suspend fun upsertSourceCategories(l: List<SourceCategoryEntity>)
    @Query("SELECT * FROM source_category WHERE sourceId = :s ORDER BY sortOrder") suspend fun sourceCategories(s: String): List<SourceCategoryEntity>
    @Query("SELECT * FROM source_category ORDER BY sourceId, sortOrder") fun allSourceCategories(): Flow<List<SourceCategoryEntity>>

    @Upsert suspend fun upsertSync(s: SyncStateEntity)
    @Query("SELECT * FROM sync_state WHERE `key` = :k") suspend fun sync(k: String): SyncStateEntity?
    @Query("SELECT * FROM sync_state") fun syncStates(): Flow<List<SyncStateEntity>>

    @Query("DELETE FROM collection_entry WHERE collection = :c AND sourceId = :s") suspend fun clearCollection(c: String, s: String)
    @Upsert suspend fun upsertCollection(l: List<CollectionEntryEntity>)
}

@Dao
interface TaxonomyDao {
    @Upsert suspend fun upsertCategory(c: CategoryEntity)
    @Query("SELECT * FROM category WHERE id = :id") suspend fun category(id: String): CategoryEntity?
    @Query("SELECT * FROM category ORDER BY COALESCE(userOrder, sortOrder), title") fun categories(): Flow<List<CategoryEntity>>
    @Query("SELECT * FROM category") suspend fun categoriesNow(): List<CategoryEntity>
    @Query("UPDATE category SET userHidden = :hidden WHERE id = :id") suspend fun setHidden(id: String, hidden: Boolean)

    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertGenre(g: GenreEntity)
    @Query("SELECT * FROM genre ORDER BY title") fun genres(): Flow<List<GenreEntity>>
    @Query("SELECT g.* FROM genre g WHERE g.id IN (SELECT DISTINCT genreId FROM content_genre) ORDER BY g.title") suspend fun usedGenres(): List<GenreEntity>

    @Upsert suspend fun upsertCategoryRef(r: ContentCategoryCrossRef)
    @Query("DELETE FROM content_category WHERE contentId = :id AND confirmed = 0") suspend fun clearInferred(id: Long)
    @Query("SELECT categoryId FROM content_category WHERE contentId = :id AND confirmed = 1") suspend fun confirmedCategoriesOf(id: Long): List<String>
    @Query("SELECT categoryId FROM content_category WHERE contentId = :id") suspend fun categoriesOf(id: Long): List<String>
    @Query("UPDATE OR IGNORE content_category SET contentId = :to WHERE contentId = :from") suspend fun moveCategoryRefs(from: Long, to: Long)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertGenreRef(r: ContentGenreCrossRef)
    @Query("SELECT g.* FROM genre g JOIN content_genre r ON r.genreId = g.id WHERE r.contentId = :id ORDER BY g.title") suspend fun genresOf(id: Long): List<GenreEntity>
    @Query("UPDATE OR IGNORE content_genre SET contentId = :to WHERE contentId = :from") suspend fun moveGenreRefs(from: Long, to: Long)
    @Upsert suspend fun upsertClassification(c: ClassificationEntity)
    @Query("SELECT * FROM classification WHERE contentId = :id") suspend fun classificationsOf(id: Long): List<ClassificationEntity>
    @Query("SELECT categoryId AS `key`, COUNT(*) AS n FROM content_category JOIN content ON content.id = content_category.contentId WHERE content.hidden = 0 GROUP BY categoryId")
    suspend fun categoryCounts(): List<CountRow>
    @Query("SELECT COUNT(*) FROM content WHERE hidden = 0 AND id NOT IN (SELECT contentId FROM content_category)") suspend fun unclassifiedCount(): Int
}

@Dao
interface SeriesDao {
    @Upsert suspend fun upsertSeasons(l: List<SeasonEntity>)
    @Query("SELECT * FROM season WHERE contentId = :id ORDER BY number") fun seasons(id: Long): Flow<List<SeasonEntity>>
    @Query("SELECT * FROM season WHERE contentId = :id ORDER BY number") suspend fun seasonsNow(id: Long): List<SeasonEntity>
    @Upsert suspend fun upsertEpisodes(l: List<EpisodeEntity>)
    @Query("SELECT * FROM episode WHERE contentId = :id AND seasonNumber = :season ORDER BY number") fun episodes(id: Long, season: Int): Flow<List<EpisodeEntity>>
    @Query("SELECT * FROM episode WHERE contentId = :id AND seasonNumber = :season AND number = :n") suspend fun episode(id: Long, season: Int, n: Int): EpisodeEntity?
    @Upsert suspend fun upsertAudio(l: List<AudioTrackEntity>)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insertAudio(l: List<AudioTrackEntity>)
    @Query("SELECT * FROM audio_track WHERE contentId = :id ORDER BY seasonNumber, number, name") suspend fun audioOf(id: Long): List<AudioTrackEntity>
    @Query("SELECT DISTINCT name FROM audio_track WHERE contentId = :id ORDER BY name") suspend fun voiceoversOf(id: Long): List<String>
    @Query("SELECT DISTINCT name FROM audio_track ORDER BY name") suspend fun allVoiceovers(): List<String>

    @Query("DELETE FROM playback_option WHERE contentId = :id AND sourceId = :s") suspend fun clearOptions(id: Long, s: String)
    @Insert suspend fun insertOptions(l: List<PlaybackOptionEntity>)
    @Query("SELECT * FROM playback_option WHERE contentId = :id ORDER BY sourceId, id") suspend fun optionsOf(id: Long): List<PlaybackOptionEntity>
    @Query("UPDATE OR IGNORE season SET contentId = :to WHERE contentId = :from") suspend fun moveSeasons(from: Long, to: Long)
    @Query("UPDATE OR IGNORE episode SET contentId = :to WHERE contentId = :from") suspend fun moveEpisodes(from: Long, to: Long)
    @Query("UPDATE OR IGNORE audio_track SET contentId = :to WHERE contentId = :from") suspend fun moveAudio(from: Long, to: Long)
    @Query("UPDATE playback_option SET contentId = :to WHERE contentId = :from") suspend fun moveOptions(from: Long, to: Long)
    @Query("UPDATE OR IGNORE rating SET contentId = :to WHERE contentId = :from") suspend fun moveRatings(from: Long, to: Long)
    @Upsert suspend fun upsertRatings(l: List<RatingEntity>)
    @Query("SELECT * FROM rating WHERE contentId = :id ORDER BY provider") suspend fun ratingsOf(id: Long): List<RatingEntity>

    @Query(
        "SELECT e.contentId AS contentId, c.title AS title, c.posterUrl AS posterUrl, e.sourceId AS sourceId, e.seasonNumber AS seasonNumber, e.number AS number, " +
            "e.title AS episodeTitle, e.publishedAt AS publishedAt, e.airDate AS airDate, e.voiceover AS voiceover, e.voiceoverPublishedAt AS voiceoverPublishedAt, " +
            "e.stillUrl AS stillUrl, e.derived AS derived FROM episode e JOIN content c ON c.id = e.contentId " +
            "WHERE e.publishedAt IS NOT NULL AND e.sourceId IN (SELECT adapterId FROM source WHERE enabled = 1) ORDER BY e.publishedAt DESC LIMIT :n OFFSET :o"
    )
    suspend fun latest(n: Int, o: Int): List<ReleaseRow>

    @Query(
        "SELECT e.contentId AS contentId, c.title AS title, c.posterUrl AS posterUrl, e.sourceId AS sourceId, e.seasonNumber AS seasonNumber, e.number AS number, " +
            "e.title AS episodeTitle, e.publishedAt AS publishedAt, e.airDate AS airDate, e.voiceover AS voiceover, e.voiceoverPublishedAt AS voiceoverPublishedAt, " +
            "e.stillUrl AS stillUrl, e.derived AS derived FROM episode e JOIN content c ON c.id = e.contentId " +
            "WHERE e.publishedAt IS NOT NULL AND e.sourceId IN (SELECT adapterId FROM source WHERE enabled = 1) ORDER BY e.publishedAt DESC LIMIT :n"
    )
    fun latestFlow(n: Int): Flow<List<ReleaseRow>>

    @Query(
        "SELECT e.contentId AS contentId, c.title AS title, c.posterUrl AS posterUrl, e.sourceId AS sourceId, e.seasonNumber AS seasonNumber, e.number AS number, " +
            "e.title AS episodeTitle, e.publishedAt AS publishedAt, e.airDate AS airDate, e.voiceover AS voiceover, e.voiceoverPublishedAt AS voiceoverPublishedAt, " +
            "e.stillUrl AS stillUrl, e.derived AS derived FROM episode e JOIN content c ON c.id = e.contentId " +
            "WHERE e.airDate IS NOT NULL AND e.airDate > :today AND e.sourceId IN (SELECT adapterId FROM source WHERE enabled = 1) ORDER BY e.airDate LIMIT :n"
    )
    suspend fun upcoming(today: String, n: Int): List<ReleaseRow>
}

@Dao
interface UserDao {
    @Insert suspend fun addHistory(h: WatchHistoryEntity)
    @Query("SELECT c.* FROM content c JOIN (SELECT contentId, MAX(watchedAt) AS t FROM watch_history GROUP BY contentId) h ON h.contentId = c.id ORDER BY h.t DESC LIMIT :n")
    fun history(n: Int): Flow<List<ContentEntity>>
    @Query("DELETE FROM watch_history") suspend fun clearHistory()
    @Query("UPDATE OR IGNORE library SET contentId = :to WHERE contentId = :from") suspend fun moveLibrary(from: Long, to: Long)
    @Query("UPDATE OR IGNORE watch_progress SET contentId = :to WHERE contentId = :from") suspend fun moveProgress(from: Long, to: Long)
    @Query("UPDATE watch_history SET contentId = :to WHERE contentId = :from") suspend fun moveHistory(from: Long, to: Long)
    @Query("UPDATE OR IGNORE collection_entry SET contentId = :to WHERE contentId = :from") suspend fun moveCollections(from: Long, to: Long)

    @Upsert suspend fun upsertProgress(p: WatchProgressEntity)
    @Query("SELECT * FROM watch_progress WHERE contentId = :id AND seasonNumber = :s AND episodeNumber = :e") suspend fun progress(id: Long, s: Int, e: Int): WatchProgressEntity?
    @Query("SELECT * FROM watch_progress WHERE contentId = :id") fun progressOf(id: Long): Flow<List<WatchProgressEntity>>
    @Query("SELECT p.contentId AS contentId, c.title AS title, c.posterUrl AS posterUrl, p.seasonNumber AS seasonNumber, p.episodeNumber AS episodeNumber, p.positionMs AS positionMs, p.durationMs AS durationMs, p.watched AS watched, p.updatedAt AS updatedAt FROM watch_progress p JOIN content c ON c.id = p.contentId WHERE p.watched = 0 AND p.updatedAt = (SELECT MAX(updatedAt) FROM watch_progress q WHERE q.contentId = p.contentId) ORDER BY p.updatedAt DESC")
    fun continueWatching(): Flow<List<ProgressRow>>
    @Query("SELECT c.* FROM content c WHERE c.id IN (SELECT contentId FROM watch_progress WHERE watched = 1) ORDER BY (SELECT MAX(updatedAt) FROM watch_progress p WHERE p.contentId = c.id) DESC")
    fun watched(): Flow<List<ContentEntity>>

    @Upsert suspend fun addToLibrary(l: LibraryEntity)
    @Query("DELETE FROM library WHERE contentId = :id AND list = :list") suspend fun removeFromLibrary(id: Long, list: String)
    @Query("SELECT c.* FROM library l JOIN content c ON c.id = l.contentId WHERE l.list = :list ORDER BY l.addedAt DESC") fun library(list: String): Flow<List<ContentEntity>>
    @Query("SELECT list FROM library WHERE contentId = :id") fun listsOf(id: Long): Flow<List<String>>
    @Query("SELECT contentId FROM library WHERE list = :list") suspend fun libraryIds(list: String): List<Long>

    @Insert suspend fun insertDownload(d: DownloadEntity): Long
    @Update suspend fun updateDownload(d: DownloadEntity)
    @Query("SELECT * FROM download ORDER BY createdAt DESC") fun downloads(): Flow<List<DownloadEntity>>
    @Query("SELECT * FROM download WHERE id = :id") suspend fun download(id: Long): DownloadEntity?
    @Query("SELECT * FROM download WHERE state IN ('QUEUED','RUNNING','PAUSED') ORDER BY createdAt") suspend fun activeDownloads(): List<DownloadEntity>
    @Query("DELETE FROM download WHERE id = :id") suspend fun deleteDownload(id: Long)

    @Upsert suspend fun saveSearch(s: SearchHistoryEntity)
    @Query("SELECT `query` FROM search_history ORDER BY usedAt DESC LIMIT :n") fun searches(n: Int): Flow<List<String>>
    @Query("DELETE FROM search_history") suspend fun clearSearches()
}
