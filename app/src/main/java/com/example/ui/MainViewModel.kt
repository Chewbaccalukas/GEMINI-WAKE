package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.ActiveKeyType
import com.example.ai.ApiKeyManager
import com.example.ai.GeminiService
import com.example.bridge.ChromeAppBridge
import com.example.cache.BufferMetrics
import com.example.cache.ChatMemoryBufferManager
import com.example.coupler.ChromeBridgeSocketManager
import com.example.coupler.GeminiCouplerBridge
import com.example.coupler.StagedImageInfo
import com.example.data.db.AppDatabase
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.data.model.TriggerType
import com.example.data.model.WakeWord
import com.example.data.model.WakeWordSample
import com.example.data.repository.ChatRepository
import com.example.data.repository.FirebaseSyncRepository
import com.example.data.repository.MessageRepository
import com.example.data.repository.WakeWordRepository
import com.example.importer.ChatImportWorker
import com.example.importer.FileProcessingService
import com.example.importer.ImportProgressState
import com.example.screenshot.ScreenshotWatcher
import com.example.voice.WakeWordManager
import com.example.voice.AudioRecorder
import com.example.voice.SnippetAudioPlayer
import com.example.voice.WakeWordStorageManager
import com.example.ui.theme.AppTheme
import com.example.util.NetworkConnectionState
import com.example.util.NetworkStatusTracker
import com.example.util.ReplyNotificationHelper
import com.example.util.VoiceCommandHistoryEntry
import com.example.util.VoiceCommandType
import com.example.util.WebLinkHistoryEntry
import com.example.util.WebLinkHistoryManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import com.example.voice.HandsFreeVoiceState
import com.example.voice.WakeWordManagerState
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.common.Player
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters


data class TriggerBanner(
    val chatTitle: String,
    val matchedWord: String,
    val query: String?
)

data class WakeReadyCueState(
    val wakePhrase: String,
    val chatId: Long,
    val chatTitle: String,
    val followUpQuery: String? = null,
    val detectedInBackground: Boolean = false,
    val timestamp: Long = System.currentTimeMillis()
)

data class RestoredChatSnackbarEvent(
    val eventId: Long = System.nanoTime(),
    val chatId: Long,
    val chatTitle: String
)

data class AttachmentPayload(
    val uri: Uri,
    val fileName: String,
    val mimeType: String,
    val bytes: ByteArray,
    val sizeBytes: Long
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as AttachmentPayload
        if (uri != other.uri) return false
        if (fileName != other.fileName) return false
        if (mimeType != other.mimeType) return false
        if (!bytes.contentEquals(other.bytes)) return false
        return sizeBytes == other.sizeBytes
    }
    override fun hashCode(): Int {
        var result = uri.hashCode()
        result = 31 * result + fileName.hashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + bytes.contentHashCode()
        result = 31 * result + sizeBytes.hashCode()
        return result
    }
}

class MainViewModel(
    application: Application,
    val savedStateHandle: androidx.lifecycle.SavedStateHandle
) : AndroidViewModel(application) {

    constructor(application: Application) : this(
        application,
        androidx.lifecycle.SavedStateHandle()
    )

    companion object {
        const val KEY_SAVED_ACTIVE_CHAT_ID = "activeChatId"
        const val SAVED_STATE_KEY_ACTIVE_CHAT_ID = KEY_SAVED_ACTIVE_CHAT_ID
        const val KEY_PERSISTED_ACTIVE_CHAT_ID = "persisted_active_chat_id"

        const val WAKE_HANDOFF_MIC_READY_AUTO_HIDE_MS = 650L
        const val WAKE_HANDOFF_QUERY_DISPATCH_AUTO_HIDE_MS = 850L
        const val WAKE_HANDOFF_SAFETY_WATCHDOG_MS = 4000L

        private val BUILT_IN_DEFAULT_WAKE_PHRASES = setOf(
            "hey gemini",
            "ok gemini",
            "okay gemini",
            "hi gemini",
            "gemini",
            "gemini assistant",
            "hey google",
            "ok google",
            "okay google"
        )
    }

    @Volatile
    var isDatabaseInitialized: Boolean = false
        private set

    @Volatile
    var isGeminiServiceInitialized: Boolean = false
        private set

    @Volatile
    var isFirebaseSyncInitialized: Boolean = false
        private set

    private val database: AppDatabase by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        isDatabaseInitialized = true
        AppDatabase.getDatabase(application, viewModelScope)
    }
    val chatRepository: ChatRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ChatRepository(database.chatDao(), database.messageDao())
    }
    val repository: ChatRepository
        get() = chatRepository
    val messageRepository: MessageRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        MessageRepository(database.messageDao(), database.chatDao())
    }
    val wakeWordRepository: WakeWordRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        WakeWordRepository(database.wakeWordDao(), database.chatDao())
    }
    val adventureGameDao: com.example.game.AdventureGameDao by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        database.adventureGameDao()
    }
    private val _adventureState = MutableStateFlow(com.example.game.AdventureGameState())
    val adventureState: StateFlow<com.example.game.AdventureGameState> = _adventureState.asStateFlow()
    private var adventureSaveSentinelJob: kotlinx.coroutines.Job? = null
    val firebaseSyncRepository: FirebaseSyncRepository? by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        isFirebaseSyncInitialized = true
        try {
            FirebaseSyncRepository(application)
        } catch (_: Throwable) {
            null
        }
    }
    @Volatile
    private var isWakeWordManagerInitialized: Boolean = false
    val wakeWordManager: WakeWordManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        isWakeWordManagerInitialized = true
        WakeWordManager(application)
    }
    @Volatile
    private var isStreamingVoicePlayerInitialized: Boolean = false
    val streamingVoicePlayer: com.example.voice.StreamingVoicePlayer by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        isStreamingVoicePlayerInitialized = true
        com.example.voice.StreamingVoicePlayer(scope = viewModelScope).apply {
            setVolume(_assistantVoiceVolume.value)
            onPlaybackCompleted = {
                completeVoiceTurnAndRearmIfIdle("post_orion_hands_free_rearm")
            }
        }
    }
    @Volatile
    private var isTextToSpeechManagerInitialized: Boolean = false
    val textToSpeechManager: com.example.voice.TextToSpeechManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        isTextToSpeechManagerInitialized = true
        com.example.voice.TextToSpeechManager(
            context = application,
            scope = viewModelScope,
            onPlaybackStarted = {
                com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("tts_speaking")
                releaseMicAndAudioFocusForWakeHandoffAndTts("tts_speaking", enterProcessing = false)
            },
            onPlaybackSettledAndReadyToListen = {
                completeVoiceTurnAndRearmIfIdle("post_tts_hands_free_wake_rearm")
            },
            onBargeInStopped = {
                completeVoiceTurnAndRearmIfIdle("tts_barge_in_stopped")
            }
        )
    }

    /**
     * Unified post-Gemini / post-TTS / post-Orion completion gate:
     * Unconditionally clears `speechRecognitionCoordinator.setProcessingState(false)` as soon as
     * streaming and voice playback settle, error out, stop, or are skipped—before re-arming Hands-Free.
     */
    internal fun completeVoiceTurnAndRearmIfIdle(reason: String) {
        val orionPlaying = isStreamingVoicePlayerInitialized && streamingVoicePlayer.isPlaying.value
        val ttsActive = isTextToSpeechManagerInitialized &&
            (textToSpeechManager.isSpeaking.value || textToSpeechManager.hasPendingSettlingDelay)
        if (!orionPlaying && !ttsActive) {
            val wasProcessing = speechRecognitionCoordinator.isProcessing
            _isWakeHandoffInProgress.value = false
            speechRecognitionCoordinator.setProcessingState(false)
            if (com.example.voxbridge.voice.VoxNeuralVoiceController.composerState.value.isContinuousAutoSendEnabled) {
                com.example.voxbridge.voice.VoxNeuralVoiceController.schedulePostTtsRearmIfContinuousActive(
                    scope = viewModelScope,
                    settleDelayMs = com.example.voxbridge.voice.VoxNeuralVoiceController.POST_TTS_SETTLE_BUFFER_MS
                ) {
                    if (_currentScreen.value is com.example.Screen.Chat &&
                        !_isGenerating.value &&
                        !_isInChatDictationActive.value
                    ) {
                        onUserTappedInChatMicButton()
                    }
                }
                return
            }
            val isPipelineIdle = !_isGenerating.value &&
                !_isInChatDictationActive.value &&
                !speechRecognitionCoordinator.isInChatDictationMode &&
                !speechRecognitionCoordinator.isWakeHandoffLatched &&
                !speechRecognitionCoordinator.hasPendingWakeHandoffSettle
            if (isPipelineIdle) {
                val handsFreeWakeEligible = _isHandsFreeActive.value &&
                    !lowPowerModeEnabled.value &&
                    !_isSleepMode.value
                if (handsFreeWakeEligible) {
                    rearmHandsFreeListeningIfEligible(reason = reason)
                } else {
                    wakeWordManager.isExternalSpeechRecognizerActive = false
                    com.example.voice.WakeWordVoiceService.isForegroundCoordinatorOwningMic = false
                    com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
                    if (wasProcessing && !_isSleepMode.value) {
                        com.example.voice.WakeWordVoiceService.resumeAfterUiDictation(
                            context = getApplication(),
                            restartLoop = !lowPowerModeEnabled.value
                        )
                    }
                }
            }
        }
    }
    val isTtsSpeaking: StateFlow<Boolean>
        get() = textToSpeechManager.isSpeaking
    val chromeBridge: ChromeAppBridge by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ChromeAppBridge(application)
    }
    @Volatile
    private var isBufferManagerInitialized: Boolean = false
    val bufferManager: ChatMemoryBufferManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        isBufferManagerInitialized = true
        val manager = ChatMemoryBufferManager(
            context = application,
            chatDaoProvider = { database.chatDao() },
            messageDaoProvider = { database.messageDao() }
        )
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { com.example.bridge.ChromeSyncWorker.enqueuePeriodicSync(application) }
        }
        viewModelScope.launch(Dispatchers.IO) {
            com.example.util.AppSettingsManager.observeMaxBufferTurns(application).collect { limit ->
                manager.syncMaxBufferTurnsFromSettings(limit)
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            com.example.util.AppSettingsManager.observePinnedMessageIds(application).collect {
                manager.refreshPinnedStateMetrics()
            }
        }
        manager
    }
    val promptRepository: com.example.data.repository.PromptRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        com.example.data.repository.PromptRepository(application)
    }
    val chunkedImporter: com.example.importer.ChunkedChatImporter by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        com.example.importer.ChunkedChatImporter()
    }
    internal var geminiServiceOverrideForTest: GeminiService? = null
    private val defaultGeminiService: GeminiService by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        isGeminiServiceInitialized = true
        GeminiService()
    }
    private val geminiService: GeminiService
        get() = geminiServiceOverrideForTest ?: defaultGeminiService

    private val _currentUserUid = MutableStateFlow<String?>(null)
    val currentUserUid: StateFlow<String?> = _currentUserUid.asStateFlow()

    private val _currentUserEmail = MutableStateFlow<String?>(null)
    val currentUserEmail: StateFlow<String?> = _currentUserEmail.asStateFlow()

    private val _currentUserDisplayName = MutableStateFlow<String?>(null)
    val currentUserDisplayName: StateFlow<String?> = _currentUserDisplayName.asStateFlow()

    private val _cloudSyncStatus = MutableStateFlow("Sign in to enable Cloud Firestore sync")
    val cloudSyncStatus: StateFlow<String> = _cloudSyncStatus.asStateFlow()

    private val _cloudBackupChats = MutableStateFlow<List<com.example.data.firebase.FirestoreChatDoc>>(emptyList())
    val cloudBackupChats: StateFlow<List<com.example.data.firebase.FirestoreChatDoc>> = _cloudBackupChats.asStateFlow()

    private val _cloudBackupMessages = MutableStateFlow<List<com.example.data.firebase.FirestoreMessageDoc>>(emptyList())
    val cloudBackupMessages: StateFlow<List<com.example.data.firebase.FirestoreMessageDoc>> = _cloudBackupMessages.asStateFlow()

    private val _cloudBackupWakeWords = MutableStateFlow<List<com.example.data.firebase.FirestoreWakeWordDoc>>(emptyList())
    val cloudBackupWakeWords: StateFlow<List<com.example.data.firebase.FirestoreWakeWordDoc>> = _cloudBackupWakeWords.asStateFlow()

    private val _isCloudOperationInProgress = MutableStateFlow(false)
    val isCloudOperationInProgress: StateFlow<Boolean> = _isCloudOperationInProgress.asStateFlow()

    private val _cloudVaultStatusMessage = MutableStateFlow<String?>(null)
    val cloudVaultStatusMessage: StateFlow<String?> = _cloudVaultStatusMessage.asStateFlow()

    private var cloudSyncJob: Job? = null

    fun onAuthStateChanged(user: com.google.firebase.auth.FirebaseUser?) {
        val uid = user?.uid
        val previousUid = _currentUserUid.value
        _currentUserUid.value = uid
        _currentUserEmail.value = user?.email
        _currentUserDisplayName.value = user?.displayName

        if (uid.isNullOrBlank()) {
            cloudSyncJob?.cancel()
            cloudSyncJob = null
            _cloudBackupChats.value = emptyList()
            _cloudBackupMessages.value = emptyList()
            _cloudBackupWakeWords.value = emptyList()
            _cloudVaultStatusMessage.value = null
            _cloudSyncStatus.value = "Signed out (Local Room cache active)"
            return
        }

        if (previousUid != uid || cloudSyncJob?.isActive != true) {
            startHybridCloudSync(uid)
        }
    }

    fun triggerManualCloudSync() {
        val uid = _currentUserUid.value ?: return
        startHybridCloudSync(uid)
    }

    private fun startHybridCloudSync(userId: String) {
        val syncRepo = firebaseSyncRepository ?: return
        cloudSyncJob?.cancel()
        cloudSyncJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                _cloudSyncStatus.value = "Syncing with Cloud Firestore..."
                // Preserve local Room cache and rebind any unowned or switched-account rows to the active Google account
                chatRepository.rebindLocalRecordsForUser(userId)
                messageRepository.rebindLocalRecordsForUser(userId)
                wakeWordRepository.rebindLocalRecordsForUser(userId)

                // 1. Push active local Room chats, wake words, and messages to Firestore as cloud backups.
                // Note: Local deletions NEVER auto-delete from Firestore; cloud deletion is strictly manual via Cloud Backup Vault.
                val localChats = chatRepository.getPendingSyncChats().ifEmpty { chatRepository.getAllChatsSync() }
                for (chat in localChats) {
                    if (chat.id > 0L && chat.isPersistent && !chat.isDeleted) {
                        runCatching {
                            val docId = syncRepo.upsertChat(userId, chat)
                            chatRepository.markChatSynced(chat.id, docId, userId)
                        }
                    }
                }
                val localWakeWords = wakeWordRepository.getPendingSyncWakeWords().ifEmpty { wakeWordRepository.getAllWakeWordsSync() }
                for (ww in localWakeWords) {
                    if (ww.id > 0L && !ww.isDeleted) {
                        runCatching {
                            val docId = syncRepo.upsertWakeWord(userId, ww)
                            wakeWordRepository.markWakeWordSynced(ww.id, docId, userId)
                        }
                    }
                }
                val localMessages = messageRepository.getPendingSyncMessages().ifEmpty { allMessages.value }
                for (msg in localMessages) {
                    if (msg.id > 0L && msg.content.isNotBlank() && !msg.isDeleted) {
                        runCatching {
                            val docId = syncRepo.upsertMessage(userId, msg)
                            messageRepository.markMessageSynced(msg.id, docId, userId)
                        }
                    }
                }
                _cloudSyncStatus.value = "Synced with Cloud Firestore"

                // 2. Observe remote chat backups for the Cloud Backup & Restore Vault and Multi-Sync wake target selector.
                launch {
                    runCatching {
                        syncRepo.observeChats(userId).collect { remoteDocs ->
                            _cloudBackupChats.value = remoteDocs
                            _cloudSyncStatus.value = "Synced • ${remoteDocs.size} chat backup${if (remoteDocs.size == 1) "" else "s"} in cloud"
                            val remoteDefaultDoc = remoteDocs.firstOrNull { it.isDefaultWakeChat }
                            if (remoteDefaultDoc != null) {
                                val resolvedSession = remoteDefaultDoc.toChatSession()
                                val targetLocalId = if (remoteDefaultDoc.localChatId > 0L) {
                                    remoteDefaultDoc.localChatId
                                } else {
                                    resolvedSession.id
                                }
                                if (targetLocalId > 0L) {
                                    com.example.util.WakeWordDataStoreManager.saveSelectedWakeTargetChat(
                                        context = getApplication(),
                                        localChatId = targetLocalId,
                                        remoteDocId = remoteDefaultDoc.id.ifBlank {
                                            com.example.data.firebase.FirestoreChatDoc.docIdForChat(targetLocalId)
                                        },
                                        chatTitle = remoteDefaultDoc.title.ifBlank { "Gemini Chat" },
                                        wakePhrase = remoteDefaultDoc.wakeWord.ifBlank { customWakeWordPhrase.value },
                                        sensitivity = _wakeWordSensitivity.value
                                    )
                                }
                            }
                        }
                    }.onFailure {
                        _cloudSyncStatus.value = "Offline cache active (Cloud sync paused)"
                    }
                }

                // 3. Observe remote wake word backups for the Cloud Backup & Restore Vault.
                launch {
                    runCatching {
                        syncRepo.observeWakeWords(userId).collect { remoteWakeDocs ->
                            _cloudBackupWakeWords.value = remoteWakeDocs
                        }
                    }
                }

                // 4. Observe remote message backups for the Cloud Backup & Restore Vault.
                launch {
                    runCatching {
                        syncRepo.observeMessages(userId).collect { remoteMsgDocs ->
                            _cloudBackupMessages.value = remoteMsgDocs
                        }
                    }
                }
            } catch (_: Exception) {
                _cloudSyncStatus.value = "Offline cache active (Cloud sync paused)"
            }
        }
    }

    /**
     * Explicitly restores a backed-up chat and all its messages/wake words from Firestore
     * into the local Room database, preloads the chat buffer, and opens the restored chat.
     */
    fun seedCloudBackupStateForTest(
        chats: List<com.example.data.firebase.FirestoreChatDoc>,
        messages: List<com.example.data.firebase.FirestoreMessageDoc> = emptyList(),
        wakeWords: List<com.example.data.firebase.FirestoreWakeWordDoc> = emptyList()
    ) {
        _cloudBackupChats.value = chats
        _cloudBackupMessages.value = messages
        _cloudBackupWakeWords.value = wakeWords
    }

    private fun showMainThreadToast(message: String) {
        if (message.isBlank()) return
        viewModelScope.launch(Dispatchers.Main) {
            runCatching {
                android.widget.Toast.makeText(
                    getApplication(),
                    message,
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    fun restoreChatFromCloud(
        chatDoc: com.example.data.firebase.FirestoreChatDoc,
        onComplete: ((Long) -> Unit)? = null
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            var restoredChatId = -1L
            try {
                restoredChatId = restoreChatFromCloudSuspend(chatDoc)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Throwable) {
                android.util.Log.e("MainViewModel", "Unhandled error in restoreChatFromCloud", e)
                showMainThreadToast("Cloud restore failed: ${e.localizedMessage ?: "Network or data error"}")
            } finally {
                withContext(Dispatchers.Main) {
                    _isCloudOperationInProgress.value = false
                    onComplete?.invoke(restoredChatId)
                }
            }
        }
    }

    /**
     * Selects a Gemini chat session fetched from Firestore as the active wake-word target
     * and **multi-syncs** the selection across Cloud Firestore (`/users/{userId}/chats`),
     * local Room (`ChatDao.setDefaultWakeChat`), and Jetpack `DataStore` (`WakeWordDataStoreManager`).
     */
    fun selectFirestoreChatAsWakeTarget(
        chatDoc: com.example.data.firebase.FirestoreChatDoc,
        multiSyncToCloud: Boolean = true,
        onComplete: ((Long) -> Unit)? = null
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val resolvedChatId = try {
                selectFirestoreChatAsWakeTargetSuspend(
                    chatDoc = chatDoc,
                    multiSyncToCloud = multiSyncToCloud
                )
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Throwable) {
                android.util.Log.e("MainViewModel", "Error selecting Firestore wake target", e)
                showMainThreadToast("Could not sync wake target: ${e.localizedMessage ?: "Error"}")
                -1L
            }
            withContext(Dispatchers.Main) {
                onComplete?.invoke(resolvedChatId)
            }
        }
    }

    suspend fun selectFirestoreChatAsWakeTargetSuspend(
        chatDoc: com.example.data.firebase.FirestoreChatDoc,
        multiSyncToCloud: Boolean = true,
        chatRepoOverride: ChatRepository = repository,
        wakeRepoOverride: WakeWordRepository = wakeWordRepository
    ): Long {
        val uid = _currentUserUid.value
        val remoteSession = chatDoc.toChatSession().copy(isDefaultWakeChat = true, isDeleted = false)
        val initialLocalId = if (chatDoc.localChatId > 0L) chatDoc.localChatId else remoteSession.id
        val resolvedDocId = chatDoc.id.ifBlank {
            com.example.data.firebase.FirestoreChatDoc.docIdForChat(initialLocalId.coerceAtLeast(1L))
        }

        val finalLocalChatId = withContext(Dispatchers.IO) {
            val upsertedId = chatRepoOverride.upsertRemoteChat(remoteSession)
            val effectiveId = when {
                upsertedId > 0L -> upsertedId
                initialLocalId > 0L -> initialLocalId
                else -> chatRepoOverride.saveChat(remoteSession.copy(id = 0L))
            }
            chatRepoOverride.setDefaultWakeChat(effectiveId)
            wakeRepoOverride.syncChatWakeWordFromSession(
                chatId = effectiveId,
                chatTitle = remoteSession.title,
                wakeWord = remoteSession.wakeWord,
                sensitivity = _wakeWordSensitivity.value
            )

            val promotedDoc = chatDoc.copy(
                id = resolvedDocId,
                localChatId = effectiveId,
                isDefaultWakeChat = true
            )
            if (multiSyncToCloud && !uid.isNullOrBlank()) {
                runCatching {
                    firebaseSyncRepository?.setDefaultWakeChatMultiSync(
                        userId = uid,
                        selectedChatDoc = promotedDoc,
                        existingCloudChats = _cloudBackupChats.value
                    )
                }
            }
            effectiveId
        }

        // Immediately reflect Multi-Sync selection in _cloudBackupChats state
        _cloudBackupChats.update { existing ->
            val updated = existing.map { doc ->
                val isMatch = (resolvedDocId.isNotBlank() && doc.id == resolvedDocId) ||
                    (finalLocalChatId > 0L && doc.localChatId == finalLocalChatId)
                doc.copy(isDefaultWakeChat = isMatch)
            }
            if (updated.any { it.isDefaultWakeChat }) {
                updated
            } else {
                listOf(
                    chatDoc.copy(
                        id = resolvedDocId,
                        localChatId = finalLocalChatId,
                        isDefaultWakeChat = true
                    )
                ) + updated
            }
        }

        com.example.util.WakeWordDataStoreManager.saveSelectedWakeTargetChat(
            context = getApplication(),
            localChatId = finalLocalChatId,
            remoteDocId = resolvedDocId,
            chatTitle = remoteSession.title,
            wakePhrase = remoteSession.wakeWord.ifBlank { customWakeWordPhrase.value },
            sensitivity = _wakeWordSensitivity.value
        )
        _cloudVaultStatusMessage.value =
            "Multi-synced \"${remoteSession.title}\" as wake-word target across Firestore & Room"
        wakeWordManager.setStatusMessage(
            "Wake-word target chat set to \"${remoteSession.title}\" (Multi-Synced with Firestore)"
        )
        return finalLocalChatId
    }

    suspend fun restoreChatFromCloudSuspend(
        chatDoc: com.example.data.firebase.FirestoreChatDoc,
        chatRepoOverride: ChatRepository = repository,
        messageRepoOverride: MessageRepository = messageRepository,
        wakeRepoOverride: WakeWordRepository = wakeWordRepository
    ): Long = withContext(Dispatchers.IO) {
        val uid = _currentUserUid.value
        _isCloudOperationInProgress.value = true
        _cloudVaultStatusMessage.value = "Restoring \"${chatDoc.title}\" to device..."
        var restoredChatId = -1L
        var restoreErrorMsg: String? = null
        try {
            val bundle = if (!uid.isNullOrBlank()) {
                val syncRepo = firebaseSyncRepository
                if (syncRepo != null) {
                    runCatching { syncRepo.fetchChatBackupBundle(uid, chatDoc) }.getOrNull()
                } else {
                    null
                }
            } else {
                null
            }
            val effectiveChatDoc = bundle?.chatDoc ?: chatDoc
            val remoteSession = effectiveChatDoc.toChatSession()
            val targetOriginalLocalId = if (effectiveChatDoc.localChatId > 0L) {
                effectiveChatDoc.localChatId
            } else {
                remoteSession.id
            }

            // 1. Explicitly upsert/insert the ChatSession into local Room database first
            val upsertedLocalChatId = chatRepoOverride.upsertRemoteChat(remoteSession)
            val finalLocalChatId = if (upsertedLocalChatId > 0L) {
                upsertedLocalChatId
            } else {
                chatRepoOverride.saveChat(remoteSession.copy(id = 0L, isDeleted = false))
            }

            // Ensure the chat is marked active (not soft-deleted) in Room
            val verifiedLocalChat = chatRepoOverride.getChatByIdSync(finalLocalChatId)
            if (verifiedLocalChat == null) {
                chatRepoOverride.saveChat(remoteSession.copy(id = finalLocalChatId, isDeleted = false))
            }

            // 2. Restore all associated messages (from fetched bundle + cached cloud stream) into local Room DB
            val combinedMessages = (
                bundle?.messages.orEmpty() +
                    _cloudBackupMessages.value.filter { it.localChatId == targetOriginalLocalId || it.localChatId == finalLocalChatId }
                ).distinctBy { it.id.ifBlank { "${it.localMessageId}_${it.messageTimestamp}" } }
                .sortedBy { it.messageTimestamp }

            var baseOffsetTs = System.currentTimeMillis()
            for ((idx, msgDoc) in combinedMessages.withIndex()) {
                val rawMsg = msgDoc.toChatMessage()
                val safeTs = if (rawMsg.timestamp > 0L) rawMsg.timestamp else (baseOffsetTs + idx)
                val chatMsg = rawMsg.copy(
                    chatId = finalLocalChatId,
                    timestamp = safeTs,
                    isDeleted = false
                )
                if (chatMsg.content.isNotBlank()) {
                    try {
                        messageRepoOverride.upsertRemoteMessage(chatMsg)
                    } catch (sqlEx: android.database.sqlite.SQLiteConstraintException) {
                        android.util.Log.w("MainViewModel", "Constraint conflict restoring message; inserting with new ID", sqlEx)
                        runCatching {
                            chatRepoOverride.insertMessage(chatMsg.copy(id = 0L, timestamp = baseOffsetTs + idx + 1000L))
                        }
                    }
                }
            }

            // 3. Restore all associated wake words into local Room DB
            val combinedWakeWords = (
                bundle?.wakeWords.orEmpty() +
                    _cloudBackupWakeWords.value.filter { it.chatId == targetOriginalLocalId || it.chatId == finalLocalChatId }
                ).distinctBy { it.id.ifBlank { it.phrase.lowercase() } }

            for (wakeDoc in combinedWakeWords) {
                val wakeWord = wakeDoc.toWakeWord().copy(
                    chatId = finalLocalChatId,
                    isDeleted = false
                )
                if (wakeWord.phrase.isNotBlank()) {
                    runCatching { wakeRepoOverride.upsertRemoteWakeWord(wakeWord) }
                }
            }

            // Ensure primary wake word from chat session is also synced locally
            wakeRepoOverride.syncChatWakeWordFromSession(
                chatId = finalLocalChatId,
                chatTitle = remoteSession.title,
                wakeWord = remoteSession.wakeWord,
                sensitivity = _wakeWordSensitivity.value
            )

            if (chatRepoOverride === repository && _currentChatId.value == finalLocalChatId) {
                bufferManager.preloadAndAttachChat(finalLocalChatId)
            }
            restoredChatId = finalLocalChatId
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (sqlEx: android.database.sqlite.SQLiteConstraintException) {
            android.util.Log.e("MainViewModel", "SQLiteConstraintException restoring chat from cloud", sqlEx)
            restoreErrorMsg = "Some duplicate messages were skipped while restoring \"${chatDoc.title}\"."
        } catch (e: Throwable) {
            android.util.Log.e("MainViewModel", "Failed to restore chat from cloud: ${e.message}", e)
            restoreErrorMsg = "Could not restore \"${chatDoc.title}\": ${e.localizedMessage ?: "Cloud sync error"}"
            restoredChatId = -1L
        } finally {
            _isCloudOperationInProgress.value = false
            if (restoredChatId > 0L) {
                val displayTitle = chatDoc.title.ifBlank { "Restored Chat" }
                _cloudVaultStatusMessage.value = "Restored \"$displayTitle\" to device"
                emitRestoredChatSnackbar(restoredChatId, displayTitle)
            } else {
                val errMsg = restoreErrorMsg ?: "Failed to restore \"${chatDoc.title}\""
                _cloudVaultStatusMessage.value = errMsg
                showMainThreadToast(errMsg)
            }
        }
        restoredChatId
    }

    /**
     * Permanently deletes a backed-up chat, its messages, and its wake words from Cloud Firestore
     * when the user confirms "Delete from Cloud" in the Cloud Backup Vault.
     */
    fun deleteChatFromCloud(
        chatDoc: com.example.data.firebase.FirestoreChatDoc,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        viewModelScope.launch {
            val succeeded = deleteChatFromCloudSuspend(chatDoc)
            onComplete?.invoke(succeeded)
        }
    }

    suspend fun deleteChatFromCloudSuspend(
        chatDoc: com.example.data.firebase.FirestoreChatDoc
    ): Boolean {
        val uid = _currentUserUid.value
        _isCloudOperationInProgress.value = true
        _cloudVaultStatusMessage.value = "Deleting \"${chatDoc.title}\" from Cloud Firestore..."
        val targetLocalId = if (chatDoc.localChatId > 0L) chatDoc.localChatId else chatDoc.toChatSession().id
        val cachedMsgs = _cloudBackupMessages.value.filter { it.localChatId == targetLocalId }
        val cachedWakes = _cloudBackupWakeWords.value.filter { it.chatId == targetLocalId }

        val succeeded = withContext(Dispatchers.IO) {
            try {
                if (!uid.isNullOrBlank()) {
                    val syncRepo = firebaseSyncRepository
                    if (syncRepo != null) {
                        syncRepo.deleteChatBackupFromCloud(
                            userId = uid,
                            chatDoc = chatDoc,
                            cachedMessagesForChat = cachedMsgs,
                            cachedWakeWordsForChat = cachedWakes
                        )
                    }
                }
                true
            } catch (e: Exception) {
                android.util.Log.e("MainViewModel", "Failed to delete chat from cloud: ${e.message}", e)
                false
            }
        }

        // Immediately remove from in-memory cloud backup vault state
        _cloudBackupChats.update { list ->
            list.filterNot {
                (chatDoc.id.isNotBlank() && it.id == chatDoc.id) ||
                    (targetLocalId > 0L && it.localChatId == targetLocalId)
            }
        }
        _cloudBackupMessages.update { list ->
            list.filterNot { it.localChatId == targetLocalId }
        }
        _cloudBackupWakeWords.update { list ->
            list.filterNot { it.chatId == targetLocalId }
        }

        _isCloudOperationInProgress.value = false
        _cloudVaultStatusMessage.value = if (succeeded) {
            "Deleted \"${chatDoc.title}\" from Cloud Firestore"
        } else {
            "Removed \"${chatDoc.title}\" from Cloud Backup view"
        }
        return succeeded
    }

    private fun syncChatToCloudIfSignedIn(chatId: Long) {
        val uid = _currentUserUid.value ?: return
        val syncRepo = firebaseSyncRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val chat = repository.getChatByIdSync(chatId) ?: return@launch
            if (chat.isPersistent) {
                runCatching {
                    val docId = syncRepo.upsertChat(uid, chat)
                    repository.markChatSynced(chat.id, docId, uid)
                }
            }
            val wakeWords = wakeWordRepository.getChatWakeWordsForChatSync(chatId)
            for (ww in wakeWords) {
                runCatching {
                    val docId = syncRepo.upsertWakeWord(uid, ww)
                    wakeWordRepository.markWakeWordSynced(ww.id, docId, uid)
                }
            }
        }
    }

    private fun syncMessageToCloudIfSignedIn(message: ChatMessage) {
        val uid = _currentUserUid.value ?: return
        val syncRepo = firebaseSyncRepository ?: return
        if (message.id <= 0L || message.content.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val docId = syncRepo.upsertMessage(uid, message)
                messageRepository.markMessageSynced(message.id, docId, uid)
            }
        }
    }

    private fun syncWakeWordToCloudIfSignedIn(wakeWordId: Long) {
        val uid = _currentUserUid.value ?: return
        val syncRepo = firebaseSyncRepository ?: return
        if (wakeWordId <= 0L) return
        viewModelScope.launch(Dispatchers.IO) {
            val wakeWord = wakeWordRepository.getAllWakeWordsSync().firstOrNull { it.id == wakeWordId } ?: return@launch
            runCatching {
                val docId = syncRepo.upsertWakeWord(uid, wakeWord)
                wakeWordRepository.markWakeWordSynced(wakeWord.id, docId, uid)
            }
        }
    }

    private val appPrefs = application.getSharedPreferences("gemini_wake_settings", android.content.Context.MODE_PRIVATE)

    private val initialVoiceMode = try {
        val saved = appPrefs.getString("voice_engine_mode", com.example.voice.VoiceEngineMode.GEMINI_ORION.name)
        com.example.voice.VoiceEngineMode.valueOf(saved ?: com.example.voice.VoiceEngineMode.GEMINI_ORION.name)
    } catch (_: Exception) {
        com.example.voice.VoiceEngineMode.GEMINI_ORION
    }
    private val _voiceEngineMode = MutableStateFlow(initialVoiceMode)
    val voiceEngineMode: StateFlow<com.example.voice.VoiceEngineMode> = _voiceEngineMode.asStateFlow()
    val isOrionVoicePlaying: StateFlow<Boolean>
        get() = streamingVoicePlayer.isPlaying

    private val initialSelectedVoice = appPrefs.getString("selected_voice", "Fenrir") ?: "Fenrir"
    private val _selectedVoice = MutableStateFlow(initialSelectedVoice)
    val selectedVoice: StateFlow<String> = _selectedVoice.asStateFlow()

    private val initialAppTheme = try {
        val saved = appPrefs.getString("app_theme", AppTheme.SYSTEM.name)
        AppTheme.valueOf(saved ?: AppTheme.SYSTEM.name)
    } catch (_: Exception) {
        AppTheme.SYSTEM
    }
    private val _appTheme = MutableStateFlow(initialAppTheme)
    val appTheme: StateFlow<AppTheme> = _appTheme.asStateFlow()

    fun setAppTheme(theme: AppTheme) {
        _appTheme.value = theme
        appPrefs.edit().putString("app_theme", theme.name).apply()
    }

    val geminiRepository: com.example.ai.GeminiRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        com.example.ai.GeminiRepository.getInstance()
    }

    private val _currentlyPlayingMessageId = MutableStateFlow<Long?>(null)
    val currentlyPlayingMessageId: StateFlow<Long?> = _currentlyPlayingMessageId.asStateFlow()

    private val _isAudioTrackPlaying = MutableStateFlow(false)
    val isAudioTrackPlaying: StateFlow<Boolean> = _isAudioTrackPlaying.asStateFlow()

    private val _playbackProgress = MutableStateFlow(0f)
    val playbackProgress: StateFlow<Float> = _playbackProgress.asStateFlow()

    private val _currentPositionMs = MutableStateFlow(0L)
    val currentPositionMs: StateFlow<Long> = _currentPositionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _isAudioMuted = MutableStateFlow(false)
    val isAudioMuted: StateFlow<Boolean> = _isAudioMuted.asStateFlow()

    private val _playbackSpeed = MutableStateFlow(1.0f)
    val playbackSpeed: StateFlow<Float> = _playbackSpeed.asStateFlow()



    @Volatile
    private var isExoPlayerInitialized: Boolean = false
    private val exoPlayer: ExoPlayer by lazy {
        isExoPlayerInitialized = true
        ExoPlayer.Builder(application).build().apply {
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(playing: Boolean) {
                    _isAudioTrackPlaying.value = playing
                }

                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED) {
                        _currentlyPlayingMessageId.value = null
                        _isAudioTrackPlaying.value = false
                        _playbackProgress.value = 0f
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    android.util.Log.e("MainViewModel", "ExoPlayer error: ${error.message}", error)
                    _currentlyPlayingMessageId.value = null
                    _isAudioTrackPlaying.value = false
                }
            })
        }
    }

    private var progressJob: Job? = null

    private fun startProgressTracker() {
        progressJob?.cancel()
        progressJob = viewModelScope.launch {
            while (isActive) {
                if (exoPlayer.duration > 0) {
                    val currentPos = exoPlayer.currentPosition.coerceAtLeast(0L)
                    val totalDur = exoPlayer.duration.coerceAtLeast(0L)
                    _currentPositionMs.value = currentPos
                    _durationMs.value = totalDur
                    _playbackProgress.value = (currentPos.toFloat() / totalDur.toFloat()).coerceIn(0f, 1f)
                }
                delay(150)
            }
        }
    }


    fun generateAudioForMessage(messageId: Long) {
        viewModelScope.launch {
            val message = messageRepository.getMessageByIdSync(messageId) ?: return@launch
            if (message.content.isBlank()) return@launch

            _isGenerating.value = true
            try {
                val audioBytes = geminiRepository.generateTtsAudio(message.sanitizedTextContent)
                if (audioBytes != null) {
                    val file = java.io.File(getApplication<Application>().cacheDir, "tts_${messageId}_${System.currentTimeMillis()}.mp3")
                    file.writeBytes(audioBytes)
                    val contentUri = try {
                        androidx.core.content.FileProvider.getUriForFile(
                            getApplication(),
                            "${getApplication<Application>().packageName}.fileprovider",
                            file
                        )
                    } catch (_: Throwable) {
                        Uri.fromFile(file)
                    }
                    val uri = contentUri.toString()

                    val updatedMessage = message.copy(audioTrackUri = uri)
                    messageRepository.updateMessage(updatedMessage)
                    bufferManager.updateMessage(updatedMessage)
                    pushTurnToNexusBridge(updatedMessage, audioUri = contentUri)
                }
            } catch (e: Exception) {
                android.util.Log.e("MainViewModel", "TTS generation failed: ${e.message}", e)
                _errorMessage.value = "Audio generation failed: ${e.message}"
            } finally {
                _isGenerating.value = false
            }
        }
    }

    private val _recentAudioTracks = MutableStateFlow<List<com.example.ui.components.AudioHistoryItem>>(emptyList())
    val recentAudioTracks: StateFlow<List<com.example.ui.components.AudioHistoryItem>> = _recentAudioTracks.asStateFlow()

    fun recordAudioTrackPlayed(messageId: Long, audioUri: String, title: String? = null, artist: String? = null) {
        val entry = com.example.ui.components.AudioHistoryItem(
            messageId = messageId,
            title = title?.takeIf { it.isNotBlank() } ?: "Audio Message",
            artist = artist?.takeIf { it.isNotBlank() } ?: "Gemini Assistant",
            audioUri = audioUri
        )
        _recentAudioTracks.value = (listOf(entry) + _recentAudioTracks.value.filter { it.audioUri != audioUri }).take(5)
    }

    fun playMessageAudio(messageId: Long, audioUri: String, title: String? = null, artist: String? = null) {
        recordAudioTrackPlayed(messageId, audioUri, title, artist)
        if (_currentlyPlayingMessageId.value == messageId) {
            if (exoPlayer.isPlaying) {
                exoPlayer.pause()
            } else {
                exoPlayer.play()
            }
            return
        }

        stopMessageAudio()
        _currentlyPlayingMessageId.value = messageId
        val mediaItem = MediaItem.fromUri(Uri.parse(audioUri))
        exoPlayer.setMediaItem(mediaItem)
        exoPlayer.volume = if (_isAudioMuted.value) 0f else 1f
        exoPlayer.playbackParameters = PlaybackParameters(_playbackSpeed.value)
        exoPlayer.prepare()
        exoPlayer.play()
        startProgressTracker()
    }


    fun setPlaybackSpeed(speed: Float) {
        val snappedSpeed = ((speed * 4).toInt() / 4.0f).coerceIn(0.5f, 2.0f)
        _playbackSpeed.value = snappedSpeed
        exoPlayer.playbackParameters = PlaybackParameters(snappedSpeed)
    }


    fun stopMessageAudio() {
        exoPlayer.stop()
        _currentlyPlayingMessageId.value = null
        _isAudioTrackPlaying.value = false
        _playbackProgress.value = 0f
        _currentPositionMs.value = 0L
        _durationMs.value = 0L
        progressJob?.cancel()
    }

    fun seekMessageAudio(position: Float) {
        if (exoPlayer.duration > 0) {
            val seekTarget = ((position.coerceIn(0f, 1f)) * exoPlayer.duration).toLong()
            exoPlayer.seekTo(seekTarget)
            _currentPositionMs.value = seekTarget
            _playbackProgress.value = position.coerceIn(0f, 1f)
        }
    }

    fun toggleAudioMute() {
        val newMute = !_isAudioMuted.value
        _isAudioMuted.value = newMute
        exoPlayer.volume = if (newMute) 0f else 1f
    }

    fun skipMessageAudio(deltaMs: Long) {
        if (exoPlayer.duration > 0) {
            val target = (exoPlayer.currentPosition + deltaMs).coerceIn(0L, exoPlayer.duration)
            exoPlayer.seekTo(target)
            _currentPositionMs.value = target
            _playbackProgress.value = (target.toFloat() / exoPlayer.duration.toFloat()).coerceIn(0f, 1f)
        }
    }

    private var audioSleepTimerJob: kotlinx.coroutines.Job? = null
    private val _audioSleepTimerMinutes = MutableStateFlow<Int?>(null)
    val audioSleepTimerMinutes: StateFlow<Int?> = _audioSleepTimerMinutes.asStateFlow()

    fun setAudioSleepTimer(minutes: Int?) {
        audioSleepTimerJob?.cancel()
        _audioSleepTimerMinutes.value = minutes
        if (minutes != null && minutes > 0) {
            audioSleepTimerJob = viewModelScope.launch {
                kotlinx.coroutines.delay(minutes * 60 * 1000L)
                stopMessageAudio()
                _audioSleepTimerMinutes.value = null
            }
        }
    }

    private val _equalizerPalette = MutableStateFlow(
        try {
            com.example.ui.components.EqualizerPalette.valueOf(
                appPrefs.getString("equalizer_palette", com.example.ui.components.EqualizerPalette.ACCENT.name)
                    ?: com.example.ui.components.EqualizerPalette.ACCENT.name
            )
        } catch (_: Exception) {
            com.example.ui.components.EqualizerPalette.ACCENT
        }
    )
    val equalizerPalette: StateFlow<com.example.ui.components.EqualizerPalette> = _equalizerPalette.asStateFlow()

    private val _equalizerSensitivity = MutableStateFlow(
        appPrefs.getFloat("equalizer_sensitivity", 1.0f)
    )
    val equalizerSensitivity: StateFlow<Float> = _equalizerSensitivity.asStateFlow()

    fun setEqualizerCustomization(palette: com.example.ui.components.EqualizerPalette, sensitivity: Float) {
        val clampedSensitivity = sensitivity.coerceIn(0.5f, 2.0f)
        _equalizerPalette.value = palette
        _equalizerSensitivity.value = clampedSensitivity
        appPrefs.edit()
            .putString("equalizer_palette", palette.name)
            .putFloat("equalizer_sensitivity", clampedSensitivity)
            .apply()
    }

    fun toggleAudioPlayback() {
        if (_isAudioTrackPlaying.value) {
            exoPlayer.pause()
            val recent = _recentAudioTracks.value.firstOrNull()
            com.example.util.ReplyNotificationHelper.updatePlaybackNotification(
                getApplication(),
                isPlaying = false,
                trackTitle = recent?.title ?: "Gemini Audio Player",
                trackArtist = recent?.artist ?: "Gemini Assistant"
            )
        } else if (_currentlyPlayingMessageId.value != null) {
            exoPlayer.play()
            val recent = _recentAudioTracks.value.firstOrNull()
            com.example.util.ReplyNotificationHelper.updatePlaybackNotification(
                getApplication(),
                isPlaying = true,
                trackTitle = recent?.title ?: "Gemini Audio Player",
                trackArtist = recent?.artist ?: "Gemini Assistant"
            )
        } else if (_recentAudioTracks.value.isNotEmpty()) {
            val mostRecent = _recentAudioTracks.value.first()
            playMessageAudio(mostRecent.messageId, mostRecent.audioUri, mostRecent.title, mostRecent.artist)
            com.example.util.ReplyNotificationHelper.updatePlaybackNotification(
                getApplication(),
                isPlaying = true,
                trackTitle = mostRecent.title,
                trackArtist = mostRecent.artist
            )
        }
    }



    private val initialGeminiModelTier = com.example.util.GeminiModelTier.fromNameOrLabel(
        appPrefs.getString(
            com.example.util.AppSettingsManager.KEY_GEMINI_MODEL_TIER,
            com.example.util.GeminiModelTier.STANDARD.name
        )
    ).also { tier ->
        com.example.ai.GeminiRepository.onModelTierUpdated(tier)
    }

    private val _geminiModelTier = MutableStateFlow(initialGeminiModelTier)
    val geminiModelTier: StateFlow<com.example.util.GeminiModelTier> = _geminiModelTier.asStateFlow()

    private val _activeGeminiModelName = MutableStateFlow(
        com.example.ai.GeminiRepository.resolveModelNameForTier(initialGeminiModelTier)
    )
    val activeGeminiModelName: StateFlow<String> = _activeGeminiModelName.asStateFlow()

    val useGoogleSearch: StateFlow<Boolean> = com.example.util.AppSettingsManager.useGoogleSearch
    val useGoogleMaps: StateFlow<Boolean> = com.example.util.AppSettingsManager.useGoogleMaps

    fun setGeminiModelTier(tier: com.example.util.GeminiModelTier) {
        _geminiModelTier.value = tier
        val resolvedModel = geminiRepository.setModelTier(tier, getApplication())
        _activeGeminiModelName.value = resolvedModel
    }

    fun setGeminiModelTierByLabel(labelOrName: String) {
        val tier = com.example.util.GeminiModelTier.fromNameOrLabel(labelOrName)
        setGeminiModelTier(tier)
    }

    fun setUseGoogleSearch(enabled: Boolean) {
        com.example.util.AppSettingsManager.setUseGoogleSearch(getApplication(), enabled)
    }

    fun setUseGoogleMaps(enabled: Boolean) {
        com.example.util.AppSettingsManager.setUseGoogleMaps(getApplication(), enabled)
    }

    fun selectVoice(voice: String) {
        _selectedVoice.value = voice
        appPrefs.edit().putString("selected_voice", voice).apply()
    }

    fun testVoice(voice: String) {
        // StreamingVoicePlayer strictly plays Gemini model responses only; do not synthesize local status/test audio.
        streamingVoicePlayer.stop()
    }

    private val _defaultPersistenceEnabled = MutableStateFlow(appPrefs.getBoolean("default_persistence", true))
    val defaultPersistenceEnabled: StateFlow<Boolean> = _defaultPersistenceEnabled.asStateFlow()

    private val _preserveCacheAcrossSessions = MutableStateFlow(appPrefs.getBoolean("preserve_cache_across_sessions", true))
    val preserveCacheAcrossSessions: StateFlow<Boolean> = _preserveCacheAcrossSessions.asStateFlow()

    private val _heartbeatPingOnlyMode = MutableStateFlow(appPrefs.getBoolean("heartbeat_ping_only_mode", true))
    val heartbeatPingOnlyMode: StateFlow<Boolean> = _heartbeatPingOnlyMode.asStateFlow()

    // Hands-Free Voice Dictation & Custom Trigger Words
    private val _dictateTrigger = MutableStateFlow(
        appPrefs.getString("dictate_trigger", com.example.voice.AudioCommandSanitizer.DEFAULT_DICTATE_TRIGGER)
            ?: com.example.voice.AudioCommandSanitizer.DEFAULT_DICTATE_TRIGGER
    )
    val dictateTrigger: StateFlow<String> = _dictateTrigger.asStateFlow()

    private val _sendTrigger = MutableStateFlow(
        appPrefs.getString("send_trigger", com.example.voice.AudioCommandSanitizer.DEFAULT_SEND_TRIGGER)
            ?: com.example.voice.AudioCommandSanitizer.DEFAULT_SEND_TRIGGER
    )
    val sendTrigger: StateFlow<String> = _sendTrigger.asStateFlow()

    private val _heartbeatTrigger = MutableStateFlow(
        appPrefs.getString("heartbeat_trigger", com.example.voice.AudioCommandSanitizer.DEFAULT_HEARTBEAT_TRIGGER)
            ?: com.example.voice.AudioCommandSanitizer.DEFAULT_HEARTBEAT_TRIGGER
    )
    val heartbeatTrigger: StateFlow<String> = _heartbeatTrigger.asStateFlow()

    private val _isHandsFreeActive = MutableStateFlow(appPrefs.getBoolean("hands_free_active", false))
    val isHandsFreeActive: StateFlow<Boolean> = _isHandsFreeActive.asStateFlow()
    val isHandsFreeModeEnabled: StateFlow<Boolean>
        get() = isHandsFreeActive

    val handsFreeVoiceState: StateFlow<com.example.voice.HandsFreeVoiceState> = wakeWordManager.handsFreeState
    val wakeWordLogs: StateFlow<List<com.example.voice.WakeWordLogEntry>> = wakeWordManager.wakeWordLogs
    val isTextInputFocused: StateFlow<Boolean> = wakeWordManager.isTextInputFocused
    val hasExclusiveAudioFocus: StateFlow<Boolean> = wakeWordManager.hasAudioFocus
    val isUserVoiceTurn: StateFlow<Boolean> = wakeWordManager.isUserVoiceTurn

    private val _isInChatDictationActive = MutableStateFlow(false)
    val isInChatDictationActive: StateFlow<Boolean> = _isInChatDictationActive.asStateFlow()

    private val _isInternalDictationActive: MutableStateFlow<Boolean>
        get() = _isInChatDictationActive
    val isInternalDictationActive: StateFlow<Boolean>
        get() = isInChatDictationActive

    private val _dictationPreviewText = MutableStateFlow("")
    val dictationPreviewText: StateFlow<String> = _dictationPreviewText.asStateFlow()

    private val _isVoiceToTextInputActive = MutableStateFlow(false)
    val isVoiceToTextInputActive: StateFlow<Boolean> = _isVoiceToTextInputActive.asStateFlow()

    private val _voiceToTextLiveTranscript = MutableStateFlow("")
    val voiceToTextLiveTranscript: StateFlow<String> = _voiceToTextLiveTranscript.asStateFlow()

    var onVoiceToTextResultCallback: ((String) -> Unit)? = null
        private set
    var pendingVoiceToTextCallback: ((String) -> Unit)? = null
        private set

    val isChatTurnRecording: StateFlow<Boolean> = combine(
        wakeWordManager.isListening,
        wakeWordManager.engineState,
        wakeWordManager.handsFreeState,
        wakeWordManager.isUserVoiceTurn,
        _isInChatDictationActive
    ) { listening, engineState, hfState, userVoiceTurn, inChatDictating ->
        inChatDictating ||
            (listening && (engineState == WakeWordManagerState.ACTIVE_STREAMING || hfState == HandsFreeVoiceState.TRANSCRIBING)) ||
            (listening && userVoiceTurn)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = false
    )

    // Microphone Permission Verification & SpeechRecognizer Continuous Wake-Word Engine State
    private var permissionGrantedOverrideForTest: Boolean? = null

    private val _hasRecordAudioPermission = MutableStateFlow(
        androidx.core.content.ContextCompat.checkSelfPermission(
            application,
            android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    )
    val hasRecordAudioPermission: StateFlow<Boolean> = _hasRecordAudioPermission.asStateFlow()

    private val _requiresAudioPermission = MutableStateFlow(false)
    val requiresAudioPermission: StateFlow<Boolean> = _requiresAudioPermission.asStateFlow()

    private val _requiresNotificationPermission = MutableStateFlow(false)
    val requiresNotificationPermission: StateFlow<Boolean> = _requiresNotificationPermission.asStateFlow()

    private val _isPermissionGateDialogVisible = MutableStateFlow(false)
    val isPermissionGateDialogVisible: StateFlow<Boolean> = _isPermissionGateDialogVisible.asStateFlow()

    private val _missingPermissionsForDialog = MutableStateFlow<List<String>>(emptyList())
    val missingPermissionsForDialog: StateFlow<List<String>> = _missingPermissionsForDialog.asStateFlow()

    val voiceInteractionHistory: StateFlow<List<com.example.voice.VoiceInteractionLogEntry>> =
        com.example.voice.WakeWordRoutingEngine.voiceInteractionHistory

    private val _batteryOptimizationStatus = MutableStateFlow(
        com.example.voice.PermissionGuard.checkBatteryOptimization(application)
    )
    val batteryOptimizationStatus: StateFlow<com.example.voice.BatteryOptimizationStatus> =
        _batteryOptimizationStatus.asStateFlow()

    private val _isBatteryOptimizationBannerVisible = MutableStateFlow(
        _batteryOptimizationStatus.value.isRestricted
    )
    val isBatteryOptimizationBannerVisible: StateFlow<Boolean> =
        _isBatteryOptimizationBannerVisible.asStateFlow()

    private val _isBatteryOptimizationDialogVisible = MutableStateFlow(false)
    val isBatteryOptimizationDialogVisible: StateFlow<Boolean> =
        _isBatteryOptimizationDialogVisible.asStateFlow()

    private val _showNoChatsFoundDialog = MutableStateFlow(false)
    val showNoChatsFoundDialog: StateFlow<Boolean> = _showNoChatsFoundDialog.asStateFlow()

    private val _isEmptyStateTriggered = MutableStateFlow(false)
    val isEmptyStateTriggered: StateFlow<Boolean> = _isEmptyStateTriggered.asStateFlow()

    private val _noChatsFoundMessage = MutableStateFlow<String?>(null)
    val noChatsFoundMessage: StateFlow<String?> = _noChatsFoundMessage.asStateFlow()

    private val _pendingWakePhraseForNewChat = MutableStateFlow<String?>(null)
    val pendingWakePhraseForNewChat: StateFlow<String?> = _pendingWakePhraseForNewChat.asStateFlow()

    private val _pendingWakeQueryForNewChat = MutableStateFlow<String?>(null)
    val pendingWakeQueryForNewChat: StateFlow<String?> = _pendingWakeQueryForNewChat.asStateFlow()

    private var pendingWakeStartAfterPermission: Boolean = false
    private var pendingInChatDictationAfterPermission: Boolean = false
    private var lastPartialWakeMatchMs: Long = 0L

    private val _wakeRetriggerEventId = MutableStateFlow(0L)
    val wakeRetriggerEventId: StateFlow<Long> = _wakeRetriggerEventId.asStateFlow()

    private val _lastDispatchedVoicePrompt = MutableStateFlow<String?>(null)
    val lastDispatchedVoicePrompt: StateFlow<String?> = _lastDispatchedVoicePrompt.asStateFlow()

    // Pending wake-word trailing inquiry to auto-dispatch once when navigating into ChatDetailScreen
    private val _pendingWakeQuery = MutableStateFlow<String?>(null)
    val pendingWakeQuery: StateFlow<String?> = _pendingWakeQuery.asStateFlow()

    private val _hasWindowFocus = MutableStateFlow(true)
    val hasWindowFocus: StateFlow<Boolean> = _hasWindowFocus.asStateFlow()

    /**
     * Returns all non-deleted chats currently available in memory or persisted in Room.
     */
    fun getAvailableActiveChatsSync(): List<ChatSession> {
        val inMemory = allChats.value.filter { !it.isDeleted && it.id > 0L }
        if (inMemory.isNotEmpty()) return inMemory
        val managerChats = wakeWordManager.getActiveChats().filter { !it.isDeleted && it.id > 0L }
        if (managerChats.isNotEmpty()) return managerChats
        return runCatching {
            kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                repository.getAllChatsSync().filter { !it.isDeleted && it.id > 0L }
            }
        }.getOrDefault(emptyList())
    }

    /**
     * Surfaces a "No Chats Found" status banner and modal dialog to create a new chat whenever
     * any wake-word interaction (spoken, one-breath, background, or simulated) occurs on a clean
     * install or wiped database where zero chats exist.
     */
    fun triggerNoChatsFoundEmptyState(
        matchedPhrase: String,
        initialQuery: String? = null,
        source: String = "wake_word"
    ) {
        val cleanPhrase = matchedPhrase.trim().ifBlank {
            customWakeWordPhrase.value.ifBlank { "Hey Gemini" }
        }
        val cleanQuery = sanitizeValidWakeQuery(initialQuery)
        _pendingWakePhraseForNewChat.value = cleanPhrase
        _pendingWakeQueryForNewChat.value = cleanQuery
        val bannerMsg =
            "No Chats Found — Wake word \"$cleanPhrase\" detected, but no chat sessions exist yet. Create a chat to continue."
        _noChatsFoundMessage.value = bannerMsg
        _showNoChatsFoundDialog.value = true
        _isEmptyStateTriggered.value = true
        _pendingWakeQuery.value = null
        _currentDraftText.value = ""
        _isWakeHandoffInProgress.value = false
        _isNavigatingViaVoiceCommand.value = false
        awaitingVoiceNavigationCommitRoute = null
        wakeWordManager.setUserVoiceTurn(false)
        com.example.voice.WakeWordVoiceService.resumeAfterInternalDictationInMemory()
        if (_isHandsFreeActive.value && !_isSleepMode.value) {
            speechRecognitionCoordinator.setProcessingState(false)
            speechRecognitionCoordinator.setIntentionallyPaused(false)
        }
        wakeWordManager.setStatusMessage(bannerMsg)
        speechRecognitionCoordinator.recordTrace(
            stage = "WAKE_WORD_EMPTY_STATE_NO_CHATS",
            details = "source=$source phrase=\"$cleanPhrase\" query=\"${cleanQuery.orEmpty()}\" -> surfaced No Chats Found dialog and status banner"
        )
        com.example.voice.WakeWordRoutingEngine.recordVoiceInteraction(
            context = getApplication(),
            detectedWakePhrase = cleanPhrase,
            rawTranscript = listOfNotNull(cleanPhrase, cleanQuery).joinToString(" ").trim(),
            followUpQuery = cleanQuery,
            confidenceScore = 0.85f,
            acousticRmsDb = 42.0f,
            routingOutcome = com.example.voice.VoiceRoutingOutcome.EMPTY_STATE_BLOCKED,
            targetChatId = null,
            targetChatTitle = null,
            routingDetail = "Blocked ($source): No active chats found in database; surfaced Create New Chat dialog."
        )
    }

    /**
     * Checks whether the chat list is empty or whether [targetChatId] is null, `<= 0L`, or missing
     * from the active chat list.
     */
    fun isChatListEmptyOrInvalidTarget(targetChatId: Long? = null): Boolean {
        val chats = getAvailableActiveChatsSync()
        if (chats.isEmpty()) return true
        if (targetChatId != null) {
            return targetChatId <= 0L || chats.none { it.id == targetChatId }
        }
        return false
    }

    /**
     * Guard in [MainViewModel] that checks if the chat list is empty or if [targetChatId] is
     * null/invalid/missing. If empty or invalid, triggers the Empty State UI (`isEmptyStateTriggered`
     * + `showNoChatsFoundDialog`) instead of attempting to navigate to a null or invalid chat ID.
     */
    fun guardChatNavigationOrTriggerEmptyState(
        targetChatId: Long? = null,
        matchedPhrase: String = "Open Chat",
        initialQuery: String? = null,
        onValidChat: (Long) -> Unit = {}
    ): Boolean {
        val availableChats = getAvailableActiveChatsSync()
        if (availableChats.isEmpty()) {
            triggerNoChatsFoundEmptyState(
                matchedPhrase = matchedPhrase,
                initialQuery = initialQuery,
                source = "empty_chat_list_navigation_guard"
            )
            return false
        }
        val resolvedChat = if (targetChatId != null) {
            availableChats.firstOrNull { it.id == targetChatId }
        } else {
            val currentId = _currentChatId.value
            availableChats.firstOrNull { it.id == currentId }
                ?: availableChats.firstOrNull { it.isDefaultWakeChat }
                ?: availableChats.firstOrNull()
        }
        if (resolvedChat == null || resolvedChat.id <= 0L) {
            triggerNoChatsFoundEmptyState(
                matchedPhrase = matchedPhrase,
                initialQuery = initialQuery,
                source = "invalid_chat_id_navigation_guard"
            )
            return false
        }
        _isEmptyStateTriggered.value = false
        selectChat(resolvedChat.id)
        onValidChat(resolvedChat.id)
        return true
    }

    fun dismissNoChatsFoundDialog() {
        _showNoChatsFoundDialog.value = false
    }

    fun clearNoChatsFoundState() {
        _showNoChatsFoundDialog.value = false
        _isEmptyStateTriggered.value = false
        _noChatsFoundMessage.value = null
        _pendingWakePhraseForNewChat.value = null
        _pendingWakeQueryForNewChat.value = null
    }

    /**
     * Creates a new default [ChatSession] directly from the "No Chats Found" wake-word modal dialog
     * or banner, clears the empty-state prompt, selects the newly created chat, and dispatches any
     * pending spoken wake query.
     */
    fun createFirstChatFromEmptyWakeState(
        title: String = "Gemini Assistant",
        wakePhrase: String? = null,
        onCreated: (Long) -> Unit = {}
    ) {
        val resolvedPhrase = (wakePhrase ?: _pendingWakePhraseForNewChat.value ?: customWakeWordPhrase.value)
            .trim()
            .ifBlank { "Hey Gemini" }
        val resolvedTitle = title.trim().ifBlank { "Gemini Assistant" }
        val pendingQuery = _pendingWakeQueryForNewChat.value
        clearNoChatsFoundState()
        val newSession = ChatSession(
            title = resolvedTitle,
            wakeWord = resolvedPhrase,
            systemInstruction = "You are Gemini, an intelligent and helpful AI assistant.",
            themeColorHex = "#38BDF8",
            iconName = "Sparkles",
            isDefaultWakeChat = true,
            isPersistent = _defaultPersistenceEnabled.value
        )
        saveChat(newSession) { createdId ->
            if (createdId > 0L) {
                selectChat(createdId)
                onCreated(createdId)
                if (!pendingQuery.isNullOrBlank()) {
                    sendMessage(
                        chatId = createdId,
                        text = pendingQuery,
                        triggeredByWakeWord = true
                    )
                }
            }
        }
    }

    /**
     * Sanitizes a voice or wake query payload: discards `null`, empty, blank, legacy placeholder,
     * pure wake-word trigger, or any query shorter than 2 characters (`length < 2`).
     */
    fun sanitizeValidWakeQuery(query: String?): String? {
        val cleaned = query?.trim()
            ?.takeIf {
                it.length >= 2 &&
                    it.isNotBlank() &&
                    !ChatMessage.isLegacyAudioPlaceholder(it) &&
                    !com.example.voice.AudioCommandSanitizer.isPureWakeWordTrigger(it)
            }
        return cleaned
    }

    fun setPendingWakeQuery(query: String?) {
        val cleaned = sanitizeValidWakeQuery(query)
        _pendingWakeQuery.value = cleaned
        _currentDraftText.value = ""
    }

    fun consumePendingWakeQuery(): String? {
        val current = _pendingWakeQuery.value
        _pendingWakeQuery.value = null
        _currentDraftText.value = ""
        return sanitizeValidWakeQuery(current)
    }

    /**
     * Immediately clears [_pendingWakeQuery] and any unsolicited wake conversation summary
     * when entering ChatScreen so it cannot auto-submit or generate unsolicited summary overlays.
     */
    fun onEnterChatScreen(chatId: Long? = _currentChatId.value) {
        _isChatOptionsDrawerOpen.value = false
        _pendingWakeQuery.value = null
        _currentDraftText.value = ""
        _wakeConversationSummary.value = null
        if (chatId != null && chatId > 0L) {
            val latestMsgTs = allMessages.value
                .asSequence()
                .filter { it.chatId == chatId && !it.isDeleted }
                .maxOfOrNull { it.timestamp } ?: 0L
            com.example.util.AppSettingsManager.markChatRead(
                getApplication(),
                chatId,
                maxOf(System.currentTimeMillis(), latestMsgTs)
            )
            loadAdventureStateForChat(chatId)
        }
        if (shouldMaintainContinuousChatDictation() &&
            !_isWakeHandoffInProgress.value &&
            !speechRecognitionCoordinator.hasPendingWakeHandoffSettle
        ) {
            rearmHandsFreeListeningIfEligible(reason = "enter_chat_screen_hands_free")
        }
    }

    internal fun setPermissionGrantedOverrideForTest(granted: Boolean?) {
        permissionGrantedOverrideForTest = granted
        if (granted != null) {
            _hasRecordAudioPermission.value = granted
        }
    }

    /**
     * Checks whether Manifest.permission.RECORD_AUDIO is currently granted.
     */
    fun checkRecordAudioPermission(): Boolean {
        val override = permissionGrantedOverrideForTest
        val granted = override ?: (
            androidx.core.content.ContextCompat.checkSelfPermission(
                getApplication(),
                android.Manifest.permission.RECORD_AUDIO
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        )
        _hasRecordAudioPermission.value = granted
        return granted
    }

    /**
     * Checks whether Manifest.permission.POST_NOTIFICATIONS is granted (required on Android 13 / API 33+
     * before promoting a foreground service notification).
     */
    fun checkPostNotificationsPermission(): Boolean {
        val override = permissionGrantedOverrideForTest
        if (override != null) return override
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) return true
        return androidx.core.content.ContextCompat.checkSelfPermission(
            getApplication(),
            android.Manifest.permission.POST_NOTIFICATIONS
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    /**
     * Returns true only when both `RECORD_AUDIO` and `POST_NOTIFICATIONS` (API 33+) are granted.
     */
    fun hasAllForegroundVoicePermissions(): Boolean {
        return checkRecordAudioPermission() && checkPostNotificationsPermission()
    }

    /**
     * Emits runtime permission request flags and shows the in-app permission request dialog
     * for any missing `RECORD_AUDIO` or `POST_NOTIFICATIONS` permissions so the UI can prompt
     * the user without crashing the service.
     */
    fun requestMissingVoicePermissions() {
        val missing = buildList {
            if (!checkRecordAudioPermission()) {
                _requiresAudioPermission.value = true
                add(android.Manifest.permission.RECORD_AUDIO)
            }
            if (!checkPostNotificationsPermission()) {
                _requiresNotificationPermission.value = true
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                    add(android.Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
        if (missing.isNotEmpty()) {
            triggerPermissionGateDialog(missing, reason = "request_missing_voice_permissions")
        }
    }

    /**
     * Triggers the in-app Permission Gate rationale dialog listing the missing permissions.
     */
    fun triggerPermissionGateDialog(
        missingPermissions: List<String>,
        reason: String = "permission_gate"
    ) {
        val resolvedMissing = missingPermissions.ifEmpty {
            com.example.voice.PermissionGuard.getMissingPermissions(getApplication())
        }
        _missingPermissionsForDialog.value = resolvedMissing
        _isPermissionGateDialogVisible.value = true
        if (android.Manifest.permission.RECORD_AUDIO in resolvedMissing) {
            _requiresAudioPermission.value = true
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
            android.Manifest.permission.POST_NOTIFICATIONS in resolvedMissing
        ) {
            _requiresNotificationPermission.value = true
        }
        speechRecognitionCoordinator.recordTrace(
            stage = "PERMISSION_GATE_DIALOG_SHOWN",
            details = "reason=$reason missing=${resolvedMissing.joinToString(",")}"
        )
    }

    fun dismissPermissionGateDialog() {
        _isPermissionGateDialogVisible.value = false
    }

    /**
     * Evaluates whether system battery savers or battery optimizations are restricting
     * background wake-word listening via [com.example.voice.PermissionGuard].
     */
    fun refreshBatteryOptimizationStatus(showDialogIfRestricted: Boolean = false): com.example.voice.BatteryOptimizationStatus {
        val status = com.example.voice.PermissionGuard.checkBatteryOptimization(getApplication())
        _batteryOptimizationStatus.value = status
        _isBatteryOptimizationBannerVisible.value = status.isRestricted
        if (status.isRestricted && showDialogIfRestricted) {
            _isBatteryOptimizationDialogVisible.value = true
        } else if (!status.isRestricted) {
            _isBatteryOptimizationDialogVisible.value = false
        }
        return status
    }

    fun triggerBatteryOptimizationAlert(
        status: com.example.voice.BatteryOptimizationStatus = com.example.voice.PermissionGuard.checkBatteryOptimization(getApplication()),
        showDialog: Boolean = true
    ) {
        _batteryOptimizationStatus.value = status
        if (status.isRestricted) {
            _isBatteryOptimizationBannerVisible.value = true
            if (showDialog) {
                _isBatteryOptimizationDialogVisible.value = true
            }
            speechRecognitionCoordinator.recordTrace(
                stage = "BATTERY_OPTIMIZATION_RESTRICTED_ALERT",
                details = status.statusSummary
            )
        }
    }

    fun dismissBatteryOptimizationDialog() {
        _isBatteryOptimizationDialogVisible.value = false
    }

    fun dismissBatteryOptimizationBanner() {
        _isBatteryOptimizationBannerVisible.value = false
    }

    fun openBatteryOptimizationSettings(): Boolean {
        _isBatteryOptimizationDialogVisible.value = false
        return com.example.voice.PermissionGuard.openBatteryOptimizationSettings(getApplication())
    }

    fun clearVoiceInteractionHistory() {
        com.example.voice.WakeWordRoutingEngine.clearVoiceInteractionHistory(getApplication())
        wakeWordManager.clearWakeWordLogs()
    }

    /**
     * Permission-gate utility in [MainViewModel] that verifies `RECORD_AUDIO` and
     * `POST_NOTIFICATIONS` permissions via [com.example.voice.PermissionGuard] before initiating
     * any service startup or intent routing. If missing, prevents execution and triggers the
     * in-app permission request dialog.
     */
    fun verifyPermissionsBeforeServiceOrRouting(
        reason: String = "wake_service_or_routing",
        action: () -> Unit = {}
    ): Boolean {
        if (!hasAllForegroundVoicePermissions()) {
            requestMissingVoicePermissions()
            com.example.voice.WakeWordRoutingEngine.recordVoiceInteraction(
                context = getApplication(),
                detectedWakePhrase = customWakeWordPhrase.value.ifBlank { "Hey Gemini" },
                rawTranscript = customWakeWordPhrase.value.ifBlank { "Hey Gemini" },
                followUpQuery = null,
                confidenceScore = 0.0f,
                acousticRmsDb = 0.0f,
                routingOutcome = com.example.voice.VoiceRoutingOutcome.PERMISSION_BLOCKED,
                targetChatId = null,
                targetChatTitle = null,
                routingDetail = "Blocked ($reason): Missing required runtime permissions."
            )
            return false
        }
        return com.example.voice.PermissionGuard.guardServiceActivation(
            context = getApplication(),
            reason = reason,
            onMissingPermissions = { missing ->
                triggerPermissionGateDialog(missing, reason = reason)
            },
            action = action
        )
    }

    fun consumeNotificationPermissionRequest() {
        _requiresNotificationPermission.value = false
    }

    /**
     * Verifies RECORD_AUDIO permission before starting continuous wake-word listening or voice capture.
     * Emits requiresAudioPermission = true if permission must be requested from the UI.
     */
    fun ensureMicrophonePermission(startWakeListeningWhenGranted: Boolean = true): Boolean {
        return if (checkRecordAudioPermission()) {
            _requiresAudioPermission.value = false
            true
        } else {
            pendingWakeStartAfterPermission = startWakeListeningWhenGranted
            _requiresAudioPermission.value = true
            wakeWordManager.setStatusMessage("Microphone permission required for wake-word listening")
            false
        }
    }

    fun consumeAudioPermissionRequest() {
        _requiresAudioPermission.value = false
    }

    /**
     * Handles the runtime RECORD_AUDIO permission result from the Activity/Compose launcher.
     * Automatically invokes `speechRecognitionCoordinator.startListening()` when granted so
     * the user never needs to tap the radar toggle or mic button a second time.
     */
    fun onAudioPermissionResult(granted: Boolean) {
        if (permissionGrantedOverrideForTest != null) {
            permissionGrantedOverrideForTest = granted
        }
        _hasRecordAudioPermission.value = granted
        _requiresAudioPermission.value = false
        if (granted) {
            // Returning from the system permission dialog restores foreground window focus
            _hasWindowFocus.value = true
            speechRecognitionCoordinator.setWindowFocused(true)
            wakeWordManager.setWindowFocused(true)

            val shouldStartInChat = pendingInChatDictationAfterPermission
            pendingInChatDictationAfterPermission = false
            val pendingVtt = pendingVoiceToTextCallback
            pendingVoiceToTextCallback = null
            val shouldStartWake = pendingWakeStartAfterPermission || _isHandsFreeActive.value
            pendingWakeStartAfterPermission = false

            if (pendingVtt != null && !_isHandsFreeActive.value) {
                startVoiceToTextInput(pendingVtt)
            } else if (shouldStartInChat) {
                if (!_isInChatDictationActive.value) {
                    toggleInChatDictation()
                } else {
                    speechRecognitionCoordinator.startListening(userInitiated = true)
                }
            } else if (shouldStartWake) {
                audioRecorder.setIntentionallyPaused(false)
                speechRecognitionCoordinator.setIntentionallyPaused(false)
                com.example.voice.WakeWordVoiceService.resumeAfterInternalDictationInMemory()
                com.example.voice.WakeWordVoiceService.setIntentionallyPaused(false)
                if (_isHandsFreeActive.value && !_isSleepMode.value && !lowPowerModeEnabled.value) {
                    com.example.voice.WakeWordVoiceService.startServiceSafely(
                        context = getApplication(),
                        action = com.example.voice.WakeWordVoiceService.ACTION_START_VOICE_SERVICE
                    )
                }
                if (!lowPowerModeEnabled.value) {
                    startContinuousWakeWordListening(userInitiated = true)
                }
            }
        } else {
            pendingWakeStartAfterPermission = false
            pendingInChatDictationAfterPermission = false
            pendingVoiceToTextCallback = null
            _isVoiceToTextInputActive.value = false
            stopContinuousWakeWordListening()
            wakeWordManager.setStatusMessage("Microphone permission denied — wake-word listening disabled")
        }
    }

    /**
     * Builds the RecognizerIntent for continuous wake-word and hands-free speech recognition.
     * Uses explicit 3000ms/3000ms/5000ms timeout overrides and LANGUAGE_MODEL_FREE_FORM to prevent mid-sentence cutoff.
     */
    fun createWakeRecognizerIntent(): android.content.Intent {
        val intent = android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        return WakeWordManager.configureRecognizerIntent(
            intent = intent,
            callingPackage = getApplication<Application>().packageName
        )
    }

    /**
     * Dedicated coordinator managing SpeechRecognizer lifecycle, >=1500ms debounced restarts,
     * idle timeout cutoff on ERROR_NO_MATCH (7) / ERROR_SPEECH_TIMEOUT (6),
     * isIntentionallyPaused / sleep / processing guards, and temporary AudioManager.STREAM_SYSTEM muting.
     */
    val speechRecognitionCoordinator: com.example.voice.SpeechRecognitionCoordinator = com.example.voice.SpeechRecognitionCoordinator(
        context = application,
        scope = viewModelScope,
        hasRecordAudioPermission = { checkRecordAudioPermission() },
        hasActiveWindowFocus = { _hasWindowFocus.value },
        isContinuousModeEnabled = { _isHandsFreeActive.value && !lowPowerModeEnabled.value },
        isPassiveWakeListeningEnabled = {
            _isHandsFreeActive.value &&
                !lowPowerModeEnabled.value &&
                !_isSleepMode.value
        },
        shouldKeepContinuousChatDictation = {
            shouldMaintainContinuousChatDictation()
        },
        autoStartOnWindowFocus = true,
        isExternalGuardBlocked = {
            isOrionVoicePlaying.value ||
                textToSpeechManager.isSpeaking.value ||
                textToSpeechManager.hasPendingSettlingDelay
        },
        onPrepareHardwareBeforeStart = {
            wakeWordManager.isExternalSpeechRecognizerActive = true
            com.example.voice.WakeWordVoiceService.isForegroundCoordinatorOwningMic = true
            releaseAllNativeAudioRecordTracksForSpeechRecognizer()
        },
        onReadyStateChanged = { listening, status ->
            wakeWordManager.updateExternalListeningState(
                listening = listening,
                status = status
            )
            if (listening && speechRecognitionCoordinator.isInChatDictationMode && !_isVoiceToTextInputActive.value && !_isInternalDictationActive.value) {
                _isInternalDictationActive.value = true
            }
            if (listening && (speechRecognitionCoordinator.isInChatDictationMode || _isInternalDictationActive.value)) {
                notifyWakeHandoffMicOpened()
            }
        },
        onStatusMessage = { msg ->
            wakeWordManager.setStatusMessage(msg)
        },
        onRmsChangedCallback = { normalizedRms ->
            wakeWordManager.updateExternalRmsDb(normalizedRms)
        },
        onAudioBufferReceived = { buffer ->
            wakeWordManager.appendPreRollPcm(buffer, buffer.size)
        },
        onPartialTranscripts = { matches ->
            processSpeechRecognizerResults(matches, isFinal = false)
        },
        onFinalTranscripts = { matches ->
            val wasManual = isManualDictationOverrideActive
            _currentDraftText.value = ""
            val handled = processSpeechRecognizerResults(matches, isFinal = true)
            if (!wasManual ||
                com.example.util.AppSettingsManager.isAutoSendAfterManualMicDictationEnabled(application) ||
                !hasPendingManualMicDraftEdit
            ) {
                _currentDraftText.value = ""
            }
            handled
        },
        onInsufficientPermissions = {
            _hasRecordAudioPermission.value = false
            _requiresAudioPermission.value = true
            isManualDictationOverrideActive = false
            speechRecognitionCoordinator.setManualHoldActive(false, "insufficient_permissions")
            _isInChatDictationActive.value = false
            speechRecognitionCoordinator.setInChatDictationMode(false)
        },
        onDictationModeExited = {
            try {
                val wasUiDictating = _isInChatDictationActive.value
                isManualDictationOverrideActive = false
                speechRecognitionCoordinator.setManualHoldActive(false, "dictation_mode_exited")
                _isInChatDictationActive.value = false
                _dictationPreviewText.value = ""
                if (wasUiDictating) {
                    wakeWordManager.setUserVoiceTurn(false)
                }
                if (_isVoiceToTextInputActive.value) {
                    _isVoiceToTextInputActive.value = false
                    _voiceToTextLiveTranscript.value = ""
                    onVoiceToTextResultCallback = null
                    wakeWordManager.setUserVoiceTurn(false)
                }
            } finally {
                com.example.util.ReplyNotificationHelper.dismissDictationSilencePromptNotification(application)
                resumePassiveWakeLoopAfterTurnFinally("dictation_mode_exited")
            }
        },
        onDictationErrorClientPartialStaged = { partial ->
            val trimmed = partial.trim()
            if (trimmed.isNotEmpty()) {
                _currentDraftText.value = trimmed
            }
        },
        dictationSilenceThresholdMsProvider = {
            com.example.util.AppSettingsManager.getDictationSilenceThresholdSec(application) * 1000L
        },
        onDictationSilencePromptChanged = { active, thresholdMs ->
            if (active) {
                val thresholdSec = (thresholdMs / 1000L).toInt().coerceAtLeast(1)
                val hasDraft = _dictationPreviewText.value.isNotBlank() || _currentDraftText.value.isNotBlank()
                com.example.util.ReplyNotificationHelper.notifyDictationSilencePrompt(
                    context = application,
                    thresholdSec = thresholdSec,
                    chatId = _currentChatId.value,
                    chatTitle = currentChat.value?.title,
                    hasDraftText = hasDraft
                )
            } else {
                com.example.util.ReplyNotificationHelper.dismissDictationSilencePromptNotification(application)
            }
        },
        onSilenceTimeoutDuringVoiceTurn = {
            if (speechRecognitionCoordinator.isInChatDictationMode) {
                return@SpeechRecognitionCoordinator
            }
            try {
                if (_isInChatDictationActive.value) {
                    val pendingDictation = _dictationPreviewText.value.trim()
                        .ifBlank { _currentDraftText.value.trim() }
                        .ifBlank { wakeWordManager.lastHeardText.value.trim() }
                    _isInChatDictationActive.value = false
                    _dictationPreviewText.value = ""
                    speechRecognitionCoordinator.setInChatDictationMode(false, forceClearWakeLatch = true)
                    wakeWordManager.setUserVoiceTurn(false)
                    _currentDraftText.value = ""
                    wakeWordManager.clearLastHeardText()
                    if (pendingDictation.isNotBlank()) {
                        val activeWakeWords = (
                            allChats.value.mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
                                wakeWordManager.getActiveChats().mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
                                allWakeWords.value.filter { it.isEnabled }.map { it.phrase }
                            ).distinct()
                        val (_, scrubbed) = com.example.voice.SpeechRecognitionCoordinator.extractWakeTriggeredTranscript(
                            rawTranscript = pendingDictation,
                            customWakeWords = activeWakeWords
                        )
                        val cleanPrompt = sanitizeValidWakeQuery(scrubbed.trim().ifBlank { pendingDictation })
                        if (cleanPrompt != null &&
                            !com.example.voice.AudioCommandSanitizer.isSystemOrCommandStatusString(
                                text = cleanPrompt,
                                dictateTrigger = _dictateTrigger.value,
                                sendTrigger = _sendTrigger.value,
                                heartbeatTrigger = _heartbeatTrigger.value
                            )
                        ) {
                            _lastDispatchedVoicePrompt.value = cleanPrompt
                            webLinkHistoryManager.recordVoiceCommand(
                                commandType = VoiceCommandType.DICTATE,
                                triggerPhrase = "In-Chat Mic Dictation",
                                recognizedTranscript = cleanPrompt,
                                chatTitle = currentChat.value?.title
                            )
                            if (!executeInChatVoiceActionCommand(cleanPrompt, _currentChatId.value)) {
                                sendMessage(text = cleanPrompt, triggeredByWakeWord = true)
                            }
                        }
                    }
                }
                if (isUserVoiceTurn.value) {
                    wakeWordManager.setUserVoiceTurn(false)
                }
            } finally {
                resumePassiveWakeLoopAfterTurnFinally("silence_timeout_during_voice_turn")
            }
        },
        onIdleThresholdReached = {
            if (!speechRecognitionCoordinator.isActivelyOwningForegroundMic &&
                !com.example.voice.WakeWordVoiceService.isExternalSpeechRecognizerActive.value &&
                !shouldMaintainContinuousChatDictation()
            ) {
                wakeWordManager.isExternalSpeechRecognizerActive = false
                com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
                if (_isHandsFreeActive.value &&
                    !_isSleepMode.value &&
                    !lowPowerModeEnabled.value &&
                    !android.speech.SpeechRecognizer.isRecognitionAvailable(application)
                ) {
                    speechRecognitionCoordinator.setIntentionallyPaused(false)
                    wakeWordManager.startContinuousListening(forceActiveTurn = false)
                }
            }
        },
        onFallbackToPcmRequested = {
            if (!speechRecognitionCoordinator.isActivelyOwningForegroundMic &&
                !com.example.voice.WakeWordVoiceService.isExternalSpeechRecognizerActive.value &&
                !shouldMaintainContinuousChatDictation()
            ) {
                wakeWordManager.isExternalSpeechRecognizerActive = false
                com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
                wakeWordManager.startContinuousListening(forceActiveTurn = isUserVoiceTurn.value)
            }
        },
        onBargeInSpeechDetected = {
            if (textToSpeechManager.isSpeaking.value || textToSpeechManager.hasPendingSettlingDelay) {
                textToSpeechManager.bargeInAndStop()
            }
            if (streamingVoicePlayer.isPlaying.value) {
                streamingVoicePlayer.stop()
            }
        },
        activeWakeWordsProvider = {
            (
                allChats.value.mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
                    wakeWordManager.getActiveChats().mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
                    allWakeWords.value.filter { it.isEnabled }.map { it.phrase }
                ).distinct()
        },
        onOneBreathWakeQueryFinalized = { matchedWake, strippedPrompt ->
            handleOneBreathWakeQueryDispatch(matchedWake, strippedPrompt)
        },
        onDiagnosticTrace = { stage, details ->
            wakeWordManager.appendDiagnosticTraceLog(stage, details)
        }
    )

    val isDictationSilencePromptActive: StateFlow<Boolean> =
        speechRecognitionCoordinator.isDictationSilencePromptActive

    val isManualHoldActive: StateFlow<Boolean>
        get() = speechRecognitionCoordinator.isManualHoldActiveFlow

    val autoSendAfterManualMicDictation: StateFlow<Boolean> =
        com.example.util.AppSettingsManager.autoSendAfterManualMicDictationState

    fun setAutoSendAfterManualMicDictation(enabled: Boolean) {
        com.example.util.AppSettingsManager.setAutoSendAfterManualMicDictationEnabled(getApplication(), enabled)
    }

    fun setManualHoldActive(active: Boolean, reason: String = "ui_manual_hold") {
        speechRecognitionCoordinator.setManualHoldActive(active, reason)
    }

    private val _restoredChatSnackbarEvent = MutableStateFlow<RestoredChatSnackbarEvent?>(null)
    val restoredChatSnackbarEvent: StateFlow<RestoredChatSnackbarEvent?> = _restoredChatSnackbarEvent.asStateFlow()

    @Volatile
    private var idleComposerLatchedChatId: Long? = null

    @Volatile
    private var hasPendingManualMicDraftEdit: Boolean = false

    fun emitRestoredChatSnackbar(chatId: Long, chatTitle: String) {
        if (chatId <= 0L) return
        val resolvedTitle = chatTitle.trim().ifBlank { "Restored Chat" }
        _restoredChatSnackbarEvent.value = RestoredChatSnackbarEvent(
            chatId = chatId,
            chatTitle = resolvedTitle
        )
    }

    fun consumeRestoredChatSnackbarEvent() {
        _restoredChatSnackbarEvent.value = null
    }

    /**
     * Invoked when the user taps the optional "Open Chat" Snackbar button after restoring a chat:
     * Opens the restored chat in idle composer mode with the microphone strictly OFF until explicitly tapped.
     */
    fun openRestoredChatInIdleComposerMode(chatId: Long) {
        if (chatId <= 0L) return
        consumeRestoredChatSnackbarEvent()
        idleComposerLatchedChatId = chatId
        uiMicDebounceJob?.cancel()
        uiMicDebounceJob = null
        isManualDictationOverrideActive = false
        speechRecognitionCoordinator.setManualHoldActive(false, "open_restored_chat_idle")
        _isInChatDictationActive.value = false
        _dictationPreviewText.value = ""
        wakeWordManager.setUserVoiceTurn(false)
        speechRecognitionCoordinator.setInChatDictationMode(false, forceClearWakeLatch = true)
        speechRecognitionCoordinator.stopListening(markIntentionallyPaused = true)
        wakeWordManager.isExternalSpeechRecognizerActive = false
        com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
        selectChat(chatId)
        navigateToScreen(com.example.Screen.ChatDetail(chatId))
    }

    val dictationSilenceThresholdSec: StateFlow<Int> =
        com.example.util.AppSettingsManager.dictationSilenceThresholdSecState

    fun setDictationSilenceThresholdSec(seconds: Int) {
        com.example.util.AppSettingsManager.setDictationSilenceThresholdSec(getApplication(), seconds)
        speechRecognitionCoordinator.refreshDictationSilenceThresholdConfig()
    }

    fun onComposerManualInputDuringDictation() {
        speechRecognitionCoordinator.notifyManualComposerActivityDuringDictation()
    }

    /**
     * Quick action invoked from the inline dictation silence prompt ("Stop Mic"):
     * Stops active dictation cleanly without auto-sending any draft text and preserves any spoken
     * transcript in `_currentDraftText` so the user can review, edit, or stop cleanly.
     */
    fun stopDictationFromSilencePrompt(): String {
        val preserved = speechRecognitionCoordinator.buildCombinedDictationTranscript(
            _dictationPreviewText.value.trim().ifBlank { null }
        ).trim()
        com.example.util.ReplyNotificationHelper.dismissDictationSilencePromptNotification(getApplication())
        uiMicDebounceJob?.cancel()
        uiMicDebounceJob = null
        isManualDictationOverrideActive = false
        speechRecognitionCoordinator.setManualHoldActive(false, "silence_prompt_stop")
        _isInChatDictationActive.value = false
        _dictationPreviewText.value = ""
        if (preserved.isNotBlank()) {
            hasPendingManualMicDraftEdit = true
            _currentDraftText.value = preserved
        }
        wakeWordManager.setUserVoiceTurn(false)
        speechRecognitionCoordinator.setInChatDictationMode(false, forceClearWakeLatch = true)
        speechRecognitionCoordinator.stopListening(markIntentionallyPaused = true)
        wakeWordManager.isExternalSpeechRecognizerActive = false
        com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
        return preserved
    }

    /**
     * Quick action invoked from the inline dictation silence prompt ("Send"):
     * Stops active dictation and dispatches the current draft / accumulated transcript immediately.
     */
    fun sendDictationFromSilencePrompt(manualText: String = ""): Boolean {
        val combinedFromCoordinator = speechRecognitionCoordinator.buildCombinedDictationTranscript(
            _dictationPreviewText.value.trim().ifBlank { null }
        ).trim()
        val rawToSend = manualText.trim()
            .ifBlank { combinedFromCoordinator }
            .ifBlank { _dictationPreviewText.value.trim() }
            .ifBlank { _currentDraftText.value.trim() }
        com.example.util.ReplyNotificationHelper.dismissDictationSilencePromptNotification(getApplication())
        uiMicDebounceJob?.cancel()
        uiMicDebounceJob = null
        isManualDictationOverrideActive = false
        hasPendingManualMicDraftEdit = false
        speechRecognitionCoordinator.setManualHoldActive(false, "silence_prompt_send")
        _isInChatDictationActive.value = false
        _dictationPreviewText.value = ""
        _currentDraftText.value = ""
        wakeWordManager.clearLastHeardText()
        wakeWordManager.setUserVoiceTurn(false)
        speechRecognitionCoordinator.setInChatDictationMode(false, forceClearWakeLatch = true)
        speechRecognitionCoordinator.stopListening(markIntentionallyPaused = !_isHandsFreeActive.value)
        if (rawToSend.isBlank()) {
            if (_isHandsFreeActive.value) {
                rearmHandsFreeListeningIfEligible(reason = "silence_prompt_send_empty_resume")
            }
            return false
        }
        val activeWakeWords = (
            allChats.value.mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
                wakeWordManager.getActiveChats().mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
                allWakeWords.value.filter { it.isEnabled }.map { it.phrase }
            ).distinct()
        val (_, scrubbed) = com.example.voice.SpeechRecognitionCoordinator.extractWakeTriggeredTranscript(
            rawTranscript = rawToSend,
            customWakeWords = activeWakeWords
        )
        val cleanPrompt = sanitizeValidWakeQuery(scrubbed.trim().ifBlank { rawToSend }) ?: rawToSend
        _lastDispatchedVoicePrompt.value = cleanPrompt
        if (!executeInChatVoiceActionCommand(cleanPrompt, _currentChatId.value)) {
            sendMessage(text = cleanPrompt, triggeredByWakeWord = true)
        }
        return true
    }

    private fun clearStaleProcessingIfIdle(reason: String) {
        val activelyGeneratingOrSpeaking = _isGenerating.value ||
            (isTextToSpeechManagerInitialized && (textToSpeechManager.isSpeaking.value || textToSpeechManager.hasPendingSettlingDelay)) ||
            (isStreamingVoicePlayerInitialized && streamingVoicePlayer.isPlaying.value)
        if (!activelyGeneratingOrSpeaking) {
            speechRecognitionCoordinator.setProcessingState(false)
            speechRecognitionCoordinator.setInputFocusPaused(false)
            rearmHandsFreeListeningIfEligible(reason = reason)
        }
    }

    private val _selectedCategoryFilter = MutableStateFlow<String?>(null)
    val selectedCategoryFilter: StateFlow<String?> = _selectedCategoryFilter.asStateFlow()

    fun setSelectedCategoryFilter(category: String?) {
        _selectedCategoryFilter.value = category
    }

    private val _homeSearchQuery = MutableStateFlow("")
    val homeSearchQuery: StateFlow<String> = _homeSearchQuery.asStateFlow()

    fun setHomeSearchQuery(query: String) {
        updateHomeSearchQuery(query)
    }

    val voiceCommandDispatcher = com.example.voice.VoiceCommandDispatcher(speechRecognitionCoordinator)

    private val voiceCommandCallbacks = object : com.example.voice.VoiceCommandDispatcher.Callbacks {
        override fun onNavigateToScreen(
            destination: com.example.voice.VoiceScreenDestination,
            rawTranscript: String
        ): Boolean {
            dispatchVoiceNavigationCommand(
                route = destination.route,
                rawTranscript = rawTranscript
            )
            return true
        }

        override fun onSelectCategoryFilter(
            category: String?,
            displayLabel: String,
            rawTranscript: String
        ): Boolean {
            _selectedCategoryFilter.value = category
            _currentDraftText.value = ""
            _pendingWakeQuery.value = null
            wakeWordManager.setUserVoiceTurn(false)
            webLinkHistoryManager.recordVoiceCommand(
                commandType = VoiceCommandType.WAKE_WORD,
                triggerPhrase = "Category Filter ($displayLabel)",
                recognizedTranscript = rawTranscript.ifBlank { "Filter by $displayLabel" },
                chatTitle = currentChat.value?.title ?: "Home"
            )
            wakeWordManager.setStatusMessage("Category filter: $displayLabel")
            _pendingVoiceNavigationRoute.value = com.example.voice.VoiceScreenDestination.HOME.route
            return true
        }

        override fun onClearChatHistory(targetChatId: Long?): Boolean {
            val chatId = targetChatId ?: _currentChatId.value ?: allChats.value.firstOrNull()?.id ?: return false
            clearChatHistory(chatId)
            wakeWordManager.setStatusMessage("Cleared chat history via voice command")
            return true
        }

        override fun onReadLastReply(targetChatId: Long?): Boolean {
            val lastAiReply = rawCurrentMessages.value
                .lastOrNull { it.sender != "user" && it.content.isNotBlank() }
                ?.content
            if (!lastAiReply.isNullOrBlank()) {
                speakMessage(lastAiReply)
                wakeWordManager.setStatusMessage("Reading last reply aloud")
            }
            return true
        }

        override fun onSetChatPinned(targetChatId: Long?, pinned: Boolean): Boolean {
            val chatId = targetChatId ?: _currentChatId.value ?: allChats.value.firstOrNull()?.id ?: return false
            if (pinned) {
                if (!pinnedChatIds.value.contains(chatId)) {
                    togglePinnedChat(chatId)
                }
                wakeWordManager.setStatusMessage("Pinned chat to top of list")
            } else {
                if (pinnedChatIds.value.contains(chatId)) {
                    togglePinnedChat(chatId)
                }
                wakeWordManager.setStatusMessage("Unpinned chat")
            }
            return true
        }

        override fun onSetThemeMode(theme: AppTheme, label: String): Boolean {
            val chatId = _currentChatId.value ?: allChats.value.firstOrNull()?.id ?: return false
            updateChatTheme(chatId, theme)
            wakeWordManager.setStatusMessage("Switched chat to $label theme")
            return true
        }

        override fun onSetThemePalette(
            paletteId: String,
            backgroundStyle: String,
            primaryHex: String,
            label: String
        ): Boolean {
            val chatId = _currentChatId.value ?: allChats.value.firstOrNull()?.id ?: return false
            when (paletteId.lowercase(java.util.Locale.US)) {
                "blue" -> {
                    updateChatAppearance(chatId, "OCEAN_CYAN", "DEFAULT", "#38BDF8")
                    wakeWordManager.setStatusMessage("Applied Ocean Cyan palette")
                }
                "green" -> {
                    updateChatAppearance(chatId, "EMERALD_FOREST", "AURORA_MESH", "#10B981")
                    wakeWordManager.setStatusMessage("Applied Emerald Forest palette")
                }
                "orange" -> {
                    updateChatAppearance(chatId, "SUNSET_AMBER", "WARM_DUSK", "#F59E0B")
                    wakeWordManager.setStatusMessage("Applied Sunset Amber palette")
                }
                "purple" -> {
                    updateChatAppearance(chatId, "ROYAL_VIOLET", "NEBULA_GLOW", "#A855F7")
                    wakeWordManager.setStatusMessage("Applied Royal Violet & Nebula Glow theme")
                }
                "pink" -> {
                    updateChatAppearance(chatId, "ROSE_QUARTZ", "WARM_DUSK", "#F43F5E")
                    wakeWordManager.setStatusMessage("Applied Rose Quartz palette")
                }
                else -> {
                    updateChatAppearance(chatId, paletteId, backgroundStyle, primaryHex)
                    wakeWordManager.setStatusMessage("Applied $label theme")
                }
            }
            return true
        }

        override fun onOpenExternalUrl(urlOrQuery: String, rawTranscript: String): Boolean {
            return openExternalUrlWithTransientGuard(
                context = getApplication(),
                rawUrlOrQuery = urlOrQuery
            )
        }

        override fun onOpenAdventureDrawer(tab: com.example.game.AdventureDrawerTab): Boolean {
            openAdventureDrawer(tab)
            wakeWordManager.setStatusMessage("Opened Adventure ${tab.title}")
            return true
        }

        override fun onSaveAdventureGame(): Boolean {
            saveAdventureGameManually()
            wakeWordManager.setStatusMessage("Adventure game saved locally & synced")
            return true
        }

        override fun onCloseAdventureDrawer(): Boolean {
            closeAdventureDrawer()
            wakeWordManager.setStatusMessage("Closed Adventure Drawer")
            return true
        }

        override fun onCommandCompletedAndRearm(
            action: com.example.voice.VoiceCommandAction,
            reason: String
        ) {
            completeVoiceCommandAndRearm(reason)
        }
    }

    /**
     * Passively stages chat data, messages, and optional URL payload in both
     * [LocalSyncRelayServer] (`127.0.0.1:8765`) and [ChromeBridgeSocketManager] without
     * ever launching an external browser activity.
     */
    fun stageChatAndUrlPassively(
        chat: ChatSession? = currentChat.value ?: allChats.value.firstOrNull { it.id == _currentChatId.value },
        messages: List<ChatMessage> = rawCurrentMessages.value,
        stagedUrl: String? = null
    ) {
        localSyncServer.stageChatAndUrlPayload(
            chat = chat,
            messages = messages,
            stagedUrl = stagedUrl
        )
        if (chat != null) {
            chromeBridge.stageChatForChrome(
                chat = chat,
                messages = messages,
                stagedUrl = stagedUrl
            )
        } else {
            ChromeBridgeSocketManager.stageChatAndUrlPayload(
                context = getApplication(),
                chatSession = null,
                messages = messages,
                urlPayload = stagedUrl
            )
        }
    }

    /**
     * Passively stages a URL or search query in [WebLinkHistoryManager], [LocalSyncRelayServer],
     * and [ChromeBridgeSocketManager] without launching any external browser activity, keeping
     * Hands-Free Radar active in the foreground.
     */
    fun openExternalUrlWithTransientGuard(
        context: android.content.Context = getApplication(),
        rawUrlOrQuery: String
    ): Boolean {
        val trimmed = rawUrlOrQuery.trim()
        if (trimmed.isBlank()) return false
        speechRecognitionCoordinator.pauseForCommandDispatch("passive_url_stage")
        return try {
            val entry = submitWebSearchOrUrl(trimmed)
            val staged = com.example.util.WebLinkHistoryManager.openUrlInDefaultBrowser(
                context = context,
                rawUrlOrQuery = trimmed
            )
            stageChatAndUrlPassively(stagedUrl = entry?.url ?: com.example.util.WebLinkHistoryManager.normalizeInputToUrl(trimmed))
            staged
        } finally {
            completeVoiceCommandAndRearm("passive_url_stage_completed")
        }
    }

    /**
     * Resets `isProcessingCommand = false` and re-arms continuous hands-free listening without
     * requiring a manual radar toggle.
     */
    fun completeVoiceCommandAndRearm(reason: String = "voice_command_completed") {
        wakeWordManager.setUserVoiceTurn(false)
        com.example.voice.WakeWordVoiceService.resumeMicrophoneAfterCommandNavigation(getApplication())
        speechRecognitionCoordinator.completeCommandProcessingAndRearm(
            delayMs = com.example.voice.SpeechRecognitionCoordinator.AUDIOFOCUS_GAIN_REARM_DEBOUNCE_MS,
            reason = reason
        )
    }

    private var lastDirectVoiceDispatchPrompt: String = ""
    private var lastDirectVoiceDispatchAtMs: Long = 0L
    private var lastSentWakeMessagePrompt: String = ""
    private var lastSentWakeMessageChatId: Long = 0L
    private var lastSentWakeMessageAtMs: Long = 0L

    private fun handleOneBreathWakeQueryDispatch(matchedWake: String, strippedPrompt: String): Boolean {
        val cleanPrompt = sanitizeValidWakeQuery(strippedPrompt)
        if (cleanPrompt == null || _isGenerating.value) {
            _pendingWakeQuery.value = null
            _currentDraftText.value = ""
            return false
        }
        val now = System.currentTimeMillis()
        if (now - lastPartialWakeMatchMs < 800L && _lastDispatchedVoicePrompt.value == cleanPrompt) {
            return false
        }
        lastPartialWakeMatchMs = now
        _isWakeHandoffInProgress.value = true
        triggerWakeHandoffVisualIndicator(
            matchedPhrase = matchedWake,
            targetChatId = _currentChatId.value ?: 0L,
            targetChatTitle = currentChat.value?.title.orEmpty(),
            initialStage = com.example.ui.components.WakeHandoffStage.DETECTED,
            followUpQuery = cleanPrompt
        )
        com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("wake_word_detected")
        com.example.voice.AudioCommandSanitizer.playWakeWordHaptic(getApplication(), matchedWake)
        stopSpeechRecognizerInternal(markIntentionallyPaused = false)
        audioRecorder.stopAndReleaseHardware()
        wakeWordManager.stopAndReleaseAudioRecordSynchronously()
        wakeWordManager.abandonExclusiveAudioFocus()
        updateWakeHandoffVisualStage(
            stage = com.example.ui.components.WakeHandoffStage.ROUTING_HANDOFF,
            followUpQuery = cleanPrompt
        )
        _lastDispatchedVoicePrompt.value = cleanPrompt
        _pendingWakeQuery.value = cleanPrompt
        // Do NOT assign recognized speech to _currentDraftText—keep draft state and bottom input field blank.
        _currentDraftText.value = ""

        val activeWakeWords = (
            allChats.value.mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
                wakeWordManager.getActiveChats().mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
                allWakeWords.value.filter { it.isEnabled }.map { it.phrase }
            ).distinct()
        val parsedCommand = voiceCommandDispatcher.parseCommand(
            rawTranscript = cleanPrompt,
            customWakeWords = activeWakeWords,
            availableCategories = availableCategories.value
        )
        if (parsedCommand is com.example.voice.VoiceCommandAction.NavigateToScreen ||
            parsedCommand is com.example.voice.VoiceCommandAction.SelectCategoryFilter ||
            parsedCommand is com.example.voice.VoiceCommandAction.OpenExternalUrl
        ) {
            _pendingWakeQuery.value = null
            lastDirectVoiceDispatchPrompt = cleanPrompt
            lastDirectVoiceDispatchAtMs = System.currentTimeMillis()
            val handled = voiceCommandDispatcher.executeAction(
                action = parsedCommand,
                targetChatId = _currentChatId.value,
                callbacks = voiceCommandCallbacks
            )
            if (handled) {
                _isWakeHandoffInProgress.value = false
                wakeWordManager.setUserVoiceTurn(false)
                _currentDraftText.value = ""
                return true
            }
        }

        val activeChatsForSwitch = getAvailableActiveChatsSync()
        if (activeChatsForSwitch.isEmpty()) {
            triggerNoChatsFoundEmptyState(
                matchedPhrase = matchedWake,
                initialQuery = cleanPrompt,
                source = "one_breath_wake_query"
            )
            return true
        }
        val customWordsForSwitch = buildList {
            add(matchedWake)
            add(customWakeWordPhrase.value)
            addAll(allWakeWords.value.map { it.phrase })
        }.filter { it.isNotBlank() }.distinct()

        val spokenChatSwitchTarget = com.example.voice.WakeWordRoutingEngine.parseSpokenChatSwitchOrOpenCommand(
            rawTranscript = "$matchedWake $cleanPrompt".trim(),
            chats = activeChatsForSwitch,
            customWakeWords = customWordsForSwitch,
            chatCategoryMap = chatCategoryMap.value,
            chatPriorityMap = chatPriorityMap.value
        ) ?: com.example.voice.WakeWordRoutingEngine.parseSpokenChatSwitchOrOpenCommand(
            rawTranscript = cleanPrompt,
            chats = activeChatsForSwitch,
            customWakeWords = customWordsForSwitch,
            chatCategoryMap = chatCategoryMap.value,
            chatPriorityMap = chatPriorityMap.value
        )
        if (spokenChatSwitchTarget != null) {
            openChat(spokenChatSwitchTarget.id)
            _currentScreen.value = com.example.Screen.ChatDetail(spokenChatSwitchTarget.id)
            savedStateHandle[KEY_SAVED_ACTIVE_CHAT_ID] = spokenChatSwitchTarget.id
            _pendingVoiceNavigationRoute.value = "chat/${spokenChatSwitchTarget.id}"
            _pendingWakeQuery.value = null
            _isWakeHandoffInProgress.value = false
            wakeWordManager.setUserVoiceTurn(false)
            _currentDraftText.value = ""
            wakeWordManager.setStatusMessage("Switched to \"${spokenChatSwitchTarget.title}\"")
            webLinkHistoryManager.recordVoiceCommand(
                commandType = VoiceCommandType.WAKE_WORD,
                triggerPhrase = matchedWake,
                recognizedTranscript = cleanPrompt,
                chatTitle = spokenChatSwitchTarget.title
            )
            return true
        }

        val defaultWakeMode = com.example.util.AppSettingsManager.getDefaultWakeRoutingMode(getApplication())
        val isGenericPresetWake = com.example.voice.LocalKeywordSpotterEngine.PREDEFINED_WAKE_WORDS.any {
            it.equals(matchedWake.trim(), ignoreCase = true)
        } || matchedWake.equals(customWakeWordPhrase.value.trim(), ignoreCase = true)

        if (isGenericPresetWake && defaultWakeMode == com.example.util.DefaultWakeChatRoutingMode.CREATE_NEW_CHAT) {
            val newTitle = if (cleanPrompt.isNotBlank()) {
                cleanPrompt.split(Regex("\\s+")).take(4).joinToString(" ").replaceFirstChar { it.uppercase() }
            } else {
                "Wake Session"
            }
            createFirstChatFromEmptyWakeState(
                title = newTitle,
                wakePhrase = matchedWake
            ) { createdChatId ->
                openChat(createdChatId)
                _currentScreen.value = com.example.Screen.ChatDetail(createdChatId)
                savedStateHandle[KEY_SAVED_ACTIVE_CHAT_ID] = createdChatId
                val queryToSend = sanitizeValidWakeQuery(cleanPrompt)
                if (queryToSend != null) {
                    sendMessage(chatId = createdChatId, text = queryToSend, triggeredByWakeWord = true)
                }
            }
            _isWakeHandoffInProgress.value = false
            return true
        }

        val resolvedLocationCtx = com.example.util.AppSettingsManager.resolveCurrentLocationContext(getApplication())
        val routingDecision = com.example.voice.WakeWordRoutingEngine.resolveTargetChatForWakeWord(
            spokenWakePhrase = matchedWake,
            chats = activeChatsForSwitch,
            configuredWakeWords = allWakeWords.value,
            favoriteChatIds = favoriteChatIds.value,
            contextualRoutingEnabled = contextualRoutingEnabled.value,
            promptFavoritesOnGeneralWake = promptFavoritesOnWake.value,
            chatCategoryMap = chatCategoryMap.value,
            chatTagsMap = chatTagsMap.value,
            chatPriorityMap = chatPriorityMap.value,
            locationProfile = resolvedLocationCtx.effectiveProfile,
            contextTriggerRules = contextTriggerRules.value,
            categoryWakeWordMap = categoryWakeWordMap.value,
            wakeWordActionMap = wakeWordActionMap.value,
            spokenContextOrTranscript = cleanPrompt
        )
        _matchedWakeCategory.value = routingDecision?.matchedCategory
        val modePreferredId = if (isGenericPresetWake) {
            com.example.util.AppSettingsManager.resolveDefaultWakeTargetChatId(getApplication(), activeChatsForSwitch)
                ?.takeIf { it > 0L }
        } else null
        val resolvedTargetId = modePreferredId ?: routingDecision?.targetChat?.id ?: _currentChatId.value
        if (resolvedTargetId != null && resolvedTargetId > 0L) {
            openChat(resolvedTargetId)
            _currentScreen.value = com.example.Screen.ChatDetail(resolvedTargetId)
            savedStateHandle[KEY_SAVED_ACTIVE_CHAT_ID] = resolvedTargetId
        }

        // Validate pendingWakeQuery before dispatching to the chat session; discard if < 2 chars or blank
        val queryToDispatch = sanitizeValidWakeQuery(_pendingWakeQuery.value ?: cleanPrompt)
        _pendingWakeQuery.value = null
        if (queryToDispatch == null) {
            _isWakeHandoffInProgress.value = false
            clearStaleProcessingIfIdle("one_breath_wake_invalid_query")
            return false
        }

        // Execute in-chat voice action command if matched, otherwise directly invoke sendMessage(text = queryToDispatch, triggeredByWakeWord = true)
        lastDirectVoiceDispatchPrompt = queryToDispatch
        lastDirectVoiceDispatchAtMs = System.currentTimeMillis()
        val handledAsActionCommand = executeInChatVoiceActionCommand(queryToDispatch, resolvedTargetId)
        if (handledAsActionCommand) {
            _isWakeHandoffInProgress.value = false
            wakeWordManager.setUserVoiceTurn(false)
            _currentDraftText.value = ""
            clearStaleProcessingIfIdle("one_breath_wake_action_command_completed")
            return true
        }

        releaseMicAndAudioFocusForWakeHandoffAndTts("wake_word_detected")
        updateWakeHandoffVisualStage(
            stage = com.example.ui.components.WakeHandoffStage.DISPATCHING_QUERY,
            targetChatId = resolvedTargetId,
            targetChatTitle = routingDecision?.targetChat?.title ?: currentChat.value?.title,
            followUpQuery = queryToDispatch,
            autoHideAfterMs = WAKE_HANDOFF_QUERY_DISPATCH_AUTO_HIDE_MS
        )
        sendMessage(text = queryToDispatch, triggeredByWakeWord = true)

        wakeWordManager.onKeywordHit(
            keyword = matchedWake,
            initialQuery = queryToDispatch,
            targetChatIdOverride = routingDecision?.targetChat?.id
        )
        _currentDraftText.value = ""
        return true
    }

    private val _pendingVoiceNavigationRoute = MutableStateFlow<String?>(null)
    val pendingVoiceNavigationRoute: StateFlow<String?> = _pendingVoiceNavigationRoute.asStateFlow()

    private val _isNavigatingViaVoiceCommand = MutableStateFlow(false)
    val isNavigatingViaVoiceCommand: StateFlow<Boolean> = _isNavigatingViaVoiceCommand.asStateFlow()

    private val _isWakeHandoffInProgressBacking = MutableStateFlow(false)
    private val _isWakeHandoffInProgress: MutableStateFlow<Boolean> =
        object : MutableStateFlow<Boolean> by _isWakeHandoffInProgressBacking {
            override var value: Boolean
                get() = _isWakeHandoffInProgressBacking.value
                set(newValue) {
                    _isWakeHandoffInProgressBacking.value = newValue
                    com.example.voice.WakeWordVoiceService.isViewModelWakeHandoffInProgress = newValue
                    com.example.voice.WakeWordVoiceService.isWakeLatchActive =
                        newValue ||
                            speechRecognitionCoordinator.isWakeHandoffLatched ||
                            speechRecognitionCoordinator.hasPendingWakeHandoffSettle
                }

            override fun compareAndSet(expect: Boolean, update: Boolean): Boolean {
                val updated = _isWakeHandoffInProgressBacking.compareAndSet(expect, update)
                if (updated) {
                    com.example.voice.WakeWordVoiceService.isViewModelWakeHandoffInProgress = update
                    com.example.voice.WakeWordVoiceService.isWakeLatchActive =
                        update ||
                            speechRecognitionCoordinator.isWakeHandoffLatched ||
                            speechRecognitionCoordinator.hasPendingWakeHandoffSettle
                }
                return updated
            }
        }
    val isWakeHandoffInProgress: StateFlow<Boolean> = _isWakeHandoffInProgressBacking.asStateFlow()

    // Isolated, user-controlled latched Home Wake Radar & Analytics Drawer states
    // (never reset by WakeWordVoiceService RMS/heartbeat emissions or route transitions)
    private val _isWakeRadarOpen = MutableStateFlow(false)
    val isWakeRadarOpen: StateFlow<Boolean> = _isWakeRadarOpen.asStateFlow()

    private val _isAnalyticsDrawerOpen = MutableStateFlow(false)
    val isAnalyticsDrawerOpen: StateFlow<Boolean> = _isAnalyticsDrawerOpen.asStateFlow()

    // Isolated swipeable Left Chat Options Drawer state (decoupled from GlobalDrawerController & voice/RMS loops)
    private val _isChatOptionsDrawerOpen = MutableStateFlow(false)
    val isChatOptionsDrawerOpen: StateFlow<Boolean> = _isChatOptionsDrawerOpen.asStateFlow()

    fun setWakeRadarOpen(open: Boolean) {
        _isWakeRadarOpen.value = open
    }

    fun toggleWakeRadar() {
        _isWakeRadarOpen.update { !it }
    }

    fun setAnalyticsDrawerOpen(open: Boolean) {
        _isAnalyticsDrawerOpen.value = open
    }

    fun toggleAnalyticsDrawer() {
        _isAnalyticsDrawerOpen.update { !it }
    }

    fun openChatOptionsDrawer() {
        _isChatOptionsDrawerOpen.value = true
    }

    fun closeChatOptionsDrawer() {
        _isChatOptionsDrawerOpen.value = false
    }

    fun setChatOptionsDrawerOpen(open: Boolean) {
        _isChatOptionsDrawerOpen.value = open
    }

    fun toggleChatOptionsDrawer() {
        _isChatOptionsDrawerOpen.update { !it }
    }

    // Configurable Far-Field Wake-Word Sensitivity (0.40..0.95, default 0.60), Environment Preset, Custom Aliases & 25-Entry Near-Miss Telemetry
    val wakeWordSensitivityThreshold: StateFlow<Float> =
        com.example.util.AppSettingsManager.wakeWordSensitivityThresholdState

    val wakeWordEnvironmentPreset: StateFlow<com.example.util.WakeWordEnvironmentPreset> =
        com.example.util.AppSettingsManager.wakeWordEnvironmentPresetState

    val customWakeAliases: StateFlow<Set<String>> =
        com.example.util.AppSettingsManager.customWakeAliasesState

    val wakeNearMissDiagnostics: StateFlow<List<com.example.voice.WakeNearMissDiagnosticEntry>> =
        com.example.voice.WakeNearMissDiagnosticsRegistry.entriesFlow

    fun setWakeWordSensitivityThreshold(threshold: Float) {
        val clamped = threshold.coerceIn(
            com.example.util.AppSettingsManager.MIN_WAKE_WORD_SENSITIVITY_THRESHOLD,
            com.example.util.AppSettingsManager.MAX_WAKE_WORD_SENSITIVITY_THRESHOLD
        )
        com.example.util.AppSettingsManager.setWakeWordSensitivityThreshold(getApplication(), clamped)
        com.example.voice.LocalKeywordSpotterEngine.syncConfiguration(
            customWakePhrase = customWakeWordPhrase.value,
            sensitivityThreshold = clamped
        )
    }

    fun setWakeWordEnvironmentPreset(preset: com.example.util.WakeWordEnvironmentPreset) {
        com.example.util.AppSettingsManager.setWakeWordEnvironmentPreset(getApplication(), preset)
    }

    fun addCustomWakeAlias(alias: String) {
        com.example.util.AppSettingsManager.addCustomWakeAlias(getApplication(), alias)
    }

    fun removeCustomWakeAlias(alias: String) {
        com.example.util.AppSettingsManager.removeCustomWakeAlias(getApplication(), alias)
    }

    fun clearWakeNearMissDiagnostics() {
        com.example.voice.WakeNearMissDiagnosticsRegistry.clear()
    }

    /**
     * Returns true when Hands-Free mode is active on a foreground Chat screen without an isolated
     * search/note voice-to-text capture running, meaning continuous active Chat listening must remain open.
     */
    fun shouldMaintainContinuousChatDictation(): Boolean {
        val currentId = _currentChatId.value
        val blockedByIdleRestore = currentId != null && currentId == idleComposerLatchedChatId
        return _isHandsFreeActive.value &&
            !lowPowerModeEnabled.value &&
            !_isSleepMode.value &&
            _currentScreen.value is com.example.Screen.Chat &&
            !_isVoiceToTextInputActive.value &&
            !blockedByIdleRestore &&
            !hasPendingManualMicDraftEdit
    }

    /**
     * Single-owner Hands-Free microphone re-arm coordinator:
     * - On `Screen.Chat` with Hands-Free ON: keeps active `SpeechRecognizer` Chat dictation open continuously (`listening = true`).
     * - On `Screen.Home` / other foreground screens with Hands-Free ON: starts foreground `SpeechRecognizer` wake listening (`listening = true`),
     *   falling back to silent PCM spotter ONLY if `SpeechRecognizer` is unavailable on the host environment.
     * - In background: delegates cleanly to `WakeWordVoiceService`.
     * Never starts raw `AudioRecord` and `SpeechRecognizer` concurrently.
     */
    fun rearmHandsFreeListeningIfEligible(
        reason: String = "hands_free_rearm",
        userInitiated: Boolean = false
    ) {
        val handsFreeEligible = _isHandsFreeActive.value &&
            !lowPowerModeEnabled.value &&
            !_isSleepMode.value
        val isBusy = _isGenerating.value ||
            speechRecognitionCoordinator.isProcessing ||
            (isStreamingVoicePlayerInitialized && streamingVoicePlayer.isPlaying.value) ||
            (isTextToSpeechManagerInitialized && (textToSpeechManager.isSpeaking.value || textToSpeechManager.hasPendingSettlingDelay)) ||
            _isNavigatingViaVoiceCommand.value
        if (!handsFreeEligible || isBusy) {
            return
        }
        com.example.voice.WakeWordVoiceService.resumeAfterInternalDictationInMemory()
        com.example.voice.WakeWordVoiceService.setIntentionallyPaused(false)
        speechRecognitionCoordinator.setIntentionallyPaused(false)

        if (isAppInForeground && checkRecordAudioPermission()) {
            com.example.voice.WakeWordVoiceService.isForegroundHandsFreeClientActive = _hasWindowFocus.value
            if (_hasWindowFocus.value && shouldMaintainContinuousChatDictation()) {
                if (!_isInChatDictationActive.value ||
                    !speechRecognitionCoordinator.isInChatDictationMode ||
                    (!speechRecognitionCoordinator.isListening.value && !speechRecognitionCoordinator.hasPendingRestart)
                ) {
                    startHandsFreeInChatDictationAfterWake(
                        matchedWakePhrase = "Hands-Free Continuous",
                        playHaptic = false
                    )
                }
                return
            }
            if (_hasWindowFocus.value) {
                com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("foreground_viewmodel_owns_mic")
                if (android.speech.SpeechRecognizer.isRecognitionAvailable(getApplication())) {
                    wakeWordManager.isExternalSpeechRecognizerActive = true
                    com.example.voice.WakeWordVoiceService.isForegroundCoordinatorOwningMic = true
                    com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(true)
                    speechRecognitionCoordinator.startListening(
                        userInitiated = userInitiated,
                        bypassRateLimit = true,
                        reason = reason
                    )
                } else {
                    wakeWordManager.isExternalSpeechRecognizerActive = false
                    com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
                    wakeWordManager.startContinuousListening(forceActiveTurn = false)
                }
                return
            }
            wakeWordManager.isExternalSpeechRecognizerActive = false
            com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
            com.example.voice.WakeWordVoiceService.resumeAfterUiDictation(
                context = getApplication(),
                restartLoop = true
            )
        } else if (!isAppInForeground) {
            wakeWordManager.isExternalSpeechRecognizerActive = false
            com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
            com.example.voice.WakeWordVoiceService.resumeAfterUiDictation(
                context = getApplication(),
                restartLoop = true
            )
        }
    }

    /**
     * Guaranteed `finally`-safe recovery helper invoked whenever an in-place wake-word dictation turn
     * finishes, times out, or encounters a recognizer error so passive or continuous Chat listening resumes cleanly.
     */
    fun resumePassiveWakeLoopAfterTurnFinally(reason: String = "voice_turn_finally") {
        if (_isInChatDictationActive.value || speechRecognitionCoordinator.isInChatDictationMode) {
            return
        }
        val handsFreeWakeEligible = _isHandsFreeActive.value &&
            !lowPowerModeEnabled.value &&
            !_isSleepMode.value
        val isBusyGeneratingOrSpeaking = _isGenerating.value ||
            speechRecognitionCoordinator.isProcessing ||
            (isTextToSpeechManagerInitialized && textToSpeechManager.isSpeaking.value) ||
            (isTextToSpeechManagerInitialized && textToSpeechManager.hasPendingSettlingDelay) ||
            isOrionVoicePlaying.value

        if (handsFreeWakeEligible &&
            !isBusyGeneratingOrSpeaking &&
            reason != "simulated_recognizer_error" &&
            isAppInForeground &&
            _hasWindowFocus.value &&
            checkRecordAudioPermission() &&
            android.speech.SpeechRecognizer.isRecognitionAvailable(getApplication())
        ) {
            speechRecognitionCoordinator.setProcessingState(false)
            speechRecognitionCoordinator.setIntentionallyPaused(false)
            rearmHandsFreeListeningIfEligible(reason = reason)
            return
        }

        wakeWordManager.isExternalSpeechRecognizerActive = false
        com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
        com.example.voice.WakeWordVoiceService.isForegroundHandsFreeClientActive =
            handsFreeWakeEligible && isAppInForeground && _hasWindowFocus.value
        com.example.voice.WakeWordVoiceService.resumeAfterUiDictation(
            context = getApplication(),
            restartLoop = handsFreeWakeEligible && !isBusyGeneratingOrSpeaking &&
                !com.example.voice.WakeWordVoiceService.isForegroundHandsFreeClientActive
        )
        if (!handsFreeWakeEligible) {
            com.example.voice.WakeWordVoiceService.setIntentionallyPaused(true)
        } else if (isBusyGeneratingOrSpeaking) {
            com.example.voice.WakeWordVoiceService.pauseMicrophoneForCommandDispatch(getApplication())
        } else {
            speechRecognitionCoordinator.setProcessingState(false)
            speechRecognitionCoordinator.setIntentionallyPaused(false)
            wakeWordManager.transitionToPassiveListening()
            if (checkRecordAudioPermission()) {
                wakeWordManager.startContinuousListening(forceActiveTurn = false)
            }
        }
    }

    @Volatile
    var awaitingVoiceNavigationCommitRoute: String? = null
        private set

    private var voiceNavigationSettleJob: kotlinx.coroutines.Job? = null
    private var lastVoiceNavigationAtMs: Long = 0L

    /**
     * Immediately clears/consumes the pending voice navigation route so it cannot re-trigger
     * in an infinite loop when the app resumes or recomposes.
     */
    fun consumePendingVoiceNavigationRoute() {
        val consumed = _pendingVoiceNavigationRoute.value
        _pendingVoiceNavigationRoute.value = null
        if (consumed != null) {
            wakeWordManager.appendDiagnosticTraceLog(
                stage = "VOICE_NAV_ROUTE_CONSUMED",
                details = "route=$consumed consumed by root NavController observer"
            )
        }
    }

    /**
     * Suspends active microphone capture and releases all AudioRecord / audio focus handles across
     * SpeechRecognitionCoordinator, WakeWordManager, AudioRecorder, and WakeWordVoiceService BEFORE
     * emitting an in-memory route ("history", "chat/$chatId", etc.) to the root NavController.
     * Waits for [onVoiceNavigationDestinationCommitted] (plus settle window) or the fallback settle
     * timer (650ms) before automatically resuming passive wake listening.
     */
    fun dispatchVoiceNavigationCommand(route: String, rawTranscript: String) {
        val cleanRoute = route.trim()
        if (cleanRoute.isBlank()) return
        val now = System.currentTimeMillis()
        if (now - lastVoiceNavigationAtMs < 600L && _pendingVoiceNavigationRoute.value == cleanRoute) {
            wakeWordManager.appendDiagnosticTraceLog(
                stage = "VOICE_NAV_DISPATCH_DEBOUNCED",
                details = "route=$cleanRoute ignored duplicate within 600ms"
            )
            return
        }
        lastVoiceNavigationAtMs = now
        val cleanedTranscript = rawTranscript.trim().ifBlank { "Open History" }

        wakeWordManager.appendDiagnosticTraceLog(
            stage = "VOICE_NAV_DISPATCH_START",
            details = "route=$cleanRoute transcript=\"${cleanedTranscript.take(50)}\" locking audio mutex before navigation"
        )

        // 1. Synchronously stop and release WakeWordVoiceService's AudioRecord and pause active
        //    utterance recognition BEFORE selecting the chat or emitting the navigation route.
        awaitingVoiceNavigationCommitRoute = cleanRoute
        _isNavigatingViaVoiceCommand.value = true
        _isWakeHandoffInProgress.value = true
        _isInChatDictationActive.value = false
        speechRecognitionCoordinator.setInChatDictationMode(false)
        speechRecognitionCoordinator.pauseForCommandDispatch(reason = "route:$cleanRoute")
        wakeWordManager.isExternalSpeechRecognizerActive = false
        wakeWordManager.setUserVoiceTurn(false)
        com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("wake_word_detected")
        audioRecorder.stopAndReleaseHardware()
        wakeWordManager.stopAndReleaseAudioRecordSynchronously()
        com.example.voice.WakeWordVoiceService.pauseMicrophoneForCommandDispatch(getApplication())

        // 1b. Only AFTER synchronous release has completed, select and stage the target chat session
        if (cleanRoute.equals("chat", ignoreCase = true) || cleanRoute.startsWith("chat/", ignoreCase = true)) {
            val availableChats = getAvailableActiveChatsSync()
            val explicitId = cleanRoute.removePrefix("chat/").toLongOrNull()?.takeIf { it > 0L }
            val resolvedChatId = explicitId?.takeIf { id ->
                availableChats.any { it.id == id }
            }
                ?: _currentChatId.value?.takeIf { id ->
                    id > 0L && availableChats.any { it.id == id }
                }
                ?: availableChats.firstOrNull { it.isDefaultWakeChat }?.id
                ?: availableChats.firstOrNull()?.id
            if (resolvedChatId == null || resolvedChatId <= 0L) {
                triggerNoChatsFoundEmptyState(
                    matchedPhrase = "Open Chat",
                    initialQuery = null,
                    source = "voice_navigation_chat"
                )
                return
            }
            if (_currentChatId.value != resolvedChatId) {
                openChat(resolvedChatId)
            } else {
                savedStateHandle[KEY_SAVED_ACTIVE_CHAT_ID] = resolvedChatId
                _currentScreen.value = com.example.Screen.ChatDetail(resolvedChatId)
                stageChatAndUrlPassively()
            }
        }

        // 1c. Pre-select target Settings tab when voice route targets a specific Settings section
        when {
            cleanRoute.equals("settings/diagnostics", ignoreCase = true) -> {
                _requestedSettingsTab.value = com.example.ui.components.SettingsSectionTab.DIAGNOSTICS
            }
            cleanRoute.equals("settings/voice_history", ignoreCase = true) -> {
                _requestedSettingsTab.value = com.example.ui.components.SettingsSectionTab.VOICE_HISTORY
            }
            cleanRoute.equals("settings", ignoreCase = true) -> {
                _requestedSettingsTab.value = com.example.ui.components.SettingsSectionTab.GENERAL_SETTINGS
            }
        }

        // 2. Clear any stale draft or pending wake query so it cannot auto-send
        _currentDraftText.value = ""
        _pendingWakeQuery.value = null

        // 3. Record command in Voice Command History
        val destinationTitle = com.example.voice.VoiceScreenDestination.entries
            .firstOrNull { it.route.equals(cleanRoute, ignoreCase = true) }
            ?.displayTitle
            ?: cleanRoute.replaceFirstChar { if (it.isLowerCase()) it.titlecase(java.util.Locale.US) else it.toString() }
        webLinkHistoryManager.recordVoiceCommand(
            commandType = VoiceCommandType.WAKE_WORD,
            triggerPhrase = "Voice Navigation ($destinationTitle)",
            recognizedTranscript = cleanedTranscript,
            chatTitle = currentChat.value?.title ?: "$destinationTitle Navigation"
        )
        wakeWordManager.setStatusMessage("Opening $destinationTitle...")

        // 4. Emit in-memory navigation route consumed by root NavController in MainActivity
        _pendingVoiceNavigationRoute.value = cleanRoute

        // 5. Fallback settle timer (500ms) in case NavController is already on destination or running in headless test
        voiceNavigationSettleJob?.cancel()
        voiceNavigationSettleJob = viewModelScope.launch(Dispatchers.Main.immediate) {
            kotlinx.coroutines.delay(500L)
            if (_isNavigatingViaVoiceCommand.value) {
                completeVoiceNavigationMutexResume(
                    committedRoute = cleanRoute,
                    triggerSource = "fallback_settle_timer_500ms"
                )
            }
        }
    }

    /**
     * Invoked by [com.example.MainActivity] after `NavController` commits the target route
     * (e.g., `"history"`, `"chat"`) and the UI frame has settled. Schedules a post-commit settle delay
     * (`450ms`) before unlocking the microphone mutex and resuming passive wake listening.
     */
    fun onVoiceNavigationDestinationCommitted(committedRoute: String, settleDelayMs: Long = 450L) {
        val cleanCommitted = committedRoute.trim()
        if (cleanCommitted.isBlank()) return
        wakeWordManager.appendDiagnosticTraceLog(
            stage = "VOICE_NAV_DESTINATION_COMMITTED",
            details = "route=$cleanCommitted settleDelayMs=$settleDelayMs navMoving=${_isNavigatingViaVoiceCommand.value}"
        )
        voiceNavigationSettleJob?.cancel()
        voiceNavigationSettleJob = viewModelScope.launch(Dispatchers.Main.immediate) {
            kotlinx.coroutines.delay(settleDelayMs.coerceAtLeast(100L))
            completeVoiceNavigationMutexResume(
                committedRoute = cleanCommitted,
                triggerSource = "nav_controller_commit_plus_${settleDelayMs}ms"
            )
        }
    }

    private fun completeVoiceNavigationMutexResume(committedRoute: String, triggerSource: String) {
        awaitingVoiceNavigationCommitRoute = null
        _isNavigatingViaVoiceCommand.value = false
        _isWakeHandoffInProgress.value = false
        com.example.voice.WakeWordVoiceService.resumeMicrophoneAfterCommandNavigation(getApplication())
        val shouldResumeListening = _isHandsFreeActive.value && !_isSleepMode.value
        wakeWordManager.appendDiagnosticTraceLog(
            stage = "VOICE_NAV_MUTEX_RESUMED",
            details = "route=$committedRoute source=$triggerSource handsFree=${_isHandsFreeActive.value} sleep=${_isSleepMode.value} autoResume=$shouldResumeListening"
        )
        speechRecognitionCoordinator.resumeAfterCommandNavigation(
            delayMs = com.example.voice.SpeechRecognitionCoordinator.AUDIOFOCUS_GAIN_REARM_DEBOUNCE_MS,
            reason = "$triggerSource:$committedRoute"
        )
    }

    /**
     * Parses and executes in-app voice navigation, category filtering, in-chat voice actions,
     * and transient-guarded external URL commands via [voiceCommandDispatcher].
     * Returns true if a dedicated voice command was handled, or false if the transcript should be sent as a prompt.
     */
    fun executeInChatVoiceActionCommand(rawTranscript: String, targetChatId: Long? = _currentChatId.value): Boolean {
        val normalized = rawTranscript.trim().lowercase(java.util.Locale.US)
            .trimEnd('.', '!', '?')
            .trim()
        if (normalized.isBlank()) return false

        val activeWakeWords = (
            allChats.value.mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
                wakeWordManager.getActiveChats().mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
                allWakeWords.value.filter { it.isEnabled }.map { it.phrase }
            ).distinct()
        if (com.example.voice.AudioCommandSanitizer.isVoiceHistoryNavigationCommand(rawTranscript, activeWakeWords)) {
            dispatchVoiceNavigationCommand(route = "history", rawTranscript = rawTranscript)
            return true
        }

        if (voiceCommandDispatcher.dispatch(
                rawTranscript = rawTranscript,
                targetChatId = targetChatId,
                customWakeWords = activeWakeWords,
                availableCategories = availableCategories.value,
                callbacks = voiceCommandCallbacks
            )
        ) {
            return true
        }

        val chatId = targetChatId ?: _currentChatId.value ?: allChats.value.firstOrNull()?.id ?: return false

        val legacyHandled = when {
            normalized == "clear chat history" ||
                normalized == "delete chat history" -> {
                clearChatHistory(chatId)
                wakeWordManager.setStatusMessage("Cleared chat history via voice command")
                true
            }
            normalized == "read response" -> {
                val lastAiReply = rawCurrentMessages.value.lastOrNull { it.sender != "user" && it.content.isNotBlank() }?.content
                if (!lastAiReply.isNullOrBlank()) {
                    speakMessage(lastAiReply)
                    wakeWordManager.setStatusMessage("Reading last reply aloud")
                }
                true
            }
            normalized.contains("ocean theme") || normalized.contains("cyan theme") -> {
                updateChatAppearance(chatId, "OCEAN_CYAN", "DEFAULT", "#38BDF8")
                wakeWordManager.setStatusMessage("Applied Ocean Cyan palette")
                true
            }
            normalized.contains("emerald theme") || normalized.contains("forest theme") -> {
                updateChatAppearance(chatId, "EMERALD_FOREST", "AURORA_MESH", "#10B981")
                wakeWordManager.setStatusMessage("Applied Emerald Forest palette")
                true
            }
            normalized.contains("sunset theme") || normalized.contains("amber theme") -> {
                updateChatAppearance(chatId, "SUNSET_AMBER", "WARM_DUSK", "#F59E0B")
                wakeWordManager.setStatusMessage("Applied Sunset Amber palette")
                true
            }
            normalized.contains("violet theme") || normalized.contains("purple theme") || normalized.contains("nebula theme") -> {
                updateChatAppearance(chatId, "ROYAL_VIOLET", "NEBULA_GLOW", "#A855F7")
                wakeWordManager.setStatusMessage("Applied Royal Violet & Nebula Glow theme")
                true
            }
            normalized.contains("rose theme") || normalized.contains("pink theme") -> {
                updateChatAppearance(chatId, "ROSE_QUARTZ", "WARM_DUSK", "#F43F5E")
                wakeWordManager.setStatusMessage("Applied Rose Quartz palette")
                true
            }
            else -> false
        }
        if (legacyHandled) {
            completeVoiceCommandAndRearm("legacy_in_chat_command")
        }
        return legacyHandled
    }

    val isSpeechRecognizerListening: StateFlow<Boolean>
        get() = speechRecognitionCoordinator.isListening

    val speechRecognizerRmsDb: StateFlow<Float>
        get() = speechRecognitionCoordinator.liveRmsDb

    val speechRecognizerErrorCount: StateFlow<Int>
        get() = speechRecognitionCoordinator.errorCount

    val speechTraceHistory: StateFlow<List<String>>
        get() = speechRecognitionCoordinator.traceHistory

    val coordinatorMutexSnapshot: StateFlow<com.example.voice.SpeechRecognitionCoordinator.CoordinatorMutexSnapshot>
        get() = speechRecognitionCoordinator.mutexSnapshotFlow

    val speechLoopUiState: StateFlow<com.example.voice.SpeechRecognitionCoordinator.SpeechLoopUiState>
        get() = speechRecognitionCoordinator.speechLoopUiState

    val speechDebugHudState: StateFlow<com.example.voice.SpeechRecognitionCoordinator.CoordinatorDebugHudState>
        get() = speechRecognitionCoordinator.debugHudState

    val latencyMetrics: StateFlow<com.example.util.LatencyDebugMetrics> =
        com.example.util.LatencyTelemetryTracker.metrics

    val silentDebugOverlayEnabled: StateFlow<Boolean> =
        com.example.util.AppSettingsManager.silentDebugOverlayEnabled

    val voiceResponseDelayMs: StateFlow<Long> =
        com.example.util.AppSettingsManager.voiceResponseDelayMs

    val chatResponseDazzlerHapticEnabled: StateFlow<Boolean> =
        com.example.util.AppSettingsManager.chatResponseDazzlerHapticEnabled

    fun setSilentDebugOverlayEnabled(enabled: Boolean) {
        com.example.util.AppSettingsManager.setSilentDebugOverlayEnabled(getApplication(), enabled)
    }

    fun setVoiceResponseDelayMs(delayMs: Long) {
        com.example.util.AppSettingsManager.setVoiceResponseDelayMs(getApplication(), delayMs)
    }

    fun setChatResponseDazzlerHapticEnabled(enabled: Boolean) {
        com.example.util.AppSettingsManager.setChatResponseDazzlerHapticEnabled(getApplication(), enabled)
    }

    private val _isSpeechDebugHudExpanded = MutableStateFlow(false)
    val isSpeechDebugHudExpanded: StateFlow<Boolean> = _isSpeechDebugHudExpanded.asStateFlow()

    fun toggleSpeechDebugHudExpanded() {
        _isSpeechDebugHudExpanded.update { !it }
    }

    fun setSpeechDebugHudExpanded(expanded: Boolean) {
        _isSpeechDebugHudExpanded.value = expanded
    }

    fun serializeDebugHudLogsForClipboard(): String {
        return buildString {
            appendLine(speechRecognitionCoordinator.serializeRecentTransitionsForClipboard())
            append(com.example.util.LatencyTelemetryTracker.buildClipboardSummary())
        }.trimEnd()
    }

    fun buildFormattedSpeechDebugHudCopyText(): String {
        return serializeDebugHudLogsForClipboard()
    }

    /**
     * Asynchronously snapshots the Debug HUD logs on [Dispatchers.Default] and copies them to the
     * system clipboard on [Dispatchers.Main] with IPC size capping.
     */
    fun copyDebugHudLogsToClipboard(
        context: android.content.Context = getApplication(),
        onComplete: ((String) -> Unit)? = null
    ) {
        viewModelScope.launch(Dispatchers.Default) {
            val reportText = serializeDebugHudLogsForClipboard()
                .take(com.example.voice.SpeechRecognitionCoordinator.MAX_CLIPBOARD_CHARS)
            withContext(Dispatchers.Main) {
                try {
                    val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                    val clip = android.content.ClipData.newPlainText("GeminiWake Diagnostics", reportText)
                    clipboard?.setPrimaryClip(clip)
                    android.widget.Toast.makeText(
                        context,
                        "Copied SpeechRecognition Debug HUD logs to clipboard",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                    onComplete?.invoke(reportText)
                } catch (e: Exception) {
                    android.util.Log.e("DebugHUD", "Clipboard copy failed", e)
                }
            }
        }
    }

    val wakeRecognitionListener: android.speech.RecognitionListener
        get() = speechRecognitionCoordinator.recognitionListener

    fun clearDiagnosticTraceLogs() {
        speechRecognitionCoordinator.clearTraceHistory()
        wakeWordManager.clearWakeWordLogs()
    }

    fun toggleDiagnosticSpeechRecognizer(): Boolean {
        val currentlyActive = speechRecognitionCoordinator.isListening.value || wakeWordManager.isListening.value
        return if (currentlyActive) {
            speechRecognitionCoordinator.recordTrace(
                stage = "DIAGNOSTIC_USER_STOP_REQUESTED",
                details = "User stopped SpeechRecognizer from Diagnostic Console"
            )
            stopContinuousWakeWordListening()
            false
        } else {
            speechRecognitionCoordinator.setSleeping(false)
            speechRecognitionCoordinator.setProcessingState(false)
            speechRecognitionCoordinator.setIntentionallyPaused(false)
            com.example.voice.WakeWordVoiceService.resumeAfterInternalDictationInMemory()
            com.example.voice.WakeWordVoiceService.setIntentionallyPaused(false)
            speechRecognitionCoordinator.recordTrace(
                stage = "DIAGNOSTIC_USER_START_REQUESTED",
                details = "User started SpeechRecognizer from Diagnostic Console"
            )
            val started = speechRecognitionCoordinator.startListening(userInitiated = true)
            if (!started) {
                wakeWordManager.startContinuousListening(forceActiveTurn = false)
            }
            started || wakeWordManager.isListening.value
        }
    }

    fun simulateDiagnosticWakeWordEvent(
        wakePhrase: String = allChats.value.firstOrNull { it.isDefaultWakeChat }?.wakeWord
            ?: allWakeWords.value.firstOrNull { it.isEnabled }?.phrase
            ?: "Hey Gemini",
        followUpPrompt: String = "diagnostic status check",
        navigateToChatOnMatch: Boolean = false
    ) {
        isAppInForeground = true
        com.example.voice.WakeWordVoiceService.isMainActivityInForeground = true
        val cleanPhrase = wakePhrase.trim().ifBlank { "Hey Gemini" }
        val cleanFollowUp = followUpPrompt.trim().ifBlank { "diagnostic status check" }
        val simulatedTranscript = "$cleanPhrase $cleanFollowUp"

        speechRecognitionCoordinator.recordTrace(
            stage = "DIAGNOSTIC_WAKE_SIMULATION_START",
            details = "Simulating wake event phrase=\"$cleanPhrase\" transcript=\"$simulatedTranscript\""
        )
        speechRecognitionCoordinator.recognitionListener.onReadyForSpeech(android.os.Bundle())
        speechRecognitionCoordinator.recognitionListener.onBeginningOfSpeech()
        speechRecognitionCoordinator.recognitionListener.onRmsChanged(6.4f)

        val partialBundle = android.os.Bundle().apply {
            putStringArrayList(
                android.speech.SpeechRecognizer.RESULTS_RECOGNITION,
                arrayListOf(cleanPhrase)
            )
        }
        speechRecognitionCoordinator.recognitionListener.onPartialResults(partialBundle)

        if (!hasAllForegroundVoicePermissions()) {
            requestMissingVoicePermissions()
        }

        val availableChats = getAvailableActiveChatsSync()
        val targetChat = availableChats.firstOrNull {
            it.wakeWord.equals(cleanPhrase, ignoreCase = true)
        } ?: availableChats.firstOrNull { it.isDefaultWakeChat } ?: availableChats.firstOrNull()

        wakeWordManager.updateLastHeardText(simulatedTranscript)
        if (availableChats.isEmpty()) {
            simulateWakeWordDetectionDiagnostic(
                wakePhraseOverride = cleanPhrase,
                followUpQuery = cleanFollowUp,
                navigateToChatOnMatch = false
            )
            triggerNoChatsFoundEmptyState(
                matchedPhrase = cleanPhrase,
                initialQuery = cleanFollowUp,
                source = "simulate_diagnostic_wake_event"
            )
        } else if (navigateToChatOnMatch && targetChat != null && targetChat.id > 0L) {
            selectChat(targetChat.id)
            dispatchVoiceNavigationCommand(route = "chat/${targetChat.id}", rawTranscript = simulatedTranscript)
            wakeWordManager.onKeywordHit(
                keyword = cleanPhrase,
                initialQuery = cleanFollowUp,
                targetChatIdOverride = targetChat.id
            )
        } else {
            simulateWakeWordDetectionDiagnostic(
                wakePhraseOverride = cleanPhrase,
                followUpQuery = cleanFollowUp,
                navigateToChatOnMatch = false
            )
            if (_isHandsFreeActive.value && !_isSleepMode.value) {
                speechRecognitionCoordinator.setProcessingState(false)
                speechRecognitionCoordinator.setIntentionallyPaused(false)
                scheduleSpeechRecognizerRestart(delayMs = 500L, allowDuringUserVoiceTurn = true)
            }
        }
        speechRecognitionCoordinator.recordTrace(
            stage = "DIAGNOSTIC_WAKE_EVENT_VERIFIED",
            details = "Wake word \"$cleanPhrase\" routed in-memory to chat=\"${targetChat?.title ?: "No Chats Found"}\" (id=${targetChat?.id ?: 0L}, navigateToChat=$navigateToChatOnMatch)"
        )
    }

    fun resetDiagnosticAudioMutexLocks() {
        awaitingVoiceNavigationCommitRoute = null
        _isNavigatingViaVoiceCommand.value = false
        _isInChatDictationActive.value = false
        speechRecognitionCoordinator.setInChatDictationMode(false)
        speechRecognitionCoordinator.setProcessingState(false)
        speechRecognitionCoordinator.setSleeping(false)
        speechRecognitionCoordinator.setIntentionallyPaused(false)
        audioRecorder.setIntentionallyPaused(false)
        com.example.voice.WakeWordVoiceService.resumeAfterInternalDictationInMemory()
        com.example.voice.WakeWordVoiceService.setIntentionallyPaused(false)
        wakeWordManager.setUserVoiceTurn(false)
        wakeWordManager.exitSleepMode("Mutex reset from Diagnostic Console")
        speechRecognitionCoordinator.recordTrace(
            stage = "DIAGNOSTIC_MUTEX_LOCKS_RESET",
            details = "Cleared paused, processing, asleep, dictation, and navigation mutex locks"
        )
    }

    val sessionStartedAtMs: Long = System.currentTimeMillis()

    fun buildDiagnosticReportString(
        snapshot: List<com.example.voice.SpeechRecognitionCoordinator.TransitionLogEntry> =
            speechRecognitionCoordinator.getDiagnosticReportSnapshot(
                com.example.voice.SpeechRecognitionCoordinator.MAX_DIAGNOSTIC_REPORT_ENTRIES
            )
    ): String {
        val maxEntries = com.example.voice.SpeechRecognitionCoordinator.MAX_DIAGNOSTIC_REPORT_ENTRIES
        val snap = speechRecognitionCoordinator.getMutexSnapshot()
        val cappedTransitions = snapshot.takeLast(maxEntries)
        val traces = speechRecognitionCoordinator.traceHistory.value.take(maxEntries)
        val logs = wakeWordManager.wakeWordLogs.value.take(maxEntries)
        val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US)
        return buildString {
            appendLine("=== GEMINI WAKE SPEECHRECOGNIZER & MUTEX DIAGNOSTIC REPORT ===")
            appendLine("Generated: ${sdf.format(java.util.Date(System.currentTimeMillis()))}")
            appendLine("Recognizer Listening: ${snap.isListening} | WakeManager Listening: ${wakeWordManager.isListening.value}")
            appendLine("Window Focus: ${snap.isWindowFocused} | Intentionally Paused: ${snap.isIntentionallyPaused}")
            appendLine("Processing Mutex: ${snap.isProcessing} | Sleep Mode: ${snap.isAsleep || _isSleepMode.value}")
            appendLine("In-Chat Dictation: ${snap.isInChatDictationMode} | Voice Nav Mutex Locked: ${_isNavigatingViaVoiceCommand.value}")
            appendLine("Exclusive Audio Focus: ${wakeWordManager.hasAudioFocus.value} | Hands-Free Mode: ${_isHandsFreeActive.value}")
            appendLine("Idle Timeouts: ${snap.consecutiveIdleTimeouts} | Transient Errors: ${snap.consecutiveTransientErrors} | Total Errors: ${snap.totalErrors}")
            appendLine("Status Message: ${wakeWordManager.statusMessage.value}")
            appendLine("Last Heard Transcript: \"${wakeWordManager.lastHeardText.value}\"")
            appendLine()
            appendLine("--- THREAD & MUTEX TRACE HISTORY (${ cappedTransitions.size.coerceAtLeast(traces.size) } entries, capped to last $maxEntries) ---")
            val effectiveTraceLines = if (cappedTransitions.isNotEmpty()) {
                cappedTransitions.map { it.formattedLine }
            } else {
                traces
            }
            if (effectiveTraceLines.isEmpty()) {
                appendLine("(No SpeechRecognizer trace entries recorded yet)")
            } else {
                effectiveTraceLines.takeLast(maxEntries).forEachIndexed { idx, line ->
                    appendLine("${idx + 1}. $line")
                }
            }
            appendLine()
            appendLine("--- WAKE-WORD & EVENT LOGS (${logs.size} entries, capped to last $maxEntries) ---")
            if (logs.isEmpty()) {
                appendLine("(No wake-word event logs recorded yet)")
            } else {
                logs.take(maxEntries).forEachIndexed { idx, entry ->
                    appendLine("${idx + 1}. [${sdf.format(java.util.Date(entry.timestamp))}] ${entry.wakeWord} | rms=${String.format(java.util.Locale.US, "%.1f", entry.rmsDb)}dB | ${entry.chatTitle}")
                }
            }
        }.take(com.example.voice.SpeechRecognitionCoordinator.MAX_CLIPBOARD_CHARS)
    }

    fun buildDiagnosticReportText(): String {
        val snapshot = speechRecognitionCoordinator.getDiagnosticReportSnapshot(
            com.example.voice.SpeechRecognitionCoordinator.MAX_DIAGNOSTIC_REPORT_ENTRIES
        )
        return buildDiagnosticReportString(snapshot)
    }

    /**
     * Asynchronously snapshots the mutex diagnostic report on [Dispatchers.Default] and copies it
     * to the system clipboard on [Dispatchers.Main] without blocking the UI thread or exceeding
     * Android Binder IPC transaction limits.
     */
    fun copyDiagnosticReportToClipboard(
        context: android.content.Context = getApplication(),
        onComplete: ((String) -> Unit)? = null
    ) {
        viewModelScope.launch(Dispatchers.Default) {
            val snapshot = speechRecognitionCoordinator.getDiagnosticReportSnapshot(
                com.example.voice.SpeechRecognitionCoordinator.MAX_DIAGNOSTIC_REPORT_ENTRIES
            )
            val reportText = buildDiagnosticReportString(snapshot)
            withContext(Dispatchers.Main) {
                try {
                    val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                    val clip = android.content.ClipData.newPlainText("GeminiWake Diagnostics", reportText)
                    clipboard?.setPrimaryClip(clip)
                    android.widget.Toast.makeText(
                        context,
                        "Diagnostic report copied to clipboard!",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                    onComplete?.invoke(reportText)
                } catch (e: Exception) {
                    android.util.Log.e("DebugHUD", "Clipboard copy failed", e)
                }
            }
        }
    }

    /**
     * Collects per-use session diagnostic information for debugging purposes when "Create a general log file"
     * is tapped in Settings, highlighting Network state, Permission states, Recent Error logs, and Session telemetry.
     */
    fun buildGeneralSessionLogFile(): String {
        val appContext = getApplication<Application>()
        val nowMs = System.currentTimeMillis()
        val uptimeSec = ((nowMs - sessionStartedAtMs) / 1000L).coerceAtLeast(0L)
        val maxEntries = com.example.voice.SpeechRecognitionCoordinator.MAX_DIAGNOSTIC_REPORT_ENTRIES
        val snap = speechRecognitionCoordinator.getMutexSnapshot()
        val snapshotEntries = speechRecognitionCoordinator.getDiagnosticReportSnapshot(maxEntries)
        val traces = if (snapshotEntries.isNotEmpty()) {
            snapshotEntries.map { it.formattedLine }
        } else {
            speechRecognitionCoordinator.traceHistory.value.take(maxEntries)
        }
        val wakeLogs = wakeWordManager.wakeWordLogs.value.take(maxEntries)
        val voiceCmds = voiceCommandHistory.value.take(maxEntries)
        val relay = relayServerState.value
        val buf = bufferMetrics.value
        val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US)

        val audioGranted = checkRecordAudioPermission()
        val cameraGranted = androidx.core.content.ContextCompat.checkSelfPermission(
            appContext,
            android.Manifest.permission.CAMERA
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val notificationsGranted = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            androidx.core.content.ContextCompat.checkSelfPermission(
                appContext,
                android.Manifest.permission.POST_NOTIFICATIONS
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val errorTraces = traces.filter { line ->
            line.contains("ERROR", ignoreCase = true) ||
                line.contains("EXCEPTION", ignoreCase = true) ||
                line.contains("UNAVAILABLE", ignoreCase = true) ||
                line.contains("ABORTED", ignoreCase = true) ||
                line.contains("OFF-MAIN-THREAD", ignoreCase = true) ||
                line.contains("RATE_LIMITED", ignoreCase = true) ||
                line.contains("WARN", ignoreCase = true)
        }
        val hapticEvents = com.example.voice.AudioCommandSanitizer.getRecentHapticEvents()

        return buildString {
            appendLine("=== GEMINI WAKE GENERAL SESSION DIAGNOSTIC LOG FILE ===")
            appendLine("App Build:       ${com.example.BuildConfig.APPLICATION_ID} v${com.example.BuildConfig.VERSION_NAME} (versionCode ${com.example.BuildConfig.VERSION_CODE})")
            appendLine("Session Started: ${sdf.format(java.util.Date(sessionStartedAtMs))}")
            appendLine("Log Generated:   ${sdf.format(java.util.Date(nowMs))}")
            appendLine("Session Uptime:  ${uptimeSec / 60}m ${uptimeSec % 60}s (${nowMs - sessionStartedAtMs} ms)")
            appendLine("Active Chat:     ${currentChat.value?.title ?: "None"} (id=${_currentChatId.value ?: -1L})")
            appendLine("Loaded Chats:    ${allChats.value.size} | Configured Wake Words: ${allWakeWords.value.size}")
            appendLine("Voice Engine:    ${_voiceEngineMode.value.displayName} | Sensitivity: ${(_wakeWordSensitivity.value * 100).toInt()}%")
            appendLine("Memory Buffer:   Hot RAM=${buf.hotMemoryCount}/${buf.hotBufferSizeLimit} | Total Disk=${buf.totalDiskCount}")
            appendLine()
            appendLine("--- 1. NETWORK & CONNECTIVITY STATE ---")
            appendLine("Network Connection State: ${networkState.value.name}")
            appendLine("Cloud Firestore Sync:     ${_cloudSyncStatus.value}")
            appendLine("Signed-In Account:        ${_currentUserEmail.value ?: "Local / Unauthenticated"}")
            appendLine("Local Sync Relay:         ${relay.bindHost}:${relay.port} | Running=${relay.isRunning} | Clients=${relay.connectedClientsCount} | Deduplicated=${relay.deduplicatedTurnCount}")
            appendLine()
            appendLine("--- 2. PERMISSION & AUDIO FOCUS STATES ---")
            appendLine("RECORD_AUDIO Permission:       ${if (audioGranted) "GRANTED" else "DENIED"}")
            appendLine("CAMERA Permission:             ${if (cameraGranted) "GRANTED" else "DENIED"}")
            appendLine("POST_NOTIFICATIONS Permission: ${if (notificationsGranted) "GRANTED" else "DENIED"}")
            appendLine("Permission Rationale Enabled:  ${_permissionRationaleEnabled.value} | Permission Resets: ${_permissionsResetCount.value}")
            appendLine("Exclusive Audio Focus Held:    ${wakeWordManager.hasAudioFocus.value} | Window Focus: ${_hasWindowFocus.value}")
            appendLine("Hands-Free Radar Active:       ${_isHandsFreeActive.value} | Sleep Mode: ${_isSleepMode.value} (${_sleepModeReason.value.ifBlank { "Awake" }})")
            appendLine("Recognizer Listening:          ${snap.isListening} | WakeManager Listening: ${wakeWordManager.isListening.value}")
            appendLine()
            appendLine("--- 3. RECENT ERROR LOGS & WARNINGS ---")
            appendLine("Active UI Error Message:       ${_errorMessage.value ?: "None"}")
            appendLine("Recognizer Error Counters:     totalErrors=${snap.totalErrors}, transientErrors=${snap.consecutiveTransientErrors}, idleTimeouts=${snap.consecutiveIdleTimeouts}")
            if (errorTraces.isEmpty() && _errorMessage.value.isNullOrBlank()) {
                appendLine("(No error or warning trace entries recorded during this session)")
            } else {
                errorTraces.take(25).forEachIndexed { idx, errLine ->
                    appendLine("Error #${idx + 1}: $errLine")
                }
            }
            appendLine()
            appendLine("--- 4. HAPTIC FEEDBACK & VOICE ACTIVATION TELEMETRY ---")
            appendLine("Total Haptics Triggered: ${com.example.voice.AudioCommandSanitizer.hapticTriggerCount} | Last Pattern: ${com.example.voice.AudioCommandSanitizer.lastHapticPattern?.name ?: "NONE"}")
            if (hapticEvents.isEmpty()) {
                appendLine("(No haptic events triggered yet in this session)")
            } else {
                hapticEvents.take(10).forEachIndexed { idx, evt ->
                    appendLine("Haptic #${idx + 1}: $evt")
                }
            }
            appendLine("Session Voice Commands Recorded: ${voiceCmds.size}")
            voiceCmds.take(10).forEachIndexed { idx, cmd ->
                appendLine("Command #${idx + 1}: [${cmd.commandType.name}] trigger=\"${cmd.triggerPhrase}\" transcript=\"${cmd.recognizedTranscript}\"")
            }
            appendLine()
            appendLine("--- 5. RECENT SESSION TRACE & WAKE EVENT TAIL (${traces.size} traces, ${wakeLogs.size} logs) ---")
            if (traces.isEmpty() && wakeLogs.isEmpty()) {
                appendLine("(No trace entries recorded yet in this session)")
            } else {
                traces.takeLast(20).forEachIndexed { idx, line ->
                    appendLine("Trace #${idx + 1}: $line")
                }
                wakeLogs.filter { !it.wakeWord.startsWith("[SR-Trace]") }.take(10).forEachIndexed { idx, entry ->
                    appendLine("Wake #${idx + 1}: [${sdf.format(java.util.Date(entry.timestamp))}] ${entry.wakeWord} | rms=${String.format(java.util.Locale.US, "%.1f", entry.rmsDb)}dB | ${entry.chatTitle}")
                }
            }
        }.take(com.example.voice.SpeechRecognitionCoordinator.MAX_CLIPBOARD_CHARS)
    }

    /**
     * Builds the per-use general session log file and copies it to the system clipboard safely.
     */
    fun createAndCopyGeneralLogFileToClipboard(context: android.content.Context = getApplication()): String {
        val logContent = buildGeneralSessionLogFile()
        val copyAction = {
            try {
                val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                val clip = android.content.ClipData.newPlainText("Gemini Wake General Session Log", logContent)
                clipboard?.setPrimaryClip(clip)
            } catch (e: Exception) {
                android.util.Log.w("MainViewModel", "Unable to copy general log file to clipboard: ${e.message}")
            }
        }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            copyAction()
        } else {
            viewModelScope.launch(Dispatchers.Main.immediate) {
                copyAction()
            }
        }
        speechRecognitionCoordinator.recordTrace(
            stage = "GENERAL_LOG_FILE_CREATED",
            details = "Copied session general diagnostic log (${logContent.length} chars) to clipboard"
        )
        return logContent
    }

    /**
     * Evaluates partial or final SpeechRecognizer transcripts for wake-words, follow-up queries,
     * and hands-free commands (Dictate, Send, Heartbeat).
     * Returns true if a wake-word or terminal command was triggered.
     */
    fun processSpeechRecognizerResults(candidates: List<String>?, isFinal: Boolean): Boolean {
        val rawList = candidates
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() && !ChatMessage.isLegacyAudioPlaceholder(it) }
            .orEmpty()
        if (rawList.isEmpty()) return false

        val primaryTranscript = rawList.first().trim()

        // 0a. Check Wake-Up Voice Command ("Gemini, wake up") to exit Sleep Mode
        if (com.example.voice.AudioCommandSanitizer.containsWakeUpCommand(primaryTranscript)) {
            if (isFinal) {
                com.example.voice.AudioCommandSanitizer.playVoiceCommandHaptic(
                    getApplication(),
                    "Wake Up (\"$primaryTranscript\")"
                )
                exitSleepModeAndResumeListening(reason = "Voice command: \"$primaryTranscript\"")
                webLinkHistoryManager.recordVoiceCommand(
                    commandType = VoiceCommandType.WAKE_UP,
                    triggerPhrase = com.example.voice.AudioCommandSanitizer.DEFAULT_WAKE_UP_COMMAND,
                    recognizedTranscript = primaryTranscript,
                    chatTitle = currentChat.value?.title
                )
            }
            return isFinal
        }

        // 0b. Check Sleep Voice Command ("Gemini, sleep") to temporarily disable the wake word listener
        if (com.example.voice.AudioCommandSanitizer.containsSleepCommand(primaryTranscript)) {
            if (isFinal) {
                com.example.voice.AudioCommandSanitizer.playVoiceCommandHaptic(
                    getApplication(),
                    "Sleep (\"$primaryTranscript\")"
                )
                enterSleepMode(reason = "Voice command: \"$primaryTranscript\"")
                webLinkHistoryManager.recordVoiceCommand(
                    commandType = VoiceCommandType.SLEEP,
                    triggerPhrase = com.example.voice.AudioCommandSanitizer.DEFAULT_SLEEP_COMMAND,
                    recognizedTranscript = primaryTranscript,
                    chatTitle = currentChat.value?.title
                )
            }
            return isFinal
        }

        // If in sleep mode, ignore normal wake word and dictation triggers until woken up
        if (_isSleepMode.value) {
            return false
        }

        // 0b. Screen Voice-to-Text Input (preempts Hands-Free cleanly and auto-resumes Hands-Free upon completion)
        if (_isVoiceToTextInputActive.value) {
            val liveText = rawList.firstOrNull { it.isNotBlank() } ?: primaryTranscript
            _voiceToTextLiveTranscript.value = liveText
            if (isFinal) {
                _isVoiceToTextInputActive.value = false
                isManualDictationOverrideActive = false
                _isInChatDictationActive.value = false
                speechRecognitionCoordinator.setInChatDictationMode(false)
                val cb = onVoiceToTextResultCallback
                onVoiceToTextResultCallback = null
                _voiceToTextLiveTranscript.value = ""
                cb?.invoke(liveText.trim())
                speechRecognitionCoordinator.stopListening(markIntentionallyPaused = !_isHandsFreeActive.value)
                wakeWordManager.setUserVoiceTurn(false)
                rearmHandsFreeListeningIfEligible(reason = "voice_to_text_final_resume")
                return true
            }
            return false
        }

        // 0c. Check Voice History or Screen/Category Navigation Commands ("open history", "open settings", "filter by work", etc.)
        //     Suspends active microphone/AudioRecord FIRST and navigates purely in-app via StateFlow.
        val activeWakeWordsForHistory = (
            allChats.value.mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
                wakeWordManager.getActiveChats().mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
                allWakeWords.value.filter { it.isEnabled }.map { it.phrase }
            ).distinct()
        val matchedHistoryCandidate = rawList.firstOrNull { candidate ->
            com.example.voice.AudioCommandSanitizer.isVoiceHistoryNavigationCommand(
                candidate,
                activeWakeWordsForHistory
            )
        }
        if (matchedHistoryCandidate != null) {
            wakeWordManager.updateLastHeardText(matchedHistoryCandidate)
            if (isFinal) {
                com.example.voice.AudioCommandSanitizer.playVoiceCommandHaptic(
                    getApplication(),
                    "Voice History Navigation (\"$matchedHistoryCandidate\")"
                )
                dispatchVoiceNavigationCommand(
                    route = "history",
                    rawTranscript = matchedHistoryCandidate
                )
                return true
            }
            return false
        }

        val matchedNavigationOrCategoryCandidate = rawList.firstOrNull { candidate ->
            val action = voiceCommandDispatcher.parseCommand(
                rawTranscript = candidate,
                customWakeWords = activeWakeWordsForHistory,
                availableCategories = availableCategories.value
            )
            action is com.example.voice.VoiceCommandAction.NavigateToScreen ||
                action is com.example.voice.VoiceCommandAction.SelectCategoryFilter ||
                action is com.example.voice.VoiceCommandAction.OpenExternalUrl
        }
        if (matchedNavigationOrCategoryCandidate != null) {
            wakeWordManager.updateLastHeardText(matchedNavigationOrCategoryCandidate)
            if (isFinal) {
                com.example.voice.AudioCommandSanitizer.playVoiceCommandHaptic(
                    getApplication(),
                    "Voice Navigation (\"$matchedNavigationOrCategoryCandidate\")"
                )
                executeInChatVoiceActionCommand(
                    rawTranscript = matchedNavigationOrCategoryCandidate,
                    targetChatId = _currentChatId.value
                )
                return true
            }
            return false
        }

        // 1. Check Heartbeat Trigger
        if (com.example.voice.AudioCommandSanitizer.containsHeartbeatTrigger(primaryTranscript, _heartbeatTrigger.value)) {
            if (isFinal) {
                wakeWordManager.onHandsFreeHeartbeat?.invoke()
                com.example.voice.AudioCommandSanitizer.playHeartbeatConfirmation(getApplication())
            }
            return isFinal
        }

        // 2. Check Send Trigger
        if (com.example.voice.AudioCommandSanitizer.containsSendTrigger(primaryTranscript, _sendTrigger.value)) {
            if (isFinal) {
                com.example.voice.AudioCommandSanitizer.playVoiceCommandHaptic(
                    getApplication(),
                    "Send (${_sendTrigger.value})"
                )
                wakeWordManager.onHandsFreeSend?.invoke(primaryTranscript)
            }
            return isFinal
        }

        // 3. Check Dictate Trigger
        if (com.example.voice.AudioCommandSanitizer.containsDictateTrigger(primaryTranscript, _dictateTrigger.value)) {
            val extracted = sanitizeValidWakeQuery(
                com.example.voice.AudioCommandSanitizer.extractContentAfterDictate(
                    primaryTranscript,
                    _dictateTrigger.value
                )
            )
            if (extracted != null) {
                _currentDraftText.value = ""
                wakeWordManager.updateLastHeardText(extracted)
                if (isFinal) {
                    com.example.voice.AudioCommandSanitizer.playVoiceCommandHaptic(
                        getApplication(),
                        "Dictate (${_dictateTrigger.value})"
                    )
                    _currentDraftText.value = ""
                    webLinkHistoryManager.recordVoiceCommand(
                        commandType = VoiceCommandType.DICTATE,
                        triggerPhrase = _dictateTrigger.value,
                        recognizedTranscript = extracted,
                        chatTitle = currentChat.value?.title
                    )
                    if (!executeInChatVoiceActionCommand(extracted, _currentChatId.value)) {
                        sendMessage(text = extracted, triggeredByWakeWord = true)
                    }
                    return true
                }
            }
            return false
        }

        // 3b. Explicit In-Chat Dictation Mode:
        // Leave _currentDraftText completely clear and on final transcripts directly invoke sendMessage(text = cleanPrompt, triggeredByWakeWord = true).
        if (_isInChatDictationActive.value || speechRecognitionCoordinator.isInChatDictationMode) {
            _isInChatDictationActive.value = true
            val activeWakeWords = (
                allChats.value.mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
                    wakeWordManager.getActiveChats().mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
                    allWakeWords.value.filter { it.isEnabled }.map { it.phrase }
                ).distinct()
            val (detectedWakePrefix, scrubbed) = com.example.voice.SpeechRecognitionCoordinator.extractWakeTriggeredTranscript(
                rawTranscript = primaryTranscript,
                customWakeWords = activeWakeWords
            )
            if (detectedWakePrefix && scrubbed.isBlank()) {
                // Never abort active dictation if a bare wake phrase is spoken while already in DICTATING
                speechRecognitionCoordinator.setInChatDictationMode(true)
                return true
            }
            val cleanPrompt = sanitizeValidWakeQuery(scrubbed)
            if (cleanPrompt != null &&
                !com.example.voice.AudioCommandSanitizer.isSystemOrCommandStatusString(
                    text = cleanPrompt,
                    dictateTrigger = _dictateTrigger.value,
                    sendTrigger = _sendTrigger.value,
                    heartbeatTrigger = _heartbeatTrigger.value
                )
            ) {
                _currentDraftText.value = ""
                _dictationPreviewText.value = cleanPrompt
                wakeWordManager.updateLastHeardText(cleanPrompt)
                if (isFinal) {
                    val wasManualDictation = isManualDictationOverrideActive
                    val autoSendManualMic = com.example.util.AppSettingsManager.isAutoSendAfterManualMicDictationEnabled(getApplication())
                    val shouldAutoSend = !wasManualDictation || autoSendManualMic
                    try {
                        com.example.voice.AudioCommandSanitizer.playVoiceCommandHaptic(
                            getApplication(),
                            "In-Chat Mic Dictation"
                        )
                        isManualDictationOverrideActive = false
                        speechRecognitionCoordinator.setManualHoldActive(false, "in_chat_dictation_final")
                        _isInChatDictationActive.value = false
                        speechRecognitionCoordinator.setInChatDictationMode(false, forceClearWakeLatch = true)
                        wakeWordManager.setUserVoiceTurn(false)
                        _dictationPreviewText.value = ""
                        wakeWordManager.clearLastHeardText()
                        if (shouldAutoSend) {
                            hasPendingManualMicDraftEdit = false
                            _currentDraftText.value = ""
                            _lastDispatchedVoicePrompt.value = cleanPrompt
                            webLinkHistoryManager.recordVoiceCommand(
                                commandType = VoiceCommandType.DICTATE,
                                triggerPhrase = "In-Chat Mic Dictation",
                                recognizedTranscript = cleanPrompt,
                                chatTitle = currentChat.value?.title
                            )
                            if (!executeInChatVoiceActionCommand(cleanPrompt, _currentChatId.value)) {
                                sendMessage(text = cleanPrompt, triggeredByWakeWord = true)
                            }
                        } else {
                            hasPendingManualMicDraftEdit = true
                            _currentDraftText.value = cleanPrompt
                            speechRecognitionCoordinator.stopListening(markIntentionallyPaused = !_isHandsFreeActive.value)
                        }
                    } finally {
                        resumePassiveWakeLoopAfterTurnFinally("in_chat_dictation_final_transcript")
                    }
                    return true
                }
            }
            return false
        }

        // 4. Check Wake-Word Phrases across all recognition candidates
        for (candidate in rawList) {
            val wakeMatch = wakeWordManager.matchWakePhraseInTranscript(candidate)
            if (wakeMatch != null) {
                val now = System.currentTimeMillis()
                val customWordsForMatch = listOfNotNull(
                    wakeMatch.matchedWakeWord.takeIf { it.isNotBlank() },
                    wakeMatch.matchedChat?.wakeWord?.takeIf { it.isNotBlank() }
                ).distinct()
                val strippedFollowUp = wakeMatch.followUpQuery?.let { rawFollowUp ->
                    com.example.voice.SpeechRecognitionCoordinator.extractWakeTriggeredTranscript(
                        rawTranscript = rawFollowUp,
                        customWakeWords = customWordsForMatch
                    ).second.trim()
                }?.let { sanitizeValidWakeQuery(it) }

                // If user is still speaking a follow-up query during partial results, wait for final result
                // so the entire follow-up question is captured in one breath.
                if (!isFinal && !strippedFollowUp.isNullOrBlank()) {
                    wakeWordManager.updateLastHeardText(strippedFollowUp)
                    return false
                }
                if (!isFinal && now - lastPartialWakeMatchMs < 1500L) {
                    return false
                }
                lastPartialWakeMatchMs = now
                // 1. The exact moment the wake word is detected, immediately invoke synchronous release
                //    BEFORE firing any navigation intent, chat selection, or state update.
                _isWakeHandoffInProgress.value = true
                com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("wake_word_detected")
                com.example.voice.AudioCommandSanitizer.playWakeWordHaptic(
                    getApplication(),
                    wakeMatch.matchedWakeWord
                )
                stopSpeechRecognizerInternal(markIntentionallyPaused = false)
                audioRecorder.stopAndReleaseHardware()
                wakeWordManager.stopAndReleaseAudioRecordSynchronously()
                wakeWordManager.abandonExclusiveAudioFocus()
                _currentDraftText.value = ""
                val availableChats = getAvailableActiveChatsSync()
                if (availableChats.isEmpty() && wakeMatch.matchedChat == null) {
                    triggerNoChatsFoundEmptyState(
                        matchedPhrase = wakeMatch.matchedWakeWord,
                        initialQuery = strippedFollowUp,
                        source = "speech_recognizer_wake_match"
                    )
                    return true
                }
                if (strippedFollowUp != null) {
                    _lastDispatchedVoicePrompt.value = strippedFollowUp
                    _pendingWakeQuery.value = strippedFollowUp
                    val validatedPending = sanitizeValidWakeQuery(_pendingWakeQuery.value)
                    _pendingWakeQuery.value = null
                    if (validatedPending != null) {
                        lastDirectVoiceDispatchPrompt = validatedPending
                        lastDirectVoiceDispatchAtMs = System.currentTimeMillis()
                        val handledAsAction = executeInChatVoiceActionCommand(
                            validatedPending,
                            wakeMatch.matchedChat?.id ?: _currentChatId.value
                        )
                        if (handledAsAction) {
                            _isWakeHandoffInProgress.value = false
                            wakeWordManager.setUserVoiceTurn(false)
                            _currentDraftText.value = ""
                            return true
                        }
                        releaseMicAndAudioFocusForWakeHandoffAndTts("wake_word_detected")
                        sendMessage(text = validatedPending, triggeredByWakeWord = true)
                    }
                } else {
                    _pendingWakeQuery.value = null
                }
                val currentlyOpenChat = _currentChatId.value?.takeIf { id ->
                    id > 0L && _currentScreen.value is com.example.Screen.Chat
                }?.let { openId ->
                    availableChats.firstOrNull { it.id == openId }
                        ?: currentChat.value?.takeIf { it.id == openId }
                        ?: allChats.value.firstOrNull { it.id == openId }
                }
                val normalizedMatchedPhrase = wakeMatch.matchedWakeWord
                    .trim()
                    .replace(Regex("""^(?:hey|ok|okay|hi)\s+""", RegexOption.IGNORE_CASE), "")
                    .lowercase(java.util.Locale.US)
                val normalizedOpenChatWake = currentlyOpenChat?.wakeWord
                    ?.trim()
                    ?.replace(Regex("""^(?:hey|ok|okay|hi)\s+""", RegexOption.IGNORE_CASE), "")
                    ?.lowercase(java.util.Locale.US)
                val isGeneralOrOpenChatWake = currentlyOpenChat != null && (
                    normalizedMatchedPhrase in setOf("gemini", "jimmy", "open") ||
                        (!normalizedOpenChatWake.isNullOrBlank() && normalizedMatchedPhrase == normalizedOpenChatWake)
                    )
                val routedTargetChat = if (isGeneralOrOpenChatWake) {
                    currentlyOpenChat
                } else {
                    wakeMatch.matchedChat
                        ?: currentlyOpenChat
                        ?: availableChats.firstOrNull { it.isDefaultWakeChat }
                        ?: availableChats.firstOrNull()
                }
                val targetChatId = routedTargetChat?.id ?: _currentChatId.value ?: -1L
                val wasAlreadyInTargetChat = currentlyOpenChat != null && currentlyOpenChat.id == targetChatId
                if (targetChatId > 0L) {
                    if (!wasAlreadyInTargetChat) {
                        openChat(targetChatId)
                    }
                    _currentScreen.value = com.example.Screen.ChatDetail(targetChatId)
                    savedStateHandle[KEY_SAVED_ACTIVE_CHAT_ID] = targetChatId
                }
                val spotterTel = com.example.voice.LocalKeywordSpotterEngine.telemetryState.value
                com.example.voice.WakeWordRoutingEngine.recordVoiceInteraction(
                    context = getApplication(),
                    detectedWakePhrase = wakeMatch.matchedWakeWord,
                    rawTranscript = candidate,
                    followUpQuery = strippedFollowUp,
                    confidenceScore = spotterTel.combinedSpotterConfidence.takeIf { it > 0f } ?: 0.91f,
                    acousticRmsDb = spotterTel.computedRmsDb.takeIf { it > 0f } ?: 46.5f,
                    routingOutcome = if (wakeMatch.matchedChat != null) {
                        com.example.voice.VoiceRoutingOutcome.ROUTED_TO_CHAT
                    } else {
                        com.example.voice.VoiceRoutingOutcome.FALLBACK_CHAT
                    },
                    targetChatId = routedTargetChat?.id,
                    targetChatTitle = routedTargetChat?.title,
                    routingDetail = if (wakeMatch.matchedChat != null) {
                        "Matched custom wake phrase \"${wakeMatch.matchedWakeWord}\" -> routed to \"${routedTargetChat?.title}\""
                    } else {
                        "Matched general wake phrase \"${wakeMatch.matchedWakeWord}\" -> routed to fallback chat \"${routedTargetChat?.title ?: "Default"}\""
                    }
                )
                wakeWordManager.onKeywordHit(
                    keyword = wakeMatch.matchedWakeWord,
                    initialQuery = strippedFollowUp,
                    targetChatIdOverride = routedTargetChat?.id
                )
                if (strippedFollowUp == null &&
                    !_isSleepMode.value &&
                    !speechRecognitionCoordinator.isInChatDictationMode &&
                    !speechRecognitionCoordinator.hasPendingWakeHandoffSettle &&
                    !isWakeAutoNavigationBlockedOnCurrentScreen()
                ) {
                    startHandsFreeInChatDictationAfterWake(wakeMatch.matchedWakeWord)
                }
                _currentDraftText.value = ""
                return true
            }
        }

        // 5. Follow-up Voice Turn (only when an explicit wake-word turn is already active):
        // Do NOT pipe ambient transcripts into _currentDraftText; keep _currentDraftText blank and directly invoke sendMessage.
        if (isUserVoiceTurn.value) {
            val activeWakeWords = (
                allChats.value.mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
                    wakeWordManager.getActiveChats().mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
                    allWakeWords.value.filter { it.isEnabled }.map { it.phrase }
                ).distinct()
            val (_, scrubbed) = com.example.voice.SpeechRecognitionCoordinator.extractWakeTriggeredTranscript(
                rawTranscript = primaryTranscript,
                customWakeWords = activeWakeWords
            )
            val cleanPrompt = sanitizeValidWakeQuery(scrubbed)
            if (cleanPrompt != null &&
                !com.example.voice.AudioCommandSanitizer.isSystemOrCommandStatusString(
                    text = cleanPrompt,
                    dictateTrigger = _dictateTrigger.value,
                    sendTrigger = _sendTrigger.value,
                    heartbeatTrigger = _heartbeatTrigger.value
                )
            ) {
                wakeWordManager.updateLastHeardText(cleanPrompt)
                if (isFinal) {
                    wakeWordManager.setUserVoiceTurn(false)
                    _currentDraftText.value = ""
                    _lastDispatchedVoicePrompt.value = cleanPrompt
                    webLinkHistoryManager.recordVoiceCommand(
                        commandType = VoiceCommandType.VOICE_TURN,
                        triggerPhrase = currentChat.value?.wakeWord?.ifBlank { "Voice Input" } ?: "Voice Input",
                        recognizedTranscript = cleanPrompt,
                        chatTitle = currentChat.value?.title
                    )
                    if (!executeInChatVoiceActionCommand(cleanPrompt, _currentChatId.value)) {
                        sendMessage(text = cleanPrompt, triggeredByWakeWord = true)
                    }
                    if (_isHandsFreeActive.value && !_isSleepMode.value) {
                        scheduleSpeechRecognizerRestart(
                            delayMs = com.example.voice.SpeechRecognitionCoordinator.DEFAULT_RESTART_DEBOUNCE_MS,
                            allowDuringUserVoiceTurn = true
                        )
                    }
                    return true
                }
            }
        }
        return false
    }

    private fun scheduleSpeechRecognizerRestart(
        delayMs: Long = com.example.voice.SpeechRecognitionCoordinator.DEFAULT_RESTART_DEBOUNCE_MS,
        allowDuringUserVoiceTurn: Boolean = false
    ) {
        if (_isSleepMode.value ||
            (lowPowerModeEnabled.value && !_isInChatDictationActive.value) ||
            (!allowDuringUserVoiceTurn && isUserVoiceTurn.value && !_isInChatDictationActive.value)
        ) {
            return
        }
        speechRecognitionCoordinator.scheduleDebouncedRestart(
            delayMs = delayMs.coerceAtLeast(com.example.voice.SpeechRecognitionCoordinator.MIN_RESTART_DEBOUNCE_MS)
        )
    }

    /**
     * Explicitly stops and releases any active AudioRecord instances in WakeWordVoiceService,
     * AudioRecorder, and WakeWordManager before SpeechRecognizer.startListening() is called,
     * guaranteeing that legacy/service PCM AudioRecord and SpeechRecognizer NEVER run concurrently.
     */
    fun releaseAllNativeAudioRecordTracksForSpeechRecognizer(
        reason: String = "prepare_hardware_for_speech_recognizer"
    ) {
        com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously(reason)
        audioRecorder.stopAndReleaseHardware()
        wakeWordManager.stopAndReleaseAudioRecordSynchronously()
    }

    private fun startSpeechRecognizerInternal(userInitiated: Boolean = false): Boolean {
        wakeWordManager.isExternalSpeechRecognizerActive = true
        return speechRecognitionCoordinator.startListening(userInitiated = userInitiated)
    }

    private fun stopSpeechRecognizerInternal(markIntentionallyPaused: Boolean = false) {
        wakeWordManager.updateExternalListeningState(false)
        if (markIntentionallyPaused || (!speechRecognitionCoordinator.isInChatDictationMode && !_isWakeHandoffInProgress.value)) {
            wakeWordManager.isExternalSpeechRecognizerActive = false
            com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
        }
        speechRecognitionCoordinator.stopListening(markIntentionallyPaused = markIntentionallyPaused)
    }

    private fun destroySpeechRecognizerInternal(markIntentionallyPaused: Boolean = true) {
        wakeWordManager.updateExternalListeningState(false)
        wakeWordManager.isExternalSpeechRecognizerActive = false
        speechRecognitionCoordinator.destroy(markIntentionallyPaused = markIntentionallyPaused)
    }

    /**
     * Starts continuous Hands-Free listening:
     * - On `Screen.Chat` with Hands-Free ON: enters continuous active `SpeechRecognizer` Chat listening (`listening = true`).
     * - On `Screen.Home` / foreground with Hands-Free ON and `SpeechRecognizer` available: starts foreground
     *   `SpeechRecognitionCoordinator` wake listening (`listening = true`) with zero duplicate `AudioRecord`.
     * - Otherwise (e.g. headless spotter / no `RecognitionService`): falls back to `WakeWordManager` PCM spotter.
     */
    fun startContinuousWakeWordListening(userInitiated: Boolean = false) {
        if (lowPowerModeEnabled.value) {
            wakeWordManager.setStatusMessage("Low Power Mode active — background wake-word listener disabled (UI mic button ready)")
            return
        }
        if (!ensureMicrophonePermission(startWakeListeningWhenGranted = true)) {
            return
        }
        if (_isInChatDictationActive.value ||
            speechRecognitionCoordinator.isInChatDictationMode ||
            isUiMicDebouncePending ||
            (isUserVoiceTurn.value && !_isInChatDictationActive.value) ||
            _isSleepMode.value
        ) {
            return
        }
        if (!userInitiated && (
                _isWakeHandoffInProgress.value ||
                    textToSpeechManager.isSpeaking.value ||
                    textToSpeechManager.hasPendingSettlingDelay ||
                    speechRecognitionCoordinator.isProcessing ||
                    _isNavigatingViaVoiceCommand.value ||
                    _isGenerating.value
                )
        ) {
            return
        }
        speechRecognitionCoordinator.setIntentionallyPaused(false)
        com.example.voice.WakeWordVoiceService.setIntentionallyPaused(false)
        com.example.voice.WakeWordVoiceService.isForegroundHandsFreeClientActive =
            isAppInForeground && _hasWindowFocus.value
        if (com.example.voice.WakeWordVoiceService.isForegroundHandsFreeClientActive) {
            // Release any duplicate background service AudioRecord so bare Screen.Home has zero VOICE_RECOGNITION focus competition
            com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("foreground_viewmodel_owns_mic")
        }
        viewModelScope.launch(Dispatchers.Main.immediate) {
            if (_isInChatDictationActive.value ||
                speechRecognitionCoordinator.isInChatDictationMode ||
                isUiMicDebouncePending
            ) {
                return@launch
            }
            if (_isHandsFreeActive.value &&
                isAppInForeground &&
                _hasWindowFocus.value &&
                shouldMaintainContinuousChatDictation()
            ) {
                startHandsFreeInChatDictationAfterWake(
                    matchedWakePhrase = "Hands-Free Continuous",
                    playHaptic = false
                )
                return@launch
            }
            if (_isHandsFreeActive.value &&
                isAppInForeground &&
                _hasWindowFocus.value &&
                android.speech.SpeechRecognizer.isRecognitionAvailable(getApplication())
            ) {
                wakeWordManager.isExternalSpeechRecognizerActive = true
                com.example.voice.WakeWordVoiceService.isForegroundCoordinatorOwningMic = true
                com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(true)
                speechRecognitionCoordinator.startListening(
                    userInitiated = userInitiated,
                    bypassRateLimit = true,
                    reason = if (userInitiated) "user_hands_free_toggle" else "hands_free_passive_wake"
                )
                return@launch
            }
            if (!speechRecognitionCoordinator.isListening.value &&
                !speechRecognitionCoordinator.shouldAbortListening()
            ) {
                wakeWordManager.isExternalSpeechRecognizerActive = false
                com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
                wakeWordManager.startContinuousListening(forceActiveTurn = false)
            }
        }
    }

    /**
     * Stops continuous wake-word listening across both SpeechRecognizer and WakeWordManager.
     * When [markIntentionallyPaused] is `true` (feature turned off), destroys the SpeechRecognizer
     * instance to fully release the Processing Mutex.
     */
    fun stopContinuousWakeWordListening(markIntentionallyPaused: Boolean = true) {
        _isInChatDictationActive.value = false
        speechRecognitionCoordinator.setInChatDictationMode(false)
        com.example.voice.WakeWordVoiceService.isForegroundHandsFreeClientActive = false
        if (markIntentionallyPaused) {
            com.example.voice.WakeWordVoiceService.setIntentionallyPaused(true)
            destroySpeechRecognizerInternal(markIntentionallyPaused = true)
        } else {
            stopSpeechRecognizerInternal(markIntentionallyPaused = false)
        }
        wakeWordManager.stopContinuousListening()
    }

    /**
     * Decisively stops SpeechRecognitionCoordinator, releases all native AudioRecord hardware,
     * and abandons exclusive audio focus BEFORE Gemini model inference or TTS audio playback begins.
     */
    fun releaseMicAndAudioFocusForWakeHandoffAndTts(
        reason: String = "wake_word_or_tts_handoff",
        enterProcessing: Boolean = false
    ) {
        _isInChatDictationActive.value = false
        speechRecognitionCoordinator.setManualHoldActive(false, reason)
        speechRecognitionCoordinator.setInChatDictationMode(false)
        if (enterProcessing) {
            if (isStreamingVoicePlayerInitialized) {
                runCatching { streamingVoicePlayer.stop() }
            }
            if (isTextToSpeechManagerInitialized) {
                runCatching { textToSpeechManager.stop() }
            }
            speechRecognitionCoordinator.setProcessingState(true, lockForActiveTurn = true)
        }
        stopSpeechRecognizerInternal(markIntentionallyPaused = false)
        com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously(reason)
        audioRecorder.stopAndReleaseHardware()
        wakeWordManager.completeChatTurnAndReleaseMic()
        wakeWordManager.stopAndReleaseAudioRecordSynchronously()
        wakeWordManager.abandonExclusiveAudioFocus()
    }

    /**
     * Toggles continuous wake-word listening and hands-free mode together via [toggleHandsFreeVoice].
     */
    fun toggleContinuousWakeWordListening() {
        toggleHandsFreeVoice()
    }

    private val _currentDraftText = MutableStateFlow("")
    val currentDraftText: StateFlow<String> = _currentDraftText.asStateFlow()

    private val _lastHeartbeatPingTime = MutableStateFlow<Long?>(null)
    val lastHeartbeatPingTime: StateFlow<Long?> = _lastHeartbeatPingTime.asStateFlow()

    val customPrompts: StateFlow<List<com.example.data.model.PromptTemplate>> = promptRepository.prompts

    private val _wakeWordSensitivity = MutableStateFlow(appPrefs.getFloat("wake_word_sensitivity", 0.78f))
    val wakeWordSensitivity: StateFlow<Float> = _wakeWordSensitivity.asStateFlow()
    val voiceSensitivity: StateFlow<Float>
        get() = wakeWordSensitivity

    private val _isSleepMode = MutableStateFlow(false)
    val isSleepMode: StateFlow<Boolean> = _isSleepMode.asStateFlow()

    private val _sleepModeReason = MutableStateFlow("")
    val sleepModeReason: StateFlow<String> = _sleepModeReason.asStateFlow()

    private val _backgroundCueOnlyMode = MutableStateFlow(appPrefs.getBoolean("background_cue_only_mode", true))
    val backgroundCueOnlyMode: StateFlow<Boolean> = _backgroundCueOnlyMode.asStateFlow()

    private val _wakeReadyVisualCue = MutableStateFlow<WakeReadyCueState?>(null)
    val wakeReadyVisualCue: StateFlow<WakeReadyCueState?> = _wakeReadyVisualCue.asStateFlow()

    val allWakeWordSamples: StateFlow<List<WakeWordSample>> =
        flow {
            emitAll(repository.getAllWakeWordSamplesFlow())
        }
            .flowOn(Dispatchers.IO)
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = emptyList()
            )

    fun setBackgroundCueOnlyMode(enabled: Boolean) {
        _backgroundCueOnlyMode.value = enabled
        appPrefs.edit().putBoolean("background_cue_only_mode", enabled).apply()
    }

    fun dismissWakeReadyVisualCue() {
        _wakeReadyVisualCue.value = null
    }

    private val wakeHandoffEventCounter = java.util.concurrent.atomic.AtomicLong(0L)
    private var wakeHandoffAutoHideJob: kotlinx.coroutines.Job? = null
    private var wakeHandoffWatchdogJob: kotlinx.coroutines.Job? = null

    private val _wakeHandoffVisualState = MutableStateFlow<com.example.ui.components.WakeHandoffVisualState?>(null)
    val wakeHandoffVisualState: StateFlow<com.example.ui.components.WakeHandoffVisualState?> =
        _wakeHandoffVisualState.asStateFlow()

    fun isCustomWakePhrase(phrase: String): Boolean {
        val clean = phrase.trim()
        if (clean.isEmpty()) return false
        if (com.example.voice.LocalKeywordSpotterEngine.hasCustomWakeWordTemplate(clean)) {
            return true
        }
        return clean.lowercase(java.util.Locale.US) !in BUILT_IN_DEFAULT_WAKE_PHRASES
    }

    fun triggerWakeHandoffVisualIndicator(
        matchedPhrase: String,
        targetChatId: Long = 0L,
        targetChatTitle: String = "",
        initialStage: com.example.ui.components.WakeHandoffStage = com.example.ui.components.WakeHandoffStage.DETECTED,
        detectedInBackground: Boolean = false,
        followUpQuery: String? = null,
        watchdogTimeoutMs: Long = WAKE_HANDOFF_SAFETY_WATCHDOG_MS
    ) {
        val cleanPhrase = matchedPhrase.trim().ifBlank { customWakeWordPhrase.value.ifBlank { "Hey Gemini" } }
        val customFlag = isCustomWakePhrase(cleanPhrase)
        val eventId = wakeHandoffEventCounter.incrementAndGet()

        wakeHandoffAutoHideJob?.cancel()
        wakeHandoffAutoHideJob = null
        wakeHandoffWatchdogJob?.cancel()

        val state = com.example.ui.components.WakeHandoffVisualState(
            eventId = eventId,
            matchedPhrase = cleanPhrase,
            isCustomWakeWord = customFlag,
            targetChatId = targetChatId,
            targetChatTitle = targetChatTitle,
            stage = initialStage,
            detectedInBackground = detectedInBackground,
            followUpQuery = followUpQuery
        )
        _wakeHandoffVisualState.value = state
        com.example.util.VoiceCrashlyticsMonitor.setVoiceCustomKey("wake_handoff_stage", initialStage.name)
        com.example.util.VoiceCrashlyticsMonitor.setVoiceCustomKey("last_wake_phrase", cleanPhrase)
        com.example.util.VoiceCrashlyticsMonitor.setVoiceCustomKey("last_wake_is_custom", customFlag.toString())
        com.example.util.VoiceCrashlyticsMonitor.logVoiceBreadcrumb(
            stage = "WAKE_HANDOFF_${initialStage.name}",
            details = "custom=$customFlag chatId=$targetChatId bg=$detectedInBackground"
        )

        if (watchdogTimeoutMs > 0L) {
            wakeHandoffWatchdogJob = viewModelScope.launch {
                kotlinx.coroutines.delay(watchdogTimeoutMs)
                if (_wakeHandoffVisualState.value?.eventId == eventId) {
                    dismissWakeHandoffVisualIndicator()
                }
            }
        }
    }

    fun updateWakeHandoffVisualStage(
        stage: com.example.ui.components.WakeHandoffStage,
        targetChatId: Long? = null,
        targetChatTitle: String? = null,
        followUpQuery: String? = null,
        autoHideAfterMs: Long? = null
    ) {
        val current = _wakeHandoffVisualState.value ?: return
        val updated = current.copy(
            stage = stage,
            targetChatId = targetChatId ?: current.targetChatId,
            targetChatTitle = targetChatTitle ?: current.targetChatTitle,
            followUpQuery = followUpQuery ?: current.followUpQuery
        )
        _wakeHandoffVisualState.value = updated
        com.example.util.VoiceCrashlyticsMonitor.setVoiceCustomKey("wake_handoff_stage", stage.name)
        com.example.util.VoiceCrashlyticsMonitor.logVoiceBreadcrumb(
            stage = "WAKE_HANDOFF_${stage.name}",
            details = "eventId=${updated.eventId} chatId=${updated.targetChatId}"
        )

        if (autoHideAfterMs != null) {
            val expectedEventId = updated.eventId
            wakeHandoffAutoHideJob?.cancel()
            wakeHandoffAutoHideJob = viewModelScope.launch {
                kotlinx.coroutines.delay(autoHideAfterMs.coerceAtLeast(100L))
                if (_wakeHandoffVisualState.value?.eventId == expectedEventId) {
                    dismissWakeHandoffVisualIndicator()
                }
            }
        }
    }

    fun notifyWakeHandoffMicOpened() {
        val current = _wakeHandoffVisualState.value ?: return
        if (current.stage == com.example.ui.components.WakeHandoffStage.DETECTED ||
            current.stage == com.example.ui.components.WakeHandoffStage.ROUTING_HANDOFF
        ) {
            updateWakeHandoffVisualStage(
                stage = com.example.ui.components.WakeHandoffStage.MIC_READY,
                autoHideAfterMs = WAKE_HANDOFF_MIC_READY_AUTO_HIDE_MS
            )
        }
    }

    fun dismissWakeHandoffVisualIndicator() {
        wakeHandoffAutoHideJob?.cancel()
        wakeHandoffAutoHideJob = null
        wakeHandoffWatchdogJob?.cancel()
        wakeHandoffWatchdogJob = null
        _wakeHandoffVisualState.value = null
        com.example.util.VoiceCrashlyticsMonitor.setVoiceCustomKey("wake_handoff_stage", "IDLE")
    }

    /**
     * Temporarily disables the wake word listener (Sleep Mode) and displays visual feedback.
     * Can be triggered via the "Gemini, sleep" voice command or a UI tap.
     */
    fun enterSleepMode(reason: String = "Say \"Gemini, wake up\" or tap Wake Up to resume") {
        _isSleepMode.value = true
        _sleepModeReason.value = reason
        com.example.voice.AudioCommandSanitizer.playRadarToggleHaptic(
            context = getApplication(),
            isActivating = false,
            reason = "Entered Sleep Mode ($reason)"
        )
        audioRecorder.setIntentionallyPaused(true)
        speechRecognitionCoordinator.setSleeping(true)
        wakeWordManager.isExternalSpeechRecognizerActive = false
        wakeWordManager.enterSleepMode(reason)
        com.example.voice.WakeWordVoiceService.setSleepMode(true)
        com.example.voice.WakeWordVoiceService.startServiceSafely(
            context = getApplication(),
            action = com.example.voice.WakeWordVoiceService.ACTION_ENTER_SLEEP_MODE
        )
        wakeWordManager.stopContinuousListening()
        wakeWordManager.setStatusMessage("Sleep Mode active — tap Wake Up or say \"Gemini, wake up\"")
    }

    /**
     * Re-enables the wake word listener from Sleep Mode via UI tap or "Gemini, wake up" voice command.
     */
    fun exitSleepModeAndResumeListening(reason: String = "Listening resumed") {
        _isSleepMode.value = false
        _sleepModeReason.value = ""
        com.example.voice.AudioCommandSanitizer.playRadarToggleHaptic(
            context = getApplication(),
            isActivating = true,
            reason = "Exited Sleep Mode ($reason)"
        )
        audioRecorder.setIntentionallyPaused(false)
        speechRecognitionCoordinator.setSleeping(false)
        wakeWordManager.exitSleepMode(reason)
        com.example.voice.WakeWordVoiceService.setSleepMode(false)
        com.example.voice.WakeWordVoiceService.startServiceSafely(
            context = getApplication(),
            action = com.example.voice.WakeWordVoiceService.ACTION_WAKE_FROM_SLEEP
        )
        wakeWordManager.setStatusMessage("$reason — say a wake word")
        startContinuousWakeWordListening()
    }

    @Volatile
    private var hasExplicitSensitivityUpdate: Boolean = false

    fun setVoiceSensitivity(sensitivity: Float) {
        setWakeWordSensitivity(sensitivity)
    }

    fun setWakeWordSensitivity(sensitivity: Float) {
        hasExplicitSensitivityUpdate = true
        val clamped = sensitivity.coerceIn(0.50f, 0.98f)
        _wakeWordSensitivity.value = clamped
        appPrefs.edit().putFloat("wake_word_sensitivity", clamped).apply()
        com.example.util.AppSettingsManager.saveCustomWakeWordSensitivity(getApplication(), clamped)
        wakeWordManager.wakeWordSensitivity = clamped
        com.example.voice.LocalKeywordSpotterEngine.syncConfiguration(
            customWakePhrase = customWakeWordPhrase.value,
            sensitivityThreshold = clamped
        )
        viewModelScope.launch {
            com.example.util.WakeWordDataStoreManager.saveVoiceSensitivity(
                context = getApplication(),
                sensitivity = clamped
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            wakeWordRepository.updateSensitivity(clamped)
        }
    }

    suspend fun saveVoiceSensitivityToDataStoreSuspend(sensitivity: Float): Float =
        saveWakeWordSensitivityToDataStoreSuspend(sensitivity)

    suspend fun saveWakeWordSensitivityToDataStoreSuspend(sensitivity: Float): Float {
        hasExplicitSensitivityUpdate = true
        val clamped = sensitivity.coerceIn(0.50f, 0.98f)
        _wakeWordSensitivity.value = clamped
        appPrefs.edit().putFloat("wake_word_sensitivity", clamped).apply()
        wakeWordManager.wakeWordSensitivity = clamped
        val saved = com.example.util.WakeWordDataStoreManager.saveVoiceSensitivity(
            context = getApplication(),
            sensitivity = clamped
        )
        withContext(Dispatchers.IO) {
            wakeWordRepository.updateSensitivity(saved)
        }
        return saved
    }

    fun setWakeWordSensitivityLevel(level: com.example.voice.WakeSensitivityLevel) {
        setWakeWordSensitivity(level.sensitivityValue)
    }

    val nexusBridgeClient = com.example.bridge.NexusBridgeClient(application)
    val nexusBridgeState: StateFlow<com.example.bridge.NexusBridgeState> = nexusBridgeClient.bridgeState

    val localSyncServer = com.example.bridge.LocalSyncRelayServer(viewModelScope) { chromeMessage ->
        val chatId = _currentChatId.value ?: return@LocalSyncRelayServer
        // Insert message received from Chrome using safe transaction
        repository.insertMessageSafely(chromeMessage.copy(chatId = chatId))
        // Trigger Gemini reply if it's a user message
        if (chromeMessage.sender == "user") {
            sendMessage(chatId, chromeMessage.content, triggeredByWakeWord = false)
        } else {
            pushTurnToNexusBridge(chromeMessage.copy(chatId = chatId))
        }
    }

    val relayServerState: StateFlow<com.example.bridge.RelayServerState> = localSyncServer.serverState

    private fun resolveFirestorePathForMessage(message: ChatMessage): String? {
        val uid = _currentUserUid.value?.takeIf { it.isNotBlank() } ?: return null
        val docId = message.remoteId?.takeIf { it.isNotBlank() }
            ?: com.example.data.firebase.FirestoreMessageDoc.docIdForMessage(message.id)
        return "users/$uid/messages/$docId"
    }

    private fun pushTurnToNexusBridge(message: ChatMessage, audioUri: android.net.Uri? = null) {
        val resolvedAudioUri = audioUri ?: message.audioTrackUri
            ?.takeIf { it.startsWith("content://") }
            ?.let { runCatching { android.net.Uri.parse(it) }.getOrNull() }
        nexusBridgeClient.pushChatMessageTurn(
            message = message,
            firestorePath = resolveFirestorePathForMessage(message),
            audioUri = resolvedAudioUri
        )
    }

    fun reconnectAndSyncNexusBridge() {
        nexusBridgeClient.bind()
        nexusBridgeClient.syncWindowSnapshot(
            messages = bufferManager.hotMessages.value,
            firestorePathResolver = ::resolveFirestorePathForMessage
        )
    }

    // AppSettingsManager state (Favorites, Pinned Chats, Contextual Routing, Categories/Tags, System Hygiene, 30-Day Backup Reminder)
    val favoriteChatIds: StateFlow<Set<Long>> = com.example.util.AppSettingsManager.favoriteChatIds
    val pinnedChatIds: StateFlow<Set<Long>> = com.example.util.AppSettingsManager.pinnedChatIds
    val pinnedTimestampsMap: StateFlow<Map<Long, Long>> = com.example.util.AppSettingsManager.pinnedTimestampsMap
    val contextualRoutingEnabled: StateFlow<Boolean> = com.example.util.AppSettingsManager.contextualRoutingEnabled
    val promptFavoritesOnWake: StateFlow<Boolean> = com.example.util.AppSettingsManager.promptFavoritesOnWake
    val lastHygieneResetMessage: StateFlow<String?> = com.example.util.AppSettingsManager.lastHygieneResetMessage
    val chatCategoryMap: StateFlow<Map<Long, String>> = com.example.util.AppSettingsManager.chatCategoryMap
    val messageCategoryMap: StateFlow<Map<Long, String>> = com.example.util.AppSettingsManager.messageCategoryMap
    val chatTagsMap: StateFlow<Map<Long, Set<String>>> = com.example.util.AppSettingsManager.chatTagsMap
    val chatPriorityMap: StateFlow<Map<Long, com.example.util.ChatPriorityLevel>> = com.example.util.AppSettingsManager.chatPriorityMap
    val activeLocationProfile: StateFlow<com.example.util.ContextLocationProfile> = com.example.util.AppSettingsManager.activeLocationProfile
    val quietModeEnabled: StateFlow<Boolean> = com.example.util.AppSettingsManager.quietModeEnabled
    val contextTriggerRules: StateFlow<Map<com.example.util.ContextTriggerType, com.example.util.ContextChatTriggerRule>> =
        com.example.util.AppSettingsManager.contextTriggerRules
    val chatImportanceOrderMap: StateFlow<Map<Long, Int>> = com.example.util.AppSettingsManager.chatImportanceOrderMap
    val chatAvatarMap: StateFlow<Map<Long, String>> = com.example.util.AppSettingsManager.chatAvatarMap
    val chatInitialPromptMap: StateFlow<Map<Long, String>> = com.example.util.AppSettingsManager.chatInitialPromptMap
    val wakeWordActionMap: StateFlow<Map<String, com.example.util.WakeWordActionType>> = com.example.util.AppSettingsManager.wakeWordActionMap
    val categoryWakeWordMap: StateFlow<Map<String, String>> = com.example.util.AppSettingsManager.categoryWakeWordMap
    val availableCategories: StateFlow<List<String>> = com.example.util.AppSettingsManager.availableCategories
    val lowPowerModeEnabled: StateFlow<Boolean> = com.example.util.AppSettingsManager.lowPowerModeEnabled
    val offlineQuestQueueingEnabled: StateFlow<Boolean> = com.example.util.AppSettingsManager.offlineQuestQueueingEnabled

    private val _highlightedSearchMessageId = MutableStateFlow<Long?>(null)
    val highlightedSearchMessageId: StateFlow<Long?> = _highlightedSearchMessageId.asStateFlow()

    fun setChatPriorityLevel(chatId: Long, priority: com.example.util.ChatPriorityLevel) {
        com.example.util.AppSettingsManager.setChatPriorityLevel(getApplication(), chatId, priority)
    }

    fun cycleChatPriorityLevel(chatId: Long): com.example.util.ChatPriorityLevel {
        val current = chatPriorityMap.value[chatId] ?: com.example.util.ChatPriorityLevel.NORMAL
        val next = current.nextCycledTier()
        setChatPriorityLevel(chatId, next)
        return next
    }

    fun moveChatImportanceOrder(chatId: Long, currentOrderedChatIds: List<Long>, moveUp: Boolean) {
        com.example.util.AppSettingsManager.moveChatImportanceOrder(
            context = getApplication(),
            chatId = chatId,
            currentOrderedChatIds = currentOrderedChatIds,
            moveUp = moveUp
        )
    }

    fun setQuietModeEnabled(enabled: Boolean): Boolean {
        val updated = com.example.util.AppSettingsManager.setQuietModeEnabled(getApplication(), enabled)
        if (updated) {
            speechRecognitionCoordinator.stopListening()
            wakeWordManager.setStatusMessage("Quiet Mode ON — Wake word detection temporarily disabled")
        } else {
            if (_isHandsFreeActive.value) {
                wakeWordManager.restartWakeListeningAfterTurn()
                scheduleSpeechRecognizerRestart(delayMs = 250L)
            }
            wakeWordManager.setStatusMessage("Quiet Mode OFF — Wake word detection resumed")
        }
        return updated
    }

    fun toggleQuietMode(): Boolean {
        return setQuietModeEnabled(!quietModeEnabled.value)
    }

    fun setContextTriggerRule(
        contextType: com.example.util.ContextTriggerType,
        targetChatId: Long,
        autoOpenDirectly: Boolean = false,
        isEnabled: Boolean = true
    ) {
        com.example.util.AppSettingsManager.setContextTriggerRule(
            context = getApplication(),
            contextType = contextType,
            targetChatId = targetChatId,
            autoOpenDirectly = autoOpenDirectly,
            isEnabled = isEnabled
        )
    }

    fun removeContextTriggerRule(contextType: com.example.util.ContextTriggerType) {
        com.example.util.AppSettingsManager.removeContextTriggerRule(getApplication(), contextType)
    }

    fun setWakeWordAction(phrase: String, actionType: com.example.util.WakeWordActionType) {
        com.example.util.AppSettingsManager.setWakeWordAction(getApplication(), phrase, actionType)
    }

    fun updateWakeWordActionAndPrompt(
        wakeWordId: Long,
        phrase: String,
        actionType: com.example.util.WakeWordActionType,
        newChatTitle: String? = null,
        starterPrompt: String? = null
    ) {
        com.example.util.AppSettingsManager.setWakeWordAction(getApplication(), phrase, actionType)
        com.example.util.AppSettingsManager.setWakeWordStarterPrompt(
            context = getApplication(),
            phrase = phrase,
            starterPrompt = starterPrompt,
            newChatTitle = newChatTitle
        )
        if (wakeWordId > 0L) {
            val encodedMeta = com.example.util.AppSettingsManager.encodeWakeWordActionMetadata(
                actionType = actionType,
                newChatTitle = newChatTitle,
                starterPrompt = starterPrompt
            )
            viewModelScope.launch(Dispatchers.IO) {
                wakeWordRepository.updateWakeWordActionMetadata(wakeWordId, encodedMeta)
                syncWakeWordToCloudIfSignedIn(wakeWordId)
            }
        }
    }

    fun setCategoryWakeWord(category: String, wakePhrase: String?) {
        com.example.util.AppSettingsManager.setCategoryWakeWord(getApplication(), category, wakePhrase)
    }

    fun setChatProfileAvatar(chatId: Long, avatarPresetOrUri: String?) {
        com.example.util.AppSettingsManager.setChatProfileAvatar(getApplication(), chatId, avatarPresetOrUri)
    }

    fun setChatInitialPrompt(chatId: Long, initialPrompt: String?) {
        com.example.util.AppSettingsManager.setChatInitialPrompt(getApplication(), chatId, initialPrompt)
    }

    fun openChatAtMessage(chatId: Long, messageId: Long) {
        if (chatId <= 0L) return
        selectChat(chatId)
        _highlightedSearchMessageId.value = messageId
        _currentScreen.value = com.example.Screen.ChatDetail(chatId)
        if (messageId > 0L) {
            viewModelScope.launch(Dispatchers.IO) {
                val hydrated = repository.getMessagesHydratedThroughMessage(chatId, messageId)
                if (hydrated.isNotEmpty()) {
                    bufferManager.injectHydratedMessagesForJump(chatId, hydrated)
                }
            }
        }
    }

    fun clearHighlightedSearchMessage() {
        _highlightedSearchMessageId.value = null
    }

    suspend fun searchHistoryMessages(
        query: String,
        senderFilter: String = "ALL"
    ): List<ChatMessage> {
        return repository.searchHistoryMessages(query = query, senderFilter = senderFilter)
    }

    fun searchAcrossAllChatHistories(rawQuery: String): List<com.example.voice.ChatHistorySearchSnippet> {
        val query = rawQuery.trim()
        if (query.isBlank()) return emptyList()
        val (chatsSnapshot, messagesSnapshot) = kotlinx.coroutines.runBlocking {
            val c = allChats.value.ifEmpty { repository.getAllChatsSync() }
            val m = repository.getAllMessagesChronologicalSync()
            c to m
        }
        return com.example.voice.WakeWordRoutingEngine.searchAcrossChatHistories(
            rawQuery = query,
            chats = chatsSnapshot,
            messages = messagesSnapshot,
            chatCategoryMap = chatCategoryMap.value
        )
    }

    fun setActiveLocationProfile(profile: com.example.util.ContextLocationProfile) {
        com.example.util.AppSettingsManager.setActiveLocationProfile(getApplication(), profile)
    }

    fun resolveCurrentLocationContext(nowMillis: Long = System.currentTimeMillis()): com.example.util.ResolvedLocationContext {
        return com.example.util.AppSettingsManager.resolveCurrentLocationContext(getApplication(), nowMillis)
    }

    private val _batteryDrainEstimate = MutableStateFlow(
        com.example.util.AppSettingsManager.calculateEstimatedBatteryRemaining(
            context = application,
            lowPowerModeEnabled = com.example.util.AppSettingsManager.isLowPowerModeEnabled(application)
        )
    )
    val batteryDrainEstimate: StateFlow<com.example.util.BatteryDrainEstimate> = _batteryDrainEstimate.asStateFlow()

    fun refreshBatteryDrainEstimate(
        batteryPercentOverride: Int? = null,
        measuredCurrentMaOverride: Float? = null
    ): com.example.util.BatteryDrainEstimate {
        val estimate = com.example.util.AppSettingsManager.calculateEstimatedBatteryRemaining(
            context = getApplication(),
            lowPowerModeEnabled = lowPowerModeEnabled.value,
            batteryPercentOverride = batteryPercentOverride,
            measuredCurrentMaOverride = measuredCurrentMaOverride
        )
        _batteryDrainEstimate.value = estimate
        return estimate
    }

    /**
     * Enables or disables Low Power Mode.
     * When enabled, disables the constant background wake-word listener (`WakeWordVoiceService` and
     * continuous `SpeechRecognizer` / `WakeWordManager` loops) while keeping the UI microphone button
     * (`toggleInChatDictation` / `toggleInternalDictation`) functional to extend battery life on older devices.
     */
    fun setLowPowerModeEnabled(enabled: Boolean) {
        com.example.util.AppSettingsManager.setLowPowerModeEnabled(getApplication(), enabled)
        refreshBatteryDrainEstimate()
        if (enabled) {
            if (!_isInChatDictationActive.value) {
                stopContinuousWakeWordListening(markIntentionallyPaused = true)
            }
            com.example.voice.WakeWordVoiceService.setIntentionallyPaused(true)
            com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("low_power_mode_enabled")
            com.example.voice.WakeWordVoiceService.pauseForUiDictation(getApplication())
            runCatching {
                getApplication<Application>().stopService(
                    android.content.Intent(getApplication(), com.example.voice.WakeWordVoiceService::class.java)
                )
            }
            wakeWordManager.setStatusMessage("Low Power Mode active — background wake-word listener disabled (UI mic button ready)")
        } else {
            wakeWordManager.setStatusMessage("Low Power Mode off — background wake-word listener ready")
            if (_isHandsFreeActive.value && !_isSleepMode.value && !_isInChatDictationActive.value) {
                audioRecorder.setIntentionallyPaused(false)
                speechRecognitionCoordinator.setIntentionallyPaused(false)
                com.example.voice.WakeWordVoiceService.resumeAfterInternalDictationInMemory()
                com.example.voice.WakeWordVoiceService.setIntentionallyPaused(false)
                com.example.voice.WakeWordVoiceService.startServiceSafely(
                    context = getApplication(),
                    action = com.example.voice.WakeWordVoiceService.ACTION_START_VOICE_SERVICE
                )
                if (checkRecordAudioPermission()) {
                    startContinuousWakeWordListening(userInitiated = true)
                }
            }
        }
    }

    /**
     * Enables or disables the global offline Room-backed queueing mechanism (`'Offline Cache'` mode
     * when `true`, `'Online Sync'` mode when `false`) and triggers subtle haptic feedback on mode switch.
     */
    fun setOfflineQuestQueueingEnabled(enabled: Boolean, triggerHaptic: Boolean = true) {
        val previous = offlineQuestQueueingEnabled.value
        com.example.util.AppSettingsManager.setOfflineQuestQueueingEnabled(getApplication(), enabled)
        if (triggerHaptic && previous != enabled) {
            com.example.game.AdventureEngine.playSyncModeSwitchHaptic(
                context = getApplication(),
                isOfflineCacheMode = enabled
            )
        } else if (triggerHaptic) {
            com.example.game.AdventureEngine.playSyncModeSwitchHaptic(
                context = getApplication(),
                isOfflineCacheMode = enabled
            )
        }
        val online = isAdventureNetworkOnline()
        _adventureState.update { current ->
            val nextStatus = when {
                enabled || !online -> com.example.game.AdventureSyncStatus.PENDING_OFFLINE
                current.pendingOfflineSyncCount > 0 -> com.example.game.AdventureSyncStatus.SYNCING
                else -> com.example.game.AdventureSyncStatus.SYNCED
            }
            current.copy(
                isOnline = online,
                offlineQueueingModeEnabled = enabled,
                syncStatus = nextStatus,
                statusBannerMessage = if (enabled) {
                    "Switched to Offline Cache mode — quest progress cached in Room for later sync"
                } else {
                    "Switched to Online Sync mode — syncing quest progress immediately"
                }
            )
        }
        if (!enabled && online) {
            syncPendingOfflineAdventureQuests()
        } else {
            persistCurrentAdventureStateAsync()
        }
    }

    fun toggleOfflineQuestQueueingMode() {
        setOfflineQuestQueueingEnabled(!offlineQuestQueueingEnabled.value, triggerHaptic = true)
    }

    val customWakeWordPhrase: StateFlow<String> = com.example.util.AppSettingsManager.customWakeWordPhrase
    val dataStoreCustomWakeWordPhrase: StateFlow<String> = com.example.util.WakeWordDataStoreManager.customWakeWordState
    val dataStoreWakeWordSensitivity: StateFlow<Float> = com.example.util.WakeWordDataStoreManager.wakeWordSensitivityState
    val screenOffBatterySaverEnabled: StateFlow<Boolean> = com.example.util.AppSettingsManager.screenOffBatterySaverEnabled
    val dataStoreScreenOffBatterySaver: StateFlow<Boolean> = com.example.util.WakeWordDataStoreManager.screenOffBatterySaverState
    val isDeviceScreenInteractive: StateFlow<Boolean> = com.example.voice.WakeWordVoiceService.isDeviceScreenInteractive
    val activeWakeWordPollingIntervalMs: StateFlow<Long> = com.example.voice.WakeWordVoiceService.activeWakeWordPollingIntervalMs

    /**
     * Enables or disables the Screen-Off Battery Saver toggle that reduces wake-word detection
     * polling frequency from `60ms` to `450ms` when the device screen is off, persisting the
     * setting in both `AppSettingsManager` and `WakeWordDataStoreManager`.
     */
    fun setScreenOffBatterySaverEnabled(enabled: Boolean) {
        com.example.util.AppSettingsManager.setScreenOffBatterySaverEnabled(getApplication(), enabled)
        viewModelScope.launch {
            com.example.util.WakeWordDataStoreManager.saveScreenOffBatterySaver(getApplication(), enabled)
        }
        val effectivePollMs = com.example.voice.WakeWordVoiceService.resolveEffectivePollingIntervalMs(
            batterySaverEnabled = enabled
        )
        wakeWordManager.setStatusMessage(
            if (enabled) {
                "Screen-Off Battery Saver enabled — wake-word polling reduced to 450ms when screen is off (currently ${effectivePollMs}ms)"
            } else {
                "Screen-Off Battery Saver off — wake-word polling at full 60ms cadence"
            }
        )
    }

    suspend fun saveScreenOffBatterySaverToDataStoreSuspend(enabled: Boolean): Boolean {
        val saved = com.example.util.WakeWordDataStoreManager.saveScreenOffBatterySaver(getApplication(), enabled)
        val effectivePollMs = com.example.voice.WakeWordVoiceService.resolveEffectivePollingIntervalMs(
            batterySaverEnabled = saved
        )
        wakeWordManager.setStatusMessage(
            if (saved) {
                "Screen-Off Battery Saver saved to DataStore (450ms screen-off polling, ${effectivePollMs}ms active)"
            } else {
                "Screen-Off Battery Saver disabled in DataStore (60ms polling)"
            }
        )
        return saved
    }

    /**
     * Defines and saves the user's custom wake word in both Jetpack [androidx.datastore.core.DataStore]
     * (`WakeWordDataStoreManager`) and [android.content.SharedPreferences] (`AppSettingsManager`),
     * updating [com.example.voice.WakeWordVoiceService] + [WakeWordManager] so the new phrase and
     * pre-selected target chat are immediately active. Falls back to a suggested wake word if blank.
     */
    fun saveCustomWakeWordToPrefs(
        phrase: String,
        targetChatId: Long? = _currentChatId.value,
        preferredFallbackSuggestion: String? = null
    ): String {
        val resolvedPhrase = com.example.voice.WakeWordRoutingEngine.resolveWakeWordOrSuggestedFallback(
            inputPhrase = phrase,
            preferredSuggestion = preferredFallbackSuggestion
        )
        val effectiveTargetId = targetChatId?.takeIf { it > 0L }
            ?: com.example.util.WakeWordDataStoreManager.selectedWakeTargetChatIdState.value
            ?: allChats.value.firstOrNull { it.isDefaultWakeChat }?.id
            ?: _currentChatId.value
        val saved = com.example.util.AppSettingsManager.saveCustomWakeWordPhrase(
            context = getApplication(),
            phrase = resolvedPhrase,
            chatId = effectiveTargetId,
            sensitivity = _wakeWordSensitivity.value
        )
        if (effectiveTargetId != null && effectiveTargetId > 0L) {
            com.example.voice.WakeWordVoiceService.customWakeWordTargetChatId = effectiveTargetId
            setDefaultWakeChat(effectiveTargetId)
        }
        viewModelScope.launch {
            com.example.util.WakeWordDataStoreManager.saveCustomWakeWord(
                context = getApplication(),
                phrase = saved,
                chatId = effectiveTargetId,
                sensitivity = _wakeWordSensitivity.value
            )
            if (effectiveTargetId != null && effectiveTargetId > 0L) {
                val targetTitle = allChats.value.firstOrNull { it.id == effectiveTargetId }?.title ?: "Gemini Assistant"
                com.example.util.WakeWordDataStoreManager.saveSelectedWakeTargetChat(
                    context = getApplication(),
                    localChatId = effectiveTargetId,
                    remoteDocId = "chat_$effectiveTargetId",
                    chatTitle = targetTitle,
                    wakePhrase = saved,
                    sensitivity = _wakeWordSensitivity.value
                )
            }
        }
        wakeWordManager.setStatusMessage("Custom wake word saved: \"$saved\"")
        return saved
    }

    /**
     * Suspending helper that saves the user's custom wake word directly into Jetpack DataStore
     * and returns the sanitized wake word phrase once committed.
     */
    suspend fun saveCustomWakeWordToDataStoreSuspend(
        phrase: String,
        targetChatId: Long? = _currentChatId.value,
        preferredFallbackSuggestion: String? = null
    ): String {
        val resolvedPhrase = com.example.voice.WakeWordRoutingEngine.resolveWakeWordOrSuggestedFallback(
            inputPhrase = phrase,
            preferredSuggestion = preferredFallbackSuggestion
        )
        val effectiveTargetId = targetChatId?.takeIf { it > 0L }
            ?: com.example.util.WakeWordDataStoreManager.selectedWakeTargetChatIdState.value
            ?: allChats.value.firstOrNull { it.isDefaultWakeChat }?.id
            ?: _currentChatId.value
        val saved = com.example.util.WakeWordDataStoreManager.saveCustomWakeWord(
            context = getApplication(),
            phrase = resolvedPhrase,
            chatId = effectiveTargetId,
            sensitivity = _wakeWordSensitivity.value
        )
        if (effectiveTargetId != null && effectiveTargetId > 0L) {
            com.example.voice.WakeWordVoiceService.customWakeWordTargetChatId = effectiveTargetId
            val targetTitle = allChats.value.firstOrNull { it.id == effectiveTargetId }?.title ?: "Gemini Assistant"
            com.example.util.WakeWordDataStoreManager.saveSelectedWakeTargetChat(
                context = getApplication(),
                localChatId = effectiveTargetId,
                remoteDocId = "chat_$effectiveTargetId",
                chatTitle = targetTitle,
                wakePhrase = saved,
                sensitivity = _wakeWordSensitivity.value
            )
        }
        wakeWordManager.setStatusMessage("Custom wake word saved to DataStore: \"$saved\"")
        return saved
    }

    fun resetCustomWakeWordInPrefs(): String {
        val resetPhrase = com.example.util.AppSettingsManager.resetCustomWakeWordPhrase(getApplication())
        viewModelScope.launch {
            com.example.util.WakeWordDataStoreManager.resetCustomWakeWord(getApplication())
        }
        wakeWordManager.setStatusMessage("Custom wake word reset to default: \"$resetPhrase\"")
        return resetPhrase
    }

    suspend fun resetCustomWakeWordInDataStoreSuspend(): String {
        val resetPhrase = com.example.util.WakeWordDataStoreManager.resetCustomWakeWord(getApplication())
        wakeWordManager.setStatusMessage("Custom wake word reset in DataStore: \"$resetPhrase\"")
        return resetPhrase
    }

    val lastWakeWordSimulationReport: StateFlow<com.example.voice.WakeWordSimulationDiagnosticReport?> =
        com.example.voice.WakeWordVoiceService.lastSimulationDiagnosticReport

    /**
     * Simulates the wake word detection flow from the Settings screen to verify the microphone
     * pre-roll pipeline, phrase matching, and synchronous microphone handoff without speaking out loud.
     */
    fun simulateWakeWordDetectionDiagnostic(
        wakePhraseOverride: String? = null,
        followUpQuery: String? = null,
        navigateToChatOnMatch: Boolean = false
    ): com.example.voice.WakeWordSimulationDiagnosticReport {
        isAppInForeground = true
        com.example.voice.WakeWordVoiceService.isMainActivityInForeground = true
        if (!hasAllForegroundVoicePermissions()) {
            requestMissingVoicePermissions()
        }
        val testPcm = com.example.voice.WakeWordVoiceService.synthesizeDiagnosticPcmFrame()
        wakeWordManager.appendPreRollPcm(testPcm, testPcm.size)
        val consumedPreRoll = wakeWordManager.consumeWakePreRollBuffer()

        val availableChats = getAvailableActiveChatsSync()
        val report = com.example.voice.WakeWordVoiceService.simulateWakeWordDetectionFlow(
            context = getApplication(),
            wakePhraseOverride = wakePhraseOverride ?: customWakeWordPhrase.value,
            simulatedFollowUpQuery = followUpQuery,
            configuredWakeWords = allWakeWords.value,
            sensitivityOverride = _wakeWordSensitivity.value,
            dispatchToDetectionCallbacks = navigateToChatOnMatch && availableChats.isNotEmpty()
        )

        val resolvedReport = if (consumedPreRoll.isNotEmpty() && report.preRollPcmBytesVerified < consumedPreRoll.size) {
            report.copy(preRollPcmBytesVerified = consumedPreRoll.size)
        } else {
            report
        }

        _lastDetectedWakePhrase.value = resolvedReport.matchedPhrase
        wakeWordManager.updateLastHeardText(resolvedReport.simulatedTranscript)
        if (availableChats.isEmpty()) {
            triggerNoChatsFoundEmptyState(
                matchedPhrase = resolvedReport.matchedPhrase,
                initialQuery = resolvedReport.followUpQuery,
                source = "simulate_wake_word_diagnostic"
            )
        } else if (navigateToChatOnMatch) {
            _triggerBanner.value = TriggerBanner(
                chatTitle = resolvedReport.targetChatTitle,
                matchedWord = resolvedReport.matchedPhrase,
                query = resolvedReport.followUpQuery
            )
            val resolvedChatId = resolvedReport.targetChatId?.takeIf { id ->
                id > 0L && availableChats.any { it.id == id }
            }
                ?: availableChats.firstOrNull { it.isDefaultWakeChat }?.id
                ?: availableChats.firstOrNull()?.id
            triggerWakeHandoffVisualIndicator(
                matchedPhrase = resolvedReport.matchedPhrase,
                targetChatId = resolvedChatId ?: 0L,
                targetChatTitle = resolvedReport.targetChatTitle,
                initialStage = com.example.ui.components.WakeHandoffStage.ROUTING_HANDOFF,
                followUpQuery = resolvedReport.followUpQuery
            )
            if (resolvedChatId != null && resolvedChatId > 0L) {
                selectChat(resolvedChatId)
                dispatchVoiceNavigationCommand(
                    route = "chat/$resolvedChatId",
                    rawTranscript = resolvedReport.simulatedTranscript
                )
            }
        } else if (_isHandsFreeActive.value && !_isSleepMode.value) {
            speechRecognitionCoordinator.setProcessingState(false)
            speechRecognitionCoordinator.setIntentionallyPaused(false)
        }
        webLinkHistoryManager.recordVoiceCommand(
            commandType = VoiceCommandType.WAKE_WORD,
            triggerPhrase = resolvedReport.matchedPhrase,
            recognizedTranscript = "Diagnostic Simulation: \"${resolvedReport.simulatedTranscript}\" (${resolvedReport.preRollPcmBytesVerified}B PCM verified)",
            chatTitle = if (availableChats.isEmpty()) "No Chats Found" else resolvedReport.targetChatTitle
        )
        if (availableChats.isNotEmpty()) {
            val simTargetChat = availableChats.firstOrNull { it.id == resolvedReport.targetChatId }
                ?: availableChats.firstOrNull { it.isDefaultWakeChat }
                ?: availableChats.firstOrNull()
            com.example.voice.WakeWordRoutingEngine.recordVoiceInteraction(
                context = getApplication(),
                detectedWakePhrase = resolvedReport.matchedPhrase,
                rawTranscript = resolvedReport.simulatedTranscript,
                followUpQuery = resolvedReport.followUpQuery,
                confidenceScore = 0.94f,
                acousticRmsDb = resolvedReport.computedRmsDb,
                routingOutcome = if (navigateToChatOnMatch) {
                    com.example.voice.VoiceRoutingOutcome.ROUTED_TO_CHAT
                } else {
                    com.example.voice.VoiceRoutingOutcome.IN_MEMORY_SIMULATION
                },
                targetChatId = simTargetChat?.id ?: resolvedReport.targetChatId,
                targetChatTitle = simTargetChat?.title ?: resolvedReport.targetChatTitle,
                routingDetail = "Diagnostic simulation (${resolvedReport.preRollPcmBytesVerified}B PCM pre-roll verified, RMS ${String.format(java.util.Locale.US, "%.1f", resolvedReport.computedRmsDb)} dB)"
            )
        }
        if (availableChats.isEmpty()) {
            wakeWordManager.setStatusMessage(
                "${resolvedReport.formattedSummary} • No Chats Found — Create a chat to route wake words"
            )
        } else {
            wakeWordManager.setStatusMessage(resolvedReport.formattedSummary)
        }
        return resolvedReport
    }


    private val _pendingNewChatCategory = MutableStateFlow<String?>(null)
    val pendingNewChatCategory: StateFlow<String?> = _pendingNewChatCategory.asStateFlow()

    private val _pendingNewChatTags = MutableStateFlow<Set<String>>(emptySet())
    val pendingNewChatTags: StateFlow<Set<String>> = _pendingNewChatTags.asStateFlow()

    fun setPendingNewChatCategory(category: String?, tags: Set<String> = emptySet()) {
        val cleaned = category?.trim()?.takeIf { it.isNotBlank() }
        _pendingNewChatCategory.value = cleaned
        _pendingNewChatTags.value = tags
        if (!cleaned.isNullOrBlank()) {
            com.example.util.AppSettingsManager.addCustomCategory(getApplication(), cleaned)
        }
    }

    private val _matchedWakeCategory = MutableStateFlow<String?>(null)
    val matchedWakeCategory: StateFlow<String?> = _matchedWakeCategory.asStateFlow()

    private val _wakeConversationSummary = MutableStateFlow<com.example.voice.WakeConversationSummary?>(null)
    val wakeConversationSummary: StateFlow<com.example.voice.WakeConversationSummary?> = _wakeConversationSummary.asStateFlow()

    private val _showWakeFavoritesPickerDialog = MutableStateFlow(false)
    val showWakeFavoritesPickerDialog: StateFlow<Boolean> = _showWakeFavoritesPickerDialog.asStateFlow()

    private val _pendingWakeActivationOverlay = MutableStateFlow<com.example.ui.components.PendingWakeActivationOverlayState?>(null)
    val pendingWakeActivationOverlay: StateFlow<com.example.ui.components.PendingWakeActivationOverlayState?> =
        _pendingWakeActivationOverlay.asStateFlow()

    private val _lastDetectedWakePhrase = MutableStateFlow("Hey Gemini")
    val lastDetectedWakePhrase: StateFlow<String> = _lastDetectedWakePhrase.asStateFlow()

    val audioRecorder = AudioRecorder(application.applicationContext)
    val snippetPlayer = SnippetAudioPlayer()
    val wakeWordStorageManager: WakeWordStorageManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        WakeWordStorageManager(application.applicationContext)
    }

    private val _activeRecordingSlot = MutableStateFlow<Int?>(null)
    val activeRecordingSlot: StateFlow<Int?> = _activeRecordingSlot.asStateFlow()

    private var activeRecordingChatId: Long = 0L

    private val _snippetRecordingDurationMs = MutableStateFlow(0L)
    val snippetRecordingDurationMs: StateFlow<Long> = _snippetRecordingDurationMs.asStateFlow()

    private var recordingTimerJob: kotlinx.coroutines.Job? = null

    val audioRecorderState: StateFlow<AudioRecorder.State> = audioRecorder.state
    val currentlyPlayingSnippetPath: StateFlow<String?> = snippetPlayer.currentPlayingPath
    val snippetPlaybackProgress: StateFlow<Float> = snippetPlayer.playbackProgress
    val snippetPlaybackPositionMs: StateFlow<Int> = snippetPlayer.playbackPositionMs
    val snippetPlaybackDurationMs: StateFlow<Int> = snippetPlayer.playbackDurationMs
    val isSnippetPaused: StateFlow<Boolean> = snippetPlayer.isPaused

    private val _wakeWordStorageBytes = MutableStateFlow(0L)
    val wakeWordStorageBytes: StateFlow<Long> = _wakeWordStorageBytes.asStateFlow()

    private val _autoStopLimitSec = MutableStateFlow(appPrefs.getInt("auto_stop_limit_sec", 3))
    val autoStopLimitSec: StateFlow<Int> = _autoStopLimitSec.asStateFlow()

    private val _masterVolume = MutableStateFlow(appPrefs.getFloat("master_volume", 1.0f))
    val masterVolume: StateFlow<Float> = _masterVolume.asStateFlow()

    fun setAutoStopLimit(seconds: Int) {
        _autoStopLimitSec.value = seconds.coerceAtLeast(0)
        appPrefs.edit().putInt("auto_stop_limit_sec", _autoStopLimitSec.value).apply()
    }

    fun setMasterVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        _masterVolume.value = clamped
        appPrefs.edit().putFloat("master_volume", clamped).apply()
        snippetPlayer.setVolume(clamped)
    }

    private val _assistantVoiceVolume = MutableStateFlow(appPrefs.getFloat("assistant_voice_volume", 1.0f))
    val assistantVoiceVolume: StateFlow<Float> = _assistantVoiceVolume.asStateFlow()

    fun setAssistantVoiceEnabled(enabled: Boolean) {
        _isAutoSpeakEnabled.value = enabled
        appPrefs.edit().putBoolean("assistant_voice_enabled", enabled).apply()
        com.example.util.AppSettingsManager.setAssistantVoiceEnabled(getApplication(), enabled)
    }

    fun setAssistantVoiceVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        _assistantVoiceVolume.value = clamped
        appPrefs.edit().putFloat("assistant_voice_volume", clamped).apply()
        streamingVoicePlayer.setVolume(clamped)
        com.example.util.AppSettingsManager.setAssistantVoiceVolume(getApplication(), clamped)
    }

    private val networkStatusTracker = NetworkStatusTracker(application, asyncStart = true)
    val networkState: StateFlow<NetworkConnectionState> = networkStatusTracker.networkState

    fun refreshNetworkStatus() {
        networkStatusTracker.refresh()
    }

    private val webLinkHistoryManager = WebLinkHistoryManager(application, asyncInitialLoad = true)
    val webLinkHistory: StateFlow<List<WebLinkHistoryEntry>> = webLinkHistoryManager.historyEntries
    val voiceCommandHistory: StateFlow<List<VoiceCommandHistoryEntry>> = webLinkHistoryManager.voiceCommandEntries

    fun submitWebSearchOrUrl(input: String): WebLinkHistoryEntry? {
        val entry = webLinkHistoryManager.recordSearchOrUrl(input)
        if (entry != null) {
            stageChatAndUrlPassively(stagedUrl = entry.url)
        }
        return entry
    }

    fun recordChatLinkOpened(url: String, label: String? = null, chatTitle: String? = null): WebLinkHistoryEntry? {
        val entry = webLinkHistoryManager.recordChatLink(url, label, chatTitle)
        if (entry != null) {
            stageChatAndUrlPassively(stagedUrl = entry.url)
        }
        return entry
    }

    fun recordIncomingExternalLink(url: String): WebLinkHistoryEntry? {
        val entry = webLinkHistoryManager.recordIncomingExternalLink(url)
        if (entry != null) {
            stageChatAndUrlPassively(stagedUrl = entry.url)
        }
        return entry
    }

    fun deleteWebHistoryEntry(id: String) {
        webLinkHistoryManager.deleteEntry(id)
    }

    fun clearAllWebHistory() {
        webLinkHistoryManager.clearAllHistory()
    }

    fun recordVoiceCommand(
        commandType: VoiceCommandType,
        triggerPhrase: String,
        recognizedTranscript: String,
        chatTitle: String? = null
    ): VoiceCommandHistoryEntry? {
        return webLinkHistoryManager.recordVoiceCommand(
            commandType = commandType,
            triggerPhrase = triggerPhrase,
            recognizedTranscript = recognizedTranscript,
            chatTitle = chatTitle
        )
    }

    fun deleteVoiceCommandEntry(id: String) {
        webLinkHistoryManager.deleteVoiceCommandEntry(id)
    }

    fun clearAllVoiceCommandHistory() {
        webLinkHistoryManager.clearAllVoiceCommandHistory()
    }

    /**
     * Purges or repairs any corrupted JSON entries in web/voice history, chat disk caches,
     * and legacy audio placeholder rows in Room.
     */
    fun clearCorruptedHistory(): Int {
        val repairedWebAndVoice = webLinkHistoryManager.repairOrClearCorruptedHistory()
        val repairedDiskCaches = bufferManager.repairOrClearCorruptedDiskCaches()
        viewModelScope.launch(Dispatchers.IO) {
            repository.pruneLegacyAudioPlaceholders()
        }
        return repairedWebAndVoice + repairedDiskCaches
    }

    private val _notifyActiveChatReplies = MutableStateFlow(appPrefs.getBoolean("notify_active_chat_replies", true))
    val notifyActiveChatReplies: StateFlow<Boolean> = _notifyActiveChatReplies.asStateFlow()

    fun setNotifyActiveChatReplies(enabled: Boolean) {
        _notifyActiveChatReplies.value = enabled
        appPrefs.edit().putBoolean("notify_active_chat_replies", enabled).apply()
    }

    private val _permissionRationaleEnabled = MutableStateFlow(appPrefs.getBoolean("permission_rationale_enabled", true))
    val permissionRationaleEnabled: StateFlow<Boolean> = _permissionRationaleEnabled.asStateFlow()

    private val _permissionsResetCount = MutableStateFlow(appPrefs.getInt("permissions_reset_count", 0))
    val permissionsResetCount: StateFlow<Int> = _permissionsResetCount.asStateFlow()

    fun resetPermissionsState() {
        val nextCount = _permissionsResetCount.value + 1
        _permissionsResetCount.value = nextCount
        _permissionRationaleEnabled.value = true
        appPrefs.edit()
            .putBoolean("permission_rationale_enabled", true)
            .putInt("permissions_reset_count", nextCount)
            .apply()
    }

    private var isAppInForeground: Boolean = true

    fun refreshWakeWordStorageStats() {
        viewModelScope.launch(Dispatchers.IO) {
            _wakeWordStorageBytes.value = runCatching {
                wakeWordStorageManager.getTotalStorageBytes()
            }.getOrDefault(0L)
        }
    }

    val allChats: StateFlow<List<ChatSession>> =
        flow {
            emitAll(repository.allChats)
        }
            .flowOn(Dispatchers.IO)
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.Eagerly,
                initialValue = emptyList()
            )

    val allWakeWords: StateFlow<List<WakeWord>> =
        flow {
            emitAll(wakeWordRepository.observeAllWakeWords())
        }
            .flowOn(Dispatchers.IO)
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.Eagerly,
                initialValue = emptyList()
            )

    val configuredWakeWords: StateFlow<List<WakeWord>> =
        flow {
            emitAll(wakeWordRepository.observeChatWakeWords())
        }
            .flowOn(Dispatchers.IO)
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.Eagerly,
                initialValue = emptyList()
            )

    @Volatile
    private var cachedActiveChatSession: ChatSession? = null

    private val initialRestoredChatId: Long? =
        savedStateHandle.get<Long>(SAVED_STATE_KEY_ACTIVE_CHAT_ID)?.takeIf { it > 0L }

    private val _currentChatId = MutableStateFlow<Long?>(initialRestoredChatId)
    val currentChatId: StateFlow<Long?> = _currentChatId.asStateFlow()

    private val _currentScreen = MutableStateFlow<com.example.Screen>(
        if (initialRestoredChatId != null && initialRestoredChatId > 0L) {
            com.example.Screen.ChatDetail(initialRestoredChatId)
        } else {
            com.example.Screen.Home
        }
    )
    val currentScreen: StateFlow<com.example.Screen> = _currentScreen.asStateFlow()

    fun resolveChatForScreen(chatId: Long): ChatSession? {
        if (chatId <= 0L) return null
        currentChat.value?.takeIf { it.id == chatId }?.let {
            cachedActiveChatSession = it
            return it
        }
        cachedActiveChatSession?.takeIf { it.id == chatId }?.let { return it }
        allChats.value.firstOrNull { it.id == chatId }?.let {
            cachedActiveChatSession = it
            return it
        }
        wakeWordManager.getActiveChats().firstOrNull { it.id == chatId }?.let {
            cachedActiveChatSession = it
            return it
        }
        return runCatching {
            kotlinx.coroutines.runBlocking { repository.getChatByIdSync(chatId) }
        }.getOrNull()?.also {
            cachedActiveChatSession = it
        }
    }

    fun openChat(chatId: Long) {
        if (chatId > 0L) {
            savedStateHandle[KEY_SAVED_ACTIVE_CHAT_ID] = chatId
            _currentScreen.value = com.example.Screen.ChatDetail(chatId)
            selectChat(chatId)
        }
    }

    /**
     * Returns true when the active foreground screen is `Settings` or `WakeWordStudio`,
     * which must not be interrupted by automatic ambient wake-word navigation.
     */
    fun isWakeAutoNavigationBlockedOnCurrentScreen(): Boolean {
        val current = _currentScreen.value
        return current is com.example.Screen.Settings || current is com.example.Screen.WakeWordStudio
    }

    @Volatile
    private var pendingBackgroundWakeDictationPhrase: String? = null

    private var previousScreenBeforeSettings: com.example.Screen? = null

    fun restoreActiveChatFromSavedStateIfPresent(): Boolean {
        val current = _currentScreen.value
        if (current is com.example.Screen.Chat && current.chatId > 0L) {
            // Foreground preservation: chat is already open in the foreground; suppress redundant navigation
            return true
        }
        if (current !is com.example.Screen.Home) {
            // Never override explicit secondary screens (Settings, History, Voice Studio, etc.) on window focus gain
            return false
        }
        val persistedChatId = savedStateHandle.get<Long>(KEY_SAVED_ACTIVE_CHAT_ID)?.takeIf { it > 0L }
            ?: _currentChatId.value?.takeIf { it > 0L }
            ?: return false
        if (_currentChatId.value != persistedChatId) {
            selectChat(persistedChatId)
        }
        _currentScreen.value = com.example.Screen.ChatDetail(persistedChatId)
        savedStateHandle[KEY_SAVED_ACTIVE_CHAT_ID] = persistedChatId
        return true
    }

    private val _requestedSettingsTab = MutableStateFlow(
        com.example.ui.components.SettingsSectionTab.GENERAL_SETTINGS
    )
    val requestedSettingsTab: StateFlow<com.example.ui.components.SettingsSectionTab> =
        _requestedSettingsTab.asStateFlow()

    fun setRequestedSettingsTab(tab: com.example.ui.components.SettingsSectionTab) {
        _requestedSettingsTab.value = tab
    }

    fun navigateToSettingsTab(tab: com.example.ui.components.SettingsSectionTab) {
        _requestedSettingsTab.value = tab
        navigateToScreen(com.example.Screen.Settings)
    }

    fun navigateToScreen(screen: com.example.Screen) {
        val previous = _currentScreen.value
        if (previous != screen && screen !is com.example.Screen.Chat) {
            com.example.voxbridge.voice.VoxNeuralVoiceController.onScreenOrTabSwitched(
                reason = "Paused on screen switch"
            ) {
                stopSpeechRecognizerInternal()
                _isInChatDictationActive.value = false
                speechRecognitionCoordinator.setInChatDictationMode(false)
                wakeWordManager.setIntentionallyPaused(false)
            }
        }
        if (screen is com.example.Screen.Settings && previous !is com.example.Screen.Settings) {
            previousScreenBeforeSettings = previous
            _triggerBanner.value = null
        }
        _currentScreen.value = screen
        when (screen) {
            is com.example.Screen.Chat -> {
                if (screen.chatId > 0L) {
                    savedStateHandle[KEY_SAVED_ACTIVE_CHAT_ID] = screen.chatId
                }
                if (shouldMaintainContinuousChatDictation() &&
                    !_isWakeHandoffInProgress.value &&
                    !speechRecognitionCoordinator.hasPendingWakeHandoffSettle
                ) {
                    rearmHandsFreeListeningIfEligible(reason = "navigate_to_chat_hands_free")
                }
            }
            is com.example.Screen.Home -> {
                savedStateHandle[KEY_SAVED_ACTIVE_CHAT_ID] = null
                appPrefs.edit().remove(KEY_PERSISTED_ACTIVE_CHAT_ID).apply()
                cachedActiveChatSession = null
                if (previous is com.example.Screen.Chat &&
                    _isHandsFreeActive.value &&
                    _isInChatDictationActive.value &&
                    !_isVoiceToTextInputActive.value &&
                    !isManualDictationOverrideActive
                ) {
                    _isInChatDictationActive.value = false
                    _dictationPreviewText.value = ""
                    speechRecognitionCoordinator.setInChatDictationMode(false)
                    wakeWordManager.setUserVoiceTurn(false)
                    rearmHandsFreeListeningIfEligible(reason = "navigate_home_from_chat_hands_free")
                }
            }
            else -> {}
        }
    }

    fun navigateBackFromSettings(): com.example.Screen {
        val savedPrev = previousScreenBeforeSettings
        previousScreenBeforeSettings = null
        val targetScreen = when (savedPrev) {
            is com.example.Screen.Chat -> {
                val validChatId = savedPrev.chatId.takeIf { it > 0L }
                    ?: _currentChatId.value?.takeIf { it > 0L }
                if (validChatId != null) {
                    com.example.Screen.ChatDetail(validChatId)
                } else {
                    com.example.Screen.Home
                }
            }
            is com.example.Screen.Home -> com.example.Screen.Home
            else -> {
                val activeId = savedStateHandle.get<Long>(KEY_SAVED_ACTIVE_CHAT_ID)?.takeIf { it > 0L }
                    ?: _currentChatId.value?.takeIf { it > 0L }
                if (activeId != null) {
                    com.example.Screen.ChatDetail(activeId)
                } else {
                    com.example.Screen.Home
                }
            }
        }
        navigateToScreen(targetScreen)
        return targetScreen
    }

    val savedContacts: StateFlow<List<com.example.util.ContactChatProfile>> =
        com.example.util.ContactChatManager.savedContacts

    val currentChat: StateFlow<ChatSession?> = _currentChatId
        .flatMapLatest { id ->
            if (id != null) {
                flow {
                    emitAll(repository.getChatById(id))
                }.flowOn(Dispatchers.IO)
            } else {
                flowOf(null)
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = null
        )

    // Raw messages from MessageRepository
    val rawCurrentMessages: StateFlow<List<ChatMessage>> = _currentChatId
        .flatMapLatest { id ->
            if (id != null) {
                flow {
                    emitAll(messageRepository.getMessagesForChat(id))
                }.flowOn(Dispatchers.IO)
            } else {
                flowOf(emptyList())
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = emptyList()
        )

    // Hot memory-buffered messages (avoids freezing on large chat threads)
    val hotMessages: StateFlow<List<ChatMessage>> = bufferManager.hotMessages
    val bufferMetrics: StateFlow<BufferMetrics> = bufferManager.bufferMetrics
    val hasMoreOlderMessages: StateFlow<Boolean> = bufferManager.hasMoreOlderMessages
    val isLoadingOlder: StateFlow<Boolean> = bufferManager.isLoadingOlder

    val allMessages: StateFlow<List<ChatMessage>> =
        flow {
            emitAll(messageRepository.getAllMessages())
        }
            .flowOn(Dispatchers.IO)
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000),
                initialValue = emptyList()
            )

    private val _streamingText = MutableStateFlow<String?>(null)
    val streamingText: StateFlow<String?> = _streamingText.asStateFlow()

    private val _isGenerating = MutableStateFlow(false)
    val isGenerating: StateFlow<Boolean> = _isGenerating.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _triggerBanner = MutableStateFlow<TriggerBanner?>(null)
    val triggerBanner: StateFlow<TriggerBanner?> = _triggerBanner.asStateFlow()

    private val _isAutoSpeakEnabled = MutableStateFlow(appPrefs.getBoolean("assistant_voice_enabled", true))
    val isAutoSpeakEnabled: StateFlow<Boolean> = _isAutoSpeakEnabled.asStateFlow()

    // Active stopwatch/timer tracking state per listed chat
    private val _activeTimerChatIds = MutableStateFlow<Set<Long>>(emptySet())
    val activeTimerChatIds: StateFlow<Set<Long>> = _activeTimerChatIds.asStateFlow()

    private val _liveTrackedSeconds = MutableStateFlow<Map<Long, Long>>(emptyMap())
    val liveTrackedSeconds: StateFlow<Map<Long, Long>> = _liveTrackedSeconds.asStateFlow()

    // Open chat stopwatch/timer: only persists as long as the chat is open (not necessarily active)
    private val _openChatTimerSeconds = MutableStateFlow(0L)
    val openChatTimerSeconds: StateFlow<Long> = _openChatTimerSeconds.asStateFlow()

    private val _isOpenChatTimerRunning = MutableStateFlow(false)
    val isOpenChatTimerRunning: StateFlow<Boolean> = _isOpenChatTimerRunning.asStateFlow()

    // Comparison UI element toggle for Usage Limits vs Cache
    private val _showUsageLimitsComparison = MutableStateFlow(true)
    val showUsageLimitsComparison: StateFlow<Boolean> = _showUsageLimitsComparison.asStateFlow()

    // Gemini Coupler & Piggyback Bridge State
    private val _lastCouplerHandoffTime = MutableStateFlow<Long?>(null)
    val lastCouplerHandoffTime: StateFlow<Long?> = _lastCouplerHandoffTime.asStateFlow()

    // Dedicated Screenshot & Image Staging Pipeline
    val stagedImageUri: StateFlow<Uri?> = GeminiCouplerBridge.stagedImageUri
    val stagedImageInfo: StateFlow<StagedImageInfo?> = GeminiCouplerBridge.stagedImageInfo
    val imagePayloadChannel = GeminiCouplerBridge.imagePayloadChannel

    private val _screenshotBanner = MutableStateFlow<StagedImageInfo?>(null)
    val screenshotBanner: StateFlow<StagedImageInfo?> = _screenshotBanner.asStateFlow()

    private val _stagedMediaUri = MutableStateFlow<Uri?>(null)
    val stagedMediaUri: StateFlow<Uri?> = _stagedMediaUri.asStateFlow()

    private val _stagedMediaType = MutableStateFlow<String?>(null)
    val stagedMediaType: StateFlow<String?> = _stagedMediaType.asStateFlow()

    @Volatile
    private var isScreenshotWatcherInitialized: Boolean = false
    private val screenshotWatcher: ScreenshotWatcher by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        isScreenshotWatcherInitialized = true
        ScreenshotWatcher(application) { uri ->
            stageImage(uri)
        }
    }

    private val chatImportWorker: ChatImportWorker by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ChatImportWorker(application, database.chatDao())
    }
    private val _importProgressState = MutableStateFlow(ImportProgressState())
    val importProgressState: StateFlow<ImportProgressState> = _importProgressState.asStateFlow()

    // Dual-Key Failover State
    val apiKeyManager = ApiKeyManager.getInstance(application)
    val activeKeyType: StateFlow<ActiveKeyType> = apiKeyManager.activeKeyType
    val primaryApiKey: StateFlow<String> = apiKeyManager.primaryKeyFlow
    val backupApiKey: StateFlow<String> = apiKeyManager.backupKeyFlow

    fun setPrimaryApiKey(key: String) {
        apiKeyManager.setPrimaryApiKey(key)
    }

    fun stageMediaForAnalysis(uri: Uri, mimeType: String) {
        _stagedMediaUri.value = uri
        _stagedMediaType.value = mimeType
    }

    fun clearStagedMedia() {
        _stagedMediaUri.value = null
        _stagedMediaType.value = null
    }

    /**
     * Generates an image using Gemini Image model, saves it locally, and posts it to the chat.
     */
    fun generateImageAndPostToChat(prompt: String, aspectRatio: String) {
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

    fun setBackupApiKey(key: String) {
        apiKeyManager.setBackupApiKey(key)
    }

    fun toggleActiveKey() {
        apiKeyManager.toggleActiveKey()
    }

    fun resetToPrimaryApiKey() {
        apiKeyManager.resetToPrimary()
    }

    private var timerTickerJob: Job? = null
    private var activeGenerationJob: Job? = null
    private var uiMicDebounceJob: Job? = null
    internal val UI_MIC_HARDWARE_CLEAR_DELAY_MS = 500L
    val isUiMicDebouncePending: Boolean
        get() = uiMicDebounceJob?.isActive == true
    private val voicePcmOutputStream = java.io.ByteArrayOutputStream()
    private val _lastAudioPacketTimestampMs = MutableStateFlow(System.currentTimeMillis())
    val lastAudioPacketTimestampMs: StateFlow<Long> = _lastAudioPacketTimestampMs.asStateFlow()

    init {
        appPrefs.edit().remove(KEY_PERSISTED_ACTIVE_CHAT_ID).apply()
        com.example.voice.WakeWordVoiceService.onDiagnosticTraceCallback = { stage, details ->
            speechRecognitionCoordinator.recordTrace(stage, details)
        }
        com.example.voice.WakeWordVoiceService.onMissingPermissionsCallback = { missing ->
            triggerPermissionGateDialog(missing, reason = "wake_word_voice_service")
        }
        com.example.voice.PermissionGuard.onGlobalMissingPermissionsDetected = { missing, reason ->
            triggerPermissionGateDialog(missing, reason = reason)
        }
        com.example.voice.PermissionGuard.onBatteryOptimizationRestrictedDetected = { status, _ ->
            triggerBatteryOptimizationAlert(status = status, showDialog = true)
        }
        snippetPlayer.setVolume(_masterVolume.value)
        wakeWordManager.wakeWordSensitivity = _wakeWordSensitivity.value

        viewModelScope.launch(Dispatchers.IO) {
            runCatching { com.example.util.AppSettingsManager.ensureInitialized(application) }
            _adventureState.update { current ->
                current.copy(
                    offlineQueueingModeEnabled = com.example.util.AppSettingsManager.isOfflineQuestQueueingEnabled(application)
                )
            }
            runCatching { com.example.voice.WakeWordRoutingEngine.loadVoiceInteractionHistory(application) }
            runCatching { networkStatusTracker.startTracking() }
            runCatching { refreshBatteryOptimizationStatus(showDialogIfRestricted = false) }
            runCatching { refreshBatteryDrainEstimate() }
            runCatching { com.example.heartbeat.BackupReminderWorker.schedulePeriodicBackupReminder(application) }
            runCatching { screenshotWatcher.startWatching() }
            runCatching {
                _wakeWordStorageBytes.value = wakeWordStorageManager.getTotalStorageBytes()
            }
            runCatching { repository.pruneLegacyAudioPlaceholders() }
        }

        viewModelScope.launch {
            var isInitialDsEmission = true
            com.example.util.WakeWordDataStoreManager.observeVoiceSensitivity(application)
                .flowOn(Dispatchers.IO)
                .collect { dsSensitivity ->
                    val skipStaleInitial = isInitialDsEmission && hasExplicitSensitivityUpdate
                    isInitialDsEmission = false
                    if (!skipStaleInitial) {
                        val clamped = dsSensitivity.coerceIn(0.50f, 0.98f)
                        if (_wakeWordSensitivity.value != clamped) {
                            _wakeWordSensitivity.value = clamped
                            wakeWordManager.wakeWordSensitivity = clamped
                            appPrefs.edit().putFloat("wake_word_sensitivity", clamped).apply()
                            com.example.util.AppSettingsManager.saveCustomWakeWordSensitivity(application, clamped)
                            com.example.voice.LocalKeywordSpotterEngine.syncConfiguration(
                                customWakePhrase = customWakeWordPhrase.value,
                                sensitivityThreshold = clamped
                            )
                        }
                    }
                }
        }
        // Sync active chats with wake word manager, seed Room wake-word records, and populate base tracked seconds
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                wakeWordRepository.ensureSeededFromChatsAndDefaults(
                    chats = emptyList(),
                    initialDictate = _dictateTrigger.value,
                    initialSend = _sendTrigger.value,
                    initialHeartbeat = _heartbeatTrigger.value,
                    initialSensitivity = _wakeWordSensitivity.value
                )
            }
            allChats.collect { chats ->
                if (chats.isNotEmpty()) {
                    wakeWordManager.updateActiveChats(chats)
                    withContext(Dispatchers.IO) {
                        wakeWordRepository.ensureSeededFromChatsAndDefaults(
                            chats = chats,
                            initialDictate = _dictateTrigger.value,
                            initialSend = _sendTrigger.value,
                            initialHeartbeat = _heartbeatTrigger.value,
                            initialSensitivity = _wakeWordSensitivity.value
                        )
                    }
                }
                for (chat in chats) {
                    loadWakeWordSamples(chat.id)
                }
                _liveTrackedSeconds.update { currentMap ->
                    val mutable = currentMap.toMutableMap()
                    for (chat in chats) {
                        if (!mutable.containsKey(chat.id)) {
                            mutable[chat.id] = chat.totalTrackedSeconds
                        }
                    }
                    mutable
                }
            }
        }

        // Hydrate and reactively sync Room-persisted wake words and hands-free triggers into WakeWordManager
        viewModelScope.launch {
            var isInitialRoomEmission = true
            flow { emitAll(wakeWordRepository.allWakeWords) }
                .flowOn(Dispatchers.IO)
                .collect { allConfigured ->
                    val skipStaleInitialSens = isInitialRoomEmission && hasExplicitSensitivityUpdate
                    isInitialRoomEmission = false
                    wakeWordManager.updateConfiguredWakeWords(
                        allConfigured.filter { it.triggerType == WakeWord.TYPE_CHAT }
                    )
                    allConfigured.firstOrNull {
                        it.triggerType == WakeWord.TYPE_HANDS_FREE && it.commandRole == WakeWord.ROLE_DICTATE
                    }?.let { row ->
                        if (row.phrase.isNotBlank() && _dictateTrigger.value != row.phrase) {
                            _dictateTrigger.value = row.phrase
                            wakeWordManager.dictateTrigger = row.phrase
                            appPrefs.edit().putString("dictate_trigger", row.phrase).apply()
                        }
                    }
                    allConfigured.firstOrNull {
                        it.triggerType == WakeWord.TYPE_HANDS_FREE && it.commandRole == WakeWord.ROLE_SEND
                    }?.let { row ->
                        if (row.phrase.isNotBlank() && _sendTrigger.value != row.phrase) {
                            _sendTrigger.value = row.phrase
                            wakeWordManager.sendTrigger = row.phrase
                            appPrefs.edit().putString("send_trigger", row.phrase).apply()
                        }
                    }
                    allConfigured.firstOrNull {
                        it.triggerType == WakeWord.TYPE_HANDS_FREE && it.commandRole == WakeWord.ROLE_HEARTBEAT
                    }?.let { row ->
                        if (row.phrase.isNotBlank() && _heartbeatTrigger.value != row.phrase) {
                            _heartbeatTrigger.value = row.phrase
                            wakeWordManager.heartbeatTrigger = row.phrase
                            appPrefs.edit().putString("heartbeat_trigger", row.phrase).apply()
                        }
                    }
                    if (!skipStaleInitialSens) {
                        allConfigured.firstOrNull {
                            it.triggerType == WakeWord.TYPE_HANDS_FREE
                        }?.sensitivity?.let { savedSens ->
                            val clamped = savedSens.coerceIn(0.50f, 0.98f)
                            if (_wakeWordSensitivity.value != clamped) {
                                _wakeWordSensitivity.value = clamped
                                wakeWordManager.wakeWordSensitivity = clamped
                                appPrefs.edit().putFloat("wake_word_sensitivity", clamped).apply()
                            }
                        }
                    }
                }
        }

        // Keep memory buffer and passive Chrome Bridge staging synced with repository messages
        viewModelScope.launch {
            rawCurrentMessages.collect { messages ->
                _currentChatId.value?.let { id ->
                    bufferManager.updateFullMessageList(id, messages)
                    val activeChat = currentChat.value ?: allChats.value.firstOrNull { it.id == id }
                    stageChatAndUrlPassively(chat = activeChat, messages = messages)
                    val nonDeletedCount = messages.count { !it.isDeleted && it.sanitizedTextContent.isNotBlank() }
                    if (nonDeletedCount in 2..4 && activeChat?.summary.isNullOrBlank()) {
                        maybeGenerateAutoSummaryForChat(id, messages)
                    }
                }
            }
        }

        // bufferManager DataStore observers are bound lazily on Dispatchers.IO when bufferManager is accessed

        // Wire wake turn audio handoff so buffered wake audio is prepended into the active chat turn
        wakeWordManager.onWakeAudioHandoff = { wakeBytes ->
            if (!WakeWordManager.isPcmByteBufferSilent(wakeBytes, wakeBytes.size)) {
                _lastAudioPacketTimestampMs.value = WakeWordManager.resolvePresentationTimestamp(System.currentTimeMillis())
                synchronized(voicePcmOutputStream) {
                    val existing = voicePcmOutputStream.toByteArray()
                    voicePcmOutputStream.reset()
                    val maxBytes = 16000 * 2 * 30
                    val wakeToWrite = wakeBytes.size.coerceAtMost(maxBytes)
                    voicePcmOutputStream.write(wakeBytes, 0, wakeToWrite)
                    if (existing.isNotEmpty() && !existing.contentEquals(wakeBytes)) {
                        val remaining = (maxBytes - voicePcmOutputStream.size()).coerceAtLeast(0)
                        if (remaining > 0) {
                            voicePcmOutputStream.write(existing, 0, existing.size.coerceAtMost(remaining))
                        }
                    }
                }
            }
        }

        // Synchronously reset stale draft, hung recognizers, and active voice state whenever a wake word hits
        // (even if the user is ALREADY in ChatDetailScreen or holding an unsent draft).
        // Do NOT assign recognized speech to _currentDraftText—keep the draft state and bottom input field blank.
        wakeWordManager.onStopSpeechRecognizerForWakeHandoff = {
            stopSpeechRecognizerInternal(markIntentionallyPaused = false)
            releaseAllNativeAudioRecordTracksForSpeechRecognizer()
            wakeWordManager.abandonExclusiveAudioFocus()
        }

        wakeWordManager.onChatTurnCompleted = {
            _isInChatDictationActive.value = false
            _dictationPreviewText.value = ""
            speechRecognitionCoordinator.setInChatDictationMode(false)
        }

        wakeWordManager.onWakeForceReset = { chatId, chatTitle, keyword, sanitizedQuery ->
            val hasProtectedWakeDictationLatch = speechRecognitionCoordinator.hasPendingWakeHandoffSettle ||
                speechRecognitionCoordinator.isWakeHandoffLatched
            _isWakeHandoffInProgress.value = true
            if (!hasProtectedWakeDictationLatch || !sanitizedQuery.isNullOrBlank()) {
                _isInChatDictationActive.value = false
                _dictationPreviewText.value = ""
                speechRecognitionCoordinator.setInChatDictationMode(false, forceClearWakeLatch = !sanitizedQuery.isNullOrBlank())
            }
            if (isTextToSpeechManagerInitialized) {
                textToSpeechManager.bargeInAndStop()
            }
            if (isStreamingVoicePlayerInitialized) {
                streamingVoicePlayer.stop()
            }
            if (!hasProtectedWakeDictationLatch &&
                (speechRecognitionCoordinator.isListening.value || speechRecognitionCoordinator.isRecognizerSessionActive)
            ) {
                stopSpeechRecognizerInternal(markIntentionallyPaused = false)
            }
            releaseAllNativeAudioRecordTracksForSpeechRecognizer(reason = "wake_word_detected")
            wakeWordManager.abandonExclusiveAudioFocus()
            _currentDraftText.value = ""
            _wakeRetriggerEventId.update { it + 1L }
            val availableChats = getAvailableActiveChatsSync()
            val validTargetChat = availableChats.firstOrNull { it.id == chatId && !it.isDeleted }
                ?: availableChats.firstOrNull { it.isDefaultWakeChat && !it.isDeleted }?.takeIf { chatId <= 0L }
                ?: availableChats.firstOrNull { !it.isDeleted }?.takeIf { chatId <= 0L }
            if (availableChats.isEmpty() && validTargetChat == null) {
                triggerNoChatsFoundEmptyState(
                    matchedPhrase = keyword,
                    initialQuery = sanitizedQuery,
                    source = "on_wake_force_reset"
                )
            } else {
                val validWakeQuery = sanitizeValidWakeQuery(sanitizedQuery)
                val resolvedCueChatId = validTargetChat?.id ?: chatId
                val resolvedCueChatTitle = validTargetChat?.title ?: chatTitle
                val inBackgroundNow = !isAppInForeground &&
                    !com.example.voice.WakeWordVoiceService.isMainActivityInForeground &&
                    !com.example.voice.WakeWordVoiceService.isWindowFocusedGlobal
                if (resolvedCueChatId > 0L) {
                    _wakeReadyVisualCue.value = WakeReadyCueState(
                        wakePhrase = keyword,
                        chatId = resolvedCueChatId,
                        chatTitle = resolvedCueChatTitle,
                        followUpQuery = validWakeQuery,
                        detectedInBackground = inBackgroundNow
                    )
                }
                _triggerBanner.value = TriggerBanner(
                    chatTitle = resolvedCueChatTitle,
                    matchedWord = keyword,
                    query = validWakeQuery
                )
                val blockedHere = isWakeAutoNavigationBlockedOnCurrentScreen()
                triggerWakeHandoffVisualIndicator(
                    matchedPhrase = keyword,
                    targetChatId = resolvedCueChatId,
                    targetChatTitle = resolvedCueChatTitle,
                    initialStage = if (blockedHere) {
                        com.example.ui.components.WakeHandoffStage.CALIBRATION_ONLY
                    } else {
                        com.example.ui.components.WakeHandoffStage.ROUTING_HANDOFF
                    },
                    followUpQuery = validWakeQuery
                )
                if (validTargetChat != null && !blockedHere) {
                    com.example.ui.components.GlobalDrawerController.closeLeftNavDrawer()
                    com.example.ui.components.GlobalDrawerController.closeRightQuickActionDrawer()
                    openChat(validTargetChat.id)
                    _currentScreen.value = com.example.Screen.ChatDetail(validTargetChat.id)
                    savedStateHandle[KEY_SAVED_ACTIVE_CHAT_ID] = validTargetChat.id
                    if (validWakeQuery == null && !_isSleepMode.value && !_hasWindowFocus.value) {
                        pendingBackgroundWakeDictationPhrase = keyword
                    }
                }
                if (validWakeQuery != null && !blockedHere) {
                    speechRecognitionCoordinator.setProcessingState(true, lockForActiveTurn = true)
                    _lastDispatchedVoicePrompt.value = validWakeQuery
                    _pendingWakeQuery.value = validWakeQuery
                    updateWakeHandoffVisualStage(
                        stage = com.example.ui.components.WakeHandoffStage.DISPATCHING_QUERY,
                        autoHideAfterMs = WAKE_HANDOFF_QUERY_DISPATCH_AUTO_HIDE_MS
                    )
                } else {
                    _pendingWakeQuery.value = null
                }
            }
        }

        // Listen for wake word detections
        viewModelScope.launch {
            wakeWordManager.triggerEvents.collect { event ->
                // 1. The exact moment the wake word is detected, immediately invoke synchronous release
                //    BEFORE firing any navigation intent or state update to open the Chat screen.
                _isWakeHandoffInProgress.value = true
                triggerWakeHandoffVisualIndicator(
                    matchedPhrase = event.matchedWord,
                    targetChatId = event.chatId,
                    targetChatTitle = event.chatTitle,
                    initialStage = com.example.ui.components.WakeHandoffStage.DETECTED,
                    followUpQuery = event.initialQuery
                )
                com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("wake_word_detected")
                if (!speechRecognitionCoordinator.hasPendingWakeHandoffSettle &&
                    !speechRecognitionCoordinator.isWakeHandoffLatched &&
                    (speechRecognitionCoordinator.isListening.value || speechRecognitionCoordinator.isRecognizerSessionActive)
                ) {
                    stopSpeechRecognizerInternal(markIntentionallyPaused = false)
                }
                audioRecorder.stopAndReleaseHardware()
                wakeWordManager.stopAndReleaseAudioRecordSynchronously()
                wakeWordManager.abandonExclusiveAudioFocus()

                if (event.capturedAudioBytes.isNotEmpty() &&
                    !WakeWordManager.isPcmByteBufferSilent(event.capturedAudioBytes, event.capturedAudioBytes.size)
                ) {
                    synchronized(voicePcmOutputStream) {
                        if (voicePcmOutputStream.size() == 0) {
                            voicePcmOutputStream.write(event.capturedAudioBytes)
                        }
                    }
                }
                val availableChats = getAvailableActiveChatsSync().filter { !it.isDeleted }
                val explicitEventChat = if (event.chatId > 0L) {
                    availableChats.firstOrNull { it.id == event.chatId }
                        ?: repository.getChatByIdSync(event.chatId)?.takeIf { !it.isDeleted }
                } else {
                    null
                }
                if (availableChats.isEmpty() && explicitEventChat == null) {
                    triggerNoChatsFoundEmptyState(
                        matchedPhrase = event.matchedWord,
                        initialQuery = event.initialQuery,
                        source = "wake_trigger_event"
                    )
                    return@collect
                }
                val resolvedLoc = com.example.util.AppSettingsManager.resolveCurrentLocationContext(getApplication())
                val routingDecision = com.example.voice.WakeWordRoutingEngine.resolveTargetChatForWakeWord(
                    spokenWakePhrase = event.matchedWord,
                    chats = availableChats,
                    configuredWakeWords = allWakeWords.value,
                    favoriteChatIds = favoriteChatIds.value,
                    contextualRoutingEnabled = contextualRoutingEnabled.value,
                    promptFavoritesOnGeneralWake = promptFavoritesOnWake.value,
                    chatCategoryMap = chatCategoryMap.value,
                    chatTagsMap = chatTagsMap.value,
                    chatPriorityMap = chatPriorityMap.value,
                    locationProfile = resolvedLoc.effectiveProfile,
                    contextTriggerRules = contextTriggerRules.value,
                    categoryWakeWordMap = categoryWakeWordMap.value,
                    wakeWordActionMap = wakeWordActionMap.value,
                    spokenContextOrTranscript = event.initialQuery.orEmpty()
                )
                _matchedWakeCategory.value = routingDecision?.matchedCategory
                val currentlyOpenChatId = _currentChatId.value?.takeIf { id ->
                    id > 0L && _currentScreen.value is com.example.Screen.Chat && availableChats.any { it.id == id }
                }
                val isGenericSpokenWake = event.matchedWord.trim().lowercase(java.util.Locale.ROOT) in
                    com.example.voice.WakeWordRoutingEngine.GENERIC_WAKE_PHRASES
                val isExplicitSessionOrCategoryMatch = routingDecision != null && (
                    routingDecision.shouldAutoOpenDirectly ||
                        routingDecision.routingSource == com.example.voice.WakeRoutingSource.CATEGORY_MATCH ||
                        (routingDecision.routingSource == com.example.voice.WakeRoutingSource.SPECIFIC_WAKE_WORD && !isGenericSpokenWake)
                    )
                val preferredChatId = when {
                    explicitEventChat != null && explicitEventChat.id > 0L -> explicitEventChat.id
                    isExplicitSessionOrCategoryMatch && routingDecision!!.targetChat.id > 0L -> routingDecision.targetChat.id
                    currentlyOpenChatId != null -> currentlyOpenChatId
                    routingDecision?.targetChat?.id != null && routingDecision.targetChat.id > 0L -> routingDecision.targetChat.id
                    routingDecision?.fallbackChat?.id != null && routingDecision.fallbackChat.id > 0L -> routingDecision.fallbackChat.id
                    else -> event.chatId
                }
                val matchedAction = routingDecision?.matchedActionType
                    ?: com.example.util.WakeWordActionType.OPEN_CHAT

                var resolvedChatId = resolveOrEnsureTargetChatId(preferredChatId)
                var wasAlreadyInResolvedChat = currentlyOpenChatId != null && currentlyOpenChatId == resolvedChatId
                var resolvedChatSession = repository.getChatByIdSync(resolvedChatId)?.takeIf { !it.isDeleted }
                    ?: routingDecision?.targetChat
                var resolvedChatTitle = resolvedChatSession?.title ?: event.chatTitle
                val routingReasonText = routingDecision?.routingReason
                    ?: "Opened via wake word \"${event.matchedWord}\""
                val routingSourceType = routingDecision?.routingSource
                    ?: com.example.voice.WakeRoutingSource.SPECIFIC_WAKE_WORD
                _lastDetectedWakePhrase.value = event.matchedWord

                // Execute linked chats and pre-defined actions immediately without confirmation overlay
                _pendingWakeActivationOverlay.value = null
                _showWakeFavoritesPickerDialog.value = false

                val inBackground = !isAppInForeground &&
                    !com.example.voice.WakeWordVoiceService.isMainActivityInForeground &&
                    !com.example.voice.WakeWordVoiceService.isWindowFocusedGlobal
                _wakeReadyVisualCue.value = WakeReadyCueState(
                    wakePhrase = event.matchedWord,
                    chatId = resolvedChatId,
                    chatTitle = resolvedChatTitle,
                    followUpQuery = event.initialQuery,
                    detectedInBackground = inBackground
                )
                // Only post an external PendingIntent notification when the app is genuinely in the background
                // so foreground voice navigation never triggers external activity intents.
                if (inBackground) {
                    val matchedWake = allWakeWords.value.firstOrNull {
                        it.phrase.equals(event.matchedWord, ignoreCase = true)
                    } ?: WakeWord(
                        phrase = event.matchedWord,
                        triggerType = TriggerType.CHAT,
                        chatId = resolvedChatId,
                        chatTitle = resolvedChatTitle,
                        sensitivity = _wakeWordSensitivity.value
                    )
                    com.example.voice.WakeWordVoiceService.postWakeWordReadyCueNotification(
                        context = getApplication(),
                        result = com.example.voice.WakeWordDetectionResult(
                            wakeWord = matchedWake,
                            matchedPhrase = event.matchedWord,
                            followUpQuery = event.initialQuery,
                            rawTranscript = event.initialQuery ?: event.matchedWord
                        )
                    )
                }
                val customWords = listOfNotNull(event.matchedWord.takeIf { it.isNotBlank() })
                val strippedCandidate = com.example.voice.AudioCommandSanitizer.stripWakeWordTrigger(
                    rawText = event.initialQuery ?: "",
                    customWakeWords = customWords
                )
                val sanitizedQuery = sanitizeValidWakeQuery(strippedCandidate)
                val blockedOnProtectedScreen = !inBackground && isWakeAutoNavigationBlockedOnCurrentScreen()
                if (!blockedOnProtectedScreen) {
                    com.example.ui.components.GlobalDrawerController.closeLeftNavDrawer()
                    com.example.ui.components.GlobalDrawerController.closeRightQuickActionDrawer()
                    if (!inBackground) {
                        com.example.voice.WakeWordVoiceService.cancelWakeWordReadyCueNotification(getApplication())
                    }

                    if (matchedAction == com.example.util.WakeWordActionType.TOGGLE_QUIET_MODE) {
                        val quietNow = toggleQuietMode()
                        _triggerBanner.value = TriggerBanner(
                            chatTitle = if (quietNow) "Quiet Mode ON" else "Quiet Mode OFF",
                            matchedWord = event.matchedWord,
                            query = null
                        )
                        _isWakeHandoffInProgress.value = false
                        clearStaleProcessingIfIdle("wake_action_quiet_mode")
                        return@collect
                    }

                    if (matchedAction == com.example.util.WakeWordActionType.OPEN_SEARCH) {
                        _triggerBanner.value = TriggerBanner(
                            chatTitle = "History Search",
                            matchedWord = event.matchedWord,
                            query = sanitizedQuery
                        )
                        _pendingWakeQuery.value = null
                        _isWakeHandoffInProgress.value = false
                        clearStaleProcessingIfIdle("wake_action_open_search")
                        _currentScreen.value = com.example.Screen.History
                        return@collect
                    }

                    if (matchedAction == com.example.util.WakeWordActionType.START_NEW_CHAT) {
                        val newTitle = routingDecision?.newChatTitle?.takeIf { it.isNotBlank() }
                            ?: "${event.matchedWord.trim()} Chat"
                        val createdId = repository.saveChat(
                            ChatSession(
                                title = newTitle,
                                wakeWord = event.matchedWord.trim(),
                                systemInstruction = "You are Gemini, an intelligent and helpful AI assistant.",
                                isPersistent = true,
                                createdAt = System.currentTimeMillis(),
                                lastUpdatedAt = System.currentTimeMillis()
                            )
                        )
                        if (createdId > 0L) {
                            resolvedChatId = createdId
                            wasAlreadyInResolvedChat = false
                            resolvedChatTitle = newTitle
                            resolvedChatSession = repository.getChatByIdSync(createdId)
                            syncChatToCloudIfSignedIn(createdId)
                        }
                    }

                    _triggerBanner.value = TriggerBanner(
                        chatTitle = resolvedChatTitle,
                        matchedWord = event.matchedWord,
                        query = sanitizedQuery ?: routingDecision?.starterPrompt
                    )
                    updateWakeHandoffVisualStage(
                        stage = com.example.ui.components.WakeHandoffStage.ROUTING_HANDOFF,
                        targetChatId = resolvedChatId,
                        targetChatTitle = resolvedChatTitle,
                        followUpQuery = sanitizedQuery ?: routingDecision?.starterPrompt
                    )
                    if (!wasAlreadyInResolvedChat) {
                        openChat(resolvedChatId)
                    }
                    _currentScreen.value = com.example.Screen.ChatDetail(resolvedChatId)
                    savedStateHandle[KEY_SAVED_ACTIVE_CHAT_ID] = resolvedChatId
                    _wakeRetriggerEventId.update { it + 1L }

                    if (matchedAction == com.example.util.WakeWordActionType.SUMMARIZE_RECENT) {
                        val summaryTargetChat = resolvedChatSession
                        if (summaryTargetChat != null) {
                            val msgs = messageRepository.getMessagesForChatSync(resolvedChatId)
                            _wakeConversationSummary.value = com.example.voice.WakeWordRoutingEngine.buildInstantWakeConversationSummary(
                                chat = summaryTargetChat,
                                messages = msgs,
                                matchedWakeWord = event.matchedWord,
                                routingSource = routingSourceType,
                                routingReason = routingReasonText
                            )
                        }
                    }

                    val effectivePrompt = sanitizedQuery
                        ?: routingDecision?.starterPrompt?.trim()?.takeIf { it.isNotBlank() }
                    val alreadyDispatchedDirectly = effectivePrompt != null &&
                        effectivePrompt.equals(lastDirectVoiceDispatchPrompt, ignoreCase = true) &&
                        (System.currentTimeMillis() - lastDirectVoiceDispatchAtMs) < 2500L
                    if (effectivePrompt != null && !_isGenerating.value && !alreadyDispatchedDirectly) {
                        _pendingWakeQuery.value = effectivePrompt
                        val verifiedPending = sanitizeValidWakeQuery(_pendingWakeQuery.value)
                        _pendingWakeQuery.value = null
                        if (verifiedPending != null) {
                            val handoffAudio = synchronized(voicePcmOutputStream) {
                                val bytes = voicePcmOutputStream.toByteArray()
                                voicePcmOutputStream.reset()
                                bytes
                            }.takeIf { WakeWordManager.shouldTransmitAudioPacket(it.size, it) }
                            releaseMicAndAudioFocusForWakeHandoffAndTts("wake_word_detected", enterProcessing = true)
                            updateWakeHandoffVisualStage(
                                stage = com.example.ui.components.WakeHandoffStage.DISPATCHING_QUERY,
                                targetChatId = resolvedChatId,
                                targetChatTitle = resolvedChatTitle,
                                followUpQuery = verifiedPending,
                                autoHideAfterMs = WAKE_HANDOFF_QUERY_DISPATCH_AUTO_HIDE_MS
                            )
                            sendMessage(
                                chatId = resolvedChatId,
                                text = verifiedPending,
                                audioBytes = handoffAudio,
                                triggeredByWakeWord = true
                            )
                        } else {
                            _isWakeHandoffInProgress.value = false
                            clearStaleProcessingIfIdle("wake_trigger_invalid_pending")
                        }
                    } else if (effectivePrompt == null) {
                        _pendingWakeQuery.value = null
                        if (!_isSleepMode.value) {
                            if (!_hasWindowFocus.value) {
                                pendingBackgroundWakeDictationPhrase = event.matchedWord
                            }
                            if (speechRecognitionCoordinator.hasPendingWakeHandoffSettle ||
                                speechRecognitionCoordinator.isWakeHandoffLatched ||
                                speechRecognitionCoordinator.isInChatDictationMode
                            ) {
                                _isInternalDictationActive.value = true
                                _isWakeHandoffInProgress.value = false
                            } else {
                                startHandsFreeInChatDictationAfterWake(event.matchedWord)
                            }
                        } else {
                            _isWakeHandoffInProgress.value = false
                            dismissWakeHandoffVisualIndicator()
                            clearStaleProcessingIfIdle("wake_trigger_sleep_mode")
                        }
                    } else {
                        _pendingWakeQuery.value = null
                        _isWakeHandoffInProgress.value = false
                        clearStaleProcessingIfIdle("wake_trigger_already_dispatched")
                    }
                } else {
                    _triggerBanner.value = TriggerBanner(
                        chatTitle = resolvedChatTitle,
                        matchedWord = event.matchedWord,
                        query = sanitizedQuery
                    )
                    updateWakeHandoffVisualStage(
                        stage = com.example.ui.components.WakeHandoffStage.CALIBRATION_ONLY,
                        targetChatId = resolvedChatId,
                        targetChatTitle = resolvedChatTitle,
                        followUpQuery = sanitizedQuery,
                        autoHideAfterMs = WAKE_HANDOFF_SAFETY_WATCHDOG_MS
                    )
                    _pendingWakeQuery.value = null
                    _isWakeHandoffInProgress.value = false
                    speechRecognitionCoordinator.setProcessingState(false)
                    if (_isHandsFreeActive.value && !_isSleepMode.value) {
                        speechRecognitionCoordinator.setIntentionallyPaused(false)
                        startContinuousWakeWordListening(userInitiated = false)
                    }
                }

                // 3. Record voice history and build non-blocking conversation recap asynchronously after navigation
                val transcriptText = sanitizedQuery
                    ?: "Wake phrase \"${event.matchedWord}\" recognized ($routingReasonText)"
                webLinkHistoryManager.recordVoiceCommand(
                    commandType = VoiceCommandType.WAKE_WORD,
                    triggerPhrase = event.matchedWord,
                    recognizedTranscript = transcriptText,
                    chatTitle = resolvedChatTitle
                )
                val recentLog = com.example.voice.WakeWordRoutingEngine.voiceInteractionHistory.value.firstOrNull()
                val alreadyLoggedRecently = recentLog != null &&
                    recentLog.detectedWakePhrase.equals(event.matchedWord, ignoreCase = true) &&
                    (System.currentTimeMillis() - recentLog.timestampEpochMs) in 0L..1200L
                if (!alreadyLoggedRecently) {
                    val actionSummary = buildString {
                        append(if (inBackground) "Background PendingIntent wake -> " else "Foreground wake -> ")
                        append(if (blockedOnProtectedScreen) "Suppressed auto-switch for \"$resolvedChatTitle\"" else "Opened chat \"$resolvedChatTitle\"")
                        if (!sanitizedQuery.isNullOrBlank()) {
                            append(" & dispatched spoken prompt: \"$sanitizedQuery\"")
                        }
                    }
                    com.example.voice.WakeWordRoutingEngine.recordVoiceInteraction(
                        context = getApplication(),
                        detectedWakePhrase = event.matchedWord,
                        rawTranscript = event.initialQuery?.takeIf { it.isNotBlank() } ?: event.matchedWord,
                        followUpQuery = sanitizedQuery,
                        confidenceScore = _wakeWordSensitivity.value.coerceIn(0.5f, 0.99f),
                        acousticRmsDb = wakeWordManager.audioRmsDb.value,
                        routingOutcome = com.example.voice.VoiceRoutingOutcome.ROUTED_TO_CHAT,
                        targetChatId = resolvedChatId,
                        targetChatTitle = resolvedChatTitle,
                        routingDetail = actionSummary
                    )
                }
                val recentMsgs = withContext(Dispatchers.IO) {
                    messageRepository.getMessagesForChatSync(resolvedChatId)
                }
                if (resolvedChatSession != null) {
                    _wakeConversationSummary.value = com.example.voice.WakeWordRoutingEngine.buildInstantWakeConversationSummary(
                        chat = resolvedChatSession,
                        messages = recentMsgs,
                        matchedWakeWord = event.matchedWord,
                        routingSource = routingSourceType,
                        routingReason = routingReasonText
                    )
                }
            }
        }

        // Sync sleep mode changes from WakeWordManager and WakeWordVoiceService notification actions
        wakeWordManager.onSleepModeChanged = { sleeping, reason ->
            _isSleepMode.value = sleeping
            _sleepModeReason.value = if (sleeping) {
                reason.ifBlank { "Sleep Mode active — tap Wake Up or say \"Gemini, wake up\"" }
            } else {
                ""
            }
        }

        com.example.voice.WakeWordVoiceService.onSleepModeChangedCallback = { sleeping ->
            _isSleepMode.value = sleeping
            if (!sleeping) {
                _sleepModeReason.value = ""
                wakeWordManager.exitSleepMode("Resumed from notification")
            } else {
                if (_sleepModeReason.value.isBlank()) {
                    _sleepModeReason.value = "Sleep Mode active — tap Wake Up or say \"Gemini, wake up\""
                }
                wakeWordManager.enterSleepMode(_sleepModeReason.value)
            }
        }

        com.example.voice.WakeWordVoiceService.onWakeWordDetectedCallback = { match ->
            _isWakeHandoffInProgress.value = true
            com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("wake_word_detected")
            stopSpeechRecognizerInternal(markIntentionallyPaused = false)
            audioRecorder.stopAndReleaseHardware()
            wakeWordManager.stopAndReleaseAudioRecordSynchronously()
            wakeWordManager.abandonExclusiveAudioFocus()
            wakeWordManager.onKeywordHit(
                keyword = match.matchedPhrase,
                initialQuery = match.followUpQuery,
                targetChatIdOverride = match.wakeWord.effectiveTargetChatId
            )
        }

        com.example.voice.WakeWordVoiceService.onVoiceHistoryNavigationRequestedCallback = { transcript ->
            dispatchVoiceNavigationCommand(route = "history", rawTranscript = transcript)
        }

        com.example.voice.WakeWordVoiceService.onBatterySaverResumeRequestedCallback = {
            if (_isHandsFreeActive.value && !_isSleepMode.value) {
                audioRecorder.setIntentionallyPaused(false)
                speechRecognitionCoordinator.setIntentionallyPaused(false)
                com.example.voice.WakeWordVoiceService.setIntentionallyPaused(false)
                wakeWordManager.setStatusMessage("Resumed from Battery Saver pause")
                startContinuousWakeWordListening()
            }
        }

        com.example.voice.BatterySaverMonitorWorker.registerVoiceComponents(
            coordinator = speechRecognitionCoordinator,
            audioRecorder = audioRecorder,
            activeUseChecker = {
                isUserVoiceTurn.value ||
                    _isGenerating.value ||
                    isOrionVoicePlaying.value ||
                    isChatTurnRecording.value ||
                    _activeRecordingSlot.value != null
            },
            onStateChanged = { pausedByBatterySaver ->
                if (pausedByBatterySaver) {
                    wakeWordManager.isExternalSpeechRecognizerActive = false
                    wakeWordManager.stopContinuousListening()
                    wakeWordManager.setStatusMessage("Battery Saver active — microphone paused to extend battery life")
                } else if (_isHandsFreeActive.value && !_isSleepMode.value) {
                    wakeWordManager.setStatusMessage("Battery Saver off — resuming wake-word listening")
                    startContinuousWakeWordListening()
                }
            }
        )
        com.example.voice.BatterySaverMonitorWorker.schedulePeriodicWork(application)

        // Wire AudioRecord PCM stream (16000Hz, MONO, PCM_16BIT, VOICE_RECOGNITION with MIC fallback)
        // and Auto-Silence Cutoff into Gemini Native Audio pipeline
        wakeWordManager.onAudioPacketCaptured = { packet ->
            if (!WakeWordManager.isPcmByteBufferSilent(packet.pcmBytes, packet.bytesRead)) {
                _lastAudioPacketTimestampMs.value = WakeWordManager.resolvePresentationTimestamp(packet.presentationTimestampMs)
                synchronized(voicePcmOutputStream) {
                    if (voicePcmOutputStream.size() < 16000 * 2 * 30) { // Max 30s buffer
                        voicePcmOutputStream.write(packet.pcmBytes, 0, packet.bytesRead.coerceAtMost(packet.pcmBytes.size))
                    }
                }
            }
        }

        wakeWordManager.onAudioFrameCaptured = { pcmChunk ->
            if (wakeWordManager.onAudioPacketCaptured == null &&
                !WakeWordManager.isPcmByteBufferSilent(pcmChunk, pcmChunk.size)
            ) {
                _lastAudioPacketTimestampMs.value = WakeWordManager.resolvePresentationTimestamp(System.currentTimeMillis())
                synchronized(voicePcmOutputStream) {
                    if (voicePcmOutputStream.size() < 16000 * 2 * 30) { // Max 30s buffer
                        voicePcmOutputStream.write(pcmChunk)
                    }
                }
            }
        }

        wakeWordManager.onSpeechStarted = {
            // Preserve already-captured non-zero PCM samples in voicePcmOutputStream
            wakeWordManager.setStatusMessage("Capturing speech...")
        }

        wakeWordManager.onSilenceCutoffDetected = {
            sendAudioTurn()
        }

        // Wire Hands-Free triggers and callbacks into WakeWordManager
        wakeWordManager.dictateTrigger = _dictateTrigger.value
        wakeWordManager.sendTrigger = _sendTrigger.value
        wakeWordManager.heartbeatTrigger = _heartbeatTrigger.value
        wakeWordManager.isExternalSpeechRecognizerActive = false
        wakeWordManager.setHandsFreeMode(_isHandsFreeActive.value)

        wakeWordManager.onHandsFreePartialText = { partialText ->
            if (_isInChatDictationActive.value &&
                _currentChatId.value != null &&
                !com.example.voice.AudioCommandSanitizer.isSystemOrCommandStatusString(
                    text = partialText,
                    dictateTrigger = _dictateTrigger.value,
                    sendTrigger = _sendTrigger.value,
                    heartbeatTrigger = _heartbeatTrigger.value
                )
            ) {
                _currentDraftText.value = partialText
            }
        }

        wakeWordManager.onHandsFreeSend = { scrubbedUtterance ->
            val textToSend = if (scrubbedUtterance.isNotBlank()) scrubbedUtterance else _currentDraftText.value
            val cleaned = com.example.voice.AudioCommandSanitizer.sanitizeSpokenText(
                text = textToSend,
                sendTrigger = _sendTrigger.value,
                heartbeatTrigger = _heartbeatTrigger.value
            )
            if (cleaned.isNotBlank() &&
                !com.example.voice.AudioCommandSanitizer.isSystemOrCommandStatusString(
                    text = cleaned,
                    dictateTrigger = _dictateTrigger.value,
                    sendTrigger = _sendTrigger.value,
                    heartbeatTrigger = _heartbeatTrigger.value
                )
            ) {
                viewModelScope.launch {
                    val targetChatId = resolveOrEnsureTargetChatId(_currentChatId.value)
                    selectChat(targetChatId)
                    webLinkHistoryManager.recordVoiceCommand(
                        commandType = VoiceCommandType.VOICE_SEND,
                        triggerPhrase = _sendTrigger.value,
                        recognizedTranscript = cleaned,
                        chatTitle = currentChat.value?.title
                    )
                    _currentDraftText.value = ""
                    val bufferedAudio = synchronized(voicePcmOutputStream) {
                        val b = voicePcmOutputStream.toByteArray()
                        voicePcmOutputStream.reset()
                        b
                    }.takeIf { WakeWordManager.shouldTransmitAudioPacket(it.size, it) }
                    sendMessage(targetChatId, cleaned, audioBytes = bufferedAudio, triggeredByWakeWord = true)
                }
            }
        }

        wakeWordManager.onHandsFreeHeartbeat = {
            _lastHeartbeatPingTime.value = System.currentTimeMillis()
            webLinkHistoryManager.recordVoiceCommand(
                commandType = VoiceCommandType.HEARTBEAT,
                triggerPhrase = _heartbeatTrigger.value,
                recognizedTranscript = "Hands-free heartbeat ping command recognized",
                chatTitle = currentChat.value?.title
            )
            com.example.coupler.ChromeBridgeSocketManager.recordHeartbeatPing()
            com.example.heartbeat.HeartbeatAlarmReceiver.scheduleHeartbeatPing(getApplication(), 0L)
        }

        // Barge-In Interruption: user speaking wake or dictate words immediately halts TTS and Orion audio
        wakeWordManager.onBargeInDetected = {
            if (textToSpeechManager.isSpeaking.value || textToSpeechManager.hasPendingSettlingDelay) {
                textToSpeechManager.bargeInAndStop()
            }
            if (streamingVoicePlayer.isPlaying.value) {
                streamingVoicePlayer.stop()
            }
        }

        // Only forward genuine external permanent AUDIOFOCUS_LOSS (never same-process transient focus bounces)
        wakeWordManager.onAudioFocusChangeCallback = { focusChange ->
            if (!com.example.voice.WakeWordVoiceService.isSameProcessAudioFocusBounce() &&
                focusChange == android.media.AudioManager.AUDIOFOCUS_LOSS
            ) {
                speechRecognitionCoordinator.handleAudioFocusChange(focusChange)
            }
        }

        // Start the background sync relay server and local Chrome Bridge socket for passive staging
        localSyncServer.setChatDataProvider {
            val activeChat = currentChat.value ?: allChats.value.firstOrNull { it.id == _currentChatId.value }
            activeChat to rawCurrentMessages.value
        }
        localSyncServer.start(8765)
        ChromeBridgeSocketManager.start(application)
        nexusBridgeClient.bind()

        // Observe progress and results from both direct ChatImportWorker and background FileProcessingService
        viewModelScope.launch {
            chatImportWorker.progressState.collect { state ->
                _importProgressState.value = state
                if (!state.isImporting && state.importedCount > 0 && state.completedChatId != null) {
                    val targetId = state.completedChatId
                    if (targetId == _currentChatId.value) {
                        viewModelScope.launch(Dispatchers.IO) {
                            bufferManager.preloadAndAttachChat(targetId)
                        }
                    } else if (targetId > 0L) {
                        viewModelScope.launch(Dispatchers.IO) {
                            val title = repository.getChatByIdSync(targetId)?.title ?: state.fileName.ifBlank { "Restored Chat" }
                            emitRestoredChatSnackbar(targetId, title)
                        }
                    }
                }
            }
        }
        viewModelScope.launch {
            FileProcessingService.serviceProgressState.collect { state ->
                if (state.isImporting || state.percentage >= 1f || state.statusMessage.isNotBlank() || state.error != null) {
                    _importProgressState.value = state
                    if (!state.isImporting && state.importedCount > 0 && state.completedChatId != null) {
                        val targetId = state.completedChatId
                        if (targetId == _currentChatId.value) {
                            viewModelScope.launch(Dispatchers.IO) {
                                bufferManager.preloadAndAttachChat(targetId)
                            }
                        }
                    }
                }
            }
        }
        viewModelScope.launch {
            FileProcessingService.completedImportChatId.collect { importedChatId ->
                if (importedChatId != null && importedChatId > 0L) {
                    if (importedChatId == _currentChatId.value) {
                        viewModelScope.launch(Dispatchers.IO) {
                            bufferManager.preloadAndAttachChat(importedChatId)
                        }
                    } else {
                        viewModelScope.launch(Dispatchers.IO) {
                            val title = repository.getChatByIdSync(importedChatId)?.title ?: "Restored Chat"
                            emitRestoredChatSnackbar(importedChatId, title)
                        }
                    }
                    FileProcessingService.consumeCompletedImportChatId()
                }
            }
        }
        viewModelScope.launch {
            FileProcessingService.stagedAttachmentFlow.collect { payload ->
                if (payload != null) {
                    _stagedAttachment.value = payload
                    FileProcessingService.consumeStagedAttachment()
                }
            }
        }
        com.example.util.ContactChatManager.ensureInitialized(application)
    }

    /**
     * Resolves a contact URI picked via the zero-permission Android system Contact Picker
     * (`ActivityResultContracts.PickContact()`) and opens or creates the contact's dedicated
     * Gemini chat session.
     */
    fun onContactPickedFromSystem(
        contactUri: Uri,
        onChatReady: (Long) -> Unit = {}
    ) {
        val info = com.example.util.ContactChatManager.resolvePickedContact(getApplication(), contactUri)
        initiateOrOpenContactChat(
            displayName = info.displayName,
            customWakeWord = com.example.util.ContactChatManager.buildDefaultWakeWordForContact(info.displayName),
            contactUriString = info.contactUriString,
            pinChat = true,
            contactKeyOverride = info.contactKey,
            onChatReady = onChatReady
        )
    }

    /**
     * Initiates or opens a contact-specific Gemini chat session with a custom wake word,
     * conversation history tracking, and optional pinned chat organization.
     */
    fun initiateOrOpenContactChat(
        displayName: String,
        customWakeWord: String? = null,
        contactUriString: String? = null,
        pinChat: Boolean = true,
        contactKeyOverride: String? = null,
        onChatReady: (Long) -> Unit = {}
    ) {
        val cleanName = displayName.trim().ifBlank { "Selected Contact" }
        val resolvedWakeWord = customWakeWord?.trim()?.takeIf { it.isNotBlank() }
            ?: com.example.util.ContactChatManager.buildDefaultWakeWordForContact(cleanName)
        val profileId = contactKeyOverride?.takeIf { it.isNotBlank() }
            ?: "contact_${cleanName.lowercase(java.util.Locale.US).replace(Regex("[^a-z0-9]+"), "_")}"

        val existingProfile = com.example.util.ContactChatManager.savedContacts.value.firstOrNull {
            it.id == profileId || it.displayName.equals(cleanName, ignoreCase = true)
        }
        val activeChats = getAvailableActiveChatsSync()
        val matchedExistingChat = activeChats.firstOrNull { chat ->
            (existingProfile != null && existingProfile.chatId > 0L && chat.id == existingProfile.chatId) ||
                chat.title.equals(cleanName, ignoreCase = true)
        }

        if (matchedExistingChat != null && matchedExistingChat.id > 0L) {
            val shouldBePinned = pinChat || existingProfile?.isPinned == true || matchedExistingChat.isPinned
            if (shouldBePinned && !pinnedChatIds.value.contains(matchedExistingChat.id)) {
                togglePinnedChat(matchedExistingChat.id)
            }
            com.example.util.ContactChatManager.upsertContactProfile(
                context = getApplication(),
                profile = com.example.util.ContactChatProfile(
                    id = existingProfile?.id ?: profileId,
                    displayName = cleanName,
                    contactUriString = contactUriString ?: existingProfile?.contactUriString,
                    chatId = matchedExistingChat.id,
                    customWakeWord = matchedExistingChat.wakeWord.ifBlank { resolvedWakeWord },
                    isPinned = shouldBePinned,
                    lastInteractionEpochMs = System.currentTimeMillis()
                )
            )
            openChat(matchedExistingChat.id)
            savedStateHandle[KEY_SAVED_ACTIVE_CHAT_ID] = matchedExistingChat.id
            _currentScreen.value = com.example.Screen.ChatDetail(matchedExistingChat.id)
            onChatReady(matchedExistingChat.id)
            return
        }

        val newSession = ChatSession(
            title = cleanName,
            wakeWord = resolvedWakeWord,
            systemInstruction = "You are Gemini, assisting in a dedicated conversation thread with $cleanName.",
            themeColorHex = "#0EA5E9",
            iconName = "Person",
            isDefaultWakeChat = activeChats.isEmpty(),
            isPersistent = _defaultPersistenceEnabled.value,
            isPinned = pinChat
        )
        saveChat(newSession) { createdChatId ->
            if (createdChatId > 0L) {
                if (pinChat && !pinnedChatIds.value.contains(createdChatId)) {
                    togglePinnedChat(createdChatId)
                }
                com.example.util.ContactChatManager.upsertContactProfile(
                    context = getApplication(),
                    profile = com.example.util.ContactChatProfile(
                        id = existingProfile?.id ?: profileId,
                        displayName = cleanName,
                        contactUriString = contactUriString ?: existingProfile?.contactUriString,
                        chatId = createdChatId,
                        customWakeWord = resolvedWakeWord,
                        isPinned = pinChat,
                        lastInteractionEpochMs = System.currentTimeMillis()
                    )
                )
                openChat(createdChatId)
                savedStateHandle[KEY_SAVED_ACTIVE_CHAT_ID] = createdChatId
                _currentScreen.value = com.example.Screen.ChatDetail(createdChatId)
                onChatReady(createdChatId)
            }
        }
    }

    fun openContactProfileChat(
        profile: com.example.util.ContactChatProfile,
        onChatReady: (Long) -> Unit = {}
    ) {
        initiateOrOpenContactChat(
            displayName = profile.displayName,
            customWakeWord = profile.customWakeWord,
            contactUriString = profile.contactUriString,
            pinChat = profile.isPinned,
            contactKeyOverride = profile.id,
            onChatReady = onChatReady
        )
    }

    fun togglePinContactChat(profile: com.example.util.ContactChatProfile): Boolean {
        val newPinned = !profile.isPinned
        com.example.util.ContactChatManager.setContactPinned(
            context = getApplication(),
            contactIdOrChatId = profile.id,
            chatId = profile.chatId,
            pinned = newPinned
        )
        if (profile.chatId > 0L) {
            val isChatCurrentlyPinned = pinnedChatIds.value.contains(profile.chatId)
            if (isChatCurrentlyPinned != newPinned) {
                togglePinnedChat(profile.chatId)
            }
        }
        return newPinned
    }

    fun removeContactChatProfile(profile: com.example.util.ContactChatProfile) {
        com.example.util.ContactChatManager.removeContactProfile(getApplication(), profile.id)
    }

    fun selectChat(chatId: Long?) {
        val prevChatId = _currentChatId.value
        val isSwitching = prevChatId != chatId

        // Immediately clear _pendingWakeQuery and unsolicited summary overlays when entering/selecting a chat
        _pendingWakeQuery.value = null
        _wakeConversationSummary.value = null

        if (isSwitching) {
            // Cancel active generation & streaming text immediately so old session state doesn't bleed
            activeGenerationJob?.cancel()
            activeGenerationJob = null
            _isGenerating.value = false
            _streamingText.value = null
            _errorMessage.value = null
            streamingVoicePlayer.stop()

            // Detach and purge in-memory buffers for previous chat
            bufferManager.detachChat()
            if (!speechRecognitionCoordinator.hasPendingWakeHandoffSettle &&
                !speechRecognitionCoordinator.isWakeHandoffLatched &&
                !_isWakeHandoffInProgress.value
            ) {
                _isInChatDictationActive.value = false
                speechRecognitionCoordinator.setInChatDictationMode(false)
            }
            _currentDraftText.value = ""

            // Lifecycle Hook: Force reset and clear ChromeBridgeSocketManager on session switch or close
            ChromeBridgeSocketManager.forceResetAndClear(getApplication(), preserveDiskCache = _preserveCacheAcrossSessions.value)
        }

        _currentChatId.value = chatId

        if (chatId != null && chatId > 0L) {
            val latestMsgTs = allMessages.value
                .asSequence()
                .filter { it.chatId == chatId && !it.isDeleted }
                .maxOfOrNull { it.timestamp } ?: 0L
            com.example.util.AppSettingsManager.markChatRead(
                getApplication(),
                chatId,
                maxOf(System.currentTimeMillis(), latestMsgTs)
            )
            com.example.util.AppSettingsManager.setLastActiveChatId(getApplication(), chatId)
            savedStateHandle[SAVED_STATE_KEY_ACTIVE_CHAT_ID] = chatId
            _currentScreen.value = com.example.Screen.ChatDetail(chatId)
            allChats.value.firstOrNull { it.id == chatId }?.let { cachedActiveChatSession = it }
            // Chat is OPENED: Start open-chat timer. It only persists as long as the chat is open.
            // It ticks continuously while open whether user is active, speaking, or idle (not necessarily active).
            _openChatTimerSeconds.value = 0L
            _isOpenChatTimerRunning.value = true
            _activeTimerChatIds.value = setOf(chatId)
            _liveTrackedSeconds.update { it + (chatId to 0L) }
            startTickerIfNeeded()
            loadAdventureStateForChat(chatId)

            viewModelScope.launch(Dispatchers.IO) {
                if (_cloudBackupChats.value.isNotEmpty()) {
                    val existingLocal = repository.getChatByIdSync(chatId)
                    if (existingLocal == null) {
                        val candidateFromCloud = _cloudBackupChats.value.firstOrNull {
                            it.localChatId == chatId || it.toChatSession().id == chatId
                        }
                        if (candidateFromCloud != null) {
                            repository.upsertRemoteChat(candidateFromCloud.toChatSession().copy(id = chatId, isDeleted = false))
                            val cloudMsgs = _cloudBackupMessages.value.filter { it.localChatId == chatId }
                            for (msgDoc in cloudMsgs) {
                                val chatMsg = msgDoc.toChatMessage().copy(chatId = chatId, isDeleted = false)
                                if (chatMsg.content.isNotBlank()) {
                                    messageRepository.upsertRemoteMessage(chatMsg)
                                }
                            }
                        }
                    }
                }
                bufferManager.preloadAndAttachChat(chatId)
                val targetChat = repository.getChatByIdSync(chatId) ?: allChats.value.firstOrNull { it.id == chatId }
                if (targetChat != null) {
                    cachedActiveChatSession = targetChat
                }
                val msgs = messageRepository.getMessagesForChatSync(chatId).filter { !it.isDeleted }
                stageChatAndUrlPassively(chat = targetChat, messages = msgs)
            }
        } else {
            savedStateHandle[SAVED_STATE_KEY_ACTIVE_CHAT_ID] = null
            appPrefs.edit().remove(KEY_PERSISTED_ACTIVE_CHAT_ID).apply()
            cachedActiveChatSession = null
            // Chat is CLOSED: Reset and cancel open chat timer so it only persists as long as the chat is open
            _isOpenChatTimerRunning.value = false
            _openChatTimerSeconds.value = 0L
            _activeTimerChatIds.value = emptySet()
            if (prevChatId != null) {
                _liveTrackedSeconds.update { it + (prevChatId to 0L) }
                viewModelScope.launch {
                    repository.updateTrackedSeconds(prevChatId, 0L)
                }
            }
        }
    }

    /**
     * Purges active view model session state and reloads the fresh message thread for a chat.
     */
    fun purgeActiveSessionState(chatId: Long) {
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

    fun loadOlderMessages() {
        viewModelScope.launch {
            bufferManager.loadOlderMessagesChunk()
        }
    }

    val userTurnBufferLimit: StateFlow<Int> = com.example.util.AppSettingsManager.userTurnBufferLimit
    val maxBufferTurns: StateFlow<Int> = com.example.util.AppSettingsManager.maxBufferTurnsState
    val pinnedMessageIds: StateFlow<Set<Long>> = com.example.util.AppSettingsManager.pinnedMessageIds

    fun setBufferSizeLimit(limit: Int) {
        bufferManager.setBufferSizeLimit(limit)
    }

    fun setMaxBufferTurns(limit: Int) {
        bufferManager.setMaxBufferTurns(limit)
    }

    fun setUserTurnBufferLimit(limit: Int) {
        bufferManager.setUserTurnBufferLimit(limit)
    }

    fun togglePinnedMessage(messageId: Long): Boolean {
        val pinned = com.example.util.AppSettingsManager.togglePinnedMessage(getApplication(), messageId)
        bufferManager.refreshPinnedStateMetrics()
        return pinned
    }

    /**
     * One-Tap Flush / Empty RAM Buffer control:
     * Clears both the in-memory rolling/active turn buffer AND transient disk cache files back to 0
     * transient turns without deleting saved Room SQLite chats.
     */
    fun flushRamAndTransientDiskBuffer(): Int {
        return bufferManager.flushRamAndTransientDiskBuffer(_currentChatId.value)
    }

    /**
     * Clears the active in-memory hot window (`ChatMemoryBufferManager.clear()`) without deleting Room database records.
     */
    fun clearActiveInMemoryBuffer() {
        bufferManager.clear()
    }

    /**
     * Alias for clearing the active in-memory RAM window (`ChatMemoryBufferManager.clear()`).
     */
    fun clearActiveRamWindow() {
        bufferManager.clear()
    }

    /**
     * Purges staged ephemeral disk cache files and resets system hygiene (`forceResetAndClear()`).
     */
    fun forceResetAndClear(): com.example.util.HygieneResetResult {
        bufferManager.forceResetAndClear()
        return forceResetAndClearSystemHygiene()
    }

    fun purgeDiskCache() {
        _currentChatId.value?.let { id ->
            bufferManager.clearDiskCache(id)
        } ?: run {
            bufferManager.flushRamAndTransientDiskBuffer(null)
        }
    }

    fun clearIncomingDiskCache() {
        _currentChatId.value?.let { id ->
            bufferManager.clearIncomingDiskCache(id)
        }
    }

    fun clearOutgoingDiskCache() {
        _currentChatId.value?.let { id ->
            bufferManager.clearOutgoingDiskCache(id)
        }
    }

    fun openCurrentChatInChrome() {
        val chat = currentChat.value ?: allChats.value.firstOrNull { it.id == _currentChatId.value } ?: return
        val messages = rawCurrentMessages.value
        stageChatAndUrlPassively(chat = chat, messages = messages)
    }

    fun getChromeBridgePayload(): String {
        val chat = currentChat.value ?: return "{}"
        val messages = rawCurrentMessages.value
        return chromeBridge.createBridgePayload(chat, messages)
    }

    fun importFromChrome(payload: String, onComplete: ((Boolean) -> Unit)? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            var success = false
            try {
                val parsed = chromeBridge.parseBridgePayload(payload)
                val chatId = _currentChatId.value
                if (parsed == null || chatId == null || chatId <= 0L) {
                    return@launch
                }
                val existing = rawCurrentMessages.value
                val existingTimestamps = existing.map { it.timestamp }.toSet()
                var baseOffsetTs = System.currentTimeMillis()

                for ((idx, newMsg) in parsed.messages.withIndex()) {
                    val resolvedTs = WakeWordManager.resolvePresentationTimestamp(newMsg.timestamp)
                    if (!existingTimestamps.contains(resolvedTs)) {
                        val candidate = ChatMessage(
                            id = 0L,
                            chatId = chatId,
                            sender = newMsg.sender,
                            content = newMsg.content,
                            timestamp = if (resolvedTs > 0L) resolvedTs else (baseOffsetTs + idx),
                            triggeredByWakeWord = newMsg.triggeredByWakeWord
                        )
                        try {
                            repository.insertMessage(candidate)
                        } catch (sqlEx: android.database.sqlite.SQLiteConstraintException) {
                            runCatching {
                                repository.insertMessage(candidate.copy(id = 0L, timestamp = baseOffsetTs + idx + 1000L))
                            }
                        }
                    }
                }
                success = true
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (sqlEx: android.database.sqlite.SQLiteConstraintException) {
                android.util.Log.e("MainViewModel", "SQLiteConstraintException in importFromChrome", sqlEx)
                showMainThreadToast("Some duplicate messages were skipped during Chrome import.")
            } catch (e: Throwable) {
                android.util.Log.e("MainViewModel", "Failed to import from Chrome", e)
                showMainThreadToast("Chrome import failed: ${e.localizedMessage ?: "Invalid payload"}")
            } finally {
                withContext(Dispatchers.Main) {
                    onComplete?.invoke(success)
                }
            }
        }
    }

    fun toggleAutoSpeak() {
        _isAutoSpeakEnabled.value = !_isAutoSpeakEnabled.value
        if (!_isAutoSpeakEnabled.value) {
            streamingVoicePlayer.stop()
        }
    }

    private val _stagedAttachment = MutableStateFlow<AttachmentPayload?>(null)
    val stagedAttachment: StateFlow<AttachmentPayload?> = _stagedAttachment.asStateFlow()

    // Dedicated attachedImageUri StateFlow for picked or clipboard-pasted images in the chat composer
    private val _attachedImageUri = MutableStateFlow<Uri?>(null)
    val attachedImageUri: StateFlow<Uri?> = _attachedImageUri.asStateFlow()

    // Multimodal attached media URIs (images & videos, max 3)
    private val _attachedMediaUris = MutableStateFlow<List<Uri>>(emptyList())
    val attachedMediaUris: StateFlow<List<Uri>> = _attachedMediaUris.asStateFlow()

    fun addMediaAttachments(uris: List<Uri>, context: android.content.Context = getApplication()) {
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

    fun removeMediaAttachment(uri: Uri) {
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

    fun clearMediaAttachments() {
        _attachedMediaUris.value = emptyList()
        clearAttachedImage()
    }

    fun stageAttachedImageUri(uri: Uri?, context: android.content.Context = getApplication()) {
        if (uri == null) {
            clearAttachedImage()
            return
        }
        _attachedImageUri.value = uri
        stageFile(uri, context)
    }

    fun clearAttachedImage() {
        _attachedImageUri.value = null
        _attachedMediaUris.value = emptyList()
        if (_stagedAttachment.value?.mimeType?.startsWith("image/") == true) {
            _stagedAttachment.value = null
        }
    }

    // Inspects Android's ClipboardManager.primaryClip for an image MIME type (image/png, image/jpeg).
    // If found, grabs the URI, stages it in attachedImageUri, and populates stagedAttachment.
    fun checkAndStageClipboardImage(context: android.content.Context = getApplication()): Boolean {
        return try {
            val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                ?: return false
            val clip = clipboard.primaryClip ?: return false
            if (clip.itemCount <= 0) return false
            val desc = clip.description
            val hasImageMime = (0 until desc.mimeTypeCount).any { idx ->
                val mime = desc.getMimeType(idx).lowercase(java.util.Locale.US)
                mime == "image/png" || mime == "image/jpeg" || mime == "image/jpg" || mime.startsWith("image/")
            }
            for (i in 0 until clip.itemCount) {
                val itemUri = clip.getItemAt(i)?.uri ?: continue
                val resolvedMime = context.contentResolver.getType(itemUri)?.lowercase(java.util.Locale.US).orEmpty()
                if (hasImageMime || resolvedMime == "image/png" || resolvedMime == "image/jpeg" || resolvedMime.startsWith("image/")) {
                    if (_attachedImageUri.value != itemUri) {
                        stageAttachedImageUri(itemUri, context)
                    }
                    return true
                }
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    fun stageFile(uri: Uri, context: android.content.Context) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val contentResolver = context.contentResolver
                var fileName = ""
                contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        if (nameIndex != -1) {
                            val name = cursor.getString(nameIndex)
                            if (!name.isNullOrBlank()) fileName = name
                        }
                    }
                }
                if (fileName.isBlank()) {
                    val lastSeg = uri.lastPathSegment?.substringAfterLast('/')?.trim().orEmpty()
                    fileName = if (lastSeg.contains('.')) lastSeg else "attachment"
                }
                val rawMimeType = contentResolver.getType(uri)
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: byteArrayOf()
                val isPdf = ChatMemoryBufferManager.isPdfAttachment(
                    fileName = fileName,
                    mimeType = rawMimeType,
                    uriString = uri.toString()
                ) || ChatMemoryBufferManager.hasPdfMagicHeader(bytes)
                if (isPdf && bytes.size > ChatMemoryBufferManager.MAX_INLINE_MULTIMODAL_BYTES) {
                    _errorMessage.value = "PDF ($fileName) exceeds Gemini's 20 MB multimodal attachment limit."
                    return@launch
                }
                val mimeType = if (isPdf) {
                    "application/pdf"
                } else {
                    ChatMemoryBufferManager.resolveAttachmentMimeType(
                        rawMimeType = rawMimeType,
                        fileName = fileName,
                        uriString = uri.toString()
                    )
                }
                val sizeBytes = bytes.size.toLong()
                if (isPdf && fileName == "attachment") {
                    fileName = "document.pdf"
                } else if (mimeType.startsWith("image/")) {
                    _attachedImageUri.value = uri
                    if (fileName == "attachment") {
                        fileName = "attached_image.jpg"
                    }
                }
                _stagedAttachment.value = AttachmentPayload(uri, fileName, mimeType, bytes, sizeBytes)
            } catch (e: Exception) {
                android.util.Log.e("MainViewModel", "Failed to stage file: ${e.message}", e)
            }
        }
    }

    fun stageAttachment(payload: AttachmentPayload) {
        _stagedAttachment.value = payload
        if (payload.mimeType.startsWith("image/")) {
            _attachedImageUri.value = payload.uri
        }
    }

    fun clearStagedAttachment() {
        _stagedAttachment.value = null
        _attachedImageUri.value = null
        _attachedMediaUris.value = emptyList()
    }

    fun clearTriggerBanner() {
        _triggerBanner.value = null
    }

    val recordingAudioSource: Int
        get() = wakeWordManager.audioSource

    val isLiveDuplexMode: StateFlow<Boolean> = wakeWordManager.isLiveDuplexMode

    fun setLiveDuplexMode(enabled: Boolean) {
        wakeWordManager.setLiveDuplexMode(enabled)
        if (enabled && !_isHandsFreeActive.value) {
            toggleHandsFreeMode(true)
        }
    }

    fun calculateRecordingBufferSize(): Int {
        val minBuf = android.media.AudioRecord.getMinBufferSize(
            16000,
            android.media.AudioFormat.CHANNEL_IN_MONO,
            android.media.AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferSize = maxOf(minBuf * 2, 4096)
        return bufferSize
    }

    fun setContinuousComposerAutoSend(enabled: Boolean) {
        com.example.voxbridge.voice.VoxNeuralVoiceController.setContinuousAutoSendEnabled(
            enabled = enabled,
            onPausePassiveWakeListener = {
                com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("continuous_composer_dictation")
                wakeWordManager.setIntentionallyPaused(true)
                wakeWordManager.releaseHardwareForExternalRecognizer()
                com.example.util.AppSettingsManager.setAutoSendAfterManualMicDictationEnabled(getApplication(), true)
            },
            onStartComposerMic = {
                if (!_isInChatDictationActive.value) {
                    onUserTappedInChatMicButton()
                }
            },
            onStopComposerMicAndResumeWake = {
                stopSpeechRecognizerInternal()
                _isInChatDictationActive.value = false
                speechRecognitionCoordinator.setInChatDictationMode(false)
                wakeWordManager.setIntentionallyPaused(false)
                if (_isHandsFreeActive.value && !lowPowerModeEnabled.value && !_isSleepMode.value) {
                    rearmHandsFreeListeningIfEligible(reason = "continuous_composer_stopped")
                }
            }
        )
    }

    fun onTextInputFocusChanged(focused: Boolean) {
        if (focused && com.example.voxbridge.voice.VoxNeuralVoiceController.composerState.value.isContinuousAutoSendEnabled) {
            com.example.voxbridge.voice.VoxNeuralVoiceController.onComposerTextFocusChanged(
                focused = true,
                onStopComposerMic = {
                    stopSpeechRecognizerInternal()
                    _isInChatDictationActive.value = false
                    speechRecognitionCoordinator.setInChatDictationMode(false)
                    wakeWordManager.setIntentionallyPaused(false)
                }
            )
        }
        if (!focused && !wakeWordManager.isTextInputFocused.value) {
            speechRecognitionCoordinator.setInputFocusPaused(false)
            return
        }
        if (_isInChatDictationActive.value ||
            speechRecognitionCoordinator.isInChatDictationMode ||
            isUiMicDebouncePending
        ) {
            speechRecognitionCoordinator.setInputFocusPaused(false)
            speechRecognitionCoordinator.setIntentionallyPaused(false)
            com.example.voice.WakeWordVoiceService.setIntentionallyPaused(false)
            com.example.voice.WakeWordVoiceService.clearInputFocusPaused()
            return
        }
        speechRecognitionCoordinator.setInputFocusPaused(focused)
        wakeWordManager.onTextInputFocusChanged(focused)
        if (!focused &&
            _isHandsFreeActive.value &&
            !isUserVoiceTurn.value &&
            !_isInChatDictationActive.value &&
            !speechRecognitionCoordinator.isInChatDictationMode &&
            !isUiMicDebouncePending &&
            !_isGenerating.value &&
            checkRecordAudioPermission()
        ) {
            scheduleSpeechRecognizerRestart(delayMs = 200L)
        }
    }

    /**
     * Returns a snapshot of the currently buffered PCM bytes for the active voice turn.
     */
    fun getBufferedVoiceTurnBytes(): ByteArray {
        synchronized(voicePcmOutputStream) {
            return voicePcmOutputStream.toByteArray()
        }
    }

    /**
     * Resolves an existing chat ID or creates a default Gemini chat session if none exists,
     * ensuring hands-free voice turns always route into a valid active chat session.
     */
    private suspend fun resolveOrEnsureTargetChatId(preferredChatId: Long? = null): Long {
        if (preferredChatId != null && preferredChatId > 0L) {
            val existing = repository.getChatByIdSync(preferredChatId)
            if (existing != null && !existing.isDeleted) return existing.id
        }
        val activeAvailable = allChats.value.filter { !it.isDeleted }.ifEmpty {
            getAvailableActiveChatsSync().filter { !it.isDeleted }
        }
        val currentId = _currentChatId.value
        if (currentId != null && currentId > 0L) {
            val existing = repository.getChatByIdSync(currentId)
            if (existing != null && !existing.isDeleted) return existing.id
        }
        val cachedDefault = activeAvailable.firstOrNull { it.isDefaultWakeChat } ?: activeAvailable.firstOrNull()
        if (cachedDefault != null && cachedDefault.id > 0L) {
            return cachedDefault.id
        }
        val defaultSession = ChatSession(
            title = "Gemini Assistant",
            wakeWord = "Gemini",
            systemInstruction = "You are Gemini, an intelligent and helpful AI assistant.",
            themeColorHex = "#38BDF8",
            iconName = "Sparkles",
            isDefaultWakeChat = true,
            isPersistent = _defaultPersistenceEnabled.value
        )
        return repository.saveChat(defaultSession)
    }

    /**
     * Handles a background wake-word launch intent arriving at [com.example.MainActivity] (`onCreate` / `onNewIntent`).
     * Cancels the heads-up fallback notification, closes transient drawers/overlays, resolves the target chat
     * (seamlessly falling back to contextual/default chat if unlinked or deleted), opens the chat immediately,
     * and either dispatches an inline spoken query or immediately starts live in-chat voice listening.
     */
    fun handleIncomingBackgroundWakeIntent(
        matchedPhrase: String?,
        explicitTargetChatId: Long?,
        initialQuery: String?,
        autoStartListening: Boolean = initialQuery.isNullOrBlank()
    ): ChatSession? {
        com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("wake_word_detected")
        com.example.voice.WakeWordVoiceService.cancelWakeWordReadyCueNotification(getApplication())
        com.example.ui.components.GlobalDrawerController.closeLeftNavDrawer()
        com.example.ui.components.GlobalDrawerController.closeRightQuickActionDrawer()
        _isChatOptionsDrawerOpen.value = false
        _pendingWakeActivationOverlay.value = null
        _showWakeFavoritesPickerDialog.value = false

        val cleanPhrase = matchedPhrase?.trim()?.takeIf { it.isNotBlank() } ?: "Hey Gemini"
        _lastDetectedWakePhrase.value = cleanPhrase

        val availableChats = getAvailableActiveChatsSync().filter { !it.isDeleted }
        if (availableChats.isEmpty()) {
            triggerNoChatsFoundEmptyState(
                matchedPhrase = cleanPhrase,
                initialQuery = initialQuery,
                source = "incoming_wake_intent"
            )
            return null
        }

        val resolvedLoc = com.example.util.AppSettingsManager.resolveCurrentLocationContext(getApplication())
        val routingDecision = com.example.voice.WakeWordRoutingEngine.resolveTargetChatForWakeWord(
            spokenWakePhrase = cleanPhrase,
            chats = availableChats,
            configuredWakeWords = allWakeWords.value,
            favoriteChatIds = favoriteChatIds.value,
            chatCategoryMap = chatCategoryMap.value,
            chatTagsMap = chatTagsMap.value,
            chatPriorityMap = chatPriorityMap.value,
            locationProfile = resolvedLoc.effectiveProfile,
            contextTriggerRules = contextTriggerRules.value,
            categoryWakeWordMap = categoryWakeWordMap.value,
            wakeWordActionMap = wakeWordActionMap.value,
            spokenContextOrTranscript = initialQuery.orEmpty(),
            contextualRoutingEnabled = contextualRoutingEnabled.value,
            promptFavoritesOnGeneralWake = promptFavoritesOnWake.value
        )

        val validTarget = explicitTargetChatId?.takeIf { it > 0L }?.let { id ->
            availableChats.firstOrNull { it.id == id }
        }
            ?: routingDecision?.targetChat
            ?: routingDecision?.fallbackChat
            ?: availableChats.firstOrNull { it.isDefaultWakeChat }
            ?: availableChats.firstOrNull()
            ?: return null

        val strippedQuery = com.example.voice.AudioCommandSanitizer.stripWakeWordTrigger(
            rawText = initialQuery.orEmpty(),
            customWakeWords = listOf(cleanPhrase)
        )
        val sanitizedQuery = sanitizeValidWakeQuery(strippedQuery)
        val matchedAction = routingDecision?.matchedActionType
            ?: com.example.util.WakeWordActionType.OPEN_CHAT

        if (matchedAction == com.example.util.WakeWordActionType.TOGGLE_QUIET_MODE) {
            val quietNow = toggleQuietMode()
            _triggerBanner.value = TriggerBanner(
                chatTitle = if (quietNow) "Quiet Mode ON" else "Quiet Mode OFF",
                matchedWord = cleanPhrase,
                query = null
            )
            return validTarget
        }

        if (matchedAction == com.example.util.WakeWordActionType.OPEN_SEARCH) {
            _triggerBanner.value = TriggerBanner(
                chatTitle = "History Search",
                matchedWord = cleanPhrase,
                query = sanitizedQuery
            )
            _currentScreen.value = com.example.Screen.History
            return validTarget
        }

        var effectiveTarget = validTarget
        if (matchedAction == com.example.util.WakeWordActionType.START_NEW_CHAT) {
            val newTitle = routingDecision?.newChatTitle?.takeIf { it.isNotBlank() } ?: "$cleanPhrase Chat"
            val createdId = kotlinx.coroutines.runBlocking {
                repository.saveChat(
                    ChatSession(
                        title = newTitle,
                        wakeWord = cleanPhrase,
                        systemInstruction = "You are Gemini, an intelligent and helpful AI assistant.",
                        isPersistent = true,
                        createdAt = System.currentTimeMillis(),
                        lastUpdatedAt = System.currentTimeMillis()
                    )
                )
            }
            if (createdId > 0L) {
                effectiveTarget = kotlinx.coroutines.runBlocking {
                    repository.getChatByIdSync(createdId)
                } ?: validTarget.copy(id = createdId, title = newTitle)
                syncChatToCloudIfSignedIn(createdId)
            }
        }

        val effectivePrompt = sanitizedQuery
            ?: routingDecision?.starterPrompt?.trim()?.takeIf { it.isNotBlank() }

        _triggerBanner.value = TriggerBanner(
            chatTitle = effectiveTarget.title,
            matchedWord = cleanPhrase,
            query = effectivePrompt
        )
        _wakeReadyVisualCue.value = WakeReadyCueState(
            wakePhrase = cleanPhrase,
            chatId = effectiveTarget.id,
            chatTitle = effectiveTarget.title,
            followUpQuery = effectivePrompt,
            detectedInBackground = true
        )
        triggerWakeHandoffVisualIndicator(
            matchedPhrase = cleanPhrase,
            targetChatId = effectiveTarget.id,
            targetChatTitle = effectiveTarget.title,
            initialStage = com.example.ui.components.WakeHandoffStage.ROUTING_HANDOFF,
            detectedInBackground = true,
            followUpQuery = effectivePrompt
        )

        openChat(effectiveTarget.id)
        _currentScreen.value = com.example.Screen.ChatDetail(effectiveTarget.id)
        savedStateHandle[KEY_SAVED_ACTIVE_CHAT_ID] = effectiveTarget.id
        _wakeRetriggerEventId.update { it + 1L }

        if (matchedAction == com.example.util.WakeWordActionType.SUMMARIZE_RECENT) {
            viewModelScope.launch(Dispatchers.IO) {
                val msgs = messageRepository.getMessagesForChatSync(effectiveTarget.id)
                _wakeConversationSummary.value = com.example.voice.WakeWordRoutingEngine.buildInstantWakeConversationSummary(
                    chat = effectiveTarget,
                    messages = msgs,
                    matchedWakeWord = cleanPhrase,
                    routingSource = routingDecision?.routingSource ?: com.example.voice.WakeRoutingSource.SPECIFIC_WAKE_WORD,
                    routingReason = routingDecision?.routingReason ?: "Summarize recent conversation"
                )
            }
        }

        if (effectivePrompt != null && !_isGenerating.value) {
            pendingBackgroundWakeDictationPhrase = null
            _pendingWakeQuery.value = null
            releaseMicAndAudioFocusForWakeHandoffAndTts("wake_word_detected", enterProcessing = true)
            updateWakeHandoffVisualStage(
                stage = com.example.ui.components.WakeHandoffStage.DISPATCHING_QUERY,
                targetChatId = effectiveTarget.id,
                targetChatTitle = effectiveTarget.title,
                followUpQuery = effectivePrompt,
                autoHideAfterMs = WAKE_HANDOFF_QUERY_DISPATCH_AUTO_HIDE_MS
            )
            sendMessage(
                chatId = effectiveTarget.id,
                text = effectivePrompt,
                triggeredByWakeWord = true
            )
        } else if (autoStartListening && !_isSleepMode.value) {
            _pendingWakeQuery.value = null
            if (!_hasWindowFocus.value) {
                pendingBackgroundWakeDictationPhrase = cleanPhrase
            }
            startHandsFreeInChatDictationAfterWake(cleanPhrase)
        } else {
            _pendingWakeQuery.value = null
        }

        return effectiveTarget
    }

    @Volatile
    private var isManualDictationOverrideActive: Boolean = false

    /**
     * Hands-free wake-word ("Hey Gemini") or continuous Hands-Free Chat handoff into active in-chat voice recording:
     * 1. Immediately stops and releases any background/foreground `AudioRecord` handles in a single clean pass.
     * 2. Optionally emits haptic vibration feedback and activates the pulsing in-chat mic indicator (`_isInternalDictationActive = true`).
     * 3. Automatically starts in-chat voice recording (`speechRecognitionCoordinator.startDictation(userInitiated = false)`).
     */
    fun startHandsFreeInChatDictationAfterWake(
        matchedWakePhrase: String = "Hey Gemini",
        playHaptic: Boolean = true
    ): Boolean {
        if (!checkRecordAudioPermission()) {
            _isWakeHandoffInProgress.value = false
            return false
        }
        _isChatOptionsDrawerOpen.value = false
        if (isTextToSpeechManagerInitialized &&
            (textToSpeechManager.isSpeaking.value || textToSpeechManager.hasPendingSettlingDelay)
        ) {
            textToSpeechManager.bargeInAndStop()
        }
        if (isStreamingVoicePlayerInitialized && streamingVoicePlayer.isPlaying.value) {
            streamingVoicePlayer.stop()
        }
        uiMicDebounceJob?.cancel()
        uiMicDebounceJob = null

        wakeWordManager.isExternalSpeechRecognizerActive = true
        com.example.voice.WakeWordVoiceService.isForegroundCoordinatorOwningMic = true
        com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(true)
        releaseAllNativeAudioRecordTracksForSpeechRecognizer(reason = "wake_word_detected")
        wakeWordManager.abandonExclusiveAudioFocus()
        wakeWordManager.clearTextInputFocusPauseForVoiceStart()
        com.example.voice.WakeWordVoiceService.setIntentionallyPaused(false)
        com.example.voice.WakeWordVoiceService.clearInputFocusPaused()

        if (playHaptic) {
            com.example.voice.AudioCommandSanitizer.playWakeWordHaptic(getApplication(), matchedWakePhrase)
        }

        idleComposerLatchedChatId = null
        hasPendingManualMicDraftEdit = false
        isManualDictationOverrideActive = false
        _pendingWakeQuery.value = null
        _currentDraftText.value = ""
        _dictationPreviewText.value = ""
        wakeWordManager.clearLastHeardText()
        _isInternalDictationActive.value = true
        wakeWordManager.setUserVoiceTurn(true)
        speechRecognitionCoordinator.setProcessingState(false)
        speechRecognitionCoordinator.setIntentionallyPaused(false)
        speechRecognitionCoordinator.setInputFocusPaused(false)
        speechRecognitionCoordinator.setInChatDictationMode(true)
        val configuredSilenceSec = com.example.util.AppSettingsManager.getDictationSilenceThresholdSec(getApplication())
        wakeWordManager.setStatusMessage(
            if (configuredSilenceSec > 0) {
                "Listening in chat — speak now (${configuredSilenceSec}s silence prompt enabled)..."
            } else {
                "Listening in chat — speak now (auto-sends after 5.5s silence)..."
            }
        )

        val context = getApplication<Application>()
        var started = false
        try {
            if (android.speech.SpeechRecognizer.isRecognitionAvailable(context)) {
                started = runCatching {
                    speechRecognitionCoordinator.startDictation(userInitiated = false)
                }.getOrDefault(false)
                if (started && speechRecognitionCoordinator.isListening.value) {
                    notifyWakeHandoffMicOpened()
                }
            } else {
                started = true
                val configuredDelayMs = com.example.util.AppSettingsManager.getVoiceResponseDelayMs(context)
                viewModelScope.launch {
                    if (configuredDelayMs > 0L) {
                        kotlinx.coroutines.delay(configuredDelayMs)
                    }
                    com.example.util.LatencyTelemetryTracker.recordWakeToAudioStreamStarted(
                        context = context,
                        configuredDelayMs = configuredDelayMs
                    )
                    notifyWakeHandoffMicOpened()
                }
            }
        } finally {
            _isWakeHandoffInProgress.value = false
            if (!started && !speechRecognitionCoordinator.isInChatDictationMode) {
                resumePassiveWakeLoopAfterTurnFinally("wake_handoff_start_failed")
            }
        }
        return true
    }

    /**
     * Deterministic Manual Mic Priority Override:
     * 1. Clears sleep mode, open drawers/overlays, stale window-focus / text-input-focus suppression, and post-TTS settling timers.
     * 2. Synchronously stops and releases `WakeWordVoiceService`, `AudioRecorder`, and `WakeWordManager` `AudioRecord` handles in a single pass.
     * 3. Directly invokes `speechRecognitionCoordinator.startDictation(userInitiated = true)` bypassing rate-limit cooldowns (`listening = true`).
     */
    fun startInternalDictation(): Boolean {
        if (!checkRecordAudioPermission()) {
            pendingInChatDictationAfterPermission = true
            _requiresAudioPermission.value = true
            wakeWordManager.setStatusMessage("Microphone permission required for in-chat voice dictation")
            return false
        }
        _isChatOptionsDrawerOpen.value = false
        com.example.ui.components.GlobalDrawerController.closeLeftNavDrawer()
        com.example.ui.components.GlobalDrawerController.closeRightQuickActionDrawer()
        com.example.voice.WakeWordVoiceService.hasActiveOverlayOrShade = false

        if (_isSleepMode.value) {
            _isSleepMode.value = false
            _sleepModeReason.value = ""
            audioRecorder.setIntentionallyPaused(false)
            speechRecognitionCoordinator.setSleeping(false)
            wakeWordManager.exitSleepMode("Manual microphone tap")
            com.example.voice.WakeWordVoiceService.setSleepMode(false)
        }
        if (!_hasWindowFocus.value || !speechRecognitionCoordinator.isWindowFocused) {
            _hasWindowFocus.value = true
            com.example.voice.WakeWordVoiceService.isWindowFocusedGlobal = true
            speechRecognitionCoordinator.setWindowFocused(true)
            wakeWordManager.setWindowFocused(true)
        }
        wakeWordManager.clearTextInputFocusPauseForVoiceStart()

        if (isTextToSpeechManagerInitialized &&
            (textToSpeechManager.isSpeaking.value || textToSpeechManager.hasPendingSettlingDelay)
        ) {
            textToSpeechManager.bargeInAndStop()
        }
        if (isStreamingVoicePlayerInitialized && streamingVoicePlayer.isPlaying.value) {
            streamingVoicePlayer.stop()
        }
        uiMicDebounceJob?.cancel()
        uiMicDebounceJob = null

        wakeWordManager.isExternalSpeechRecognizerActive = true
        com.example.voice.WakeWordVoiceService.isForegroundCoordinatorOwningMic = true
        com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(true)
        com.example.voice.WakeWordVoiceService.pauseForUiDictation(getApplication())
        audioRecorder.stopAndReleaseHardware()
        wakeWordManager.stopAndReleaseAudioRecordSynchronously()
        wakeWordManager.abandonExclusiveAudioFocus()
        com.example.voice.WakeWordVoiceService.setIntentionallyPaused(false)
        com.example.voice.WakeWordVoiceService.clearInputFocusPaused()

        idleComposerLatchedChatId = null
        hasPendingManualMicDraftEdit = false
        isManualDictationOverrideActive = true
        _pendingWakeQuery.value = null
        _currentDraftText.value = ""
        _dictationPreviewText.value = ""
        wakeWordManager.clearLastHeardText()
        _isInternalDictationActive.value = true
        wakeWordManager.setUserVoiceTurn(true)
        speechRecognitionCoordinator.setProcessingState(false)
        speechRecognitionCoordinator.setIntentionallyPaused(false)
        speechRecognitionCoordinator.setInputFocusPaused(false)
        speechRecognitionCoordinator.setInChatDictationMode(true)

        val handoffEpochMs = System.currentTimeMillis()
        speechRecognitionCoordinator.recordTrace(
            stage = "UI_MIC_DEBOUNCE_START",
            details = "delayMs=$UI_MIC_HARDWARE_CLEAR_DELAY_MS startEpochMs=$handoffEpochMs serviceNullifiedAtEpochMs=${com.example.voice.WakeWordVoiceService.lastAudioRecordNullifiedAtEpochMs} extSrActive=${com.example.voice.WakeWordVoiceService.isExternalSpeechRecognizerActive.value}"
        )

        try {
            val startedOk = speechRecognitionCoordinator.startDictation(userInitiated = true)
            speechRecognitionCoordinator.recordTrace(
                stage = "UI_MIC_DEBOUNCE_END",
                details = "delayMs=$UI_MIC_HARDWARE_CLEAR_DELAY_MS elapsedMs=0ms endEpochMs=${System.currentTimeMillis()} startedOk=$startedOk"
            )
            if (!startedOk && android.speech.SpeechRecognizer.isRecognitionAvailable(getApplication())) {
                isManualDictationOverrideActive = false
                speechRecognitionCoordinator.setManualHoldActive(false, "manual_mic_start_failed")
                _isInternalDictationActive.value = false
                _dictationPreviewText.value = ""
                speechRecognitionCoordinator.setInChatDictationMode(false)
                wakeWordManager.setUserVoiceTurn(false)
                if (_isHandsFreeActive.value) {
                    rearmHandsFreeListeningIfEligible(reason = "manual_mic_start_failed_resume")
                } else {
                    wakeWordManager.isExternalSpeechRecognizerActive = false
                    com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
                    com.example.voice.WakeWordVoiceService.resumeAfterUiDictation(getApplication())
                }
                return false
            }
        } catch (e: Throwable) {
            android.util.Log.e("MainViewModel", "startDictation threw exception on handoff", e)
            isManualDictationOverrideActive = false
            speechRecognitionCoordinator.setManualHoldActive(false, "manual_mic_exception")
            _isInternalDictationActive.value = false
            _dictationPreviewText.value = ""
            speechRecognitionCoordinator.setInChatDictationMode(false)
            wakeWordManager.setUserVoiceTurn(false)
            if (_isHandsFreeActive.value) {
                rearmHandsFreeListeningIfEligible(reason = "manual_mic_exception_resume")
            } else {
                wakeWordManager.isExternalSpeechRecognizerActive = false
                com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
                com.example.voice.WakeWordVoiceService.resumeAfterUiDictation(getApplication())
            }
            return false
        }
        return true
    }

    /**
     * Toggles or preempts in-chat voice dictation:
     * - When Hands-Free continuous Chat listening is running (`!isManualDictationOverrideActive`) and no speech
     *   has been buffered yet, tapping the manual mic button immediately preempts into fresh manual dictation (`listening = true`).
     * - When manual dictation is active (`isManualDictationOverrideActive`) or buffered speech is ready to flush,
     *   tapping the button dispatches or stages any captured speech (honoring "Auto-Send After Manual Mic Dictation")
     *   and automatically resumes Hands-Free if enabled.
     */
    fun toggleInternalDictation(manualDraftText: String = ""): Boolean {
        val isDictatingNow = _isInChatDictationActive.value || speechRecognitionCoordinator.isInChatDictationMode
        if (isDictatingNow) {
            val combinedFromCoordinator = speechRecognitionCoordinator.buildCombinedDictationTranscript(
                _dictationPreviewText.value.trim().ifBlank { null }
            ).trim()
            val capturedSpeech = manualDraftText.trim()
                .ifBlank { combinedFromCoordinator }
                .ifBlank { _dictationPreviewText.value.trim() }
                .ifBlank { _currentDraftText.value.trim() }
                .ifBlank { wakeWordManager.lastHeardText.value.trim() }

            // If Hands-Free continuous Chat listening is idle (or coordinator isn't actively listening yet)
            // and the user taps the manual mic button, preempt immediately into fresh manual dictation!
            if (_isHandsFreeActive.value &&
                !isManualDictationOverrideActive &&
                capturedSpeech.isBlank()
            ) {
                return startInternalDictation()
            }

            val wasManualDictation = isManualDictationOverrideActive
            val autoSendManualMic = com.example.util.AppSettingsManager.isAutoSendAfterManualMicDictationEnabled(getApplication())
            val shouldAutoSend = !wasManualDictation || autoSendManualMic

            uiMicDebounceJob?.cancel()
            uiMicDebounceJob = null
            isManualDictationOverrideActive = false
            speechRecognitionCoordinator.setManualHoldActive(false, "manual_mic_toggled_off")
            _isInChatDictationActive.value = false
            _dictationPreviewText.value = ""
            speechRecognitionCoordinator.setInChatDictationMode(false, forceClearWakeLatch = true)
            wakeWordManager.setUserVoiceTurn(false)
            speechRecognitionCoordinator.stopListening(markIntentionallyPaused = !_isHandsFreeActive.value)
            _currentDraftText.value = ""
            wakeWordManager.clearLastHeardText()
            var dispatchedSend = false
            if (capturedSpeech.isNotBlank()) {
                val activeWakeWords = (
                    allChats.value.mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
                        wakeWordManager.getActiveChats().mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
                        allWakeWords.value.filter { it.isEnabled }.map { it.phrase }
                    ).distinct()
                val (_, scrubbed) = com.example.voice.SpeechRecognitionCoordinator.extractWakeTriggeredTranscript(
                    rawTranscript = capturedSpeech,
                    customWakeWords = activeWakeWords
                )
                val cleanPrompt = sanitizeValidWakeQuery(scrubbed.trim().ifBlank { capturedSpeech })
                if (cleanPrompt != null) {
                    if (shouldAutoSend) {
                        hasPendingManualMicDraftEdit = false
                        _lastDispatchedVoicePrompt.value = cleanPrompt
                        if (!executeInChatVoiceActionCommand(cleanPrompt, _currentChatId.value)) {
                            sendMessage(text = cleanPrompt, triggeredByWakeWord = true)
                            dispatchedSend = true
                        }
                    } else {
                        hasPendingManualMicDraftEdit = true
                        _currentDraftText.value = cleanPrompt
                    }
                }
            }
            if (_isHandsFreeActive.value) {
                if (!dispatchedSend) {
                    rearmHandsFreeListeningIfEligible(reason = "manual_mic_stop_hands_free_resume")
                }
            } else {
                wakeWordManager.isExternalSpeechRecognizerActive = false
                com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
                com.example.voice.WakeWordVoiceService.setIntentionallyPaused(true)
                if (!dispatchedSend) {
                    com.example.voice.WakeWordVoiceService.resumeAfterUiDictation(
                        context = getApplication(),
                        restartLoop = false
                    )
                }
            }
            return false
        }
        return startInternalDictation()
    }

    /**
     * Alias for [toggleInternalDictation] preserving backward compatibility across internal call sites.
     */
    fun toggleInChatDictation(manualDraftText: String = ""): Boolean {
        return toggleInternalDictation(manualDraftText)
    }

    /**
     * Invoked directly from the in-chat UI microphone button on the chat screen.
     * Restores foreground window focus first so Samsung Honeyboard IME or floating toolbar
     * focus transitions on the Samsung Galaxy Note 20 5G never block explicit user mic taps.
     */
    fun onUserTappedInChatMicButton(manualDraftText: String = ""): Boolean {
        _isChatOptionsDrawerOpen.value = false
        if (!_hasWindowFocus.value || !speechRecognitionCoordinator.isWindowFocused) {
            onWindowFocusChanged(true)
        }
        return toggleInternalDictation(manualDraftText)
    }

    /**
     * Invoked when the user taps the floating-window microphone button in [com.example.ui.components.FloatingMovableChatInput].
     * While floating-window mic dictation is active, enables `isManualHoldActive = true` so segment caps
     * are completely disabled and `bypassRateLimit = true` (`safeDelayMs = 0L`) prevents any stall or cutoff.
     */
    fun onFloatingMicTapped(manualDraftText: String = ""): Boolean {
        _isChatOptionsDrawerOpen.value = false
        if (!_hasWindowFocus.value || !speechRecognitionCoordinator.isWindowFocused) {
            onWindowFocusChanged(true)
        }
        val wasDictating = _isInChatDictationActive.value || speechRecognitionCoordinator.isInChatDictationMode
        val preemptingIdleHandsFree = wasDictating &&
            _isHandsFreeActive.value &&
            !isManualDictationOverrideActive &&
            manualDraftText.isBlank() &&
            _dictationPreviewText.value.isBlank() &&
            _currentDraftText.value.isBlank()
        if (!wasDictating || preemptingIdleHandsFree) {
            speechRecognitionCoordinator.setManualHoldActive(true, "floating_window_mic_active")
            val started = toggleInternalDictation(manualDraftText)
            if (!started) {
                speechRecognitionCoordinator.setManualHoldActive(false, "floating_window_mic_failed")
            }
            return started
        } else {
            speechRecognitionCoordinator.setManualHoldActive(false, "floating_window_mic_stopped")
            return toggleInternalDictation(manualDraftText)
        }
    }

    /**
     * Invoked when a press-and-hold gesture begins on an in-chat or floating mic button:
     * Immediately sets `isManualHoldActive = true` (disabling segment cap & rate-limit debounce)
     * and starts dictation if not already manually dictating.
     */
    fun onManualMicHoldStarted(source: String = "manual_mic_hold"): Boolean {
        _isChatOptionsDrawerOpen.value = false
        if (!_hasWindowFocus.value || !speechRecognitionCoordinator.isWindowFocused) {
            onWindowFocusChanged(true)
        }
        speechRecognitionCoordinator.setManualHoldActive(true, source)
        if (!_isInChatDictationActive.value || !isManualDictationOverrideActive) {
            val started = startInternalDictation()
            if (!started) {
                speechRecognitionCoordinator.setManualHoldActive(false, "${source}_failed")
            }
            return started
        }
        return true
    }

    /**
     * Invoked when a press-and-hold gesture is released on an in-chat or floating mic button:
     * Clears `isManualHoldActive = false` and flushes/stops the active manual dictation turn.
     */
    fun onManualMicHoldReleased(source: String = "manual_mic_hold", manualDraftText: String = "") {
        speechRecognitionCoordinator.setManualHoldActive(false, "${source}_released")
        if (_isInChatDictationActive.value || speechRecognitionCoordinator.isInChatDictationMode) {
            toggleInternalDictation(manualDraftText)
        }
    }

    /**
     * Starts isolated voice-to-text transcription across mobile screens (Home search bar, note inputs, etc.).
     * Preempts Hands-Free immediately if active and automatically resumes Hands-Free when transcription finishes.
     */
    fun startVoiceToTextInput(onResult: (String) -> Unit): Boolean {
        if (!checkRecordAudioPermission()) {
            pendingVoiceToTextCallback = onResult
            _requiresAudioPermission.value = true
            wakeWordManager.setStatusMessage("Microphone permission required for voice-to-text")
            return false
        }
        if (!_hasWindowFocus.value || !speechRecognitionCoordinator.isWindowFocused) {
            onWindowFocusChanged(true)
        }
        onVoiceToTextResultCallback = onResult
        _voiceToTextLiveTranscript.value = ""
        _isVoiceToTextInputActive.value = true
        val started = startInternalDictation()
        if (!started) {
            _isVoiceToTextInputActive.value = false
            onVoiceToTextResultCallback = null
        }
        return started
    }

    /**
     * Stops the active voice-to-text transcription, commits any captured speech to the target callback,
     * and automatically resumes Hands-Free listening if Hands-Free mode is enabled.
     */
    fun stopVoiceToTextInput(flushResult: Boolean = true) {
        if (_isVoiceToTextInputActive.value) {
            _isVoiceToTextInputActive.value = false
            isManualDictationOverrideActive = false
            _isInChatDictationActive.value = false
            speechRecognitionCoordinator.setInChatDictationMode(false)
            val captured = _voiceToTextLiveTranscript.value.trim()
            val cb = onVoiceToTextResultCallback
            onVoiceToTextResultCallback = null
            _voiceToTextLiveTranscript.value = ""
            if (flushResult && captured.isNotBlank()) {
                cb?.invoke(captured)
            }
            speechRecognitionCoordinator.stopListening(markIntentionallyPaused = !_isHandsFreeActive.value)
            wakeWordManager.setUserVoiceTurn(false)
            rearmHandsFreeListeningIfEligible(reason = "voice_to_text_stopped_hands_free_resume")
        }
    }

    /**
     * Toggles voice-to-text transcription on/off, preempting and auto-resuming Hands-Free cleanly.
     */
    fun toggleVoiceToTextInput(onResult: (String) -> Unit): Boolean {
        return if (_isVoiceToTextInputActive.value) {
            stopVoiceToTextInput(flushResult = true)
            false
        } else {
            startVoiceToTextInput(onResult)
        }
    }

    /**
     * Starts or preempts an in-chat dictation turn via the in-process [speechRecognitionCoordinator].
     */
    fun startVoiceRecording() {
        startInternalDictation()
    }

    /**
     * Cancels the active voice recording / in-chat dictation turn, releases the chat-turn AudioRecord,
     * discards buffered PCM audio, and restarts Hands-Free listening if enabled.
     */
    fun cancelVoiceRecording() {
        uiMicDebounceJob?.cancel()
        uiMicDebounceJob = null
        isManualDictationOverrideActive = false
        _isInChatDictationActive.value = false
        _dictationPreviewText.value = ""
        speechRecognitionCoordinator.setInChatDictationMode(false)
        speechRecognitionCoordinator.stopListening(markIntentionallyPaused = !_isHandsFreeActive.value)
        wakeWordManager.setUserVoiceTurn(false)
        wakeWordManager.completeChatTurnAndReleaseMic()
        _currentDraftText.value = ""
        wakeWordManager.clearLastHeardText()
        synchronized(voicePcmOutputStream) {
            voicePcmOutputStream.reset()
        }
        if (_isHandsFreeActive.value && !_isSleepMode.value && !lowPowerModeEnabled.value) {
            rearmHandsFreeListeningIfEligible(reason = "cancel_voice_recording_hands_free_resume")
        } else {
            wakeWordManager.isExternalSpeechRecognizerActive = false
            com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
            com.example.voice.WakeWordVoiceService.resumeAfterUiDictation(
                context = getApplication(),
                restartLoop = false
            )
        }
    }

    /**
     * Manually finishes the active voice recording turn (or active SpeechRecognizer session),
     * grabs whatever partial/final transcription exists in the buffer, and immediately dispatches it to Gemini.
     * Aborts the turn with a brief notice if the captured buffer is empty or silent and no text was entered.
     */
    fun finishVoiceRecordingAndSend(manualPromptText: String = "") {
        uiMicDebounceJob?.cancel()
        uiMicDebounceJob = null
        _isInChatDictationActive.value = false
        speechRecognitionCoordinator.setInChatDictationMode(false)
        stopSpeechRecognizerInternal()
        wakeWordManager.setUserVoiceTurn(false)
        wakeWordManager.completeChatTurnAndReleaseMic()
        com.example.voice.WakeWordVoiceService.resumeAfterUiDictation(
            context = getApplication(),
            restartLoop = _isHandsFreeActive.value && !_isSleepMode.value && !lowPowerModeEnabled.value
        )
        val rawBytes: ByteArray
        synchronized(voicePcmOutputStream) {
            rawBytes = voicePcmOutputStream.toByteArray()
            voicePcmOutputStream.reset()
        }
        val hasValidAudio = WakeWordManager.shouldTransmitAudioPacket(rawBytes.size, rawBytes)
        val activeWakeWords = (allChats.value + wakeWordManager.getActiveChats())
            .mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } }
            .distinct()
        val bufferedDraft = _currentDraftText.value.trim()
        val bufferedHeard = wakeWordManager.lastHeardText.value.trim()
        val rawCandidateText = manualPromptText.trim()
            .ifBlank { bufferedDraft }
            .ifBlank { bufferedHeard }
        val sanitizedPrompt = com.example.voice.AudioCommandSanitizer.stripWakeWordTrigger(
            rawText = rawCandidateText,
            customWakeWords = activeWakeWords
        )
        _currentDraftText.value = ""
        wakeWordManager.clearLastHeardText()

        if (!hasValidAudio && sanitizedPrompt.isEmpty()) {
            val notice = "No speech detected — voice turn cancelled"
            wakeWordManager.setStatusMessage(notice)
            _errorMessage.value = notice
            if (_isHandsFreeActive.value) {
                wakeWordManager.restartWakeListeningAfterTurn()
            }
            return
        }

        if (sanitizedPrompt.isNotBlank()) {
            _lastDispatchedVoicePrompt.value = sanitizedPrompt
        }

        val packetTimestamp = WakeWordManager.resolvePresentationTimestamp(System.currentTimeMillis())
        _lastAudioPacketTimestampMs.value = packetTimestamp

        viewModelScope.launch {
            val targetChatId = resolveOrEnsureTargetChatId(_currentChatId.value)
            if (_currentChatId.value != targetChatId) {
                selectChat(targetChatId)
            }
            val targetChat = repository.getChatByIdSync(targetChatId)
                ?: allChats.value.firstOrNull { it.id == targetChatId }
            val chatWakeWords = (listOfNotNull(targetChat?.wakeWord?.takeIf { it.isNotBlank() }) + activeWakeWords).distinct()
            val cleanedPrompt = com.example.voice.AudioCommandSanitizer.stripWakeWordTrigger(
                rawText = sanitizedPrompt,
                customWakeWords = chatWakeWords
            )

            var resolvedText = cleanedPrompt
            if (resolvedText.isBlank() && hasValidAudio) {
                val transcribedRaw = try {
                    geminiService.transcribeAudioSnippet(rawBytes, "audio/pcm").trim()
                } catch (_: Exception) {
                    ""
                }
                resolvedText = com.example.voice.AudioCommandSanitizer.stripWakeWordTrigger(
                    rawText = transcribedRaw,
                    customWakeWords = chatWakeWords
                )
            }
            if (resolvedText.isBlank()) {
                handleBlockedEmptySttVoiceTurn("finish_voice_recording_empty_stt")
                return@launch
            }
            webLinkHistoryManager.recordVoiceCommand(
                commandType = VoiceCommandType.VOICE_TURN,
                triggerPhrase = targetChat?.wakeWord?.ifBlank { "Voice Turn" } ?: "Voice Turn",
                recognizedTranscript = resolvedText,
                chatTitle = targetChat?.title
            )

            val allowOrionAudioInput = hasValidAudio &&
                _voiceEngineMode.value == com.example.voice.VoiceEngineMode.GEMINI_ORION &&
                _isAutoSpeakEnabled.value
            sendMessage(
                chatId = targetChatId,
                text = resolvedText,
                audioBytes = if (allowOrionAudioInput) rawBytes else null,
                triggeredByWakeWord = true
            )
        }
    }

    /**
     * Surfaces a non-blocking local STT retry status when a voice turn stalls or produces an empty
     * transcript, blocking raw audio bytes from reaching text-only Gemini generateContent endpoints
     * and cleanly resuming passive wake-word listening.
     */
    private fun handleBlockedEmptySttVoiceTurn(reason: String) {
        val retryStatus = com.example.ai.GeminiApiService.STT_EMPTY_RETRY_STATUS
        _pendingWakeQuery.value = null
        _currentDraftText.value = ""
        _isGenerating.value = false
        _streamingText.value = null
        wakeWordManager.clearLastHeardText()
        wakeWordManager.setStatusMessage(retryStatus)
        speechRecognitionCoordinator.setProcessingState(false)
        speechRecognitionCoordinator.recordTrace(
            stage = "STT_EMPTY_RAW_AUDIO_BLOCKED",
            details = "reason=$reason rawAudioForwarded=false status=\"$retryStatus\""
        )
        resumePassiveWakeLoopAfterTurnFinally("stt_empty_retry_$reason")
    }

    /**
     * Dispatches the captured PCM audio buffer from WakeWordManager to Gemini for the active chat turn.
     * Aborts the turn with a brief notice if bytesRead <= 0 or if the buffer is silent/empty.
     */
    fun sendAudioTurn(chatId: Long? = _currentChatId.value) {
        wakeWordManager.setUserVoiceTurn(false)
        releaseMicAndAudioFocusForWakeHandoffAndTts("send_audio_turn", enterProcessing = true)
        val capturedBytes: ByteArray
        synchronized(voicePcmOutputStream) {
            capturedBytes = voicePcmOutputStream.toByteArray()
            voicePcmOutputStream.reset()
        }
        val hasValidAudio = WakeWordManager.shouldTransmitAudioPacket(capturedBytes.size, capturedBytes)
        val activeWakeWords = allChats.value.mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } }
        val draftText = com.example.voice.AudioCommandSanitizer.stripWakeWordTrigger(
            rawText = _currentDraftText.value,
            customWakeWords = activeWakeWords
        )
        _currentDraftText.value = ""
        wakeWordManager.clearLastHeardText()

        if (!hasValidAudio && draftText.isEmpty()) {
            val notice = "No speech detected — voice turn cancelled"
            wakeWordManager.setStatusMessage(notice)
            speechRecognitionCoordinator.setProcessingState(false)
            if (_isHandsFreeActive.value) {
                wakeWordManager.restartWakeListeningAfterTurn()
            }
            return
        }

        val packetTimestamp = WakeWordManager.resolvePresentationTimestamp(System.currentTimeMillis())
        _lastAudioPacketTimestampMs.value = packetTimestamp

        viewModelScope.launch {
            val targetChatId = resolveOrEnsureTargetChatId(chatId ?: _currentChatId.value)
            if (_currentChatId.value != targetChatId) {
                selectChat(targetChatId)
            }
            val targetChat = repository.getChatByIdSync(targetChatId)
                ?: allChats.value.firstOrNull { it.id == targetChatId }
            val chatWakeWords = listOfNotNull(targetChat?.wakeWord?.takeIf { it.isNotBlank() }) + activeWakeWords
            var resolvedDraft = com.example.voice.AudioCommandSanitizer.stripWakeWordTrigger(
                rawText = draftText,
                customWakeWords = chatWakeWords
            )

            if (resolvedDraft.isBlank() && hasValidAudio) {
                val transcribedRaw = try {
                    geminiService.transcribeAudioSnippet(capturedBytes, "audio/pcm").trim()
                } catch (_: Exception) {
                    ""
                }
                resolvedDraft = com.example.voice.AudioCommandSanitizer.stripWakeWordTrigger(
                    rawText = transcribedRaw,
                    customWakeWords = chatWakeWords
                )
            }
            if (resolvedDraft.isBlank()) {
                handleBlockedEmptySttVoiceTurn("send_audio_turn_empty_stt")
                return@launch
            }
            webLinkHistoryManager.recordVoiceCommand(
                commandType = VoiceCommandType.VOICE_TURN,
                triggerPhrase = targetChat?.wakeWord ?: "Voice Turn",
                recognizedTranscript = resolvedDraft,
                chatTitle = targetChat?.title
            )
            val allowOrionAudioInput = hasValidAudio &&
                _voiceEngineMode.value == com.example.voice.VoiceEngineMode.GEMINI_ORION &&
                _isAutoSpeakEnabled.value
            sendMessage(
                chatId = targetChatId,
                text = resolvedDraft,
                audioBytes = if (allowOrionAudioInput) capturedBytes else null,
                triggeredByWakeWord = true
            )
        }
    }

    /**
     * Transcribes the currently captured voice buffer into text using the transcription model.
     */
    fun transcribeVoiceInput(onResult: (String) -> Unit) {
        val capturedBytes: ByteArray
        synchronized(voicePcmOutputStream) {
            capturedBytes = voicePcmOutputStream.toByteArray()
        }
        if (!WakeWordManager.shouldTransmitAudioPacket(capturedBytes.size, capturedBytes)) {
            wakeWordManager.setStatusMessage("No speech detected — voice turn cancelled")
            onResult("")
            return
        }
        _lastAudioPacketTimestampMs.value = WakeWordManager.resolvePresentationTimestamp(System.currentTimeMillis())
        viewModelScope.launch {
            val transcription = geminiService.transcribeAudioSnippet(capturedBytes, "audio/pcm")
            if (transcription.isNotBlank()) {
                _currentDraftText.value = transcription
                webLinkHistoryManager.recordVoiceCommand(
                    commandType = VoiceCommandType.DICTATE,
                    triggerPhrase = _dictateTrigger.value,
                    recognizedTranscript = transcription,
                    chatTitle = currentChat.value?.title
                )
            }
            onResult(transcription)
        }
    }

    /**
     * Convenience overload that dispatches recognized speech or text directly to the active/default chat session.
     */
    fun sendMessage(
        text: String,
        triggeredByWakeWord: Boolean = true
    ) {
        val targetChatId = _currentChatId.value
            ?: allChats.value.firstOrNull { it.isDefaultWakeChat }?.id
            ?: allChats.value.firstOrNull()?.id
            ?: wakeWordManager.getActiveChats().firstOrNull { it.isDefaultWakeChat }?.id
            ?: wakeWordManager.getActiveChats().firstOrNull()?.id
            ?: 0L
        sendMessage(
            chatId = targetChatId,
            text = text,
            audioBytes = null,
            triggeredByWakeWord = triggeredByWakeWord
        )
    }

    fun sendMessage(
        chatId: Long,
        text: String,
        audioBytes: ByteArray? = null,
        triggeredByWakeWord: Boolean = false
    ) {
        // Explicitly stop SpeechRecognizer and grab any buffered partial/final transcription if text is blank
        stopSpeechRecognizerInternal()
        val activeWakeWords = (
            allChats.value.mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
                wakeWordManager.getActiveChats().mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
                allWakeWords.value.filter { it.isEnabled }.map { it.phrase }
            ).distinct()
        val effectiveRawText = text.trim()
            .ifBlank { _currentDraftText.value.trim() }
            .ifBlank { wakeWordManager.lastHeardText.value.trim() }
        val (detectedWakePrefix, strippedWakeText) =
            com.example.voice.SpeechRecognitionCoordinator.extractWakeTriggeredTranscript(
                rawTranscript = effectiveRawText,
                customWakeWords = activeWakeWords
            )
        val effectiveTriggeredByWakeWord = triggeredByWakeWord || detectedWakePrefix
        val trimmed = if (effectiveTriggeredByWakeWord || text.isBlank()) {
            strippedWakeText
        } else {
            effectiveRawText
        }
        val currentAttachedUri = _attachedImageUri.value
        val currentStagedMediaUri = _stagedMediaUri.value
        val attachment = _stagedAttachment.value ?: if (currentStagedMediaUri != null || currentAttachedUri != null) {
            try {
                val targetUri = currentStagedMediaUri ?: currentAttachedUri!!
                val cr = getApplication<Application>().contentResolver
                val inferredLeaf = targetUri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.contains('.') }
                val fallbackName = inferredLeaf ?: if (currentStagedMediaUri != null) "staged_media" else "attached_image.jpg"
                val mime = ChatMemoryBufferManager.resolveAttachmentMimeType(
                    rawMimeType = cr.getType(targetUri),
                    fileName = fallbackName,
                    uriString = targetUri.toString()
                )
                val bytes = cr.openInputStream(targetUri)?.use { it.readBytes() } ?: byteArrayOf()
                AttachmentPayload(
                    uri = targetUri,
                    fileName = fallbackName,
                    mimeType = mime,
                    bytes = bytes,
                    sizeBytes = bytes.size.toLong()
                )
            } catch (_: Exception) {
                null
            }
        } else null
        val validAudioBytes = audioBytes?.takeIf {
            WakeWordManager.shouldTransmitAudioPacket(it.size, it)
        }
        val hasAudio = validAudioBytes != null
        if (trimmed.isBlank() && attachment == null && currentAttachedUri == null && !hasAudio) {
            _pendingWakeQuery.value = null
            _currentDraftText.value = ""
            _isWakeHandoffInProgress.value = false
            clearStaleProcessingIfIdle("send_message_blank_abort")
            return
        }
        // Discard any voice-triggered payload shorter than 2 characters when no attachment or audio is present
        if (effectiveTriggeredByWakeWord && trimmed.length < 2 && attachment == null && currentAttachedUri == null && !hasAudio) {
            _pendingWakeQuery.value = null
            _currentDraftText.value = ""
            _isWakeHandoffInProgress.value = false
            clearStaleProcessingIfIdle("send_message_short_wake_abort")
            return
        }
        val immediateChatId = chatId.takeIf { it > 0L } ?: _currentChatId.value ?: 0L
        val checkNowMs = System.currentTimeMillis()
        if (effectiveTriggeredByWakeWord &&
            trimmed.isNotBlank() &&
            trimmed.equals(lastSentWakeMessagePrompt, ignoreCase = true) &&
            immediateChatId == lastSentWakeMessageChatId &&
            (checkNowMs - lastSentWakeMessageAtMs) < 2000L
        ) {
            _pendingWakeQuery.value = null
            _currentDraftText.value = ""
            _isWakeHandoffInProgress.value = false
            clearStaleProcessingIfIdle("send_message_duplicate_wake_abort")
            return
        }
        if (_isGenerating.value) {
            _isWakeHandoffInProgress.value = false
            return
        }
        if (trimmed.isNotBlank()) {
            _lastDispatchedVoicePrompt.value = trimmed
            if (effectiveTriggeredByWakeWord) {
                lastSentWakeMessagePrompt = trimmed
                lastSentWakeMessageChatId = immediateChatId
                lastSentWakeMessageAtMs = checkNowMs
                _pendingWakeQuery.value = null
            }
            detectContextualReminderInMessage(immediateChatId, trimmed)
        }
        hasPendingManualMicDraftEdit = false
        _currentDraftText.value = ""
        wakeWordManager.clearLastHeardText()

        val outgoingTimestamp = WakeWordManager.resolvePresentationTimestamp(System.currentTimeMillis())
        if (hasAudio) {
            _lastAudioPacketTimestampMs.value = outgoingTimestamp
        }

        // Release continuous microphone hardware and exclusive audio focus BEFORE Gemini & TTS response
        // so the continuous mic and the TTS engine never fight for the same exclusive audio focus channel.
        releaseMicAndAudioFocusForWakeHandoffAndTts("send_message_before_gemini_and_tts", enterProcessing = true)

        clearStagedAttachment()
        clearStagedMedia()
        _attachedImageUri.value = null

        // Immediately append optimistic user message into hotMessages so the user bubble renders on-screen instantly
        if (immediateChatId > 0L && trimmed.isNotEmpty() && !ChatMessage.isLegacyAudioPlaceholder(trimmed)) {
            val optimisticMsg = ChatMessage(
                chatId = immediateChatId,
                sender = "user",
                content = trimmed,
                timestamp = outgoingTimestamp,
                triggeredByWakeWord = effectiveTriggeredByWakeWord,
                attachmentUri = attachment?.uri?.toString(),
                attachmentName = attachment?.fileName,
                attachmentMimeType = attachment?.mimeType,
                attachmentSizeBytes = attachment?.sizeBytes
            ).sanitizeForPersistence()
            if (optimisticMsg.hasPersistableContent) {
                bufferManager.appendMessage(optimisticMsg)
            }
        }

        activeGenerationJob?.cancel()
        activeGenerationJob = viewModelScope.launch {
            var resolvedChatId = chatId.takeIf { it > 0L } ?: _currentChatId.value ?: 0L
            val fullResponse = StringBuilder()
            var hadStreamTimeoutOrWatchdogError = false
            try {
                _errorMessage.value = null
                _isGenerating.value = true
                _streamingText.value = ""

                resolvedChatId = resolveOrEnsureTargetChatId(chatId)
                if (_currentChatId.value == null || _currentChatId.value != resolvedChatId) {
                    _currentChatId.value = resolvedChatId
                    bufferManager.preloadAndAttachChat(resolvedChatId)
                }
                val now = WakeWordManager.resolvePresentationTimestamp(outgoingTimestamp)

                val resolvedUserText = when {
                    trimmed.isNotEmpty() && !ChatMessage.isLegacyAudioPlaceholder(trimmed) -> trimmed
                    validAudioBytes != null -> {
                        val transcribedRaw = try {
                            geminiService.transcribeAudioSnippet(validAudioBytes, "audio/pcm", getApplication()).trim()
                        } catch (_: Exception) {
                            ""
                        }
                        com.example.voice.SpeechRecognitionCoordinator.extractWakeTriggeredTranscript(
                            rawTranscript = transcribedRaw,
                            customWakeWords = activeWakeWords
                        ).second.takeUnless { ChatMessage.isLegacyAudioPlaceholder(it) }
                            ?.ifBlank { trimmed.takeUnless { t -> ChatMessage.isLegacyAudioPlaceholder(t) }.orEmpty() }
                            .orEmpty()
                    }
                    else -> ""
                }

                val isAudioOnlyStagedAttachment = attachment?.mimeType?.lowercase()?.startsWith("audio/") == true
                if (resolvedUserText.isBlank() && (attachment == null || isAudioOnlyStagedAttachment)) {
                    handleBlockedEmptySttVoiceTurn("send_message_empty_stt")
                    return@launch
                }

                val effectiveAttachmentBytes: ByteArray? = if (attachment != null && !isAudioOnlyStagedAttachment) {
                    val stagedBytes = attachment.bytes
                    if (stagedBytes != null && stagedBytes.isNotEmpty()) {
                        stagedBytes
                    } else {
                        withContext(Dispatchers.IO) {
                            runCatching {
                                getApplication<Application>().contentResolver
                                    .openInputStream(attachment.uri)
                                    ?.use { it.readBytes() }
                            }.getOrNull()
                        }
                    }
                } else {
                    attachment?.bytes
                }

                val isPdfAttachment = attachment != null && (
                    ChatMemoryBufferManager.isPdfAttachment(
                        fileName = attachment.fileName,
                        mimeType = attachment.mimeType,
                        uriString = attachment.uri.toString()
                    ) || ChatMemoryBufferManager.hasPdfMagicHeader(effectiveAttachmentBytes)
                )

                if (isPdfAttachment &&
                    effectiveAttachmentBytes != null &&
                    effectiveAttachmentBytes.size > ChatMemoryBufferManager.MAX_INLINE_MULTIMODAL_BYTES
                ) {
                    _errorMessage.value = "PDF (${attachment?.fileName ?: "document.pdf"}) exceeds Gemini's 20 MB multimodal attachment limit."
                    return@launch
                }

                val effectiveAttachmentMimeType = when {
                    isPdfAttachment -> "application/pdf"
                    else -> attachment?.mimeType
                }
                val effectiveAttachmentSizeBytes = attachment?.sizeBytes?.takeIf { it > 0L }
                    ?: effectiveAttachmentBytes?.size?.toLong()

                val persistedUserContent = if (isPdfAttachment) {
                    val pdfBadge = ChatMemoryBufferManager.formatAttachedPdfBadge(
                        fileName = attachment?.fileName,
                        sizeBytes = effectiveAttachmentSizeBytes
                    )
                    when {
                        resolvedUserText.isBlank() -> pdfBadge
                        resolvedUserText.trimStart().startsWith("[Attached PDF:", ignoreCase = true) -> resolvedUserText
                        else -> "$pdfBadge\n$resolvedUserText"
                    }
                } else {
                    resolvedUserText
                }

                if (resolvedUserText.isNotBlank()) {
                    _lastDispatchedVoicePrompt.value = resolvedUserText
                }

                val encryptSession = com.example.voxbridge.crypto.VoxCryptoVaultManager.isSessionEncrypted(resolvedChatId)
                val storedUserContent = if (encryptSession) {
                    com.example.voxbridge.crypto.VoxCryptoVaultManager.encryptForSession(
                        context = getApplication(),
                        chatId = resolvedChatId,
                        plaintext = persistedUserContent
                    )
                } else {
                    persistedUserContent
                }

                val userMsg = ChatMessage(
                    chatId = resolvedChatId,
                    sender = "user",
                    content = storedUserContent,
                    timestamp = now,
                    triggeredByWakeWord = effectiveTriggeredByWakeWord,
                    attachmentUri = attachment?.uri?.toString(),
                    attachmentName = attachment?.fileName,
                    attachmentMimeType = effectiveAttachmentMimeType,
                    attachmentSizeBytes = effectiveAttachmentSizeBytes
                ).sanitizeForPersistence()

                if (!userMsg.hasPersistableContent) {
                    // Never insert empty or legacy audio-placeholder-only messages into Room or memory buffer
                    if (hasAudio || effectiveTriggeredByWakeWord) {
                        handleBlockedEmptySttVoiceTurn("send_message_non_persistable_stt")
                    }
                    return@launch
                }

                // Immediately append optimistic userMsg into ChatMemoryBufferManager.hotMessages before Room insertion
                bufferManager.appendMessage(userMsg)

                // 1. Insert user message into Room safely via MessageDao (@Insert(onConflict = IGNORE))
                //    which also atomically increments ChatSession.totalVoiceCommands when triggeredByWakeWord = true.
                val userMsgId = messageRepository.insertMessage(userMsg)
                if (userMsgId <= 0) {
                    // Duplicate [chatId, timestamp, sender] turn ignored or parent chat missing; abort duplicate AI generation
                    return@launch
                }
                val savedUserMsg = userMsg.copy(id = userMsgId)
                com.example.util.AppSettingsManager.applyCategoryToMessage(
                    context = getApplication(),
                    messageId = userMsgId,
                    chatId = resolvedChatId
                )
                bufferManager.appendMessage(savedUserMsg)
                localSyncServer.publishOutgoingTurnToSse(savedUserMsg)
                pushTurnToNexusBridge(savedUserMsg)
                if (validAudioBytes != null && validAudioBytes.isNotEmpty()) {
                    viewModelScope.launch(Dispatchers.IO) {
                        runCatching {
                            val app = getApplication<Application>()
                            val audioFile = java.io.File(app.cacheDir, "voice_turn_${userMsgId}_${now}.pcm")
                            audioFile.writeBytes(validAudioBytes)
                            val voiceContentUri = androidx.core.content.FileProvider.getUriForFile(
                                app,
                                "${app.packageName}.fileprovider",
                                audioFile
                            )
                            nexusBridgeClient.sendWakeSync(
                                messageId = "audio_${resolvedChatId}_${userMsgId}",
                                role = "user",
                                content = savedUserMsg.sanitizedTextContent.ifBlank { "[Voice Audio Turn]" },
                                timestampMs = savedUserMsg.timestamp,
                                firestorePath = resolveFirestorePathForMessage(savedUserMsg),
                                fileId = audioFile.name,
                                audioUri = voiceContentUri
                            )
                        }
                    }
                }
                syncMessageToCloudIfSignedIn(savedUserMsg)
                syncChatToCloudIfSignedIn(resolvedChatId)

                // 2. Fetch current chat details for system instruction and full chronological message history
                val chat = repository.getChatByIdSync(resolvedChatId)
                val baseSystemPrompt = chat?.systemInstruction ?: "You are Gemini, an intelligent and helpful AI assistant."
                val currentAdvState = _adventureState.value
                val systemPrompt = if (currentAdvState.isAdventureModeEnabled) {
                    com.example.game.AdventureEngine.buildGameMasterSystemPrompt(
                        baseSystemInstruction = baseSystemPrompt,
                        state = currentAdvState
                    )
                } else {
                    baseSystemPrompt
                }
                val fullDbHistory = withContext(Dispatchers.IO) {
                    messageRepository.getMessagesForChatSync(resolvedChatId)
                        .filter { it.id != userMsgId && !it.isDeleted }
                }
                stageChatAndUrlPassively(chat = chat, messages = fullDbHistory + savedUserMsg)

                // 3. Build sanitized outbound turns from the active 100-turn buffer (drops blanks,
                //    coalesces consecutive same-role turns, and injects bounded 24,000-char instruction
                //    prompt for document-only uploads: .txt, .md, .csv, .json, .log).
                val requestAudio = _voiceEngineMode.value == com.example.voice.VoiceEngineMode.GEMINI_ORION && _isAutoSpeakEnabled.value
                // Never forward raw PCM/WAV audio bytes to text-only Gemini generateContent endpoints
                // or when the speech transcript is blank.
                val outboundAudioBytes = if (requestAudio && persistedUserContent.isNotBlank()) {
                    validAudioBytes
                } else {
                    null
                }
                val activeOutboundHistory = bufferManager.getOutboundContextWindow(
                    chatId = resolvedChatId,
                    fallbackMessages = fullDbHistory,
                    excludeMessageId = userMsgId
                ).map { historyMsg ->
                    if (com.example.voxbridge.crypto.VoxCryptoVaultManager.isEncryptedEnvelope(historyMsg.content)) {
                        val plain = com.example.voxbridge.crypto.VoxCryptoVaultManager.decryptForSession(
                            context = getApplication(),
                            chatId = historyMsg.chatId,
                            content = historyMsg.content
                        )
                        if (plain != null) historyMsg.copy(content = plain) else historyMsg
                    } else {
                        historyMsg
                    }
                }
                val initialSanitizedRequest = ChatMemoryBufferManager.prepareSanitizedGeminiRequest(
                    history = activeOutboundHistory,
                    rawUserPrompt = persistedUserContent,
                    attachmentFileName = attachment?.fileName,
                    attachmentMimeType = effectiveAttachmentMimeType,
                    attachmentBytes = effectiveAttachmentBytes,
                    attachmentUriString = attachment?.uri?.toString(),
                    hasAudioInput = outboundAudioBytes != null
                )

                runCatching { streamingVoicePlayer.stop() }
                runCatching { textToSpeechManager.stop() }
                var hadNetworkOrGenerationFailure = false
                var chunksReceived = 0

                suspend fun executeSingleStreamPass(requestSpec: com.example.cache.SanitizedGeminiRequest) {
                    chunksReceived = 0
                    com.example.util.LatencyTelemetryTracker.onGeminiStreamStarted(
                        modelName = _activeGeminiModelName.value
                    )
                    kotlinx.coroutines.withTimeout(com.example.voice.SpeechRecognitionCoordinator.STREAMING_TOTAL_TIMEOUT_MS) {
                        kotlinx.coroutines.coroutineScope {
                            val streamScope = this
                            var inactivityWatchdogJob: kotlinx.coroutines.Job? = null
                            val ttftWatchdogJob = streamScope.launch {
                                kotlinx.coroutines.delay(com.example.voice.SpeechRecognitionCoordinator.PROCESSING_WATCHDOG_TIMEOUT_MS)
                                if (chunksReceived == 0) {
                                    hadStreamTimeoutOrWatchdogError = true
                                    streamScope.coroutineContext[kotlinx.coroutines.Job]?.cancel(
                                        kotlinx.coroutines.CancellationException(
                                            "Timed out after 15 seconds waiting for the first response token from Gemini."
                                        )
                                    )
                                }
                            }

                            fun onChunkArrived() {
                                chunksReceived += 1
                                com.example.util.LatencyTelemetryTracker.onGeminiStreamChunkReceived()
                                if (chunksReceived == 1) {
                                    ttftWatchdogJob.cancel()
                                    speechRecognitionCoordinator.cancelProcessingWatchdog("first_gemini_chunk_received")
                                }
                                inactivityWatchdogJob?.cancel()
                                inactivityWatchdogJob = streamScope.launch {
                                    kotlinx.coroutines.delay(com.example.voice.SpeechRecognitionCoordinator.STREAMING_INACTIVITY_TIMEOUT_MS)
                                    hadStreamTimeoutOrWatchdogError = true
                                    streamScope.coroutineContext[kotlinx.coroutines.Job]?.cancel(
                                        kotlinx.coroutines.CancellationException(
                                            "Streaming timed out after 10 seconds of inactivity between chunks."
                                        )
                                    )
                                }
                            }

                            try {
                                com.example.voxbridge.ai.HybridGeminiRouter.wrapStreamWithFailover(
                                    context = getApplication(),
                                    userPrompt = requestSpec.userPrompt
                                ) {
                                    geminiService.streamChatResponse(
                                        context = getApplication(),
                                        systemInstruction = systemPrompt,
                                        history = requestSpec.history,
                                        userPrompt = requestSpec.userPrompt,
                                        userAudioBytes = outboundAudioBytes,
                                        attachmentBytes = requestSpec.attachmentBytes,
                                        attachmentMimeType = requestSpec.attachmentMimeType,
                                        requestAudio = requestAudio,
                                        onAudioChunk = { pcm ->
                                            onChunkArrived()
                                            if (_voiceEngineMode.value == com.example.voice.VoiceEngineMode.GEMINI_ORION && _isAutoSpeakEnabled.value) {
                                                streamingVoicePlayer.feedPcmChunk(pcm, System.currentTimeMillis())
                                            }
                                        }
                                    )
                                }.collect { chunk ->
                                    if (chunk.isNotEmpty()) {
                                        onChunkArrived()
                                    }
                                    fullResponse.append(chunk)
                                    _streamingText.value = fullResponse.toString()
                                }
                            } finally {
                                ttftWatchdogJob.cancel()
                                inactivityWatchdogJob?.cancel()
                                com.example.util.LatencyTelemetryTracker.onGeminiStreamCompleted()
                            }
                        }
                    }
                }

                try {
                    executeSingleStreamPass(initialSanitizedRequest)

                    // Self-heal empty candidate: auto-trim active buffer down to the 50-turn Low Watermark
                    // floor (preserving pinned turns & active prompt) and retry once before failing.
                    if (fullResponse.toString().trim().isEmpty()) {
                        android.util.Log.w(
                            "MainViewModel",
                            "Empty Gemini candidate detected; draining turn buffer to 50-turn Low Watermark and retrying once."
                        )
                        bufferManager.drainToLowWatermark(
                            chatId = resolvedChatId,
                            protectedMessageIds = setOf(userMsgId)
                        )
                        val trimmedHistory = bufferManager.getOutboundContextWindow(
                            chatId = resolvedChatId,
                            fallbackMessages = emptyList(),
                            excludeMessageId = userMsgId
                        ).map { historyMsg ->
                            if (com.example.voxbridge.crypto.VoxCryptoVaultManager.isEncryptedEnvelope(historyMsg.content)) {
                                val plain = com.example.voxbridge.crypto.VoxCryptoVaultManager.decryptForSession(
                                    context = getApplication(),
                                    chatId = historyMsg.chatId,
                                    content = historyMsg.content
                                )
                                if (plain != null) historyMsg.copy(content = plain) else historyMsg
                            } else {
                                historyMsg
                            }
                        }
                        val retryRequest = ChatMemoryBufferManager.prepareSanitizedGeminiRequest(
                            history = trimmedHistory,
                            rawUserPrompt = persistedUserContent,
                            attachmentFileName = attachment?.fileName,
                            attachmentMimeType = effectiveAttachmentMimeType,
                            attachmentBytes = effectiveAttachmentBytes,
                            attachmentUriString = attachment?.uri?.toString(),
                            hasAudioInput = outboundAudioBytes != null
                        )
                        fullResponse.clear()
                        _streamingText.value = ""
                        executeSingleStreamPass(retryRequest)
                    }

                    val finalAnswer = fullResponse.toString().trim()
                    if (finalAnswer.isNotEmpty() && _currentChatId.value == resolvedChatId) {
                        val parsedAdventure = com.example.game.AdventureEngine.parseInlineMarkers(finalAnswer)
                        if (parsedAdventure.events.isNotEmpty()) {
                            applyInlineAdventureEvents(parsedAdventure.events)
                        }
                        val storedAiContent = if (encryptSession) {
                            com.example.voxbridge.crypto.VoxCryptoVaultManager.encryptForSession(
                                context = getApplication(),
                                chatId = resolvedChatId,
                                plaintext = finalAnswer
                            )
                        } else {
                            finalAnswer
                        }
                        val aiMsg = ChatMessage(
                            chatId = resolvedChatId,
                            sender = "gemini",
                            content = storedAiContent,
                            timestamp = WakeWordManager.resolvePresentationTimestamp(System.currentTimeMillis())
                        )
                        val aiMsgId = repository.insertMessage(aiMsg)
                        if (aiMsgId > 0) {
                            val savedAiMsg = aiMsg.copy(id = aiMsgId)
                            com.example.util.AppSettingsManager.applyCategoryToMessage(
                                context = getApplication(),
                                messageId = aiMsgId,
                                chatId = resolvedChatId
                            )
                            bufferManager.appendMessage(savedAiMsg)
                            localSyncServer.publishOutgoingTurnToSse(savedAiMsg)
                            pushTurnToNexusBridge(savedAiMsg)
                            val updatedConversation = fullDbHistory + savedUserMsg + savedAiMsg
                            stageChatAndUrlPassively(chat = chat, messages = updatedConversation)
                            syncMessageToCloudIfSignedIn(savedAiMsg)
                            maybeGenerateAutoSummaryForChat(resolvedChatId, updatedConversation)
                        }
                        if (_isAutoSpeakEnabled.value &&
                            _voiceEngineMode.value != com.example.voice.VoiceEngineMode.MUTED &&
                            !(isStreamingVoicePlayerInitialized && streamingVoicePlayer.isPlaying.value)
                        ) {
                            com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("tts_speaking")
                            releaseMicAndAudioFocusForWakeHandoffAndTts("tts_speaking", enterProcessing = false)
                            textToSpeechManager.speak(finalAnswer)
                        }
                        ReplyNotificationHelper.notifyModelReplyIfBackgroundedOrScreenOff(
                            context = getApplication(),
                            notifySettingEnabled = _notifyActiveChatReplies.value,
                            isAppInForeground = isAppInForeground,
                            chatId = resolvedChatId,
                            chatTitle = chat?.title ?: "Gemini Chat",
                            replyText = finalAnswer
                        )
                    } else if (finalAnswer.isEmpty()) {
                        // Even if retry produced an empty stream, reset buffer hygiene cleanly without
                        // persisting a permanent "⚠️ Error: Gemini returned an empty response." chat bubble.
                        android.util.Log.w(
                            "MainViewModel",
                            "Gemini stream remained empty after 50-turn Low Watermark retry; completing turn cleanly."
                        )
                    }
                } catch (inner: Throwable) {
                    hadNetworkOrGenerationFailure = true
                    if (isStreamingVoicePlayerInitialized) {
                        runCatching { streamingVoicePlayer.stop() }
                    }
                    if (isTextToSpeechManagerInitialized) {
                        runCatching { textToSpeechManager.stop() }
                    }
                    throw inner
                }
            } catch (e: Throwable) {
                val accumulatedText = fullResponse.toString().trim()
                if (e is kotlinx.coroutines.CancellationException &&
                    e !is kotlinx.coroutines.TimeoutCancellationException &&
                    !hadStreamTimeoutOrWatchdogError &&
                    accumulatedText.isBlank()
                ) {
                    throw e
                }
                withContext(kotlinx.coroutines.NonCancellable) {
                    val targetErrorChatId = resolvedChatId.takeIf { it > 0L } ?: _currentChatId.value ?: 0L
                    if (accumulatedText.isNotBlank()) {
                        // Do NOT overwrite partial streamed text with "⚠️ Error: ..."
                        val preservedText = if (accumulatedText.endsWith("[Completed/Interrupted]")) {
                            accumulatedText
                        } else {
                            "$accumulatedText\n\n[Completed/Interrupted]"
                        }
                        if (targetErrorChatId > 0L) {
                            val storedPartial = if (com.example.voxbridge.crypto.VoxCryptoVaultManager.isSessionEncrypted(targetErrorChatId)) {
                                com.example.voxbridge.crypto.VoxCryptoVaultManager.encryptForSession(
                                    context = getApplication(),
                                    chatId = targetErrorChatId,
                                    plaintext = preservedText
                                )
                            } else {
                                preservedText
                            }
                            val partialMsg = ChatMessage(
                                chatId = targetErrorChatId,
                                sender = "gemini",
                                content = storedPartial,
                                timestamp = WakeWordManager.resolvePresentationTimestamp(System.currentTimeMillis())
                            )
                            val insertedId = runCatching { repository.insertMessage(partialMsg) }.getOrDefault(0L)
                            val persistedPartialMsg = if (insertedId > 0L) partialMsg.copy(id = insertedId) else partialMsg
                            bufferManager.appendMessage(persistedPartialMsg)
                            localSyncServer.publishOutgoingTurnToSse(persistedPartialMsg)
                            pushTurnToNexusBridge(persistedPartialMsg)
                            syncMessageToCloudIfSignedIn(persistedPartialMsg)
                        }
                    } else {
                        val errorDescription = e.localizedMessage ?: e.message ?: "Failed to generate response."
                        val formattedChatError = "⚠️ Error: $errorDescription"
                        _errorMessage.value = errorDescription
                        if (targetErrorChatId > 0L) {
                            val errorMsg = ChatMessage(
                                chatId = targetErrorChatId,
                                sender = "gemini",
                                content = formattedChatError,
                                timestamp = WakeWordManager.resolvePresentationTimestamp(System.currentTimeMillis())
                            )
                            val insertedErrorId = runCatching { repository.insertMessage(errorMsg) }.getOrDefault(0L)
                            val persistedErrorMsg = if (insertedErrorId > 0L) errorMsg.copy(id = insertedErrorId) else errorMsg
                            bufferManager.appendMessage(persistedErrorMsg)
                        }
                    }
                }
            } finally {
                _isGenerating.value = false
                _streamingText.value = null
                val orionPlaying = isStreamingVoicePlayerInitialized && streamingVoicePlayer.isPlaying.value
                val ttsActive = isTextToSpeechManagerInitialized &&
                    (textToSpeechManager.isSpeaking.value || textToSpeechManager.hasPendingSettlingDelay)
                if (orionPlaying || ttsActive) {
                    speechRecognitionCoordinator.cancelProcessingWatchdog("awaiting_tts_or_orion_playback_completion")
                } else {
                    completeVoiceTurnAndRearmIfIdle("post_turn_hands_free_wake_rearm")
                }
            }
        }
    }

    fun setDefaultPersistenceEnabled(enabled: Boolean) {
        _defaultPersistenceEnabled.value = enabled
        appPrefs.edit().putBoolean("default_persistence", enabled).apply()
    }

    fun setPreserveCacheAcrossSessions(enabled: Boolean) {
        _preserveCacheAcrossSessions.value = enabled
        appPrefs.edit().putBoolean("preserve_cache_across_sessions", enabled).apply()
    }

    fun setHeartbeatPingOnlyMode(enabled: Boolean) {
        _heartbeatPingOnlyMode.value = enabled
        appPrefs.edit().putBoolean("heartbeat_ping_only_mode", enabled).apply()
    }

    fun setDictateTrigger(trigger: String) {
        val trimmed = trigger.trim().ifBlank { com.example.voice.AudioCommandSanitizer.DEFAULT_DICTATE_TRIGGER }
        _dictateTrigger.value = trimmed
        appPrefs.edit().putString("dictate_trigger", trimmed).apply()
        wakeWordManager.dictateTrigger = trimmed
        viewModelScope.launch(Dispatchers.IO) {
            wakeWordRepository.upsertSystemTrigger(
                role = WakeWord.ROLE_DICTATE,
                phrase = trimmed,
                sensitivity = _wakeWordSensitivity.value
            )
        }
    }

    fun setSendTrigger(trigger: String) {
        val trimmed = trigger.trim().ifBlank { com.example.voice.AudioCommandSanitizer.DEFAULT_SEND_TRIGGER }
        _sendTrigger.value = trimmed
        appPrefs.edit().putString("send_trigger", trimmed).apply()
        wakeWordManager.sendTrigger = trimmed
        viewModelScope.launch(Dispatchers.IO) {
            wakeWordRepository.upsertSystemTrigger(
                role = WakeWord.ROLE_SEND,
                phrase = trimmed,
                sensitivity = _wakeWordSensitivity.value
            )
        }
    }

    fun setHeartbeatTrigger(trigger: String) {
        val trimmed = trigger.trim().ifBlank { com.example.voice.AudioCommandSanitizer.DEFAULT_HEARTBEAT_TRIGGER }
        _heartbeatTrigger.value = trimmed
        appPrefs.edit().putString("heartbeat_trigger", trimmed).apply()
        wakeWordManager.heartbeatTrigger = trimmed
        viewModelScope.launch(Dispatchers.IO) {
            wakeWordRepository.upsertSystemTrigger(
                role = WakeWord.ROLE_HEARTBEAT,
                phrase = trimmed,
                sensitivity = _wakeWordSensitivity.value
            )
        }
    }

    fun resetTriggersToDefaults() {
        setDictateTrigger(com.example.voice.AudioCommandSanitizer.DEFAULT_DICTATE_TRIGGER)
        setSendTrigger(com.example.voice.AudioCommandSanitizer.DEFAULT_SEND_TRIGGER)
        setHeartbeatTrigger(com.example.voice.AudioCommandSanitizer.DEFAULT_HEARTBEAT_TRIGGER)
        viewModelScope.launch(Dispatchers.IO) {
            wakeWordRepository.resetSystemTriggersToDefaults(_wakeWordSensitivity.value)
        }
    }

    fun addWakeWord(
        phrase: String,
        triggerType: TriggerType = TriggerType.CHAT,
        metadata: String? = null,
        chatId: Long? = _currentChatId.value
    ) {
        val trimmed = phrase.trim()
        if (trimmed.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            if (triggerType == TriggerType.CHAT && chatId != null && chatId > 0L) {
                val chat = repository.getChatByIdSync(chatId)
                    ?: allChats.value.firstOrNull { it.id == chatId }
                val title = chat?.title ?: (metadata ?: "Gemini Chat")
                val id = wakeWordRepository.addCustomChatWakeWord(
                    chatId = chatId,
                    chatTitle = title,
                    phrase = trimmed,
                    sensitivity = _wakeWordSensitivity.value,
                    metadata = metadata ?: title
                )
                syncWakeWordToCloudIfSignedIn(id)
            } else {
                val id = wakeWordRepository.addWakeWord(
                    phrase = trimmed,
                    triggerType = triggerType,
                    metadata = metadata,
                    chatId = chatId,
                    sensitivity = _wakeWordSensitivity.value
                )
                syncWakeWordToCloudIfSignedIn(id)
            }
        }
    }

    fun removeWakeWord(wakeWord: WakeWord) {
        viewModelScope.launch(Dispatchers.IO) {
            wakeWordRepository.removeWakeWord(wakeWord)
            _currentUserUid.value?.let { uid ->
                runCatching { firebaseSyncRepository?.deleteWakeWord(uid, wakeWord.id) }
            }
        }
    }

    fun removeWakeWordById(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            wakeWordRepository.removeWakeWordById(id)
            _currentUserUid.value?.let { uid ->
                runCatching { firebaseSyncRepository?.deleteWakeWord(uid, id) }
            }
        }
    }

    fun removeWakeWordByPhrase(phrase: String) {
        viewModelScope.launch(Dispatchers.IO) {
            wakeWordRepository.removeWakeWordByPhrase(phrase)
        }
    }

    fun addCustomWakeWord(
        chatId: Long,
        phrase: String,
        sensitivity: Float = _wakeWordSensitivity.value,
        actionType: com.example.util.WakeWordActionType = com.example.util.WakeWordActionType.OPEN_CHAT,
        newChatTitle: String? = null,
        starterPrompt: String? = null
    ) {
        val trimmed = phrase.trim()
        if (trimmed.isBlank()) return
        val clampedSensitivity = sensitivity.coerceIn(0.50f, 0.98f)
        com.example.util.AppSettingsManager.setWakeWordAction(getApplication(), trimmed, actionType)
        com.example.util.AppSettingsManager.setWakeWordStarterPrompt(
            context = getApplication(),
            phrase = trimmed,
            starterPrompt = starterPrompt,
            newChatTitle = newChatTitle
        )
        val encodedMeta = if (
            actionType != com.example.util.WakeWordActionType.OPEN_CHAT ||
            !newChatTitle.isNullOrBlank() ||
            !starterPrompt.isNullOrBlank()
        ) {
            com.example.util.AppSettingsManager.encodeWakeWordActionMetadata(
                actionType = actionType,
                newChatTitle = newChatTitle,
                starterPrompt = starterPrompt
            )
        } else {
            null
        }
        viewModelScope.launch(Dispatchers.IO) {
            val chat = repository.getChatByIdSync(chatId)
                ?: allChats.value.firstOrNull { it.id == chatId }
            val title = chat?.title ?: "Gemini Chat"
            val id = wakeWordRepository.addCustomChatWakeWord(
                chatId = chatId,
                chatTitle = title,
                phrase = trimmed,
                sensitivity = clampedSensitivity,
                metadata = encodedMeta ?: title
            )
            syncWakeWordToCloudIfSignedIn(id)
        }
    }

    fun addCustomWakeWordWithNewChat(
        phrase: String,
        newChatTitle: String,
        sensitivity: Float = _wakeWordSensitivity.value,
        onCreated: ((Long) -> Unit)? = null
    ) {
        val trimmedPhrase = phrase.trim()
        if (trimmedPhrase.isBlank()) return
        val resolvedTitle = newChatTitle.trim().ifBlank { "$trimmedPhrase Chat" }
        val clampedSensitivity = sensitivity.coerceIn(0.50f, 0.98f)
        viewModelScope.launch(Dispatchers.IO) {
            val (createdChatId, wakeWordId) = wakeWordRepository.createChatAndBindWakeWord(
                chatTitle = resolvedTitle,
                phrase = trimmedPhrase,
                sensitivity = clampedSensitivity
            )
            if (createdChatId > 0L) {
                syncChatToCloudIfSignedIn(createdChatId)
            }
            if (wakeWordId > 0L) {
                syncWakeWordToCloudIfSignedIn(wakeWordId)
            }
            if (createdChatId > 0L && onCreated != null) {
                withContext(Dispatchers.Main) {
                    onCreated.invoke(createdChatId)
                }
            }
        }
    }

    fun setIndividualWakeWordSensitivity(id: Long, sensitivity: Float) {
        val clamped = sensitivity.coerceIn(0.50f, 0.98f)
        viewModelScope.launch(Dispatchers.IO) {
            wakeWordRepository.updateWakeWordSensitivity(id, clamped)
            wakeWordManager.updateWakeWordItemSensitivity(id, clamped)
            syncWakeWordToCloudIfSignedIn(id)
        }
    }

    fun setIndividualWakeWordSensitivityPercent(id: Long, sensitivityPercent: Int) {
        val clampedInt = sensitivityPercent.coerceIn(0, 100)
        val floatVal = WakeWord.fromSensitivityInt(clampedInt)
        viewModelScope.launch(Dispatchers.IO) {
            wakeWordRepository.updateWakeWordSensitivity(id, clampedInt)
            wakeWordManager.updateWakeWordItemSensitivity(id, floatVal)
            syncWakeWordToCloudIfSignedIn(id)
        }
    }

    fun setIndividualWakeWordSensitivityLevel(id: Long, level: com.example.voice.WakeSensitivityLevel) {
        setIndividualWakeWordSensitivity(id, level.sensitivityValue)
    }

    fun reassignWakeWordToChat(wakeWordId: Long, targetChatId: Long) {
        if (targetChatId <= 0L) return
        viewModelScope.launch(Dispatchers.IO) {
            val targetChat = repository.getChatByIdSync(targetChatId)
                ?: allChats.value.firstOrNull { it.id == targetChatId }
            val resolvedTitle = targetChat?.title ?: "Gemini Chat"
            wakeWordRepository.updateWakeWordTargetChatId(wakeWordId, targetChatId, resolvedTitle)
            wakeWordManager.updateWakeWordChatAssociation(wakeWordId, targetChatId, resolvedTitle)
            syncWakeWordToCloudIfSignedIn(wakeWordId)
            syncChatToCloudIfSignedIn(targetChatId)
        }
    }

    fun reassignWakeWordToNewChat(
        wakeWordId: Long,
        newChatTitle: String,
        onCreated: ((Long) -> Unit)? = null
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val newChatId = wakeWordRepository.reassignWakeWordToNewChat(wakeWordId, newChatTitle)
            if (newChatId > 0L) {
                wakeWordManager.retrieveWakeWordConfigurations()
                syncChatToCloudIfSignedIn(newChatId)
                syncWakeWordToCloudIfSignedIn(wakeWordId)
                if (onCreated != null) {
                    withContext(Dispatchers.Main) {
                        onCreated.invoke(newChatId)
                    }
                }
            }
        }
    }

    fun updateConfiguredWakeWordPhrase(id: Long, newPhrase: String) {
        val trimmed = newPhrase.trim()
        if (trimmed.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            wakeWordRepository.updateWakeWordPhrase(id, trimmed)
            syncWakeWordToCloudIfSignedIn(id)
        }
    }

    fun toggleConfiguredWakeWord(id: Long, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            wakeWordRepository.setWakeWordEnabled(id, enabled)
            syncWakeWordToCloudIfSignedIn(id)
        }
    }

    fun deleteConfiguredWakeWord(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            wakeWordRepository.removeWakeWordById(id)
            _currentUserUid.value?.let { uid ->
                runCatching { firebaseSyncRepository?.deleteWakeWord(uid, id) }
            }
        }
    }

    var handsFreeToggleClockMs: () -> Long = { System.currentTimeMillis() }
    private var lastHandsFreeToggleAtMs: Long = 0L

    internal fun resetHandsFreeToggleDebounceForTest() {
        lastHandsFreeToggleAtMs = 0L
    }

    /**
     * Unified microphone & hands-free voice toggle shared by the Front Dashboard mic button,
     * the Settings screen test/listener toggle button, and hands-free controls.
     * Synchronizes persistent [isHandsFreeActive] state and active speech recognition together.
     *
     * Strictly uses [_isHandsFreeActive] as the single source of truth so transient
     * `isListening == false` states never force or invert `handsFreeMode` to OFF, and enforces
     * a minimum 400ms debounce between user toggles.
     */
    fun toggleHandsFreeVoice(enabled: Boolean? = null) {
        if (enabled != null && enabled == _isHandsFreeActive.value && !_isSleepMode.value) {
            return
        }
        val now = handsFreeToggleClockMs()
        if (lastHandsFreeToggleAtMs > 0L && (now - lastHandsFreeToggleAtMs) < 400L) {
            return
        }
        lastHandsFreeToggleAtMs = now

        val next = enabled ?: !_isHandsFreeActive.value

        com.example.voice.AudioCommandSanitizer.playRadarToggleHaptic(
            context = getApplication(),
            isActivating = next,
            reason = if (next) "Hands-Free Radar Toggled ON" else "Hands-Free Radar Toggled OFF"
        )

        if (next && _isSleepMode.value) {
            _isSleepMode.value = false
            _sleepModeReason.value = ""
            audioRecorder.setIntentionallyPaused(false)
            speechRecognitionCoordinator.setSleeping(false)
            wakeWordManager.exitSleepMode("Hands-free voice enabled")
            com.example.voice.WakeWordVoiceService.setSleepMode(false)
            com.example.voice.WakeWordVoiceService.setIntentionallyPaused(false)
        }

        if (next && !hasAllForegroundVoicePermissions()) {
            pendingWakeStartAfterPermission = true
            requestMissingVoicePermissions()
            wakeWordManager.setStatusMessage("Microphone & notification permissions required for hands-free wake-word listening")
        }

        _isHandsFreeActive.value = next
        appPrefs.edit().putBoolean("hands_free_active", next).apply()

        if (next && _currentChatId.value == null) {
            val existingChats = getAvailableActiveChatsSync()
            if (existingChats.isNotEmpty()) {
                val defaultId = existingChats.firstOrNull { it.isDefaultWakeChat }?.id ?: existingChats.first().id
                selectChat(defaultId)
            }
        }

        wakeWordManager.setHandsFreeMode(next)

        if (next) {
            if (lowPowerModeEnabled.value) {
                wakeWordManager.setStatusMessage("Low Power Mode active — background wake-word listener disabled (UI mic button ready)")
            } else {
                audioRecorder.setIntentionallyPaused(false)
                speechRecognitionCoordinator.setIntentionallyPaused(false)
                com.example.voice.WakeWordVoiceService.resumeAfterInternalDictationInMemory()
                com.example.voice.WakeWordVoiceService.setIntentionallyPaused(false)
                if (!_isSleepMode.value && hasAllForegroundVoicePermissions()) {
                    com.example.voice.WakeWordVoiceService.startServiceSafely(
                        context = getApplication(),
                        action = com.example.voice.WakeWordVoiceService.ACTION_START_VOICE_SERVICE
                    )
                }
                if (checkRecordAudioPermission()) {
                    startContinuousWakeWordListening(userInitiated = true)
                }
            }
        } else {
            _isInChatDictationActive.value = false
            speechRecognitionCoordinator.setInChatDictationMode(false)
            com.example.voice.WakeWordVoiceService.setIntentionallyPaused(true)
            stopContinuousWakeWordListening(markIntentionallyPaused = true)
            wakeWordManager.setStatusMessage("Hands-free voice standby")
        }
    }

    fun toggleHandsFreeMode(enabled: Boolean? = null) {
        toggleHandsFreeVoice(enabled)
    }

    fun setHandsFreeModeEnabled(enabled: Boolean) {
        _hasRecordAudioPermission.value = checkRecordAudioPermission()
        if (enabled) {
            _requiresAudioPermission.value = !_hasRecordAudioPermission.value
        }
        if (enabled != _isHandsFreeActive.value) {
            lastHandsFreeToggleAtMs = 0L
        }
        toggleHandsFreeVoice(enabled)
    }

    fun updateCurrentDraftText(text: String) {
        _currentDraftText.value = text
    }

    fun triggerManualHeartbeatPing() {
        _lastHeartbeatPingTime.value = System.currentTimeMillis()
        com.example.coupler.ChromeBridgeSocketManager.recordHeartbeatPing()
        com.example.heartbeat.HeartbeatAlarmReceiver.scheduleHeartbeatPing(getApplication(), 0L)
        com.example.voice.AudioCommandSanitizer.playHeartbeatConfirmation(getApplication())
    }

    private var windowFocusDebounceJob: Job? = null

    fun onWindowFocusChanged(hasFocus: Boolean) {
        _hasWindowFocus.value = hasFocus
        com.example.voice.WakeWordVoiceService.isWindowFocusedGlobal = hasFocus
        windowFocusDebounceJob?.cancel()
        windowFocusDebounceJob = null

        if (!hasFocus) {
            if (!shouldMaintainContinuousChatDictation()) {
                _isInChatDictationActive.value = false
            }
            speechRecognitionCoordinator.setWindowFocused(false)
            wakeWordManager.setWindowFocused(false)
            return
        }

        // Preserve ChatDetail navigation state across window re-focus via in-memory SavedStateHandle["activeChatId"] only
        val persistedChatId = savedStateHandle.get<Long>(SAVED_STATE_KEY_ACTIVE_CHAT_ID)?.takeIf { it > 0L }
            ?: _currentChatId.value?.takeIf { it > 0L }
        if (persistedChatId != null && _currentScreen.value is com.example.Screen.Home) {
            openChat(persistedChatId)
        }

        com.example.voice.WakeWordVoiceService.cancelWakeWordReadyCueNotification(getApplication())
        speechRecognitionCoordinator.setWindowFocused(true)
        wakeWordManager.setWindowFocused(true)

        val deferredWakePhrase = pendingBackgroundWakeDictationPhrase
        if (deferredWakePhrase != null) {
            pendingBackgroundWakeDictationPhrase = null
            if (!_isSleepMode.value && _currentScreen.value is com.example.Screen.Chat) {
                startHandsFreeInChatDictationAfterWake(deferredWakePhrase)
                return
            }
        }

        val isHandsFreeModeEnabled = _isHandsFreeActive.value && !_isSleepMode.value
        val isProcessingCommand = speechRecognitionCoordinator.isProcessing ||
            _isGenerating.value ||
            isOrionVoicePlaying.value ||
            textToSpeechManager.isSpeaking.value ||
            textToSpeechManager.hasPendingSettlingDelay ||
            _isNavigatingViaVoiceCommand.value ||
            _isWakeHandoffInProgress.value

        if (isHandsFreeModeEnabled && !isProcessingCommand) {
            audioRecorder.setIntentionallyPaused(false)
            speechRecognitionCoordinator.setIntentionallyPaused(false)
            speechRecognitionCoordinator.setInputFocusPaused(false)
            com.example.voice.WakeWordVoiceService.resumeAfterInternalDictationInMemory()
            com.example.voice.WakeWordVoiceService.setIntentionallyPaused(false)
            if (shouldMaintainContinuousChatDictation()) {
                _isInternalDictationActive.value = true
            }
            if (!_isInChatDictationActive.value &&
                !speechRecognitionCoordinator.isInChatDictationMode &&
                !speechRecognitionCoordinator.hasPendingWakeHandoffSettle &&
                (!android.speech.SpeechRecognizer.isRecognitionAvailable(getApplication()) ||
                    !speechRecognitionCoordinator.hasPendingWindowFocusDebounce)
            ) {
                startContinuousWakeWordListening(userInitiated = false)
            }
        }
    }

    /**
     * Invoked from `MainActivity.onPause()`. Preserves `_isHandsFreeActive` (`TRUE`), never emits
     * `RADAR_TOGGLE_OFF`, and never invokes `stopListening(markIntentionallyPaused = true)`.
     * Avoids starting/promoting [WakeWordVoiceService] during transient window/IME focus pauses inside a chat
     * so Samsung One UI never pushes the foreground Activity to Recents.
     */
    fun onAppPaused() {
        _isInChatDictationActive.value = false
        speechRecognitionCoordinator.setInChatDictationMode(false)
        if (_isHandsFreeActive.value &&
            _currentScreen.value !is com.example.Screen.Chat &&
            !lowPowerModeEnabled.value &&
            !_isSleepMode.value &&
            !speechRecognitionCoordinator.isProcessing &&
            !_isWakeHandoffInProgress.value &&
            !textToSpeechManager.isSpeaking.value &&
            !textToSpeechManager.hasPendingSettlingDelay
        ) {
            com.example.voice.WakeWordVoiceService.startServiceSafely(
                context = getApplication(),
                action = com.example.voice.WakeWordVoiceService.ACTION_START_VOICE_SERVICE
            )
        }
    }

    fun onAppBackgrounded() {
        isAppInForeground = false
        com.example.voice.WakeWordVoiceService.isMainActivityInForeground = false
        com.example.voice.WakeWordVoiceService.isWindowFocusedGlobal = false
        com.example.voice.WakeWordVoiceService.isForegroundHandsFreeClientActive = false
        _hasWindowFocus.value = false
        _isInChatDictationActive.value = false
        speechRecognitionCoordinator.setWindowFocused(false)
        wakeWordManager.setWindowFocused(false)
        destroySpeechRecognizerInternal(markIntentionallyPaused = false)
        if (_isHandsFreeActive.value &&
            !lowPowerModeEnabled.value &&
            !_isSleepMode.value &&
            !speechRecognitionCoordinator.isProcessing
        ) {
            com.example.voice.WakeWordVoiceService.setIntentionallyPaused(false)
            com.example.voice.WakeWordVoiceService.clearInputFocusPaused()
        }
        com.example.voice.BatterySaverMonitorWorker.enqueueImmediateCheck(getApplication())
        com.example.game.PresenceService.onAppBackgrounded(getApplication())
        if (_heartbeatPingOnlyMode.value) {
            ChromeBridgeSocketManager.enterHeartbeatMode(getApplication())
        }
    }

    fun onAppForegrounded() {
        isAppInForeground = true
        com.example.voice.WakeWordVoiceService.isMainActivityInForeground = true
        com.example.voice.WakeWordVoiceService.isWindowFocusedGlobal = true
        _hasWindowFocus.value = true
        val persistedChatId = savedStateHandle.get<Long>(SAVED_STATE_KEY_ACTIVE_CHAT_ID)?.takeIf { it > 0L }
            ?: _currentChatId.value?.takeIf { it > 0L }
        if (persistedChatId != null && _currentScreen.value is com.example.Screen.Home) {
            openChat(persistedChatId)
        }
        speechRecognitionCoordinator.setWindowFocused(true)
        wakeWordManager.setWindowFocused(true)
        val isHandoffOrTtsBusy = _isWakeHandoffInProgress.value ||
            _isInChatDictationActive.value ||
            speechRecognitionCoordinator.isInChatDictationMode ||
            (isTextToSpeechManagerInitialized && textToSpeechManager.isSpeaking.value) ||
            (isTextToSpeechManagerInitialized && textToSpeechManager.hasPendingSettlingDelay) ||
            speechRecognitionCoordinator.isProcessing ||
            _isNavigatingViaVoiceCommand.value ||
            _isGenerating.value
        if (_isHandsFreeActive.value &&
            !lowPowerModeEnabled.value &&
            !_isSleepMode.value &&
            !isHandoffOrTtsBusy &&
            checkRecordAudioPermission()
        ) {
            com.example.voice.WakeWordVoiceService.isForegroundHandsFreeClientActive = true
            com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("foreground_viewmodel_owns_mic")
            if (!wakeWordManager.isListening.value && !speechRecognitionCoordinator.isListening.value) {
                startContinuousWakeWordListening()
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { networkStatusTracker.refresh() }
            runCatching { refreshBatteryDrainEstimate() }
            runCatching { com.example.voice.BatterySaverMonitorWorker.enqueueImmediateCheck(getApplication()) }
            runCatching { com.example.game.PresenceService.onAppForegrounded(getApplication()) }
            if (_heartbeatPingOnlyMode.value) {
                runCatching { ChromeBridgeSocketManager.exitHeartbeatMode(getApplication()) }
            }
        }
    }

    fun scheduleChatTimerAlarm(chatId: Long, delaySeconds: Long, chatTitle: String, alarmMessage: String? = null) {
        com.example.heartbeat.HeartbeatAlarmReceiver.scheduleChatTimerAlarm(
            context = getApplication(),
            chatId = chatId,
            chatTitle = chatTitle,
            delaySeconds = delaySeconds,
            alarmMessage = alarmMessage
        )
    }

    fun cancelChatTimerAlarm(chatId: Long) {
        com.example.heartbeat.HeartbeatAlarmReceiver.cancelChatTimerAlarm(getApplication(), chatId)
    }

    fun toggleChatPersistence(chatId: Long) {
        viewModelScope.launch {
            val chat = repository.getChatByIdSync(chatId) ?: return@launch
            val updated = chat.copy(isPersistent = !chat.isPersistent)
            repository.saveChat(updated)
        }
    }

    fun addCustomPrompt(title: String, promptText: String, iconName: String = "Sparkles") {
        promptRepository.addCustomPrompt(title, promptText, iconName)
    }

    fun deleteCustomPrompt(id: String) {
        promptRepository.deletePrompt(id)
    }

    suspend fun findConflictingWakeWordSession(wakeWord: String, excludeChatId: Long = -1L): ChatSession? {
        return repository.findConflictingWakeWordSession(wakeWord, excludeChatId)
    }

    suspend fun isWakeWordUnique(wakeWord: String, excludeChatId: Long = -1L): Boolean {
        return repository.isWakeWordUnique(wakeWord, excludeChatId)
    }

    fun saveChat(chat: ChatSession, onComplete: ((Long) -> Unit)? = null) {
        viewModelScope.launch {
            val conflict = repository.findConflictingWakeWordSession(
                wakeWord = chat.wakeWord,
                excludeChatId = if (chat.id > 0L) chat.id else -1L
            )
            if (conflict != null) {
                _errorMessage.value =
                    "Wake word \"${chat.wakeWord.trim()}\" is already used by \"${conflict.title}\". Each chat session must have a unique wake word."
                onComplete?.invoke(-1L)
                return@launch
            }
            val id = repository.saveChat(chat)
            if (id > 0L) {
                val wasEmptyWakeTrigger = _isEmptyStateTriggered.value
                val pendingWakeQueryAfterCreate = _pendingWakeQueryForNewChat.value
                clearNoChatsFoundState()
                val pendingCat = _pendingNewChatCategory.value
                val pendingTags = _pendingNewChatTags.value
                if (!pendingCat.isNullOrBlank()) {
                    val existingMsgIds = withContext(Dispatchers.IO) {
                        repository.updateChatCategory(id, pendingCat)
                        messageRepository.getMessagesForChatSync(id).map { it.id }
                    }
                    com.example.util.AppSettingsManager.applyCategoryToChatAndMessages(
                        context = getApplication(),
                        chatId = id,
                        category = pendingCat,
                        messageIds = existingMsgIds
                    )
                    _pendingNewChatCategory.value = null
                } else if (chat.category.isNotBlank()) {
                    com.example.util.AppSettingsManager.applyCategoryToChatAndMessages(
                        context = getApplication(),
                        chatId = id,
                        category = chat.category,
                        messageIds = emptyList()
                    )
                }
                if (pendingTags.isNotEmpty()) {
                    com.example.util.AppSettingsManager.setChatTags(getApplication(), id, pendingTags)
                    _pendingNewChatTags.value = emptySet()
                }
                wakeWordRepository.syncChatWakeWordFromSession(
                    chatId = id,
                    chatTitle = chat.title,
                    wakeWord = chat.wakeWord,
                    sensitivity = _wakeWordSensitivity.value
                )
                val savedChat = chat.copy(id = id)
                val updatedActiveChats = (wakeWordManager.getActiveChats().filterNot { it.id == id } + savedChat)
                    .filter { !it.isDeleted && it.id > 0L }
                wakeWordManager.updateActiveChats(updatedActiveChats)
                val existingMessages = withContext(Dispatchers.IO) {
                    messageRepository.getMessagesForChatSync(id).filter { !it.isDeleted }
                }
                stageChatAndUrlPassively(chat = savedChat, messages = existingMessages)
                syncChatToCloudIfSignedIn(id)
                if (wasEmptyWakeTrigger) {
                    selectChat(id)
                    _triggerBanner.value = TriggerBanner(
                        chatTitle = savedChat.title,
                        matchedWord = savedChat.wakeWord,
                        query = pendingWakeQueryAfterCreate
                    )
                    if (!pendingWakeQueryAfterCreate.isNullOrBlank()) {
                        sendMessage(
                            chatId = id,
                            text = pendingWakeQueryAfterCreate,
                            triggeredByWakeWord = true
                        )
                    }
                }
            }
            onComplete?.invoke(id)
        }
    }

    fun updateChatTheme(chatId: Long, theme: AppTheme) {
        viewModelScope.launch {
            repository.updateChatTheme(chatId, theme)
        }
    }

    fun updateChatAppearance(
        chatId: Long,
        colorPaletteId: String,
        backgroundStyle: String,
        themeColorHex: String
    ) {
        viewModelScope.launch {
            repository.updateChatAppearance(
                chatId = chatId,
                colorPaletteId = colorPaletteId,
                backgroundStyle = backgroundStyle,
                themeColorHex = themeColorHex
            )
            syncChatToCloudIfSignedIn(chatId)
        }
    }

    fun importParsedChat(
        session: ChatSession,
        messages: List<ChatMessage>,
        emitRestoredSnackbar: Boolean = true,
        onComplete: ((Long) -> Unit)? = null
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            var newChatId = -1L
            _importProgressState.value = ImportProgressState(
                isImporting = true,
                fileName = session.title.ifBlank { "Imported Chat" },
                totalCount = messages.size,
                percentage = 0.1f,
                statusMessage = "Importing \"${session.title}\"..."
            )
            try {
                newChatId = repository.saveChat(session.copy(id = 0L))
                val baseTs = System.currentTimeMillis()
                for ((idx, msg) in messages.withIndex()) {
                    val safeTs = if (msg.timestamp > 0L) msg.timestamp + idx else (baseTs + idx)
                    val candidate = msg.copy(
                        id = 0L,
                        chatId = newChatId,
                        timestamp = safeTs,
                        updatedAt = safeTs
                    )
                    try {
                        repository.insertMessage(candidate)
                    } catch (sqlEx: android.database.sqlite.SQLiteConstraintException) {
                        runCatching {
                            repository.insertMessage(candidate.copy(id = 0L, timestamp = baseTs + idx + 1000L))
                        }
                    }
                }
                if (messages.size >= 2) {
                    maybeGenerateAutoSummaryForChat(newChatId, messages)
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (sqlEx: android.database.sqlite.SQLiteConstraintException) {
                android.util.Log.e("MainViewModel", "SQLiteConstraintException in importParsedChat", sqlEx)
                showMainThreadToast("Some duplicate messages were skipped during import.")
            } catch (e: Throwable) {
                android.util.Log.e("MainViewModel", "Failed to import parsed chat", e)
                showMainThreadToast("Import failed: ${e.localizedMessage ?: "Corrupt chat data"}")
            } finally {
                _importProgressState.value = ImportProgressState(
                    isImporting = false,
                    fileName = session.title,
                    importedCount = messages.size,
                    totalCount = messages.size,
                    percentage = 1f,
                    completedChatId = newChatId.takeIf { it > 0L },
                    statusMessage = if (newChatId > 0L) "Imported ${messages.size} messages" else "Import finished"
                )
                withContext(Dispatchers.Main) {
                    if (newChatId > 0L && emitRestoredSnackbar) {
                        emitRestoredChatSnackbar(newChatId, session.title.ifBlank { "Restored Chat" })
                    }
                    onComplete?.invoke(newChatId)
                }
            }
        }
    }

    fun recordCouplerHandoff() {
        _lastCouplerHandoffTime.value = System.currentTimeMillis()
    }

    /**
     * Piggyback load: Appends incoming Gemini response turns to the currently active chat
     * without duplicating existing messages. Runs all DB inserts on [Dispatchers.IO].
     */
    fun appendPiggybackMessages(
        chatId: Long,
        incomingMessages: List<ChatMessage>,
        onComplete: ((Int) -> Unit)? = null
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            var insertedCount = 0
            try {
                val existing = rawCurrentMessages.value
                val existingFingerprints = existing.map { "${it.sender}:${it.content.trim()}" }.toSet()
                var baseTimestamp = System.currentTimeMillis()

                for ((idx, msg) in incomingMessages.withIndex()) {
                    val fingerprint = "${msg.sender}:${msg.content.trim()}"
                    if (!existingFingerprints.contains(fingerprint)) {
                        val ts = if (msg.timestamp > 0) msg.timestamp + idx else baseTimestamp++
                        val newMsg = ChatMessage(
                            id = 0L,
                            chatId = chatId,
                            sender = msg.sender,
                            content = msg.content,
                            timestamp = ts,
                            triggeredByWakeWord = false
                        )
                        try {
                            repository.insertMessage(newMsg)
                            bufferManager.appendMessage(newMsg)
                            insertedCount++
                        } catch (sqlEx: android.database.sqlite.SQLiteConstraintException) {
                            runCatching {
                                val fallbackMsg = newMsg.copy(id = 0L, timestamp = System.currentTimeMillis() + idx + 1000L)
                                repository.insertMessage(fallbackMsg)
                                bufferManager.appendMessage(fallbackMsg)
                                insertedCount++
                            }
                        }
                    }
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (sqlEx: android.database.sqlite.SQLiteConstraintException) {
                android.util.Log.e("MainViewModel", "Constraint conflict in appendPiggybackMessages", sqlEx)
                showMainThreadToast("Duplicate messages skipped during piggyback sync.")
            } catch (e: Throwable) {
                android.util.Log.e("MainViewModel", "Error in appendPiggybackMessages", e)
                showMainThreadToast("Could not append messages: ${e.localizedMessage ?: "Error"}")
            } finally {
                withContext(Dispatchers.Main) {
                    onComplete?.invoke(insertedCount)
                }
            }
        }
    }

    /**
     * Creates a new chat session from a Coupler payload or shared transcript.
     */
    fun createCoupledChat(
        title: String,
        wakeWord: String,
        messages: List<ChatMessage>,
        onComplete: ((Long) -> Unit)? = null
    ) {
        val session = ChatSession(
            title = title,
            wakeWord = wakeWord,
            systemInstruction = "You are Gemini, continuing this coupled project session.",
            themeColorHex = "#4285F4",
            isPersistent = true
        )
        importParsedChat(
            session = session,
            messages = messages,
            emitRestoredSnackbar = false,
            onComplete = onComplete
        )
    }

    /**
     * Paced chunked import to prevent choking on long threads (100+ turns).
     * Runs all Room inserts on [Dispatchers.IO] and guarantees state reset in `finally`.
     */
    fun importParsedChatChunked(
        session: ChatSession,
        messages: List<ChatMessage>,
        pacing: com.example.importer.ImportPacing = com.example.importer.ImportPacing.SAFE_SLOW,
        onProgress: (com.example.importer.ImportProgress) -> Unit,
        onComplete: (Long) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            var newChatId = -1L
            var importedCount = 0
            try {
                newChatId = repository.saveChat(session.copy(id = 0L))
                val baseTs = System.currentTimeMillis()
                chunkedImporter.importInChunks(messages, pacing) { chunk ->
                    for ((idx, msg) in chunk.withIndex()) {
                        val safeTs = if (msg.timestamp > 0L) msg.timestamp + importedCount + idx else (baseTs + importedCount + idx)
                        val candidate = msg.copy(
                            id = 0L,
                            chatId = newChatId,
                            timestamp = safeTs,
                            updatedAt = safeTs
                        )
                        try {
                            repository.insertMessage(candidate)
                        } catch (sqlEx: android.database.sqlite.SQLiteConstraintException) {
                            runCatching {
                                repository.insertMessage(candidate.copy(id = 0L, timestamp = baseTs + importedCount + idx + 1000L))
                            }
                        }
                    }
                    importedCount += chunk.size
                }.collect { progress ->
                    withContext(Dispatchers.Main) {
                        onProgress(progress)
                    }
                }
                if (messages.size >= 2 && newChatId > 0L) {
                    maybeGenerateAutoSummaryForChat(newChatId, messages)
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (sqlEx: android.database.sqlite.SQLiteConstraintException) {
                android.util.Log.e("MainViewModel", "Constraint conflict in importParsedChatChunked", sqlEx)
                showMainThreadToast("Duplicate messages skipped during chunked import.")
            } catch (e: Throwable) {
                android.util.Log.e("MainViewModel", "Error in importParsedChatChunked", e)
                showMainThreadToast("Import error: ${e.localizedMessage ?: "Failed to import chat"}")
            } finally {
                _importProgressState.value = ImportProgressState(
                    isImporting = false,
                    fileName = session.title,
                    importedCount = importedCount,
                    totalCount = messages.size,
                    percentage = 1f,
                    completedChatId = newChatId.takeIf { it > 0L },
                    statusMessage = "Import complete"
                )
                withContext(Dispatchers.Main) {
                    onProgress(
                        com.example.importer.ImportProgress(
                            currentChunkIndex = 0,
                            totalChunks = 0,
                            importedMessageCount = importedCount,
                            totalMessageCount = messages.size,
                            percentage = 1f,
                            currentPreviewText = "Import complete",
                            isComplete = true
                        )
                    )
                    if (newChatId > 0L) {
                        emitRestoredChatSnackbar(newChatId, session.title.ifBlank { "Restored Chat" })
                    }
                    onComplete(newChatId)
                }
            }
        }
    }

    fun setDefaultWakeChat(chatId: Long) {
        viewModelScope.launch {
            repository.setDefaultWakeChat(chatId)
            val localChat = withContext(Dispatchers.IO) { repository.getChatByIdSync(chatId) }
            val matchingCloudDoc = _cloudBackupChats.value.firstOrNull { it.localChatId == chatId }
                ?: localChat?.let {
                    com.example.data.firebase.FirestoreChatDoc.fromChatSession(
                        userId = _currentUserUid.value ?: (it.userId ?: "local_sync"),
                        chat = it.copy(isDefaultWakeChat = true)
                    )
                }
            if (matchingCloudDoc != null) {
                selectFirestoreChatAsWakeTargetSuspend(
                    chatDoc = matchingCloudDoc.copy(localChatId = chatId, isDefaultWakeChat = true),
                    multiSyncToCloud = true
                )
            }
        }
    }

    fun deleteChat(chatId: Long) {
        viewModelScope.launch {
            if (_currentChatId.value == chatId) {
                activeGenerationJob?.cancel()
                activeGenerationJob = null
                _isGenerating.value = false
                _streamingText.value = null
                _errorMessage.value = null
                streamingVoicePlayer.stop()
                bufferManager.detachChat()
                _currentChatId.value = null
            }
            // Lifecycle Hook: Force reset and clear ChromeBridgeSocketManager when chat is deleted
            ChromeBridgeSocketManager.forceResetAndClear(getApplication(), preserveDiskCache = _preserveCacheAcrossSessions.value)
            bufferManager.clearDiskCache(chatId)
            com.example.util.AppSettingsManager.unpinChat(getApplication(), chatId)
            deleteWakeWordSamples(chatId)
            wakeWordRepository.deleteWakeWordsForChat(chatId)
            // Strictly delete from local Room database only; Cloud Firestore backups are preserved
            // unless explicitly deleted by the user in the Cloud Backup & Restore Vault.
            repository.deleteChat(chatId)
        }
    }

    fun clearChatHistory(chatId: Long) {
        viewModelScope.launch {
            repository.clearChatMessages(chatId)
            bufferManager.clearDiskCache(chatId)
            if (_currentChatId.value == chatId) {
                _streamingText.value = null
                _errorMessage.value = null
            }
        }
    }

    // Wake Word Snippet Recording (MediaRecorder API) & Enrollment
    val isWakeWordEnrollmentRecording: StateFlow<Boolean> = wakeWordManager.isEnrollmentRecording

    fun startRecordingWakeSnippet(chatId: Long, slotIndex: Int): Boolean {
        if (!ensureMicrophonePermission(startWakeListeningWhenGranted = false)) {
            _activeRecordingSlot.value = null
            return false
        }
        // Stop any active snippet playback preview, SpeechRecognizer, and WakeWordManager mic first
        snippetPlayer.stop()
        destroySpeechRecognizerInternal()
        wakeWordManager.completeChatTurnAndReleaseMic()

        val outputFile = wakeWordStorageManager.getSnippetFile(chatId, slotIndex)
        val res = audioRecorder.start(outputFile)
        return if (res.isSuccess) {
            activeRecordingChatId = chatId
            _activeRecordingSlot.value = slotIndex
            _snippetRecordingDurationMs.value = 0L
            startRecordingTimer()
            true
        } else {
            _activeRecordingSlot.value = null
            if (_isHandsFreeActive.value) {
                wakeWordManager.restartWakeListeningAfterTurn()
                scheduleSpeechRecognizerRestart(delayMs = 250L)
            }
            false
        }
    }

    private fun startRecordingTimer() {
        recordingTimerJob?.cancel()
        recordingTimerJob = viewModelScope.launch {
            val startTime = System.currentTimeMillis()
            val limitSec = _autoStopLimitSec.value
            val limitMs = if (limitSec > 0) limitSec * 1000L else 0L
            while (isActive) {
                val elapsed = System.currentTimeMillis() - startTime
                _snippetRecordingDurationMs.value = elapsed

                if (limitMs > 0L && elapsed >= limitMs) {
                    val slot = _activeRecordingSlot.value
                    if (slot != null) {
                        stopRecordingWakeSnippet(activeRecordingChatId, slot)
                    }
                    break
                }
                kotlinx.coroutines.delay(100)
            }
        }
    }

    private fun stopRecordingTimer() {
        recordingTimerJob?.cancel()
        recordingTimerJob = null
        _snippetRecordingDurationMs.value = 0L
    }

    fun stopRecordingWakeSnippet(chatId: Long, slotIndex: Int) {
        _activeRecordingSlot.value = null
        stopRecordingTimer()
        if (audioRecorder.lastRecordedPcmBytes.isEmpty()) {
            val fallbackBufferedPcm = wakeWordManager.getCapturedSnippetPcm()
            if (fallbackBufferedPcm.isNotEmpty()) {
                audioRecorder.appendPcmBytes(fallbackBufferedPcm, fallbackBufferedPcm.size)
            }
        }
        val res = audioRecorder.stop()
        val recordedPcm = audioRecorder.lastRecordedPcmBytes
        if (recordedPcm.isNotEmpty()) {
            wakeWordManager.recordSnippetPcmBytes(recordedPcm, recordedPcm.size)
        }
        val file = res.getOrNull()
        if (file != null && file.exists() && file.length() > 0) {
            viewModelScope.launch(Dispatchers.IO) {
                val meta = wakeWordStorageManager.extractMetadata(file)
                val chatWakeWords = wakeWordRepository.getChatWakeWordsForChatSync(chatId)
                val primaryWake = chatWakeWords.firstOrNull()
                val chatSession = repository.getChatByIdSync(chatId)
                val resolvedPhrase = primaryWake?.phrase ?: chatSession?.wakeWord ?: "Hey Gemini"
                val sample = com.example.data.model.WakeWordSample(
                    chatId = chatId,
                    wakeWordId = primaryWake?.id,
                    sampleUuid = java.util.UUID.randomUUID().toString(),
                    wakePhrase = resolvedPhrase,
                    samplePath = file.absolutePath,
                    recordedAt = System.currentTimeMillis(),
                    durationMs = meta.durationMs,
                    sizeBytes = meta.sizeBytes,
                    mimeType = meta.mimeType
                )
                repository.insertWakeWordSample(sample)
                loadWakeWordSamples(chatId)
                _wakeWordStorageBytes.value = wakeWordStorageManager.getTotalStorageBytes()
            }
        }
        if (_isHandsFreeActive.value && !_isSleepMode.value) {
            wakeWordManager.restartWakeListeningAfterTurn()
            scheduleSpeechRecognizerRestart(delayMs = 250L)
        }
    }

    /**
     * Saves a custom wake word associated with [chatId] and links all recorded audio samples
     * for [chatId] with the wake word's unique database ID for the keyword detection loop.
     */
    fun saveCustomWakeWordWithSamples(
        phrase: String,
        chatId: Long,
        sensitivity: Float = _wakeWordSensitivity.value,
        onComplete: ((Long) -> Unit)? = null
    ) {
        val cleanPhrase = phrase.trim()
        if (cleanPhrase.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            val targetChatId = resolveOrEnsureTargetChatId(chatId)
            val chat = repository.getChatByIdSync(targetChatId)
            val chatTitle = chat?.title ?: "Gemini Chat"
            val wakeWordId = wakeWordRepository.addCustomChatWakeWord(
                chatId = targetChatId,
                chatTitle = chatTitle,
                phrase = cleanPhrase,
                sensitivity = sensitivity.coerceIn(0.50f, 0.98f),
                metadata = chatTitle
            )
            if (wakeWordId > 0L) {
                repository.associateSamplesWithWakeWord(
                    chatId = targetChatId,
                    wakeWordId = wakeWordId,
                    wakePhrase = cleanPhrase
                )
                loadWakeWordSamples(targetChatId)
                syncWakeWordToCloudIfSignedIn(wakeWordId)
                syncChatToCloudIfSignedIn(targetChatId)
            }
            withContext(Dispatchers.Main) {
                onComplete?.invoke(wakeWordId)
            }
        }
    }

    fun cancelRecordingWakeSnippet() {
        audioRecorder.cancel()
        _activeRecordingSlot.value = null
        stopRecordingTimer()
        if (_isHandsFreeActive.value) {
            wakeWordManager.restartWakeListeningAfterTurn()
            scheduleSpeechRecognizerRestart(delayMs = 250L)
        }
    }

    fun playSnippetPreview(filePath: String) {
        val file = java.io.File(filePath)
        if (file.exists() && file.length() > 0L) {
            snippetPlayer.play(file)
        } else {
            val fallbackWav = wakeWordManager.getCapturedSnippetWav()
            if (fallbackWav.isNotEmpty()) {
                snippetPlayer.playPcmOrWavBytes(fallbackWav, WakeWordManager.SAMPLE_RATE_HZ, filePath)
            }
        }
    }

    fun playCapturedSnippetTestBuffer() {
        val wavBytes = wakeWordManager.getCapturedSnippetWav()
        if (wavBytes.isNotEmpty()) {
            snippetPlayer.playPcmOrWavBytes(wavBytes, WakeWordManager.SAMPLE_RATE_HZ, "captured_snippet_buffer")
        }
    }

    fun pauseSnippetPreview() {
        snippetPlayer.pause()
    }

    fun resumeSnippetPreview() {
        snippetPlayer.resume()
    }

    fun stopSnippetPreview() {
        snippetPlayer.stop()
    }

    fun playAllWakeSnippets(chatId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            val samples = repository.getSamplesForChat(chatId).sortedBy { it.sampleIndex }
            val files = samples.map { java.io.File(it.samplePath) }
            snippetPlayer.playSequence(files)
        }
    }

    fun deleteWakeWordSampleById(chatId: Long, sampleId: Long, filePath: String) {
        viewModelScope.launch(Dispatchers.IO) {
            if (snippetPlayer.currentPlayingPath.value == filePath) {
                snippetPlayer.stop()
            }
            wakeWordStorageManager.deleteFile(filePath)
            repository.deleteSampleById(sampleId)
            loadWakeWordSamples(chatId)
            _wakeWordStorageBytes.value = wakeWordStorageManager.getTotalStorageBytes()
        }
    }

    fun pruneOrphanedWakeSnippets() {
        viewModelScope.launch(Dispatchers.IO) {
            val chats = allChats.value
            val activePaths = mutableSetOf<String>()
            for (chat in chats) {
                val samples = repository.getSamplesForChat(chat.id)
                for (s in samples) {
                    activePaths.add(s.samplePath)
                }
            }
            wakeWordStorageManager.pruneOrphanedFiles(activePaths)
            _wakeWordStorageBytes.value = wakeWordStorageManager.getTotalStorageBytes()
        }
    }

    fun startWakeWordEnrollment(onSampleCaptured: (ShortArray) -> Unit) {
        wakeWordManager.startEnrollmentCapture(onSampleCaptured)
    }

    fun stopWakeWordEnrollment() {
        wakeWordManager.stopEnrollmentCapture()
    }

    fun saveWakeWordSample(chatId: Long, sampleIndex: Int, pcm: ShortArray) {
        wakeWordManager.recordSnippetShorts(pcm, pcm.size)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val fileName = "wake_word_${chatId}_${sampleIndex}.pcm"
                val file = java.io.File(getApplication<Application>().filesDir, fileName)
                file.outputStream().use { out ->
                    val bytes = ByteArray(pcm.size * 2)
                    for (i in pcm.indices) {
                        val s = pcm[i].toInt()
                        bytes[i * 2] = (s and 0xFF).toByte()
                        bytes[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
                    }
                    out.write(bytes)
                }

                val sample = com.example.data.model.WakeWordSample(
                    chatId = chatId,
                    samplePath = file.absolutePath,
                    recordedAt = System.currentTimeMillis(),
                    durationMs = (pcm.size / 16).toLong().coerceAtLeast(1L),
                    sizeBytes = (pcm.size * 2).toLong(),
                    mimeType = "audio/pcm"
                )
                repository.insertWakeWordSample(sample)

                // Refresh WakeWordManager cache
                loadWakeWordSamples(chatId)
                _wakeWordStorageBytes.value = wakeWordStorageManager.getTotalStorageBytes()
            } catch (e: Exception) {
                android.util.Log.e("MainViewModel", "Failed to save wake word sample", e)
            }
        }
    }

    fun deleteWakeWordSamples(chatId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            snippetPlayer.stop()
            wakeWordStorageManager.deleteAllSnippetsForChat(chatId)
            repository.deleteSamplesForChat(chatId)
            wakeWordManager.updateEnrollmentSamples(chatId, emptyList())
            _wakeWordStorageBytes.value = wakeWordStorageManager.getTotalStorageBytes()
        }
    }

    fun loadWakeWordSamples(chatId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            val samples = repository.getSamplesForChat(chatId)
            val pcmList = mutableListOf<ShortArray>()
            for (s in samples) {
                try {
                    val file = java.io.File(s.samplePath)
                    val lower = s.samplePath.lowercase(java.util.Locale.US)
                    if (file.exists() && (lower.endsWith(".pcm") || lower.endsWith(".wav"))) {
                        val rawPcmBytes = WakeWordManager.extractPcmFromWavOrRaw(file.readBytes())
                        if (rawPcmBytes.size >= 2) {
                            wakeWordManager.recordSnippetPcmBytes(rawPcmBytes, rawPcmBytes.size)
                            val pcm = ShortArray(rawPcmBytes.size / 2)
                            for (i in pcm.indices) {
                                pcm[i] = ((rawPcmBytes[i * 2].toInt() and 0xFF) or ((rawPcmBytes[i * 2 + 1].toInt() and 0xFF) shl 8)).toShort()
                            }
                            pcmList.add(pcm)
                        }
                    }
                } catch (_: Exception) {}
            }
            wakeWordManager.updateEnrollmentSamples(chatId, pcmList)
        }
    }

    fun getSamplesForChatFlow(chatId: Long) = repository.getSamplesForChatFlow(chatId)

    fun deleteMessage(messageId: Long) {
        viewModelScope.launch {
            repository.deleteMessage(messageId)
            _currentUserUid.value?.let { uid ->
                withContext(Dispatchers.IO) {
                    runCatching { firebaseSyncRepository?.deleteMessage(uid, messageId) }
                }
            }
        }
    }

    fun speakMessage(text: String) {
        if (com.example.voice.AudioCommandSanitizer.isSystemOrCommandStatusString(
                text = text,
                dictateTrigger = _dictateTrigger.value,
                sendTrigger = _sendTrigger.value,
                heartbeatTrigger = _heartbeatTrigger.value
            )
        ) {
            return
        }
        if (_voiceEngineMode.value == com.example.voice.VoiceEngineMode.MUTED) return
        com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("tts_speaking")
        releaseMicAndAudioFocusForWakeHandoffAndTts("tts_speaking", enterProcessing = false)
        textToSpeechManager.speak(text)
    }

    fun stopSpeaking() {
        if (isStreamingVoicePlayerInitialized) {
            streamingVoicePlayer.stop()
        }
        if (isTextToSpeechManagerInitialized) {
            textToSpeechManager.bargeInAndStop()
        }
        completeVoiceTurnAndRearmIfIdle("stop_speaking")
    }

    fun setVoiceEngineMode(mode: com.example.voice.VoiceEngineMode) {
        _voiceEngineMode.value = mode
        appPrefs.edit().putString("voice_engine_mode", mode.name).apply()
        if (mode == com.example.voice.VoiceEngineMode.MUTED) {
            if (isStreamingVoicePlayerInitialized) {
                streamingVoicePlayer.stop()
            }
            if (isTextToSpeechManagerInitialized) {
                textToSpeechManager.stop()
            }
            completeVoiceTurnAndRearmIfIdle("voice_engine_muted")
        }
    }

    fun playOrionTestSample() {
        // StreamingVoicePlayer strictly plays incoming model responses from Gemini only.
        streamingVoicePlayer.stop()
    }

    private fun startTickerIfNeeded() {
        if (timerTickerJob?.isActive == true) return
        timerTickerJob = viewModelScope.launch {
            while (true) {
                delay(1000L)
                val openChatId = _currentChatId.value
                // When chat is open, track elapsed time continuously as long as chat is open (not necessarily active)
                if (openChatId != null && _isOpenChatTimerRunning.value) {
                    _openChatTimerSeconds.update { it + 1L }
                    val currentSecs = _openChatTimerSeconds.value
                    _liveTrackedSeconds.update { it + (openChatId to currentSecs) }
                } else {
                    val activeIds = _activeTimerChatIds.value
                    if (activeIds.isNotEmpty()) {
                        _liveTrackedSeconds.update { currentMap ->
                            val updated = currentMap.toMutableMap()
                            for (id in activeIds) {
                                val prev = updated[id] ?: 0L
                                updated[id] = prev + 1L
                            }
                            updated
                        }
                    }
                }
            }
        }
    }

    /**
     * Toggles stopwatch timer for the currently open chat ON or OFF.
     */
    fun toggleOpenChatTimer() {
        _isOpenChatTimerRunning.value = !_isOpenChatTimerRunning.value
        if (_isOpenChatTimerRunning.value) {
            _currentChatId.value?.let { id ->
                _activeTimerChatIds.update { it + id }
            }
            startTickerIfNeeded()
        }
    }

    /**
     * Resets open chat stopwatch timer back to 0 for the open session.
     */
    fun resetOpenChatTimer() {
        _openChatTimerSeconds.value = 0L
        _currentChatId.value?.let { id ->
            _liveTrackedSeconds.update { it + (id to 0L) }
        }
    }

    /**
     * Toggles the Usage Limits vs Cache Bars comparison UI element.
     */
    fun toggleUsageLimitsComparison(enabled: Boolean? = null) {
        _showUsageLimitsComparison.value = enabled ?: !_showUsageLimitsComparison.value
    }

    /**
     * Toggles stopwatch timer for the specified chat ON or OFF.
     */
    fun toggleChatTimer(chatId: Long) {
        val currentActive = _activeTimerChatIds.value
        if (currentActive.contains(chatId)) {
            // Turn OFF (pause)
            _activeTimerChatIds.value = currentActive - chatId
            val currentSecs = _liveTrackedSeconds.value[chatId] ?: 0L
            viewModelScope.launch {
                repository.updateTrackedSeconds(chatId, currentSecs)
            }
        } else {
            // Turn ON (start/resume)
            if (!_liveTrackedSeconds.value.containsKey(chatId)) {
                val chat = allChats.value.firstOrNull { it.id == chatId }
                val initial = chat?.totalTrackedSeconds ?: 0L
                _liveTrackedSeconds.update { it + (chatId to initial) }
            }
            _activeTimerChatIds.value = currentActive + chatId
            startTickerIfNeeded()
        }
    }

    /**
     * Resets the accumulated stopwatch time for the specified chat to 0 seconds.
     */
    fun resetChatTimer(chatId: Long) {
        _liveTrackedSeconds.update { it + (chatId to 0L) }
        viewModelScope.launch {
            repository.updateTrackedSeconds(chatId, 0L)
        }
    }

    fun dismissScreenshotBanner() {
        _screenshotBanner.value = null
    }

    fun stageImage(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = GeminiCouplerBridge.stageImage(getApplication(), uri)
            if (result != null) {
                _screenshotBanner.value = GeminiCouplerBridge.stagedImageInfo.value
            }
        }
    }

    fun stageImageBytes(bytes: ByteArray) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = GeminiCouplerBridge.stageImageBytes(getApplication(), bytes)
            if (result != null) {
                _screenshotBanner.value = GeminiCouplerBridge.stagedImageInfo.value
            }
        }
    }

    fun clearStagedImage() {
        GeminiCouplerBridge.clearStagedImage(getApplication())
        _screenshotBanner.value = null
    }

    fun checkForRecentScreenshot() {
        screenshotWatcher.checkForRecentScreenshot()
    }

    fun dispatchScreenshotToCoupler(chatId: Long, promptText: String) {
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

    fun importChatArchive(uri: Uri, targetChatId: Long? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                FileProcessingService.startServiceForUri(
                    context = getApplication(),
                    uri = uri,
                    targetChatId = targetChatId,
                    action = FileProcessingService.ACTION_PROCESS_FILE_IMPORT
                )
            } catch (e: Throwable) {
                var createdChatId: Long? = null
                try {
                    createdChatId = chatImportWorker.importChatArchive(uri, targetChatId)
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (sqlEx: android.database.sqlite.SQLiteConstraintException) {
                    showMainThreadToast("Duplicate messages skipped during file import.")
                } catch (inner: Throwable) {
                    showMainThreadToast("File import failed: ${inner.localizedMessage ?: "Unreadable file"}")
                } finally {
                    val workerState = chatImportWorker.progressState.value
                    _importProgressState.value = workerState.copy(
                        isImporting = false,
                        percentage = 1f,
                        completedChatId = createdChatId ?: workerState.completedChatId
                    )
                    val finalId = createdChatId ?: workerState.completedChatId
                    if (finalId != null && finalId > 0L) {
                        val resolvedTitle = repository.getChatByIdSync(finalId)?.title
                            ?: workerState.fileName.ifBlank { "Restored Chat" }
                        withContext(Dispatchers.Main) {
                            if (finalId == _currentChatId.value) {
                                viewModelScope.launch(Dispatchers.IO) {
                                    bufferManager.preloadAndAttachChat(finalId)
                                }
                            } else {
                                emitRestoredChatSnackbar(finalId, resolvedTitle)
                            }
                            if (workerState.importedCount > 0) {
                                showMainThreadToast("Imported ${workerState.importedCount} messages successfully")
                            }
                        }
                    }
                }
            }
        }
    }

    fun cancelChatImport() {
        chatImportWorker.cancelImport()
        try {
            val app = getApplication<Application>()
            app.stopService(android.content.Intent(app, FileProcessingService::class.java))
        } catch (_: Exception) {}
    }

    fun cleanShutdown(activity: android.app.Activity?) {
        try {
            runCatching { savedStateHandle[KEY_SAVED_ACTIVE_CHAT_ID] = null }
            runCatching { appPrefs.edit().remove(KEY_PERSISTED_ACTIVE_CHAT_ID).apply() }
            cachedActiveChatSession = null
            uiMicDebounceJob?.cancel()
            uiMicDebounceJob = null
            adventureSaveSentinelJob?.cancel()
            adventureSaveSentinelJob = null
            deepSearchJob?.cancel()
            timerTickerJob?.cancel()
            cloudSyncJob?.cancel()
            voiceNavigationSettleJob?.cancel()
            activeGenerationJob?.cancel()
            runCatching { dismissWakeHandoffVisualIndicator() }
            com.example.voice.WakeWordVoiceService.onSleepModeChangedCallback = null
            com.example.voice.WakeWordVoiceService.onWakeWordDetectedCallback = null
            com.example.voice.WakeWordVoiceService.onVoiceHistoryNavigationRequestedCallback = null
            com.example.voice.WakeWordVoiceService.onBatterySaverResumeRequestedCallback = null
            com.example.voice.WakeWordVoiceService.onDiagnosticTraceCallback = null
            com.example.voice.WakeWordVoiceService.onMissingPermissionsCallback = null
            com.example.voice.WakeWordVoiceService.isForegroundHandsFreeClientActive = false
            com.example.voice.WakeWordVoiceService.isForegroundCoordinatorOwningMic = false
            com.example.voice.WakeWordVoiceService.currentState = com.example.voice.WakeWordVoiceService.State.PAUSED_OR_IDLE
            com.example.voice.WakeWordVoiceService.isWakeLatchActive = false
            com.example.voice.WakeWordVoiceService.isViewModelWakeHandoffInProgress = false
            com.example.voice.WakeWordVoiceService.isInChatDictationMode = false
            com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
            com.example.voice.WakeWordVoiceService.lastSameProcessSpeechRecognizerStartEpochMs = 0L
            com.example.voice.PermissionGuard.onGlobalMissingPermissionsDetected = null
            com.example.voice.PermissionGuard.onBatteryOptimizationRestrictedDetected = null
            runCatching { destroySpeechRecognizerInternal() }
            if (isWakeWordManagerInitialized) {
                runCatching { wakeWordManager.stopContinuousListening() }
                runCatching { wakeWordManager.destroy() }
            }
            runCatching { audioRecorder.release() }
            if (isStreamingVoicePlayerInitialized) {
                runCatching { streamingVoicePlayer.stop() }
                runCatching { streamingVoicePlayer.release() }
            }
            if (isTextToSpeechManagerInitialized) {
                runCatching { textToSpeechManager.shutdown() }
            }
            runCatching { localSyncServer.stop() }
            runCatching { nexusBridgeClient.unbind() }
            if (isScreenshotWatcherInitialized) {
                runCatching { screenshotWatcher.stopWatching() }
            }
            runCatching { networkStatusTracker.stopTracking() }
        } finally {
            runCatching { viewModelScope.coroutineContext.cancelChildren() }
        }
        activity?.finishAffinity()
    }

    fun exportCurrentChatAsPlainText(): String {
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
    suspend fun exportChatInteractionLogsAsJsonString(chatId: Long? = null): String {
        return repository.exportChatInteractionLogsToJsonString(chatId)
    }

    /**
     * Exports the chat interaction logs stored in Room to a `.json` file inside `cacheDir/exports`.
     */
    suspend fun exportChatInteractionLogsToJsonFile(
        context: android.content.Context = getApplication(),
        chatId: Long? = null
    ): java.io.File {
        return repository.exportChatInteractionLogsToJsonFile(context, chatId)
    }

    /**
     * Exports the chat interaction logs stored in Room to a simple `.json` file and shares it
     * via a standard Android `Intent.ACTION_SEND` chooser (`FileProvider`).
     */
    fun shareChatInteractionLogsAsJson(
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

    fun toggleFavoriteChat(chatId: Long): Boolean {
        val updated = com.example.util.AppSettingsManager.toggleFavoriteChat(getApplication(), chatId)
        return updated.contains(chatId)
    }

    fun togglePinnedChat(chatId: Long): Boolean {
        val currentSession = allChats.value.firstOrNull { it.id == chatId }
        val currentlyPinned = currentSession?.isPinned == true || pinnedChatIds.value.contains(chatId)
        val nextPinned = !currentlyPinned
        val updated = com.example.util.AppSettingsManager.togglePinnedChat(getApplication(), chatId)
        val resolvedPinned = if (updated.contains(chatId) != nextPinned) {
            com.example.util.AppSettingsManager.togglePinnedChat(getApplication(), chatId).contains(chatId)
        } else {
            nextPinned
        }
        viewModelScope.launch(Dispatchers.IO) {
            repository.updateChatPinned(chatId, resolvedPinned)
            syncChatToCloudIfSignedIn(chatId)
        }
        return resolvedPinned
    }

    fun setContextualRoutingEnabled(enabled: Boolean) {
        com.example.util.AppSettingsManager.setContextualRoutingEnabled(getApplication(), enabled)
    }

    fun setPromptFavoritesOnWake(enabled: Boolean) {
        com.example.util.AppSettingsManager.setPromptFavoritesOnWake(getApplication(), enabled)
    }

    fun openWakeFavoritesPicker() {
        _showWakeFavoritesPickerDialog.value = true
    }

    fun dismissWakeFavoritesPicker() {
        _showWakeFavoritesPickerDialog.value = false
    }

    /**
     * Builds and publishes the compact Contextual Wake-Word Suggestions Overlay state
     * when the Gemini app is activated by a wake word (e.g., via background service intent
     * or foreground wake word detection) before opening a specific chat.
     */
    fun triggerWakeActivationWithContextualOverlay(
        detectedPhrase: String,
        explicitTargetChatId: Long? = null,
        initialQuery: String? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): com.example.ui.components.PendingWakeActivationOverlayState {
        val activeChatList = getAvailableActiveChatsSync()
        val normalizedPhrase = com.example.voice.WakeWordRoutingEngine.resolveWakeWordOrSuggestedFallback(
            inputPhrase = detectedPhrase,
            preferredSuggestion = customWakeWordPhrase.value
        )
        _lastDetectedWakePhrase.value = normalizedPhrase

        if (activeChatList.isEmpty()) {
            triggerNoChatsFoundEmptyState(
                matchedPhrase = normalizedPhrase,
                initialQuery = initialQuery,
                source = "wake_activation_overlay"
            )
            val fallbackSentinel = com.example.voice.WakeWordRoutingEngine.resolveFallbackChat(emptyList(), chatPriorityMap.value)
            val emptyOverlayState = com.example.ui.components.PendingWakeActivationOverlayState(
                detectedWakePhrase = normalizedPhrase,
                preselectedTargetChat = fallbackSentinel,
                contextualSuggestions = emptyList(),
                timeContextLabel = com.example.voice.WakeWordRoutingEngine.getCurrentTimeContextLabel(nowMillis),
                initialQuery = initialQuery,
                countdownSecondsTotal = 5,
                triggeredAtEpochMs = nowMillis
            )
            _pendingWakeActivationOverlay.value = emptyOverlayState
            return emptyOverlayState
        }

        val resolvedLoc = com.example.util.AppSettingsManager.resolveCurrentLocationContext(getApplication(), nowMillis)

        val routingDecision = com.example.voice.WakeWordRoutingEngine.resolveTargetChatForWakeWord(
            spokenWakePhrase = normalizedPhrase,
            chats = activeChatList,
            configuredWakeWords = allWakeWords.value,
            favoriteChatIds = favoriteChatIds.value,
            chatCategoryMap = chatCategoryMap.value,
            chatTagsMap = chatTagsMap.value,
            chatPriorityMap = chatPriorityMap.value,
            locationProfile = resolvedLoc.effectiveProfile,
            contextTriggerRules = contextTriggerRules.value,
            categoryWakeWordMap = categoryWakeWordMap.value,
            wakeWordActionMap = wakeWordActionMap.value,
            spokenContextOrTranscript = initialQuery.orEmpty(),
            contextualRoutingEnabled = contextualRoutingEnabled.value,
            promptFavoritesOnGeneralWake = promptFavoritesOnWake.value,
            nowMillis = nowMillis
        )

        val configuredTargetId = explicitTargetChatId?.takeIf { it > 0L }
            ?: routingDecision?.takeIf {
                it.routingSource == com.example.voice.WakeRoutingSource.SPECIFIC_WAKE_WORD ||
                    it.routingSource == com.example.voice.WakeRoutingSource.CATEGORY_MATCH ||
                    it.shouldAutoOpenDirectly
            }?.targetChat?.id
            ?: com.example.voice.WakeWordVoiceService.customWakeWordTargetChatId?.takeIf { it > 0L }
            ?: com.example.util.WakeWordDataStoreManager.selectedWakeTargetChatIdState.value?.takeIf { it > 0L }
            ?: routingDecision?.targetChat?.id

        val preselectedTargetChat = activeChatList.firstOrNull { it.id == configuredTargetId }
            ?: routingDecision?.targetChat
            ?: com.example.voice.WakeWordRoutingEngine.resolveFallbackChat(activeChatList, chatPriorityMap.value)

        val rankedSuggestions = com.example.voice.WakeWordRoutingEngine.rankContextualChatSuggestions(
            chats = activeChatList,
            favoriteChatIds = favoriteChatIds.value,
            chatCategoryMap = chatCategoryMap.value,
            chatPriorityMap = chatPriorityMap.value,
            locationProfile = resolvedLoc.effectiveProfile,
            nowMillis = nowMillis
        )

        val timeAndLocationLabel = "${com.example.voice.WakeWordRoutingEngine.getCurrentTimeContextLabel(nowMillis)} • ${resolvedLoc.displaySummary}"

        val overlayState = com.example.ui.components.PendingWakeActivationOverlayState(
            detectedWakePhrase = normalizedPhrase,
            preselectedTargetChat = preselectedTargetChat,
            contextualSuggestions = rankedSuggestions,
            timeContextLabel = timeAndLocationLabel,
            initialQuery = initialQuery,
            countdownSecondsTotal = 5,
            triggeredAtEpochMs = nowMillis
        )
        val executeDirectlyWithoutOverlay = routingDecision?.bypassConfirmationOverlay == true ||
            routingDecision?.shouldAutoOpenDirectly == true ||
            routingDecision?.routingSource == com.example.voice.WakeRoutingSource.SPECIFIC_WAKE_WORD ||
            routingDecision?.routingSource == com.example.voice.WakeRoutingSource.CATEGORY_MATCH ||
            (routingDecision?.matchedActionType != null &&
                routingDecision.matchedActionType != com.example.util.WakeWordActionType.OPEN_CHAT)

        _pendingWakeActivationOverlay.value = if (executeDirectlyWithoutOverlay) null else overlayState

        when (routingDecision?.matchedActionType) {
            com.example.util.WakeWordActionType.TOGGLE_QUIET_MODE -> {
                toggleQuietMode()
            }
            com.example.util.WakeWordActionType.OPEN_SEARCH -> {
                _currentScreen.value = com.example.Screen.History
            }
            com.example.util.WakeWordActionType.START_NEW_CHAT -> {
                val newTitle = routingDecision.newChatTitle?.takeIf { it.isNotBlank() } ?: "$normalizedPhrase Chat"
                val starter = initialQuery?.trim()?.takeIf { it.isNotBlank() } ?: routingDecision.starterPrompt
                viewModelScope.launch(Dispatchers.IO) {
                    val newId = repository.saveChat(
                        ChatSession(
                            title = newTitle,
                            wakeWord = normalizedPhrase,
                            systemInstruction = "You are Gemini, an intelligent and helpful AI assistant.",
                            isPersistent = true,
                            createdAt = System.currentTimeMillis(),
                            lastUpdatedAt = System.currentTimeMillis()
                        )
                    )
                    if (newId > 0L) {
                        syncChatToCloudIfSignedIn(newId)
                        withContext(Dispatchers.Main) {
                            openChat(newId)
                            if (!starter.isNullOrBlank()) {
                                sendMessage(chatId = newId, text = starter, triggeredByWakeWord = true)
                            }
                        }
                    }
                }
            }
            com.example.util.WakeWordActionType.SUMMARIZE_RECENT -> {
                selectChat(preselectedTargetChat.id)
                viewModelScope.launch(Dispatchers.IO) {
                    val msgs = messageRepository.getMessagesForChatSync(preselectedTargetChat.id)
                    _wakeConversationSummary.value = com.example.voice.WakeWordRoutingEngine.buildInstantWakeConversationSummary(
                        chat = preselectedTargetChat,
                        messages = msgs,
                        matchedWakeWord = normalizedPhrase,
                        routingSource = routingDecision.routingSource,
                        routingReason = routingDecision.routingReason
                    )
                }
            }
            com.example.util.WakeWordActionType.START_PROFILE_PROMPT -> {
                selectChat(preselectedTargetChat.id)
                val starter = initialQuery?.trim()?.takeIf { it.isNotBlank() } ?: routingDecision.starterPrompt
                if (!starter.isNullOrBlank()) {
                    sendMessage(chatId = preselectedTargetChat.id, text = starter, triggeredByWakeWord = true)
                }
            }
            else -> {
                if (executeDirectlyWithoutOverlay) {
                    selectChat(preselectedTargetChat.id)
                    val starter = initialQuery?.trim()?.takeIf { it.isNotBlank() } ?: routingDecision?.starterPrompt
                    if (!starter.isNullOrBlank()) {
                        sendMessage(chatId = preselectedTargetChat.id, text = starter, triggeredByWakeWord = true)
                    }
                }
            }
        }
        return overlayState
    }

    /**
     * Confirms a chat selection from the Contextual Wake-Word Suggestions Overlay
     * (either a tapped contextual suggestion or the pre-selected / default chat),
     * dismisses the overlay, and opens the chosen chat session.
     */
    fun confirmWakeActivationChatSelection(selectedChat: ChatSession) {
        val pendingState = _pendingWakeActivationOverlay.value
        _pendingWakeActivationOverlay.value = null
        selectChat(selectedChat.id)
        val query = pendingState?.initialQuery?.trim()?.takeIf { it.length >= 2 }
        if (query != null && !_isGenerating.value) {
            sendMessage(
                chatId = selectedChat.id,
                text = query,
                triggeredByWakeWord = true
            )
        }
    }

    fun dismissPendingWakeActivationOverlay() {
        _pendingWakeActivationOverlay.value = null
    }

    fun dismissWakeConversationSummary() {
        _wakeConversationSummary.value = null
    }

    fun generateWakeAiSummary() {
        val currentSummary = _wakeConversationSummary.value ?: return
        if (currentSummary.isGeneratingAiSummary) return
        _wakeConversationSummary.value = currentSummary.copy(isGeneratingAiSummary = true)
        viewModelScope.launch {
            try {
                val recentMessages = withContext(Dispatchers.IO) {
                    messageRepository.getMessagesForChatSync(currentSummary.chatId)
                        .filter { !it.isDeleted && it.content.isNotBlank() }
                        .takeLast(8)
                }
                if (recentMessages.isEmpty()) {
                    _wakeConversationSummary.value = currentSummary.copy(
                        aiExpandedSummary = "No recent messages in this conversation to summarize yet.",
                        isGeneratingAiSummary = false
                    )
                    return@launch
                }
                val transcriptBlock = recentMessages.joinToString("\n") { msg ->
                    val speaker = if (msg.sender.equals("user", ignoreCase = true)) "User" else "Gemini"
                    "$speaker: ${msg.content.take(260)}"
                }
                val prompt = "Provide a concise 2-sentence context recap of the following recent conversation so the user can immediately resume where they left off:\n\n$transcriptBlock"
                val responseBuilder = StringBuilder()
                geminiService.streamChatResponse(
                    context = getApplication(),
                    systemInstruction = "You are a concise conversation summarizer. Respond in at most 2 short sentences.",
                    history = emptyList(),
                    userPrompt = prompt,
                    requestAudio = false
                ).collect { chunk ->
                    responseBuilder.append(chunk)
                }
                val fallbackRecap = currentSummary.instantRecapBullets.joinToString(" ")
                val generated = responseBuilder.toString().trim().ifBlank {
                    fallbackRecap
                }
                _wakeConversationSummary.value = _wakeConversationSummary.value?.copy(
                    aiExpandedSummary = generated,
                    isGeneratingAiSummary = false
                )
            } catch (e: Exception) {
                val fallbackRecap = currentSummary.instantRecapBullets.joinToString(" ")
                _wakeConversationSummary.value = _wakeConversationSummary.value?.copy(
                    aiExpandedSummary = "Instant Recap: $fallbackRecap",
                    isGeneratingAiSummary = false
                )
            }
        }
    }

    fun toggleRelayServer(enabled: Boolean) {
        if (enabled) {
            localSyncServer.start(com.example.bridge.LocalSyncRelayServer.DEFAULT_PORT)
        } else {
            localSyncServer.stop()
        }
    }

    fun rotateRelaySessionToken(): String {
        return localSyncServer.regenerateSessionToken()
    }

    fun forceResetAndClearSystemHygiene(): com.example.util.HygieneResetResult {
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

    fun setChatCategoryAndTags(chatId: Long, category: String, tags: Set<String>) {
        if (chatId <= 0L) return
        val resolvedCategory = category.trim().ifBlank { "General" }
        viewModelScope.launch(Dispatchers.IO) {
            repository.updateChatCategory(chatId, resolvedCategory)
            val messageIds = messageRepository.getMessagesForChatSync(chatId).map { it.id }
            com.example.util.AppSettingsManager.applyCategoryToChatAndMessages(
                context = getApplication(),
                chatId = chatId,
                category = resolvedCategory,
                messageIds = messageIds
            )
            com.example.util.AppSettingsManager.setChatTags(getApplication(), chatId, tags)
            syncChatToCloudIfSignedIn(chatId)
        }
    }

    fun reassignChatAndMessagesCategory(chatId: Long, category: String) {
        if (chatId <= 0L) return
        val resolvedCategory = category.trim().ifBlank { "General" }
        viewModelScope.launch(Dispatchers.IO) {
            repository.updateChatCategory(chatId, resolvedCategory)
            val messageIds = messageRepository.getMessagesForChatSync(chatId).map { it.id }
            com.example.util.AppSettingsManager.applyCategoryToChatAndMessages(
                context = getApplication(),
                chatId = chatId,
                category = resolvedCategory,
                messageIds = messageIds
            )
            syncChatToCloudIfSignedIn(chatId)
        }
    }

    fun assignChatFolder(chatId: Long, folder: String) {
        reassignChatAndMessagesCategory(chatId, folder)
    }

    /**
     * Switches the active chat profile on HomeScreen (or in-app), setting [chatId] as the
     * primary wake-word profile and optionally opening the conversation immediately.
     */
    fun switchActiveChatProfile(chatId: Long, openChatScreen: Boolean = false) {
        if (chatId <= 0L) return
        setDefaultWakeChat(chatId)
        if (openChatScreen) {
            openChat(chatId)
        }
    }

    private val summaryGenerationInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    /**
     * Silent background trigger on [Dispatchers.IO]: when a chat has 2 or more messages
     * and no summary yet (`summary.isNullOrBlank()`), calls Gemini to generate a concise
     * 3–5 word summary of the conversation and persists it to Room.
     */
    fun maybeGenerateAutoSummaryForChat(
        chatId: Long,
        messagesOverride: List<ChatMessage>? = null
    ) {
        if (chatId <= 0L) return
        if (!summaryGenerationInFlight.add(chatId)) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val chat = repository.getChatByIdSync(chatId)
                    ?: allChats.value.firstOrNull { it.id == chatId }
                    ?: return@launch
                if (!chat.summary.isNullOrBlank()) return@launch

                val messages = (messagesOverride ?: messageRepository.getMessagesForChatSync(chatId))
                    .filter { !it.isDeleted && it.sanitizedTextContent.isNotBlank() }
                if (messages.size < 2) return@launch

                val generatedSummary = geminiService.generateConversationSummary(
                    messages = messages,
                    context = getApplication()
                )?.trim()
                if (!generatedSummary.isNullOrBlank()) {
                    repository.updateChatSummary(chatId, generatedSummary)
                    syncChatToCloudIfSignedIn(chatId)
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Throwable) {
                android.util.Log.w("MainViewModel", "Silent auto-summary generation skipped for chat $chatId: ${e.message}")
            } finally {
                summaryGenerationInFlight.remove(chatId)
            }
        }
    }

    // =========================================================================
    // Gemini's Infinite Adventure Engine — RPG State, Procedural Loot & Sentinel
    // =========================================================================

    /**
     * Generates a deterministic procedural [com.example.game.InventoryItem] using a seeded RNG
     * across fantasy and sci-fi item pools with weighted rarity colors.
     */
    fun generateProceduralLoot(seed: Long = System.currentTimeMillis()): com.example.game.InventoryItem {
        return com.example.game.AdventureEngine.generateProceduralLoot(seed)
    }

    /**
     * Generates procedural loot from [seed] and adds it directly to the active campaign inventory.
     */
    fun rollAndAddProceduralLoot(seed: Long = System.currentTimeMillis()): com.example.game.InventoryItem {
        val loot = generateProceduralLoot(seed)
        _adventureState.update { current ->
            val updatedList = current.inventory.toMutableList()
            val existingIdx = updatedList.indexOfFirst {
                it.id.equals(loot.id, ignoreCase = true) || it.name.equals(loot.name, ignoreCase = true)
            }
            if (existingIdx >= 0) {
                val existing = updatedList[existingIdx]
                updatedList[existingIdx] = existing.copy(quantity = existing.quantity + loot.quantity)
            } else {
                updatedList.add(0, loot)
            }
            current.copy(
                inventory = updatedList,
                statusBannerMessage = "Rolled ${loot.rarityLabel} Loot: ${loot.name} (x${loot.quantity})"
            )
        }
        persistCurrentAdventureStateAsync()
        return loot
    }

    /**
     * Reads plain text, Markdown (`.md`), JSON, or extracts readable text from attached PDF documents
     * to dynamically inject custom lore into the Gemini Adventure Engine system prompt context.
     */
    fun attachDocumentToAdventure(uri: Uri, mimeType: String? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val app = getApplication<Application>()
                val extractedLore = com.example.game.AdventureEngine.extractLoreFromDocument(
                    context = app,
                    uri = uri,
                    mimeType = mimeType
                )
                val fileName = resolveDisplayFileName(app, uri) ?: "lore_document.txt"
                if (extractedLore.isNotBlank()) {
                    _adventureState.update { current ->
                        val mergedLore = if (current.settings.loreContext.isBlank()) {
                            "--- [$fileName] ---\n$extractedLore"
                        } else {
                            "${current.settings.loreContext.trim()}\n\n--- [$fileName] ---\n$extractedLore"
                        }.take(16_000)
                        val updatedFiles = (current.attachedLoreFileNames + fileName).distinct()
                        current.copy(
                            isAdventureModeEnabled = true,
                            settings = current.settings.copy(loreContext = mergedLore),
                            attachedLoreFileNames = updatedFiles,
                            statusBannerMessage = "Injected lore from $fileName (${extractedLore.length} chars)"
                        )
                    }
                    persistCurrentAdventureStateSuspend()
                } else {
                    _adventureState.update { current ->
                        current.copy(statusBannerMessage = "Could not extract readable text from $fileName")
                    }
                }
            } catch (e: Exception) {
                _adventureState.update { current ->
                    current.copy(statusBannerMessage = "Lore import error: ${e.message ?: "unknown"}")
                }
            }
        }
    }

    private fun resolveDisplayFileName(context: android.content.Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0 && cursor.moveToFirst()) {
                    cursor.getString(nameIndex)
                } else null
            } ?: uri.lastPathSegment
        } catch (_: Exception) {
            uri.lastPathSegment
        }
    }

    fun loadAdventureStateForChat(chatId: Long) {
        if (chatId <= 0L) return
        val currentDrawerOpen = if (_adventureState.value.chatId == chatId) _adventureState.value.isDrawerOpen else false
        val currentTab = _adventureState.value.activeDrawerTab
        val currentSearchQuery = _adventureState.value.questSearchQuery
        viewModelScope.launch(Dispatchers.IO) {
            val savedEntity = runCatching { adventureGameDao.getStateForChatSync(chatId) }.getOrNull()
            val presetEntity = if (savedEntity == null) {
                runCatching {
                    adventureGameDao.getStateForChatSync(com.example.game.AdventureGameState.GLOBAL_PRESET_CHAT_ID)
                }.getOrNull()
            } else null
            val cachedHistory = runCatching {
                adventureGameDao.getQuestHistoryForChatSync(chatId)
            }.getOrDefault(emptyList())
            val isCurrentlyOnline = isAdventureNetworkOnline()
            val queueModeEnabled = offlineQuestQueueingEnabled.value

            val resolvedState = when {
                savedEntity != null -> savedEntity.toDomainState(
                    isDrawerOpen = currentDrawerOpen,
                    activeDrawerTab = currentTab,
                    unsavedPlaySeconds = 0L,
                    isOnline = isCurrentlyOnline,
                    offlineQueueingModeEnabled = queueModeEnabled,
                    questHistory = cachedHistory
                ).copy(questSearchQuery = currentSearchQuery)
                presetEntity != null -> presetEntity.copy(chatId = chatId).toDomainState(
                    isDrawerOpen = currentDrawerOpen,
                    activeDrawerTab = currentTab,
                    unsavedPlaySeconds = 0L,
                    isOnline = isCurrentlyOnline,
                    offlineQueueingModeEnabled = queueModeEnabled,
                    questHistory = cachedHistory
                ).copy(questSearchQuery = currentSearchQuery)
                else -> com.example.game.AdventureGameState(
                    chatId = chatId,
                    isDrawerOpen = currentDrawerOpen,
                    activeDrawerTab = currentTab,
                    questSearchQuery = currentSearchQuery,
                    isOnline = isCurrentlyOnline,
                    offlineQueueingModeEnabled = queueModeEnabled,
                    syncStatus = if (isCurrentlyOnline && !queueModeEnabled) {
                        com.example.game.AdventureSyncStatus.SYNCED
                    } else {
                        com.example.game.AdventureSyncStatus.PENDING_OFFLINE
                    },
                    questHistory = cachedHistory
                )
            }
            _adventureState.value = resolvedState
            ensureDailyChallengeQuest()
            startAdventureSaveSentinelTicker()
            observeAdventureNetworkSyncIfNeeded()
            runCatching {
                syncAdventurePlayerPresenceSuspend(_adventureState.value)
                com.example.game.PlayerPresenceCoordinator.startHeartbeatAndLobbySync(
                    context = getApplication()
                ) {
                    val snap = _adventureState.value
                    val activeId = snap.chatId.takeIf { it > 0L } ?: _currentChatId.value ?: 1L
                    val title = allChats.value.firstOrNull { it.id == activeId }?.title
                        ?: currentChat.value?.title
                        ?: "General Gemini"
                    snap to title
                }
            }
        }
    }

    private var adventureNetworkSyncJob: kotlinx.coroutines.Job? = null
    private var networkOnlineOverrideForTest: Boolean? = null

    internal fun setAdventureNetworkOnlineForTest(isOnline: Boolean?) {
        networkOnlineOverrideForTest = isOnline
        if (isOnline != null) {
            onAdventureConnectivityChanged(isOnline)
        }
    }

    private fun isAdventureNetworkOnline(): Boolean {
        return networkOnlineOverrideForTest ?: networkState.value.isConnected
    }

    private fun observeAdventureNetworkSyncIfNeeded() {
        if (adventureNetworkSyncJob?.isActive == true) return
        adventureNetworkSyncJob = viewModelScope.launch {
            networkState.collect { connState ->
                if (networkOnlineOverrideForTest == null) {
                    onAdventureConnectivityChanged(connState.isConnected)
                }
            }
        }
    }

    fun onAdventureConnectivityChanged(isOnline: Boolean) {
        val previousOnline = _adventureState.value.isOnline
        val queueModeEnabled = offlineQuestQueueingEnabled.value
        _adventureState.update { current ->
            val nextStatus = when {
                !isOnline || queueModeEnabled -> com.example.game.AdventureSyncStatus.PENDING_OFFLINE
                current.pendingOfflineSyncCount > 0 -> com.example.game.AdventureSyncStatus.SYNCING
                else -> com.example.game.AdventureSyncStatus.SYNCED
            }
            current.copy(
                isOnline = isOnline,
                offlineQueueingModeEnabled = queueModeEnabled,
                syncStatus = nextStatus
            )
        }
        if (isOnline && !queueModeEnabled && (!previousOnline || _adventureState.value.pendingOfflineSyncCount > 0)) {
            syncPendingOfflineAdventureQuests()
        }
    }

    /**
     * Flushes any queued offline quest changes (`syncStatus = 'PENDING_OFFLINE'`) from the local
     * Room cache (`adventure_game_states` and `adventure_quest_history`) and marks them `'SYNCED'`
     * when device connectivity returns.
     */
    fun syncPendingOfflineAdventureQuests() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val pendingStates = adventureGameDao.getPendingOfflineStatesSync()
                val pendingHistory = adventureGameDao.getPendingOfflineQuestHistorySync()
                val affectedChatIds = (
                    pendingStates.map { it.chatId } +
                        pendingHistory.map { it.chatId } +
                        listOfNotNull(_adventureState.value.chatId.takeIf { it > 0L })
                    ).distinct()

                for (cid in affectedChatIds) {
                    if (cid > 0L) {
                        adventureGameDao.markQuestHistorySyncedForChat(cid)
                        adventureGameDao.markStateSynced(cid)
                        syncChatToCloudIfSignedIn(cid)
                    }
                }
                adventureGameDao.markAllQuestHistorySynced()

                val activeChatId = _adventureState.value.chatId.takeIf { it > 0L } ?: _currentChatId.value ?: 1L
                val refreshedHistory = adventureGameDao.getQuestHistoryForChatSync(activeChatId)
                val syncedCount = pendingHistory.size.coerceAtLeast(_adventureState.value.pendingOfflineSyncCount)
                _adventureState.update { current ->
                    current.copy(
                        isOnline = isAdventureNetworkOnline(),
                        syncStatus = if (isAdventureNetworkOnline()) {
                            com.example.game.AdventureSyncStatus.SYNCED
                        } else {
                            com.example.game.AdventureSyncStatus.PENDING_OFFLINE
                        },
                        pendingOfflineSyncCount = 0,
                        questHistory = refreshedHistory,
                        statusBannerMessage = if (syncedCount > 0) {
                            "Synced $syncedCount queued offline quest update${if (syncedCount == 1) "" else "s"}"
                        } else {
                            current.statusBannerMessage
                        }
                    )
                }
                persistCurrentAdventureStateSuspend()
            }
        }
    }

    private fun recordQuestHistoryMutationAsync(
        quest: com.example.game.AdventureQuest,
        actionType: String
    ) {
        val online = isAdventureNetworkOnline()
        val queueModeEnabled = offlineQuestQueueingEnabled.value
        val shouldQueueInRoom = !online || queueModeEnabled
        val targetChatId = _adventureState.value.chatId.takeIf { it > 0L } ?: _currentChatId.value ?: 1L
        val syncTag = if (!shouldQueueInRoom) {
            com.example.game.AdventureSyncStatus.SYNCED.name
        } else {
            com.example.game.AdventureSyncStatus.PENDING_OFFLINE.name
        }
        val entry = com.example.game.AdventureQuestHistoryEntity(
            chatId = targetChatId,
            questId = quest.id,
            title = quest.title,
            description = quest.description,
            priority = quest.priority.name,
            isCompleted = quest.isCompleted,
            currentStep = quest.safeCurrentStep,
            totalSteps = quest.safeTotalSteps,
            xpReward = quest.xpReward,
            isDailyChallenge = quest.isDailyChallenge,
            actionType = actionType,
            syncStatus = syncTag,
            updatedAt = System.currentTimeMillis()
        )
        _adventureState.update { current ->
            val nextPending = if (!shouldQueueInRoom) current.pendingOfflineSyncCount else current.pendingOfflineSyncCount + 1
            current.copy(
                chatId = targetChatId,
                isOnline = online,
                offlineQueueingModeEnabled = queueModeEnabled,
                syncStatus = if (!shouldQueueInRoom && nextPending == 0) {
                    com.example.game.AdventureSyncStatus.SYNCED
                } else {
                    com.example.game.AdventureSyncStatus.PENDING_OFFLINE
                },
                pendingOfflineSyncCount = nextPending,
                questHistory = (listOf(entry) + current.questHistory).take(100)
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                adventureGameDao.insertQuestHistory(entry)
                persistCurrentAdventureStateSuspend()
                if (!shouldQueueInRoom && targetChatId > 0L) {
                    syncChatToCloudIfSignedIn(targetChatId)
                }
            }
        }
    }

    private fun startAdventureSaveSentinelTicker() {
        if (adventureSaveSentinelJob?.isActive == true) return
        adventureSaveSentinelJob = viewModelScope.launch {
            while (isActive) {
                kotlinx.coroutines.delay(1_000L)
                val current = _adventureState.value
                if (current.chatId > 0L && (current.isAdventureModeEnabled || current.isDrawerOpen)) {
                    incrementAdventurePlaySeconds(1L)
                }
            }
        }
    }

    internal fun advanceAdventurePlayTimerSecondsForTest(seconds: Long) {
        incrementAdventurePlaySeconds(seconds)
    }

    private fun incrementAdventurePlaySeconds(deltaSeconds: Long) {
        if (deltaSeconds <= 0L) return
        var shouldNotify = false
        var snapshotForNotification: com.example.game.AdventureGameState? = null
        _adventureState.update { current ->
            val nextSeconds = current.unsavedPlaySeconds + deltaSeconds
            val crossedThreshold =
                nextSeconds >= com.example.game.AdventureGameState.SAVE_SENTINEL_THRESHOLD_SECONDS &&
                    !current.isSaveSentinelAlertVisible
            val updated = current.copy(
                unsavedPlaySeconds = nextSeconds,
                isSaveSentinelAlertVisible = current.isSaveSentinelAlertVisible ||
                    nextSeconds >= com.example.game.AdventureGameState.SAVE_SENTINEL_THRESHOLD_SECONDS
            )
            if (crossedThreshold) {
                shouldNotify = true
                snapshotForNotification = updated
            }
            updated
        }
        if (shouldNotify && snapshotForNotification != null) {
            com.example.game.AdventureEngine.postSaveSentinelNotification(
                context = getApplication(),
                state = snapshotForNotification!!
            )
        }
    }

    fun openAdventureDrawer(tab: com.example.game.AdventureDrawerTab = _adventureState.value.activeDrawerTab) {
        val online = isAdventureNetworkOnline()
        val queueModeEnabled = offlineQuestQueueingEnabled.value
        _adventureState.update { current ->
            val effectiveChatId = current.chatId.takeIf { it > 0L } ?: _currentChatId.value ?: 1L
            current.copy(
                chatId = effectiveChatId,
                isDrawerOpen = true,
                activeDrawerTab = tab,
                isOnline = online,
                offlineQueueingModeEnabled = queueModeEnabled,
                syncStatus = if (online && !queueModeEnabled && current.pendingOfflineSyncCount == 0) {
                    com.example.game.AdventureSyncStatus.SYNCED
                } else {
                    com.example.game.AdventureSyncStatus.PENDING_OFFLINE
                }
            )
        }
        ensureDailyChallengeQuest()
        startAdventureSaveSentinelTicker()
        observeAdventureNetworkSyncIfNeeded()
    }

    fun closeAdventureDrawer() {
        _adventureState.update { current ->
            current.copy(isDrawerOpen = false)
        }
    }

    fun selectAdventureDrawerTab(tab: com.example.game.AdventureDrawerTab) {
        _adventureState.update { current ->
            current.copy(activeDrawerTab = tab)
        }
    }

    fun setAdventureModeEnabled(enabled: Boolean) {
        _adventureState.update { current ->
            current.copy(
                isAdventureModeEnabled = enabled,
                statusBannerMessage = if (enabled) {
                    "Adventure Mode ON — Game Master context active"
                } else {
                    "Adventure Mode paused"
                }
            )
        }
        persistCurrentAdventureStateAsync()
        if (enabled) {
            ensureDailyChallengeQuest()
            startAdventureSaveSentinelTicker()
            observeAdventureNetworkSyncIfNeeded()
        }
    }

    fun setAdventureDifficulty(difficulty: com.example.game.DifficultyLevel) {
        _adventureState.update { current ->
            current.copy(
                settings = current.settings.copy(difficulty = difficulty),
                statusBannerMessage = "Difficulty set to ${difficulty.displayName}"
            )
        }
        persistCurrentAdventureStateAsync()
    }

    fun setAdventureQuestFilter(filter: com.example.game.QuestFilterMode) {
        _adventureState.update { current ->
            current.copy(
                settings = current.settings.copy(questFilter = filter)
            )
        }
        persistCurrentAdventureStateAsync()
    }

    fun setAdventureQuestSearchQuery(query: String) {
        _adventureState.update { current ->
            current.copy(questSearchQuery = query)
        }
    }

    fun setAdventureQuestSortOrder(sortOrder: com.example.game.QuestSortOrder) {
        _adventureState.update { current ->
            current.copy(
                settings = current.settings.copy(questSortOrder = sortOrder),
                statusBannerMessage = "Sorted quests by ${sortOrder.displayName}"
            )
        }
        persistCurrentAdventureStateAsync()
    }

    fun setAdventureAutoSaveOnQuest(enabled: Boolean) {
        _adventureState.update { current ->
            current.copy(
                settings = current.settings.copy(autoSaveOnQuest = enabled)
            )
        }
        persistCurrentAdventureStateAsync()
    }

    fun setAdventureNotificationsEnabled(enabled: Boolean) {
        _adventureState.update { current ->
            current.copy(
                settings = current.settings.copy(notificationsEnabled = enabled)
            )
        }
        persistCurrentAdventureStateAsync()
    }

    fun updateAdventureLoreContext(loreContext: String) {
        _adventureState.update { current ->
            current.copy(
                settings = current.settings.copy(loreContext = loreContext)
            )
        }
        persistCurrentAdventureStateAsync()
    }

    fun updateAdventureCharacterProfile(name: String, characterClass: String) {
        _adventureState.update { current ->
            current.copy(
                characterName = name.ifBlank { "Aether Vanguard" },
                characterClass = characterClass.ifBlank { "Chrono-Wayfarer" }
            )
        }
        persistCurrentAdventureStateAsync()
    }

    fun updateAdventureCharacterPortrait(uri: Uri) {
        _adventureState.update { current ->
            current.copy(
                characterPortraitUri = uri.toString(),
                statusBannerMessage = "Updated character portrait"
            )
        }
        persistCurrentAdventureStateAsync()
    }

    /**
     * Generates or ensures today's unique "Quest of the Day" daily challenge exists in the quest list,
     * tailored to the user's recent chat titles, categories, message snippets, and voice command history.
     */
    fun ensureDailyChallengeQuest(
        dateKeyOverride: String? = null,
        interactionHistoryOverride: List<String>? = null
    ): com.example.game.AdventureQuest {
        val todayKey = dateKeyOverride ?: java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            .format(java.util.Date())
        val existingToday = _adventureState.value.quests.firstOrNull {
            it.isDailyChallenge && it.dailyDateKey == todayKey
        }
        if (existingToday != null && interactionHistoryOverride == null) {
            return existingToday
        }

        val interactionHistory = interactionHistoryOverride ?: buildList {
            currentChat.value?.title?.takeIf { it.isNotBlank() }?.let { add(it) }
            allChats.value.take(4).forEach { chat ->
                if (chat.title.isNotBlank()) add(chat.title)
            }
            chatCategoryMap.value.values.take(3).forEach { cat ->
                if (cat.isNotBlank()) add(cat)
            }
            rawCurrentMessages.value.takeLast(3).forEach { msg ->
                val snippet = msg.content.trim().take(36)
                if (snippet.isNotBlank()) add(snippet)
            }
            webLinkHistoryManager.voiceCommandEntries.value.take(3).forEach { vc ->
                if (vc.recognizedTranscript.isNotBlank()) add(vc.recognizedTranscript)
            }
        }

        val dailyQuest = com.example.game.AdventureEngine.generateDailyChallengeQuest(
            dateKey = todayKey,
            interactionHistory = interactionHistory
        )
        _adventureState.update { current ->
            val filteredOutOldDaily = current.quests.filterNot { it.isDailyChallenge && it.dailyDateKey == todayKey }
            current.copy(
                quests = listOf(dailyQuest) + filteredOutOldDaily,
                statusBannerMessage = "Daily Challenge Ready: ${dailyQuest.title}"
            )
        }
        com.example.game.AdventureEngine.playQuestAddedFeedback(getApplication())
        recordQuestHistoryMutationAsync(dailyQuest, "DAILY_GENERATED")
        return dailyQuest
    }

    /**
     * Advances a multi-step quest by [stepDelta] (default `+1`). When `currentStep` reaches `totalSteps`,
     * automatically marks the quest `Completed`, awards XP (plus guaranteed Rare+ loot if it is the
     * Daily Challenge), and triggers the celebratory chime + haptic feedback.
     */
    fun incrementAdventureQuestStep(questId: String, stepDelta: Int = 1) {
        if (stepDelta <= 0) return
        var newlyCompleted = false
        var completedDailyChallenge = false
        var mutatedQuest: com.example.game.AdventureQuest? = null
        _adventureState.update { current ->
            var xpDelta = 0
            var stepBanner: String? = current.statusBannerMessage
            val updatedQuests = current.quests.map { q ->
                if (q.id == questId && !q.isCompleted) {
                    val nextStep = (q.safeCurrentStep + stepDelta).coerceAtMost(q.safeTotalSteps)
                    val completedNow = nextStep >= q.safeTotalSteps
                    if (completedNow) {
                        newlyCompleted = true
                        if (q.isDailyChallenge) completedDailyChallenge = true
                        xpDelta += q.xpReward
                        stepBanner = "Quest Completed: ${q.title} (+${q.xpReward} XP)!"
                    } else {
                        stepBanner = "Progress Updated: ${q.title} (Step $nextStep/${q.safeTotalSteps} • ${((nextStep.toFloat() / q.safeTotalSteps) * 100).toInt()}%)"
                    }
                    q.copy(
                        currentStep = nextStep,
                        isCompleted = completedNow
                    ).also { mutatedQuest = it }
                } else {
                    q
                }
            }
            val updatedInventory = if (completedDailyChallenge) {
                val bonusLoot = com.example.game.AdventureEngine.generateGuaranteedRarePlusLoot(System.currentTimeMillis())
                stepBanner = "Daily Challenge Complete! +$xpDelta XP & ${bonusLoot.rarityLabel} ${bonusLoot.name}!"
                listOf(bonusLoot) + current.inventory
            } else {
                current.inventory
            }
            current.copy(
                quests = updatedQuests,
                inventory = updatedInventory,
                totalXp = (current.totalXp + xpDelta).coerceAtLeast(0),
                statusBannerMessage = stepBanner
            )
        }
        mutatedQuest?.let { q ->
            recordQuestHistoryMutationAsync(
                quest = q,
                actionType = if (newlyCompleted) "COMPLETED" else "STEP_UPDATED"
            )
        }
        if (newlyCompleted) {
            com.example.game.AdventureEngine.playQuestCompletedFeedback(getApplication())
            if (_adventureState.value.settings.autoSaveOnQuest) {
                saveAdventureGameManually(isAutoSave = true)
            } else if (mutatedQuest == null) {
                persistCurrentAdventureStateAsync()
            }
        } else if (mutatedQuest == null) {
            persistCurrentAdventureStateAsync()
        }
    }

    fun toggleAdventureQuestCompleted(questId: String) {
        var newlyCompleted = false
        var completedDailyChallenge = false
        var mutatedQuest: com.example.game.AdventureQuest? = null
        _adventureState.update { current ->
            var xpDelta = 0
            val updatedQuests = current.quests.map { q ->
                if (q.id == questId) {
                    val nextCompleted = !q.isCompleted
                    if (nextCompleted) {
                        newlyCompleted = true
                        if (q.isDailyChallenge) completedDailyChallenge = true
                        xpDelta += q.xpReward
                    } else {
                        xpDelta -= q.xpReward
                    }
                    q.copy(
                        isCompleted = nextCompleted,
                        currentStep = if (nextCompleted) q.safeTotalSteps else 0
                    ).also { mutatedQuest = it }
                } else {
                    q
                }
            }
            var bannerMsg = if (newlyCompleted) {
                "Quest Completed! Auto-saved campaign progress."
            } else {
                "Quest marked active."
            }
            val updatedInventory = if (completedDailyChallenge) {
                val bonusLoot = com.example.game.AdventureEngine.generateGuaranteedRarePlusLoot(System.currentTimeMillis())
                bannerMsg = "Daily Challenge Complete! Earned Bonus XP + ${bonusLoot.rarityLabel} ${bonusLoot.name}!"
                listOf(bonusLoot) + current.inventory
            } else {
                current.inventory
            }
            current.copy(
                quests = updatedQuests,
                inventory = updatedInventory,
                totalXp = (current.totalXp + xpDelta).coerceAtLeast(0),
                statusBannerMessage = bannerMsg
            )
        }
        mutatedQuest?.let { q ->
            recordQuestHistoryMutationAsync(
                quest = q,
                actionType = if (newlyCompleted) "COMPLETED" else "REACTIVATED"
            )
        }
        if (newlyCompleted) {
            com.example.game.AdventureEngine.playQuestCompletedFeedback(getApplication())
        }
        if (newlyCompleted && _adventureState.value.settings.autoSaveOnQuest) {
            saveAdventureGameManually(isAutoSave = true)
        } else if (mutatedQuest == null) {
            persistCurrentAdventureStateAsync()
        }
    }

    fun addCustomAdventureQuest(
        title: String,
        description: String,
        xpReward: Int = 200,
        totalSteps: Int = 1,
        priority: com.example.game.QuestPriority = com.example.game.QuestPriority.MEDIUM
    ) {
        if (title.isBlank()) return
        val now = System.currentTimeMillis()
        val newQuest = com.example.game.AdventureQuest(
            id = "quest_$now",
            title = title.trim(),
            description = description.trim().ifBlank { "Fulfill this campaign objective." },
            isCompleted = false,
            xpReward = xpReward.coerceAtLeast(25),
            currentStep = 0,
            totalSteps = totalSteps.coerceAtLeast(1),
            priority = priority,
            createdAt = now
        )
        _adventureState.update { current ->
            current.copy(
                quests = listOf(newQuest) + current.quests,
                statusBannerMessage = "Added Quest: ${newQuest.title}"
            )
        }
        com.example.game.AdventureEngine.playQuestAddedFeedback(getApplication())
        recordQuestHistoryMutationAsync(newQuest, "ADDED")
    }

    fun shareAdventureQuestProgressImage(
        context: android.content.Context = getApplication()
    ): java.io.File? {
        val exportedFile = com.example.game.AdventureEngine.shareQuestProgressSummaryImage(
            context = context,
            state = _adventureState.value
        )
        _adventureState.update { current ->
            current.copy(
                statusBannerMessage = if (exportedFile != null) {
                    "Exported Active Quest Summary Image (${exportedFile.name})"
                } else {
                    "Unable to export quest summary image"
                }
            )
        }
        return exportedFile
    }

    fun useOrInspectAdventureItem(item: com.example.game.InventoryItem) {
        val isConsumable = item.category.equals("Consumable", ignoreCase = true)
        _adventureState.update { current ->
            val updatedInventory = if (isConsumable) {
                current.inventory.mapNotNull { existing ->
                    if (existing.id == item.id) {
                        if (existing.quantity > 1) existing.copy(quantity = existing.quantity - 1) else null
                    } else existing
                }
            } else {
                current.inventory
            }
            current.copy(
                isAdventureModeEnabled = true,
                isDrawerOpen = false,
                inventory = updatedInventory,
                statusBannerMessage = if (isConsumable) {
                    "Used ${item.name}"
                } else {
                    "Inspecting ${item.name} in chat..."
                }
            )
        }
        persistCurrentAdventureStateAsync()
        val actionPrompt = if (isConsumable) {
            "[Adventure Action] I use my ${item.name} (${item.description}). How does this affect my current situation?"
        } else {
            "[Adventure Action] I inspect and equip my ${item.name} (${item.description}). What hidden details or tactical options does it reveal?"
        }
        sendMessage(text = actionPrompt, triggeredByWakeWord = false)
    }

    fun applyInlineAdventureEvents(events: List<com.example.game.AdventureInlineEvent>) {
        if (events.isEmpty()) return
        var questCompleted = false
        val hadQuestAdded = events.any { it is com.example.game.AdventureInlineEvent.QuestAdded }
        _adventureState.update { current ->
            val (updated, completedAny) = com.example.game.AdventureEngine.applyInlineEventsToState(current, events)
            questCompleted = completedAny
            updated
        }
        events.forEach { ev ->
            when (ev) {
                is com.example.game.AdventureInlineEvent.QuestAdded -> {
                    recordQuestHistoryMutationAsync(ev.quest, "ADDED")
                }
                is com.example.game.AdventureInlineEvent.QuestStepUpdated -> {
                    val matched = _adventureState.value.quests.firstOrNull {
                        it.id.equals(ev.questIdOrTitle, ignoreCase = true) ||
                            it.title.contains(ev.questIdOrTitle, ignoreCase = true)
                    }
                    if (matched != null) {
                        recordQuestHistoryMutationAsync(
                            quest = matched,
                            actionType = if (matched.isCompleted) "COMPLETED" else "STEP_UPDATED"
                        )
                    }
                }
                is com.example.game.AdventureInlineEvent.QuestCompleted -> {
                    val matched = _adventureState.value.quests.firstOrNull {
                        it.id.equals(ev.questIdOrTitle, ignoreCase = true) ||
                            it.title.contains(ev.questIdOrTitle, ignoreCase = true)
                    }
                    if (matched != null) {
                        recordQuestHistoryMutationAsync(matched, "COMPLETED")
                    }
                }
                is com.example.game.AdventureInlineEvent.CameraSplineTransition -> {
                    runCatching {
                        val appCtx = getApplication<Application>()
                        com.example.game.world3d.AdventureMultiplayerCache.getInstance(appCtx)
                            .applySplineKeyframes(ev.keyframes)
                        com.example.game.world3d.AdventureVideoStreamBridge.getInstance(appCtx)
                            .onInlineEventsResolved(
                                chatId = _adventureState.value.chatId.coerceAtLeast(1L),
                                events = listOf(ev),
                                biomeSummary = ev.environmentPrompt
                            )
                    }
                }
                is com.example.game.AdventureInlineEvent.WorldDeltaApplied -> {
                    runCatching {
                        val appCtx = getApplication<Application>()
                        com.example.game.world3d.AdventureVideoStreamBridge.getInstance(appCtx)
                            .onInlineEventsResolved(
                                chatId = _adventureState.value.chatId.coerceAtLeast(1L),
                                events = listOf(ev),
                                biomeSummary = ev.summary
                            )
                    }
                }
                else -> {}
            }
        }
        if (questCompleted) {
            com.example.game.AdventureEngine.playQuestCompletedFeedback(getApplication())
        } else if (hadQuestAdded) {
            com.example.game.AdventureEngine.playQuestAddedFeedback(getApplication())
        }
        if (questCompleted && _adventureState.value.settings.autoSaveOnQuest) {
            saveAdventureGameManually(isAutoSave = true)
        } else {
            persistCurrentAdventureStateAsync()
        }
    }

    fun saveAdventureGameManually(isAutoSave: Boolean = false) {
        val now = System.currentTimeMillis()
        val online = isAdventureNetworkOnline()
        val queueModeEnabled = offlineQuestQueueingEnabled.value
        val shouldQueueInRoom = !online || queueModeEnabled
        val targetChatId = (_adventureState.value.chatId.takeIf { it > 0L } ?: _currentChatId.value ?: 1L)
        _adventureState.update { current ->
            val nextPending = if (!shouldQueueInRoom) 0 else current.pendingOfflineSyncCount.coerceAtLeast(1)
            current.copy(
                chatId = targetChatId,
                unsavedPlaySeconds = 0L,
                lastSavedAt = now,
                isSaveSentinelAlertVisible = false,
                isOnline = online,
                offlineQueueingModeEnabled = queueModeEnabled,
                syncStatus = if (!shouldQueueInRoom) {
                    com.example.game.AdventureSyncStatus.SYNCED
                } else {
                    com.example.game.AdventureSyncStatus.PENDING_OFFLINE
                },
                pendingOfflineSyncCount = nextPending,
                statusBannerMessage = if (isAutoSave) {
                    if (!shouldQueueInRoom) "Auto-saved campaign on quest completion" else "Cached quest completion offline (queued for sync)"
                } else {
                    if (!shouldQueueInRoom) "Campaign saved locally & synced" else "Campaign cached offline & queued for sync"
                }
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            persistCurrentAdventureStateSuspend()
            if (!shouldQueueInRoom && targetChatId > 0L) {
                adventureGameDao.markQuestHistorySyncedForChat(targetChatId)
                adventureGameDao.markStateSynced(targetChatId)
                syncChatToCloudIfSignedIn(targetChatId)
            }
        }
    }

    fun saveAdventureGlobalPreset() {
        val now = System.currentTimeMillis()
        _adventureState.update { current ->
            current.copy(
                lastSavedAt = now,
                statusBannerMessage = "Saved current campaign as Global Preset"
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val presetEntity = _adventureState.value.toEntity(
                    targetChatId = com.example.game.AdventureGameState.GLOBAL_PRESET_CHAT_ID
                )
                adventureGameDao.upsertState(presetEntity)
            }
        }
    }

    fun loadAdventureGlobalPreset() {
        val activeChatId = _adventureState.value.chatId.takeIf { it > 0L } ?: _currentChatId.value ?: 1L
        viewModelScope.launch(Dispatchers.IO) {
            val preset = runCatching {
                adventureGameDao.getStateForChatSync(com.example.game.AdventureGameState.GLOBAL_PRESET_CHAT_ID)
            }.getOrNull()
            if (preset != null) {
                val cachedHistory = runCatching {
                    adventureGameDao.getQuestHistoryForChatSync(activeChatId)
                }.getOrDefault(emptyList())
                val restored = preset.copy(chatId = activeChatId).toDomainState(
                    isDrawerOpen = _adventureState.value.isDrawerOpen,
                    activeDrawerTab = _adventureState.value.activeDrawerTab,
                    unsavedPlaySeconds = 0L,
                    isOnline = isAdventureNetworkOnline(),
                    questHistory = cachedHistory
                ).copy(statusBannerMessage = "Loaded Global Campaign Preset")
                _adventureState.value = restored
                persistCurrentAdventureStateSuspend()
            } else {
                _adventureState.update { current ->
                    current.copy(statusBannerMessage = "No Global Preset saved yet — tap Save Preset first")
                }
            }
        }
    }

    fun dismissAdventureSaveSentinelAlert() {
        _adventureState.update { current ->
            current.copy(isSaveSentinelAlertVisible = false)
        }
    }

    fun dismissAdventureStatusBanner() {
        _adventureState.update { current ->
            current.copy(statusBannerMessage = null)
        }
    }

    private fun persistCurrentAdventureStateAsync() {
        viewModelScope.launch(Dispatchers.IO) {
            persistCurrentAdventureStateSuspend()
        }
    }

    private suspend fun persistCurrentAdventureStateSuspend() {
        runCatching {
            val snapshot = _adventureState.value
            val targetChatId = snapshot.chatId.takeIf { it > 0L } ?: _currentChatId.value ?: 1L
            adventureGameDao.upsertState(snapshot.toEntity(targetChatId = targetChatId))
            syncAdventurePlayerPresenceSuspend(snapshot)
        }
    }

    /**
     * Synchronizes the local player's RPG progression (`level`, `completedQuestCount`), active chat
     * context (`currentActiveChatTitle`), and `isStealthMode` with Room (`player_presence_cache`)
     * and Firestore (`presence/{uid}`).
     */
    suspend fun syncAdventurePlayerPresenceSuspend(
        state: com.example.game.AdventureGameState = _adventureState.value,
        overrideStealthMode: Boolean? = null,
        nowEpochMs: Long = System.currentTimeMillis()
    ): com.example.game.PlayerPresence {
        val activeChatId = state.chatId.takeIf { it > 0L } ?: _currentChatId.value ?: 1L
        val activeChatTitle = allChats.value.firstOrNull { it.id == activeChatId }?.title
            ?: currentChat.value?.title
            ?: "General Gemini"
        val stealth = overrideStealthMode
            ?: com.example.util.AppSettingsManager.isStealthModeEnabled(getApplication())

        val syncedPresence = com.example.game.PlayerPresenceCoordinator.syncLocalPresence(
            context = getApplication(),
            adventureState = state.copy(isStealthMode = stealth),
            activeChatTitle = activeChatTitle,
            isAppInForeground = true,
            overrideStealthMode = stealth,
            nowEpochMs = nowEpochMs
        )
        val party = com.example.game.PlayerPresenceCoordinator.partyPresenceList.value
        _adventureState.update { current ->
            current.copy(
                isStealthMode = stealth,
                localPresence = syncedPresence,
                partyPresences = party
            )
        }
        return syncedPresence
    }

    fun setAdventureStealthMode(enabled: Boolean): Boolean {
        val updated = com.example.util.AppSettingsManager.setStealthModeEnabled(getApplication(), enabled)
        _adventureState.update { current ->
            val nextPresence = current.localPresence?.copy(isStealthMode = updated)?.enforceStealthPrivacy()
            current.copy(
                isStealthMode = updated,
                localPresence = nextPresence,
                statusBannerMessage = if (updated) {
                    "Stealth Mode ON — Appearing Offline in Party Presence"
                } else {
                    "Stealth Mode OFF — Live Party Presence Resumed"
                }
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            syncAdventurePlayerPresenceSuspend(overrideStealthMode = updated)
        }
        return updated
    }

    fun toggleAdventureStealthMode(): Boolean {
        val current = com.example.util.AppSettingsManager.isStealthModeEnabled(getApplication())
        return setAdventureStealthMode(!current)
    }

    // =========================================================================
    // Deep Search in Chat History + Search History Chips
    // =========================================================================

    private val _deepSearchMatchedChatIds = MutableStateFlow<Set<Long>>(emptySet())
    val deepSearchMatchedChatIds: StateFlow<Set<Long>> = _deepSearchMatchedChatIds.asStateFlow()

    private val _deepSearchMessageSnippets = MutableStateFlow<Map<Long, String>>(emptyMap())
    val deepSearchMessageSnippets: StateFlow<Map<Long, String>> = _deepSearchMessageSnippets.asStateFlow()

    val searchHistory: StateFlow<List<String>> = com.example.util.AppSettingsManager.searchHistory

    private var deepSearchJob: kotlinx.coroutines.Job? = null

    fun updateHomeSearchQuery(query: String) {
        _homeSearchQuery.value = query
        deepSearchJob?.cancel()
        val clean = query.trim()
        if (clean.isBlank()) {
            _deepSearchMatchedChatIds.value = emptySet()
            _deepSearchMessageSnippets.value = emptyMap()
            return
        }
        deepSearchJob = viewModelScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(120L)
            val matchedIds = repository.searchChatIdsByMessageContent(clean)
            val matchedMsgs = repository.searchMessagesByContent(clean)
            val snippetMap = LinkedHashMap<Long, String>()
            for (msg in matchedMsgs) {
                if (!snippetMap.containsKey(msg.chatId)) {
                    snippetMap[msg.chatId] = msg.sanitizedTextContent.take(120)
                }
            }
            _deepSearchMatchedChatIds.value = matchedIds + snippetMap.keys
            _deepSearchMessageSnippets.value = snippetMap
        }
    }

    fun recordSearchQuery(query: String) {
        val clean = query.trim()
        if (clean.length >= 2) {
            com.example.util.AppSettingsManager.addSearchHistoryQuery(getApplication(), clean)
        }
    }

    fun recordSearchQueryToHistory(query: String) = recordSearchQuery(query)

    fun selectSearchHistoryQuery(query: String) {
        val clean = query.trim()
        updateHomeSearchQuery(clean)
        recordSearchQuery(clean)
    }

    fun removeSearchHistoryItem(query: String) {
        com.example.util.AppSettingsManager.removeSearchHistoryQuery(getApplication(), query)
    }

    fun removeSearchHistoryQuery(query: String) = removeSearchHistoryItem(query)

    fun clearSearchHistory() {
        com.example.util.AppSettingsManager.clearSearchHistory(getApplication())
    }

    // =========================================================================
    // Contextual Reminders Within Chats
    // =========================================================================

    val allReminders: StateFlow<List<com.example.reminder.ChatReminder>> =
        com.example.reminder.ContextualReminderManager.allReminders

    private val _pendingReminderCandidate = MutableStateFlow<com.example.reminder.ReminderCandidate?>(null)
    val pendingReminderCandidate: StateFlow<com.example.reminder.ReminderCandidate?> =
        _pendingReminderCandidate.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { com.example.reminder.ContextualReminderManager.initialize(application) }
            runCatching { com.example.util.AppSettingsManager.getSearchHistory(application) }
            runCatching { com.example.util.AppSettingsManager.getDefaultWakeRoutingMode(application) }
            runCatching { com.example.util.AppSettingsManager.getLastActiveChatId(application) }
            runCatching { com.example.util.AppSettingsManager.getDesignatedWakeFavoriteChatId(application) }
            while (true) {
                kotlinx.coroutines.delay(15_000L)
                com.example.reminder.ContextualReminderManager.evaluateAndFireDueReminders(
                    context = getApplication(),
                    onVoiceAnnouncement = { dueReminder ->
                        if (_isAutoSpeakEnabled.value) {
                            textToSpeechManager.speak(
                                text = "Reminder for ${dueReminder.chatTitle}: ${dueReminder.taskText}"
                            )
                        }
                    }
                )
            }
        }
    }

    fun detectContextualReminderInMessage(chatId: Long, text: String) {
        val targetId = if (chatId > 0L) chatId else (_currentChatId.value ?: 0L)
        if (targetId <= 0L) return
        val chatTitle = allChats.value.firstOrNull { it.id == targetId }?.title
            ?: currentChat.value?.title
            ?: "Chat #$targetId"
        val candidate = com.example.reminder.ContextualReminderManager.parseReminderCandidate(
            text = text,
            chatId = targetId,
            chatTitle = chatTitle
        )
        if (candidate != null) {
            _pendingReminderCandidate.value = candidate
        }
    }

    fun confirmPendingReminderCandidate(explicitCandidate: com.example.reminder.ReminderCandidate? = null) {
        val candidate = explicitCandidate ?: _pendingReminderCandidate.value ?: return
        _pendingReminderCandidate.value = null
        viewModelScope.launch(Dispatchers.IO) {
            val saved = com.example.reminder.ContextualReminderManager.confirmCandidateReminder(
                context = getApplication(),
                candidate = candidate
            )
            showMainThreadToast("Reminder set for ${saved.formattedDueLabel}: \"${saved.taskText}\"")
        }
    }

    fun dismissPendingReminderCandidate() {
        _pendingReminderCandidate.value = null
    }

    fun addChatReminder(chatId: Long, taskText: String, triggerAtEpochMs: Long) {
        val clean = taskText.trim()
        if (clean.isBlank() || chatId <= 0L) return
        val chatTitle = allChats.value.firstOrNull { it.id == chatId }?.title
            ?: currentChat.value?.title
            ?: "Chat #$chatId"
        viewModelScope.launch(Dispatchers.IO) {
            val saved = com.example.reminder.ContextualReminderManager.addCustomReminder(
                context = getApplication(),
                chatId = chatId,
                chatTitle = chatTitle,
                taskText = clean,
                triggerAtEpochMs = triggerAtEpochMs
            )
            showMainThreadToast("Reminder added for ${saved.formattedDueLabel}")
        }
    }

    fun completeChatReminder(reminderId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            com.example.reminder.ContextualReminderManager.completeReminder(getApplication(), reminderId)
        }
    }

    fun completeReminder(reminderId: String) = completeChatReminder(reminderId)

    fun deleteChatReminder(reminderId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            com.example.reminder.ContextualReminderManager.deleteReminder(getApplication(), reminderId)
        }
    }

    fun deleteReminder(reminderId: String) = deleteChatReminder(reminderId)

    // =========================================================================
    // Wake Word Customization (Predefined Presets & Custom PCM Template Training)
    // =========================================================================

    val predefinedWakeWords: List<String> = com.example.voice.LocalKeywordSpotterEngine.PREDEFINED_WAKE_WORDS

    private val _isTrainingCustomWakeTemplate = MutableStateFlow(false)
    val isTrainingCustomWakeTemplate: StateFlow<Boolean> = _isTrainingCustomWakeTemplate.asStateFlow()

    private val _customWakeTemplateStatusMessage = MutableStateFlow<String?>(null)
    val customWakeTemplateStatusMessage: StateFlow<String?> = _customWakeTemplateStatusMessage.asStateFlow()

    fun selectPredefinedWakeWord(phrase: String) {
        val clean = phrase.trim().ifBlank { "Hey Gemini" }
        saveCustomWakeWordToPrefs(clean)
        com.example.voice.LocalKeywordSpotterEngine.syncConfiguration(
            customWakePhrase = clean,
            sensitivityThreshold = _wakeWordSensitivity.value,
            targetChatId = _currentChatId.value
        )
        _customWakeTemplateStatusMessage.value = "Active wake word set to \"$clean\"."
    }

    fun trainCustomWakeWordTemplate(phrase: String, pcmBytes: ByteArray? = null) {
        val clean = phrase.trim().ifBlank { customWakeWordPhrase.value.ifBlank { "Hey Gemini" } }
        saveCustomWakeWordToPrefs(clean)
        _isTrainingCustomWakeTemplate.value = true
        viewModelScope.launch(Dispatchers.IO) {
            val effectivePcm = if (pcmBytes != null && pcmBytes.isNotEmpty()) {
                pcmBytes
            } else {
                val samples = repository.getAllWakeWordSamples()
                val latestFile = samples.lastOrNull()?.filePath?.let { java.io.File(it) }
                if (latestFile != null && latestFile.exists()) {
                    runCatching { latestFile.readBytes() }.getOrDefault(ByteArray(3200) { (it % 97).toByte() })
                } else {
                    ByteArray(3200) { ((it * 31 + clean.hashCode()) and 0x7F).toByte() }
                }
            }
            com.example.voice.LocalKeywordSpotterEngine.registerCustomWakeWordTemplate(clean, effectivePcm)
            com.example.voice.LocalKeywordSpotterEngine.syncConfiguration(
                customWakePhrase = clean,
                sensitivityThreshold = _wakeWordSensitivity.value,
                targetChatId = _currentChatId.value
            )
            _isTrainingCustomWakeTemplate.value = false
            _customWakeTemplateStatusMessage.value =
                "Custom PCM audio template trained for \"$clean\" (${effectivePcm.size} bytes)."
            showMainThreadToast("Trained custom PCM wake-word template for \"$clean\"")
        }
    }

    // =========================================================================
    // Smart Chat Routing on Wake ("Default Chat on Wake") & Location Status
    // =========================================================================

    val defaultWakeRoutingMode: StateFlow<com.example.util.DefaultWakeChatRoutingMode> =
        com.example.util.AppSettingsManager.defaultWakeRoutingMode

    val designatedWakeFavoriteChatId: StateFlow<Long> =
        com.example.util.AppSettingsManager.designatedWakeFavoriteChatId

    fun setDefaultWakeRoutingMode(mode: com.example.util.DefaultWakeChatRoutingMode) {
        com.example.util.AppSettingsManager.setDefaultWakeRoutingMode(getApplication(), mode)
    }

    fun setDesignatedWakeFavoriteChatId(chatId: Long?) {
        if (chatId != null && chatId > 0L) {
            com.example.util.AppSettingsManager.setDesignatedWakeFavoriteChatId(getApplication(), chatId)
        }
    }

    private val _locationPermissionState = MutableStateFlow(
        com.example.voice.PermissionGuard.checkLocationPermissionState(application)
    )
    val locationPermissionState: StateFlow<com.example.voice.PermissionGuard.LocationPermissionState> =
        _locationPermissionState.asStateFlow()

    fun refreshLocationPermissionState(): com.example.voice.PermissionGuard.LocationPermissionState {
        val current = com.example.voice.PermissionGuard.checkLocationPermissionState(getApplication())
        _locationPermissionState.value = current
        return current
    }

    override fun onCleared() {
        super.onCleared()
        if (isExoPlayerInitialized) {
            runCatching { exoPlayer.release() }
        }
        deepSearchJob?.cancel()
        adventureSaveSentinelJob?.cancel()
        timerTickerJob?.cancel()
        destroySpeechRecognizerInternal()
        localSyncServer.stop()
        nexusBridgeClient.unbind()
        if (isWakeWordManagerInitialized) {
            wakeWordManager.destroy()
        }
        audioRecorder.release()
        snippetPlayer.release()
        if (isStreamingVoicePlayerInitialized) {
            streamingVoicePlayer.release()
        }
        if (isTextToSpeechManagerInitialized) {
            textToSpeechManager.shutdown()
        }
        if (isScreenshotWatcherInitialized) {
            screenshotWatcher.stopWatching()
        }
        networkStatusTracker.stopTracking()
        activeGenerationJob?.cancel()
    }
}
