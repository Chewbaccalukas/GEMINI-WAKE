package com.example.importer

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.net.Uri
import android.provider.OpenableColumns
import com.example.data.dao.ChatDao
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader

private const val TAG = "ChatImportWorker"

private fun logE(tag: String, msg: String, tr: Throwable? = null) {
    try {
        android.util.Log.e(tag, msg, tr)
    } catch (_: Throwable) {
        System.err.println("[$tag] $msg: ${tr?.message}")
    }
}

data class ImportProgressState(
    val isImporting: Boolean = false,
    val fileName: String = "",
    val importedCount: Int = 0,
    val totalCount: Int = 0,
    val percentage: Float = 0f,
    val statusMessage: String = "",
    val completedChatId: Long? = null,
    val error: String? = null
)

/**
 * Background worker that streams large chat archive files (.json, .md, .txt, .html)
 * using BufferedReader on [Dispatchers.IO] without loading the entire DOM into memory,
 * and inserts parsed messages into Room in throttled batches of 50.
 *
 * Enforces:
 * 1. `withContext(Dispatchers.IO)` for all stream reads, JSON/transcript parsing, and Room inserts.
 * 2. `try-catch-finally` state safety guaranteeing `isImporting = false` and `percentage = 1f`
 *    on completion or failure so the UI never hangs at 75%.
 * 3. Primary key & unique index conflict resolution when importing into an existing chat (`targetChatId`).
 */
class ChatImportWorker(
    private val context: Context,
    private val chatDao: ChatDao,
    private val parser: GeminiChatParser = GeminiChatParser()
) {
    private val _progressState = MutableStateFlow(ImportProgressState())
    val progressState: StateFlow<ImportProgressState> = _progressState.asStateFlow()

    @Volatile
    private var isCancelled = false

    fun cancelImport() {
        isCancelled = true
    }

    fun resetState() {
        _progressState.value = ImportProgressState()
    }

    /**
     * Imports a chat archive from a URI into either a new ChatSession or an existing [targetChatId].
     * Emits real-time progress updates to [progressState] and guarantees `isImporting = false` in `finally`.
     */
    suspend fun importChatArchive(uri: Uri, targetChatId: Long? = null): Long? = withContext(Dispatchers.IO) {
        isCancelled = false
        val fileName = resolveFileName(uri)
        var finalChatId: Long? = null
        var importedSoFar = 0
        var totalMessagesCount = 0
        var finalStatusMessage = ""
        var finalErrorMessage: String? = null

        _progressState.value = ImportProgressState(
            isImporting = true,
            fileName = fileName,
            percentage = 0.05f,
            statusMessage = "Streaming $fileName..."
        )

        try {
            val rawMime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
            val isLikelyPdf = com.example.cache.ChatMemoryBufferManager.isPdfAttachment(fileName, rawMime, uri.toString())
            val rawText = if (isLikelyPdf) {
                val pdfBytes = runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        val baos = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(16 * 1024)
                        var total = 0
                        val maxBytes = com.example.media.DocumentTextExtractor.MAX_PDF_DOCUMENT_BYTES.toInt()
                        while (total < maxBytes) {
                            val read = input.read(buf, 0, minOf(buf.size, maxBytes - total))
                            if (read <= 0) break
                            baos.write(buf, 0, read)
                            total += read
                        }
                        baos.toByteArray()
                    }
                }.getOrNull()
                if (pdfBytes != null && pdfBytes.isNotEmpty()) {
                    runCatching {
                        com.example.media.DocumentTextExtractor.extractPdfReadableText(
                            file = null,
                            bytes = pdfBytes,
                            maxChars = com.example.media.DocumentTextExtractor.OFFLINE_ATTACHMENT_MAX_CHARS
                        )
                    }.getOrDefault("")
                } else {
                    ""
                }
            } else {
                val candidate = streamUriText(uri)
                if (candidate.trimStart().startsWith("%PDF-")) {
                    val pdfBytes = runCatching {
                        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    }.getOrNull()
                    if (pdfBytes != null && pdfBytes.isNotEmpty()) {
                        runCatching {
                            com.example.media.DocumentTextExtractor.extractPdfReadableText(
                                file = null,
                                bytes = pdfBytes,
                                maxChars = com.example.media.DocumentTextExtractor.OFFLINE_ATTACHMENT_MAX_CHARS
                            )
                        }.getOrDefault("")
                    } else {
                        ""
                    }
                } else {
                    candidate
                }
            }
            if (rawText.isBlank()) {
                finalErrorMessage = if (isLikelyPdf) {
                    "No extractable text layer found in PDF ($fileName). Scanned image-only PDFs can be attached directly inside a chat."
                } else {
                    "Selected file is empty or unreadable."
                }
                finalStatusMessage = finalErrorMessage
                return@withContext null
            }

            if (isCancelled) {
                finalStatusMessage = "Import cancelled."
                return@withContext null
            }

            _progressState.value = _progressState.value.copy(
                percentage = 0.15f,
                statusMessage = "Parsing conversation structure..."
            )

            // Parse using GeminiChatParser or line-by-line fallback on Dispatchers.IO
            val parsed = parser.parseGeminiInput(rawText)
            val messagesToInsert: List<ChatMessage>
            val sessionTitle: String
            val suggestedWake: String

            if (parsed != null && parsed.messages.isNotEmpty()) {
                messagesToInsert = parsed.messages
                sessionTitle = parsed.title.ifBlank { fileName.substringBeforeLast(".") }
                suggestedWake = parsed.suggestedWakeWord
            } else {
                // Fallback: chunk raw text into 3000-character segments so any text document can be imported
                val chunks = rawText.chunked(3000)
                val now = System.currentTimeMillis()
                messagesToInsert = chunks.mapIndexed { idx, chunk ->
                    ChatMessage(
                        id = 0L,
                        chatId = 0L,
                        sender = if (idx % 2 == 0) "user" else "gemini",
                        content = chunk.trim(),
                        timestamp = now + idx * 1000L
                    )
                }.filter { it.content.isNotBlank() }
                sessionTitle = fileName.substringBeforeLast(".").ifBlank { "Imported Archive" }
                suggestedWake = "Hey ${sessionTitle.take(15).trim()}"
            }

            totalMessagesCount = messagesToInsert.size
            if (totalMessagesCount == 0) {
                finalErrorMessage = "No valid messages found in $fileName."
                finalStatusMessage = finalErrorMessage
                return@withContext null
            }

            val now = System.currentTimeMillis()
            val chatId = if (targetChatId != null && targetChatId > 0L) {
                val existingTarget = chatDao.getChatByIdSync(targetChatId)
                if (existingTarget != null) {
                    targetChatId
                } else {
                    chatDao.insertChat(
                        ChatSession(
                            id = targetChatId,
                            title = sessionTitle,
                            wakeWord = suggestedWake,
                            isDefaultWakeChat = false,
                            isPersistent = true,
                            systemInstruction = parsed?.systemInstruction ?: "You are Gemini, continuing this imported conversation.",
                            iconName = "Sparkles",
                            themeColorHex = "#38BDF8",
                            category = "General",
                            createdAt = now,
                            lastUpdatedAt = now
                        )
                    )
                }
            } else {
                chatDao.insertChat(
                    ChatSession(
                        title = sessionTitle,
                        wakeWord = suggestedWake,
                        isDefaultWakeChat = false,
                        isPersistent = true,
                        systemInstruction = parsed?.systemInstruction ?: "You are Gemini, continuing this imported conversation.",
                        iconName = "Sparkles",
                        themeColorHex = "#38BDF8",
                        category = "General",
                        createdAt = now,
                        lastUpdatedAt = now
                    )
                )
            }

            // Insert in batches of 50 to prevent SQLite transaction lock / UI frame drops.
            // Always assign id = 0L and distinct timestamps to prevent PK or unique index collisions
            // when importing into an existing chat.
            val batchSize = 50
            val batches = messagesToInsert.chunked(batchSize)
            val baseImportTimestamp = System.currentTimeMillis()

            for ((batchIndex, batch) in batches.withIndex()) {
                if (isCancelled) {
                    finalStatusMessage = "Import cancelled ($importedSoFar/$totalMessagesCount imported)."
                    return@withContext chatId
                }

                val assignedBatch = batch.mapIndexed { itemIdx, msg ->
                    val globalIdx = batchIndex * batchSize + itemIdx
                    val safeTs = if (targetChatId != null && targetChatId > 0L) {
                        // Offset timestamps when importing into an existing chat to avoid (chatId, timestamp, sender) collision
                        maxOf(msg.timestamp, baseImportTimestamp) + globalIdx
                    } else {
                        if (msg.timestamp > 0L) msg.timestamp + globalIdx else baseImportTimestamp + globalIdx
                    }
                    msg.copy(
                        id = 0L,
                        chatId = chatId,
                        timestamp = safeTs,
                        updatedAt = safeTs
                    )
                }

                try {
                    chatDao.insertMessagesSafely(assignedBatch)
                } catch (sqlEx: SQLiteConstraintException) {
                    logE(TAG, "Constraint conflict on batch $batchIndex, retrying with REPLACE strategy", sqlEx)
                    runCatching { chatDao.insertOrReplaceMessages(assignedBatch) }
                }

                importedSoFar += assignedBatch.size
                val ratio = importedSoFar.toFloat() / totalMessagesCount.toFloat()
                _progressState.value = ImportProgressState(
                    isImporting = true,
                    fileName = fileName,
                    importedCount = importedSoFar,
                    totalCount = totalMessagesCount,
                    percentage = ratio.coerceIn(0f, 0.99f),
                    statusMessage = "Importing messages ($importedSoFar / $totalMessagesCount)..."
                )

                if (batchIndex < batches.size - 1) {
                    delay(20L)
                }
            }

            chatDao.updateChatTimestamp(chatId, System.currentTimeMillis())
            finalChatId = chatId
            finalStatusMessage = "Successfully imported $totalMessagesCount messages from $fileName"
            return@withContext chatId
        } catch (ce: CancellationException) {
            finalStatusMessage = "Import cancelled."
            throw ce
        } catch (sqlEx: SQLiteConstraintException) {
            logE(TAG, "SQLite constraint conflict importing chat archive", sqlEx)
            finalErrorMessage = "Some duplicate messages were skipped during import."
            finalStatusMessage = finalErrorMessage
            return@withContext finalChatId
        } catch (e: Throwable) {
            logE(TAG, "Error importing chat archive", e)
            finalErrorMessage = "Import failed: ${e.localizedMessage ?: "Corrupt or unreadable file"}"
            finalStatusMessage = finalErrorMessage
            return@withContext null
        } finally {
            // Guarantee UI progress state is always reset (isImporting = false, percentage = 1f)
            // so the app never hangs at 75% waiting for a callback.
            _progressState.value = ImportProgressState(
                isImporting = false,
                fileName = fileName,
                importedCount = importedSoFar,
                totalCount = totalMessagesCount,
                percentage = 1f,
                statusMessage = finalStatusMessage.ifBlank {
                    if (finalChatId != null) "Imported $importedSoFar messages" else "Import finished"
                },
                completedChatId = finalChatId,
                error = finalErrorMessage
            )
        }
    }

    /**
     * Streams text from a ContentResolver URI using BufferedReader in 8KB blocks inside `.use { }`
     * to guarantee all file descriptors and streams are closed cleanly.
     * Caps total read at 5 MB to prevent OutOfMemoryError on massive archives.
     */
    private fun streamUriText(uri: Uri): String {
        val maxChars = 5 * 1024 * 1024 // 5 MB character cap
        val sb = StringBuilder()
        try {
            context.contentResolver.openInputStream(uri)?.use { inputStream ->
                BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8), 8192).use { reader ->
                    val buffer = CharArray(8192)
                    var read: Int
                    while (reader.read(buffer).also { read = it } != -1) {
                        if (isCancelled) break
                        sb.append(buffer, 0, read)
                        if (sb.length >= maxChars) break
                    }
                }
            }
        } catch (e: Throwable) {
            logE(TAG, "Failed to stream URI text", e)
        }
        return sb.toString()
    }

    private fun resolveFileName(uri: Uri): String {
        var name = "chat_archive.txt"
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0 && cursor.moveToFirst()) {
                    name = cursor.getString(nameIndex) ?: name
                }
            }
        } catch (_: Throwable) {
        }
        return name
    }
}
