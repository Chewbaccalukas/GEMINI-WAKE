package com.example.nexus.sync

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.R
import com.example.data.db.AppDatabase
import com.example.data.firebase.OperationType
import com.example.data.firebase.handleFirestoreError
import com.example.nexus.data.DiagnosticLogEntity
import com.example.nexus.data.NexusWorkspaceDao
import com.example.nexus.data.SyncQueueOperationEntity
import com.example.nexus.engine.MultiFormatAndCryptoEngine
import com.example.util.rethrowIfCancellation
import com.example.workspace.GoogleWorkspaceClient
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.math.pow

/**
 * `[WM-02]` WorkManager Outbox Drainer for Gemi v26.0 Hybrid Cloud Bridge.
 *
 * Drains `sync_queue_operations` with exponential backoff across:
 * 1. Cloud Firestore dual-path thread sync (`/users/{uid}/threads/multi_gemini_sync` and
 *    authenticated `/users/note20_5g_user/threads/multi_gemini_sync` fallback; stays safely
 *    queued in local Room when signed out or offline).
 * 2. Google Drive API v3 multipart file backup (`drive.file`).
 * 3. Google Docs API v1 AST document export (`documents`).
 */
class BridgeSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val db = AppDatabase.getInstance(applicationContext)
            val dao = db.nexusWorkspaceDao()
            val workspaceClient = GoogleWorkspaceClient.testOverrideClient ?: GoogleWorkspaceClient()
            val outcome = drainPendingOperations(
                context = applicationContext,
                dao = dao,
                workspaceClient = workspaceClient
            )
            if (outcome.shouldRetry) {
                if (runAttemptCount < 3) {
                    Result.retry()
                } else {
                    com.example.sync.BackgroundSyncSnackbarNotifier.notifySyncFailed("Bridge cloud sync")
                    Result.failure()
                }
            } else {
                Result.success()
            }
        } catch (t: Throwable) {
            rethrowIfCancellation(t)
            Log.w(TAG, "$WM02_TAG BridgeSyncWorker failed on attempt $runAttemptCount: ${t.message}", t)
            if (runAttemptCount < 3) {
                Result.retry()
            } else {
                com.example.sync.BackgroundSyncSnackbarNotifier.notifySyncFailed(
                    workerLabel = "Bridge cloud sync",
                    detail = t.localizedMessage
                )
                Result.failure()
            }
        }
    }

    data class DrainSummary(
        val completedCount: Int,
        val deferredAuthCount: Int,
        val failedCount: Int,
        val shouldRetry: Boolean
    )

    companion object {
        private const val TAG = "BridgeSyncWorker"
        const val WM02_TAG = "[WM-02]"
        const val UNIQUE_WORK_NAME = "gemi_wm02_bridge_sync"
        const val FALLBACK_THREAD_USER_ID = "note20_5g_user"
        const val DEFAULT_SYNC_THREAD_ID = "multi_gemini_sync"

        fun enqueueOneTimeSync(
            context: Context,
            respectBatteryThrottle: Boolean = true
        ) {
            runCatching {
                val appCtx = context.applicationContext ?: context
                val batteryState = com.example.voice.BatterySaverMonitorWorker.refreshBatterySaverStatus(appCtx)
                val delayMinutes = if (respectBatteryThrottle && !batteryState.isCharging) {
                    when (batteryState.syncThrottleTier) {
                        com.example.voice.SyncThrottleTier.DEEP_CONSERVATION_120M -> 30L
                        com.example.voice.SyncThrottleTier.THROTTLED_60M -> 15L
                        com.example.voice.SyncThrottleTier.NORMAL_15M -> 0L
                    }
                } else {
                    0L
                }
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val builder = OneTimeWorkRequestBuilder<BridgeSyncWorker>()
                    .setConstraints(constraints)
                    .addTag(WM02_TAG)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30L, TimeUnit.SECONDS)
                if (delayMinutes > 0L) {
                    builder.setInitialDelay(delayMinutes, TimeUnit.MINUTES)
                }
                WorkManager.getInstance(appCtx).enqueueUniqueWork(
                    UNIQUE_WORK_NAME,
                    ExistingWorkPolicy.REPLACE,
                    builder.build()
                )
            }.onFailure { e ->
                Log.w(TAG, "$WM02_TAG WorkManager enqueue skipped: ${e.message}")
            }
        }

        suspend fun drainPendingOperations(
            context: Context,
            dao: NexusWorkspaceDao,
            workspaceClient: GoogleWorkspaceClient = GoogleWorkspaceClient()
        ): DrainSummary {
            val nowMs = System.currentTimeMillis()
            val pending = dao.getReadySyncOperations(nowEpochMs = nowMs, limit = 40)
            if (pending.isEmpty()) {
                return DrainSummary(0, 0, 0, false)
            }

            var completed = 0
            var deferredAuth = 0
            var failed = 0

            val currentUser = runCatching { Firebase.auth.currentUser }.getOrNull()

            for (op in pending) {
                val opStartMs = System.currentTimeMillis()
                try {
                    when (op.operationType) {
                        SyncQueueOperationEntity.OP_FIRESTORE_THREAD_SYNC -> {
                            if (com.example.voice.BatterySaverMonitorWorker.isLowBatterySyncBlocked(context)) {
                                com.example.util.BridgeAndSyncTelemetryTracker.recordFirestoreSyncOp(
                                    latencyMs = 0L,
                                    operation = "THREAD_FIRESTORE_SYNC",
                                    success = false,
                                    queuedOffline = true,
                                    docPath = "users/${currentUser?.uid ?: "signed_out"}/threads/${op.targetEntityId}",
                                    context = context,
                                    summary = "Sync paused due to low battery (toggle manual sync on widget to override)"
                                )
                                deferredAuth++
                                continue
                            }
                            if (currentUser == null) {
                                // Zero-Lockout policy: keep in local Room outbox while signed out; never send unauthenticated Firestore writes
                                com.example.util.BridgeAndSyncTelemetryTracker.recordFirestoreSyncOp(
                                    latencyMs = 0L,
                                    operation = "THREAD_FIRESTORE_SYNC",
                                    success = false,
                                    queuedOffline = false,
                                    docPath = "users/(signed_out)/threads/${op.targetEntityId}",
                                    context = context,
                                    summary = "Thread ${op.targetEntityId} held in Room outbox (signed out)",
                                    deferredAuth = true
                                )
                                deferredAuth++
                                continue
                            }
                            syncThreadTurnToFirestore(context, dao, currentUser.uid, op)
                            completed++
                        }
                        SyncQueueOperationEntity.OP_DRIVE_MULTIPART_BACKUP -> {
                            val ok = syncFileToGoogleDrive(context, dao, workspaceClient, op)
                            if (ok) completed++ else deferredAuth++
                        }
                        SyncQueueOperationEntity.OP_DOCS_AST_EXPORT -> {
                            val ok = syncFileToGoogleDocsAst(context, dao, workspaceClient, op)
                            if (ok) completed++ else deferredAuth++
                        }
                        else -> {
                            dao.updateSyncOperation(
                                op.copy(
                                    status = SyncQueueOperationEntity.STATUS_COMPLETED,
                                    updatedAt = System.currentTimeMillis()
                                )
                            )
                            completed++
                        }
                    }
                } catch (e: Exception) {
                    rethrowIfCancellation(e)
                    if (com.example.ui.auth.AuthRepository.isPermissionDeniedOrUnauthenticated(e)) {
                        com.example.ui.auth.AuthRepository.onFirestorePermissionDenied(context, e)
                    }
                    failed++
                    if (op.operationType == SyncQueueOperationEntity.OP_FIRESTORE_THREAD_SYNC) {
                        val elapsed = (System.currentTimeMillis() - opStartMs).coerceAtLeast(1L)
                        com.example.util.BridgeAndSyncTelemetryTracker.recordFirestoreSyncOp(
                            latencyMs = elapsed,
                            operation = "THREAD_FIRESTORE_SYNC",
                            success = false,
                            queuedOffline = false,
                            docPath = "users/${currentUser?.uid ?: "unknown"}/threads/${op.targetEntityId}",
                            context = context,
                            summary = "Thread sync retry scheduled",
                            errorMessage = e.localizedMessage ?: "Sync error"
                        )
                    }
                    val nextAttempts = op.attemptCount + 1
                    val backoffDelayMs = min(
                        30_000L * (2.0.pow(nextAttempts.coerceAtMost(5).toDouble())).toLong(),
                        900_000L
                    )
                    dao.updateSyncOperation(
                        op.copy(
                            attemptCount = nextAttempts,
                            status = SyncQueueOperationEntity.STATUS_FAILED,
                            lastError = e.localizedMessage ?: "Sync error",
                            nextRetryEpochMs = System.currentTimeMillis() + backoffDelayMs,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    dao.insertDiagnosticLog(
                        DiagnosticLogEntity(
                            subsystem = "BRIDGE_SYNC",
                            level = "WARN",
                            eventTag = "WM02_RETRY_SCHEDULED",
                            message = "$WM02_TAG ${op.operationType} (${op.targetEntityId}) retry #$nextAttempts: ${e.localizedMessage}"
                        )
                    )
                }
            }

            dao.pruneCompletedSyncOperations()
            return DrainSummary(
                completedCount = completed,
                deferredAuthCount = deferredAuth,
                failedCount = failed,
                shouldRetry = failed > 0
            )
        }

        private suspend fun syncThreadTurnToFirestore(
            context: Context,
            dao: NexusWorkspaceDao,
            uid: String,
            op: SyncQueueOperationEntity
        ) {
            val startedMs = System.currentTimeMillis()
            val databaseId = context.getString(R.string.firestore_database_id)
            val firestore = FirebaseFirestore.getInstance(databaseId)
            val payload = JSONObject(op.payloadJson)
            val threadId = payload.optString("threadId", DEFAULT_SYNC_THREAD_ID).ifBlank { DEFAULT_SYNC_THREAD_ID }
            val messageId = payload.optString("messageId", op.targetEntityId)
            val channel = payload.optString("channel", "#multi-gemini-sync")
            val role = payload.optString("role", "user")
            val content = payload.optString("content", "").take(18_000)

            val docData = hashMapOf<String, Any>(
                "threadId" to threadId,
                "authorUid" to uid,
                "lastMessageId" to messageId,
                "channel" to channel,
                "role" to role,
                "content" to content,
                "updatedAt" to FieldValue.serverTimestamp()
            )

            val primaryPath = "users/$uid/threads/$threadId"
            try {
                firestore.document(primaryPath).set(docData, SetOptions.merge()).await()
            } catch (e: Exception) {
                rethrowIfCancellation(e)
                handleFirestoreError(e, OperationType.WRITE, primaryPath)
            }

            // Authenticated Note 20 5G shared sync bridge path
            val fallbackPath = "users/$FALLBACK_THREAD_USER_ID/threads/$DEFAULT_SYNC_THREAD_ID"
            if (threadId == DEFAULT_SYNC_THREAD_ID) {
                try {
                    firestore.document(fallbackPath).set(docData, SetOptions.merge()).await()
                } catch (e: Exception) {
                    rethrowIfCancellation(e)
                    handleFirestoreError(e, OperationType.WRITE, fallbackPath)
                }
            }

            dao.updateThreadMessageSyncStatus(messageId, "SYNCED", primaryPath)
            dao.updateSyncOperation(
                op.copy(
                    status = SyncQueueOperationEntity.STATUS_COMPLETED,
                    lastError = null,
                    updatedAt = System.currentTimeMillis()
                )
            )
            val elapsed = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
            com.example.util.BridgeAndSyncTelemetryTracker.recordFirestoreSyncOp(
                latencyMs = elapsed,
                operation = "THREAD_FIRESTORE_SYNC",
                success = true,
                queuedOffline = false,
                docPath = primaryPath,
                context = context,
                summary = "Synced $channel turn $messageId to Firestore"
            )
        }

        private suspend fun syncFileToGoogleDrive(
            context: Context,
            dao: NexusWorkspaceDao,
            workspaceClient: GoogleWorkspaceClient,
            op: SyncQueueOperationEntity
        ): Boolean {
            val file = dao.getWorkspaceFileById(op.targetEntityId) ?: run {
                dao.updateSyncOperation(op.copy(status = SyncQueueOperationEntity.STATUS_COMPLETED))
                return true
            }
            val bytes = if (file.format == "docx") {
                MultiFormatAndCryptoEngine.writeMarkdownOrTextToDocxBytes(file.content)
            } else {
                file.content.toByteArray(StandardCharsets.UTF_8)
            }
            val response = workspaceClient.uploadMultipartFileToDrive(
                fileName = file.name,
                mimeType = file.mimeType,
                contentBytes = bytes,
                existingDriveFileId = file.driveFileId,
                context = context
            )
            return when (response.optString("status")) {
                "ok" -> {
                    val driveId = response.optString("driveFileId").takeIf { it.isNotBlank() }
                    dao.upsertWorkspaceFile(
                        file.copy(
                            driveFileId = driveId ?: file.driveFileId,
                            syncStatus = "SYNCED_DRIVE",
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    dao.updateSyncOperation(
                        op.copy(
                            status = SyncQueueOperationEntity.STATUS_COMPLETED,
                            lastError = null,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    dao.insertDiagnosticLog(
                        DiagnosticLogEntity(
                            subsystem = "BRIDGE_SYNC",
                            level = "INFO",
                            eventTag = "DRIVE_BACKUP_OK",
                            message = "$WM02_TAG Synced ${file.name} to Google Drive (id=$driveId)"
                        )
                    )
                    true
                }
                "unauthorized" -> false
                else -> throw IllegalStateException(response.optString("error", "Drive upload failed"))
            }
        }

        private suspend fun syncFileToGoogleDocsAst(
            context: Context,
            dao: NexusWorkspaceDao,
            workspaceClient: GoogleWorkspaceClient,
            op: SyncQueueOperationEntity
        ): Boolean {
            val file = dao.getWorkspaceFileById(op.targetEntityId) ?: run {
                dao.updateSyncOperation(op.copy(status = SyncQueueOperationEntity.STATUS_COMPLETED))
                return true
            }
            val response = workspaceClient.exportMarkdownToGoogleDocAst(
                title = file.name.substringBeforeLast('.'),
                markdownContent = file.content,
                existingDocId = file.googleDocId,
                context = context
            )
            return when (response.optString("status")) {
                "ok" -> {
                    val docId = response.optString("googleDocId").takeIf { it.isNotBlank() }
                    dao.upsertWorkspaceFile(
                        file.copy(
                            googleDocId = docId ?: file.googleDocId,
                            syncStatus = "SYNCED_DOCS",
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    dao.updateSyncOperation(
                        op.copy(
                            status = SyncQueueOperationEntity.STATUS_COMPLETED,
                            lastError = null,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    dao.insertDiagnosticLog(
                        DiagnosticLogEntity(
                            subsystem = "BRIDGE_SYNC",
                            level = "INFO",
                            eventTag = "DOCS_AST_OK",
                            message = "$WM02_TAG Synced ${file.name} to Google Docs AST (docId=$docId)"
                        )
                    )
                    true
                }
                "unauthorized" -> false
                else -> throw IllegalStateException(response.optString("error", "Docs AST export failed"))
            }
        }
    }
}
