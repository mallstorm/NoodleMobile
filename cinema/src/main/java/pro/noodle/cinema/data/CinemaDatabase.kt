package pro.noodle.cinema.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration

@Database(
    version = 1, exportSchema = true,
    entities = [
        AdapterEntity::class, SourceEntity::class, ContentEntity::class, ContentFts::class, SourceContentEntity::class,
        ExternalIdEntity::class, CategoryEntity::class, SourceCategoryEntity::class, GenreEntity::class,
        ContentCategoryCrossRef::class, ContentGenreCrossRef::class, ClassificationEntity::class,
        SeasonEntity::class, EpisodeEntity::class, AudioTrackEntity::class, PlaybackOptionEntity::class,
        RatingEntity::class, WatchHistoryEntity::class, WatchProgressEntity::class, LibraryEntity::class,
        DownloadEntity::class, SyncStateEntity::class, CollectionEntryEntity::class, SearchHistoryEntity::class,
    ],
)
abstract class CinemaDatabase : RoomDatabase() {
    abstract fun content(): ContentDao
    abstract fun sources(): SourceDao
    abstract fun taxonomy(): TaxonomyDao
    abstract fun series(): SeriesDao
    abstract fun user(): UserDao

    companion object {
        /** Add every schema change here; destructive migration is never enabled (user data must survive updates). */
        val MIGRATIONS: Array<Migration> = emptyArray()

        fun open(context: Context): CinemaDatabase =
            Room.databaseBuilder(context.applicationContext, CinemaDatabase::class.java, "cinema.db")
                .addMigrations(*MIGRATIONS)
                .build()
    }
}
