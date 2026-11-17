package com.example.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * 1. Project Studios Table (`project_studios`)
 * Persists multi-step Project Studio wizard state, script drafts, staged image JSON,
 * EDL video timeline JSON, and optional Google Drive folder binding.
 *
 * Schema matches `AppDatabase.MIGRATION_28_29` 1-to-1.
 */
@Serializable
@Entity(tableName = "project_studios")
data class ProjectStudioEntity(
    @PrimaryKey
    val projectId: String,
    val currentStep: Int = 0,
    val isDirty: Boolean = false,
    val scriptText: String = "",
    val bufferedImagesJson: String = "[]",
    val videoTimelineEdlJson: String = "[]",
    val boundDriveFolderId: String? = null
)

/**
 * 2. Media Asset Queues Table (`media_asset_queues`)
 * Tracks prioritized chunked/partial media asset uploads to Google Drive,
 * SHA-256 integrity checksums, and local file cleanup status.
 *
 * Schema matches `AppDatabase.MIGRATION_28_29` 1-to-1.
 */
@Serializable
@Entity(tableName = "media_asset_queues")
data class MediaAssetQueueEntity(
    @PrimaryKey
    val assetId: String,
    val projectId: String,
    val partIndex: Int = 0,
    val priority: Int = 0,
    val isPartialFile: Boolean = false,
    val remoteDriveFileId: String? = null,
    val localFileDeleted: Boolean = false,
    val sha256Checksum: String,
    val mimeCategory: String,
    val byteSize: Long
)

/**
 * 3. Video Clipboard Snippets Table (`video_clipboard_snippets`)
 * Stores non-destructive local video trim snippets, SHA-256 checksums,
 * selection ordering for EDL assembly, original state JSON snapshots,
 * and Drive backup state.
 *
 * Schema matches `AppDatabase.MIGRATION_28_29` 1-to-1.
 */
@Serializable
@Entity(tableName = "video_clipboard_snippets")
data class VideoClipboardSnippetEntity(
    @PrimaryKey
    val snippetId: String,
    val projectId: String,
    val sourceVideoId: String,
    val localClipPath: String,
    val startMs: Long,
    val endMs: Long,
    val durationMs: Long = (endMs - startMs).coerceAtLeast(0L),
    val sha256Checksum: String,
    val isSelected: Boolean = false,
    val selectionOrderIndex: Int = 0,
    val originalStateJson: String = "{}",
    val isSavedToDrive: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)
