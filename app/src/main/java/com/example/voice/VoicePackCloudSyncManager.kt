package com.example.voice

import android.content.Context
import android.os.Build
import android.util.Log
import com.example.R
import com.example.data.firebase.OperationType
import com.example.data.firebase.handleFirestoreError
import com.example.util.AppSettingsManager
import com.example.util.BridgeAndSyncTelemetryTracker
import com.example.util.PacketFlowDirection
import com.example.util.PacketVerificationState
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import java.io.File
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

data class VoicePackSyncMetadata(
    val userId: String = "",
    val downloadedPackIds: List<String> = emptyList(),
    val activeVoicePersona: String = "",
    val regionalLanguageTag: String = "en-US",
    val originatingDeviceLabel: String = "Android Device",
    val updatedAtMs: Long = 0L
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("userId", userId)
        put("downloadedPackIds", JSONArray(downloadedPackIds))
        put("activeVoicePersona", activeVoicePersona)
        put("regionalLanguageTag", regionalLanguageTag)
        put("originatingDeviceLabel", originatingDeviceLabel)
        put("updatedAtMs", updatedAtMs)
    }

    companion object {
        fun fromJson(json: JSONObject): VoicePackSyncMetadata {
            val arr = json.optJSONArray("downloadedPackIds")
            val packs = buildList {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val id = arr.optString(i).trim()
                        if (id.isNotEmpty()) add(id)
                    }
                }
            }
            return VoicePackSyncMetadata(
                userId = json.optString("userId", ""),
                downloadedPackIds = packs.distinct(),
                activeVoicePersona = json.optString("activeVoicePersona", ""),
                regionalLanguageTag = json.optString("regionalLanguageTag", "en-US").ifBlank { "en-US" },
                originatingDeviceLabel = json.optString("originatingDeviceLabel", "Android Device"),
                updatedAtMs = json.optLong("updatedAtMs", 0L).coerceAtLeast(0L)
            )
        }
    }
}

data class VoicePackSyncUiState(
    val isListening: Boolean = false,
    val isSignedIn: Boolean = false,
    val syncProfileId: String? = null,
    val activeVoicePersona: String = "",
    val regionalLanguageTag: String = "en-US",
    val originatingDeviceLabel: String = "",
    val localUpdatedAtMs: Long = 0L,
    val remoteUpdatedAtMs: Long = 0L,
    val remoteDownloadedPackIds: Set<String> = emptySet(),
    val syncAvailablePackIds: Set<String> = emptySet(),
    val autoSwitchedToRemotePersona: Boolean = false,
    val lastSyncStatus: String = "Waiting for Google Sign-In",
    val lastError: String? = null
) {
    val hasSyncAvailable: Boolean get() = syncAvailablePackIds.isNotEmpty()
}

/**
 * Native Firestore multi-device cloud-sync manager for `OfflineVoicePacks`.
 *
 * Persists lightweight metadata locally in `SharedPreferences` JSON (zero Room schema changes)
 * and syncs `users/{syncProfileId}/voice_packs/sync_state` via `SetOptions.merge()` and a
 * lifecycle-aware `addSnapshotListener` on the named Firestore database
 * (`R.string.firestore_database_id`).
 */
object VoicePackCloudSyncManager {

    private const val TAG = "VoicePackCloudSync"
    private const val PREFS_NAME = "voice_pack_cloud_sync_prefs"
    private const val KEY_SYNC_STATE_JSON = "sync_state_json"
    private const val COLLECTION_USERS = "users"
    private const val COLLECTION_VOICE_PACKS = "voice_packs"
    private const val DOC_SYNC_STATE = "sync_state"
    private const val MAX_PACK_IDS = 50

    private val lock = Any()
    private var listenerRegistration: ListenerRegistration? = null
    private var activeProfileId: String? = null
    private var activeFirestore: FirebaseFirestore? = null

    private val _syncUiState = MutableStateFlow(VoicePackSyncUiState())
    val syncUiState: StateFlow<VoicePackSyncUiState> = _syncUiState.asStateFlow()

    fun resolveDeviceLabel(
        manufacturer: String = Build.MANUFACTURER.orEmpty(),
        model: String = Build.MODEL.orEmpty()
    ): String {
        val mfg = manufacturer.trim()
        val mdl = model.trim()
        val combined = "$mfg $mdl".lowercase(Locale.US)
        return when {
            combined.contains("sm-n981") || combined.contains("note20") || combined.contains("note 20") ->
                "Galaxy Note 20 5G"
            combined.contains("lenovo") || combined.contains("ideatab") || combined.contains("bailey") ||
                combined.contains("tb336") || combined.contains("tb-") ->
                "Lenovo IdeaTab Gen 2"
            mdl.isNotBlank() -> mdl.take(80)
            mfg.isNotBlank() -> mfg.take(80)
            else -> "Android Device"
        }
    }

    fun buildSyncDocumentPath(syncProfileId: String): String =
        "$COLLECTION_USERS/$syncProfileId/$COLLECTION_VOICE_PACKS/$DOC_SYNC_STATE"

    private fun resolveFirestore(
        context: Context,
        firestoreOverride: FirebaseFirestore? = null
    ): FirebaseFirestore? {
        if (firestoreOverride != null) return firestoreOverride
        return runCatching {
            val dbId = context.applicationContext.getString(R.string.firestore_database_id)
            FirebaseFirestore.getInstance(dbId)
        }.onFailure { err ->
            Log.w(TAG, "Named Firestore database unavailable: ${err.message}")
        }.getOrNull()
    }

    fun loadLocalMetadata(context: Context): VoicePackSyncMetadata {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_SYNC_STATE_JSON, null)
        if (!raw.isNullOrBlank()) {
            runCatching {
                return VoicePackSyncMetadata.fromJson(JSONObject(raw))
            }
        }
        return VoicePackSyncMetadata(
            downloadedPackIds = AppSettingsManager.getDownloadedTtsVoicePacks(context).toList(),
            activeVoicePersona = AppSettingsManager.getSelectedTtsVoiceName(context),
            regionalLanguageTag = resolveLanguageTagForVoice(
                AppSettingsManager.getSelectedTtsVoiceName(context)
            ),
            originatingDeviceLabel = resolveDeviceLabel(),
            updatedAtMs = 0L
        )
    }

    private fun saveLocalMetadata(context: Context, metadata: VoicePackSyncMetadata) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SYNC_STATE_JSON, metadata.toJson().toString())
            .apply()
    }

    fun resolveLanguageTagForVoice(voiceId: String): String {
        val trimmed = voiceId.trim()
        if (trimmed.isBlank()) return "en-US"
        val packMatch = TextToSpeechManager.RECOMMENDED_CLOUD_NEURAL_VOICE_PACKS.firstOrNull {
            it.voiceId.equals(trimmed, ignoreCase = true)
        }
        if (packMatch != null) return packMatch.localeLabel
        val catalogMatch = TextToSpeechManager.sharedCatalogState.value.voices.firstOrNull {
            it.name.equals(trimmed, ignoreCase = true)
        }
        if (catalogMatch != null && catalogMatch.localeTag.isNotBlank()) {
            return catalogMatch.localeTag
        }
        return "en-US"
    }

    /**
     * Automatically binds or tears down the Firestore snapshot listener when auth state changes.
     */
    fun onAuthStateChanged(
        context: Context,
        syncProfileId: String?,
        firestoreOverride: FirebaseFirestore? = null
    ) {
        val cleanUid = syncProfileId?.trim().orEmpty()
        if (cleanUid.isEmpty()) {
            stopListening()
            _syncUiState.update {
                it.copy(
                    isListening = false,
                    isSignedIn = false,
                    syncProfileId = null,
                    lastSyncStatus = "Sign in with Google to sync offline voice packs",
                    lastError = null
                )
            }
            return
        }
        startListening(context, cleanUid, firestoreOverride)
    }

    fun startListening(
        context: Context,
        syncProfileId: String,
        firestoreOverride: FirebaseFirestore? = null
    ) {
        val cleanUid = syncProfileId.trim()
        if (cleanUid.isEmpty()) {
            stopListening()
            return
        }
        val appContext = context.applicationContext
        val firestore = resolveFirestore(appContext, firestoreOverride)
        synchronized(lock) {
            if (activeProfileId == cleanUid && listenerRegistration != null && firestoreOverride == null) {
                return
            }
            listenerRegistration?.remove()
            listenerRegistration = null
            activeProfileId = cleanUid
            activeFirestore = firestore

            val local = loadLocalMetadata(appContext)
            refreshSyncAvailableState(appContext, local, remoteState = null, isListening = firestore != null, syncProfileId = cleanUid)

            if (firestore == null) {
                _syncUiState.update {
                    it.copy(
                        isListening = false,
                        isSignedIn = true,
                        syncProfileId = cleanUid,
                        lastSyncStatus = "Offline local voice cache active"
                    )
                }
                return
            }

            val docPath = buildSyncDocumentPath(cleanUid)
            val docRef = firestore.collection(COLLECTION_USERS)
                .document(cleanUid)
                .collection(COLLECTION_VOICE_PACKS)
                .document(DOC_SYNC_STATE)

            listenerRegistration = docRef.addSnapshotListener { snapshot, error ->
                if (error != null) {
                    val wrapped = handleFirestoreError(error, OperationType.GET, docPath)
                    _syncUiState.update {
                        it.copy(
                            lastSyncStatus = "Sync paused (cached offline state active)",
                            lastError = wrapped.message ?: error.localizedMessage
                        )
                    }
                    return@addSnapshotListener
                }
                if (snapshot == null || !snapshot.exists()) {
                    // Seed cloud state if local packs or persona are already configured
                    val currentLocal = loadLocalMetadata(appContext)
                    if (currentLocal.downloadedPackIds.isNotEmpty() || currentLocal.activeVoicePersona.isNotBlank()) {
                        pushLocalState(appContext, cleanUid, firestoreOverride = firestore)
                    } else {
                        _syncUiState.update {
                            it.copy(
                                isListening = true,
                                isSignedIn = true,
                                syncProfileId = cleanUid,
                                lastSyncStatus = "Cloud voice sync active (no remote packs yet)",
                                lastError = null
                            )
                        }
                    }
                    return@addSnapshotListener
                }

                val remote = parseSnapshot(snapshot)
                if (remote != null) {
                    applyRemoteSnapshot(appContext, remote)
                }
            }

            _syncUiState.update {
                it.copy(
                    isListening = true,
                    isSignedIn = true,
                    syncProfileId = cleanUid,
                    lastSyncStatus = "Cloud voice sync listening ($docPath)",
                    lastError = null
                )
            }
        }
    }

    fun stopListening() {
        synchronized(lock) {
            runCatching { listenerRegistration?.remove() }
            listenerRegistration = null
            activeProfileId = null
            activeFirestore = null
        }
        _syncUiState.update {
            it.copy(
                isListening = false,
                lastSyncStatus = if (it.isSignedIn) "Cloud voice sync paused" else "Waiting for Google Sign-In"
            )
        }
    }

    /**
     * Pushes lightweight local voice pack & active persona metadata to Firestore using
     * `SetOptions.merge()`. Never transmits binary voice files.
     */
    fun pushLocalState(
        context: Context,
        syncProfileIdOverride: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        firestoreOverride: FirebaseFirestore? = null
    ): VoicePackSyncMetadata {
        val appContext = context.applicationContext
        val uid = (syncProfileIdOverride ?: activeProfileId)?.trim().orEmpty()
        val downloaded = AppSettingsManager.getDownloadedTtsVoicePacks(appContext)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_PACK_IDS)
        val activePersona = AppSettingsManager.getSelectedTtsVoiceName(appContext).trim()
        val regionTag = resolveLanguageTagForVoice(activePersona).take(32)
        val deviceLabel = resolveDeviceLabel().take(80)

        val previousLocal = loadLocalMetadata(appContext)
        val monotonicTimestamp = maxOf(nowMs, previousLocal.updatedAtMs + 1L)
        val metadata = VoicePackSyncMetadata(
            userId = uid,
            downloadedPackIds = downloaded,
            activeVoicePersona = activePersona,
            regionalLanguageTag = regionTag,
            originatingDeviceLabel = deviceLabel,
            updatedAtMs = monotonicTimestamp
        )
        saveLocalMetadata(appContext, metadata)
        refreshSyncAvailableState(
            context = appContext,
            localState = metadata,
            remoteState = null,
            isListening = listenerRegistration != null,
            syncProfileId = uid.ifBlank { null }
        )

        if (uid.isEmpty()) {
            return metadata
        }

        val firestore = resolveFirestore(appContext, firestoreOverride ?: activeFirestore) ?: return metadata
        val docPath = buildSyncDocumentPath(uid)
        val payload = hashMapOf<String, Any>(
            "userId" to uid,
            "downloadedPackIds" to downloaded,
            "activeVoicePersona" to activePersona.take(160),
            "regionalLanguageTag" to regionTag,
            "originatingDeviceLabel" to deviceLabel,
            "updatedAtMs" to monotonicTimestamp,
            "updatedAt" to FieldValue.serverTimestamp()
        )

        val startMs = System.currentTimeMillis()
        firestore.collection(COLLECTION_USERS)
            .document(uid)
            .collection(COLLECTION_VOICE_PACKS)
            .document(DOC_SYNC_STATE)
            .set(payload, SetOptions.merge())
            .addOnSuccessListener {
                val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                BridgeAndSyncTelemetryTracker.recordFirestoreSyncOp(
                    latencyMs = elapsed,
                    operation = "VOICE_PACK_SYNC_MERGE",
                    success = true,
                    queuedOffline = false,
                    docPath = docPath,
                    context = appContext,
                    summary = "Synced ${downloaded.size} voice packs from $deviceLabel"
                )
                BridgeAndSyncTelemetryTracker.recordPacketVerification(
                    packetType = "VOICE_PACK_METADATA_SYNC",
                    sizeBytes = payload.toString().length,
                    direction = PacketFlowDirection.BRIDGE_TO_FIRESTORE,
                    verificationState = PacketVerificationState.VERIFIED,
                    summary = "Synced ${downloaded.size} voice packs from $deviceLabel",
                    payloadHashInput = "$uid|$monotonicTimestamp"
                )
                _syncUiState.update {
                    it.copy(
                        lastSyncStatus = "Synced from $deviceLabel (${downloaded.size} packs)",
                        lastError = null
                    )
                }
            }
            .addOnFailureListener { error ->
                val wrapped = handleFirestoreError(error, OperationType.WRITE, docPath)
                BridgeAndSyncTelemetryTracker.recordFirestoreSyncOp(
                    latencyMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
                    operation = "VOICE_PACK_SYNC_MERGE",
                    success = false,
                    queuedOffline = true,
                    docPath = docPath,
                    context = appContext,
                    summary = "Offline voice pack metadata cached",
                    errorMessage = wrapped.message ?: error.localizedMessage
                )
                _syncUiState.update {
                    it.copy(
                        lastSyncStatus = "Offline cached — will reconcile on reconnect",
                        lastError = wrapped.message ?: error.localizedMessage
                    )
                }
            }

        return metadata
    }

    /**
     * Applies an incoming remote Firestore snapshot using last-write-wins (`updatedAtMs`).
     * Automatically switches the active persona if already present locally, or surfaces
     * `"Sync Available"` badges for any missing packs so the user can pull them on-demand.
     */
    fun applyRemoteSnapshot(
        context: Context,
        remote: VoicePackSyncMetadata
    ): VoicePackSyncUiState {
        val appContext = context.applicationContext
        val local = loadLocalMetadata(appContext)
        val isRemoteNewer = remote.updatedAtMs > local.updatedAtMs ||
            (local.updatedAtMs == 0L && remote.updatedAtMs > 0L)

        val hasLocalSettingsFile = com.example.util.LocalSettingsAndVoiceStore
            .resolveStorageFile(appContext)
            .exists()
        var autoSwitched = false
        if (!hasLocalSettingsFile && isRemoteNewer && remote.activeVoicePersona.isNotBlank()) {
            val currentPersona = AppSettingsManager.getSelectedTtsVoiceName(appContext)
            if (!currentPersona.equals(remote.activeVoicePersona, ignoreCase = true) &&
                isVoiceOrPackAvailableLocally(appContext, remote.activeVoicePersona)
            ) {
                runCatching {
                    TextToSpeechManager.selectVoiceOnActiveInstance(
                        context = appContext,
                        voiceName = remote.activeVoicePersona,
                        syncToCloud = false
                    )
                }.onFailure {
                    AppSettingsManager.setSelectedTtsVoiceName(appContext, remote.activeVoicePersona)
                }
                autoSwitched = true
            }
        }

        val updatedLocal = if (isRemoteNewer && !hasLocalSettingsFile) {
            val mergedLocal = local.copy(
                userId = remote.userId.ifBlank { local.userId },
                activeVoicePersona = if (autoSwitched) remote.activeVoicePersona else local.activeVoicePersona,
                regionalLanguageTag = if (autoSwitched) remote.regionalLanguageTag else local.regionalLanguageTag,
                updatedAtMs = remote.updatedAtMs
            )
            saveLocalMetadata(appContext, mergedLocal)
            mergedLocal
        } else {
            local
        }

        return refreshSyncAvailableState(
            context = appContext,
            localState = updatedLocal,
            remoteState = remote,
            isListening = listenerRegistration != null || _syncUiState.value.isListening,
            syncProfileId = remote.userId.ifBlank { activeProfileId },
            autoSwitched = autoSwitched
        )
    }

    private fun refreshSyncAvailableState(
        context: Context,
        localState: VoicePackSyncMetadata,
        remoteState: VoicePackSyncMetadata?,
        isListening: Boolean,
        syncProfileId: String?,
        autoSwitched: Boolean = false
    ): VoicePackSyncUiState {
        val remotePacks = remoteState?.downloadedPackIds?.toSet()
            ?: _syncUiState.value.remoteDownloadedPackIds
        val candidateRemotePacks = buildSet {
            addAll(remotePacks)
            val remotePersona = remoteState?.activeVoicePersona?.trim().orEmpty()
            if (remotePersona.isNotEmpty() &&
                TextToSpeechManager.RECOMMENDED_CLOUD_NEURAL_VOICE_PACKS.any {
                    it.voiceId.equals(remotePersona, ignoreCase = true)
                }
            ) {
                add(remotePersona)
            }
        }

        val syncAvailable = candidateRemotePacks.filter { packId ->
            !isVoiceOrPackAvailableLocally(context, packId)
        }.toSet()

        val statusText = when {
            autoSwitched && remoteState != null ->
                "Switched to ${remoteState.activeVoicePersona} from ${remoteState.originatingDeviceLabel}"
            syncAvailable.isNotEmpty() && remoteState != null ->
                "Sync Available (${syncAvailable.size} pack${if (syncAvailable.size == 1) "" else "s"} from ${remoteState.originatingDeviceLabel})"
            remoteState != null ->
                "In sync with ${remoteState.originatingDeviceLabel}"
            else -> _syncUiState.value.lastSyncStatus
        }

        val next = VoicePackSyncUiState(
            isListening = isListening,
            isSignedIn = !syncProfileId.isNullOrBlank(),
            syncProfileId = syncProfileId,
            activeVoicePersona = AppSettingsManager.getSelectedTtsVoiceName(context)
                .ifBlank { localState.activeVoicePersona },
            regionalLanguageTag = remoteState?.regionalLanguageTag ?: localState.regionalLanguageTag,
            originatingDeviceLabel = remoteState?.originatingDeviceLabel
                ?.takeIf { it.isNotBlank() } ?: localState.originatingDeviceLabel,
            localUpdatedAtMs = localState.updatedAtMs,
            remoteUpdatedAtMs = remoteState?.updatedAtMs ?: _syncUiState.value.remoteUpdatedAtMs,
            remoteDownloadedPackIds = candidateRemotePacks,
            syncAvailablePackIds = syncAvailable,
            autoSwitchedToRemotePersona = autoSwitched,
            lastSyncStatus = statusText,
            lastError = null
        )
        _syncUiState.value = next
        return next
    }

    fun isVoiceOrPackAvailableLocally(context: Context, voiceId: String): Boolean {
        val cleanId = voiceId.trim()
        if (cleanId.isEmpty()) return false
        val persistedPacks = AppSettingsManager.getDownloadedTtsVoicePacks(context)
        if (persistedPacks.any { it.equals(cleanId, ignoreCase = true) }) return true

        val manifestFile = File(
            File(File(context.filesDir, "tts_voice_packs"), cleanId.replace(Regex("[^a-zA-Z0-9._-]"), "_")),
            "voice_pack_manifest.json"
        )
        if (manifestFile.exists()) return true

        return TextToSpeechManager.sharedCatalogState.value.voices.any {
            it.isInstalled && it.name.equals(cleanId, ignoreCase = true)
        }
    }

    internal fun parseSnapshot(snapshot: DocumentSnapshot): VoicePackSyncMetadata? {
        if (!snapshot.exists()) return null
        val userId = snapshot.getString("userId").orEmpty()
        @Suppress("UNCHECKED_CAST")
        val rawPacks = (snapshot.get("downloadedPackIds") as? List<*>)
            ?.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
            ?: emptyList()
        val activePersona = snapshot.getString("activeVoicePersona").orEmpty()
        val regionTag = snapshot.getString("regionalLanguageTag").orEmpty().ifBlank { "en-US" }
        val deviceLabel = snapshot.getString("originatingDeviceLabel").orEmpty().ifBlank { "Remote Device" }
        val updatedAtMs = (snapshot.get("updatedAtMs") as? Number)?.toLong() ?: 0L
        return VoicePackSyncMetadata(
            userId = userId,
            downloadedPackIds = rawPacks.distinct(),
            activeVoicePersona = activePersona,
            regionalLanguageTag = regionTag,
            originatingDeviceLabel = deviceLabel,
            updatedAtMs = updatedAtMs.coerceAtLeast(0L)
        )
    }

    suspend fun pullMissingSyncedPacks(context: Context): Int {
        val appContext = context.applicationContext
        val missingIds = _syncUiState.value.syncAvailablePackIds
        if (missingIds.isEmpty()) return 0
        var downloadedCount = 0
        for (packId in missingIds) {
            val descriptor = TextToSpeechManager.RECOMMENDED_CLOUD_NEURAL_VOICE_PACKS.firstOrNull {
                it.voiceId.equals(packId, ignoreCase = true)
            } ?: continue
            val result = NeuralVoicePackManager.downloadAdditionalVoicePack(appContext, descriptor)
            if (result.phase == VoicePackInstallPhase.DOWNLOADED) {
                downloadedCount++
            }
        }
        return downloadedCount
    }

    fun resetForTesting(context: Context? = null) {
        stopListening()
        context?.applicationContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?.edit()?.clear()?.apply()
        _syncUiState.value = VoicePackSyncUiState()
    }
}
