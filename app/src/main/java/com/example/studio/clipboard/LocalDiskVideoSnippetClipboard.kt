package com.example.studio.clipboard

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.example.data.dao.ProjectStudioDao
import com.example.data.db.AppDatabase
import com.example.data.model.MediaAssetQueueEntity
import com.example.data.model.ProjectStudioEntity
import com.example.data.model.VideoClipboardSnippetEntity
import com.example.util.LocalStorageQuotaMonitor
import com.example.util.StudioDriveOffloadWorker
import com.example.util.StudioStorageBreakdown
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * Outcome of staging a local video file or zero-permission Photo Picker URI into
 * `cacheDir/video_snippet_clipboard`.
 */
sealed interface StageClipResult {
    data class Staged(
        val snippet: VideoClipboardSnippetEntity,
        val byteSize: Long,
        val isHighWaterMarkReached: Boolean
    ) : StageClipResult

    data class DuplicateClip(
        val existingSnippet: VideoClipboardSnippetEntity,
        val sha256Checksum: String
    ) : StageClipResult

    data class QuotaExceeded(
        val requestedBytes: Long,
        val usedStudioCacheBytes: Long,
        val storageLimitBytes: Long,
        val availablePartitionBytes: Long,
        val isPhysicalFloorBreached: Boolean
    ) : StageClipResult

    data class InvalidClip(
        val reason: String
    ) : StageClipResult
}

/**
 * Outcome of applying non-destructive trim bounds (`0 <= startMs < endMs`) to a staged snippet.
 */
sealed interface TrimClipResult {
    data class Updated(
        val snippet: VideoClipboardSnippetEntity
    ) : TrimClipResult

    data class InvalidBounds(
        val startMs: Long,
        val endMs: Long,
        val reason: String
    ) : TrimClipResult

    data class NotFound(
        val snippetId: String
    ) : TrimClipResult
}

/**
 * Google Drive backup state rendered on each snippet card in [VideoSnippetClipboardPanel].
 */
enum class SnippetDriveBackupStatus {
    SAVED_TO_DRIVE,
    QUEUED_FOR_DRIVE,
    LOCAL_CACHE
}

/**
 * Parsed baseline state stored in [VideoClipboardSnippetEntity.originalStateJson] prior to
 * non-destructive trim or clip-order edits.
 */
data class OriginalSnippetStateSnapshot(
    val startMs: Long,
    val endMs: Long,
    val durationMs: Long,
    val selectionOrderIndex: Int,
    val isSelected: Boolean,
    val maxDurationMs: Long
)

/**
 * Enriched UI model combining [VideoClipboardSnippetEntity], resolved local byte size,
 * maximum slider span, undo availability, and Google Drive upload status.
 */
data class VideoClipboardItemUiModel(
    val snippet: VideoClipboardSnippetEntity,
    val fileName: String,
    val byteSize: Long,
    val sourceMaxDurationMs: Long,
    val hasOriginalSnapshot: Boolean,
    val driveStatus: SnippetDriveBackupStatus
)

/**
 * Phase 2A Local Disk Video Snippet Clipboard Manager (`com.example.studio.clipboard`).
 *
 * Responsibilities:
 * - Stages clips inside `cacheDir/video_snippet_clipboard` ONLY after verifying space via
 *   [LocalStorageQuotaMonitor.canAllocateBytes] (1536 MB default Studio quota, 80% high-water mark,
 *   and 256 MB physical partition floor).
 * - Computes streaming 8 KB buffered SHA-256 checksums (`sha256Checksum`) to prevent duplicate
 *   video clip imports without loading full videos into heap memory.
 * - Persists non-destructive trim bounds (`0 <= startMs < endMs`, `durationMs`), multi-clip
 *   ordering (`selectionOrderIndex`), selection toggles (`isSelected`), and Google Drive backup
 *   status (`isSavedToDrive`) in Room (`video_clipboard_snippets`) via [ProjectStudioDao].
 * - Captures an `originalStateJson` baseline snapshot prior to the first trim or order mutation so
 *   users can perform a non-destructive Undo/Restore back to original bounds and order.
 */
class LocalDiskVideoSnippetClipboard(
    private val context: Context,
    private val projectStudioDao: ProjectStudioDao = AppDatabase.getInstance(context).projectStudioDao(),
    private val quotaMonitorProvider: () -> LocalStorageQuotaMonitor = {
        LocalStorageQuotaMonitor(context.applicationContext ?: context)
    }
) {
    constructor(
        context: Context,
        projectStudioDao: ProjectStudioDao,
        quotaMonitor: LocalStorageQuotaMonitor
    ) : this(
        context = context,
        projectStudioDao = projectStudioDao,
        quotaMonitorProvider = { quotaMonitor }
    )

    private val appContext: Context = context.applicationContext ?: context
    private val mutationMutex = Mutex()

    val clipboardDirectory: File
        get() = File(appContext.cacheDir, LocalStorageQuotaMonitor.DIR_VIDEO_SNIPPET_CLIPBOARD)

    fun currentStorageBreakdown(): StudioStorageBreakdown {
        return quotaMonitorProvider().getUsageBreakdown()
    }

    /**
     * Reactive stream of ordered [VideoClipboardItemUiModel] items for [projectId], joining
     * `video_clipboard_snippets` with `media_asset_queues` Drive upload states.
     */
    fun observeClipboardItems(
        projectId: String = DEFAULT_CLIPBOARD_PROJECT_ID
    ): Flow<List<VideoClipboardItemUiModel>> {
        return combine(
            projectStudioDao.observeClipboardSnippetsOrdered(projectId),
            projectStudioDao.observeAssetQueueForProject(projectId)
        ) { snippets, queuedAssets ->
            val assetById = queuedAssets.associateBy { it.assetId }
            val assetBySha = queuedAssets
                .filter { it.sha256Checksum.isNotBlank() }
                .associateBy { it.sha256Checksum.lowercase(Locale.US) }

            snippets.map { snippet ->
                val resolvedFile = resolveClipFile(snippet.localClipPath)
                val byteSize = if (resolvedFile.exists() && resolvedFile.isFile) {
                    resolvedFile.length().coerceAtLeast(0L)
                } else {
                    0L
                }
                val parsedSnapshot = parseOriginalStateSnapshot(snippet.originalStateJson)
                val maxDurationMs = maxOf(
                    snippet.endMs,
                    parsedSnapshot?.maxDurationMs ?: 0L,
                    parsedSnapshot?.endMs ?: 0L,
                    1_000L
                )
                val matchedAsset = assetById[buildDriveAssetId(snippet.snippetId)]
                    ?: assetBySha[snippet.sha256Checksum.lowercase(Locale.US)]

                val driveStatus = when {
                    snippet.isSavedToDrive ||
                        (matchedAsset != null && !matchedAsset.remoteDriveFileId.isNullOrBlank()) -> {
                        SnippetDriveBackupStatus.SAVED_TO_DRIVE
                    }
                    matchedAsset != null -> SnippetDriveBackupStatus.QUEUED_FOR_DRIVE
                    else -> SnippetDriveBackupStatus.LOCAL_CACHE
                }

                VideoClipboardItemUiModel(
                    snippet = snippet,
                    fileName = resolveDisplayFileName(snippet, resolvedFile),
                    byteSize = byteSize,
                    sourceMaxDurationMs = maxDurationMs,
                    hasOriginalSnapshot = parsedSnapshot != null,
                    driveStatus = driveStatus
                )
            }
        }
    }

    suspend fun getOrderedSnippetsSync(
        projectId: String = DEFAULT_CLIPBOARD_PROJECT_ID
    ): List<VideoClipboardSnippetEntity> = withContext(Dispatchers.IO) {
        projectStudioDao.getClipboardSnippetsOrderedSync(projectId)
    }

    /**
     * Computes a lowercase 64-character hex SHA-256 digest of [file] using an 8 KB streaming buffer.
     */
    fun computeStreamingSha256(file: File): String {
        require(file.exists() && file.isFile) { "Cannot hash missing or non-regular file: ${file.path}" }
        return file.inputStream().buffered(STREAM_BUFFER_BYTES).use { stream ->
            computeStreamingSha256(stream)
        }
    }

    /**
     * Computes a lowercase 64-character hex SHA-256 digest from [inputStream] using an 8 KB buffer.
     */
    fun computeStreamingSha256(inputStream: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        var read = inputStream.read(buffer)
        while (read > 0) {
            digest.update(buffer, 0, read)
            read = inputStream.read(buffer)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Stages an existing local [sourceFile] into `cacheDir/video_snippet_clipboard` after verifying
     * Studio quota + physical partition floor and deduplicating via streaming SHA-256.
     */
    suspend fun stageVideoFile(
        sourceFile: File,
        projectId: String = DEFAULT_CLIPBOARD_PROJECT_ID,
        sourceVideoId: String = sourceFile.name,
        preferredFileName: String = sourceFile.name,
        startMs: Long = 0L,
        endMs: Long? = null,
        isSelected: Boolean = false
    ): StageClipResult = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            if (!sourceFile.exists() || !sourceFile.isFile) {
                return@withLock StageClipResult.InvalidClip("Source video file does not exist.")
            }
            val byteSize = sourceFile.length()
            if (byteSize <= 0L) {
                return@withLock StageClipResult.InvalidClip("Source video file is empty (0 bytes).")
            }

            val cleanProjectId = projectId.trim().ifBlank { DEFAULT_CLIPBOARD_PROJECT_ID }
            val quotaMonitor = quotaMonitorProvider()
            if (!quotaMonitor.canAllocateBytes(byteSize)) {
                return@withLock buildQuotaExceededResult(quotaMonitor, byteSize)
            }

            val sha256 = runCatching { computeStreamingSha256(sourceFile) }.getOrElse { err ->
                return@withLock StageClipResult.InvalidClip(
                    "Unable to hash source clip: ${err.localizedMessage ?: "I/O error"}"
                )
            }

            val existingDuplicate = projectStudioDao.findSnippetBySha256InProjectSync(cleanProjectId, sha256)
            if (existingDuplicate != null) {
                return@withLock StageClipResult.DuplicateClip(
                    existingSnippet = existingDuplicate,
                    sha256Checksum = sha256
                )
            }

            val detectedDurationMs = probeVideoDurationMsOrDefault(sourceFile)
            val resolvedEndMs = endMs ?: detectedDurationMs
            if (!isValidTrimRange(startMs, resolvedEndMs)) {
                return@withLock StageClipResult.InvalidClip(
                    "Invalid clip trim range ($startMs ms .. $resolvedEndMs ms): require 0 <= startMs < endMs."
                )
            }

            val snippetId = generateSnippetId()
            val targetDir = clipboardDirectory.apply { if (!exists()) mkdirs() }
            val stagedFile = allocateUniqueStagedFile(targetDir, preferredFileName, snippetId)

            val copiedOk = runCatching {
                sourceFile.inputStream().buffered(STREAM_BUFFER_BYTES).use { input ->
                    stagedFile.outputStream().buffered(STREAM_BUFFER_BYTES).use { output ->
                        val buffer = ByteArray(STREAM_BUFFER_BYTES)
                        var bytesRead = input.read(buffer)
                        while (bytesRead > 0) {
                            output.write(buffer, 0, bytesRead)
                            bytesRead = input.read(buffer)
                        }
                        output.flush()
                    }
                }
                true
            }.getOrElse {
                runCatching { stagedFile.delete() }
                false
            }

            if (!copiedOk || !stagedFile.exists() || stagedFile.length() <= 0L) {
                runCatching { stagedFile.delete() }
                return@withLock StageClipResult.InvalidClip("Failed to stage video clip to local cache.")
            }

            ensureProjectStudioExists(cleanProjectId)
            val existingSnippets = projectStudioDao.getClipboardSnippetsOrderedSync(cleanProjectId)
            val nextOrderIndex = if (existingSnippets.isEmpty()) {
                0
            } else {
                existingSnippets.maxOf { it.selectionOrderIndex } + 1
            }

            val cleanDisplayName = sanitizeFileName(preferredFileName)
            val entity = VideoClipboardSnippetEntity(
                snippetId = snippetId,
                projectId = cleanProjectId,
                sourceVideoId = sourceVideoId.trim().ifBlank { cleanDisplayName },
                localClipPath = stagedFile.absolutePath,
                startMs = startMs,
                endMs = resolvedEndMs,
                durationMs = resolvedEndMs - startMs,
                sha256Checksum = sha256,
                isSelected = isSelected,
                selectionOrderIndex = nextOrderIndex,
                originalStateJson = EMPTY_ORIGINAL_STATE_JSON,
                isSavedToDrive = false,
                createdAt = System.currentTimeMillis()
            )
            projectStudioDao.upsertVideoSnippet(entity)

            val refreshedMonitor = quotaMonitorProvider()
            StageClipResult.Staged(
                snippet = entity,
                byteSize = stagedFile.length(),
                isHighWaterMarkReached = refreshedMonitor.isHighWaterMarkReached()
            )
        }
    }

    /**
     * Stages a video selected via Android's zero-permission Photo Picker (`PickVisualMedia.VideoOnly`)
     * or SAF [Uri] into `cacheDir/video_snippet_clipboard`, enforcing quota before and during
     * streaming copy while computing SHA-256 on the fly.
     */
    suspend fun stageVideoUri(
        uri: Uri,
        projectId: String = DEFAULT_CLIPBOARD_PROJECT_ID,
        preferredFileName: String? = null,
        startMs: Long = 0L,
        endMs: Long? = null,
        isSelected: Boolean = false
    ): StageClipResult = withContext(Dispatchers.IO) {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            val path = uri.path
            if (!path.isNullOrBlank()) {
                val localFile = File(path)
                return@withContext stageVideoFile(
                    sourceFile = localFile,
                    projectId = projectId,
                    sourceVideoId = preferredFileName?.takeIf { it.isNotBlank() } ?: localFile.name,
                    preferredFileName = preferredFileName?.takeIf { it.isNotBlank() } ?: localFile.name,
                    startMs = startMs,
                    endMs = endMs,
                    isSelected = isSelected
                )
            }
        }

        mutationMutex.withLock {
            val cleanProjectId = projectId.trim().ifBlank { DEFAULT_CLIPBOARD_PROJECT_ID }
            val resolver = appContext.contentResolver
            val (queriedName, queriedSize) = queryUriDisplayNameAndSize(uri)
            val displayName = sanitizeFileName(
                preferredFileName?.takeIf { it.isNotBlank() }
                    ?: queriedName
                    ?: "clip_${System.currentTimeMillis() % 100_000}.mp4"
            )

            val quotaMonitor = quotaMonitorProvider()
            val baselineUsedBytes = quotaMonitor.getUsedStudioCacheBytes()
            val baselineAvailBytes = quotaMonitor.getAvailableStorageBytes()

            if (queriedSize > 0L && !quotaMonitor.canAllocateBytes(queriedSize)) {
                return@withLock buildQuotaExceededResult(quotaMonitor, queriedSize)
            }

            val snippetId = generateSnippetId()
            val targetDir = clipboardDirectory.apply { if (!exists()) mkdirs() }
            val stagedFile = allocateUniqueStagedFile(targetDir, displayName, snippetId)
            val digest = MessageDigest.getInstance("SHA-256")
            var totalBytesWritten = 0L
            var exceededDuringStream = false

            val streamSuccess = runCatching {
                val rawStream = resolver.openInputStream(uri)
                    ?: return@runCatching false
                rawStream.buffered(STREAM_BUFFER_BYTES).use { input ->
                    stagedFile.outputStream().buffered(STREAM_BUFFER_BYTES).use { output ->
                        val buffer = ByteArray(STREAM_BUFFER_BYTES)
                        var read = input.read(buffer)
                        while (read > 0) {
                            val nextTotal = totalBytesWritten + read
                            val fitsQuota = (baselineUsedBytes + nextTotal) <= quotaMonitor.storageLimitBytes
                            val fitsFloor = (baselineAvailBytes - nextTotal) >= LocalStorageQuotaMonitor.CRITICAL_PARTITION_FLOOR_BYTES
                            if (!fitsQuota || !fitsFloor) {
                                exceededDuringStream = true
                                return@use
                            }
                            digest.update(buffer, 0, read)
                            output.write(buffer, 0, read)
                            totalBytesWritten = nextTotal
                            read = input.read(buffer)
                        }
                        output.flush()
                    }
                }
                !exceededDuringStream
            }.getOrElse {
                runCatching { stagedFile.delete() }
                return@withLock StageClipResult.InvalidClip(
                    "Unable to read selected video URI: ${it.localizedMessage ?: "I/O error"}"
                )
            }

            if (exceededDuringStream) {
                val attempted = maxOf(queriedSize, totalBytesWritten + STREAM_BUFFER_BYTES)
                runCatching { stagedFile.delete() }
                return@withLock StageClipResult.QuotaExceeded(
                    requestedBytes = attempted,
                    usedStudioCacheBytes = baselineUsedBytes,
                    storageLimitBytes = quotaMonitor.storageLimitBytes,
                    availablePartitionBytes = baselineAvailBytes,
                    isPhysicalFloorBreached = (baselineAvailBytes - attempted) <
                        LocalStorageQuotaMonitor.CRITICAL_PARTITION_FLOOR_BYTES
                )
            }

            if (!streamSuccess || totalBytesWritten <= 0L || !stagedFile.exists()) {
                runCatching { stagedFile.delete() }
                return@withLock StageClipResult.InvalidClip("Selected video clip is empty or unreadable.")
            }

            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            val existingDuplicate = projectStudioDao.findSnippetBySha256InProjectSync(cleanProjectId, sha256)
            if (existingDuplicate != null) {
                runCatching { stagedFile.delete() }
                return@withLock StageClipResult.DuplicateClip(
                    existingSnippet = existingDuplicate,
                    sha256Checksum = sha256
                )
            }

            val detectedDurationMs = probeVideoDurationMsOrDefault(stagedFile)
            val resolvedEndMs = endMs ?: detectedDurationMs
            if (!isValidTrimRange(startMs, resolvedEndMs)) {
                runCatching { stagedFile.delete() }
                return@withLock StageClipResult.InvalidClip(
                    "Invalid clip trim range ($startMs ms .. $resolvedEndMs ms): require 0 <= startMs < endMs."
                )
            }

            ensureProjectStudioExists(cleanProjectId)
            val existingSnippets = projectStudioDao.getClipboardSnippetsOrderedSync(cleanProjectId)
            val nextOrderIndex = if (existingSnippets.isEmpty()) {
                0
            } else {
                existingSnippets.maxOf { it.selectionOrderIndex } + 1
            }

            val entity = VideoClipboardSnippetEntity(
                snippetId = snippetId,
                projectId = cleanProjectId,
                sourceVideoId = displayName,
                localClipPath = stagedFile.absolutePath,
                startMs = startMs,
                endMs = resolvedEndMs,
                durationMs = resolvedEndMs - startMs,
                sha256Checksum = sha256,
                isSelected = isSelected,
                selectionOrderIndex = nextOrderIndex,
                originalStateJson = EMPTY_ORIGINAL_STATE_JSON,
                isSavedToDrive = false,
                createdAt = System.currentTimeMillis()
            )
            projectStudioDao.upsertVideoSnippet(entity)

            val refreshedMonitor = quotaMonitorProvider()
            StageClipResult.Staged(
                snippet = entity,
                byteSize = totalBytesWritten,
                isHighWaterMarkReached = refreshedMonitor.isHighWaterMarkReached()
            )
        }
    }

    /**
     * Applies non-destructive trim bounds (`0 <= newStartMs < newEndMs`), capturing an
     * `originalStateJson` snapshot prior to the first edit so Undo can restore original bounds.
     */
    suspend fun trimSnippet(
        snippetId: String,
        newStartMs: Long,
        newEndMs: Long,
        maxDurationMs: Long? = null
    ): TrimClipResult = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val current = projectStudioDao.getSnippetByIdSync(snippetId)
                ?: return@withLock TrimClipResult.NotFound(snippetId)

            if (!isValidTrimRange(newStartMs, newEndMs, maxDurationMs)) {
                val reason = when {
                    newStartMs < 0L -> "Start time must be >= 0 ms."
                    newStartMs >= newEndMs -> "Start time ($newStartMs ms) must be strictly less than End time ($newEndMs ms)."
                    maxDurationMs != null && newEndMs > maxDurationMs ->
                        "End time ($newEndMs ms) exceeds clip duration ($maxDurationMs ms)."
                    else -> "Invalid trim bounds."
                }
                return@withLock TrimClipResult.InvalidBounds(newStartMs, newEndMs, reason)
            }

            val newDurationMs = newEndMs - newStartMs
            if (current.startMs == newStartMs && current.endMs == newEndMs && current.durationMs == newDurationMs) {
                return@withLock TrimClipResult.Updated(current)
            }

            val snapshotJson = ensureSnapshotJsonCaptured(
                snippet = current,
                hintMaxDurationMs = maxDurationMs
            )

            val candidate = current.copy(
                startMs = newStartMs,
                endMs = newEndMs,
                durationMs = newDurationMs,
                originalStateJson = snapshotJson
            )
            val reconciled = reconcileSnapshotIfMatchesBaseline(candidate)
            projectStudioDao.upsertVideoSnippet(reconciled)
            TrimClipResult.Updated(reconciled)
        }
    }

    /**
     * Toggles [VideoClipboardSnippetEntity.isSelected] for multi-clip EDL timeline assembly and
     * Tier-1 cache eviction protection.
     */
    suspend fun toggleSnippetSelection(snippetId: String): VideoClipboardSnippetEntity? =
        withContext(Dispatchers.IO) {
            mutationMutex.withLock {
                val current = projectStudioDao.getSnippetByIdSync(snippetId) ?: return@withLock null
                val updated = current.copy(isSelected = !current.isSelected)
                projectStudioDao.updateSnippetSelection(
                    snippetId = updated.snippetId,
                    isSelected = updated.isSelected,
                    selectionOrderIndex = updated.selectionOrderIndex
                )
                updated
            }
        }

    suspend fun setSnippetSelected(
        snippetId: String,
        isSelected: Boolean
    ): VideoClipboardSnippetEntity? = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val current = projectStudioDao.getSnippetByIdSync(snippetId) ?: return@withLock null
            if (current.isSelected == isSelected) return@withLock current
            val updated = current.copy(isSelected = isSelected)
            projectStudioDao.updateSnippetSelection(
                snippetId = updated.snippetId,
                isSelected = isSelected,
                selectionOrderIndex = updated.selectionOrderIndex
            )
            updated
        }
    }

    /**
     * Moves [snippetId] one slot earlier in `selectionOrderIndex`, capturing `originalStateJson`
     * snapshots on affected rows prior to their first edit.
     */
    suspend fun moveSnippetUp(snippetId: String): Boolean = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            shiftSnippetAdjacentLocked(snippetId = snippetId, delta = -1)
        }
    }

    /**
     * Moves [snippetId] one slot later in `selectionOrderIndex`, capturing `originalStateJson`
     * snapshots on affected rows prior to their first edit.
     */
    suspend fun moveSnippetDown(snippetId: String): Boolean = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            shiftSnippetAdjacentLocked(snippetId = snippetId, delta = +1)
        }
    }

    /**
     * Swaps `selectionOrderIndex` between [firstSnippetId] and [secondSnippetId] in the same project.
     */
    suspend fun swapSnippetOrder(
        firstSnippetId: String,
        secondSnippetId: String
    ): Boolean = withContext(Dispatchers.IO) {
        if (firstSnippetId == secondSnippetId) return@withContext false
        mutationMutex.withLock {
            val first = projectStudioDao.getSnippetByIdSync(firstSnippetId) ?: return@withLock false
            val second = projectStudioDao.getSnippetByIdSync(secondSnippetId) ?: return@withLock false
            if (first.projectId != second.projectId) return@withLock false

            val normalizedPeers = normalizeProjectIndicesIfNeeded(
                projectStudioDao.getClipboardSnippetsOrderedSync(first.projectId)
            )
            val idxA = normalizedPeers.indexOfFirst { it.snippetId == firstSnippetId }
            val idxB = normalizedPeers.indexOfFirst { it.snippetId == secondSnippetId }
            if (idxA < 0 || idxB < 0) return@withLock false

            val peerA = normalizedPeers[idxA]
            val peerB = normalizedPeers[idxB]
            val snapA = ensureSnapshotJsonCaptured(peerA)
            val snapB = ensureSnapshotJsonCaptured(peerB)

            val updatedA = reconcileSnapshotIfMatchesBaseline(
                peerA.copy(selectionOrderIndex = peerB.selectionOrderIndex, originalStateJson = snapA)
            )
            val updatedB = reconcileSnapshotIfMatchesBaseline(
                peerB.copy(selectionOrderIndex = peerA.selectionOrderIndex, originalStateJson = snapB)
            )
            projectStudioDao.upsertVideoSnippets(listOf(updatedA, updatedB))
            true
        }
    }

    /**
     * Reorders all snippets in [projectId] to match [orderedSnippetIds], capturing `originalStateJson`
     * snapshots on any snippet whose order index changes for the first time.
     */
    suspend fun reorderSnippets(
        projectId: String,
        orderedSnippetIds: List<String>
    ): List<VideoClipboardSnippetEntity> = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val cleanProjectId = projectId.trim().ifBlank { DEFAULT_CLIPBOARD_PROJECT_ID }
            val normalizedPeers = normalizeProjectIndicesIfNeeded(
                projectStudioDao.getClipboardSnippetsOrderedSync(cleanProjectId)
            )
            if (normalizedPeers.isEmpty()) return@withLock emptyList()

            val byId = normalizedPeers.associateBy { it.snippetId }
            val ordered = buildList {
                orderedSnippetIds.forEach { id ->
                    byId[id]?.let { add(it) }
                }
                normalizedPeers.forEach { peer ->
                    if (none { it.snippetId == peer.snippetId }) {
                        add(peer)
                    }
                }
            }

            val updatedRows = ordered.mapIndexed { targetIndex, current ->
                if (current.selectionOrderIndex == targetIndex) {
                    current
                } else {
                    val snap = ensureSnapshotJsonCaptured(current)
                    reconcileSnapshotIfMatchesBaseline(
                        current.copy(
                            selectionOrderIndex = targetIndex,
                            originalStateJson = snap
                        )
                    )
                }
            }
            projectStudioDao.upsertVideoSnippets(updatedRows)
            updatedRows
        }
    }

    /**
     * Non-destructively restores [snippetId] back to the original `startMs`, `endMs`, `durationMs`,
     * and `selectionOrderIndex` recorded in `originalStateJson`, clearing `originalStateJson` back
     * to `"{}"` upon completion.
     */
    suspend fun undoSnippetEdits(snippetId: String): VideoClipboardSnippetEntity? =
        withContext(Dispatchers.IO) {
            mutationMutex.withLock {
                val current = projectStudioDao.getSnippetByIdSync(snippetId) ?: return@withLock null
                val snapshot = parseOriginalStateSnapshot(current.originalStateJson)
                    ?: return@withLock null

                val normalizedPeers = normalizeProjectIndicesIfNeeded(
                    projectStudioDao.getClipboardSnippetsOrderedSync(current.projectId)
                )
                val remainingPeers = normalizedPeers.filterNot { it.snippetId == snippetId }.toMutableList()
                val targetIndex = snapshot.selectionOrderIndex.coerceIn(0, remainingPeers.size)

                val restoredTarget = current.copy(
                    startMs = snapshot.startMs,
                    endMs = snapshot.endMs,
                    durationMs = snapshot.durationMs,
                    selectionOrderIndex = targetIndex,
                    originalStateJson = EMPTY_ORIGINAL_STATE_JSON
                )
                remainingPeers.add(targetIndex, restoredTarget)

                val reindexedAll = remainingPeers.mapIndexed { idx, item ->
                    if (item.snippetId == snippetId) {
                        item.copy(selectionOrderIndex = idx, originalStateJson = EMPTY_ORIGINAL_STATE_JSON)
                    } else if (item.selectionOrderIndex == idx) {
                        reconcileSnapshotIfMatchesBaseline(item)
                    } else {
                        val peerSnap = ensureSnapshotJsonCaptured(item)
                        reconcileSnapshotIfMatchesBaseline(
                            item.copy(
                                selectionOrderIndex = idx,
                                originalStateJson = peerSnap
                            )
                        )
                    }
                }

                projectStudioDao.upsertVideoSnippets(reindexedAll)
                reindexedAll.first { it.snippetId == snippetId }
            }
        }

    suspend fun restoreOriginalState(snippetId: String): VideoClipboardSnippetEntity? =
        undoSnippetEdits(snippetId)

    /**
     * Updates [VideoClipboardSnippetEntity.isSavedToDrive] in Room.
     */
    suspend fun markSnippetSavedToDrive(
        snippetId: String,
        isSavedToDrive: Boolean = true
    ): VideoClipboardSnippetEntity? = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val existing = projectStudioDao.getSnippetByIdSync(snippetId) ?: return@withLock null
            projectStudioDao.markSnippetSavedToDrive(snippetId, isSavedToDrive)
            existing.copy(isSavedToDrive = isSavedToDrive)
        }
    }

    /**
     * Enqueues a staged snippet into `media_asset_queues` for resilient Google Drive backup via
     * [StudioDriveOffloadWorker].
     */
    suspend fun queueSnippetForDriveBackup(
        snippetId: String,
        priority: Int = 50,
        enqueueWorker: Boolean = true
    ): MediaAssetQueueEntity? = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val snippet = projectStudioDao.getSnippetByIdSync(snippetId) ?: return@withLock null
            val clipFile = resolveClipFile(snippet.localClipPath)
            if (!clipFile.exists() || !clipFile.isFile) return@withLock null

            ensureProjectStudioExists(snippet.projectId)
            val assetId = buildDriveAssetId(snippet.snippetId)
            val existingAsset = projectStudioDao.getAssetByIdSync(assetId)
            val asset = MediaAssetQueueEntity(
                assetId = assetId,
                projectId = snippet.projectId,
                partIndex = snippet.selectionOrderIndex.coerceAtLeast(0) + 1,
                priority = priority,
                isPartialFile = false,
                remoteDriveFileId = existingAsset?.remoteDriveFileId,
                localFileDeleted = false,
                sha256Checksum = snippet.sha256Checksum,
                mimeCategory = resolveVideoMimeCategory(clipFile),
                byteSize = clipFile.length().coerceAtLeast(1L)
            )
            projectStudioDao.upsertMediaAsset(asset)
            if (enqueueWorker) {
                StudioDriveOffloadWorker.enqueue(appContext)
            }
            asset
        }
    }

    /**
     * Queues all currently selected snippets (`isSelected == true`) in [projectId] for Google Drive
     * backup in `selectionOrderIndex` order.
     */
    suspend fun queueSelectedSnippetsForDriveBackup(
        projectId: String = DEFAULT_CLIPBOARD_PROJECT_ID,
        enqueueWorker: Boolean = true
    ): Int = withContext(Dispatchers.IO) {
        val selected = projectStudioDao.getSelectedSnippetsOrderedSync(projectId)
        var queuedCount = 0
        for (snippet in selected) {
            val queued = queueSnippetForDriveBackup(
                snippetId = snippet.snippetId,
                priority = (100 - snippet.selectionOrderIndex).coerceAtLeast(10),
                enqueueWorker = false
            )
            if (queued != null) {
                queuedCount++
            }
        }
        if (queuedCount > 0 && enqueueWorker) {
            StudioDriveOffloadWorker.enqueue(appContext)
        }
        queuedCount
    }

    /**
     * Deletes [snippetId] from Room, cleans up any unsynced Drive queue row, deletes the staged
     * cache file inside `video_snippet_clipboard` if unreferenced by any other snippet, and
     * compacts remaining `selectionOrderIndex` values.
     */
    suspend fun deleteSnippet(snippetId: String): Boolean = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            val target = projectStudioDao.getSnippetByIdSync(snippetId) ?: return@withLock false

            val clipFile = resolveClipFile(target.localClipPath)
            val otherSnippets = projectStudioDao.getAllVideoSnippetsSync()
                .filterNot { it.snippetId == snippetId }
            val targetCanonical = runCatching { clipFile.canonicalPath }.getOrElse { clipFile.absolutePath }
            val stillReferenced = otherSnippets.any { other ->
                val otherFile = resolveClipFile(other.localClipPath)
                val otherCanonical = runCatching { otherFile.canonicalPath }.getOrElse { otherFile.absolutePath }
                otherCanonical == targetCanonical
            }

            if (!stillReferenced && isInsideClipboardDirectory(clipFile) && clipFile.exists()) {
                runCatching { clipFile.delete() }
            }

            val assetId = buildDriveAssetId(snippetId)
            val queuedAsset = projectStudioDao.getAssetByIdSync(assetId)
            if (queuedAsset != null && queuedAsset.remoteDriveFileId.isNullOrBlank()) {
                projectStudioDao.deleteMediaAssetById(assetId)
            }

            projectStudioDao.deleteVideoSnippetById(snippetId)
            true
        }
    }

    private suspend fun shiftSnippetAdjacentLocked(snippetId: String, delta: Int): Boolean {
        val target = projectStudioDao.getSnippetByIdSync(snippetId) ?: return false
        val normalizedPeers = normalizeProjectIndicesIfNeeded(
            projectStudioDao.getClipboardSnippetsOrderedSync(target.projectId)
        )
        val currentIdx = normalizedPeers.indexOfFirst { it.snippetId == snippetId }
        if (currentIdx < 0) return false
        val neighborIdx = currentIdx + delta
        if (neighborIdx !in normalizedPeers.indices) return false

        val currentItem = normalizedPeers[currentIdx]
        val neighborItem = normalizedPeers[neighborIdx]
        val currentSnap = ensureSnapshotJsonCaptured(currentItem)
        val neighborSnap = ensureSnapshotJsonCaptured(neighborItem)

        val updatedCurrent = reconcileSnapshotIfMatchesBaseline(
            currentItem.copy(
                selectionOrderIndex = neighborItem.selectionOrderIndex,
                originalStateJson = currentSnap
            )
        )
        val updatedNeighbor = reconcileSnapshotIfMatchesBaseline(
            neighborItem.copy(
                selectionOrderIndex = currentItem.selectionOrderIndex,
                originalStateJson = neighborSnap
            )
        )
        projectStudioDao.upsertVideoSnippets(listOf(updatedCurrent, updatedNeighbor))
        return true
    }

    private suspend fun normalizeProjectIndicesIfNeeded(
        orderedSnippets: List<VideoClipboardSnippetEntity>
    ): List<VideoClipboardSnippetEntity> {
        if (orderedSnippets.isEmpty()) return emptyList()
        val alreadyContiguous = orderedSnippets.withIndex().all { (idx, item) ->
            item.selectionOrderIndex == idx
        }
        if (alreadyContiguous) return orderedSnippets

        val normalized = orderedSnippets.mapIndexed { idx, item ->
            if (item.selectionOrderIndex == idx) item else item.copy(selectionOrderIndex = idx)
        }
        projectStudioDao.upsertVideoSnippets(normalized)
        return normalized
    }

    private suspend fun ensureProjectStudioExists(projectId: String) {
        if (projectStudioDao.getProjectStudioSync(projectId) == null) {
            projectStudioDao.upsertProjectStudio(
                ProjectStudioEntity(projectId = projectId)
            )
        }
    }

    private fun resolveClipFile(rawPath: String): File {
        val candidate = File(rawPath)
        return if (candidate.isAbsolute) candidate else File(clipboardDirectory, rawPath)
    }

    private fun isInsideClipboardDirectory(file: File): Boolean {
        val dirCanonical = runCatching { clipboardDirectory.canonicalPath }
            .getOrElse { clipboardDirectory.absolutePath }
        val fileCanonical = runCatching { file.canonicalPath }
            .getOrElse { file.absolutePath }
        return fileCanonical.startsWith(dirCanonical + File.separator)
    }

    private fun resolveDisplayFileName(
        snippet: VideoClipboardSnippetEntity,
        resolvedFile: File
    ): String {
        val sourceCandidate = snippet.sourceVideoId.trim()
        if (sourceCandidate.isNotBlank() && !sourceCandidate.contains(File.separatorChar)) {
            return sourceCandidate
        }
        return resolvedFile.name.ifBlank { snippet.snippetId }
    }

    private fun buildQuotaExceededResult(
        quotaMonitor: LocalStorageQuotaMonitor,
        requestedBytes: Long
    ): StageClipResult.QuotaExceeded {
        val usedBytes = quotaMonitor.getUsedStudioCacheBytes()
        val availBytes = quotaMonitor.getAvailableStorageBytes()
        val isFloorBreached = (availBytes - requestedBytes) <
            LocalStorageQuotaMonitor.CRITICAL_PARTITION_FLOOR_BYTES
        return StageClipResult.QuotaExceeded(
            requestedBytes = requestedBytes,
            usedStudioCacheBytes = usedBytes,
            storageLimitBytes = quotaMonitor.storageLimitBytes,
            availablePartitionBytes = availBytes,
            isPhysicalFloorBreached = isFloorBreached
        )
    }

    private fun queryUriDisplayNameAndSize(uri: Uri): Pair<String?, Long> {
        var displayName: String? = null
        var sizeBytes = -1L
        runCatching {
            appContext.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        displayName = cursor.getString(nameIdx)
                    }
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        sizeBytes = cursor.getLong(sizeIdx)
                    }
                }
            }
        }
        if (sizeBytes <= 0L) {
            runCatching {
                appContext.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    if (afd.length > 0L) {
                        sizeBytes = afd.length
                    }
                }
            }
        }
        return displayName to sizeBytes
    }

    private fun probeVideoDurationMsOrDefault(videoFile: File): Long {
        val probed = runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(videoFile.absolutePath)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.trim()
                    ?.toLongOrNull()
            } finally {
                runCatching { retriever.release() }
            }
        }.getOrNull()
        return if (probed != null && probed > 0L) probed else DEFAULT_FALLBACK_DURATION_MS
    }

    private fun allocateUniqueStagedFile(
        targetDir: File,
        preferredFileName: String,
        snippetId: String
    ): File {
        val cleanName = sanitizeFileName(preferredFileName)
        val directCandidate = File(targetDir, cleanName)
        if (!directCandidate.exists()) {
            return directCandidate
        }
        val dotIndex = cleanName.lastIndexOf('.')
        val stem = if (dotIndex > 0) cleanName.substring(0, dotIndex) else cleanName
        val ext = if (dotIndex > 0 && dotIndex < cleanName.length - 1) {
            cleanName.substring(dotIndex)
        } else {
            ".mp4"
        }
        val shortSuffix = snippetId.takeLast(6)
        return File(targetDir, "${stem}_$shortSuffix$ext")
    }

    private fun resolveVideoMimeCategory(file: File): String {
        return when (file.extension.lowercase(Locale.US)) {
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            else -> "video/mp4"
        }
    }

    companion object {
        const val DEFAULT_CLIPBOARD_PROJECT_ID = "nexus_studio_clipboard"
        const val DEFAULT_FALLBACK_DURATION_MS = 10_000L
        const val EMPTY_ORIGINAL_STATE_JSON = "{}"
        private const val STREAM_BUFFER_BYTES = 8_192

        fun buildDriveAssetId(snippetId: String): String = "snip_asset_$snippetId"

        fun isValidTrimRange(
            startMs: Long,
            endMs: Long,
            maxDurationMs: Long? = null
        ): Boolean {
            if (startMs < 0L || startMs >= endMs) return false
            if (maxDurationMs != null && maxDurationMs > 0L && endMs > maxDurationMs) return false
            return true
        }

        fun hasOriginalStateSnapshot(rawJson: String?): Boolean {
            return parseOriginalStateSnapshot(rawJson) != null
        }

        fun parseOriginalStateSnapshot(rawJson: String?): OriginalSnippetStateSnapshot? {
            val trimmed = rawJson?.trim().orEmpty()
            if (trimmed.isEmpty() || trimmed == EMPTY_ORIGINAL_STATE_JSON) return null
            return runCatching {
                val obj = JSONObject(trimmed)
                if (!obj.has(KEY_START_MS) || !obj.has(KEY_END_MS)) return null
                val startMs = obj.getLong(KEY_START_MS)
                val endMs = obj.getLong(KEY_END_MS)
                if (startMs < 0L || startMs >= endMs) return null
                val durationMs = obj.optLong(KEY_DURATION_MS, endMs - startMs)
                    .takeIf { it > 0L } ?: (endMs - startMs)
                val orderIndex = obj.optInt(KEY_SELECTION_ORDER_INDEX, 0).coerceAtLeast(0)
                val isSelected = obj.optBoolean(KEY_IS_SELECTED, false)
                val maxDurationMs = obj.optLong(KEY_MAX_DURATION_MS, endMs).coerceAtLeast(endMs)
                OriginalSnippetStateSnapshot(
                    startMs = startMs,
                    endMs = endMs,
                    durationMs = durationMs,
                    selectionOrderIndex = orderIndex,
                    isSelected = isSelected,
                    maxDurationMs = maxDurationMs
                )
            }.getOrNull()
        }

        fun buildOriginalStateJson(
            snippet: VideoClipboardSnippetEntity,
            hintMaxDurationMs: Long? = null
        ): String {
            val resolvedMaxDuration = maxOf(
                snippet.endMs,
                hintMaxDurationMs ?: 0L
            )
            return JSONObject().apply {
                put(KEY_START_MS, snippet.startMs)
                put(KEY_END_MS, snippet.endMs)
                put(KEY_DURATION_MS, snippet.durationMs)
                put(KEY_SELECTION_ORDER_INDEX, snippet.selectionOrderIndex)
                put(KEY_IS_SELECTED, snippet.isSelected)
                put(KEY_MAX_DURATION_MS, resolvedMaxDuration)
            }.toString()
        }

        private fun ensureSnapshotJsonCaptured(
            snippet: VideoClipboardSnippetEntity,
            hintMaxDurationMs: Long? = null
        ): String {
            val existing = parseOriginalStateSnapshot(snippet.originalStateJson)
            if (existing != null) {
                if (hintMaxDurationMs != null && hintMaxDurationMs > existing.maxDurationMs) {
                    return JSONObject(snippet.originalStateJson).apply {
                        put(KEY_MAX_DURATION_MS, hintMaxDurationMs)
                    }.toString()
                }
                return snippet.originalStateJson
            }
            return buildOriginalStateJson(snippet, hintMaxDurationMs)
        }

        private fun reconcileSnapshotIfMatchesBaseline(
            candidate: VideoClipboardSnippetEntity
        ): VideoClipboardSnippetEntity {
            val snapshot = parseOriginalStateSnapshot(candidate.originalStateJson) ?: return candidate
            val matchesBaseline = candidate.startMs == snapshot.startMs &&
                candidate.endMs == snapshot.endMs &&
                candidate.durationMs == snapshot.durationMs &&
                candidate.selectionOrderIndex == snapshot.selectionOrderIndex
            return if (matchesBaseline) {
                candidate.copy(originalStateJson = EMPTY_ORIGINAL_STATE_JSON)
            } else {
                candidate
            }
        }

        internal fun sanitizeFileName(rawName: String): String {
            val leaf = rawName
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .trim()
                .replace(Regex("[^A-Za-z0-9._\\- ]"), "_")
                .replace(Regex("\\s+"), "_")
                .trim('_')
            if (leaf.isBlank()) {
                return "video_snippet.mp4"
            }
            return if (leaf.contains('.')) leaf else "$leaf.mp4"
        }

        private fun generateSnippetId(): String {
            return "snip_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        }

        private const val KEY_START_MS = "startMs"
        private const val KEY_END_MS = "endMs"
        private const val KEY_DURATION_MS = "durationMs"
        private const val KEY_SELECTION_ORDER_INDEX = "selectionOrderIndex"
        private const val KEY_IS_SELECTED = "isSelected"
        private const val KEY_MAX_DURATION_MS = "maxDurationMs"
    }
}
