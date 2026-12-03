package com.example.util

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.data.db.AppDatabase
import com.example.workspace.GoogleWorkspaceClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Constrained WorkManager [CoroutineWorker] that offloads pending `media_asset_queues` chunks
 * to Google Drive in `priority DESC, partIndex ASC` order (`PART_001` first), streams payloads
 * directly via `FileContent` into the bound project Drive folder (`boundDriveFolderId`), updates
 * `remoteDriveFileId`, and triggers [StudioStoragePruner].
 */
class StudioDriveOffloadWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
        val db = testDatabaseOverride ?: AppDatabase.getInstance(applicationContext)
        val projectStudioDao = db.projectStudioDao()
        val workspaceClient = GoogleWorkspaceClient.testOverrideClient ?: GoogleWorkspaceClient()

        val wifiOnlyMode = AppSettingsManager.isStudioDriveUploadWifiOnly(applicationContext)
        val pendingUploads = projectStudioDao.getPendingUploadsOrderedSync(limit = MAX_UPLOAD_BATCH_SIZE)
        var uploadedCount = 0
        var deferredAuthCount = 0
        var failedCount = 0

        for (asset in pendingUploads) {
            val projectStudio = projectStudioDao.getProjectStudioSync(asset.projectId)
            val boundDriveFolderId = projectStudio?.boundDriveFolderId?.trim()?.takeIf { it.isNotBlank() }
            val localFile = StudioAssetFileResolver.resolveFileForAsset(applicationContext, asset)
            if (localFile == null || !localFile.exists()) {
                Log.w(TAG, "Skipping pending upload '${asset.assetId}': local file not found in Studio cache.")
                StudioStorageLifecycleLogger.logAutoUploadStatus(
                    context = applicationContext,
                    wifiOnly = wifiOnlyMode,
                    status = "MISSING_LOCAL_FILE",
                    assetId = asset.assetId,
                    partIndex = asset.partIndex,
                    isPartialFile = asset.isPartialFile,
                    boundDriveFolderId = boundDriveFolderId,
                    detail = "Local cache file not found"
                )
                continue
            }

            val driveFileName = StudioAssetFileResolver.buildDriveUploadFileName(localFile, asset)
            val resolvedMimeType = StudioAssetFileResolver.resolveMimeType(asset.mimeCategory, localFile)

            val response = workspaceClient.uploadStudioFileStreamToDrive(
                localFile = localFile,
                fileName = driveFileName,
                mimeType = resolvedMimeType,
                boundDriveFolderId = boundDriveFolderId,
                context = applicationContext
            )

            when (response.optString("status")) {
                "ok" -> {
                    val driveFileId = response.optString("driveFileId").trim()
                    if (driveFileId.isNotBlank()) {
                        projectStudioDao.markAssetUploaded(
                            assetId = asset.assetId,
                            remoteDriveFileId = driveFileId,
                            localFileDeleted = false
                        )
                        uploadedCount++
                        StudioStorageLifecycleLogger.logAutoUploadStatus(
                            context = applicationContext,
                            wifiOnly = wifiOnlyMode,
                            status = "SUCCESS",
                            assetId = asset.assetId,
                            partIndex = asset.partIndex,
                            isPartialFile = asset.isPartialFile,
                            boundDriveFolderId = boundDriveFolderId,
                            remoteDriveFileId = driveFileId,
                            detail = driveFileName
                        )
                    } else {
                        failedCount++
                        StudioStorageLifecycleLogger.logAutoUploadStatus(
                            context = applicationContext,
                            wifiOnly = wifiOnlyMode,
                            status = "FAILED",
                            assetId = asset.assetId,
                            partIndex = asset.partIndex,
                            isPartialFile = asset.isPartialFile,
                            boundDriveFolderId = boundDriveFolderId,
                            detail = "Blank driveFileId returned"
                        )
                    }
                }
                "unauthorized" -> {
                    deferredAuthCount++
                    StudioStorageLifecycleLogger.logAutoUploadStatus(
                        context = applicationContext,
                        wifiOnly = wifiOnlyMode,
                        status = "DEFERRED_AUTH",
                        assetId = asset.assetId,
                        partIndex = asset.partIndex,
                        isPartialFile = asset.isPartialFile,
                        boundDriveFolderId = boundDriveFolderId,
                        detail = "Google Drive OAuth token required"
                    )
                }
                else -> {
                    failedCount++
                    val errMsg = response.optString("message").ifBlank { "Upload request failed" }
                    StudioStorageLifecycleLogger.logAutoUploadStatus(
                        context = applicationContext,
                        wifiOnly = wifiOnlyMode,
                        status = "FAILED",
                        assetId = asset.assetId,
                        partIndex = asset.partIndex,
                        isPartialFile = asset.isPartialFile,
                        boundDriveFolderId = boundDriveFolderId,
                        detail = errMsg
                    )
                }
            }
        }

        val configuredLimitMb = AppSettingsManager.getLocalStudioStorageLimitMb(applicationContext)
        val quotaMonitor = LocalStorageQuotaMonitor(
            context = applicationContext,
            limitMb = configuredLimitMb
        )
        val pruner = StudioStoragePruner(
            context = applicationContext,
            projectStudioDao = projectStudioDao,
            quotaMonitor = quotaMonitor
        )
        val pruneReport = pruner.prune(triggerSource = "AUTO_OFFLOAD_WORKER")
        if (pendingUploads.isNotEmpty() || pruneReport.bytesReclaimed > 0L) {
            StudioStorageLifecycleLogger.logOffloadCycleSummary(
                context = applicationContext,
                wifiOnly = wifiOnlyMode,
                uploadedCount = uploadedCount,
                deferredAuthCount = deferredAuthCount,
                failedCount = failedCount,
                bytesReclaimed = pruneReport.bytesReclaimed
            )
        }

        if (failedCount > 0 && uploadedCount == 0) {
            if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                Result.retry()
            } else {
                com.example.sync.BackgroundSyncSnackbarNotifier.notifySyncFailed("Drive media offload")
                Result.failure(
                    workDataOf(
                        KEY_OUT_UPLOADED_COUNT to uploadedCount,
                        KEY_OUT_DEFERRED_AUTH_COUNT to deferredAuthCount,
                        KEY_OUT_FAILED_COUNT to failedCount,
                        KEY_OUT_BYTES_RECLAIMED to pruneReport.bytesReclaimed,
                        KEY_OUT_TIER1_DELETED to pruneReport.tier1FilesDeleted,
                        KEY_OUT_TIER2_DELETED to pruneReport.tier2FilesDeleted
                    )
                )
            }
        } else {
            Result.success(
                workDataOf(
                    KEY_OUT_UPLOADED_COUNT to uploadedCount,
                    KEY_OUT_DEFERRED_AUTH_COUNT to deferredAuthCount,
                    KEY_OUT_FAILED_COUNT to failedCount,
                    KEY_OUT_BYTES_RECLAIMED to pruneReport.bytesReclaimed,
                    KEY_OUT_TIER1_DELETED to pruneReport.tier1FilesDeleted,
                    KEY_OUT_TIER2_DELETED to pruneReport.tier2FilesDeleted
                )
            )
        }
        } catch (t: Throwable) {
            rethrowIfCancellation(t)
            Log.w(TAG, "StudioDriveOffloadWorker failed on attempt $runAttemptCount: ${t.message}", t)
            if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                Result.retry()
            } else {
                com.example.sync.BackgroundSyncSnackbarNotifier.notifySyncFailed(
                    workerLabel = "Drive media offload",
                    detail = t.localizedMessage
                )
                Result.failure()
            }
        }
    }

    companion object {
        private const val TAG = "StudioDriveOffloadWrk"
        const val UNIQUE_WORK_NAME = "gemi_studio_drive_offload_work"
        const val WORK_TAG = "STUDIO_DRIVE_OFFLOAD"
        const val MAX_UPLOAD_BATCH_SIZE = 50
        const val MAX_RETRY_ATTEMPTS = 3

        const val KEY_OUT_UPLOADED_COUNT = "uploaded_count"
        const val KEY_OUT_DEFERRED_AUTH_COUNT = "deferred_auth_count"
        const val KEY_OUT_FAILED_COUNT = "failed_count"
        const val KEY_OUT_BYTES_RECLAIMED = "bytes_reclaimed"
        const val KEY_OUT_TIER1_DELETED = "tier1_deleted"
        const val KEY_OUT_TIER2_DELETED = "tier2_deleted"

        @Volatile
        var testDatabaseOverride: AppDatabase? = null

        /**
         * Builds the battery-aware and network-aware [Constraints] for Studio Drive chunk offload,
         * allowing connected Wi-Fi, Ethernet, USB tethering, and cellular adapters (`NetworkType.CONNECTED`)
         * while requiring battery not low.
         */
        fun buildConstraints(wifiOnly: Boolean): Constraints {
            return Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
        }

        /**
         * Builds a constrained [OneTimeWorkRequest] for [StudioDriveOffloadWorker].
         */
        fun buildWorkRequest(wifiOnly: Boolean): OneTimeWorkRequest {
            return OneTimeWorkRequestBuilder<StudioDriveOffloadWorker>()
                .setConstraints(buildConstraints(wifiOnly))
                .addTag(WORK_TAG)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30L, TimeUnit.SECONDS)
                .build()
        }

        /**
         * Enqueues unique background Google Drive chunk offload work using the configured
         * [wifiOnly] preference.
         */
        fun enqueue(
            context: Context,
            wifiOnly: Boolean = AppSettingsManager.isStudioDriveUploadWifiOnly(context),
            policy: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE
        ): OneTimeWorkRequest {
            val request = buildWorkRequest(wifiOnly)
            runCatching {
                WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                    UNIQUE_WORK_NAME,
                    policy,
                    request
                )
            }.onFailure { error ->
                Log.w(TAG, "WorkManager enqueue skipped: ${error.message}")
            }
            return request
        }
    }
}
