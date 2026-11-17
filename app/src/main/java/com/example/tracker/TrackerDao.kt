package com.example.tracker

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface TrackerDao {

    // -------------------------------------------------------------------------
    // Tracker Definitions
    // -------------------------------------------------------------------------
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDefinition(definition: TrackerDefinitionEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDefinitions(definitions: List<TrackerDefinitionEntity>): List<Long>

    @Query("SELECT * FROM tracker_definitions ORDER BY createdAt DESC, trackerId DESC")
    fun observeDefinitions(): Flow<List<TrackerDefinitionEntity>>

    @Query("SELECT * FROM tracker_definitions ORDER BY createdAt DESC, trackerId DESC")
    suspend fun getAllDefinitionsOnce(): List<TrackerDefinitionEntity>

    @Query("SELECT * FROM tracker_definitions WHERE trackerId = :trackerId LIMIT 1")
    suspend fun getDefinitionById(trackerId: Long): TrackerDefinitionEntity?

    @Query(
        """
        SELECT * FROM tracker_definitions
        WHERE LOWER(TRIM(name)) = LOWER(TRIM(:name))
        LIMIT 1
        """
    )
    suspend fun findDefinitionByName(name: String): TrackerDefinitionEntity?

    @Query(
        """
        SELECT * FROM tracker_definitions
        WHERE customWakeTrigger != '' AND LOWER(TRIM(customWakeTrigger)) = LOWER(TRIM(:phrase))
        LIMIT 1
        """
    )
    suspend fun findDefinitionByWakeTrigger(phrase: String): TrackerDefinitionEntity?

    @Query("DELETE FROM tracker_definitions WHERE trackerId = :trackerId")
    suspend fun deleteDefinitionById(trackerId: Long)

    // -------------------------------------------------------------------------
    // Tracker Entries
    // -------------------------------------------------------------------------
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEntry(entry: TrackerEntryEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEntries(entries: List<TrackerEntryEntity>): List<Long>

    @Query("SELECT * FROM tracker_entries ORDER BY recordedAt DESC, entryId DESC LIMIT :limit")
    fun observeRecentEntries(limit: Int = 100): Flow<List<TrackerEntryEntity>>

    @Query("SELECT * FROM tracker_entries ORDER BY recordedAt DESC, entryId DESC")
    suspend fun getAllEntriesOnce(): List<TrackerEntryEntity>

    @Query(
        """
        SELECT * FROM tracker_entries
        WHERE trackerId = :trackerId
        ORDER BY recordedAt DESC, entryId DESC
        """
    )
    fun observeEntriesForTracker(trackerId: Long): Flow<List<TrackerEntryEntity>>

    @Query(
        """
        SELECT * FROM tracker_entries
        WHERE trackerId = :trackerId
        ORDER BY recordedAt DESC, entryId DESC
        """
    )
    suspend fun getEntriesForTrackerOnce(trackerId: Long): List<TrackerEntryEntity>

    @Query("DELETE FROM tracker_entries WHERE trackerId = :trackerId")
    suspend fun deleteEntriesForTracker(trackerId: Long)

    @Query("DELETE FROM tracker_entries WHERE entryId = :entryId")
    suspend fun deleteEntryById(entryId: Long)

    // -------------------------------------------------------------------------
    // Scheduled Tasks (Alarms, Timers, Reminders, Meetings, Schedules, Notes)
    // -------------------------------------------------------------------------
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertScheduledTask(task: ScheduledTaskEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertScheduledTasks(tasks: List<ScheduledTaskEntity>): List<Long>

    @Update
    suspend fun updateScheduledTask(task: ScheduledTaskEntity)

    @Query("SELECT * FROM scheduled_tasks ORDER BY isCompleted ASC, triggerAtEpochMs ASC, taskId DESC")
    fun observeScheduledTasks(): Flow<List<ScheduledTaskEntity>>

    @Query("SELECT * FROM scheduled_tasks WHERE isCompleted = 0 ORDER BY triggerAtEpochMs ASC")
    fun observeActiveScheduledTasks(): Flow<List<ScheduledTaskEntity>>

    @Query("SELECT * FROM scheduled_tasks ORDER BY triggerAtEpochMs ASC, taskId DESC")
    suspend fun getAllScheduledTasksOnce(): List<ScheduledTaskEntity>

    @Query("UPDATE scheduled_tasks SET isCompleted = :completed WHERE taskId = :taskId")
    suspend fun setTaskCompleted(taskId: Long, completed: Boolean)

    @Query("DELETE FROM scheduled_tasks WHERE taskId = :taskId")
    suspend fun deleteScheduledTaskById(taskId: Long)

    // -------------------------------------------------------------------------
    // Tracked Asset Records (Product UPCs, Services, Coupons, Subscriptions)
    // -------------------------------------------------------------------------
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTrackedAsset(record: TrackedAssetRecordEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTrackedAssets(records: List<TrackedAssetRecordEntity>): List<Long>

    @Query(
        """
        SELECT * FROM tracked_asset_records
        ORDER BY CASE WHEN renewalOrExpiryEpochMs IS NULL THEN 1 ELSE 0 END ASC,
                 renewalOrExpiryEpochMs ASC,
                 recordId DESC
        """
    )
    fun observeTrackedAssets(): Flow<List<TrackedAssetRecordEntity>>

    @Query(
        """
        SELECT * FROM tracked_asset_records
        ORDER BY CASE WHEN renewalOrExpiryEpochMs IS NULL THEN 1 ELSE 0 END ASC,
                 renewalOrExpiryEpochMs ASC,
                 recordId DESC
        """
    )
    suspend fun getAllTrackedAssetsOnce(): List<TrackedAssetRecordEntity>

    @Query("DELETE FROM tracked_asset_records WHERE recordId = :recordId")
    suspend fun deleteTrackedAssetById(recordId: Long)

    // -------------------------------------------------------------------------
    // Full Hygiene Reset
    // -------------------------------------------------------------------------
    @Query("DELETE FROM tracker_entries")
    suspend fun clearAllEntries()

    @Query("DELETE FROM tracker_definitions")
    suspend fun clearAllDefinitions()

    @Query("DELETE FROM scheduled_tasks")
    suspend fun clearAllScheduledTasks()

    @Query("DELETE FROM tracked_asset_records")
    suspend fun clearAllTrackedAssets()
}
