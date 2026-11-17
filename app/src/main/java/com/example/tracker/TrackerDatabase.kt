package com.example.tracker

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Persistent Offline Room database for the Programmable Voice Data Tracker,
 * Scheduled Alarms/Timers/Reminders/Meetings/Notes, and Multimodal UPC/Coupon/Subscription
 * Asset Inspector (`com.example.tracker`).
 *
 * Isolated from [com.example.data.db.AppDatabase] (just like [com.example.data.db.GemiLocalDatabase])
 * so `AppDatabase` preserves its exact schema version invariant while `TrackerDatabase` provides
 * dedicated non-destructive SQLite migrations (`MIGRATION_1_2`).
 */
@Database(
    entities = [
        TrackerDefinitionEntity::class,
        TrackerEntryEntity::class,
        ScheduledTaskEntity::class,
        TrackedAssetRecordEntity::class
    ],
    version = 2,
    exportSchema = false
)
@TypeConverters(TrackerTypeConverters::class)
abstract class TrackerDatabase : RoomDatabase() {

    abstract fun trackerDao(): TrackerDao

    companion object {
        const val DATABASE_NAME = "gemi_programmable_tracker.db"

        /**
         * Safe, idempotent migration from v1 (initial tracker definitions + entries)
         * to v2 (adding scheduled_tasks + tracked_asset_records + all indices while
         * preserving existing tracker definitions and entries).
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `tracker_definitions` (
                        `trackerId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `unit` TEXT NOT NULL,
                        `valueType` TEXT NOT NULL,
                        `targetGoal` REAL,
                        `customWakeTrigger` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_tracker_definitions_name` ON `tracker_definitions` (`name`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_tracker_definitions_customWakeTrigger` ON `tracker_definitions` (`customWakeTrigger`)"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `tracker_entries` (
                        `entryId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `trackerId` INTEGER NOT NULL,
                        `numericValue` REAL,
                        `textValue` TEXT NOT NULL,
                        `source` TEXT NOT NULL,
                        `notes` TEXT NOT NULL,
                        `recordedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_tracker_entries_trackerId` ON `tracker_entries` (`trackerId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_tracker_entries_recordedAt` ON `tracker_entries` (`recordedAt`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_tracker_entries_source` ON `tracker_entries` (`source`)"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `scheduled_tasks` (
                        `taskId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `title` TEXT NOT NULL,
                        `category` TEXT NOT NULL,
                        `triggerAtEpochMs` INTEGER NOT NULL,
                        `recurrenceRule` TEXT NOT NULL,
                        `isCritical` INTEGER NOT NULL,
                        `isCompleted` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_scheduled_tasks_category` ON `scheduled_tasks` (`category`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_scheduled_tasks_triggerAtEpochMs` ON `scheduled_tasks` (`triggerAtEpochMs`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_scheduled_tasks_isCompleted` ON `scheduled_tasks` (`isCompleted`)"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `tracked_asset_records` (
                        `recordId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `assetType` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `upcCode` TEXT NOT NULL,
                        `amountOrDiscount` TEXT NOT NULL,
                        `renewalOrExpiryEpochMs` INTEGER,
                        `metadataJson` TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_tracked_asset_records_assetType` ON `tracked_asset_records` (`assetType`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_tracked_asset_records_upcCode` ON `tracked_asset_records` (`upcCode`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_tracked_asset_records_renewalOrExpiryEpochMs` ON `tracked_asset_records` (`renewalOrExpiryEpochMs`)"
                )
            }
        }

        val ALL_MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2)

        @Volatile
        private var INSTANCE: TrackerDatabase? = null

        fun getDatabase(context: Context): TrackerDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext ?: context,
                    TrackerDatabase::class.java,
                    DATABASE_NAME
                )
                    .addMigrations(*ALL_MIGRATIONS)
                    .build()
                    .also { INSTANCE = it }
            }
        }

        fun buildInMemory(
            context: Context,
            allowMainThreadQueries: Boolean = true
        ): TrackerDatabase {
            val builder = Room.inMemoryDatabaseBuilder(
                context.applicationContext ?: context,
                TrackerDatabase::class.java
            ).addMigrations(*ALL_MIGRATIONS)
            if (allowMainThreadQueries) {
                builder.allowMainThreadQueries()
            }
            return builder.build().also { INSTANCE = it }
        }

        fun clearInstanceForTesting() {
            synchronized(this) {
                runCatching { INSTANCE?.close() }
                INSTANCE = null
            }
        }
    }
}
