package com.example.mesh

import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import com.example.BuildConfig
import com.example.profile.HardwareTargetKey
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.nio.charset.StandardCharsets

enum class PeerSignatureTrust {
    NOT_INSTALLED,
    SIGNATURE_MATCH,
    SIGNATURE_MISMATCH,
    UNKNOWN
}

data class MeshPeerInstallStatus(
    val obsidianQuillInstalled: Boolean = false,
    val tellinorInstalled: Boolean = false,
    val meshPermissionDeclared: Boolean = false,
    val obsidianQuillSignatureTrust: PeerSignatureTrust = PeerSignatureTrust.NOT_INSTALLED,
    val tellinorSignatureTrust: PeerSignatureTrust = PeerSignatureTrust.NOT_INSTALLED
)

data class MeshDispatchOutcome(
    val record: MeshDispatchRecord,
    val deliveredLocalBroadcasts: Int,
    val cloudTaskId: String?,
    val confirmationMessage: String
)

/**
 * Coordinates signature-protected IPC dispatch (`com.aistudio.obsidianquill.action.MESH_ENVELOPE`),
 * >64 KB scoped FileProvider spillover into `filesDir/mesh_handoff/`, foreground jump-to-block
 * deep links (`obsidianquill://mesh`), incoming `MESH_RESULT` ACKs, and Firestore cloud fallback.
 */
object MeshCommandDispatcher {
    private const val TAG = "MeshCommandDispatcher"
    private const val MAX_HISTORY_ENTRIES = 25
    private const val MAX_SPILL_FILES = 20

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _dispatchHistory = MutableStateFlow<List<MeshDispatchRecord>>(emptyList())
    val dispatchHistory: StateFlow<List<MeshDispatchRecord>> = _dispatchHistory.asStateFlow()

    private val _lastAck = MutableStateFlow<MeshResultAck?>(null)
    val lastAck: StateFlow<MeshResultAck?> = _lastAck.asStateFlow()

    private val _totalDispatchedCount = MutableStateFlow(0)
    val totalDispatchedCount: StateFlow<Int> = _totalDispatchedCount.asStateFlow()

    private val _totalAckCount = MutableStateFlow(0)
    val totalAckCount: StateFlow<Int> = _totalAckCount.asStateFlow()

    private val _uriSpilloverCount = MutableStateFlow(0)
    val uriSpilloverCount: StateFlow<Int> = _uriSpilloverCount.asStateFlow()

    private val _lastIncomingDeepLinkEnvelope = MutableStateFlow<MeshEnvelope?>(null)
    val lastIncomingDeepLinkEnvelope: StateFlow<MeshEnvelope?> = _lastIncomingDeepLinkEnvelope.asStateFlow()

    private val _statusMessage = MutableStateFlow("CAPTURE_NODE mesh ready")
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    private val _peerStatus = MutableStateFlow(MeshPeerInstallStatus())
    val peerStatus: StateFlow<MeshPeerInstallStatus> = _peerStatus.asStateFlow()

    fun refreshPeerStatus(context: Context): MeshPeerInstallStatus {
        val pm = context.packageManager
        val quillInstalled = isPackageInstalled(pm, MeshContracts.PACKAGE_OBSIDIAN_QUILL)
        val tellinorInstalled = isPackageInstalled(pm, MeshContracts.PACKAGE_TELLINOR)
        val permGranted = context.checkSelfPermission(MeshContracts.PERMISSION_MESH_IPC) ==
            PackageManager.PERMISSION_GRANTED
        val status = MeshPeerInstallStatus(
            obsidianQuillInstalled = quillInstalled,
            tellinorInstalled = tellinorInstalled,
            meshPermissionDeclared = permGranted,
            obsidianQuillSignatureTrust = evaluatePeerSignature(pm, context.packageName, MeshContracts.PACKAGE_OBSIDIAN_QUILL, quillInstalled),
            tellinorSignatureTrust = evaluatePeerSignature(pm, context.packageName, MeshContracts.PACKAGE_TELLINOR, tellinorInstalled)
        )
        _peerStatus.value = status
        return status
    }

    private fun evaluatePeerSignature(
        pm: PackageManager,
        selfPackage: String,
        peerPackage: String,
        isInstalled: Boolean
    ): PeerSignatureTrust {
        if (!isInstalled) return PeerSignatureTrust.NOT_INSTALLED
        return runCatching {
            val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.checkSignatures(selfPackage, peerPackage)
            } else {
                @Suppress("DEPRECATION")
                pm.checkSignatures(selfPackage, peerPackage)
            }
            when (result) {
                PackageManager.SIGNATURE_MATCH -> PeerSignatureTrust.SIGNATURE_MATCH
                PackageManager.SIGNATURE_UNKNOWN_PACKAGE -> PeerSignatureTrust.NOT_INSTALLED
                PackageManager.SIGNATURE_NO_MATCH,
                PackageManager.SIGNATURE_NEITHER_SIGNED,
                PackageManager.SIGNATURE_FIRST_NOT_SIGNED,
                PackageManager.SIGNATURE_SECOND_NOT_SIGNED -> PeerSignatureTrust.SIGNATURE_MISMATCH
                else -> PeerSignatureTrust.UNKNOWN
            }
        }.getOrElse { PeerSignatureTrust.UNKNOWN }
    }

    private fun isPackageInstalled(pm: PackageManager, packageName: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, 0)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun tryParseVoiceCommand(rawTranscript: String?): MeshCommandMatch? {
        return MeshVoiceCommandParser.parse(rawTranscript)
    }

    fun dispatchMatchedVoiceCommand(
        context: Context,
        match: MeshCommandMatch,
        activeChatId: Long? = null,
        documentId: String? = null,
        blockId: String? = null
    ): MeshDispatchOutcome {
        val appCtx = context.applicationContext
        val workspaceId = MeshPreferencesStore.getActiveWorkspaceId(appCtx)
        val hw = HardwareTargetKey.detectFromBuild(
            smallestScreenWidthDp = appCtx.resources.configuration.smallestScreenWidthDp
        )
        val extraPayload = buildJsonObject {
            put("rawTranscript", match.rawTranscript)
            put("matchedPrefix", match.matchedPrefix)
            if (activeChatId != null && activeChatId > 0L) put("chatId", activeChatId)
        }.toString()

        val envelope = MeshEnvelope(
            commandType = match.commandType,
            sourcePackage = BuildConfig.APPLICATION_ID,
            sourceNodeRole = MeshNodeRole.CAPTURE_NODE,
            targetPackage = match.targetPackages.firstOrNull() ?: MeshContracts.PACKAGE_OBSIDIAN_QUILL,
            hardwareKey = hw.name,
            workspaceId = workspaceId,
            title = match.title,
            body = match.body,
            commandPrefix = match.matchedPrefix,
            documentId = documentId,
            blockId = blockId,
            chatId = activeChatId,
            payloadJson = extraPayload
        )
        return dispatchEnvelope(
            context = appCtx,
            envelope = envelope,
            targetPackages = match.targetPackages
        )
    }

    fun dispatchEnvelope(
        context: Context,
        envelope: MeshEnvelope,
        targetPackages: List<String> = listOf(envelope.targetPackage)
    ): MeshDispatchOutcome {
        val appCtx = context.applicationContext
        val status = refreshPeerStatus(appCtx)
        val resolvedTargets = targetPackages.ifEmpty { listOf(MeshContracts.PACKAGE_OBSIDIAN_QUILL) }.distinct()
        val jsonPayload = envelope.toJsonString()
        val payloadBytes = jsonPayload.toByteArray(StandardCharsets.UTF_8).size
        val useUriSpillover = payloadBytes >= MeshContracts.INLINE_ENVELOPE_MAX_BYTES

        var spilloverUri: Uri? = null
        val transportMode: String
        if (useUriSpillover) {
            spilloverUri = writeSpilloverEnvelopeUri(appCtx, envelope.envelopeId, jsonPayload, resolvedTargets)
            if (spilloverUri != null) {
                transportMode = "FILEPROVIDER_URI"
                _uriSpilloverCount.value += 1
            } else {
                transportMode = "INLINE_FALLBACK"
            }
        } else {
            transportMode = "INLINE_JSON"
        }

        var localBroadcastCount = 0
        for (pkg in resolvedTargets) {
            val broadcastIntent = Intent(MeshContracts.ACTION_MESH_ENVELOPE).apply {
                setPackage(pkg)
                if (spilloverUri != null && transportMode == "FILEPROVIDER_URI") {
                    putExtra(MeshContracts.EXTRA_ENVELOPE_URI, spilloverUri)
                    clipData = ClipData(
                        ClipDescription("MeshEnvelope", arrayOf(MeshContracts.MIME_MESH_BLOCK_JSON)),
                        ClipData.Item(spilloverUri)
                    )
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } else {
                    putExtra(MeshContracts.EXTRA_MESH_ENVELOPE_JSON, jsonPayload)
                }
            }
            try {
                appCtx.sendBroadcast(broadcastIntent, MeshContracts.PERMISSION_MESH_IPC)
                localBroadcastCount++
            } catch (t: Throwable) {
                Log.w(TAG, "Failed MESH_ENVELOPE broadcast to $pkg: ${t.message}")
            }
        }

        val anyPeerInstalled = resolvedTargets.any { pkg ->
            (pkg == MeshContracts.PACKAGE_OBSIDIAN_QUILL && status.obsidianQuillInstalled) ||
                (pkg == MeshContracts.PACKAGE_TELLINOR && status.tellinorInstalled)
        }
        val shouldEnqueueCloud = MeshPreferencesStore.isCloudFallbackEnabled(appCtx) || !anyPeerInstalled
        val isSignedIn = runCatching { Firebase.auth.currentUser != null }.getOrDefault(false)

        val initialCloudState = if (shouldEnqueueCloud && isSignedIn) {
            CloudEnqueueState.PENDING
        } else {
            CloudEnqueueState.NONE
        }

        val record = MeshDispatchRecord(
            envelopeId = envelope.envelopeId,
            correlationId = envelope.correlationId,
            commandType = envelope.commandType,
            commandPrefix = envelope.commandPrefix.ifBlank { envelope.commandType.name },
            title = envelope.title.ifBlank { envelope.commandType.name },
            targetPackages = resolvedTargets,
            transportMode = transportMode,
            payloadBytes = payloadBytes,
            enqueuedToCloud = false,
            workspaceId = envelope.workspaceId.trim(),
            cloudEnqueueState = initialCloudState,
            cloudTaskId = null
        )
        prependDispatchRecord(record)
        _totalDispatchedCount.value += 1

        val confirmation = buildString {
            append(envelope.commandPrefix.ifBlank { envelope.commandType.name })
            append(" dispatched (")
            append(if (transportMode == "FILEPROVIDER_URI") "URI spillover ${payloadBytes / 1024}KB" else "${payloadBytes}B inline")
            append(")")
        }
        _statusMessage.value = confirmation

        if (isSignedIn) {
            scope.launch {
                MeshCloudSyncRepository.publishCaptureNodePresence(
                    context = appCtx,
                    isOnline = true,
                    lastCommandPrefix = envelope.commandPrefix.takeIf { it.isNotBlank() }
                )
                if (shouldEnqueueCloud) {
                    val enqueueResult = MeshCloudSyncRepository.enqueueAgentTask(appCtx, envelope)
                    val taskId = enqueueResult.getOrNull()
                    if (taskId != null) {
                        updateDispatchCloudResult(
                            envelopeId = envelope.envelopeId,
                            taskId = taskId,
                            cloudState = CloudEnqueueState.ENQUEUED
                        )
                    } else {
                        updateDispatchCloudResult(
                            envelopeId = envelope.envelopeId,
                            taskId = null,
                            cloudState = CloudEnqueueState.FAILED
                        )
                    }
                }
            }
        }

        return MeshDispatchOutcome(
            record = record,
            deliveredLocalBroadcasts = localBroadcastCount,
            cloudTaskId = null,
            confirmationMessage = confirmation
        )
    }

    fun launchObsidianQuillDeepLink(
        context: Context,
        envelope: MeshEnvelope
    ): Boolean {
        val appCtx = context.applicationContext
        val jsonPayload = envelope.toJsonString()
        val payloadBytes = jsonPayload.toByteArray(StandardCharsets.UTF_8).size
        val spilloverUri = if (payloadBytes >= MeshContracts.INLINE_ENVELOPE_MAX_BYTES) {
            writeSpilloverEnvelopeUri(appCtx, envelope.envelopeId, jsonPayload, listOf(MeshContracts.PACKAGE_OBSIDIAN_QUILL))
        } else {
            null
        }
        if (spilloverUri != null) {
            _uriSpilloverCount.value += 1
        }

        val deepLinkUri = Uri.Builder()
            .scheme(MeshContracts.SCHEME_OBSIDIAN_QUILL)
            .authority(MeshContracts.HOST_MESH)
            .apply {
                envelope.documentId?.takeIf { it.isNotBlank() }?.let { appendQueryParameter("documentId", it) }
                envelope.blockId?.takeIf { it.isNotBlank() }?.let { appendQueryParameter("blockId", it) }
                appendQueryParameter("envelopeId", envelope.envelopeId)
            }
            .build()

        val viewIntent = Intent(Intent.ACTION_VIEW, deepLinkUri).apply {
            setPackage(MeshContracts.PACKAGE_OBSIDIAN_QUILL)
            if (spilloverUri != null) {
                putExtra(MeshContracts.EXTRA_ENVELOPE_URI, spilloverUri)
                clipData = ClipData(
                    ClipDescription("MeshEnvelope", arrayOf(MeshContracts.MIME_MESH_BLOCK_JSON)),
                    ClipData.Item(spilloverUri)
                )
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } else {
                putExtra(MeshContracts.EXTRA_MESH_ENVELOPE_JSON, jsonPayload)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        return try {
            val status = refreshPeerStatus(appCtx)
            val resolved = appCtx.packageManager.resolveActivity(viewIntent, 0)
            if (status.obsidianQuillSignatureTrust == PeerSignatureTrust.SIGNATURE_MISMATCH) {
                _statusMessage.value = "Obsidian Quill signature mismatch; routed via broadcast + cloud"
                dispatchEnvelope(appCtx, envelope)
                false
            } else if (resolved != null) {
                appCtx.startActivity(viewIntent)
                _statusMessage.value = "Opened obsidianquill://mesh deep link"
                true
            } else {
                _statusMessage.value = "Obsidian Quill not installed; queued via broadcast + cloud"
                dispatchEnvelope(appCtx, envelope)
                false
            }
        } catch (t: Throwable) {
            _statusMessage.value = "Deep link failed: ${t.message}"
            false
        }
    }

    fun handleIncomingMeshDeepLinkIntent(context: Context, intent: Intent?): MeshEnvelope? {
        if (intent == null) return null
        val data = intent.data ?: return null
        if (!MeshContracts.isSupportedMeshDeepLinkScheme(data.scheme) ||
            !data.host.equals(MeshContracts.HOST_MESH, ignoreCase = true)
        ) {
            return null
        }
        val incomingScheme = data.scheme?.lowercase() ?: MeshContracts.SCHEME_GEMI_WAKE
        val inlineJson = intent.getStringExtra(MeshContracts.EXTRA_MESH_ENVELOPE_JSON)
        val uriExtra: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(MeshContracts.EXTRA_ENVELOPE_URI, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(MeshContracts.EXTRA_ENVELOPE_URI)
        }

        val resolvedJson = if (!inlineJson.isNullOrBlank()) {
            inlineJson
        } else if (uriExtra != null) {
            runCatching {
                context.contentResolver.openInputStream(uriExtra)?.bufferedReader(StandardCharsets.UTF_8)?.use {
                    it.readText()
                }
            }.getOrNull()
        } else {
            null
        }

        val docQuery = data.getQueryParameter("documentId")
        val blockQuery = data.getQueryParameter("blockId")
        val envIdQuery = data.getQueryParameter("envelopeId")
        val wsQuery = data.getQueryParameter("workspaceId")?.trim().orEmpty()

        val parsed = MeshEnvelope.fromJsonString(resolvedJson) ?: MeshEnvelope(
            envelopeId = envIdQuery?.takeIf { it.isNotBlank() } ?: "env_deeplink",
            commandType = MeshCommandType.CONTEXT_HANDOFF,
            sourceNodeRole = MeshNodeRole.EDITOR_NODE,
            workspaceId = wsQuery,
            title = if (wsQuery.isNotBlank()) "Workspace Invite: $wsQuery" else "Jump to block ${blockQuery ?: "mesh"}",
            body = "$incomingScheme://mesh handoff",
            documentId = docQuery,
            blockId = blockQuery
        )

        _lastIncomingDeepLinkEnvelope.value = parsed
        _statusMessage.value = "Received $incomingScheme://mesh (${parsed.documentId ?: parsed.workspaceId.ifBlank { parsed.envelopeId }})"
        return parsed
    }

    fun onMeshResultReceived(context: Context, ack: MeshResultAck) {
        val appCtx = context.applicationContext
        _lastAck.value = ack
        _totalAckCount.value += 1
        _statusMessage.value = buildString {
            append("ACK ").append(ack.status)
            if (ack.taskId.isNotBlank()) append(" • ").append(ack.taskId)
            if (ack.blockId.isNotBlank()) append(" @block ").append(ack.blockId)
        }

        val current = _dispatchHistory.value.toMutableList()
        val matchIdx = current.indexOfFirst { rec ->
            (ack.correlationId.isNotBlank() && rec.correlationId == ack.correlationId) ||
                (ack.taskId.isNotBlank() && (
                    rec.cloudTaskId == ack.taskId ||
                        rec.envelopeId == ack.taskId ||
                        rec.correlationId == ack.taskId
                    ))
        }
        val matchedWorkspaceId = if (matchIdx >= 0) {
            current[matchIdx] = current[matchIdx].copy(ackResult = ack)
            _dispatchHistory.value = current
            ack.workspaceId.takeIf { it.isNotBlank() }
                ?: current[matchIdx].workspaceId.takeIf { it.isNotBlank() }
        } else {
            ack.workspaceId.takeIf { it.isNotBlank() }
        }

        scope.launch {
            MeshCloudSyncRepository.updateTaskStatusFromAck(
                context = appCtx,
                ack = ack,
                workspaceIdOverride = matchedWorkspaceId
            )
        }
    }

    private fun prependDispatchRecord(record: MeshDispatchRecord) {
        val updated = (listOf(record) + _dispatchHistory.value).take(MAX_HISTORY_ENTRIES)
        _dispatchHistory.value = updated
    }

    private fun updateDispatchCloudResult(
        envelopeId: String,
        taskId: String?,
        cloudState: CloudEnqueueState
    ) {
        _dispatchHistory.value = _dispatchHistory.value.map { item ->
            if (item.envelopeId == envelopeId) {
                item.copy(
                    cloudTaskId = taskId ?: item.cloudTaskId,
                    enqueuedToCloud = cloudState == CloudEnqueueState.ENQUEUED,
                    cloudEnqueueState = cloudState
                )
            } else {
                item
            }
        }
    }

    private fun writeSpilloverEnvelopeUri(
        context: Context,
        envelopeId: String,
        jsonPayload: String,
        targetPackages: List<String>
    ): Uri? {
        return try {
            val dir = File(context.filesDir, MeshContracts.MESH_HANDOFF_DIR).apply {
                if (!exists()) mkdirs()
            }
            val safeId = envelopeId.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val tempFile = File(dir, "$safeId.tmp")
            val targetFile = File(dir, "$safeId.json")
            tempFile.writeText(jsonPayload, StandardCharsets.UTF_8)
            if (!tempFile.renameTo(targetFile)) {
                targetFile.writeText(jsonPayload, StandardCharsets.UTF_8)
                tempFile.delete()
            }

            // Keep handoff staging directory bounded
            dir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".json") }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(MAX_SPILL_FILES)
                ?.forEach { runCatching { it.delete() } }

            val authority = "${context.packageName}.fileprovider"
            val contentUri = FileProvider.getUriForFile(context, authority, targetFile)
            for (pkg in targetPackages) {
                runCatching {
                    context.grantUriPermission(pkg, contentUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            contentUri
        } catch (t: Throwable) {
            Log.e(TAG, "Failed writing mesh_handoff spillover URI: ${t.message}", t)
            null
        }
    }
}
