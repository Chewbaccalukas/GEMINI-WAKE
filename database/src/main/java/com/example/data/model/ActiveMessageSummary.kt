package com.example.data.model

import androidx.room.ColumnInfo

/**
 * Lightweight Room projection DTO for reactive list/statistics queries (such as
 * `MessageDao.observeActiveMessagesSince`) that avoids `SELECT *` and prevents
 * `android.database.sqlite.SQLiteBlobTooBigException: Row too big to fit into CursorWindow`.
 *
 * Selects only essential message metadata and a bounded 500-character preview
 * (`SUBSTR(content, 1, 500)`) alongside `LENGTH(content)` so the entire reactive result set
 * fits comfortably inside Android's 2 MB SQLite `CursorWindow`.
 */
data class ActiveMessageSummary(
    @ColumnInfo(name = "id")
    val id: Long,

    @ColumnInfo(name = "chatId")
    val chatId: Long,

    @ColumnInfo(name = "sender")
    val sender: String,

    @ColumnInfo(name = "contentPreview")
    val contentPreview: String = "",

    @ColumnInfo(name = "contentLength")
    val contentLength: Int = 0,

    @ColumnInfo(name = "timestamp")
    val timestamp: Long,

    @ColumnInfo(name = "triggeredByWakeWord")
    val triggeredByWakeWord: Boolean = false,

    @ColumnInfo(name = "attachmentName")
    val attachmentName: String? = null,

    @ColumnInfo(name = "attachmentMimeType")
    val attachmentMimeType: String? = null,

    @ColumnInfo(name = "attachmentSizeBytes")
    val attachmentSizeBytes: Long? = null,

    @ColumnInfo(name = "updatedAt")
    val updatedAt: Long = timestamp,

    @ColumnInfo(name = "syncStatus")
    val syncStatus: String = SyncStatus.PENDING,

    @ColumnInfo(name = "isDeleted")
    val isDeleted: Boolean = false
) {
    /**
     * True if the underlying message row had more than [PREVIEW_MAX_CHARS] characters in SQLite
     * or contains an offloaded file payload marker.
     */
    val isTruncatedOrOffloaded: Boolean
        get() = contentLength > PREVIEW_MAX_CHARS ||
            MessagePayloadOffloadManager.hasOffloadMarker(contentPreview)

    /**
     * Converts this lightweight summary into a bounded [ChatMessage] suitable for analytics,
     * wake-session bucket calculations, heatmaps, and preview cards without loading oversized blobs.
     */
    fun toSummaryChatMessage(): ChatMessage = ChatMessage(
        id = id,
        chatId = chatId,
        sender = sender,
        content = MessagePayloadOffloadManager.stripOffloadMarkerForPreview(contentPreview),
        timestamp = timestamp,
        triggeredByWakeWord = triggeredByWakeWord,
        attachmentName = attachmentName,
        attachmentMimeType = attachmentMimeType,
        attachmentSizeBytes = attachmentSizeBytes,
        updatedAt = updatedAt,
        syncStatus = syncStatus,
        isDeleted = isDeleted
    )

    companion object {
        const val PREVIEW_MAX_CHARS = 500
        const val DEFAULT_ACTIVE_SUMMARY_LIMIT = 5000
    }
}

/**
 * Lightweight row metadata returned when scanning for oversized rows (`LENGTH(content) > threshold`)
 * during the startup crash-loop recovery guard without reading the oversized column into a `CursorWindow`.
 */
data class OversizedMessageRowInfo(
    @ColumnInfo(name = "id")
    val id: Long,

    @ColumnInfo(name = "chatId")
    val chatId: Long,

    @ColumnInfo(name = "contentLength")
    val contentLength: Int,

    @ColumnInfo(name = "attachmentUriLength")
    val attachmentUriLength: Int = 0,

    @ColumnInfo(name = "audioTrackUriLength")
    val audioTrackUriLength: Int = 0
)
