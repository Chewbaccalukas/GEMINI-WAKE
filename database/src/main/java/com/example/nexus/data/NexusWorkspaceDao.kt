package com.example.nexus.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface NexusWorkspaceDao {

    // =========================================================================
    // 1. Workspace Files (`workspace_files`)
    // =========================================================================
    @Query("SELECT * FROM workspace_files ORDER BY isPinned DESC, updatedAt DESC")
    fun observeAllWorkspaceFiles(): Flow<List<WorkspaceFileEntity>>

    @Query("SELECT * FROM workspace_files ORDER BY isPinned DESC, updatedAt DESC")
    suspend fun getAllWorkspaceFilesSync(): List<WorkspaceFileEntity>

    @Query("SELECT * FROM workspace_files WHERE id = :fileId LIMIT 1")
    suspend fun getWorkspaceFileById(fileId: String): WorkspaceFileEntity?

    @Query("SELECT * FROM workspace_files WHERE LOWER(name) = LOWER(:name) LIMIT 1")
    suspend fun getWorkspaceFileByName(name: String): WorkspaceFileEntity?

    @Query("SELECT * FROM workspace_files WHERE name LIKE '%' || :query || '%' OR content LIKE '%' || :query || '%' OR tagsCsv LIKE '%' || :query || '%' ORDER BY isPinned DESC, updatedAt DESC")
    suspend fun searchWorkspaceFiles(query: String): List<WorkspaceFileEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWorkspaceFile(file: WorkspaceFileEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertWorkspaceFileIgnore(file: WorkspaceFileEntity): Long

    @Update
    suspend fun updateWorkspaceFile(file: WorkspaceFileEntity)

    @Query("DELETE FROM workspace_files WHERE id = :fileId")
    suspend fun deleteWorkspaceFileById(fileId: String)

    // =========================================================================
    // 2. File Versions (`file_versions`)
    // =========================================================================
    @Query("SELECT * FROM file_versions WHERE fileId = :fileId ORDER BY versionNumber DESC, createdAt DESC")
    fun observeVersionsForFile(fileId: String): Flow<List<FileVersionEntity>>

    @Query("SELECT * FROM file_versions WHERE fileId = :fileId ORDER BY versionNumber DESC, createdAt DESC")
    suspend fun getVersionsForFileSync(fileId: String): List<FileVersionEntity>

    @Query("SELECT COALESCE(MAX(versionNumber), 0) FROM file_versions WHERE fileId = :fileId")
    suspend fun getMaxVersionNumberForFile(fileId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFileVersion(version: FileVersionEntity): Long

    @Query("DELETE FROM file_versions WHERE fileId = :fileId")
    suspend fun deleteVersionsForFile(fileId: String)

    // =========================================================================
    // 3. Chat Thread Messages (`chat_thread_messages`)
    // =========================================================================
    @Query("SELECT * FROM chat_thread_messages WHERE threadId = :threadId ORDER BY timestampMs ASC")
    fun observeThreadMessages(threadId: String = "multi_gemini_sync"): Flow<List<ChatThreadMessageEntity>>

    @Query("SELECT * FROM chat_thread_messages ORDER BY timestampMs DESC LIMIT :limit")
    fun observeRecentThreadMessages(limit: Int = 50): Flow<List<ChatThreadMessageEntity>>

    @Query("SELECT * FROM chat_thread_messages WHERE threadId = :threadId ORDER BY timestampMs ASC")
    suspend fun getThreadMessagesSync(threadId: String = "multi_gemini_sync"): List<ChatThreadMessageEntity>

    @Query("SELECT * FROM chat_thread_messages WHERE syncStatus != 'SYNCED' ORDER BY timestampMs ASC")
    suspend fun getUnsyncedThreadMessages(): List<ChatThreadMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertThreadMessage(message: ChatThreadMessageEntity)

    @Query("UPDATE chat_thread_messages SET syncStatus = :status, firestorePath = COALESCE(:firestorePath, firestorePath) WHERE messageId = :messageId")
    suspend fun updateThreadMessageSyncStatus(messageId: String, status: String, firestorePath: String? = null)

    // =========================================================================
    // 4. Tasks & Encrypted Vault Notes (`tasks_and_notes`)
    // =========================================================================
    @Query("SELECT * FROM tasks_and_notes ORDER BY isCompleted ASC, updatedAt DESC")
    fun observeAllTasksAndNotes(): Flow<List<TaskAndNoteEntity>>

    @Query("SELECT * FROM tasks_and_notes WHERE itemType = :itemType ORDER BY isCompleted ASC, updatedAt DESC")
    fun observeItemsByType(itemType: String): Flow<List<TaskAndNoteEntity>>

    @Query("SELECT * FROM tasks_and_notes ORDER BY isCompleted ASC, updatedAt DESC")
    suspend fun getAllTasksAndNotesSync(): List<TaskAndNoteEntity>

    @Query("SELECT * FROM tasks_and_notes WHERE itemId = :itemId LIMIT 1")
    suspend fun getTaskOrNoteById(itemId: String): TaskAndNoteEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTaskOrNote(item: TaskAndNoteEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTaskOrNoteIgnore(item: TaskAndNoteEntity): Long

    @Query("DELETE FROM tasks_and_notes WHERE itemId = :itemId")
    suspend fun deleteTaskOrNoteById(itemId: String)

    // =========================================================================
    // 5. Offline Sync Queue (`sync_queue_operations`)
    // =========================================================================
    @Query("SELECT * FROM sync_queue_operations WHERE status IN ('QUEUED', 'FAILED') ORDER BY createdAt ASC")
    fun observePendingSyncOperations(): Flow<List<SyncQueueOperationEntity>>

    @Query("SELECT COUNT(*) FROM sync_queue_operations WHERE status IN ('QUEUED', 'FAILED')")
    fun observePendingSyncCount(): Flow<Int>

    @Query("SELECT * FROM sync_queue_operations WHERE status IN ('QUEUED', 'FAILED') AND nextRetryEpochMs <= :nowEpochMs ORDER BY createdAt ASC LIMIT :limit")
    suspend fun getReadySyncOperations(nowEpochMs: Long = System.currentTimeMillis(), limit: Int = 50): List<SyncQueueOperationEntity>

    @Query("SELECT * FROM sync_queue_operations ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getAllSyncOperationsSync(limit: Int = 100): List<SyncQueueOperationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun enqueueSyncOperation(op: SyncQueueOperationEntity): Long

    @Update
    suspend fun updateSyncOperation(op: SyncQueueOperationEntity)

    @Query("DELETE FROM sync_queue_operations WHERE status = 'COMPLETED'")
    suspend fun pruneCompletedSyncOperations()

    // =========================================================================
    // 6. Diagnostic Logs (`diagnostic_logs`)
    // =========================================================================
    @Query("SELECT * FROM diagnostic_logs ORDER BY timestampMs DESC LIMIT :limit")
    fun observeDiagnosticLogs(limit: Int = 200): Flow<List<DiagnosticLogEntity>>

    @Query("SELECT * FROM diagnostic_logs ORDER BY timestampMs DESC LIMIT :limit")
    suspend fun getDiagnosticLogsSync(limit: Int = 500): List<DiagnosticLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDiagnosticLog(log: DiagnosticLogEntity): Long

    @Query("DELETE FROM diagnostic_logs")
    suspend fun clearDiagnosticLogs()
}
