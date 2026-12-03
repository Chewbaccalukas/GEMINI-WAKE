package com.example.mesh

import android.content.Context
import android.util.Log
import com.example.BuildConfig
import com.example.R
import com.example.data.firebase.OperationType
import com.example.data.firebase.handleFirestoreError
import com.example.profile.HardwareTargetKey
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.UUID

data class MeshPresenceSummary(
    val userId: String,
    val hardwareKey: String,
    val packageName: String,
    val nodeRole: String,
    val deviceLabel: String,
    val isOnline: Boolean,
    val activeWorkspaceId: String,
    val lastCommandPrefix: String?,
    val lastHeartbeatMs: Long
)

data class MeshAgentTaskSummary(
    val taskId: String,
    val userId: String,
    val workspaceId: String,
    val sourcePackage: String,
    val sourceNodeRole: String,
    val targetPackage: String,
    val hardwareKey: String,
    val commandType: String,
    val status: String,
    val title: String,
    val documentId: String?,
    val blockId: String?,
    val correlationId: String,
    val resultMessage: String?,
    val createdAtMs: Long
)

/**
 * Dual-scope Cloud Firestore repository for hardware mesh CAPTURE_NODE presence and
 * offline/cross-device agentTasks queuing under:
 * - /users/{uid}/editorPresence/{hardwareKey} & /users/{uid}/agentTasks/{taskId}
 * - /sharedWorkspaces/{workspaceId}/editorPresence/{hardwareKey} & /sharedWorkspaces/{workspaceId}/agentTasks/{taskId}
 */
object MeshCloudSyncRepository {
    private const val TAG = "MeshCloudSyncRepo"

    private val _peerPresence = MutableStateFlow<List<MeshPresenceSummary>>(emptyList())
    val peerPresence: StateFlow<List<MeshPresenceSummary>> = _peerPresence.asStateFlow()

    private val _recentCloudTasks = MutableStateFlow<List<MeshAgentTaskSummary>>(emptyList())
    val recentCloudTasks: StateFlow<List<MeshAgentTaskSummary>> = _recentCloudTasks.asStateFlow()

    private val _lastCloudSyncStatus = MutableStateFlow("Cloud mesh standby")
    val lastCloudSyncStatus: StateFlow<String> = _lastCloudSyncStatus.asStateFlow()

    private var presenceListener: ListenerRegistration? = null
    private var tasksListener: ListenerRegistration? = null
    private var subscribedScopeKey: String? = null

    private fun firestore(context: Context): FirebaseFirestore {
        return FirebaseFirestore.getInstance(context.applicationContext.getString(R.string.firestore_database_id))
    }

    private fun resolveHardwareKey(context: Context): HardwareTargetKey {
        val smallestDp = context.resources.configuration.smallestScreenWidthDp
        return HardwareTargetKey.detectFromBuild(smallestScreenWidthDp = smallestDp)
    }

    fun startRealtimeObservers(context: Context, workspaceIdOverride: String? = null) {
        val appCtx = context.applicationContext
        val uid = runCatching { Firebase.auth.currentUser?.uid }.getOrNull()?.trim().orEmpty()
        if (uid.isEmpty()) {
            stopRealtimeObservers()
            _lastCloudSyncStatus.value = "Sign in with Google for cloud mesh sync"
            return
        }
        val workspaceId = (workspaceIdOverride ?: MeshPreferencesStore.getActiveWorkspaceId(appCtx)).trim()
        val scopeKey = "$uid|$workspaceId"
        if (subscribedScopeKey == scopeKey && presenceListener != null && tasksListener != null) {
            return
        }
        stopRealtimeObservers()
        subscribedScopeKey = scopeKey

        val db = firestore(appCtx)
        if (workspaceId.isNotBlank()) {
            val wsPresencePath = "sharedWorkspaces/$workspaceId/editorPresence"
            val wsTasksPath = "sharedWorkspaces/$workspaceId/agentTasks"
            presenceListener = db.collection("sharedWorkspaces")
                .document(workspaceId)
                .collection("editorPresence")
                .whereArrayContains("memberUids", uid)
                .addSnapshotListener { snap, err ->
                    if (err != null) {
                        val wrapped = handleFirestoreError(err, OperationType.LIST, wsPresencePath)
                        _lastCloudSyncStatus.value = "Presence stream blocked: ${err.code.name}"
                        Log.w(TAG, wrapped.message ?: "Presence listener failed")
                        return@addSnapshotListener
                    }
                    _peerPresence.value = snap?.documents
                        ?.mapNotNull { parsePresenceSnapshot(it) }
                        ?.sortedByDescending { it.lastHeartbeatMs }
                        .orEmpty()
                }

            tasksListener = db.collection("sharedWorkspaces")
                .document(workspaceId)
                .collection("agentTasks")
                .whereArrayContains("memberUids", uid)
                .limit(20)
                .addSnapshotListener { snap, err ->
                    if (err != null) {
                        val wrapped = handleFirestoreError(err, OperationType.LIST, wsTasksPath)
                        _lastCloudSyncStatus.value = "Tasks stream blocked: ${err.code.name}"
                        Log.w(TAG, wrapped.message ?: "Tasks listener failed")
                        return@addSnapshotListener
                    }
                    _recentCloudTasks.value = snap?.documents
                        ?.mapNotNull { parseTaskSnapshot(it) }
                        ?.sortedByDescending { it.createdAtMs }
                        .orEmpty()
                }
            _lastCloudSyncStatus.value = "Observing shared workspace $workspaceId"
        } else {
            val personalPresencePath = "users/$uid/editorPresence"
            val personalTasksPath = "users/$uid/agentTasks"
            presenceListener = db.collection("users")
                .document(uid)
                .collection("editorPresence")
                .addSnapshotListener { snap, err ->
                    if (err != null) {
                        val wrapped = handleFirestoreError(err, OperationType.LIST, personalPresencePath)
                        _lastCloudSyncStatus.value = "Presence stream blocked: ${err.code.name}"
                        Log.w(TAG, wrapped.message ?: "Personal presence listener failed")
                        return@addSnapshotListener
                    }
                    _peerPresence.value = snap?.documents
                        ?.mapNotNull { parsePresenceSnapshot(it) }
                        ?.sortedByDescending { it.lastHeartbeatMs }
                        .orEmpty()
                }

            tasksListener = db.collection("users")
                .document(uid)
                .collection("agentTasks")
                .orderBy("createdAtMs", Query.Direction.DESCENDING)
                .limit(20)
                .addSnapshotListener { snap, err ->
                    if (err != null) {
                        val wrapped = handleFirestoreError(err, OperationType.LIST, personalTasksPath)
                        _lastCloudSyncStatus.value = "Tasks stream blocked: ${err.code.name}"
                        Log.w(TAG, wrapped.message ?: "Personal tasks listener failed")
                        return@addSnapshotListener
                    }
                    _recentCloudTasks.value = snap?.documents
                        ?.mapNotNull { parseTaskSnapshot(it) }
                        .orEmpty()
                }
            _lastCloudSyncStatus.value = "Observing personal mesh ($uid)"
        }
    }

    fun stopRealtimeObservers() {
        presenceListener?.remove()
        tasksListener?.remove()
        presenceListener = null
        tasksListener = null
        subscribedScopeKey = null
    }

    suspend fun publishCaptureNodePresence(
        context: Context,
        isOnline: Boolean = true,
        lastCommandPrefix: String? = null,
        workspaceIdOverride: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val uid = runCatching { Firebase.auth.currentUser?.uid }.getOrNull()?.trim().orEmpty()
        if (uid.isEmpty()) {
            _lastCloudSyncStatus.value = "Local-only CAPTURE_NODE (sign in for cloud presence)"
            return@withContext Result.failure(IllegalStateException("Google Sign-In required to publish cloud EditorPresence."))
        }
        val db = firestore(appCtx)
        val hw = resolveHardwareKey(appCtx)
        val workspaceId = (workspaceIdOverride ?: MeshPreferencesStore.getActiveWorkspaceId(appCtx)).trim()
        val nowMs = System.currentTimeMillis()
        val personalPath = "users/$uid/editorPresence/${hw.name}"

        return@withContext try {
            val personalRef = db.collection("users")
                .document(uid)
                .collection("editorPresence")
                .document(hw.name)
            val existingPersonal = personalRef.get().await()
            val cleanPrefix = lastCommandPrefix?.trim()?.takeIf { it.isNotBlank() }?.take(64)

            if (existingPersonal.exists()) {
                val updatePayload = linkedMapOf<String, Any>(
                    "packageName" to BuildConfig.APPLICATION_ID,
                    "nodeRole" to MeshNodeRole.CAPTURE_NODE.name,
                    "deviceLabel" to hw.displayName,
                    "isOnline" to isOnline,
                    "activeWorkspaceId" to workspaceId,
                    "lastHeartbeatMs" to nowMs,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (cleanPrefix != null) {
                    updatePayload["lastCommandPrefix"] = cleanPrefix
                }
                personalRef.update(updatePayload).await()
            } else {
                val createPayload = linkedMapOf<String, Any>(
                    "userId" to uid,
                    "hardwareKey" to hw.name,
                    "packageName" to BuildConfig.APPLICATION_ID,
                    "nodeRole" to MeshNodeRole.CAPTURE_NODE.name,
                    "deviceLabel" to hw.displayName,
                    "isOnline" to isOnline,
                    "activeWorkspaceId" to workspaceId,
                    "lastHeartbeatMs" to nowMs,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (cleanPrefix != null) {
                    createPayload["lastCommandPrefix"] = cleanPrefix
                }
                personalRef.set(createPayload).await()
            }

            if (workspaceId.isNotBlank()) {
                ensureSharedWorkspaceAndPublishPresence(
                    db = db,
                    uid = uid,
                    hw = hw,
                    workspaceId = workspaceId,
                    workspaceTitle = MeshPreferencesStore.getWorkspaceTitle(appCtx),
                    isOnline = isOnline,
                    lastCommandPrefix = cleanPrefix,
                    nowMs = nowMs
                )
            }
            startRealtimeObservers(appCtx, workspaceId)
            val scopeDesc = if (workspaceId.isNotBlank()) "personal + $workspaceId" else "personal"
            _lastCloudSyncStatus.value = "CAPTURE_NODE heartbeat synced ($scopeDesc)"
            Result.success(personalPath)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val wrapped = handleFirestoreError(e, OperationType.WRITE, personalPath)
            _lastCloudSyncStatus.value = "Presence sync failed: ${(e as? FirebaseFirestoreException)?.code?.name ?: e.message}"
            Result.failure(wrapped)
        }
    }

    private suspend fun ensureSharedWorkspaceAndPublishPresence(
        db: FirebaseFirestore,
        uid: String,
        hw: HardwareTargetKey,
        workspaceId: String,
        workspaceTitle: String,
        isOnline: Boolean,
        lastCommandPrefix: String?,
        nowMs: Long
    ) {
        val wsRef = db.collection("sharedWorkspaces").document(workspaceId)
        val wsSnap = runCatching { wsRef.get().await() }.getOrNull()
        val existingMembers = (wsSnap?.get("memberUids") as? List<*>)
            ?.mapNotNull { it as? String }
            ?.filter { it.isNotBlank() }
            .orEmpty()
        val members = (existingMembers + uid).distinct().take(16)

        if (wsSnap == null || !wsSnap.exists()) {
            wsRef.set(
                linkedMapOf(
                    "workspaceId" to workspaceId,
                    "ownerUid" to uid,
                    "title" to workspaceTitle.ifBlank { "Three-App Hardware Mesh" }.take(160),
                    "memberUids" to listOf(uid),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
        } else if (uid !in existingMembers) {
            wsRef.update(
                linkedMapOf<String, Any>(
                    "memberUids" to members,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
        }

        val wsPresenceRef = wsRef.collection("editorPresence").document(hw.name)
        val wsPresenceSnap = runCatching { wsPresenceRef.get().await() }.getOrNull()
        if (wsPresenceSnap != null && wsPresenceSnap.exists()) {
            val updatePayload = linkedMapOf<String, Any>(
                "packageName" to BuildConfig.APPLICATION_ID,
                "nodeRole" to MeshNodeRole.CAPTURE_NODE.name,
                "deviceLabel" to hw.displayName,
                "isOnline" to isOnline,
                "memberUids" to members,
                "lastHeartbeatMs" to nowMs,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (!lastCommandPrefix.isNullOrBlank()) {
                updatePayload["lastCommandPrefix"] = lastCommandPrefix
            }
            wsPresenceRef.update(updatePayload).await()
        } else {
            val createPayload = linkedMapOf<String, Any>(
                "userId" to uid,
                "hardwareKey" to hw.name,
                "packageName" to BuildConfig.APPLICATION_ID,
                "nodeRole" to MeshNodeRole.CAPTURE_NODE.name,
                "deviceLabel" to hw.displayName,
                "isOnline" to isOnline,
                "activeWorkspaceId" to workspaceId,
                "memberUids" to members,
                "lastHeartbeatMs" to nowMs,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (!lastCommandPrefix.isNullOrBlank()) {
                createPayload["lastCommandPrefix"] = lastCommandPrefix
            }
            wsPresenceRef.set(createPayload).await()
        }
    }

    suspend fun enqueueAgentTask(
        context: Context,
        envelope: MeshEnvelope,
        workspaceIdOverride: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val uid = runCatching { Firebase.auth.currentUser?.uid }.getOrNull()?.trim().orEmpty()
        if (uid.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("Google Sign-In required to enqueue cloud agentTasks."))
        }
        val workspaceId = (workspaceIdOverride ?: envelope.workspaceId.ifBlank {
            MeshPreferencesStore.getActiveWorkspaceId(appCtx)
        }).trim()
        val taskId = "task_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val db = firestore(appCtx)
        val hw = resolveHardwareKey(appCtx)
        val nowMs = System.currentTimeMillis()
        val safeTitle = envelope.title.trim().ifBlank { envelope.commandPrefix.ifBlank { envelope.commandType.name } }.take(200)
        val safeBody = envelope.body.trim().ifBlank { envelope.payloadJson }.ifBlank { safeTitle }.take(65_536)

        val targetPath = if (workspaceId.isNotBlank()) {
            "sharedWorkspaces/$workspaceId/agentTasks/$taskId"
        } else {
            "users/$uid/agentTasks/$taskId"
        }

        return@withContext try {
            if (workspaceId.isNotBlank()) {
                val wsRef = db.collection("sharedWorkspaces").document(workspaceId)
                val wsSnap = runCatching { wsRef.get().await() }.getOrNull()
                val existingMembers = (wsSnap?.get("memberUids") as? List<*>)
                    ?.mapNotNull { it as? String }
                    ?.filter { it.isNotBlank() }
                    .orEmpty()
                val members = (existingMembers + uid).distinct().take(16)
                if (wsSnap == null || !wsSnap.exists()) {
                    wsRef.set(
                        linkedMapOf(
                            "workspaceId" to workspaceId,
                            "ownerUid" to uid,
                            "title" to MeshPreferencesStore.getWorkspaceTitle(appCtx).take(160),
                            "memberUids" to listOf(uid),
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                } else if (uid !in existingMembers) {
                    wsRef.update(
                        linkedMapOf<String, Any>(
                            "memberUids" to members,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                }
                val taskPayload = linkedMapOf<String, Any>(
                    "taskId" to taskId,
                    "userId" to uid,
                    "workspaceId" to workspaceId,
                    "memberUids" to members,
                    "sourcePackage" to BuildConfig.APPLICATION_ID,
                    "sourceNodeRole" to MeshNodeRole.CAPTURE_NODE.name,
                    "targetPackage" to envelope.targetPackage,
                    "hardwareKey" to hw.name,
                    "commandType" to envelope.commandType.name,
                    "status" to MeshTaskStatus.PENDING.name,
                    "title" to safeTitle,
                    "body" to safeBody,
                    "correlationId" to envelope.correlationId.take(128),
                    "createdAtMs" to nowMs,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                envelope.documentId?.takeIf { it.isNotBlank() }?.let { taskPayload["documentId"] = it.take(128) }
                envelope.blockId?.takeIf { it.isNotBlank() }?.let { taskPayload["blockId"] = it.take(128) }
                wsRef.collection("agentTasks").document(taskId).set(taskPayload).await()
            } else {
                val taskPayload = linkedMapOf<String, Any>(
                    "taskId" to taskId,
                    "userId" to uid,
                    "workspaceId" to "",
                    "sourcePackage" to BuildConfig.APPLICATION_ID,
                    "sourceNodeRole" to MeshNodeRole.CAPTURE_NODE.name,
                    "targetPackage" to envelope.targetPackage,
                    "hardwareKey" to hw.name,
                    "commandType" to envelope.commandType.name,
                    "status" to MeshTaskStatus.PENDING.name,
                    "title" to safeTitle,
                    "body" to safeBody,
                    "correlationId" to envelope.correlationId.take(128),
                    "createdAtMs" to nowMs,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                envelope.documentId?.takeIf { it.isNotBlank() }?.let { taskPayload["documentId"] = it.take(128) }
                envelope.blockId?.takeIf { it.isNotBlank() }?.let { taskPayload["blockId"] = it.take(128) }
                db.collection("users").document(uid)
                    .collection("agentTasks").document(taskId)
                    .set(taskPayload)
                    .await()
            }
            _lastCloudSyncStatus.value = "Enqueued cloud task $taskId"
            Result.success(taskId)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val wrapped = handleFirestoreError(e, OperationType.CREATE, targetPath)
            _lastCloudSyncStatus.value = "Task enqueue failed: ${(e as? FirebaseFirestoreException)?.code?.name ?: e.message}"
            Result.failure(wrapped)
        }
    }

    suspend fun updateTaskStatusFromAck(
        context: Context,
        ack: MeshResultAck,
        workspaceIdOverride: String? = null
    ) = withContext(Dispatchers.IO) {
        val taskId = ack.taskId.trim()
        if (taskId.isBlank()) return@withContext
        val uid = runCatching { Firebase.auth.currentUser?.uid }.getOrNull()?.trim().orEmpty()
        if (uid.isEmpty()) return@withContext
        val appCtx = context.applicationContext
        val workspaceId = (workspaceIdOverride ?: MeshPreferencesStore.getActiveWorkspaceId(appCtx)).trim()
        val mappedStatus = when (ack.status.trim().uppercase()) {
            "STAGED", "STAGE_OK" -> MeshTaskStatus.STAGED.name
            "APPLIED", "OK", "SUCCESS", "ACK" -> MeshTaskStatus.APPLIED.name
            "REJECTED", "DECLINED" -> MeshTaskStatus.REJECTED.name
            "FAILED", "ERROR" -> MeshTaskStatus.FAILED.name
            else -> MeshTaskStatus.STAGED.name
        }
        val db = firestore(appCtx)
        val docRef = if (workspaceId.isNotBlank()) {
            db.collection("sharedWorkspaces").document(workspaceId).collection("agentTasks").document(taskId)
        } else {
            db.collection("users").document(uid).collection("agentTasks").document(taskId)
        }
        val path = docRef.path
        try {
            val snap = docRef.get().await()
            if (!snap.exists()) return@withContext
            val existingStatus = snap.getString("status").orEmpty()
            if (existingStatus in setOf("APPLIED", "FAILED", "REJECTED")) return@withContext
            val updateMap = linkedMapOf<String, Any>(
                "status" to mappedStatus,
                "resultMessage" to "ACK ${ack.status} via MESH_RESULT".take(500),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            ack.documentId.trim().takeIf { it.isNotBlank() }?.let { updateMap["documentId"] = it.take(128) }
            ack.blockId.trim().takeIf { it.isNotBlank() }?.let { updateMap["blockId"] = it.take(128) }
            docRef.update(updateMap).await()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
        }
    }

    private fun parsePresenceSnapshot(doc: DocumentSnapshot): MeshPresenceSummary? {
        val hw = doc.getString("hardwareKey")?.trim().orEmpty()
        val uid = doc.getString("userId")?.trim().orEmpty()
        if (hw.isEmpty() || uid.isEmpty()) return null
        return MeshPresenceSummary(
            userId = uid,
            hardwareKey = hw,
            packageName = doc.getString("packageName").orEmpty(),
            nodeRole = doc.getString("nodeRole").orEmpty(),
            deviceLabel = doc.getString("deviceLabel").orEmpty(),
            isOnline = doc.getBoolean("isOnline") == true,
            activeWorkspaceId = doc.getString("activeWorkspaceId").orEmpty(),
            lastCommandPrefix = doc.getString("lastCommandPrefix"),
            lastHeartbeatMs = (doc.get("lastHeartbeatMs") as? Number)?.toLong() ?: 0L
        )
    }

    private fun parseTaskSnapshot(doc: DocumentSnapshot): MeshAgentTaskSummary? {
        val taskId = doc.getString("taskId")?.trim().orEmpty()
        val uid = doc.getString("userId")?.trim().orEmpty()
        if (taskId.isEmpty() || uid.isEmpty()) return null
        return MeshAgentTaskSummary(
            taskId = taskId,
            userId = uid,
            workspaceId = doc.getString("workspaceId").orEmpty(),
            sourcePackage = doc.getString("sourcePackage").orEmpty(),
            sourceNodeRole = doc.getString("sourceNodeRole").orEmpty(),
            targetPackage = doc.getString("targetPackage").orEmpty(),
            hardwareKey = doc.getString("hardwareKey").orEmpty(),
            commandType = doc.getString("commandType").orEmpty(),
            status = doc.getString("status").orEmpty(),
            title = doc.getString("title").orEmpty(),
            documentId = doc.getString("documentId"),
            blockId = doc.getString("blockId"),
            correlationId = doc.getString("correlationId").orEmpty(),
            resultMessage = doc.getString("resultMessage"),
            createdAtMs = (doc.get("createdAtMs") as? Number)?.toLong() ?: 0L
        )
    }
}
