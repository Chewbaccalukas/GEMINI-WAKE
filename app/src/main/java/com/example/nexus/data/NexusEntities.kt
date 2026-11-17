package com.example.nexus.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 1. WorkspaceFileEntity (`workspace_files`)
 * Stores in-process Nexus Workspace files (.md, .txt, .csv, .json, .docx, .pdf) with Drive/Docs IDs.
 */
@Entity(
    tableName = "workspace_files",
    indices = [
        Index(value = ["format"]),
        Index(value = ["isPinned"]),
        Index(value = ["updatedAt"]),
        Index(value = ["syncStatus"])
    ]
)
data class WorkspaceFileEntity(
    @PrimaryKey
    val id: String,
    val name: String,
    val format: String,
    val mimeType: String,
    val content: String,
    val tagsCsv: String = "",
    val isPinned: Boolean = false,
    val driveFileId: String? = null,
    val googleDocId: String? = null,
    val syncStatus: String = "PENDING",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

/**
 * 2. FileVersionEntity (`file_versions`)
 * Immutable revision snapshots linked to `workspace_files` for instant diff & restore.
 */
@Entity(
    tableName = "file_versions",
    indices = [
        Index(value = ["fileId"]),
        Index(value = ["createdAt"]),
        Index(value = ["fileId", "versionNumber"], unique = true)
    ]
)
data class FileVersionEntity(
    @PrimaryKey(autoGenerate = true)
    val versionId: Long = 0L,
    val fileId: String,
    val versionNumber: Int,
    val snapshotContent: String,
    val summary: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

/**
 * 3. ChatThreadMessageEntity (`chat_thread_messages`)
 * In-process multi-channel synced chat/audio turns (`#multi-gemini-sync`, `#audio-bridge-feed`).
 */
@Entity(
    tableName = "chat_thread_messages",
    indices = [
        Index(value = ["threadId"]),
        Index(value = ["channel"]),
        Index(value = ["syncStatus"]),
        Index(value = ["timestampMs"])
    ]
)
data class ChatThreadMessageEntity(
    @PrimaryKey
    val messageId: String,
    val threadId: String = "multi_gemini_sync",
    val channel: String = "#multi-gemini-sync",
    val role: String,
    val content: String,
    val firestorePath: String? = null,
    val fileId: String? = null,
    val audioStreamUri: String? = null,
    val syncStatus: String = "PENDING",
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * 4. TaskAndNoteEntity (`tasks_and_notes`)
 * Unified workspace tasks and hardware-backed AES-256-GCM encrypted Vault notes.
 */
@Entity(
    tableName = "tasks_and_notes",
    indices = [
        Index(value = ["itemType"]),
        Index(value = ["isCompleted"]),
        Index(value = ["updatedAt"])
    ]
)
data class TaskAndNoteEntity(
    @PrimaryKey
    val itemId: String,
    val itemType: String,
    val title: String,
    val plainContent: String = "",
    val encryptedPayloadBase64: String? = null,
    val isEncrypted: Boolean = false,
    val isCompleted: Boolean = false,
    val priority: String = "NORMAL",
    val syncStatus: String = "PENDING",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
) {
    companion object {
        const val TYPE_TASK = "TASK"
        const val TYPE_VAULT_NOTE = "VAULT_NOTE"
    }
}

/**
 * 5. SyncQueueOperationEntity (`sync_queue_operations`)
 * Durable offline outbox drained by BridgeSyncWorker (`[WM-02]`) with exponential backoff.
 */
@Entity(
    tableName = "sync_queue_operations",
    indices = [
        Index(value = ["status"]),
        Index(value = ["nextRetryEpochMs"]),
        Index(value = ["targetEntityId"])
    ]
)
data class SyncQueueOperationEntity(
    @PrimaryKey(autoGenerate = true)
    val opId: Long = 0L,
    val operationType: String,
    val targetEntityId: String,
    val payloadJson: String,
    val attemptCount: Int = 0,
    val status: String = STATUS_QUEUED,
    val lastError: String? = null,
    val nextRetryEpochMs: Long = 0L,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
) {
    companion object {
        const val STATUS_QUEUED = "QUEUED"
        const val STATUS_PROCESSING = "PROCESSING"
        const val STATUS_COMPLETED = "COMPLETED"
        const val STATUS_FAILED = "FAILED"

        const val OP_FIRESTORE_THREAD_SYNC = "FIRESTORE_THREAD_SYNC"
        const val OP_DRIVE_MULTIPART_BACKUP = "DRIVE_MULTIPART_BACKUP"
        const val OP_DOCS_AST_EXPORT = "DOCS_AST_EXPORT"
    }
}

/**
 * 6. DiagnosticLogEntity (`diagnostic_logs`)
 * Structured subsystem telemetry exportable to PDF, CSV, or JSON via MultiFormatAndCryptoEngine.
 */
@Entity(
    tableName = "diagnostic_logs",
    indices = [
        Index(value = ["subsystem"]),
        Index(value = ["level"]),
        Index(value = ["timestampMs"])
    ]
)
data class DiagnosticLogEntity(
    @PrimaryKey(autoGenerate = true)
    val logId: Long = 0L,
    val subsystem: String,
    val level: String,
    val eventTag: String,
    val message: String,
    val timestampMs: Long = System.currentTimeMillis()
)
