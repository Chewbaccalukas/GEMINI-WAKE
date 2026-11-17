package com.example.voxbridge.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.db.AppDatabase
import com.example.nexus.data.TaskAndNoteEntity
import com.example.ui.auth.GoogleAuthManager
import com.example.voxbridge.bridge.VoxBridgeRelayBus
import com.example.voxbridge.bridge.VoxWebSocketBridgeService
import com.example.voxbridge.crypto.VoxCryptoVaultManager
import com.example.voxbridge.data.ProductivitySummary
import com.example.voxbridge.data.VoxChannelConfig
import com.example.voxbridge.data.VoxFirestoreAndWorkspaceRepo
import com.example.voxbridge.data.VoxSyncedChunkItem
import com.example.voxbridge.voice.VoxNeuralVoiceController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

enum class VoxStudioTab(val title: String) {
    VOICE_CHANNELS("Voice & Channels"),
    TASKS_PRODUCTIVITY("Tasks & Productivity"),
    WEBSOCKET_BRIDGE("WebSocket Bridge")
}

data class VoxStudioUiState(
    val selectedTab: VoxStudioTab = VoxStudioTab.VOICE_CHANNELS,
    val channels: List<VoxChannelConfig> = listOf(
        VoxChannelConfig(
            channelId = "chan_primary",
            title = "Primary Ops Voice",
            languageTag = "en-US",
            pitch = 1.0f,
            speechRate = 1.0f
        ),
        VoxChannelConfig(
            channelId = "chan_bilingual",
            title = "Bilingual Relay",
            languageTag = "es-ES",
            pitch = 1.05f,
            speechRate = 0.95f
        ),
        VoxChannelConfig(
            channelId = "chan_tablet_brief",
            title = "Tablet Briefing",
            languageTag = "en-GB",
            pitch = 0.95f,
            speechRate = 1.15f
        )
    ),
    val selectedChannelId: String = "chan_primary",
    val syncedChunks: List<VoxSyncedChunkItem> = emptyList(),
    val statusBanner: String? = null,
    val isSyncingWorkspace: Boolean = false,
    val dekFingerprintHex: String = ""
) {
    val activeChannel: VoxChannelConfig
        get() = channels.firstOrNull { it.channelId == selectedChannelId } ?: channels.first()
}

class VoxBridgeViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext: Context = application.applicationContext
    private val nexusDao = AppDatabase.getInstance(appContext).nexusWorkspaceDao()
    private val repo = VoxFirestoreAndWorkspaceRepo(appContext, nexusDao)

    private val _uiState = MutableStateFlow(VoxStudioUiState())
    val uiState: StateFlow<VoxStudioUiState> = _uiState.asStateFlow()

    val tasksFlow: StateFlow<List<TaskAndNoteEntity>> = nexusDao
        .observeItemsByType(TaskAndNoteEntity.TYPE_TASK)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val productivitySummary: StateFlow<ProductivitySummary> = tasksFlow
        .map { list -> VoxFirestoreAndWorkspaceRepo.computeProductivitySummary(list) }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            VoxFirestoreAndWorkspaceRepo.computeProductivitySummary(emptyList())
        )

    init {
        VoxCryptoVaultManager.ensureInitialized(appContext)
        _uiState.update {
            it.copy(dekFingerprintHex = VoxCryptoVaultManager.getDekFingerprintHex(appContext))
        }
        viewModelScope.launch {
            VoxBridgeRelayBus.incomingChannelFrames.collect { incoming ->
                val targetChannel = _uiState.value.channels.firstOrNull {
                    it.channelId == incoming.channelId
                } ?: _uiState.value.activeChannel
                if (incoming.speak) {
                    VoxNeuralVoiceController.speakChannelPreview(
                        context = appContext,
                        text = incoming.text,
                        languageTag = targetChannel.languageTag,
                        pitch = targetChannel.pitch,
                        speechRate = targetChannel.speechRate
                    )
                }
                val chunk = repo.syncChannelAndEncryptedChunk(targetChannel, incoming.text)
                _uiState.update { state ->
                    state.copy(
                        syncedChunks = listOf(chunk) + state.syncedChunks.take(24),
                        statusBanner = "Relayed WebSocket frame into ${targetChannel.title}"
                    )
                }
            }
        }
    }

    fun selectTab(tab: VoxStudioTab) {
        if (_uiState.value.selectedTab != tab) {
            VoxNeuralVoiceController.onScreenOrTabSwitched("Paused on VoxBridge tab switch")
            _uiState.update { it.copy(selectedTab = tab) }
        }
    }

    fun selectChannel(channelId: String) {
        _uiState.update { it.copy(selectedChannelId = channelId) }
        val active = _uiState.value.activeChannel
        VoxBridgeRelayBus.broadcastLocaleSync(
            channelId = active.channelId,
            languageTag = active.languageTag,
            pitch = active.pitch,
            rate = active.speechRate
        )
    }

    fun updateActiveChannelLocale(languageTag: String) {
        updateActiveChannel { it.copy(languageTag = languageTag, updatedAtMs = System.currentTimeMillis()) }
    }

    fun updateActiveChannelPitch(pitch: Float) {
        val clamped = VoxNeuralVoiceController.clampVoiceParam(pitch)
        updateActiveChannel { it.copy(pitch = clamped, updatedAtMs = System.currentTimeMillis()) }
    }

    fun updateActiveChannelRate(rate: Float) {
        val clamped = VoxNeuralVoiceController.clampVoiceParam(rate)
        updateActiveChannel { it.copy(speechRate = clamped, updatedAtMs = System.currentTimeMillis()) }
    }

    private fun updateActiveChannel(transform: (VoxChannelConfig) -> VoxChannelConfig) {
        val currentId = _uiState.value.selectedChannelId
        var updatedConfig: VoxChannelConfig? = null
        _uiState.update { state ->
            state.copy(
                channels = state.channels.map { chan ->
                    if (chan.channelId == currentId) transform(chan).also { updatedConfig = it } else chan
                }
            )
        }
        updatedConfig?.let { cfg ->
            VoxBridgeRelayBus.broadcastLocaleSync(
                channelId = cfg.channelId,
                languageTag = cfg.languageTag,
                pitch = cfg.pitch,
                rate = cfg.speechRate
            )
        }
    }

    fun previewChannelSpeech(sampleText: String) {
        val chan = _uiState.value.activeChannel
        val spoken = sampleText.trim().ifBlank {
            "VoxBridge neural channel ${chan.title} active at ${"%.2f".format(chan.speechRate)}x speed."
        }
        VoxNeuralVoiceController.speakChannelPreview(
            context = appContext,
            text = spoken,
            languageTag = chan.languageTag,
            pitch = chan.pitch,
            speechRate = chan.speechRate
        )
        VoxNeuralVoiceController.synthesizeToWavCacheFile(
            context = appContext,
            channelId = chan.channelId,
            text = spoken,
            languageTag = chan.languageTag,
            pitch = chan.pitch,
            speechRate = chan.speechRate
        )
    }

    fun encryptAndSyncChannelChunk(rawText: String) {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return
        val chan = _uiState.value.activeChannel
        viewModelScope.launch {
            val synced = repo.syncChannelAndEncryptedChunk(chan, trimmed)
            VoxBridgeRelayBus.broadcastChannelChunk(
                channelId = chan.channelId,
                languageTag = chan.languageTag,
                text = trimmed,
                encrypted = true
            )
            _uiState.update { state ->
                state.copy(
                    channels = state.channels.map {
                        if (it.channelId == chan.channelId) it.copy(chunkCount = it.chunkCount + 1) else it
                    },
                    syncedChunks = listOf(synced) + state.syncedChunks.take(24),
                    statusBanner = "Encrypted GZIP chunk (${synced.compressedByteCount}B / ${synced.rawByteCount}B) synced"
                )
            }
        }
    }

    fun sealPassphraseToCloudVault(passphrase: String) {
        if (passphrase.length < 6) {
            _uiState.update { it.copy(statusBanner = "Passphrase must be at least 6 characters.") }
            return
        }
        viewModelScope.launch {
            val bundle = VoxCryptoVaultManager.sealMasterDekWithPassphrase(appContext, passphrase)
            val uploaded = repo.uploadWrappedDekBundle(bundle)
            _uiState.update {
                it.copy(
                    dekFingerprintHex = VoxCryptoVaultManager.getDekFingerprintHex(appContext),
                    statusBanner = if (uploaded) {
                        "PBKDF2 (210k) wrapped DEK synced to Firestore vault"
                    } else {
                        "DEK sealed locally (sign in to sync wrapped DEK to cloud)"
                    }
                )
            }
        }
    }

    fun unsealPassphraseFromCloudVault(passphrase: String) {
        if (passphrase.length < 6) {
            _uiState.update { it.copy(statusBanner = "Enter your 6+ char sync passphrase.") }
            return
        }
        viewModelScope.launch {
            val bundle = repo.downloadWrappedDekBundle()
            if (bundle == null) {
                _uiState.update { it.copy(statusBanner = "No cloud wrapped DEK found for this account yet.") }
                return@launch
            }
            val ok = VoxCryptoVaultManager.unsealMasterDekWithPassphrase(appContext, passphrase, bundle)
            _uiState.update {
                it.copy(
                    dekFingerprintHex = VoxCryptoVaultManager.getDekFingerprintHex(appContext),
                    statusBanner = if (ok) {
                        "Multi-device DEK unsealed! Encrypted sessions & chunks unlocked."
                    } else {
                        "Passphrase mismatch — unable to unwrap cloud DEK."
                    }
                )
            }
        }
    }

    // =========================================================================
    // Tasks, Google Calendar & Encrypted Drive AppData Snapshot
    // =========================================================================

    fun addWorkspaceTask(title: String, details: String) {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            nexusDao.upsertTaskOrNote(
                TaskAndNoteEntity(
                    itemId = "vox_task_${UUID.randomUUID().toString().take(8)}",
                    itemType = TaskAndNoteEntity.TYPE_TASK,
                    title = cleanTitle,
                    plainContent = details.trim(),
                    isCompleted = false,
                    syncStatus = "PENDING",
                    createdAt = now,
                    updatedAt = now
                )
            )
        }
    }

    fun toggleTaskCompleted(task: TaskAndNoteEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            nexusDao.upsertTaskOrNote(
                task.copy(
                    isCompleted = !task.isCompleted,
                    syncStatus = "PENDING",
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    fun deleteTask(itemId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            nexusDao.deleteTaskOrNoteById(itemId)
        }
    }

    fun runTwoWayGoogleTasksSync() {
        val token = GoogleAuthManager.workspaceAccessToken.value
        if (token.isNullOrBlank()) {
            _uiState.update { it.copy(statusBanner = "Connect Workspace Scopes first to sync Google Tasks.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncingWorkspace = true) }
            val result = repo.syncGoogleTasksTwoWay(token)
            _uiState.update {
                it.copy(
                    isSyncingWorkspace = false,
                    statusBanner = result.fold(
                        onSuccess = { count -> "Google Tasks two-way sync complete ($count tasks reconciled)" },
                        onFailure = { err -> "Google Tasks sync error: ${err.localizedMessage}" }
                    )
                )
            }
        }
    }

    fun scheduleTaskOnGoogleCalendar(task: TaskAndNoteEntity) {
        val token = GoogleAuthManager.workspaceAccessToken.value
        if (token.isNullOrBlank()) {
            _uiState.update { it.copy(statusBanner = "Connect Workspace Scopes first to create Calendar events.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncingWorkspace = true) }
            val res = repo.createCalendarEventForTask(
                accessToken = token,
                summary = task.title,
                description = task.plainContent
            )
            _uiState.update {
                it.copy(
                    isSyncingWorkspace = false,
                    statusBanner = res.fold(
                        onSuccess = { "Created Google Calendar event for \"${task.title}\"" },
                        onFailure = { err -> "Calendar error: ${err.localizedMessage}" }
                    )
                )
            }
        }
    }

    fun backupTasksToDriveAppData() {
        val token = GoogleAuthManager.workspaceAccessToken.value
        if (token.isNullOrBlank()) {
            _uiState.update { it.copy(statusBanner = "Connect Workspace Scopes first for Drive appDataFolder backup.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncingWorkspace = true) }
            val res = repo.uploadEncryptedAppDataSnapshot(token)
            _uiState.update {
                it.copy(
                    isSyncingWorkspace = false,
                    statusBanner = res.fold(
                        onSuccess = { "Encrypted voxbridge_e2ee_backup.json saved to Drive appDataFolder" },
                        onFailure = { err -> "Drive backup error: ${err.localizedMessage}" }
                    )
                )
            }
        }
    }

    fun restoreTasksFromDriveAppData() {
        val token = GoogleAuthManager.workspaceAccessToken.value
        if (token.isNullOrBlank()) {
            _uiState.update { it.copy(statusBanner = "Connect Workspace Scopes first to restore Drive appDataFolder.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncingWorkspace = true) }
            val res = repo.restoreEncryptedAppDataSnapshot(token)
            _uiState.update {
                it.copy(
                    isSyncingWorkspace = false,
                    statusBanner = res.fold(
                        onSuccess = { count -> "Restored $count encrypted items from Drive appDataFolder" },
                        onFailure = { err -> "Drive restore error: ${err.localizedMessage}" }
                    )
                )
            }
        }
    }

    // =========================================================================
    // WebSocket Bridge Controls
    // =========================================================================

    fun toggleForegroundBridgeService(enable: Boolean) {
        if (enable) {
            VoxWebSocketBridgeService.startBridgeService(
                context = appContext,
                lanMode = VoxBridgeRelayBus.lanModeEnabled.value
            )
            _uiState.update { it.copy(statusBanner = "VoxWebSocketBridgeService started on port 8765") }
        } else {
            VoxWebSocketBridgeService.stopBridgeService(appContext)
            _uiState.update { it.copy(statusBanner = "VoxWebSocketBridgeService foreground relay stopped") }
        }
    }

    fun toggleLanMode(enable: Boolean) {
        VoxBridgeRelayBus.setLanMode(enable)
        if (VoxBridgeRelayBus.isForegroundServiceRunning.value) {
            VoxWebSocketBridgeService.startBridgeService(appContext, lanMode = enable)
        }
        _uiState.update {
            it.copy(
                statusBanner = if (enable) {
                    "LAN Bridge enabled on 0.0.0.0:8765 (Token authentication enforced)"
                } else {
                    "Loopback-only Bridge enforced on 127.0.0.1:8765"
                }
            )
        }
    }

    fun rotateBridgeToken() {
        val rotated = VoxBridgeRelayBus.rotatePairingToken()
        if (rotated.isNotBlank()) {
            _uiState.update { it.copy(statusBanner = "Rotated WebSocket pairing token") }
        }
    }
}
