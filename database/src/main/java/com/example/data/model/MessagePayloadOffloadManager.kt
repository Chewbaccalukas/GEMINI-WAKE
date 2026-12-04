package com.example.data.model

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.util.Log
import com.example.data.dao.ChatDao
import com.example.data.dao.MessageDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages offloading, startup crash-loop recovery, transparent on-demand hydration, and disk cleanup
 * for oversized [ChatMessage] payloads (`content`, inline Base64 `attachmentUri`, or `audioTrackUri`)
 * so SQLite rows never approach Android's 2 MB `CursorWindow` limit (`SQLiteBlobTooBigException`).
 *
 * Key thresholds:
 * - [WRITE_OFFLOAD_THRESHOLD_BYTES] (`250 KB`): Payloads exceeding 250 KB at write time are written to
 *   `context.filesDir/messages/<fileName>.bin` while SQLite stores a 500-character preview + offload marker.
 * - [STARTUP_GUARD_THRESHOLD_BYTES] (`500 KB`): Existing rows exceeding 500 KB on startup are streamed out
 *   in safe 200 KB `SUBSTR()` SQLite chunks to `context.filesDir/messages/msg_<id>.bin` and trimmed to a
 *   500-character preview in SQLite before reactive `Flow` queries begin collecting.
 */
object MessagePayloadOffloadManager {

    private const val TAG = "MsgPayloadOffloadMgr"

    const val MESSAGES_DIR_NAME = "messages"
    const val WRITE_OFFLOAD_THRESHOLD_BYTES = 250 * 1024 // 250 KB
    const val STARTUP_GUARD_THRESHOLD_BYTES = 500_000 // 500 KB
    const val PREVIEW_CHAR_LIMIT = 500
    const val SQLITE_SUBSTR_CHUNK_CHARS = 180_000 // Safe < 200 KB chunk per CursorWindow read

    internal const val OFFLOAD_MARKER_PREFIX = "\n[[GEMI_OFFLOADED_PAYLOAD:"
    internal const val OFFLOAD_MARKER_SUFFIX = "]]"

    @Volatile
    private var appFilesDir: File? = null

    private val startupGuardMutex = Mutex()
    private val startupGuardCompleted = AtomicBoolean(false)

    /**
     * Initializes the manager with the application's [Context] so repositories can resolve
     * `context.filesDir/messages` without requiring constructor signature changes.
     */
    fun initialize(context: Context) {
        val dir = context.applicationContext?.filesDir ?: context.filesDir
        if (dir != null) {
            appFilesDir = dir
        }
    }

    internal fun setFilesDirForTest(filesDir: File?) {
        appFilesDir = filesDir
        startupGuardCompleted.set(false)
    }

    fun resolveMessagesDir(context: Context? = null): File? {
        val baseDir = context?.applicationContext?.filesDir
            ?: context?.filesDir
            ?: appFilesDir
            ?: return null
        if (appFilesDir == null) {
            appFilesDir = baseDir
        }
        return File(baseDir, MESSAGES_DIR_NAME).apply {
            if (!exists()) {
                mkdirs()
            }
        }
    }

    fun hasOffloadMarker(content: String?): Boolean {
        if (content.isNullOrEmpty()) return false
        return content.contains(OFFLOAD_MARKER_PREFIX) && content.contains(OFFLOAD_MARKER_SUFFIX)
    }

    fun extractOffloadedFilePath(content: String?): String? {
        if (content.isNullOrEmpty()) return null
        val startIdx = content.indexOf(OFFLOAD_MARKER_PREFIX)
        if (startIdx < 0) return null
        val pathStart = startIdx + OFFLOAD_MARKER_PREFIX.length
        val endIdx = content.indexOf(OFFLOAD_MARKER_SUFFIX, pathStart)
        if (endIdx <= pathStart) return null
        return content.substring(pathStart, endIdx).trim().takeIf { it.isNotEmpty() }
    }

    fun stripOffloadMarkerForPreview(content: String?): String {
        if (content.isNullOrEmpty()) return ""
        val startIdx = content.indexOf(OFFLOAD_MARKER_PREFIX)
        return if (startIdx >= 0) {
            content.substring(0, startIdx).trimEnd()
        } else {
            content
        }
    }

    fun buildPreviewWithOffloadMarker(fullText: String, offloadedFile: File): String {
        val cleanPreview = stripOffloadMarkerForPreview(fullText).take(PREVIEW_CHAR_LIMIT)
        return "$cleanPreview$OFFLOAD_MARKER_PREFIX${offloadedFile.absolutePath}$OFFLOAD_MARKER_SUFFIX"
    }

    /**
     * Offloads oversized `content` (`> 250 KB`), inline `data:` / Base64 `attachmentUri`, or oversized
     * `audioTrackUri` to `context.filesDir/messages/` before inserting or updating in Room.
     */
    fun offloadOversizedPayloadIfNeeded(
        message: ChatMessage,
        context: Context? = null
    ): ChatMessage {
        val messagesDir = resolveMessagesDir(context) ?: return enforceHardInMemoryCapFallback(message)
        var updated = message

        // 1. Check oversized text content (> 250 KB UTF-8 bytes or already marked)
        val rawContent = updated.content
        if (!hasOffloadMarker(rawContent)) {
            val utf8ByteEstimate = rawContent.length.toLong()
            val exactBytes = if (utf8ByteEstimate > WRITE_OFFLOAD_THRESHOLD_BYTES / 3) {
                rawContent.toByteArray(StandardCharsets.UTF_8).size
            } else {
                rawContent.length
            }
            if (exactBytes > WRITE_OFFLOAD_THRESHOLD_BYTES) {
                val fileKey = if (updated.id > 0L) {
                    "msg_${updated.id}.bin"
                } else {
                    "msg_${updated.chatId}_${updated.timestamp}_${UUID.randomUUID().toString().take(8)}.bin"
                }
                val targetFile = File(messagesDir, fileKey)
                val written = runCatching {
                    targetFile.writeText(rawContent, StandardCharsets.UTF_8)
                    true
                }.getOrDefault(false)
                if (written) {
                    updated = updated.copy(
                        content = buildPreviewWithOffloadMarker(rawContent, targetFile)
                    )
                } else {
                    updated = updated.copy(content = rawContent.take(PREVIEW_CHAR_LIMIT))
                }
            }
        }

        // 2. Check inline Base64 or oversized attachmentUri (> 250 KB or data:...;base64,...)
        val attUri = updated.attachmentUri
        if (!attUri.isNullOrBlank() && (attUri.length > WRITE_OFFLOAD_THRESHOLD_BYTES || attUri.startsWith("data:", ignoreCase = true))) {
            val targetFile = offloadUriOrBase64BlobToFile(
                rawUriOrPayload = attUri,
                prefix = if (updated.id > 0L) "att_${updated.id}" else "att_${updated.chatId}_${updated.timestamp}",
                messagesDir = messagesDir
            )
            if (targetFile != null) {
                updated = updated.copy(
                    attachmentUri = Uri.fromFile(targetFile).toString(),
                    attachmentSizeBytes = updated.attachmentSizeBytes ?: targetFile.length()
                )
            } else if (attUri.length > WRITE_OFFLOAD_THRESHOLD_BYTES) {
                updated = updated.copy(attachmentUri = null)
            }
        }

        // 3. Check inline Base64 or oversized audioTrackUri
        val audioUri = updated.audioTrackUri
        if (!audioUri.isNullOrBlank() && (audioUri.length > WRITE_OFFLOAD_THRESHOLD_BYTES || audioUri.startsWith("data:", ignoreCase = true))) {
            val targetFile = offloadUriOrBase64BlobToFile(
                rawUriOrPayload = audioUri,
                prefix = if (updated.id > 0L) "aud_${updated.id}" else "aud_${updated.chatId}_${updated.timestamp}",
                messagesDir = messagesDir
            )
            updated = if (targetFile != null) {
                updated.copy(audioTrackUri = Uri.fromFile(targetFile).toString())
            } else {
                updated.copy(audioTrackUri = null)
            }
        }

        return updated
    }

    private fun enforceHardInMemoryCapFallback(message: ChatMessage): ChatMessage {
        var result = message
        if (result.content.length > WRITE_OFFLOAD_THRESHOLD_BYTES) {
            result = result.copy(content = result.content.take(PREVIEW_CHAR_LIMIT))
        }
        if ((result.attachmentUri?.length ?: 0) > WRITE_OFFLOAD_THRESHOLD_BYTES) {
            result = result.copy(attachmentUri = null)
        }
        if ((result.audioTrackUri?.length ?: 0) > WRITE_OFFLOAD_THRESHOLD_BYTES) {
            result = result.copy(audioTrackUri = null)
        }
        return result
    }

    private fun offloadUriOrBase64BlobToFile(
        rawUriOrPayload: String,
        prefix: String,
        messagesDir: File
    ): File? {
        return runCatching {
            val file = File(messagesDir, "${prefix}_${UUID.randomUUID().toString().take(8)}.bin")
            val base64Marker = ";base64,"
            val markerIdx = rawUriOrPayload.indexOf(base64Marker, ignoreCase = true)
            if (markerIdx >= 0) {
                val base64Part = rawUriOrPayload.substring(markerIdx + base64Marker.length)
                val decoded = runCatching { Base64.decode(base64Part, Base64.DEFAULT) }.getOrNull()
                if (decoded != null) {
                    file.writeBytes(decoded)
                } else {
                    file.writeText(rawUriOrPayload, StandardCharsets.UTF_8)
                }
            } else {
                file.writeText(rawUriOrPayload, StandardCharsets.UTF_8)
            }
            file
        }.getOrNull()
    }

    /**
     * Transparently hydrates a [ChatMessage] whose content was offloaded to `context.filesDir/messages/`
     * back into memory when opened in a conversation or loaded via `getMessageByIdSync`.
     */
    fun hydrateMessageIfNeeded(
        message: ChatMessage,
        context: Context? = null
    ): ChatMessage {
        val rawContent = message.content
        val offloadedPath = extractOffloadedFilePath(rawContent) ?: return message
        val candidateFile = resolveOffloadedFile(offloadedPath, context)
        if (candidateFile != null && candidateFile.exists() && candidateFile.isFile) {
            val fullText = runCatching {
                candidateFile.readText(StandardCharsets.UTF_8)
            }.getOrNull()
            if (!fullText.isNullOrEmpty()) {
                return message.copy(content = fullText)
            }
        }
        // Fallback if offloaded file was removed: return clean preview without internal marker tag
        return message.copy(content = stripOffloadMarkerForPreview(rawContent))
    }

    private fun resolveOffloadedFile(path: String, context: Context? = null): File? {
        val direct = File(path)
        if (direct.exists()) return direct
        val dir = resolveMessagesDir(context) ?: return direct
        val byName = File(dir, direct.name)
        return if (byName.exists()) byName else direct
    }

    /**
     * Deletes any offloaded payload files associated with [message] (or [messageId]) from `filesDir/messages/`.
     */
    fun cleanupOffloadedFilesForMessage(
        message: ChatMessage?,
        messageId: Long = message?.id ?: 0L,
        context: Context? = null
    ) {
        runCatching {
            val messagesDir = resolveMessagesDir(context)
            message?.content?.let { content ->
                extractOffloadedFilePath(content)?.let { path ->
                    resolveOffloadedFile(path, context)?.takeIf { it.exists() }?.delete()
                }
            }
            listOfNotNull(message?.attachmentUri, message?.audioTrackUri).forEach { uriStr ->
                if (uriStr.startsWith("file://")) {
                    val file = runCatching { File(Uri.parse(uriStr).path.orEmpty()) }.getOrNull()
                    if (file != null && file.exists() && file.parentFile?.name == MESSAGES_DIR_NAME) {
                        file.delete()
                    }
                }
            }
            if (messageId > 0L && messagesDir != null && messagesDir.exists()) {
                File(messagesDir, "msg_$messageId.bin").takeIf { it.exists() }?.delete()
                messagesDir.listFiles()?.forEach { f ->
                    if (f.name.startsWith("msg_${messageId}_") ||
                        f.name.startsWith("att_${messageId}_") ||
                        f.name.startsWith("aud_${messageId}_")
                    ) {
                        f.delete()
                    }
                }
            }
        }
    }

    /**
     * Deletes offloaded payload files for a list of messages (e.g., when clearing or purging a chat).
     */
    fun cleanupOffloadedFilesForChat(
        chatId: Long,
        messages: List<ChatMessage> = emptyList(),
        context: Context? = null
    ) {
        messages.forEach { msg ->
            cleanupOffloadedFilesForMessage(msg, msg.id, context)
        }
        runCatching {
            val messagesDir = resolveMessagesDir(context) ?: return
            messagesDir.listFiles()?.forEach { file ->
                if (file.name.startsWith("msg_${chatId}_") ||
                    file.name.startsWith("att_${chatId}_") ||
                    file.name.startsWith("aud_${chatId}_")
                ) {
                    file.delete()
                }
            }
        }
    }

    /**
     * Startup crash-loop guard for existing affected users:
     * Executes BEFORE `observeActiveMessagesSince` or chat history flows begin collecting.
     *
     * 1. Queries only row IDs and column lengths (`WHERE LENGTH(content) > 500000 OR LENGTH(attachmentUri) > 500000 OR LENGTH(audioTrackUri) > 500000`)
     *    so the diagnostic query itself never loads any blob into a `CursorWindow`.
     * 2. Streams each oversized `content` out of SQLite in safe 180 KB `SUBSTR()` chunks into
     *    `context.filesDir/messages/msg_<id>.bin`.
     * 3. Updates the SQLite row `content` to a 500-character preview + offload marker (and clears oversized inline URIs),
     *    recovering the user's database immediately.
     */
    suspend fun runStartupOversizedRowGuard(
        context: Context?,
        messageDao: MessageDao,
        chatDao: ChatDao? = null,
        thresholdBytes: Int = STARTUP_GUARD_THRESHOLD_BYTES,
        forceRun: Boolean = false
    ): Int = withContext(Dispatchers.IO) {
        if (context != null) {
            initialize(context)
        }
        if (!forceRun && startupGuardCompleted.get()) {
            return@withContext 0
        }
        startupGuardMutex.withLock {
            if (!forceRun && startupGuardCompleted.get()) {
                return@withLock 0
            }
            var recoveredCount = 0
            try {
                val messagesDir = resolveMessagesDir(context)
                val oversizedRows = messageDao.findOversizedMessageRows(thresholdBytes)
                for (row in oversizedRows) {
                    val rowRecovered = recoverSingleOversizedRow(
                        row = row,
                        messagesDir = messagesDir,
                        messageDao = messageDao
                    )
                    if (rowRecovered) {
                        recoveredCount++
                    }
                }
                // Also run a defensive SQLite-level fallback clamp on any remaining rows > thresholdBytes
                val fallbackTrimmed = messageDao.trimRemainingOversizedMessagesInPlace(
                    maxLengthBytes = thresholdBytes,
                    previewChars = PREVIEW_CHAR_LIMIT
                )
                recoveredCount += fallbackTrimmed
                chatDao?.let {
                    runCatching {
                        it.trimOversizedCachedMessagesInPlace(
                            maxLengthBytes = thresholdBytes,
                            previewChars = PREVIEW_CHAR_LIMIT
                        )
                    }
                }
                startupGuardCompleted.set(true)
            } catch (t: Throwable) {
                Log.e(TAG, "Startup oversized row guard encountered error; applying direct SQLite SUBSTR fallback", t)
                runCatching {
                    recoveredCount += messageDao.trimRemainingOversizedMessagesInPlace(
                        maxLengthBytes = thresholdBytes,
                        previewChars = PREVIEW_CHAR_LIMIT
                    )
                }
                startupGuardCompleted.set(true)
            }
            recoveredCount
        }
    }

    private suspend fun recoverSingleOversizedRow(
        row: OversizedMessageRowInfo,
        messagesDir: File?,
        messageDao: MessageDao
    ): Boolean {
        return try {
            var updatedPreview: String? = null
            if (row.contentLength > STARTUP_GUARD_THRESHOLD_BYTES || row.contentLength > WRITE_OFFLOAD_THRESHOLD_BYTES) {
                val firstChunk = messageDao.readMessageContentChunk(
                    id = row.id,
                    startOffsetOneBased = 1,
                    chunkLength = PREVIEW_CHAR_LIMIT
                ).orEmpty()

                if (messagesDir != null) {
                    val targetFile = File(messagesDir, "msg_${row.id}.bin")
                    val streamedOk = runCatching {
                        FileOutputStream(targetFile, false).bufferedWriter(StandardCharsets.UTF_8).use { writer ->
                            var offset = 1
                            while (offset <= row.contentLength) {
                                val chunk = messageDao.readMessageContentChunk(
                                    id = row.id,
                                    startOffsetOneBased = offset,
                                    chunkLength = SQLITE_SUBSTR_CHUNK_CHARS
                                )
                                if (chunk.isNullOrEmpty()) break
                                writer.write(chunk)
                                offset += chunk.length
                                if (chunk.length < SQLITE_SUBSTR_CHUNK_CHARS) break
                            }
                        }
                        targetFile.exists() && targetFile.length() > 0L
                    }.getOrDefault(false)

                    updatedPreview = if (streamedOk) {
                        buildPreviewWithOffloadMarker(firstChunk, targetFile)
                    } else {
                        firstChunk.take(PREVIEW_CHAR_LIMIT)
                    }
                } else {
                    updatedPreview = firstChunk.take(PREVIEW_CHAR_LIMIT)
                }
            }

            if (updatedPreview != null) {
                messageDao.updateMessageContentPreviewById(
                    id = row.id,
                    previewContent = updatedPreview
                )
            }
            if (row.attachmentUriLength > WRITE_OFFLOAD_THRESHOLD_BYTES ||
                row.audioTrackUriLength > WRITE_OFFLOAD_THRESHOLD_BYTES
            ) {
                messageDao.clearOversizedInlineUrisById(
                    id = row.id,
                    maxUriLength = WRITE_OFFLOAD_THRESHOLD_BYTES
                )
            }
            true
        } catch (e: Throwable) {
            Log.w(TAG, "Chunk offload failed for msg id=${row.id}, trimming in-place via SQLite SUBSTR", e)
            runCatching {
                messageDao.trimSingleOversizedMessageInPlace(row.id, PREVIEW_CHAR_LIMIT)
                true
            }.getOrDefault(false)
        }
    }
}
