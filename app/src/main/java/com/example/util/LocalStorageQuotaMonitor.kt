package com.example.util

import android.content.Context
import android.os.StatFs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.io.File

/**
 * Enumerates the five primary Studio cache directories displayed in the `StorageLimitSettingsCard`
 * breakdown UI (`camera`, `clipboard`, `photo`, `doc`, and strictly `3d_adventure_cache`).
 */
enum class StudioTrackedDirectory(val key: String, val folderName: String) {
    CAMERA_CLIPS(key = "camera", folderName = LocalStorageQuotaMonitor.DIR_STUDIO_CAMERA_CLIPS),
    VIDEO_CLIPBOARD(key = "clipboard", folderName = LocalStorageQuotaMonitor.DIR_VIDEO_SNIPPET_CLIPBOARD),
    PHOTO_BUFFER(key = "photo", folderName = LocalStorageQuotaMonitor.DIR_STUDIO_PHOTO_BUFFER),
    DOC_BUFFER(key = "doc", folderName = LocalStorageQuotaMonitor.DIR_STUDIO_DOC_BUFFER),
    ADVENTURE_CACHE(key = "adventure", folderName = LocalStorageQuotaMonitor.DIR_3D_ADVENTURE_CACHE)
}

/**
 * Immutable snapshot of Studio cache usage across all tracked subdirectories alongside
 * device partition `StatFs` free space and configured `local_studio_storage_limit_mb` ceiling.
 *
 * Note: [adventureCacheBytes] strictly reflects `3d_adventure_cache` for exact 5-directory parity
 * in the breakdown UI, while [auxiliary3dCapturesBytes] and [renderedVideosBytes] preserve total
 * watermark and pruner accounting inside [usedStudioCacheBytes].
 */
data class StudioStorageBreakdown(
    val cameraClipsBytes: Long,
    val videoClipboardBytes: Long,
    val photoBufferBytes: Long,
    val docBufferBytes: Long,
    val adventureCacheBytes: Long,
    val renderedVideosBytes: Long,
    val usedStudioCacheBytes: Long,
    val limitMb: Long,
    val storageLimitBytes: Long,
    val availableStorageBytes: Long,
    val isQuotaExceeded: Boolean,
    val isHighWaterMarkReached: Boolean = storageLimitBytes <= 0L || (usedStudioCacheBytes * 100L) >= (storageLimitBytes * LocalStorageQuotaMonitor.HIGH_WATER_MARK_PERCENT),
    val isLowWaterMarkReached: Boolean = if (storageLimitBytes <= 0L) usedStudioCacheBytes <= 0L else (usedStudioCacheBytes * 100L) <= (storageLimitBytes * LocalStorageQuotaMonitor.LOW_WATER_MARK_PERCENT),
    val auxiliary3dCapturesBytes: Long = 0L
) {
    val captures3dBytes: Long
        get() = adventureCacheBytes

    val clipboardSnippetsBytes: Long
        get() = videoClipboardBytes

    val storageLimitMb: Long
        get() = limitMb

    val fiveTrackedDirectoriesTotalBytes: Long
        get() = cameraClipsBytes.coerceAtLeast(0L) +
            videoClipboardBytes.coerceAtLeast(0L) +
            photoBufferBytes.coerceAtLeast(0L) +
            docBufferBytes.coerceAtLeast(0L) +
            adventureCacheBytes.coerceAtLeast(0L)

    fun toTrackedDirectoryBytesMap(): Map<StudioTrackedDirectory, Long> = mapOf(
        StudioTrackedDirectory.CAMERA_CLIPS to cameraClipsBytes.coerceAtLeast(0L),
        StudioTrackedDirectory.VIDEO_CLIPBOARD to videoClipboardBytes.coerceAtLeast(0L),
        StudioTrackedDirectory.PHOTO_BUFFER to photoBufferBytes.coerceAtLeast(0L),
        StudioTrackedDirectory.DOC_BUFFER to docBufferBytes.coerceAtLeast(0L),
        StudioTrackedDirectory.ADVENTURE_CACHE to adventureCacheBytes.coerceAtLeast(0L)
    )

    val usedMbFormatted: String
        get() = String.format(java.util.Locale.US, "%.1f", usedStudioCacheBytes.toDouble() / LocalStorageQuotaMonitor.BYTES_PER_MB)

    val availableGbFormatted: String
        get() = String.format(
            java.util.Locale.US,
            "%.2f",
            availableStorageBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
        )

    val usageRatio: Float
        get() = if (storageLimitBytes <= 0L) {
            if (usedStudioCacheBytes > 0L) 1f else 0f
        } else {
            (usedStudioCacheBytes.toDouble() / storageLimitBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        }
}

/**
 * Monitors local Studio cache byte usage and device partition free space (`StatFs`)
 * against the dynamically configured `local_studio_storage_limit_mb` ceiling from DataStore.
 *
 * Exposes explicit directory-specific byte counts for the five tracked Studio directories:
 * - `studio_camera_clips` ([getCameraClipsBytes])
 * - `video_snippet_clipboard` ([getVideoClipboardBytes])
 * - `studio_photo_buffer` ([getPhotoBufferBytes])
 * - `studio_doc_buffer` ([getDocBufferBytes])
 * - `3d_adventure_cache` ([getAdventureCacheBytes] — strict `3d_adventure_cache` folder parity)
 */
class LocalStorageQuotaMonitor(
    private val context: Context,
    private val limitMb: Long = AppSettingsManager.getLocalStudioStorageLimitMb(context)
) {
    val storageLimitBytes: Long = limitMb.coerceAtLeast(0L) * BYTES_PER_MB
    val highWaterMarkBytes: Long = (storageLimitBytes * HIGH_WATER_MARK_PERCENT) / 100L
    val lowWaterMarkBytes: Long = (storageLimitBytes * LOW_WATER_MARK_PERCENT) / 100L

    fun getAvailableStorageBytes(): Long {
        val targetDir = context.cacheDir.apply { if (!exists()) mkdirs() }
        val stat = StatFs(targetDir.absolutePath)
        return stat.availableBlocksLong * stat.blockSizeLong
    }

    fun getTotalStorageBytes(): Long {
        val targetDir = context.cacheDir.apply { if (!exists()) mkdirs() }
        val stat = StatFs(targetDir.absolutePath)
        return stat.blockCountLong * stat.blockSizeLong
    }

    /**
     * Exact byte count for `studio_camera_clips`.
     */
    fun getCameraClipsBytes(): Long = dirSize(File(context.cacheDir, DIR_STUDIO_CAMERA_CLIPS))

    /**
     * Exact byte count for `video_snippet_clipboard`.
     */
    fun getVideoClipboardBytes(): Long = dirSize(File(context.cacheDir, DIR_VIDEO_SNIPPET_CLIPBOARD))

    /**
     * Exact byte count for `studio_photo_buffer`.
     */
    fun getPhotoBufferBytes(): Long = dirSize(File(context.cacheDir, DIR_STUDIO_PHOTO_BUFFER))

    /**
     * Exact byte count for `studio_doc_buffer`.
     */
    fun getDocBufferBytes(): Long = dirSize(File(context.cacheDir, DIR_STUDIO_DOC_BUFFER))

    /**
     * Exact byte count strictly for `3d_adventure_cache` (5th tracked Studio directory).
     */
    fun getAdventureCacheBytes(): Long = dirSize(File(context.cacheDir, DIR_3D_ADVENTURE_CACHE))

    /**
     * Returns the exact byte count for the requested [StudioTrackedDirectory].
     */
    fun getDirectoryByteCount(directory: StudioTrackedDirectory): Long {
        return when (directory) {
            StudioTrackedDirectory.CAMERA_CLIPS -> getCameraClipsBytes()
            StudioTrackedDirectory.VIDEO_CLIPBOARD -> getVideoClipboardBytes()
            StudioTrackedDirectory.PHOTO_BUFFER -> getPhotoBufferBytes()
            StudioTrackedDirectory.DOC_BUFFER -> getDocBufferBytes()
            StudioTrackedDirectory.ADVENTURE_CACHE -> getAdventureCacheBytes()
        }
    }

    /**
     * Returns an ordered map of directory-specific byte counts across all five tracked Studio directories.
     */
    fun getTrackedDirectoryBytesMap(): Map<StudioTrackedDirectory, Long> {
        return linkedMapOf(
            StudioTrackedDirectory.CAMERA_CLIPS to getCameraClipsBytes(),
            StudioTrackedDirectory.VIDEO_CLIPBOARD to getVideoClipboardBytes(),
            StudioTrackedDirectory.PHOTO_BUFFER to getPhotoBufferBytes(),
            StudioTrackedDirectory.DOC_BUFFER to getDocBufferBytes(),
            StudioTrackedDirectory.ADVENTURE_CACHE to getAdventureCacheBytes()
        )
    }

    fun getUsedStudioCacheBytes(): Long {
        val captures3d = File(context.cacheDir, DIR_STUDIO_3D_CAPTURES)
        val renderedVideos = File(context.cacheDir, DIR_STUDIO_RENDERED_VIDEOS)
        val adventureVideoCache = File(context.cacheDir, DIR_ADVENTURE_VIDEO_CACHE)

        return getCameraClipsBytes() +
            getVideoClipboardBytes() +
            getPhotoBufferBytes() +
            getDocBufferBytes() +
            getAdventureCacheBytes() +
            dirSize(captures3d) +
            dirSize(renderedVideos) +
            dirSize(adventureVideoCache)
    }

    fun isQuotaExceeded(): Boolean {
        return getUsedStudioCacheBytes() >= storageLimitBytes
    }

    /**
     * Returns `true` when used Studio cache reaches or exceeds the 80% High-Water Mark
     * (`>= 80%` of [storageLimitBytes]).
     */
    fun isHighWaterMarkReached(): Boolean {
        if (storageLimitBytes <= 0L) return true
        return (getUsedStudioCacheBytes() * 100L) >= (storageLimitBytes * HIGH_WATER_MARK_PERCENT)
    }

    /**
     * Returns `true` when used Studio cache is at or below the 50% Low-Water Mark
     * (`<= 50%` of [storageLimitBytes]).
     */
    fun isLowWaterMarkReached(): Boolean {
        if (storageLimitBytes <= 0L) return getUsedStudioCacheBytes() <= 0L
        return (getUsedStudioCacheBytes() * 100L) <= (storageLimitBytes * LOW_WATER_MARK_PERCENT)
    }

    /**
     * Verifies whether allocating [additionalBytes] fits beneath [storageLimitBytes] AND leaves
     * at least [CRITICAL_PARTITION_FLOOR_BYTES] (256 MB) of physical partition free space
     * reported by [getAvailableStorageBytes].
     */
    fun canAllocateBytes(additionalBytes: Long): Boolean {
        val required = additionalBytes.coerceAtLeast(0L)
        val fitsWithinStudioQuota = (getUsedStudioCacheBytes() + required) <= storageLimitBytes
        val remainingPhysicalBytes = getAvailableStorageBytes() - required
        val respectsCriticalFloor = remainingPhysicalBytes >= CRITICAL_PARTITION_FLOOR_BYTES
        return fitsWithinStudioQuota && respectsCriticalFloor
    }

    fun getUsageBreakdown(): StudioStorageBreakdown {
        val cameraClipsBytes = getCameraClipsBytes()
        val videoClipboardBytes = getVideoClipboardBytes()
        val photoBufferBytes = getPhotoBufferBytes()
        val docBufferBytes = getDocBufferBytes()
        val adventureCacheBytes = getAdventureCacheBytes()
        val auxiliary3dCapturesBytes = dirSize(File(context.cacheDir, DIR_STUDIO_3D_CAPTURES)) +
            dirSize(File(context.cacheDir, DIR_ADVENTURE_VIDEO_CACHE))
        val renderedVideosBytes = dirSize(File(context.cacheDir, DIR_STUDIO_RENDERED_VIDEOS))

        val totalUsed = cameraClipsBytes +
            videoClipboardBytes +
            photoBufferBytes +
            docBufferBytes +
            adventureCacheBytes +
            auxiliary3dCapturesBytes +
            renderedVideosBytes

        return StudioStorageBreakdown(
            cameraClipsBytes = cameraClipsBytes,
            videoClipboardBytes = videoClipboardBytes,
            photoBufferBytes = photoBufferBytes,
            docBufferBytes = docBufferBytes,
            adventureCacheBytes = adventureCacheBytes,
            renderedVideosBytes = renderedVideosBytes,
            usedStudioCacheBytes = totalUsed,
            limitMb = limitMb,
            storageLimitBytes = storageLimitBytes,
            availableStorageBytes = getAvailableStorageBytes(),
            isQuotaExceeded = totalUsed >= storageLimitBytes,
            isHighWaterMarkReached = storageLimitBytes <= 0L || (totalUsed * 100L) >= (storageLimitBytes * HIGH_WATER_MARK_PERCENT),
            isLowWaterMarkReached = if (storageLimitBytes <= 0L) totalUsed <= 0L else (totalUsed * 100L) <= (storageLimitBytes * LOW_WATER_MARK_PERCENT),
            auxiliary3dCapturesBytes = auxiliary3dCapturesBytes
        )
    }

    /**
     * Safely prunes oldest regular temporary cache files across tracked Studio directories
     * until `(usedStudioCacheBytes + additionalBytesNeeded) <= storageLimitBytes`, skipping
     * any file whose canonical or absolute path appears in [protectedPaths].
     *
     * @return Total bytes reclaimed.
     */
    fun pruneOldestTemporaryFilesToFit(
        additionalBytesNeeded: Long = 0L,
        protectedPaths: Set<String> = emptySet()
    ): Long {
        val required = additionalBytesNeeded.coerceAtLeast(0L)
        var currentUsed = getUsedStudioCacheBytes()
        if (currentUsed + required <= storageLimitBytes) return 0L

        val normalizedProtected = protectedPaths.flatMap { raw ->
            val f = File(raw)
            listOfNotNull(raw, f.absolutePath, runCatching { f.canonicalPath }.getOrNull())
        }.toSet()

        val trackedDirs = listOf(
            File(context.cacheDir, DIR_STUDIO_CAMERA_CLIPS),
            File(context.cacheDir, DIR_VIDEO_SNIPPET_CLIPBOARD),
            File(context.cacheDir, DIR_STUDIO_PHOTO_BUFFER),
            File(context.cacheDir, DIR_STUDIO_DOC_BUFFER),
            File(context.cacheDir, DIR_3D_ADVENTURE_CACHE),
            File(context.cacheDir, DIR_STUDIO_3D_CAPTURES),
            File(context.cacheDir, DIR_STUDIO_RENDERED_VIDEOS),
            File(context.cacheDir, DIR_ADVENTURE_VIDEO_CACHE)
        )

        val candidateFiles = trackedDirs
            .filter { it.exists() }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile }.toList() }
            .filter { file ->
                val canonical = runCatching { file.canonicalPath }.getOrNull()
                file.absolutePath !in normalizedProtected &&
                    (canonical == null || canonical !in normalizedProtected)
            }
            .sortedBy { it.lastModified() }

        var reclaimedBytes = 0L
        for (file in candidateFiles) {
            if (currentUsed + required <= storageLimitBytes) break
            val length = file.length()
            if (runCatching { file.delete() }.getOrDefault(false)) {
                reclaimedBytes += length
                currentUsed = (currentUsed - length).coerceAtLeast(0L)
            }
        }
        return reclaimedBytes
    }

    private fun dirSize(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.map { it.length() }.sum()
    }

    companion object {
        const val DEFAULT_STORAGE_LIMIT_MB = 1536L
        const val BYTES_PER_MB = 1024L * 1024L
        const val HIGH_WATER_MARK_PERCENT = 80L
        const val LOW_WATER_MARK_PERCENT = 50L
        const val CRITICAL_PARTITION_FLOOR_MB = 256L
        const val CRITICAL_PARTITION_FLOOR_BYTES = CRITICAL_PARTITION_FLOOR_MB * BYTES_PER_MB

        const val DIR_STUDIO_CAMERA_CLIPS = "studio_camera_clips"
        const val DIR_VIDEO_SNIPPET_CLIPBOARD = "video_snippet_clipboard"
        const val DIR_STUDIO_PHOTO_BUFFER = "studio_photo_buffer"
        const val DIR_STUDIO_DOC_BUFFER = "studio_doc_buffer"
        const val DIR_3D_ADVENTURE_CACHE = "3d_adventure_cache"
        const val DIR_STUDIO_3D_CAPTURES = "studio_3d_captures"
        const val DIR_STUDIO_RENDERED_VIDEOS = "studio_rendered_videos"
        const val DIR_ADVENTURE_VIDEO_CACHE = "adventure_video_cache"

        /**
         * Emits a fresh [LocalStorageQuotaMonitor] whenever `local_studio_storage_limit_mb`
         * changes in Jetpack DataStore.
         */
        fun observeFromDataStore(context: Context): Flow<LocalStorageQuotaMonitor> {
            val appContext = context.applicationContext ?: context
            return AppSettingsManager.observeLocalStudioStorageLimitMb(appContext)
                .map { dynamicLimitMb -> LocalStorageQuotaMonitor(appContext, dynamicLimitMb) }
        }
    }
}
