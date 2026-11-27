package com.example.data.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Room `@Entity` (`chat_cache_messages` table) for the lightweight SQLite Disk Cache
 * (`GemiLocalDatabase` / `AppDatabase`).
 *
 * Stores chat messages evicted from the 30-message active RAM window via FIFO eviction
 * (or cached for offline pagination), including multimodal URI references for images,
 * generated TTS/voice audio tracks, and general file attachments.
 */
@Entity(
    tableName = "chat_cache_messages",
    indices = [
        Index(value = ["chatId", "timestamp"]),
        Index(value = ["isSynced", "timestamp"])
    ]
)
data class ChatCacheEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,

    @ColumnInfo(name = "chatId")
    val chatId: Long,

    @ColumnInfo(name = "sender")
    val sender: String, // "user" or "gemini"

    @ColumnInfo(name = "content")
    val content: String = "",

    @ColumnInfo(name = "timestamp")
    val timestamp: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "imageUri")
    val imageUri: String? = null,

    @ColumnInfo(name = "audioUri")
    val audioUri: String? = null,

    @ColumnInfo(name = "attachmentUri")
    val attachmentUri: String? = null,

    @ColumnInfo(name = "attachmentName")
    val attachmentName: String? = null,

    @ColumnInfo(name = "attachmentMimeType")
    val attachmentMimeType: String? = null,

    @ColumnInfo(name = "attachmentSizeBytes")
    val attachmentSizeBytes: Long? = null,

    @ColumnInfo(name = "triggeredByWakeWord")
    val triggeredByWakeWord: Boolean = false,

    @ColumnInfo(name = "evictedFromRamAt")
    val evictedFromRamAt: Long = System.currentTimeMillis(),

    @ColumnInfo(name = "isSynced")
    val isSynced: Boolean = false,

    @ColumnInfo(name = "syncedAt")
    val syncedAt: Long? = null,

    @ColumnInfo(name = "relayAttemptCount")
    val relayAttemptCount: Int = 0
) {
    /**
     * Converts this cached disk entity back into a [ChatMessage] for seamless offline pagination.
     */
    fun toChatMessage(): ChatMessage {
        val resolvedAttachmentUri = attachmentUri ?: imageUri
        val resolvedMimeType = attachmentMimeType ?: when {
            !imageUri.isNullOrBlank() -> "image/jpeg"
            !audioUri.isNullOrBlank() -> "audio/wav"
            else -> null
        }
        return ChatMessage(
            id = id,
            chatId = chatId,
            sender = sender,
            content = content,
            timestamp = timestamp,
            triggeredByWakeWord = triggeredByWakeWord,
            attachmentUri = resolvedAttachmentUri,
            attachmentName = attachmentName,
            attachmentMimeType = resolvedMimeType,
            attachmentSizeBytes = attachmentSizeBytes,
            updatedAt = timestamp,
            syncStatus = if (isSynced) SyncStatus.SYNCED else SyncStatus.PENDING,
            lastSyncedAt = syncedAt ?: 0L,
            audioTrackUri = audioUri
        )
    }

    companion object {
        /**
         * Creates a [ChatCacheEntity] from an in-memory [ChatMessage] when it is evicted
         * from the 30-message active RAM window or written to the SQLite disk cache.
         */
        fun fromChatMessage(
            message: ChatMessage,
            evictedAtMs: Long = System.currentTimeMillis()
        ): ChatCacheEntity {
            val isImageAttachment = message.attachmentMimeType?.startsWith("image/", ignoreCase = true) == true
            val isAudioAttachment = message.attachmentMimeType?.startsWith("audio/", ignoreCase = true) == true
            val resolvedImageUri = if (isImageAttachment) message.attachmentUri else null
            val resolvedAudioUri = message.audioTrackUri
                ?: if (isAudioAttachment) message.attachmentUri else null

            return ChatCacheEntity(
                id = message.id.coerceAtLeast(0L),
                chatId = message.chatId,
                sender = message.sender,
                content = message.content,
                timestamp = message.timestamp,
                imageUri = resolvedImageUri,
                audioUri = resolvedAudioUri,
                attachmentUri = message.attachmentUri,
                attachmentName = message.attachmentName,
                attachmentMimeType = message.attachmentMimeType,
                attachmentSizeBytes = message.attachmentSizeBytes,
                triggeredByWakeWord = message.triggeredByWakeWord,
                evictedFromRamAt = evictedAtMs,
                isSynced = message.isSynced,
                syncedAt = message.lastSyncedAt.takeIf { it > 0L },
                relayAttemptCount = 0
            )
        }
    }
}
