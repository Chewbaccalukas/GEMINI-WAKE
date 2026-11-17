package com.example.util

import android.content.Context
import com.example.data.dao.ProjectStudioDao
import com.example.data.db.AppDatabase
import com.example.data.model.MediaAssetQueueEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/**
 * Structured summary of a [StudioStoragePruner] execution pass.
 */
data class StudioPruneReport(
    val initialUsedBytes: Long,
    val finalUsedBytes: Long,
    val bytesReclaimed: Long,
    val tier1FilesDeleted: Int,
    val tier1RowsRemoved: Int,
    val tier2FilesDeleted: Int,
    val tier2AssetsMarkedDeleted: Int,
    val lowWaterMarkReached: Boolean,
    val skippedBelowHighWaterMark: Boolean = false
)

/**
 * Shared deterministic file resolver matching Studio cache files on disk to
 * [MediaAssetQueueEntity] records by `assetId` filename prefix with a streaming
 * SHA-256 checksum fallback.
 */
object StudioAssetFileResolver {

    private val SEARCH_SUBDIRS = listOf(
        LocalStorageQuotaMonitor.DIR_STUDIO_RENDERED_VIDEOS,
        LocalStorageQuotaMonitor.DIR_STUDIO_CAMERA_CLIPS,
        LocalStorageQuotaMonitor.DIR_STUDIO_3D_CAPTURES,
        LocalStorageQuotaMonitor.DIR_3D_ADVENTURE_CACHE,
        LocalStorageQuotaMonitor.DIR_STUDIO_PHOTO_BUFFER,
        LocalStorageQuotaMonitor.DIR_STUDIO_DOC_BUFFER,
        LocalStorageQuotaMonitor.DIR_VIDEO_SNIPPET_CLIPBOARD,
        LocalStorageQuotaMonitor.DIR_ADVENTURE_VIDEO_CACHE
    )

    /**
     * Computes a lowercase hex SHA-256 digest of [file] using an 8 KB streaming buffer.
     */
    fun computeSha256Hex(file: File): String {
        if (!file.exists() || !file.isFile) return ""
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        file.inputStream().buffered().use { input ->
            var read = input.read(buffer)
            while (read > 0) {
                digest.update(buffer, 0, read)
                read = input.read(buffer)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Matches a local [file] (e.g., an exported MP4 in `studio_rendered_videos`) to its
     * corresponding [MediaAssetQueueEntity] using `assetId` filename prefix first and
     * SHA-256 checksum verification as fallback.
     */
    fun matchFileToAsset(
        file: File,
        assets: List<MediaAssetQueueEntity>
    ): MediaAssetQueueEntity? {
        if (assets.isEmpty() || !file.exists() || !file.isFile) return null
        val baseName = file.nameWithoutExtension
        val fullName = file.name

        // 1. Exact assetId == nameWithoutExtension match
        assets.firstOrNull { it.assetId.isNotBlank() && baseName.equals(it.assetId, ignoreCase = true) }
            ?.let { return it }

        // 2. Delimiter-bounded assetId prefix match (longest assetId first to avoid prefix collisions)
        val sortedByIdLength = assets
            .filter { it.assetId.isNotBlank() }
            .sortedByDescending { it.assetId.length }

        sortedByIdLength.firstOrNull { asset ->
            val id = asset.assetId
            fullName.startsWith("${id}_", ignoreCase = true) ||
                fullName.startsWith("${id}-", ignoreCase = true) ||
                fullName.startsWith("${id}.", ignoreCase = true)
        }?.let { return it }

        // 3. General assetId prefix match on base filename
        sortedByIdLength.firstOrNull { asset ->
            baseName.startsWith(asset.assetId, ignoreCase = true)
        }?.let { return it }

        // 4. Streaming SHA-256 checksum fallback
        val fileSha256 = runCatching { computeSha256Hex(file) }.getOrDefault("")
        if (fileSha256.isNotBlank()) {
            return assets.firstOrNull { asset ->
                asset.sha256Checksum.isNotBlank() &&
                    asset.sha256Checksum.equals(fileSha256, ignoreCase = true)
            }
        }
        return null
    }

    /**
     * Resolves the local [File] inside Studio cache directories for a queued [asset]
     * using `assetId` filename prefix with a SHA-256 checksum fallback.
     */
    fun resolveFileForAsset(context: Context, asset: MediaAssetQueueEntity): File? {
        val candidateFiles = SEARCH_SUBDIRS
            .map { File(context.cacheDir, it) }
            .filter { it.exists() && it.isDirectory }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile }.toList() }

        if (candidateFiles.isEmpty()) return null
        val id = asset.assetId.trim()
        val partToken = if (asset.isPartialFile) {
            String.format(Locale.US, "PART_%03d", if (asset.partIndex <= 0) 1 else asset.partIndex)
        } else {
            null
        }

        if (id.isNotBlank()) {
            // 1. Exact base name match
            candidateFiles.firstOrNull { it.nameWithoutExtension.equals(id, ignoreCase = true) }
                ?.let { return it }

            // 2. Delimiter-bounded prefix (preferring matching PART_XXX token for partial chunks)
            val delimiterMatches = candidateFiles.filter { f ->
                f.name.startsWith("${id}_", ignoreCase = true) ||
                    f.name.startsWith("${id}-", ignoreCase = true) ||
                    f.name.startsWith("${id}.", ignoreCase = true)
            }
            if (delimiterMatches.isNotEmpty()) {
                if (partToken != null) {
                    delimiterMatches.firstOrNull { it.name.contains(partToken, ignoreCase = true) }
                        ?.let { return it }
                }
                return delimiterMatches.first()
            }

            // 3. General prefix match
            val prefixMatches = candidateFiles.filter {
                it.nameWithoutExtension.startsWith(id, ignoreCase = true)
            }
            if (prefixMatches.isNotEmpty()) {
                if (partToken != null) {
                    prefixMatches.firstOrNull { it.name.contains(partToken, ignoreCase = true) }
                        ?.let { return it }
                }
                return prefixMatches.first()
            }
        }

        // 4. SHA-256 checksum fallback
        val expectedSha = asset.sha256Checksum.trim()
        if (expectedSha.isNotBlank()) {
            return candidateFiles.firstOrNull { candidate ->
                val actualSha = runCatching { computeSha256Hex(candidate) }.getOrDefault("")
                actualSha.isNotBlank() && actualSha.equals(expectedSha, ignoreCase = true)
            }
        }

        return null
    }

    /**
     * Formats the remote Google Drive filename for [asset], preserving or appending `PART_XXX`
     * ordering tags when [MediaAssetQueueEntity.isPartialFile] is true.
     */
    fun buildDriveUploadFileName(localFile: File, asset: MediaAssetQueueEntity): String {
        val rawName = localFile.name
        if (!asset.isPartialFile || rawName.contains("PART_", ignoreCase = true)) {
            return rawName
        }
        val normalizedPart = if (asset.partIndex <= 0) 1 else asset.partIndex
        val partSuffix = String.format(Locale.US, "PART_%03d", normalizedPart)
        val ext = localFile.extension.ifBlank { defaultExtensionForMime(asset.mimeCategory) }
        val stem = localFile.nameWithoutExtension.ifBlank { asset.assetId.ifBlank { "studio_asset" } }
        return "${stem}_${partSuffix}.$ext"
    }

    fun resolveMimeType(mimeCategory: String, localFile: File): String {
        val trimmed = mimeCategory.trim()
        if (trimmed.contains('/')) return trimmed
        return when {
            trimmed.equals("VIDEO", ignoreCase = true) || localFile.extension.equals("mp4", ignoreCase = true) -> "video/mp4"
            trimmed.equals("IMAGE", ignoreCase = true) || localFile.extension.equals("jpg", ignoreCase = true) || localFile.extension.equals("jpeg", ignoreCase = true) -> "image/jpeg"
            trimmed.equals("PNG", ignoreCase = true) || localFile.extension.equals("png", ignoreCase = true) -> "image/png"
            trimmed.equals("AUDIO", ignoreCase = true) || localFile.extension.equals("m4a", ignoreCase = true) -> "audio/mp4"
            else -> "application/octet-stream"
        }
    }

    private fun defaultExtensionForMime(mimeCategory: String): String {
        return when {
            mimeCategory.contains("video", ignoreCase = true) -> "mp4"
            mimeCategory.contains("png", ignoreCase = true) -> "png"
            mimeCategory.contains("image", ignoreCase = true) || mimeCategory.contains("jpeg", ignoreCase = true) -> "jpg"
            else -> "bin"
        }
    }
}

/**
 * Non-destructive 3-tier Studio local cache pruner that reclaims disk usage down to or below
 * the 50% Low-Water Mark (`LocalStorageQuotaMonitor.isLowWaterMarkReached()`):
 *
 * - **Tier 1**: Evicts unselected scratch snippets in `video_snippet_clipboard` (`isSelected == false`)
 *   and removes their rows via [ProjectStudioDao].
 * - **Tier 2**: Evicts local exported MP4s in `studio_rendered_videos` **ONLY** when their matched
 *   [MediaAssetQueueEntity] has a non-null, non-blank `remoteDriveFileId`, then marks
 *   `localFileDeleted = 1` (`true`).
 * - **Tier 3**: Strictly protects `studio_camera_clips` and `studio_3d_captures` (as well as
 *   `3d_adventure_cache` and `adventure_video_cache`) from automatic deletion.
 */
class StudioStoragePruner(
    private val context: Context,
    private val projectStudioDao: ProjectStudioDao = AppDatabase.getInstance(context).projectStudioDao(),
    private val quotaMonitor: LocalStorageQuotaMonitor = LocalStorageQuotaMonitor(context)
) {

    private val tier3ProtectedDirs: List<File>
        get() = listOf(
            File(context.cacheDir, LocalStorageQuotaMonitor.DIR_STUDIO_CAMERA_CLIPS),
            File(context.cacheDir, LocalStorageQuotaMonitor.DIR_STUDIO_3D_CAPTURES),
            File(context.cacheDir, LocalStorageQuotaMonitor.DIR_3D_ADVENTURE_CACHE),
            File(context.cacheDir, LocalStorageQuotaMonitor.DIR_ADVENTURE_VIDEO_CACHE)
        )

    /**
     * Returns `true` if [file] resides inside a Tier 3 protected raw capture directory
     * (`studio_camera_clips`, `studio_3d_captures`, `3d_adventure_cache`, or `adventure_video_cache`).
     */
    fun isTier3ProtectedFile(file: File): Boolean {
        val candidateCanonical = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
        return tier3ProtectedDirs.any { dir ->
            val dirCanonical = runCatching { dir.canonicalPath }.getOrElse { dir.absolutePath }
            candidateCanonical == dirCanonical ||
                candidateCanonical.startsWith(dirCanonical + File.separator)
        }
    }

    /**
     * Executes non-destructive 3-tier pruning only if the 80% High-Water Mark is currently reached.
     */
    suspend fun pruneIfHighWaterMarkReached(triggerSource: String = "HIGH_WATER_MARK"): StudioPruneReport {
        return prune(onlyWhenHighWaterMarkReached = true, triggerSource = triggerSource)
    }

    /**
     * Executes non-destructive 3-tier eviction until Studio cache usage drops to or below
     * the 50% Low-Water Mark (`quotaMonitor.isLowWaterMarkReached()`).
     */
    suspend fun prune(
        onlyWhenHighWaterMarkReached: Boolean = false,
        triggerSource: String = "AUTO"
    ): StudioPruneReport =
        withContext(Dispatchers.IO) {
            val initialUsed = quotaMonitor.getUsedStudioCacheBytes()

            if (onlyWhenHighWaterMarkReached && !quotaMonitor.isHighWaterMarkReached()) {
                return@withContext StudioPruneReport(
                    initialUsedBytes = initialUsed,
                    finalUsedBytes = initialUsed,
                    bytesReclaimed = 0L,
                    tier1FilesDeleted = 0,
                    tier1RowsRemoved = 0,
                    tier2FilesDeleted = 0,
                    tier2AssetsMarkedDeleted = 0,
                    lowWaterMarkReached = quotaMonitor.isLowWaterMarkReached(),
                    skippedBelowHighWaterMark = true
                )
            }

            if (quotaMonitor.isLowWaterMarkReached()) {
                val alreadyLowReport = StudioPruneReport(
                    initialUsedBytes = initialUsed,
                    finalUsedBytes = initialUsed,
                    bytesReclaimed = 0L,
                    tier1FilesDeleted = 0,
                    tier1RowsRemoved = 0,
                    tier2FilesDeleted = 0,
                    tier2AssetsMarkedDeleted = 0,
                    lowWaterMarkReached = true
                )
                StudioStorageLifecycleLogger.logPruningEvent(
                    context = context,
                    report = alreadyLowReport,
                    triggerSource = triggerSource
                )
                return@withContext alreadyLowReport
            }

            var bytesReclaimed = 0L
            var tier1FilesDeleted = 0
            var tier1RowsRemoved = 0
            var tier2FilesDeleted = 0
            var tier2AssetsMarkedDeleted = 0

            val clipboardDir = File(context.cacheDir, LocalStorageQuotaMonitor.DIR_VIDEO_SNIPPET_CLIPBOARD)

            // -----------------------------------------------------------------
            // Tier 1: Delete unselected scratch snippets in video_snippet_clipboard
            // -----------------------------------------------------------------
            val selectedSnippets = projectStudioDao.getAllSelectedSnippetsSync()
            val protectedSnippetPaths = selectedSnippets.flatMap { sel ->
                val resolved = resolveSnippetFile(clipboardDir, sel.localClipPath)
                listOfNotNull(
                    sel.localClipPath,
                    resolved.absolutePath,
                    runCatching { resolved.canonicalPath }.getOrNull()
                )
            }.toSet()

            val unselectedSnippets = projectStudioDao.getAllUnselectedSnippetsOldestFirstSync()
            for (snippet in unselectedSnippets) {
                if (quotaMonitor.isLowWaterMarkReached()) break

                val clipFile = resolveSnippetFile(clipboardDir, snippet.localClipPath)
                val clipCanonical = runCatching { clipFile.canonicalPath }.getOrNull()
                val isReferencedBySelected = clipFile.absolutePath in protectedSnippetPaths ||
                    (clipCanonical != null && clipCanonical in protectedSnippetPaths)

                if (!isTier3ProtectedFile(clipFile) && !isReferencedBySelected) {
                    if (clipFile.exists() && clipFile.isFile) {
                        val length = clipFile.length()
                        if (runCatching { clipFile.delete() }.getOrDefault(false)) {
                            bytesReclaimed += length
                            tier1FilesDeleted++
                        }
                    }
                    projectStudioDao.deleteVideoSnippetById(snippet.snippetId)
                    tier1RowsRemoved++
                }
            }

            // Also clean any untracked scratch files inside video_snippet_clipboard not bound to selected snippets
            if (!quotaMonitor.isLowWaterMarkReached() && clipboardDir.exists() && clipboardDir.isDirectory) {
                val orphanClipboardFiles = clipboardDir.walkTopDown()
                    .filter { it.isFile }
                    .sortedBy { it.lastModified() }
                    .toList()

                for (orphan in orphanClipboardFiles) {
                    if (quotaMonitor.isLowWaterMarkReached()) break
                    val orphanCanonical = runCatching { orphan.canonicalPath }.getOrNull()
                    val isSelectedPath = orphan.absolutePath in protectedSnippetPaths ||
                        (orphanCanonical != null && orphanCanonical in protectedSnippetPaths)
                    if (!isSelectedPath && !isTier3ProtectedFile(orphan)) {
                        val length = orphan.length()
                        if (runCatching { orphan.delete() }.getOrDefault(false)) {
                            bytesReclaimed += length
                            tier1FilesDeleted++
                        }
                    }
                }
            }

            // -----------------------------------------------------------------
            // Tier 2: Delete rendered MP4s in studio_rendered_videos ONLY when
            //         remoteDriveFileId != null, then mark localFileDeleted = 1
            // -----------------------------------------------------------------
            if (!quotaMonitor.isLowWaterMarkReached()) {
                val renderedDir = File(context.cacheDir, LocalStorageQuotaMonitor.DIR_STUDIO_RENDERED_VIDEOS)
                if (renderedDir.exists() && renderedDir.isDirectory) {
                    val allAssets = projectStudioDao.getAllMediaAssetsSync()
                    val renderedMp4s = renderedDir.walkTopDown()
                        .filter { it.isFile && it.extension.equals("mp4", ignoreCase = true) }
                        .sortedBy { it.lastModified() }
                        .toList()

                    for (mp4File in renderedMp4s) {
                        if (quotaMonitor.isLowWaterMarkReached()) break
                        if (isTier3ProtectedFile(mp4File)) continue

                        val matchedAsset = StudioAssetFileResolver.matchFileToAsset(mp4File, allAssets)
                        if (matchedAsset != null && !matchedAsset.remoteDriveFileId.isNullOrBlank()) {
                            val length = mp4File.length()
                            if (runCatching { mp4File.delete() }.getOrDefault(false)) {
                                bytesReclaimed += length
                                tier2FilesDeleted++
                                projectStudioDao.markLocalAssetDeleted(
                                    assetId = matchedAsset.assetId,
                                    localFileDeleted = true
                                )
                                tier2AssetsMarkedDeleted++
                            }
                        }
                    }
                }
            }

            // -----------------------------------------------------------------
            // Tier 3: Strictly protect studio_camera_clips & studio_3d_captures
            //         (no files in Tier 3 directories are ever deleted).
            // -----------------------------------------------------------------

            val finalUsed = quotaMonitor.getUsedStudioCacheBytes()
            val completedReport = StudioPruneReport(
                initialUsedBytes = initialUsed,
                finalUsedBytes = finalUsed,
                bytesReclaimed = bytesReclaimed,
                tier1FilesDeleted = tier1FilesDeleted,
                tier1RowsRemoved = tier1RowsRemoved,
                tier2FilesDeleted = tier2FilesDeleted,
                tier2AssetsMarkedDeleted = tier2AssetsMarkedDeleted,
                lowWaterMarkReached = quotaMonitor.isLowWaterMarkReached()
            )
            StudioStorageLifecycleLogger.logPruningEvent(
                context = context,
                report = completedReport,
                triggerSource = triggerSource
            )
            completedReport
        }

    private fun resolveSnippetFile(clipboardDir: File, rawPath: String): File {
        val candidate = File(rawPath)
        return if (candidate.isAbsolute) candidate else File(clipboardDir, rawPath)
    }
}
