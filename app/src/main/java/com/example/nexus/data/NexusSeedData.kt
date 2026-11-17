package com.example.nexus.data

import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Deterministic idempotent starter seed payloads for Gemi v26.0 Nexus Workspace
 * (`note20_pipeline_metrics.csv`, `gemi_nexus_brief.md`, starter tasks, and starter Vault note).
 */
object NexusSeedData {

    const val FILE_ID_METRICS_CSV = "seed_note20_pipeline_metrics_csv"
    const val FILE_NAME_METRICS_CSV = "note20_pipeline_metrics.csv"

    const val FILE_ID_NEXUS_BRIEF_MD = "seed_gemi_nexus_brief_md"
    const val FILE_NAME_NEXUS_BRIEF_MD = "gemi_nexus_brief.md"

    const val TASK_ID_VERIFY_SCO = "seed_task_verify_note20_sco"
    const val TASK_ID_DRIVE_SYNC = "seed_task_drive_backup"
    const val NOTE_ID_STARTER_VAULT = "seed_vault_note_welcome"

    val METRICS_CSV_CONTENT = """
        subsystem,metric,value,unit,device_target,status
        WakeWordVoiceService,handoff_latency_ms,18,ms,SM-N981U,OPTIMAL
        LocalKeywordSpotterEngine,acoustic_bins,16,bins,SM-N981U,ACTIVE
        SpeechRecognitionCoordinator,silence_window_ms,3800,ms,SM-N981U,VERIFIED
        SpeechRecognitionCoordinator,bt_sco_settle_ms,250,ms,SM-N981U,VERIFIED
        StreamingVoicePlayer,pcm_sample_rate_hz,24000,Hz,SM-N981U,FENRIR_READY
        ChatMemoryBufferManager,hot_ram_window,30,messages,SM-N981U,LOCKED
    """.trimIndent()

    val NEXUS_BRIEF_MD_CONTENT = """
        # Gemi v26.0 — Floating Nexus Workspace Brief
        
        Welcome to **Gemi** on the **Samsung Galaxy Note 20 5G (SM-N981U)**.
        
        ## Active Capabilities
        - **In-Process Workspace**: Edit `.md`, `.txt`, `.csv`, `.json`, and `.docx` files with instant version snapshots and paginated A4 PDF export.
        - **Unified Voice Dictation**: Tap the mic in the File Editor or Vault Notes to dictate via the single `SpeechRecognitionCoordinator` without microphone conflicts.
        - **Optional Hardware Vault**: AES-256-GCM AndroidKeyStore encryption with optional Samsung One UI Biometric, PBKDF2 PIN, and RFC 6238 TOTP protection.
        - **Hybrid Cloud Bridge**: Offline-first Room queue (`[WM-02]`) syncing to Google Drive v3, Google Docs v1 AST, and Cloud Firestore.
    """.trimIndent()

    fun buildStarterFiles(nowMs: Long = System.currentTimeMillis()): List<WorkspaceFileEntity> = listOf(
        WorkspaceFileEntity(
            id = FILE_ID_NEXUS_BRIEF_MD,
            name = FILE_NAME_NEXUS_BRIEF_MD,
            format = "md",
            mimeType = "text/markdown",
            content = NEXUS_BRIEF_MD_CONTENT,
            tagsCsv = "gemi,nexus,note20",
            isPinned = true,
            driveFileId = null,
            googleDocId = null,
            syncStatus = "LOCAL_SEED",
            createdAt = nowMs,
            updatedAt = nowMs
        ),
        WorkspaceFileEntity(
            id = FILE_ID_METRICS_CSV,
            name = FILE_NAME_METRICS_CSV,
            format = "csv",
            mimeType = "text/csv",
            content = METRICS_CSV_CONTENT,
            tagsCsv = "metrics,audio,note20",
            isPinned = true,
            driveFileId = null,
            googleDocId = null,
            syncStatus = "LOCAL_SEED",
            createdAt = nowMs + 1L,
            updatedAt = nowMs + 1L
        )
    )

    fun buildStarterTasksAndNotes(nowMs: Long = System.currentTimeMillis()): List<TaskAndNoteEntity> = listOf(
        TaskAndNoteEntity(
            itemId = TASK_ID_VERIFY_SCO,
            itemType = TaskAndNoteEntity.TYPE_TASK,
            title = "Review Note 20 5G voice & S-Pen workspace posture",
            plainContent = "Confirm edge-docked pill expands into 3-detent sheet or clamped floating window.",
            encryptedPayloadBase64 = null,
            isEncrypted = false,
            isCompleted = false,
            priority = "HIGH",
            syncStatus = "LOCAL_SEED",
            createdAt = nowMs,
            updatedAt = nowMs
        ),
        TaskAndNoteEntity(
            itemId = TASK_ID_DRIVE_SYNC,
            itemType = TaskAndNoteEntity.TYPE_TASK,
            title = "Optional: Connect Google Drive & Docs in Settings or Sync tab",
            plainContent = "Enable multipart file backups and Google Docs AST round-trip export.",
            encryptedPayloadBase64 = null,
            isEncrypted = false,
            isCompleted = false,
            priority = "NORMAL",
            syncStatus = "LOCAL_SEED",
            createdAt = nowMs + 1L,
            updatedAt = nowMs + 1L
        ),
        TaskAndNoteEntity(
            itemId = NOTE_ID_STARTER_VAULT,
            itemType = TaskAndNoteEntity.TYPE_VAULT_NOTE,
            title = "Gemi Hardware Vault Quickstart",
            plainContent = "Vault notes can be encrypted at rest with AndroidKeyStore AES-256-GCM. Enable optional Biometric, PIN, or TOTP lock anytime in Settings.",
            encryptedPayloadBase64 = null,
            isEncrypted = false,
            isCompleted = false,
            priority = "NORMAL",
            syncStatus = "LOCAL_SEED",
            createdAt = nowMs + 2L,
            updatedAt = nowMs + 2L
        )
    )

    /**
     * Executes idempotent SQL seeding directly on [SupportSQLiteDatabase] during `MIGRATION_24_25`
     * or database creation so existing user chats and wake words are never modified.
     */
    fun seedSqlIdempotently(db: SupportSQLiteDatabase, nowMs: Long = System.currentTimeMillis()) {
        for (file in buildStarterFiles(nowMs)) {
            db.execSQL(
                """
                INSERT OR IGNORE INTO `workspace_files`
                (`id`, `name`, `format`, `mimeType`, `content`, `tagsCsv`, `isPinned`, `driveFileId`, `googleDocId`, `syncStatus`, `createdAt`, `updatedAt`)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                arrayOf<Any?>(
                    file.id,
                    file.name,
                    file.format,
                    file.mimeType,
                    file.content,
                    file.tagsCsv,
                    if (file.isPinned) 1 else 0,
                    file.driveFileId,
                    file.googleDocId,
                    file.syncStatus,
                    file.createdAt,
                    file.updatedAt
                )
            )
            db.execSQL(
                """
                INSERT INTO `file_versions`
                (`fileId`, `versionNumber`, `snapshotContent`, `summary`, `createdAt`)
                SELECT ?, 1, ?, 'Initial Gemi v26.0 seed snapshot', ?
                WHERE NOT EXISTS (
                    SELECT 1 FROM `file_versions`
                    WHERE `fileId` = ? AND `versionNumber` = 1
                )
                """.trimIndent(),
                arrayOf<Any?>(file.id, file.content, file.createdAt, file.id)
            )
        }

        for (item in buildStarterTasksAndNotes(nowMs)) {
            db.execSQL(
                """
                INSERT OR IGNORE INTO `tasks_and_notes`
                (`itemId`, `itemType`, `title`, `plainContent`, `encryptedPayloadBase64`, `isEncrypted`, `isCompleted`, `priority`, `syncStatus`, `createdAt`, `updatedAt`)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                arrayOf<Any?>(
                    item.itemId,
                    item.itemType,
                    item.title,
                    item.plainContent,
                    item.encryptedPayloadBase64,
                    if (item.isEncrypted) 1 else 0,
                    if (item.isCompleted) 1 else 0,
                    item.priority,
                    item.syncStatus,
                    item.createdAt,
                    item.updatedAt
                )
            )
        }

        db.execSQL(
            """
            INSERT INTO `diagnostic_logs` (`subsystem`, `level`, `eventTag`, `message`, `timestampMs`)
            SELECT 'NEXUS_WORKSPACE', 'INFO', 'SCHEMA_V25_READY', 'Nexus Workspace Suite v26.0 tables initialized idempotently.', ?
            WHERE NOT EXISTS (SELECT 1 FROM `diagnostic_logs` WHERE `eventTag` = 'SCHEMA_V25_READY')
            """.trimIndent(),
            arrayOf<Any?>(nowMs)
        )
    }
}
