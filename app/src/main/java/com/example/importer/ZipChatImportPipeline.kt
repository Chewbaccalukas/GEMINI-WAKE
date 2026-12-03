package com.example.importer

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.Immutable
import com.example.R
import com.example.data.dao.ChatDao
import com.example.data.db.AppDatabase
import com.example.data.firebase.FirestoreChatDoc
import com.example.data.firebase.FirestoreMessageDoc
import com.example.data.firebase.OperationType
import com.example.data.firebase.handleFirestoreError
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.data.model.SyncStatus
import com.example.data.repository.FirebaseSyncRepository
import com.example.util.AppSettingsManager
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import com.example.media.DocumentTextExtractor
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipInputStream

enum class CloudUploadStreamStatus(val displayLabel: String) {
    QUEUED("Queued"),
    UPLOADING("Uploading to Cloud Firestore"),
    COMPLETED("Cloud Sync Complete"),
    FAILED_RETRYABLE("Upload Failed • Retry Available"),
    PAUSED_OFFLINE_OR_AUTH("Saved Locally • Sign In / Online to Upload")
}

@Immutable
data class LocalZipImportStreamState(
    val streamId: String,
    val archiveFileName: String,
    val currentEntryName: String = "",
    val processedEntries: Int = 0,
    val importedMessages: Int = 0,
    val processedChunks: Int = 0,
    val percentage: Float = 0f,
    val isRunning: Boolean = true,
    val isCompleted: Boolean = false,
    val completedChatId: Long? = null,
    val statusMessage: String = "Opening compressed archive...",
    val error: String? = null
)

@Immutable
data class CloudFirestoreUploadStreamState(
    val streamId: String,
    val chatId: Long,
    val chatTitle: String,
    val uploadedMessages: Int = 0,
    val totalMessages: Int = 0,
    val uploadedBatches: Int = 0,
    val totalBatches: Int = 0,
    val percentage: Float = 0f,
    val status: CloudUploadStreamStatus = CloudUploadStreamStatus.QUEUED,
    val statusMessage: String = "Queued for Cloud Firestore upload...",
    val errorMessage: String? = null,
    val canRetry: Boolean = false
)

@Immutable
data class CompletedArchiveImportNotice(
    val noticeId: String,
    val chatId: Long,
    val chatTitle: String,
    val importedMessages: Int,
    val archiveFileName: String = "",
    val completedAtMs: Long = System.currentTimeMillis()
)

/**
 * Dedicated offline-first compressed `.zip` chat archive ingestion & optional background Cloud Firestore
 * chunked upload pipeline.
 *
 * Guarantees:
 * 1. **Offline-First Local Stream (Always Runs First)**:
 *    - Streams `.zip` entries via [ZipInputStream] + 8 KB [BufferedReader] blocks on [Dispatchers.IO]
 *      without loading massive archives into RAM at once.
 *    - Enforces strict Zip-Slip canonical entry path validation (`..` / absolute path rejection) and
 *      skips `__MACOSX` metadata and binary media entries.
 *    - Chunks parsed or plain-text turns (`<= 3,000` chars per segment, `50` messages per Room batch)
 *      directly into local Room SQLite even when completely offline or signed out.
 * 2. **Optional Separate Background Cloud Firestore Upload Stream**:
 *    - Tracks its own independent [CloudFirestoreUploadStreamState] progress bar per active upload.
 *    - Uses `FirebaseFirestore.getInstance(context.getString(R.string.firestore_database_id))` and
 *      `WriteBatch` chunks (`<= 120` messages/batch) strictly matching `firestore.rules`.
 *    - Tracks already-uploaded `localMessageId`s per `streamId` so tapping **Retry** resumes cleanly
 *      from the exact remaining messages without duplicating or rolling back local Room data.
 */
object ZipChatImportPipeline {

    private const val ROOM_CHUNK_BATCH_SIZE = 50
    private const val FIRESTORE_BATCH_SIZE = 120
    private const val MAX_ENTRY_CHARS = 4 * 1024 * 1024 // 4 MB per zip entry safety cap
    private const val PLAIN_TEXT_TURN_CHUNK_CHARS = 3_000
    private const val FIRESTORE_MAX_CONTENT_CHARS = 60_000

    private const val MAX_PDF_ZIP_ENTRY_BYTES = 8 * 1024 * 1024 // 8 MB PDF inside zip safety cap

    private val SUPPORTED_ARCHIVE_ENTRY_EXTENSIONS = setOf(
        "json", "md", "markdown", "txt", "html", "htm", "csv", "tsv", "log", "pdf"
    )

    private val pipelineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val streamIdSeq = AtomicLong(0L)

    private val _activeLocalStreams = MutableStateFlow<List<LocalZipImportStreamState>>(emptyList())
    val activeLocalStreams: StateFlow<List<LocalZipImportStreamState>> = _activeLocalStreams.asStateFlow()

    private val _activeCloudStreams = MutableStateFlow<List<CloudFirestoreUploadStreamState>>(emptyList())
    val activeCloudStreams: StateFlow<List<CloudFirestoreUploadStreamState>> = _activeCloudStreams.asStateFlow()

    private val _lastCompletedImportNotice = MutableStateFlow<CompletedArchiveImportNotice?>(null)
    val lastCompletedImportNotice: StateFlow<CompletedArchiveImportNotice?> = _lastCompletedImportNotice.asStateFlow()

    private val uploadedMessageIdsByChat = ConcurrentHashMap<Long, MutableSet<Long>>()

    @Volatile
    private var cloudUploaderOverrideForTest: (suspend (Long, List<ChatMessage>) -> Result<Int>)? = null

    fun configureForTest(
        cloudUploaderOverride: (suspend (Long, List<ChatMessage>) -> Result<Int>)? = null
    ) {
        cloudUploaderOverrideForTest = cloudUploaderOverride
    }

    fun resetForTest() {
        cloudUploaderOverrideForTest = null
        uploadedMessageIdsByChat.clear()
        _activeLocalStreams.value = emptyList()
        _activeCloudStreams.value = emptyList()
        _lastCompletedImportNotice.value = null
    }

    fun publishCompletedImportNotice(
        chatId: Long,
        chatTitle: String,
        importedMessages: Int,
        archiveFileName: String = ""
    ) {
        if (chatId <= 0L) return
        val now = System.currentTimeMillis()
        _lastCompletedImportNotice.value = CompletedArchiveImportNotice(
            noticeId = "import_done_${chatId}_$now",
            chatId = chatId,
            chatTitle = chatTitle.ifBlank { "Imported Chat" },
            importedMessages = importedMessages.coerceAtLeast(1),
            archiveFileName = archiveFileName,
            completedAtMs = now
        )
    }

    fun dismissCompletedImportNotice(noticeId: String? = null) {
        _lastCompletedImportNotice.update { current ->
            if (current == null) null
            else if (noticeId == null || current.noticeId == noticeId) null
            else current
        }
    }

    fun dismissCompletedStreams() {
        _activeLocalStreams.update { list -> list.filter { it.isRunning } }
        _activeCloudStreams.update { list ->
            list.filter {
                it.status == CloudUploadStreamStatus.UPLOADING ||
                    it.status == CloudUploadStreamStatus.QUEUED ||
                    it.canRetry
            }
        }
    }

    fun dismissCloudStream(streamId: String) {
        _activeCloudStreams.update { list -> list.filterNot { it.streamId == streamId } }
    }

    /**
     * Checks whether a filename, MIME type, or magic header (`PK\x03\x04`) represents a `.zip` archive.
     */
    fun isZipArchive(fileName: String, mimeType: String?, headerBytes: ByteArray? = null): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext == "zip") return true
        val cleanMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        if (cleanMime == "application/zip" ||
            cleanMime == "application/x-zip-compressed" ||
            cleanMime == "multipart/x-zip"
        ) {
            return true
        }
        if (headerBytes != null && headerBytes.size >= 4) {
            return headerBytes[0] == 0x50.toByte() &&
                headerBytes[1] == 0x4B.toByte() &&
                headerBytes[2] == 0x03.toByte() &&
                headerBytes[3] == 0x04.toByte()
        }
        return false
    }

    /**
     * Validates a zip entry name against Zip-Slip path traversal and skips directories / macOS resource forks.
     */
    fun isSafeReadableChatEntry(entryName: String, isDirectory: Boolean): Boolean {
        if (isDirectory) return false
        val normalized = entryName.replace('\\', '/').trim()
        if (normalized.isBlank() ||
            normalized.startsWith("/") ||
            normalized.contains("../") ||
            normalized.endsWith("/..") ||
            normalized == ".." ||
            normalized.startsWith("__MACOSX/") ||
            normalized.substringAfterLast('/').startsWith("._")
        ) {
            return false
        }
        val ext = normalized.substringAfterLast('.', "").lowercase(Locale.US)
        return ext.isEmpty() || ext in SUPPORTED_ARCHIVE_ENTRY_EXTENSIONS
    }

    /**
     * Offline-first URI entry point called by [FileProcessingService] or UI pickers.
     */
    suspend fun importZipUriOfflineFirst(
        context: Context,
        uri: Uri,
        targetChatId: Long? = null,
        enableBackgroundFirestoreUpload: Boolean = AppSettingsManager.isZipImportCloudUploadEnabled(context),
        onProgressCallback: ((ImportProgressState) -> Unit)? = null
    ): Long? = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext ?: context
        val archiveName = resolveArchiveDisplayName(appCtx, uri)
        val db = AppDatabase.getDatabase(appCtx, pipelineScope)
        appCtx.contentResolver.openInputStream(uri)?.use { rawStream ->
            importZipInputStreamOfflineFirst(
                context = appCtx,
                inputStream = rawStream,
                archiveFileName = archiveName,
                chatDao = db.chatDao(),
                targetChatId = targetChatId,
                enableBackgroundFirestoreUpload = enableBackgroundFirestoreUpload,
                onProgressCallback = onProgressCallback
            )
        } ?: run {
            val err = "Could not open compressed archive $archiveName."
            onProgressCallback?.invoke(
                ImportProgressState(
                    isImporting = false,
                    fileName = archiveName,
                    percentage = 1f,
                    statusMessage = err,
                    error = err
                )
            )
            null
        }
    }

    /**
     * Streams a `.zip` [InputStream] into local Room chunks first (offline-first), updating its own
     * [LocalZipImportStreamState] progress bar, and optionally kicks off a separate background
     * Cloud Firestore upload stream when [enableBackgroundFirestoreUpload] is enabled.
     */
    suspend fun importZipInputStreamOfflineFirst(
        context: Context,
        inputStream: InputStream,
        archiveFileName: String,
        chatDao: ChatDao = AppDatabase.getDatabase(context.applicationContext ?: context, pipelineScope).chatDao(),
        targetChatId: Long? = null,
        parser: GeminiChatParser = GeminiChatParser(),
        enableBackgroundFirestoreUpload: Boolean = AppSettingsManager.isZipImportCloudUploadEnabled(context),
        launchCloudAsync: Boolean = true,
        onProgressCallback: ((ImportProgressState) -> Unit)? = null
    ): Long? = withContext(Dispatchers.IO) {
        val streamId = "local_zip_${streamIdSeq.incrementAndGet()}"
        val cleanArchiveTitle = archiveFileName.substringBeforeLast('.').ifBlank { "Zipped Chat Archive" }
        var resolvedChatId: Long? = targetChatId?.takeIf { it > 0L }
        var resolvedChatTitle: String = cleanArchiveTitle
        var totalImportedMessages = 0
        var totalChunksCommitted = 0
        var processedEntries = 0
        var errorText: String? = null

        upsertLocalStream(
            LocalZipImportStreamState(
                streamId = streamId,
                archiveFileName = archiveFileName,
                percentage = 0.04f,
                isRunning = true,
                statusMessage = "Streaming local archive $archiveFileName..."
            )
        )

        try {
            ZipInputStream(BufferedInputStream(inputStream, 16_384)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val entryName = entry.name.orEmpty()
                    if (isSafeReadableChatEntry(entryName, entry.isDirectory)) {
                        processedEntries++
                        updateLocalStream(streamId) {
                            it.copy(
                                currentEntryName = entryName.substringAfterLast('/'),
                                processedEntries = processedEntries,
                                percentage = (0.08f + (processedEntries * 0.12f)).coerceAtMost(0.88f),
                                statusMessage = "Reading ${entryName.substringAfterLast('/')} -> local SQLite..."
                            )
                        }

                        val cleanEntryName = entryName.substringAfterLast('/')
                        val isPdfEntry = cleanEntryName.lowercase(Locale.US).endsWith(".pdf")
                        val rawBytes = readBoundedBytesFromCurrentZipEntry(
                            zis = zis,
                            maxBytes = if (isPdfEntry) MAX_PDF_ZIP_ENTRY_BYTES else MAX_ENTRY_CHARS
                        )
                        val startsWithPdfMagic = rawBytes.size >= 5 &&
                            rawBytes[0] == '%'.code.toByte() &&
                            rawBytes[1] == 'P'.code.toByte() &&
                            rawBytes[2] == 'D'.code.toByte() &&
                            rawBytes[3] == 'F'.code.toByte() &&
                            rawBytes[4] == '-'.code.toByte()
                        val entryText = if (isPdfEntry || startsWithPdfMagic) {
                            val extractedPdf = runCatching {
                                DocumentTextExtractor.extractPdfReadableText(
                                    file = null,
                                    bytes = rawBytes,
                                    maxChars = DocumentTextExtractor.OFFLINE_ATTACHMENT_MAX_CHARS
                                )
                            }.getOrDefault("").trim()
                            if (extractedPdf.isNotBlank()) {
                                "[PDF Entry: $cleanEntryName]\n\n$extractedPdf"
                            } else {
                                ""
                            }
                        } else {
                            String(rawBytes, Charsets.UTF_8)
                        }
                        if (entryText.isNotBlank()) {
                            val parsed = if (isPdfEntry || startsWithPdfMagic) null else parser.parseGeminiInput(entryText)
                            val entryMessages: List<ChatMessage> = if (parsed != null && parsed.messages.isNotEmpty()) {
                                if (processedEntries == 1 && parsed.title.isNotBlank()) {
                                    resolvedChatTitle = parsed.title
                                }
                                parsed.messages
                            } else {
                                val baseTs = System.currentTimeMillis() + (totalImportedMessages * 1000L)
                                entryText.chunked(PLAIN_TEXT_TURN_CHUNK_CHARS).mapIndexedNotNull { idx, chunk ->
                                    val trimmed = chunk.trim()
                                    if (trimmed.isBlank()) null
                                    else ChatMessage(
                                        id = 0L,
                                        chatId = 0L,
                                        sender = if ((totalImportedMessages + idx) % 2 == 0) "user" else "gemini",
                                        content = trimmed,
                                        timestamp = baseTs + idx
                                    )
                                }
                            }

                            if (entryMessages.isNotEmpty()) {
                                val chatId = resolvedChatId ?: ensureLocalTargetChatSession(
                                    chatDao = chatDao,
                                    requestedChatId = targetChatId,
                                    title = resolvedChatTitle,
                                    suggestedWake = parsed?.suggestedWakeWord ?: "Hey ${resolvedChatTitle.take(15).trim()}",
                                    systemInstruction = parsed?.systemInstruction
                                        ?: "You are Gemini, continuing this imported compressed archive conversation."
                                ).also { created -> resolvedChatId = created }

                                val batches = entryMessages.chunked(ROOM_CHUNK_BATCH_SIZE)
                                val batchBaseTs = System.currentTimeMillis() + (totalImportedMessages * 2L)
                                for ((bIdx, batch) in batches.withIndex()) {
                                    val assigned = batch.mapIndexed { mIdx, msg ->
                                        val globalOffset = bIdx * ROOM_CHUNK_BATCH_SIZE + mIdx
                                        val ts = maxOf(msg.timestamp, batchBaseTs) + globalOffset
                                        msg.copy(
                                            id = 0L,
                                            chatId = chatId,
                                            sender = if (msg.sender == "user") "user" else "gemini",
                                            content = msg.content.trim().ifBlank { "(empty)" },
                                            timestamp = ts,
                                            updatedAt = ts
                                        )
                                    }
                                    try {
                                        chatDao.insertMessagesSafely(assigned)
                                    } catch (_: SQLiteConstraintException) {
                                        runCatching { chatDao.insertOrReplaceMessages(assigned) }
                                    }
                                    totalImportedMessages += assigned.size
                                    totalChunksCommitted++
                                    val pct = (0.15f + (bIdx + 1).toFloat() / batches.size.coerceAtLeast(1) * 0.80f)
                                        .coerceIn(0.15f, 0.96f)
                                    val status = "Local Room Stream: $totalImportedMessages msgs ($totalChunksCommitted chunks)"
                                    updateLocalStream(streamId) {
                                        it.copy(
                                            importedMessages = totalImportedMessages,
                                            processedChunks = totalChunksCommitted,
                                            percentage = pct,
                                            statusMessage = status
                                        )
                                    }
                                    onProgressCallback?.invoke(
                                        ImportProgressState(
                                            isImporting = true,
                                            fileName = archiveFileName,
                                            importedCount = totalImportedMessages,
                                            totalCount = totalImportedMessages + (batches.size - bIdx - 1) * ROOM_CHUNK_BATCH_SIZE,
                                            percentage = pct,
                                            statusMessage = status
                                        )
                                    )
                                    if (bIdx < batches.size - 1) {
                                        delay(12L)
                                    }
                                }
                                chatDao.updateChatTimestamp(chatId, System.currentTimeMillis())
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            if (resolvedChatId == null || totalImportedMessages == 0) {
                errorText = "No readable chat transcripts or documents (.json, .md, .txt, .html, .csv, .pdf) found inside $archiveFileName."
            } else {
                val nowCompletionMs = System.currentTimeMillis()
                runCatching {
                    chatDao.updateChatTimestamp(resolvedChatId!!, nowCompletionMs)
                }
                publishCompletedImportNotice(
                    chatId = resolvedChatId!!,
                    chatTitle = resolvedChatTitle,
                    importedMessages = totalImportedMessages,
                    archiveFileName = archiveFileName
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            errorText = "Compressed archive import failed: ${e.localizedMessage ?: "Corrupt .zip stream"}"
        } finally {
            val finalMsg = errorText ?: "Saved $totalImportedMessages messages locally ($totalChunksCommitted chunks)"
            updateLocalStream(streamId) {
                it.copy(
                    importedMessages = totalImportedMessages,
                    processedChunks = totalChunksCommitted,
                    percentage = 1f,
                    isRunning = false,
                    isCompleted = errorText == null && resolvedChatId != null,
                    completedChatId = resolvedChatId,
                    statusMessage = finalMsg,
                    error = errorText
                )
            }
            onProgressCallback?.invoke(
                ImportProgressState(
                    isImporting = false,
                    fileName = archiveFileName,
                    importedCount = totalImportedMessages,
                    totalCount = totalImportedMessages,
                    percentage = 1f,
                    statusMessage = finalMsg,
                    completedChatId = resolvedChatId,
                    error = errorText
                )
            )
        }

        val finalId = resolvedChatId
        if (errorText == null && finalId != null && finalId > 0L && enableBackgroundFirestoreUpload) {
            if (launchCloudAsync) {
                pipelineScope.launch {
                    startOrRetryCloudUploadForChat(
                        context = context,
                        chatId = finalId,
                        chatDao = chatDao
                    )
                }
            } else {
                startOrRetryCloudUploadForChat(
                    context = context,
                    chatId = finalId,
                    chatDao = chatDao
                )
            }
        }
        finalId
    }

    /**
     * Separate background Cloud Firestore upload stream for an already-imported local [chatId].
     * Never deletes or rolls back local Room messages on network/auth/Firestore errors, and exposes
     * `canRetry = true` so the user can retry failed or offline uploads anytime.
     */
    suspend fun startOrRetryCloudUploadForChat(
        context: Context,
        chatId: Long,
        existingStreamId: String? = null,
        chatDao: ChatDao = AppDatabase.getDatabase(context.applicationContext ?: context, pipelineScope).chatDao()
    ): Boolean = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext ?: context
        val chat = chatDao.getChatByIdSync(chatId) ?: return@withContext false
        val allLocalMessages = chatDao.getMessagesForChatSync(chatId)
        val streamId = existingStreamId ?: "cloud_zip_${chatId}_${streamIdSeq.incrementAndGet()}"
        val alreadyUploaded = uploadedMessageIdsByChat.getOrPut(chatId) { ConcurrentHashMap.newKeySet() }
        val pendingMessages = allLocalMessages.filter { it.id > 0L && !alreadyUploaded.contains(it.id) }
        val totalMessages = allLocalMessages.size.coerceAtLeast(1)
        val totalBatches = ((allLocalMessages.size + FIRESTORE_BATCH_SIZE - 1) / FIRESTORE_BATCH_SIZE).coerceAtLeast(1)

        upsertCloudStream(
            CloudFirestoreUploadStreamState(
                streamId = streamId,
                chatId = chatId,
                chatTitle = chat.title,
                uploadedMessages = alreadyUploaded.size,
                totalMessages = allLocalMessages.size,
                uploadedBatches = alreadyUploaded.size / FIRESTORE_BATCH_SIZE,
                totalBatches = totalBatches,
                percentage = (alreadyUploaded.size.toFloat() / totalMessages.toFloat()).coerceIn(0f, 0.99f),
                status = CloudUploadStreamStatus.UPLOADING,
                statusMessage = "Syncing \"${chat.title}\" to Cloud Firestore...",
                errorMessage = null,
                canRetry = false
            )
        )

        cloudUploaderOverrideForTest?.let { testHook ->
            val hookResult = testHook(chatId, pendingMessages)
            return@withContext hookResult.fold(
                onSuccess = { count ->
                    pendingMessages.take(count).forEach { alreadyUploaded.add(it.id) }
                    upsertCloudStream(
                        CloudFirestoreUploadStreamState(
                            streamId = streamId,
                            chatId = chatId,
                            chatTitle = chat.title,
                            uploadedMessages = alreadyUploaded.size,
                            totalMessages = allLocalMessages.size,
                            uploadedBatches = totalBatches,
                            totalBatches = totalBatches,
                            percentage = 1f,
                            status = CloudUploadStreamStatus.COMPLETED,
                            statusMessage = "Uploaded ${alreadyUploaded.size} messages to Cloud Firestore",
                            canRetry = false
                        )
                    )
                    true
                },
                onFailure = { err ->
                    upsertCloudStream(
                        CloudFirestoreUploadStreamState(
                            streamId = streamId,
                            chatId = chatId,
                            chatTitle = chat.title,
                            uploadedMessages = alreadyUploaded.size,
                            totalMessages = allLocalMessages.size,
                            uploadedBatches = alreadyUploaded.size / FIRESTORE_BATCH_SIZE,
                            totalBatches = totalBatches,
                            percentage = (alreadyUploaded.size.toFloat() / totalMessages.toFloat()).coerceIn(0f, 0.95f),
                            status = CloudUploadStreamStatus.FAILED_RETRYABLE,
                            statusMessage = "Local chat ready • Cloud upload failed",
                            errorMessage = err.message ?: "Network or Firestore error",
                            canRetry = true
                        )
                    )
                    false
                }
            )
        }

        val currentUid = runCatching { Firebase.auth.currentUser?.uid?.takeIf { it.isNotBlank() } }.getOrNull()
        if (currentUid == null) {
            upsertCloudStream(
                CloudFirestoreUploadStreamState(
                    streamId = streamId,
                    chatId = chatId,
                    chatTitle = chat.title,
                    uploadedMessages = alreadyUploaded.size,
                    totalMessages = allLocalMessages.size,
                    uploadedBatches = alreadyUploaded.size / FIRESTORE_BATCH_SIZE,
                    totalBatches = totalBatches,
                    percentage = (alreadyUploaded.size.toFloat() / totalMessages.toFloat()).coerceIn(0f, 0.95f),
                    status = CloudUploadStreamStatus.PAUSED_OFFLINE_OR_AUTH,
                    statusMessage = "Saved locally • Sign in with Google & tap Retry to sync to Cloud",
                    errorMessage = "Google Sign-In required for Cloud Firestore backup",
                    canRetry = true
                )
            )
            return@withContext false
        }

        try {
            val dbId = appCtx.getString(R.string.firestore_database_id)
            val firestore = FirebaseFirestore.getInstance(dbId)
            val syncRepo = FirebaseSyncRepository(firestore)

            // 1. Upsert parent ChatSession document under /users/{uid}/chats/{docId}
            syncRepo.upsertChat(currentUid, chat)

            // 2. Upload remaining messages in rule-compliant WriteBatch chunks
            val chunks = pendingMessages.chunked(FIRESTORE_BATCH_SIZE)
            for ((idx, chunk) in chunks.withIndex()) {
                val batchPath = "users/$currentUid/messages"
                try {
                    val writeBatch = firestore.batch()
                    for (msg in chunk) {
                        val docId = FirestoreMessageDoc.docIdForMessage(msg.id)
                        val docRef = firestore.document("$batchPath/$docId")
                        val safeSender = if (msg.sender == "user") "user" else "gemini"
                        val safeContent = msg.content.trim().ifBlank { "(imported)" }.take(FIRESTORE_MAX_CONTENT_CHARS)
                        val payload = mapOf(
                            "userId" to currentUid,
                            "localChatId" to chatId,
                            "localMessageId" to msg.id,
                            "sender" to safeSender,
                            "content" to safeContent,
                            "triggeredByWakeWord" to msg.triggeredByWakeWord,
                            "messageTimestamp" to msg.timestamp.coerceAtLeast(0L),
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                        writeBatch.set(docRef, payload)
                    }
                    writeBatch.commit().await()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (batchErr: Exception) {
                    throw handleFirestoreError(batchErr, OperationType.WRITE, batchPath)
                }

                chunk.forEach { alreadyUploaded.add(it.id) }
                val completedBatches = (alreadyUploaded.size + FIRESTORE_BATCH_SIZE - 1) / FIRESTORE_BATCH_SIZE
                val ratio = (alreadyUploaded.size.toFloat() / totalMessages.toFloat()).coerceIn(0f, 0.99f)
                upsertCloudStream(
                    CloudFirestoreUploadStreamState(
                        streamId = streamId,
                        chatId = chatId,
                        chatTitle = chat.title,
                        uploadedMessages = alreadyUploaded.size,
                        totalMessages = allLocalMessages.size,
                        uploadedBatches = completedBatches,
                        totalBatches = totalBatches,
                        percentage = ratio,
                        status = CloudUploadStreamStatus.UPLOADING,
                        statusMessage = "Cloud Firestore: ${alreadyUploaded.size}/${allLocalMessages.size} msgs (batch ${idx + 1}/${chunks.size})",
                        canRetry = false
                    )
                )
            }

            runCatching {
                chatDao.updateChatSyncState(
                    id = chatId,
                    remoteId = FirestoreChatDoc.docIdForChat(chatId),
                    userId = currentUid,
                    syncStatus = SyncStatus.SYNCED,
                    syncedAt = System.currentTimeMillis()
                )
            }

            upsertCloudStream(
                CloudFirestoreUploadStreamState(
                    streamId = streamId,
                    chatId = chatId,
                    chatTitle = chat.title,
                    uploadedMessages = alreadyUploaded.size,
                    totalMessages = allLocalMessages.size,
                    uploadedBatches = totalBatches,
                    totalBatches = totalBatches,
                    percentage = 1f,
                    status = CloudUploadStreamStatus.COMPLETED,
                    statusMessage = "Synced ${alreadyUploaded.size} messages to Cloud Firestore",
                    canRetry = false
                )
            )
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            upsertCloudStream(
                CloudFirestoreUploadStreamState(
                    streamId = streamId,
                    chatId = chatId,
                    chatTitle = chat.title,
                    uploadedMessages = alreadyUploaded.size,
                    totalMessages = allLocalMessages.size,
                    uploadedBatches = alreadyUploaded.size / FIRESTORE_BATCH_SIZE,
                    totalBatches = totalBatches,
                    percentage = (alreadyUploaded.size.toFloat() / totalMessages.toFloat()).coerceIn(0f, 0.95f),
                    status = CloudUploadStreamStatus.FAILED_RETRYABLE,
                    statusMessage = "Saved locally (${allLocalMessages.size} msgs) • Cloud sync paused/failed",
                    errorMessage = e.localizedMessage?.take(140) ?: "Unable to reach Cloud Firestore",
                    canRetry = true
                )
            )
            false
        }
    }

    fun retryCloudUploadAsync(context: Context, streamId: String) {
        val target = _activeCloudStreams.value.firstOrNull { it.streamId == streamId } ?: return
        pipelineScope.launch {
            startOrRetryCloudUploadForChat(
                context = context,
                chatId = target.chatId,
                existingStreamId = streamId
            )
        }
    }

    private suspend fun ensureLocalTargetChatSession(
        chatDao: ChatDao,
        requestedChatId: Long?,
        title: String,
        suggestedWake: String,
        systemInstruction: String
    ): Long {
        if (requestedChatId != null && requestedChatId > 0L) {
            val existing = chatDao.getChatByIdSync(requestedChatId)
            if (existing != null) return existing.id
        }
        val now = System.currentTimeMillis()
        return chatDao.insertChat(
            ChatSession(
                title = title.take(190).ifBlank { "Imported ZIP Chat" },
                wakeWord = suggestedWake.take(100).ifBlank { "Hey Gemini" },
                isDefaultWakeChat = false,
                isPersistent = true,
                systemInstruction = systemInstruction.take(3800),
                iconName = "Sparkles",
                themeColorHex = "#38BDF8",
                category = "General",
                createdAt = now,
                lastUpdatedAt = now
            )
        )
    }

    private fun readBoundedBytesFromCurrentZipEntry(
        zis: ZipInputStream,
        maxBytes: Int = MAX_ENTRY_CHARS
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (total < maxBytes) {
            val toRead = minOf(buffer.size, maxBytes - total)
            val count = zis.read(buffer, 0, toRead)
            if (count <= 0) break
            baos.write(buffer, 0, count)
            total += count
        }
        return baos.toByteArray()
    }

    private fun resolveArchiveDisplayName(context: Context, uri: Uri): String {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "chat_archive.zip"
        runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) {
                    val candidate = cursor.getString(idx)
                    if (!candidate.isNullOrBlank()) name = candidate
                }
            }
        }
        return name
    }

    private fun upsertLocalStream(state: LocalZipImportStreamState) {
        _activeLocalStreams.update { list ->
            val filtered = list.filterNot { it.streamId == state.streamId }
            (listOf(state) + filtered).take(6)
        }
    }

    private fun updateLocalStream(
        streamId: String,
        transform: (LocalZipImportStreamState) -> LocalZipImportStreamState
    ) {
        _activeLocalStreams.update { list ->
            list.map { if (it.streamId == streamId) transform(it) else it }
        }
    }

    private fun upsertCloudStream(state: CloudFirestoreUploadStreamState) {
        _activeCloudStreams.update { list ->
            val idx = list.indexOfFirst { it.streamId == state.streamId }
            if (idx >= 0) {
                list.toMutableList().apply { this[idx] = state }
            } else {
                (listOf(state) + list).take(8)
            }
        }
    }
}
