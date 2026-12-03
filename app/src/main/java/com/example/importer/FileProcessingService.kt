package com.example.importer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.sqlite.SQLiteConstraintException
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.OpenableColumns
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.example.data.db.AppDatabase
import com.example.ui.AttachmentPayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Locale

/**
 * Foreground Service (`dataSync`) that processes large file imports and context attachments
 * on `Dispatchers.IO` so picking a document or switching back from the system document picker
 * never blocks the main UI thread or gets killed by Android while the app is transiently backgrounded.
 */
class FileProcessingService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val uriString = intent?.getStringExtra(EXTRA_FILE_URI)
        val targetChatId = intent?.getLongExtra(EXTRA_TARGET_CHAT_ID, -1L)?.takeIf { it > 0L }
        val action = intent?.action ?: ACTION_PROCESS_FILE_IMPORT

        if (uriString.isNullOrBlank()) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }

        val uri = Uri.parse(uriString)
        promoteToForeground("Processing selected file...")

        activeJob?.cancel()
        activeJob = serviceScope.launch(Dispatchers.IO) {
            try {
                when (action) {
                    ACTION_PROCESS_ZIP_CHAT_IMPORT -> processZipArchiveForImport(uri, targetChatId)
                    ACTION_PROCESS_IMPORT_HUB_FILE -> processFileForImport(uri, targetChatId, allowPdfAsChatImport = true)
                    ACTION_PROCESS_FILE_IMPORT -> processFileForImport(uri, targetChatId)
                    ACTION_PROCESS_FILE_CONTEXT -> processFileForContext(uri, targetChatId)
                    else -> processFileForImport(uri, targetChatId)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                Log.e(TAG, "Error processing file in foreground service", e)
                val friendlyMsg = "File import failed: ${e.localizedMessage ?: "Unreadable or corrupt file"}"
                _serviceProgressState.value = ImportProgressState(
                    isImporting = false,
                    percentage = 1f,
                    statusMessage = friendlyMsg,
                    error = friendlyMsg
                )
                showToastOnMain(friendlyMsg)
            } finally {
                stopForegroundCompat()
                stopSelfResult(startId)
            }
        }

        return START_REDELIVER_INTENT
    }

    private suspend fun processFileForImport(
        uri: Uri,
        targetChatId: Long?,
        allowPdfAsChatImport: Boolean = false
    ) = withContext(Dispatchers.IO) {
        val preCheckFileName = resolveFileName(applicationContext, uri)
        val preCheckMimeType = resolveMimeType(applicationContext, uri, preCheckFileName)
        if (ZipChatImportPipeline.isZipArchive(preCheckFileName, preCheckMimeType)) {
            processZipArchiveForImport(uri, targetChatId)
            return@withContext
        }
        if (!allowPdfAsChatImport &&
            com.example.cache.ChatMemoryBufferManager.isPdfAttachment(preCheckFileName, preCheckMimeType, uri.toString())
        ) {
            // Binary composer PDFs are multimodal attachments, never UTF-8 chat transcript archives.
            processFileForContext(uri, targetChatId)
            return@withContext
        }
        val db = AppDatabase.getDatabase(applicationContext, serviceScope)
        val worker = ChatImportWorker(applicationContext, db.chatDao())

        val progressCollector = serviceScope.launch(Dispatchers.IO) {
            worker.progressState.collect { state ->
                _serviceProgressState.value = state
                if (state.isImporting) {
                    updateForegroundNotification(
                        title = "Importing ${state.fileName.ifBlank { "Chat Archive" }}",
                        text = state.statusMessage.ifBlank { "${(state.percentage * 100).toInt()}% complete" },
                        progress = (state.percentage * 100).toInt()
                    )
                }
            }
        }

        var createdChatId: Long? = null
        try {
            createdChatId = worker.importChatArchive(uri, targetChatId)
            if (createdChatId != null && createdChatId > 0L) {
                val nowMs = System.currentTimeMillis()
                runCatching { db.chatDao().updateChatTimestamp(createdChatId, nowMs) }
                val importedSessionTitle = runCatching { db.chatDao().getChatByIdSync(createdChatId)?.title }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?: preCheckFileName.substringBeforeLast('.').ifBlank { "Imported Chat" }
                _completedImportChatId.value = createdChatId
                val count = worker.progressState.value.importedCount
                ZipChatImportPipeline.publishCompletedImportNotice(
                    chatId = createdChatId,
                    chatTitle = importedSessionTitle,
                    importedMessages = count.coerceAtLeast(1),
                    archiveFileName = preCheckFileName
                )
                val msg = if (count > 0) "Imported $count messages into \"$importedSessionTitle\"!" else "Imported chat archive \"$importedSessionTitle\"!"
                showToastOnMain(msg)
            } else {
                val err = worker.progressState.value.error
                if (!err.isNullOrBlank()) {
                    showToastOnMain(err)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (sqlEx: SQLiteConstraintException) {
            Log.e(TAG, "SQLiteConstraintException during file import", sqlEx)
            showToastOnMain("Import conflict resolved: duplicate messages were skipped.")
        } catch (e: Throwable) {
            Log.e(TAG, "Unhandled error in processFileForImport", e)
            showToastOnMain("Import error: ${e.localizedMessage ?: "Could not import file"}")
        } finally {
            progressCollector.cancel()
            // Explicitly synchronize the final terminal state from worker AFTER cancelling progressCollector
            // so _serviceProgressState is guaranteed to have isImporting = false and percentage = 1f
            // (eliminating the 75% hang race condition).
            val finalWorkerState = worker.progressState.value
            _serviceProgressState.value = finalWorkerState.copy(
                isImporting = false,
                percentage = 1f,
                completedChatId = createdChatId ?: finalWorkerState.completedChatId
            )
        }
    }

    private suspend fun processZipArchiveForImport(uri: Uri, targetChatId: Long?) = withContext(Dispatchers.IO) {
        val archiveName = resolveFileName(applicationContext, uri)
        updateForegroundNotification(
            title = "Importing ZIP Archive",
            text = "Streaming $archiveName into local SQLite...",
            progress = 5
        )
        val createdChatId = ZipChatImportPipeline.importZipUriOfflineFirst(
            context = applicationContext,
            uri = uri,
            targetChatId = targetChatId,
            enableBackgroundFirestoreUpload = com.example.util.AppSettingsManager.isZipImportCloudUploadEnabled(applicationContext),
            onProgressCallback = { state ->
                _serviceProgressState.value = state
                if (state.isImporting) {
                    updateForegroundNotification(
                        title = "Importing ${state.fileName.ifBlank { archiveName }}",
                        text = state.statusMessage,
                        progress = (state.percentage * 100).toInt()
                    )
                }
            }
        )
        if (createdChatId != null && createdChatId > 0L) {
            _completedImportChatId.value = createdChatId
            showToastOnMain("Imported compressed archive $archiveName locally!")
        } else {
            val err = _serviceProgressState.value.error
            if (!err.isNullOrBlank()) {
                showToastOnMain(err)
            }
        }
    }

    private suspend fun processFileForContext(uri: Uri, targetChatId: Long?) = withContext(Dispatchers.IO) {
        _serviceProgressState.value = ImportProgressState(
            isImporting = true,
            percentage = 0.25f,
            statusMessage = "Extracting document context..."
        )
        updateForegroundNotification("Attaching File Context", "Reading document on background thread...", 25)

        var extractedStatus = "Context ready"
        var extractedError: String? = null
        try {
            val meta = com.example.media.MediaAttachmentManager.queryDisplayNameAndSize(applicationContext, uri)
            val fileName = meta.displayName
            val rawMimeType = resolveMimeType(applicationContext, uri, fileName)
            val isMediaOrAudio = rawMimeType.startsWith("image/", ignoreCase = true) ||
                rawMimeType.startsWith("video/", ignoreCase = true) ||
                rawMimeType.startsWith("audio/", ignoreCase = true)

            when (val earlyCheck = com.example.media.DocumentTextExtractor.validateMetadataEarly(
                fileName = fileName,
                mimeType = rawMimeType,
                reportedSizeBytes = meta.reportedSizeBytes,
                isMediaOrAudio = isMediaOrAudio
            )) {
                is com.example.media.DocumentValidationResult.Rejected -> {
                    extractedError = earlyCheck.reason
                    extractedStatus = earlyCheck.reason
                    showToastOnMain(earlyCheck.reason)
                    return@withContext
                }
                com.example.media.DocumentValidationResult.Valid -> Unit
            }

            val isLikelyPdf = com.example.cache.ChatMemoryBufferManager.isPdfAttachment(fileName, rawMimeType, uri.toString())
            val maxAllowedBytes = when {
                isLikelyPdf -> com.example.cache.ChatMemoryBufferManager.MAX_INLINE_MULTIMODAL_BYTES.toLong()
                isMediaOrAudio -> 64L * 1024L * 1024L
                else -> com.example.media.DocumentTextExtractor.MAX_NON_PDF_DOCUMENT_BYTES
            }

            val copyResult = kotlinx.coroutines.withTimeoutOrNull(com.example.media.DocumentTextExtractor.STREAM_COPY_TIMEOUT_MS) {
                com.example.media.MediaAttachmentManager.copyUriToPrivateCacheBounded(
                    context = applicationContext,
                    uri = uri,
                    originalFileName = fileName,
                    maxBytes = maxAllowedBytes
                )
            } ?: run {
                val err = "Timed out reading $fileName from storage provider."
                extractedError = err
                extractedStatus = err
                showToastOnMain(err)
                return@withContext
            }

            val (cachedUri, headerBytes, _) = when (copyResult) {
                is com.example.media.CachedCopyResult.Success -> Triple(copyResult.uri, copyResult.headerBytes, copyResult.byteCount)
                is com.example.media.CachedCopyResult.TooLarge -> {
                    val maxMb = copyResult.limitBytes / (1024L * 1024L)
                    val err = "$fileName exceeds the $maxMb MB attachment limit."
                    extractedError = err
                    extractedStatus = err
                    showToastOnMain(err)
                    return@withContext
                }
                is com.example.media.CachedCopyResult.Error -> {
                    val err = "Could not read $fileName: ${copyResult.message}"
                    extractedError = err
                    extractedStatus = err
                    showToastOnMain(err)
                    return@withContext
                }
            }

            val isPdf = isLikelyPdf || com.example.cache.ChatMemoryBufferManager.hasPdfMagicHeader(headerBytes)
            val mimeType = if (isPdf) "application/pdf" else rawMimeType

            when (val headerCheck = com.example.media.DocumentTextExtractor.validateHeaderBytes(
                headerBytes = headerBytes,
                fileName = fileName,
                mimeType = mimeType,
                isMediaOrAudio = isMediaOrAudio
            )) {
                is com.example.media.DocumentValidationResult.Rejected -> {
                    extractedError = headerCheck.reason
                    extractedStatus = headerCheck.reason
                    showToastOnMain(headerCheck.reason)
                    return@withContext
                }
                com.example.media.DocumentValidationResult.Valid -> Unit
            }

            val bytes = applicationContext.contentResolver.openInputStream(cachedUri)?.use { stream ->
                stream.readBytes()
            } ?: ByteArray(0)

            if (isPdf && bytes.size > com.example.cache.ChatMemoryBufferManager.MAX_INLINE_MULTIMODAL_BYTES) {
                val err = "PDF ($fileName) exceeds Gemini's 20 MB inline multimodal limit."
                extractedError = err
                extractedStatus = err
                showToastOnMain(err)
                return@withContext
            }

            val isMediaOrAudioMime = mimeType.startsWith("image/", ignoreCase = true) ||
                mimeType.startsWith("video/", ignoreCase = true) ||
                mimeType.startsWith("audio/", ignoreCase = true)
            val cachedLocalFile = cachedUri.path?.let { java.io.File(it) }?.takeIf { it.exists() }
            val extractedText = if (isMediaOrAudioMime) {
                ""
            } else {
                extractReadableText(cachedUri, bytes, mimeType, fileName, cachedLocalFile)
            }
            val hasExtractedText = extractedText.isNotBlank() && !isMediaOrAudioMime
            val effectivePayloadBytes = if (hasExtractedText) {
                extractedText.toByteArray(Charsets.UTF_8)
            } else {
                bytes
            }

            if (effectivePayloadBytes.isNotEmpty() || extractedText.isNotBlank()) {
                val payload = AttachmentPayload(
                    uri = cachedUri,
                    fileName = fileName,
                    mimeType = mimeType,
                    bytes = effectivePayloadBytes,
                    sizeBytes = bytes.size.toLong().coerceAtLeast(effectivePayloadBytes.size.toLong()),
                    isPreExtractedUtf8Text = hasExtractedText
                )
                _stagedAttachmentFlow.value = payload
                extractedStatus = "Attached $fileName (${formatFileSize(payload.sizeBytes)})"
                showToastOnMain(extractedStatus)
            } else {
                val err = "Could not extract readable text or media from $fileName."
                extractedError = err
                extractedStatus = err
                showToastOnMain(err)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to extract context from file", e)
            val err = "Could not attach file: ${e.localizedMessage ?: "Unreadable file"}"
            extractedError = err
            extractedStatus = err
            showToastOnMain(err)
        } finally {
            _serviceProgressState.value = ImportProgressState(
                isImporting = false,
                percentage = 1f,
                statusMessage = extractedStatus,
                error = extractedError
            )
        }
    }

    private fun extractReadableText(
        uri: Uri,
        bytes: ByteArray,
        mimeType: String,
        fileName: String = "",
        localFile: java.io.File? = null
    ): String {
        if (mimeType.startsWith("image/", ignoreCase = true) ||
            mimeType.startsWith("video/", ignoreCase = true) ||
            mimeType.startsWith("audio/", ignoreCase = true)
        ) {
            return ""
        }
        val maxChars = com.example.media.DocumentTextExtractor.OFFLINE_ATTACHMENT_MAX_CHARS
        return try {
            if (bytes.isNotEmpty() || localFile != null) {
                com.example.media.DocumentTextExtractor.extractReadableText(
                    bytes = bytes,
                    fileName = fileName,
                    mimeType = mimeType,
                    maxChars = maxChars,
                    localFile = localFile
                )
            } else {
                val streamBytes = applicationContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: ByteArray(0)
                com.example.media.DocumentTextExtractor.extractReadableText(
                    bytes = streamBytes,
                    fileName = fileName,
                    mimeType = mimeType,
                    maxChars = maxChars,
                    localFile = localFile
                )
            }
        } catch (_: Throwable) {
            ""
        }
    }

    private suspend fun showToastOnMain(message: String) {
        if (message.isBlank()) return
        withContext(Dispatchers.Main) {
            runCatching {
                Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun promoteToForeground(statusText: String) {
        val notification = buildNotification(
            title = "Gemini Wake File Processor",
            text = statusText,
            progress = 0,
            indeterminate = true
        )
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not promote FileProcessingService to foreground: ${e.message}")
        }
    }

    private fun updateForegroundNotification(title: String, text: String, progress: Int) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(
                NOTIFICATION_ID,
                buildNotification(title, text, progress.coerceIn(0, 100), indeterminate = false)
            )
        } catch (_: Exception) {
        }
    }

    private fun buildNotification(
        title: String,
        text: String,
        progress: Int,
        indeterminate: Boolean
    ): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress, indeterminate)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "File Import & Context Processing",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Processes uploaded documents, PDFs, and chat archives in the background."
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun stopForegroundCompat() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        activeJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "FileProcessingService"
        private const val CHANNEL_ID = "gemini_file_processing_channel"
        private const val NOTIFICATION_ID = 4202

        const val ACTION_PROCESS_FILE_IMPORT = "com.example.importer.action.PROCESS_FILE_IMPORT"
        const val ACTION_PROCESS_ZIP_CHAT_IMPORT = "com.example.importer.action.PROCESS_ZIP_CHAT_IMPORT"
        const val ACTION_PROCESS_IMPORT_HUB_FILE = "com.example.importer.action.PROCESS_IMPORT_HUB_FILE"
        const val ACTION_PROCESS_FILE_CONTEXT = "com.example.importer.action.PROCESS_FILE_CONTEXT"
        const val EXTRA_FILE_URI = "extra_file_uri"
        const val EXTRA_TARGET_CHAT_ID = "extra_target_chat_id"

        /**
         * Comprehensive MIME types for `.zip`, `.md`, `.txt`, `.pdf`, `.doc`, `.docx`, `.html`, `.json`, `.csv`, and images.
         */
        val SUPPORTED_MIME_TYPES = arrayOf(
            "application/zip",
            "application/x-zip-compressed",
            "application/pdf",
            "image/*",
            "video/*",
            "text/*",
            "application/json",
            "application/xml",
            "*/*"
        )

        val SUPPORTED_EXTENSIONS = setOf(
            "zip", "md", "markdown", "txt", "pdf", "doc", "docx", "rtf", "html", "htm", "json", "csv", "tsv",
            "xml", "yaml", "yml", "kt", "kts", "java", "py", "js", "ts", "jsx", "tsx", "css", "toml",
            "sql", "ini", "cfg", "conf", "properties", "gradle", "sh", "log",
            "c", "cpp", "h", "hpp", "rs", "go", "swift", "rb", "php", "bat", "ps1",
            "png", "jpg", "jpeg", "webp", "heic", "heif",
            "mp4", "mov", "webm", "mkv", "3gp", "m4v"
        )

        private val _serviceProgressState = MutableStateFlow(ImportProgressState())
        val serviceProgressState: StateFlow<ImportProgressState> = _serviceProgressState.asStateFlow()

        private val _completedImportChatId = MutableStateFlow<Long?>(null)
        val completedImportChatId: StateFlow<Long?> = _completedImportChatId.asStateFlow()

        private val _stagedAttachmentFlow = MutableStateFlow<AttachmentPayload?>(null)
        val stagedAttachmentFlow: StateFlow<AttachmentPayload?> = _stagedAttachmentFlow.asStateFlow()

        fun consumeCompletedImportChatId() {
            _completedImportChatId.value = null
        }

        fun consumeStagedAttachment() {
            _stagedAttachmentFlow.value = null
        }

        fun resetServiceProgressState() {
            _serviceProgressState.value = ImportProgressState()
        }

        fun createFilePickerIntent(): Intent {
            return Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, SUPPORTED_MIME_TYPES)
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                )
            }
        }

        fun createZipArchivePickerIntent(): Intent {
            return Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(
                    Intent.EXTRA_MIME_TYPES,
                    arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")
                )
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                )
            }
        }

        fun resolveFileName(context: Context, uri: Uri): String {
            var name = uri.lastPathSegment?.substringAfterLast('/') ?: "document.txt"
            try {
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIndex >= 0 && cursor.moveToFirst()) {
                        val candidate = cursor.getString(nameIndex)
                        if (!candidate.isNullOrBlank()) {
                            name = candidate
                        }
                    }
                }
            } catch (_: Throwable) {
            }
            return name
        }

        fun resolveMimeType(context: Context, uri: Uri, fileName: String = ""): String {
            val crType = runCatching { context.contentResolver.getType(uri) }.getOrNull()
            if (!crType.isNullOrBlank() && crType != "application/octet-stream") {
                return crType
            }
            val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
            return when (ext) {
                "md", "markdown" -> "text/markdown"
                "txt", "log", "toml", "ini", "cfg", "conf", "properties", "sql",
                "kt", "kts", "java", "py", "js", "ts", "jsx", "tsx", "gradle", "sh",
                "c", "cpp", "h", "hpp", "rs", "go", "swift", "rb", "php", "bat", "ps1" -> "text/plain"
                "pdf" -> "application/pdf"
                "zip" -> "application/zip"
                "doc" -> "application/msword"
                "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                "rtf" -> "application/rtf"
                "html", "htm" -> "text/html"
                "css" -> "text/css"
                "json" -> "application/json"
                "xml" -> "application/xml"
                "yaml", "yml" -> "text/yaml"
                "csv" -> "text/csv"
                "tsv" -> "text/tab-separated-values"
                "png" -> "image/png"
                "jpg", "jpeg" -> "image/jpeg"
                "webp" -> "image/webp"
                "mp4", "m4v" -> "video/mp4"
                "mov" -> "video/quicktime"
                "webm" -> "video/webm"
                "mkv" -> "video/x-matroska"
                "3gp" -> "video/3gpp"
                else -> crType ?: "text/plain"
            }
        }

        fun isSupportedFile(fileName: String, mimeType: String?): Boolean {
            if (com.example.media.DocumentTextExtractor.isExplicitlyUnsupportedBinary(fileName, mimeType)) {
                return false
            }
            val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
            if (ext.isNotEmpty() && ext in SUPPORTED_EXTENSIONS) {
                return true
            }
            val cleanMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
            return cleanMime.startsWith("text/") ||
                cleanMime.startsWith("image/") ||
                cleanMime.startsWith("video/") ||
                cleanMime.contains("pdf") ||
                cleanMime == "application/zip" ||
                cleanMime == "application/x-zip-compressed" ||
                cleanMime.contains("json") ||
                cleanMime.contains("xml") ||
                cleanMime.contains("yaml") ||
                cleanMime.contains("rtf") ||
                cleanMime.contains("word") ||
                cleanMime.contains("html") ||
                cleanMime.contains("markdown")
        }

        fun extractFileUri(intent: Intent?): Uri? {
            val raw = intent?.getStringExtra(EXTRA_FILE_URI)?.takeIf { it.isNotBlank() } ?: return null
            return runCatching { Uri.parse(raw) }.getOrNull()
        }

        fun formatFileSize(sizeBytes: Long): String {
            if (sizeBytes < 1024L) return "$sizeBytes B"
            val kb = sizeBytes / 1024.0
            if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
            val mb = kb / 1024.0
            return String.format(Locale.US, "%.2f MB", mb)
        }

        /**
         * Persists read permission if supported by the provider and starts [FileProcessingService]
         * immediately so picking a file in the system document picker never drops the task.
         */
        fun startServiceForUri(
            context: Context,
            uri: Uri,
            targetChatId: Long? = null,
            action: String = ACTION_PROCESS_FILE_IMPORT
        ) {
            try {
                val takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION
                context.contentResolver.takePersistableUriPermission(uri, takeFlags)
            } catch (_: SecurityException) {
                // Provider does not support persistable permission; transient read grant is still active
            } catch (_: Exception) {
            }

            val serviceIntent = Intent(context, FileProcessingService::class.java).apply {
                this.action = action
                putExtra(EXTRA_FILE_URI, uri.toString())
                if (targetChatId != null && targetChatId > 0L) {
                    putExtra(EXTRA_TARGET_CHAT_ID, targetChatId)
                }
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(serviceIntent)
                } else {
                    context.startService(serviceIntent)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Fallback to startService: ${e.message}")
                try {
                    context.startService(serviceIntent)
                } catch (_: Exception) {
                }
            }
        }
    }
}
