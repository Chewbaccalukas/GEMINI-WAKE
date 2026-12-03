package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.example.cache.ChatMemoryBufferManager
import com.example.coupler.ChromeBridgeSocketManager
import com.example.coupler.GeminiCouplerBridge
import com.example.data.model.ChatMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

fun MainViewModel.setPrimaryApiKey(key: String) {
    apiKeyManager.setPrimaryApiKey(key)
}

fun MainViewModel.setPendingComposerPrefillText(text: String?) {
    _pendingComposerPrefillText.value = text
}

fun MainViewModel.consumePendingComposerPrefillText(): String? {
    val value = _pendingComposerPrefillText.value
    _pendingComposerPrefillText.value = null
    return value
}

fun MainViewModel.stageMediaForAnalysis(uri: Uri, mimeType: String) {
    _stagedMediaUri.value = uri
    _stagedMediaType.value = mimeType
    if (mimeType.startsWith("video/", ignoreCase = true) || mimeType.startsWith("image/", ignoreCase = true)) {
        stageFile(uri, getApplication())
    }
}

fun MainViewModel.clearStagedMedia() {
    _stagedMediaUri.value = null
    _stagedMediaType.value = null
}

/**
 * Generates an image using Gemini Image model, saves it locally, and posts it to the chat.
 */
fun MainViewModel.generateImageAndPostToChat(prompt: String, aspectRatio: String) {
    if (prompt.isBlank()) return
    val currentId = _currentChatId.value ?: 0L
    if (currentId <= 0L) {
        _errorMessage.value = "Select or create a chat to generate images."
        return
    }

    viewModelScope.launch {
        _isGenerating.value = true
        _errorMessage.value = null
        try {
            // Add optimistic user message for the request
            val userMsg = ChatMessage(
                chatId = currentId,
                sender = "user",
                content = "Generate a $aspectRatio image: $prompt",
                timestamp = System.currentTimeMillis()
            ).sanitizeForPersistence()
            bufferManager.appendMessage(userMsg)

            val bitmap = geminiRepository.generateImage(prompt, aspectRatio)
            if (bitmap != null) {
                val file = java.io.File(getApplication<Application>().cacheDir, "generated_${System.currentTimeMillis()}.png")
                file.outputStream().use { out ->
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                }
                val uri = androidx.core.content.FileProvider.getUriForFile(
                    getApplication(),
                    "${getApplication<Application>().packageName}.fileprovider",
                    file
                )

                val assistantMsg = ChatMessage(
                    chatId = currentId,
                    sender = "model",
                    content = "Here is your generated $aspectRatio image for: $prompt",
                    timestamp = System.currentTimeMillis(),
                    attachmentUri = uri.toString(),
                    attachmentName = file.name,
                    attachmentMimeType = "image/png",
                    attachmentSizeBytes = file.length()
                ).sanitizeForPersistence()
                bufferManager.appendMessage(assistantMsg)
                chatRepository.insertMessage(assistantMsg)
                pushTurnToNexusBridge(assistantMsg)
            } else {
                _errorMessage.value = "Failed to generate image. Ensure you are on the Firebase Blaze plan."
            }
        } catch (e: Exception) {
            _errorMessage.value = "Error generating image: ${e.localizedMessage}"
        } finally {
            _isGenerating.value = false
        }
    }
}

fun MainViewModel.setBackupApiKey(key: String) {
    apiKeyManager.setBackupApiKey(key)
}

fun MainViewModel.toggleActiveKey() {
    apiKeyManager.toggleActiveKey()
}

fun MainViewModel.resetToPrimaryApiKey() {
    apiKeyManager.resetToPrimary()
}

/**
 * Purges active view model session state and reloads the fresh message thread for a chat.
 */
fun MainViewModel.purgeActiveSessionState(chatId: Long) {
    if (_currentChatId.value == chatId) {
        _streamingText.value = null
        _errorMessage.value = null
        activeGenerationJob?.cancel()
        activeGenerationJob = null
        _isGenerating.value = false
        bufferManager.detachChat()
        ChromeBridgeSocketManager.forceResetAndClear(getApplication(), preserveDiskCache = _preserveCacheAcrossSessions.value)
        viewModelScope.launch {
            bufferManager.preloadAndAttachChat(chatId)
        }
    }
}

fun MainViewModel.loadOlderMessages() {
    viewModelScope.launch {
        bufferManager.loadOlderMessagesChunk()
    }
}

fun MainViewModel.setBufferSizeLimit(limit: Int) {
    bufferManager.setBufferSizeLimit(limit)
}

fun MainViewModel.setMaxBufferTurns(limit: Int) {
    bufferManager.setMaxBufferTurns(limit)
}

fun MainViewModel.setUserTurnBufferLimit(limit: Int) {
    bufferManager.setUserTurnBufferLimit(limit)
}

fun MainViewModel.togglePinnedMessage(messageId: Long): Boolean {
    val pinned = com.example.util.AppSettingsManager.togglePinnedMessage(getApplication(), messageId)
    bufferManager.refreshPinnedStateMetrics()
    return pinned
}

/**
 * Clears all transient UI error banners, attachment staging errors, Google/Firebase auth errors,
 * Adaptive Sync worker error summaries, and resets FAILED `SyncQueueOperationEntity` rows back to QUEUED.
 */
fun MainViewModel.clearAllErrors(clearCoordinatorToo: Boolean = true) {
    _errorMessage.value = null
    clearAttachmentStagingError()
    _cloudVaultStatusMessage.value = null
    if (clearCoordinatorToo) {
        com.example.util.SyncErrorAndFlushCoordinator.clearAllErrorsEverywhere(
            context = getApplication(),
            triggerFlushAfterReset = false,
            reason = "flush_ram_or_clear_all"
        )
    }
}

/**
 * One-Tap Flush / Empty RAM Buffer control:
 * Clears both the in-memory rolling/active turn buffer AND transient disk cache files back to 0
 * transient turns without deleting saved Room SQLite chats, and clears transient sync/UI errors.
 */
fun MainViewModel.flushRamAndTransientDiskBuffer(): Int {
    val flushed = bufferManager.flushRamAndTransientDiskBuffer(_currentChatId.value)
    clearAllErrors(clearCoordinatorToo = true)
    return flushed
}

/**
 * Clears the active in-memory hot window (`ChatMemoryBufferManager.clear()`) without deleting Room database records.
 */
fun MainViewModel.clearActiveInMemoryBuffer() {
    bufferManager.clear()
}

/**
 * Alias for clearing the active in-memory RAM window (`ChatMemoryBufferManager.clear()`).
 */
fun MainViewModel.clearActiveRamWindow() {
    bufferManager.clear()
}

/**
 * Purges staged ephemeral disk cache files and resets system hygiene (`forceResetAndClear()`).
 */
fun MainViewModel.forceResetAndClear(): com.example.util.HygieneResetResult {
    bufferManager.forceResetAndClear()
    return forceResetAndClearSystemHygiene()
}

fun MainViewModel.purgeDiskCache() {
    _currentChatId.value?.let { id ->
        bufferManager.clearDiskCache(id)
    } ?: run {
        bufferManager.flushRamAndTransientDiskBuffer(null)
    }
}

fun MainViewModel.clearIncomingDiskCache() {
    _currentChatId.value?.let { id ->
        bufferManager.clearIncomingDiskCache(id)
    }
}

fun MainViewModel.clearOutgoingDiskCache() {
    _currentChatId.value?.let { id ->
        bufferManager.clearOutgoingDiskCache(id)
    }
}

fun MainViewModel.addMediaAttachments(uris: List<Uri>, context: android.content.Context = getApplication()) {
    val current = _attachedMediaUris.value.toMutableList()
    viewModelScope.launch {
        for (uri in uris) {
            if (current.size < 3 && !current.contains(uri)) {
                val processedUri = try {
                    val isVideo = com.example.media.MediaAttachmentManager.isVideoUri(context, uri)
                    if (!isVideo) {
                        com.example.media.MediaAttachmentManager.compressAndCacheImage(context, uri)
                    } else {
                        uri
                    }
                } catch (_: Exception) {
                    uri
                }
                current.add(processedUri)
            }
        }
        _attachedMediaUris.value = current
        if (current.isNotEmpty()) {
            val first = current.first()
            _attachedImageUri.value = first
            stageFile(first, context)
        }
    }
}

fun MainViewModel.removeMediaAttachment(uri: Uri) {
    val updated = _attachedMediaUris.value.filter { it != uri }
    _attachedMediaUris.value = updated
    if (_attachedImageUri.value == uri) {
        val next = updated.firstOrNull()
        _attachedImageUri.value = next
        if (next != null) {
            stageFile(next, getApplication())
        } else {
            clearAttachedImage()
        }
    }
}

fun MainViewModel.clearMediaAttachments() {
    _attachedMediaUris.value = emptyList()
    clearAttachedImage()
}

fun MainViewModel.stageAttachedImageUri(uri: Uri?, context: android.content.Context = getApplication()) {
    if (uri == null) {
        clearAttachedImage()
        return
    }
    _attachedImageUri.value = uri
    stageFile(uri, context)
}

fun MainViewModel.clearAttachedImage() {
    val clearedUri = _attachedImageUri.value
    if (clearedUri != null &&
        isSystemClipboardMonitorInitialized &&
        (lastAutoStagedClipboardImageUri == clearedUri ||
            lastStagedSourceClipboardUri != null ||
            systemClipboardMonitor.snapshot.value?.imageUri == clearedUri)
    ) {
        systemClipboardMonitor.markCurrentImageClipDismissed()
    }
    lastAutoStagedClipboardImageUri = null
    lastStagedSourceClipboardUri = null
    _attachedImageUri.value = null
    _attachedMediaUris.value = emptyList()
    _stagedMediaUri.value = null
    _stagedMediaType.value = null
    lastStageFileFailedUnacknowledged = false
    _attachmentStagingError.value = null
    val stagedMime = _stagedAttachment.value?.mimeType.orEmpty()
    if (stagedMime.startsWith("image/", ignoreCase = true) ||
        stagedMime.startsWith("video/", ignoreCase = true)
    ) {
        _stagedAttachment.value = null
    }
}

fun MainViewModel.stageClipboardImageUri(
    uri: Uri,
    context: android.content.Context = getApplication(),
    mimeTypeHint: String? = null,
    forceFromUserAction: Boolean = true
): Boolean {
    return try {
        lastStagedSourceClipboardUri = uri
        lastAutoStagedClipboardImageUri = if (forceFromUserAction) null else uri
        activeStageFileJob?.cancel()
        _isStagingAttachment.value = true
        lastStageFileFailedUnacknowledged = false
        _attachmentStagingError.value = null
        _errorMessage.value = null
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val copyResult = com.example.media.MediaAttachmentManager.copyClipboardImageToOfflineAttachments(
                    context = context,
                    uri = uri,
                    mimeTypeHint = mimeTypeHint
                )
                when (copyResult) {
                    is com.example.media.CachedCopyResult.Success -> {
                        val localUri = copyResult.uri
                        val updatedMedia = (_attachedMediaUris.value + localUri).distinct().take(3)
                        _attachedMediaUris.value = updatedMedia
                        _attachedImageUri.value = localUri
                        stageFile(localUri, context)
                    }
                    is com.example.media.CachedCopyResult.TooLarge -> {
                        val maxMb = copyResult.limitBytes / (1024L * 1024L)
                        lastStageFileFailedUnacknowledged = true
                        _attachmentStagingError.value = "Clipboard image exceeds the $maxMb MB limit."
                        _isStagingAttachment.value = false
                    }
                    is com.example.media.CachedCopyResult.Error -> {
                        lastStageFileFailedUnacknowledged = true
                        _attachmentStagingError.value = "Could not paste clipboard image: ${copyResult.message}"
                        _isStagingAttachment.value = false
                    }
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                lastStageFileFailedUnacknowledged = true
                _attachmentStagingError.value = "Could not paste clipboard image: ${t.localizedMessage ?: t.message ?: "Unreadable URI"}"
                _isStagingAttachment.value = false
            }
        }
        true
    } catch (_: Exception) {
        false
    }
}

// Inspects Android's ClipboardManager.primaryClipDescription for an image/* MIME type (PNG, JPEG, WEBP, HEIC, GIF).
// Copies the content:// stream via ContentResolver into filesDir/offline_attachments and stages it into the preview tray.
fun MainViewModel.checkAndStageClipboardImage(
    context: android.content.Context = getApplication(),
    forceFromUserAction: Boolean = true
): Boolean {
    return try {
        systemClipboardMonitor.startListening()
        val clipboardManager = com.example.util.ClipboardHelper.resolveClipboardManager(context)
        val descHasImage = clipboardManager?.primaryClipDescription?.hasMimeType("image/*") == true
        val snapshot = systemClipboardMonitor.syncNow(
            reason = if (forceFromUserAction) "user_paste_clipboard_image" else "auto_clipboard_sync"
        )
        val snapshotHasImageMime = snapshot?.mimeTypes?.any { it.startsWith("image/", ignoreCase = true) } == true
        if (!descHasImage && !snapshotHasImageMime && !com.example.util.ClipboardHelper.hasClipboardImage(context)) {
            if (snapshot?.imageUri == null) return false
        }
        val uriWithMime = com.example.util.ClipboardHelper.findReadableImageWithMime(context)
        val imageUri = uriWithMime?.first ?: snapshot?.imageUri ?: return false
        val mimeHint = uriWithMime?.second ?: snapshot?.mimeTypes?.firstOrNull { it.startsWith("image/", ignoreCase = true) }
        if (!forceFromUserAction && snapshot != null && !systemClipboardMonitor.shouldAutoStageImage(snapshot)) {
            return false
        }
        if (_attachedImageUri.value != imageUri && lastStagedSourceClipboardUri != imageUri) {
            return stageClipboardImageUri(
                uri = imageUri,
                context = context,
                mimeTypeHint = mimeHint,
                forceFromUserAction = forceFromUserAction
            )
        }
        true
    } catch (_: Exception) {
        false
    }
}

fun MainViewModel.stageFile(uri: Uri, context: android.content.Context) {
    activeStageFileJob?.cancel()
    _isStagingAttachment.value = true
    lastStageFileFailedUnacknowledged = false
    _attachmentStagingError.value = null
    _errorMessage.value = null
    lateinit var launchedStageJob: kotlinx.coroutines.Job
    launchedStageJob = viewModelScope.launch(Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.LAZY) {
        var tempCachedFileToCleanOnReject: java.io.File? = null
        try {
            val contentResolver = context.contentResolver
            val meta = com.example.media.MediaAttachmentManager.queryDisplayNameAndSize(context, uri)
            var fileName = meta.displayName
            val rawMimeType = runCatching { contentResolver.getType(uri) }.getOrNull()
            val preliminaryMime = ChatMemoryBufferManager.resolveAttachmentMimeType(
                rawMimeType = rawMimeType,
                fileName = fileName,
                uriString = uri.toString()
            )
            val isVideoEarly = preliminaryMime.startsWith("video/", ignoreCase = true) ||
                com.example.media.MediaAttachmentManager.isVideoUri(context, uri)
            val isImageEarly = preliminaryMime.startsWith("image/", ignoreCase = true) ||
                fileName.endsWith(".png", true) || fileName.endsWith(".jpg", true) ||
                fileName.endsWith(".jpeg", true) || fileName.endsWith(".webp", true) ||
                fileName.endsWith(".heic", true) || fileName.endsWith(".heif", true)
            val isAudioEarly = preliminaryMime.startsWith("audio/", ignoreCase = true) ||
                fileName.endsWith(".mp3", true) || fileName.endsWith(".wav", true) ||
                fileName.endsWith(".m4a", true) || fileName.endsWith(".ogg", true) ||
                fileName.endsWith(".aac", true) || fileName.endsWith(".flac", true)
            val isMediaOrAudioEarly = isVideoEarly || isImageEarly || isAudioEarly

            // 1. Validate MIME, extension, and reported size BEFORE streaming bytes from SAF / downloads
            when (val earlyCheck = com.example.media.DocumentTextExtractor.validateMetadataEarly(
                fileName = fileName,
                mimeType = rawMimeType ?: preliminaryMime,
                reportedSizeBytes = meta.reportedSizeBytes,
                isMediaOrAudio = isMediaOrAudioEarly
            )) {
                is com.example.media.DocumentValidationResult.Rejected -> {
                    lastStageFileFailedUnacknowledged = true
                    _attachmentStagingError.value = earlyCheck.reason
                    return@launch
                }
                com.example.media.DocumentValidationResult.Valid -> Unit
            }

            val isLikelyPdf = ChatMemoryBufferManager.isPdfAttachment(fileName, rawMimeType, uri.toString())
            val maxCopyBytes = when {
                isLikelyPdf -> ChatMemoryBufferManager.MAX_INLINE_MULTIMODAL_BYTES.toLong()
                isMediaOrAudioEarly -> 64L * 1024L * 1024L
                else -> com.example.media.DocumentTextExtractor.MAX_NON_PDF_DOCUMENT_BYTES
            }

            // 2. Bounded, timeout-guarded copy into app-private filesDir/offline_attachments/ (or reuse if already staged there)
            val existingOfflineFile = if (uri.scheme.equals("file", ignoreCase = true) && !uri.path.isNullOrBlank()) {
                val candidate = java.io.File(uri.path!!)
                val offlineDirPath = runCatching {
                    com.example.media.MediaAttachmentManager.getOfflineAttachmentsDir(context).canonicalPath
                }.getOrNull()
                val candidateParentPath = runCatching { candidate.parentFile?.canonicalPath }.getOrNull()
                if (candidate.exists() && candidate.isFile && offlineDirPath != null && candidateParentPath == offlineDirPath) {
                    candidate
                } else {
                    null
                }
            } else {
                null
            }

            val copyResult = if (existingOfflineFile != null) {
                val header = existingOfflineFile.inputStream().use { input ->
                    val buf = ByteArray(64)
                    val read = input.read(buf)
                    if (read <= 0) ByteArray(0) else buf.copyOf(read)
                }
                com.example.media.CachedCopyResult.Success(
                    uri = Uri.fromFile(existingOfflineFile),
                    byteCount = existingOfflineFile.length(),
                    headerBytes = header
                )
            } else {
                kotlinx.coroutines.withTimeoutOrNull(
                    com.example.media.DocumentTextExtractor.STREAM_COPY_TIMEOUT_MS
                ) {
                    com.example.media.MediaAttachmentManager.copyUriToOfflineAttachmentsBounded(
                        context = context,
                        uri = uri,
                        originalFileName = fileName,
                        maxBytes = maxCopyBytes
                    )
                } ?: run {
                    lastStageFileFailedUnacknowledged = true
                    _attachmentStagingError.value = "Timed out reading $fileName from storage provider."
                    return@launch
                }
            }

            val (resolvedUri, headerBytes, copiedByteCount) = when (copyResult) {
                is com.example.media.CachedCopyResult.Success -> {
                    if (copyResult.uri.scheme == "file" && copyResult.uri.path != null) {
                        tempCachedFileToCleanOnReject = java.io.File(copyResult.uri.path!!)
                    }
                    Triple(copyResult.uri, copyResult.headerBytes, copyResult.byteCount)
                }
                is com.example.media.CachedCopyResult.TooLarge -> {
                    val maxMb = copyResult.limitBytes / (1024L * 1024L)
                    lastStageFileFailedUnacknowledged = true
                    _attachmentStagingError.value = "$fileName exceeds the $maxMb MB attachment limit."
                    return@launch
                }
                is com.example.media.CachedCopyResult.Error -> {
                    lastStageFileFailedUnacknowledged = true
                    _attachmentStagingError.value = "Could not read $fileName: ${copyResult.message}"
                    return@launch
                }
            }

            if (copiedByteCount <= 0L) {
                runCatching { tempCachedFileToCleanOnReject?.delete() }
                lastStageFileFailedUnacknowledged = true
                _attachmentStagingError.value = "Could not read $fileName (empty or inaccessible file)."
                return@launch
            }

            val resolvedMime = runCatching { contentResolver.getType(resolvedUri) }.getOrNull() ?: rawMimeType
            val inferredMime = ChatMemoryBufferManager.resolveAttachmentMimeType(
                rawMimeType = resolvedMime,
                fileName = fileName,
                uriString = resolvedUri.toString()
            )
            val isVideo = inferredMime.startsWith("video/", ignoreCase = true) ||
                com.example.media.MediaAttachmentManager.isVideoUri(context, resolvedUri)

            if (isVideo) {
                val studioLimitMb = com.example.util.AppSettingsManager.getLocalStudioStorageLimitMb(context)
                val sampled = com.example.media.VideoMultimodalSampler.sampleVideoForGemini(
                    context = context,
                    videoUri = resolvedUri
                )
                if (sampled.primaryBytes.isEmpty()) {
                    lastStageFileFailedUnacknowledged = true
                    _attachmentStagingError.value = "Unable to sample frames or clip from video ($fileName)."
                    return@launch
                }
                val studioLimitBytes = studioLimitMb.toLong() * 1024L * 1024L
                if (sampled.primaryBytes.size.toLong() > studioLimitBytes) {
                    lastStageFileFailedUnacknowledged = true
                    _attachmentStagingError.value = "Sampled video exceeds the $studioLimitMb MB studio storage limit."
                    return@launch
                }
                val cleanVideoName = if (fileName == "attachment") "attached_video.mp4" else fileName
                val totalSampleBytes = sampled.primaryBytes.size.toLong() +
                    sampled.additionalParts.sumOf { it.first.size.toLong() }

                runCatching {
                    val projectId = "chat_${_currentChatId.value ?: 0L}"
                    val snippetId = "video_sample_${System.currentTimeMillis()}"
                    val checksum = java.security.MessageDigest.getInstance("SHA-256")
                        .digest(sampled.primaryBytes)
                        .joinToString("") { "%02x".format(it) }
                    val dao = database.projectStudioDao()
                    dao.upsertVideoSnippet(
                        com.example.data.model.VideoClipboardSnippetEntity(
                            snippetId = snippetId,
                            projectId = projectId,
                            sourceVideoId = resolvedUri.toString(),
                            localClipPath = resolvedUri.toString(),
                            startMs = 0L,
                            endMs = sampled.durationMs.coerceAtLeast(1000L),
                            durationMs = sampled.durationMs.coerceAtLeast(1000L),
                            sha256Checksum = checksum
                        )
                    )
                    dao.upsertMediaAsset(
                        com.example.data.model.MediaAssetQueueEntity(
                            assetId = snippetId,
                            projectId = projectId,
                            sha256Checksum = checksum,
                            mimeCategory = sampled.primaryMimeType,
                            byteSize = totalSampleBytes
                        )
                    )
                }

                _stagedMediaUri.value = resolvedUri
                _stagedMediaType.value = sampled.primaryMimeType
                _attachedImageUri.value = resolvedUri
                _stagedAttachment.value = AttachmentPayload(
                    uri = resolvedUri,
                    fileName = cleanVideoName,
                    mimeType = sampled.primaryMimeType,
                    bytes = sampled.primaryBytes,
                    sizeBytes = sampled.primaryBytes.size.toLong(),
                    additionalParts = sampled.additionalParts,
                    summaryNote = sampled.summaryNote,
                    isPreExtractedUtf8Text = false
                )
                android.util.Log.d("AttachmentBuild", "[Attachment-Build] name=$cleanVideoName, mime=${sampled.primaryMimeType}, size=${sampled.primaryBytes.size}, mode=VIDEO_MULTIMODAL")
                kotlinx.coroutines.withContext(Dispatchers.Main) {
                    runCatching {
                        android.widget.Toast.makeText(context, "Attached $cleanVideoName", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
                return@launch
            }

            val isImage = inferredMime.startsWith("image/", ignoreCase = true) ||
                fileName.endsWith(".png", true) || fileName.endsWith(".jpg", true) ||
                fileName.endsWith(".jpeg", true) || fileName.endsWith(".webp", true) ||
                fileName.endsWith(".heic", true) || fileName.endsWith(".heif", true)
            val isAudio = inferredMime.startsWith("audio/", ignoreCase = true) ||
                fileName.endsWith(".mp3", true) || fileName.endsWith(".wav", true) ||
                fileName.endsWith(".m4a", true) || fileName.endsWith(".ogg", true) ||
                fileName.endsWith(".aac", true) || fileName.endsWith(".flac", true)

            // 3. Validate magic bytes BEFORE reading/extracting the full document into RAM
            when (val headerCheck = com.example.media.DocumentTextExtractor.validateHeaderBytes(
                headerBytes = headerBytes,
                fileName = fileName,
                mimeType = resolvedMime ?: inferredMime,
                isMediaOrAudio = isImage || isAudio
            )) {
                is com.example.media.DocumentValidationResult.Rejected -> {
                    runCatching { tempCachedFileToCleanOnReject?.delete() }
                    lastStageFileFailedUnacknowledged = true
                    _attachmentStagingError.value = headerCheck.reason
                    return@launch
                }
                com.example.media.DocumentValidationResult.Valid -> Unit
            }

            val rawBytes = if (isImage) {
                val compressedUri = com.example.media.MediaAttachmentManager.compressAndCacheImage(context, resolvedUri)
                contentResolver.openInputStream(compressedUri)?.use { it.readBytes() } ?: byteArrayOf()
            } else {
                contentResolver.openInputStream(resolvedUri)?.use { it.readBytes() } ?: byteArrayOf()
            }

            if (rawBytes.isEmpty()) {
                runCatching { tempCachedFileToCleanOnReject?.delete() }
                lastStageFileFailedUnacknowledged = true
                _attachmentStagingError.value = "Could not read $fileName (empty or inaccessible file)."
                return@launch
            }

            val isPdf = ChatMemoryBufferManager.isPdfAttachment(fileName, resolvedMime, resolvedUri.toString()) ||
                ChatMemoryBufferManager.hasPdfMagicHeader(rawBytes)

            var finalMime = when {
                isPdf -> "application/pdf"
                isImage -> "image/jpeg"
                else -> inferredMime
            }

            val cachedLocalFile = resolvedUri.path?.let { java.io.File(it) }?.takeIf { it.exists() }
            val shouldAttemptTextExtraction = !isImage && !isAudio && !isVideo
            var extractedDocumentText = ""
            if (shouldAttemptTextExtraction) {
                val extractedOrNull = kotlinx.coroutines.withTimeoutOrNull(
                    com.example.media.DocumentTextExtractor.STREAM_COPY_TIMEOUT_MS
                ) {
                    com.example.media.DocumentTextExtractor.extractReadableText(
                        bytes = rawBytes,
                        fileName = fileName,
                        mimeType = finalMime,
                        maxChars = com.example.media.DocumentTextExtractor.OFFLINE_ATTACHMENT_MAX_CHARS,
                        localFile = cachedLocalFile
                    )
                }
                if (extractedOrNull == null) {
                    runCatching { tempCachedFileToCleanOnReject?.delete() }
                    lastStageFileFailedUnacknowledged = true
                    _attachmentStagingError.value = "Timed out extracting readable text from $fileName."
                    return@launch
                }
                extractedDocumentText = extractedOrNull
                if (!isPdf && extractedDocumentText.isBlank()) {
                    runCatching { tempCachedFileToCleanOnReject?.delete() }
                    lastStageFileFailedUnacknowledged = true
                    _attachmentStagingError.value = "Could not extract readable text from $fileName."
                    return@launch
                }
                if (!isPdf && (finalMime.isBlank() || finalMime.equals("application/octet-stream", ignoreCase = true))) {
                    finalMime = "text/plain"
                }
            }

            val hasPreExtractedUtf8Text = shouldAttemptTextExtraction && extractedDocumentText.isNotBlank()
            val payloadBytes = if (hasPreExtractedUtf8Text) {
                extractedDocumentText.toByteArray(Charsets.UTF_8)
            } else {
                rawBytes
            }

            val serializationMode = when {
                isPdf && hasPreExtractedUtf8Text -> "PDF_TEXT_INLINE"
                isPdf -> "PDF_INLINE"
                isImage -> "IMAGE_INLINE"
                isAudio -> "AUDIO_INLINE"
                isVideo -> "VIDEO_INLINE"
                else -> "UTF8_TEXT_PART"
            }

            android.util.Log.d("AttachmentBuild", "[Attachment-Build] name=$fileName, mime=$finalMime, rawSize=${rawBytes.size}, payloadSize=${payloadBytes.size}, mode=$serializationMode")

            if (isPdf && !hasPreExtractedUtf8Text && rawBytes.size > ChatMemoryBufferManager.MAX_INLINE_MULTIMODAL_BYTES) {
                runCatching { tempCachedFileToCleanOnReject?.delete() }
                lastStageFileFailedUnacknowledged = true
                _attachmentStagingError.value = "PDF ($fileName) exceeds Gemini's 20 MB multimodal attachment limit."
                return@launch
            }

            if (isImage) {
                _attachedImageUri.value = resolvedUri
                if (fileName == "attachment") {
                    fileName = "attached_image.jpg"
                }
            } else if (isPdf && fileName == "attachment") {
                fileName = "document.pdf"
            }

            lastStageFileFailedUnacknowledged = false
            _stagedAttachment.value = AttachmentPayload(
                uri = resolvedUri,
                fileName = fileName,
                mimeType = finalMime,
                bytes = payloadBytes,
                sizeBytes = rawBytes.size.toLong(),
                isPreExtractedUtf8Text = hasPreExtractedUtf8Text
            )
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                runCatching {
                    android.widget.Toast.makeText(context, "Attached $fileName", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            runCatching { tempCachedFileToCleanOnReject?.delete() }
            throw ce
        } catch (e: Throwable) {
            runCatching { tempCachedFileToCleanOnReject?.delete() }
            android.util.Log.e("MainViewModel", "Failed to stage file: ${e.message}", e)
            lastStageFileFailedUnacknowledged = true
            _attachmentStagingError.value = "Failed to attach file: ${e.localizedMessage ?: e.message ?: "Unreadable file"}"
        } finally {
            if (activeStageFileJob === launchedStageJob) {
                _isStagingAttachment.value = false
            }
        }
    }
    activeStageFileJob = launchedStageJob
    launchedStageJob.start()
}

fun MainViewModel.stageAttachment(payload: AttachmentPayload) {
    lastStageFileFailedUnacknowledged = false
    _attachmentStagingError.value = null
    _stagedAttachment.value = payload
    if (payload.mimeType.startsWith("image/")) {
        _attachedImageUri.value = payload.uri
    }
}

fun MainViewModel.clearStagedAttachment() {
    val clearedUri = _attachedImageUri.value ?: _stagedAttachment.value?.uri
    if (clearedUri != null &&
        isSystemClipboardMonitorInitialized &&
        (lastAutoStagedClipboardImageUri == clearedUri ||
            lastStagedSourceClipboardUri != null ||
            systemClipboardMonitor.snapshot.value?.imageUri == clearedUri)
    ) {
        systemClipboardMonitor.markCurrentImageClipDismissed()
    }
    lastAutoStagedClipboardImageUri = null
    lastStagedSourceClipboardUri = null
    _stagedAttachment.value = null
    _attachedImageUri.value = null
    _attachedMediaUris.value = emptyList()
    _stagedMediaUri.value = null
    _stagedMediaType.value = null
    lastStageFileFailedUnacknowledged = false
    _attachmentStagingError.value = null
}

fun MainViewModel.clearTriggerBanner() {
    _triggerBanner.value = null
}

fun MainViewModel.dismissScreenshotBanner() {
    _screenshotBanner.value = null
}

fun MainViewModel.stageImage(uri: Uri) {
    viewModelScope.launch(Dispatchers.IO) {
        val result = GeminiCouplerBridge.stageImage(getApplication(), uri)
        if (result != null) {
            _screenshotBanner.value = GeminiCouplerBridge.stagedImageInfo.value
        }
    }
}

fun MainViewModel.stageImageBytes(bytes: ByteArray) {
    viewModelScope.launch(Dispatchers.IO) {
        val result = GeminiCouplerBridge.stageImageBytes(getApplication(), bytes)
        if (result != null) {
            _screenshotBanner.value = GeminiCouplerBridge.stagedImageInfo.value
        }
    }
}

fun MainViewModel.clearStagedImage() {
    GeminiCouplerBridge.clearStagedImage(getApplication())
    _screenshotBanner.value = null
}

fun MainViewModel.checkForRecentScreenshot() {
    screenshotWatcher.checkForRecentScreenshot()
}

fun MainViewModel.dispatchScreenshotToCoupler(chatId: Long, promptText: String) {
    val chat = allChats.value.firstOrNull { it.id == chatId } ?: return
    val messages = rawCurrentMessages.value
    val imageUri = stagedImageUri.value

    GeminiCouplerBridge.launchGeminiAppHandoff(
        context = getApplication(),
        chat = chat,
        messages = messages,
        activeTaskPrompt = promptText.ifBlank { "Analyze this attached screenshot and provide recommendations." },
        imageUri = imageUri
    )

    if (promptText.isNotBlank()) {
        viewModelScope.launch {
            val userMsg = ChatMessage(
                chatId = chatId,
                sender = "user",
                content = "📸 [Attached Screenshot]\n$promptText",
                timestamp = System.currentTimeMillis()
            )
            repository.insertMessage(userMsg)
        }
    }
}

fun MainViewModel.exportCurrentChatAsPlainText(): String {
    val chat = currentChat.value ?: return ""
    val messages = rawCurrentMessages.value
    val sb = java.lang.StringBuilder()
    sb.appendLine("=========================================")
    sb.appendLine("Chat: ${chat.title}")
    sb.appendLine("Wake Word: \"${chat.wakeWord}\"")
    val dateFormat = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
    sb.appendLine("Exported: ${dateFormat.format(java.util.Date())}")
    sb.appendLine("=========================================\n")
    for (msg in messages) {
        val role = if (msg.sender == "user") "User" else "Gemini"
        val time = dateFormat.format(java.util.Date(msg.timestamp))
        sb.appendLine("[$time] $role:")
        sb.appendLine(msg.content)
        sb.appendLine()
    }
    return sb.toString()
}

/**
 * Exports the chat interaction logs stored in the Room database as a JSON string.
 * If [chatId] is provided, exports only that chat session's logs; otherwise exports all active chats.
 */
suspend fun MainViewModel.exportChatInteractionLogsAsJsonString(chatId: Long? = null): String {
    return repository.exportChatInteractionLogsToJsonString(chatId)
}

/**
 * Exports the chat interaction logs stored in Room to a `.json` file inside `cacheDir/exports`.
 */
suspend fun MainViewModel.exportChatInteractionLogsToJsonFile(
    context: android.content.Context = getApplication(),
    chatId: Long? = null
): java.io.File {
    return repository.exportChatInteractionLogsToJsonFile(context, chatId)
}

/**
 * Exports the chat interaction logs stored in Room to a simple `.json` file and shares it
 * via a standard Android `Intent.ACTION_SEND` chooser (`FileProvider`).
 */
fun MainViewModel.shareChatInteractionLogsAsJson(
    context: android.content.Context,
    chatId: Long? = null,
    onError: (String) -> Unit = {}
) {
    viewModelScope.launch {
        try {
            repository.exportAndShareChatInteractionLogs(context, chatId)
        } catch (e: Exception) {
            android.util.Log.e("MainViewModel", "Failed to export and share chat interaction logs JSON", e)
            onError(e.message ?: "Unable to share chat interaction logs")
        }
    }
}

fun MainViewModel.forceResetAndClearSystemHygiene(): com.example.util.HygieneResetResult {
    return com.example.util.AppSettingsManager.forceResetAndClear(
        context = getApplication(),
        relayServer = localSyncServer,
        bufferManager = bufferManager,
        clearAudioBufferCallback = {
            synchronized(voicePcmOutputStream) {
                voicePcmOutputStream.reset()
            }
        },
        preserveDiskCache = false
    )
}
