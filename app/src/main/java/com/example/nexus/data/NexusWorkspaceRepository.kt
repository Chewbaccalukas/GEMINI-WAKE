package com.example.nexus.data

import android.content.Context
import com.example.security.VaultSessionManager
import kotlinx.coroutines.flow.Flow
import org.json.JSONObject
import java.util.UUID

/**
 * Unified repository managing the 6 Nexus Workspace Room tables (`workspace_files`,
 * `file_versions`, `chat_thread_messages`, `tasks_and_notes`, `sync_queue_operations`,
 * and `diagnostic_logs`) with hardware-backed AES-256-GCM Vault encryption and offline queue hooks.
 */
class NexusWorkspaceRepository(
    private val context: Context,
    private val dao: NexusWorkspaceDao
) {

    val workspaceFiles: Flow<List<WorkspaceFileEntity>> = dao.observeAllWorkspaceFiles()
    val tasksAndNotes: Flow<List<TaskAndNoteEntity>> = dao.observeAllTasksAndNotes()
    val pendingSyncOperations: Flow<List<SyncQueueOperationEntity>> = dao.observePendingSyncOperations()
    val pendingSyncCount: Flow<Int> = dao.observePendingSyncCount()
    val diagnosticLogs: Flow<List<DiagnosticLogEntity>> = dao.observeDiagnosticLogs(200)
    val recentThreadMessages: Flow<List<ChatThreadMessageEntity>> = dao.observeRecentThreadMessages(60)

    fun observeVersionsForFile(fileId: String): Flow<List<FileVersionEntity>> =
        dao.observeVersionsForFile(fileId)

    fun observeThreadMessages(threadId: String = "multi_gemini_sync"): Flow<List<ChatThreadMessageEntity>> =
        dao.observeThreadMessages(threadId)

    /**
     * Idempotently ensures starter Nexus files and tasks/Vault notes exist (helpful for fresh
     * in-memory test databases that bypass SQLite open callbacks).
     */
    suspend fun ensureStarterSeedData() {
        val now = System.currentTimeMillis()
        for (file in NexusSeedData.buildStarterFiles(now)) {
            val inserted = dao.insertWorkspaceFileIgnore(file)
            if (inserted != -1L && dao.getMaxVersionNumberForFile(file.id) == 0) {
                dao.insertFileVersion(
                    FileVersionEntity(
                        fileId = file.id,
                        versionNumber = 1,
                        snapshotContent = file.content,
                        summary = "Initial Gemi v26.0 seed snapshot",
                        createdAt = file.createdAt
                    )
                )
            }
        }
        for (item in NexusSeedData.buildStarterTasksAndNotes(now)) {
            dao.insertTaskOrNoteIgnore(item)
        }
    }

    // =========================================================================
    // 1. Workspace Files & Version Snapshots
    // =========================================================================

    suspend fun getAllFilesSync(): List<WorkspaceFileEntity> = dao.getAllWorkspaceFilesSync()

    suspend fun getFileById(fileId: String): WorkspaceFileEntity? = dao.getWorkspaceFileById(fileId)

    suspend fun getFileByName(name: String): WorkspaceFileEntity? = dao.getWorkspaceFileByName(name)

    suspend fun searchFiles(query: String): List<WorkspaceFileEntity> =
        if (query.isBlank()) dao.getAllWorkspaceFilesSync() else dao.searchWorkspaceFiles(query.trim())

    suspend fun saveWorkspaceFile(
        id: String = "file_${UUID.randomUUID()}",
        name: String,
        format: String = inferFormatFromName(name),
        content: String,
        tagsCsv: String = "",
        isPinned: Boolean = false,
        versionSummary: String = "Saved workspace edit"
    ): WorkspaceFileEntity {
        val now = System.currentTimeMillis()
        val existing = dao.getWorkspaceFileById(id) ?: dao.getWorkspaceFileByName(name)
        val resolvedId = existing?.id ?: id
        val cleanFormat = format.lowercase().trimStart('.').ifBlank { inferFormatFromName(name) }
        val entity = WorkspaceFileEntity(
            id = resolvedId,
            name = name.trim().ifBlank { "untitled.$cleanFormat" },
            format = cleanFormat,
            mimeType = mimeTypeForFormat(cleanFormat),
            content = content,
            tagsCsv = tagsCsv.ifBlank { existing?.tagsCsv.orEmpty() },
            isPinned = isPinned || (existing?.isPinned == true),
            driveFileId = existing?.driveFileId,
            googleDocId = existing?.googleDocId,
            syncStatus = "PENDING",
            createdAt = existing?.createdAt ?: now,
            updatedAt = now
        )
        dao.upsertWorkspaceFile(entity)

        val nextVersion = dao.getMaxVersionNumberForFile(resolvedId) + 1
        dao.insertFileVersion(
            FileVersionEntity(
                fileId = resolvedId,
                versionNumber = nextVersion,
                snapshotContent = content,
                summary = versionSummary,
                createdAt = now
            )
        )
        logDiagnostic(
            subsystem = "NEXUS_FILES",
            level = "INFO",
            eventTag = "FILE_SAVED",
            message = "Saved ${entity.name} (v$nextVersion, ${content.length} chars)"
        )
        return entity
    }

    suspend fun toggleFilePin(fileId: String) {
        val existing = dao.getWorkspaceFileById(fileId) ?: return
        dao.upsertWorkspaceFile(
            existing.copy(
                isPinned = !existing.isPinned,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    suspend fun restoreFileVersion(fileId: String, version: FileVersionEntity): WorkspaceFileEntity? {
        val existing = dao.getWorkspaceFileById(fileId) ?: return null
        return saveWorkspaceFile(
            id = existing.id,
            name = existing.name,
            format = existing.format,
            content = version.snapshotContent,
            tagsCsv = existing.tagsCsv,
            isPinned = existing.isPinned,
            versionSummary = "Restored from v${version.versionNumber}"
        )
    }

    suspend fun deleteWorkspaceFile(fileId: String) {
        val existing = dao.getWorkspaceFileById(fileId)
        dao.deleteVersionsForFile(fileId)
        dao.deleteWorkspaceFileById(fileId)
        if (existing != null) {
            logDiagnostic(
                subsystem = "NEXUS_FILES",
                level = "INFO",
                eventTag = "FILE_DELETED",
                message = "Deleted workspace file ${existing.name}"
            )
        }
    }

    suspend fun getVersionsForFileSync(fileId: String): List<FileVersionEntity> =
        dao.getVersionsForFileSync(fileId)

    // =========================================================================
    // 2. Tasks & Hardware-Encrypted Vault Notes
    // =========================================================================

    suspend fun getAllTasksAndNotesSync(): List<TaskAndNoteEntity> = dao.getAllTasksAndNotesSync()

    suspend fun saveTask(
        itemId: String = "task_${UUID.randomUUID()}",
        title: String,
        details: String = "",
        priority: String = "NORMAL",
        isCompleted: Boolean = false
    ): TaskAndNoteEntity {
        val now = System.currentTimeMillis()
        val existing = dao.getTaskOrNoteById(itemId)
        val item = TaskAndNoteEntity(
            itemId = itemId,
            itemType = TaskAndNoteEntity.TYPE_TASK,
            title = title.trim(),
            plainContent = details,
            encryptedPayloadBase64 = null,
            isEncrypted = false,
            isCompleted = isCompleted,
            priority = priority,
            syncStatus = "PENDING",
            createdAt = existing?.createdAt ?: now,
            updatedAt = now
        )
        dao.upsertTaskOrNote(item)
        return item
    }

    suspend fun toggleTaskCompleted(itemId: String): TaskAndNoteEntity? {
        val existing = dao.getTaskOrNoteById(itemId) ?: return null
        val updated = existing.copy(
            isCompleted = !existing.isCompleted,
            updatedAt = System.currentTimeMillis()
        )
        dao.upsertTaskOrNote(updated)
        return updated
    }

    suspend fun saveVaultNote(
        itemId: String = "vault_${UUID.randomUUID()}",
        title: String,
        plainText: String,
        encryptAtRest: Boolean = true,
        priority: String = "NORMAL"
    ): TaskAndNoteEntity {
        val now = System.currentTimeMillis()
        val existing = dao.getTaskOrNoteById(itemId)
        val encryptedB64 = if (encryptAtRest) {
            VaultSessionManager.encryptUtf8ToBase64(context, plainText)
        } else {
            null
        }
        val item = TaskAndNoteEntity(
            itemId = itemId,
            itemType = TaskAndNoteEntity.TYPE_VAULT_NOTE,
            title = title.trim().ifBlank { "Untitled Vault Note" },
            plainContent = if (encryptAtRest) "" else plainText,
            encryptedPayloadBase64 = encryptedB64,
            isEncrypted = encryptAtRest,
            isCompleted = existing?.isCompleted ?: false,
            priority = priority,
            syncStatus = if (encryptAtRest) "VAULT_LOCAL_ENCRYPTED" else "PENDING",
            createdAt = existing?.createdAt ?: now,
            updatedAt = now
        )
        dao.upsertTaskOrNote(item)
        logDiagnostic(
            subsystem = "VAULT_SECURITY",
            level = "INFO",
            eventTag = if (encryptAtRest) "VAULT_NOTE_ENCRYPTED" else "VAULT_NOTE_SAVED",
            message = "Saved Vault note '${item.title}' (AES-256-GCM=$encryptAtRest)"
        )
        return item
    }

    fun readVaultNotePlaintext(note: TaskAndNoteEntity): String {
        val encrypted = note.encryptedPayloadBase64
        if (!note.isEncrypted || encrypted.isNullOrBlank()) {
            return note.plainContent
        }
        return runCatching {
            VaultSessionManager.decryptBase64ToUtf8(context, encrypted)
        }.getOrElse { "[Encrypted AES-256-GCM payload — unlock Vault to view]" }
    }

    suspend fun deleteTaskOrNote(itemId: String) {
        dao.deleteTaskOrNoteById(itemId)
    }

    // =========================================================================
    // 3. In-Process Thread Turns & Offline Sync Outbox (`[WM-02]`)
    // =========================================================================

    suspend fun recordThreadMessageAndEnqueueSync(
        messageId: String,
        role: String,
        content: String,
        channel: String = "#multi-gemini-sync",
        threadId: String = "multi_gemini_sync",
        firestorePath: String? = null,
        fileId: String? = null,
        audioStreamUri: String? = null,
        timestampMs: Long = System.currentTimeMillis()
    ): ChatThreadMessageEntity {
        val entity = ChatThreadMessageEntity(
            messageId = messageId,
            threadId = threadId,
            channel = channel,
            role = role,
            content = content,
            firestorePath = firestorePath,
            fileId = fileId,
            audioStreamUri = audioStreamUri,
            syncStatus = "PENDING",
            timestampMs = timestampMs
        )
        dao.upsertThreadMessage(entity)

        val payload = JSONObject().apply {
            put("messageId", messageId)
            put("threadId", threadId)
            put("channel", channel)
            put("role", role)
            put("content", content)
            put("timestampMs", timestampMs)
            if (!firestorePath.isNullOrBlank()) put("firestorePath", firestorePath)
            if (!fileId.isNullOrBlank()) put("fileId", fileId)
            if (!audioStreamUri.isNullOrBlank()) put("audioStreamUri", audioStreamUri)
        }.toString()

        dao.enqueueSyncOperation(
            SyncQueueOperationEntity(
                operationType = SyncQueueOperationEntity.OP_FIRESTORE_THREAD_SYNC,
                targetEntityId = messageId,
                payloadJson = payload
            )
        )
        return entity
    }

    suspend fun enqueueDriveMultipartBackup(fileId: String): Long {
        val file = dao.getWorkspaceFileById(fileId) ?: return -1L
        val payload = JSONObject().apply {
            put("fileId", file.id)
            put("name", file.name)
            put("mimeType", file.mimeType)
        }.toString()
        val opId = dao.enqueueSyncOperation(
            SyncQueueOperationEntity(
                operationType = SyncQueueOperationEntity.OP_DRIVE_MULTIPART_BACKUP,
                targetEntityId = file.id,
                payloadJson = payload
            )
        )
        logDiagnostic(
            subsystem = "BRIDGE_SYNC",
            level = "INFO",
            eventTag = "WM02_ENQUEUE_DRIVE",
            message = "Queued Drive v3 multipart backup for ${file.name} (opId=$opId)"
        )
        return opId
    }

    suspend fun enqueueGoogleDocsAstExport(fileId: String): Long {
        val file = dao.getWorkspaceFileById(fileId) ?: return -1L
        val payload = JSONObject().apply {
            put("fileId", file.id)
            put("name", file.name)
        }.toString()
        val opId = dao.enqueueSyncOperation(
            SyncQueueOperationEntity(
                operationType = SyncQueueOperationEntity.OP_DOCS_AST_EXPORT,
                targetEntityId = file.id,
                payloadJson = payload
            )
        )
        logDiagnostic(
            subsystem = "BRIDGE_SYNC",
            level = "INFO",
            eventTag = "WM02_ENQUEUE_DOCS",
            message = "Queued Google Docs v1 AST export for ${file.name} (opId=$opId)"
        )
        return opId
    }

    // =========================================================================
    // 4. Diagnostic Logs
    // =========================================================================

    suspend fun logDiagnostic(
        subsystem: String,
        level: String = "INFO",
        eventTag: String,
        message: String
    ) {
        dao.insertDiagnosticLog(
            DiagnosticLogEntity(
                subsystem = subsystem,
                level = level,
                eventTag = eventTag,
                message = message,
                timestampMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun getDiagnosticLogsSync(limit: Int = 500): List<DiagnosticLogEntity> =
        dao.getDiagnosticLogsSync(limit)

    companion object {
        fun inferFormatFromName(name: String): String {
            val ext = name.substringAfterLast('.', "").lowercase().trim()
            return when (ext) {
                "md", "markdown" -> "md"
                "csv" -> "csv"
                "json" -> "json"
                "docx" -> "docx"
                "pdf" -> "pdf"
                else -> "txt"
            }
        }

        fun mimeTypeForFormat(format: String): String = when (format.lowercase()) {
            "md" -> "text/markdown"
            "csv" -> "text/csv"
            "json" -> "application/json"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "pdf" -> "application/pdf"
            else -> "text/plain"
        }
    }
}
