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
import com.example.util.AppSettingsManager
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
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

data class RestoredPromptBuffer(
    val eventId: Long = System.nanoTime(),
    val text: String,
    val selectionStart: Int,
    val selectionEnd: Int
)

data class PendingTurnEntry(
    val clientKey: Long,
    val message: ChatMessage,
    val confirmedId: Long? = null
)

object ChatMessageTimelineMerger {
    fun merge(
        chatId: Long?,
        roomMessages: List<ChatMessage>,
        pendingByChat: Map<Long, List<PendingTurnEntry>>
    ): List<ChatMessage> {
        if (chatId == null || chatId <= 0L) return emptyList()
        val pending = pendingByChat[chatId].orEmpty()
        if (pending.isEmpty()) return roomMessages
        val roomIds = roomMessages.mapTo(HashSet(roomMessages.size.coerceAtLeast(1))) { it.id }
        val extras = pending.mapNotNull { entry ->
            if (entry.confirmedId != null && entry.confirmedId in roomIds) {
                null
            } else {
                entry.message
            }
        }
        if (extras.isEmpty()) return roomMessages
        return (roomMessages + extras)
            .distinctBy { it.id }
            .sortedWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })
    }
}

data class AttachmentPayload(
    val uri: Uri,
    val fileName: String,
    val mimeType: String,
    val bytes: ByteArray,
    val sizeBytes: Long,
    val additionalParts: List<Pair<ByteArray, String>> = emptyList(),
    val summaryNote: String? = null,
    val isPreExtractedUtf8Text: Boolean = false
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as AttachmentPayload
        if (uri != other.uri) return false
        if (fileName != other.fileName) return false
        if (mimeType != other.mimeType) return false
        if (!bytes.contentEquals(other.bytes)) return false
        if (sizeBytes != other.sizeBytes) return false
        if (summaryNote != other.summaryNote) return false
        if (isPreExtractedUtf8Text != other.isPreExtractedUtf8Text) return false
        if (additionalParts.size != other.additionalParts.size) return false
        for (i in additionalParts.indices) {
            val a = additionalParts[i]
            val b = other.additionalParts[i]
            if (a.second != b.second || !a.first.contentEquals(b.first)) return false
        }
        return true
    }

    override fun hashCode(): Int {
        var result = uri.hashCode()
        result = 31 * result + fileName.hashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + bytes.contentHashCode()
        result = 31 * result + sizeBytes.hashCode()
        result = 31 * result + (summaryNote?.hashCode() ?: 0)
        result = 31 * result + isPreExtractedUtf8Text.hashCode()
        result = 31 * result + additionalParts.sumOf { it.second.hashCode() + it.first.contentHashCode() }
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

        internal val BUILT_IN_DEFAULT_WAKE_PHRASES = setOf(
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
    var isDatabaseInitializedOnMainThread: Boolean = false
        private set

    @Volatile
    var isGeminiServiceInitialized: Boolean = false
        private set

    @Volatile
    var isFirebaseSyncInitialized: Boolean = false
        private set

    internal val database: AppDatabase by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        isDatabaseInitialized = true
        isDatabaseInitializedOnMainThread =
            android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
        com.example.data.model.MessagePayloadOffloadManager.initialize(application)
        AppDatabase.getDatabase(application, viewModelScope)
    }
    val chatRepository: ChatRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        com.example.data.model.MessagePayloadOffloadManager.initialize(application)
        ChatRepository(database.chatDao(), database.messageDao())
    }
    val repository: ChatRepository
        get() = chatRepository
    val messageRepository: MessageRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        com.example.data.model.MessagePayloadOffloadManager.initialize(application)
        MessageRepository(database.messageDao(), database.chatDao())
    }
    val wakeWordRepository: WakeWordRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        WakeWordRepository(database.wakeWordDao(), database.chatDao())
    }
    val googleTasksRepository: com.example.tasks.GoogleTasksRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        com.example.tasks.GoogleTasksRepository.getInstance(application)
    }
    val adventureGameDao: com.example.game.AdventureGameDao by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        database.adventureGameDao()
    }
    internal val _adventureState = MutableStateFlow(com.example.game.AdventureGameState())
    val adventureState: StateFlow<com.example.game.AdventureGameState> = _adventureState.asStateFlow()
    internal var adventureSaveSentinelJob: kotlinx.coroutines.Job? = null
    val firebaseSyncRepository: FirebaseSyncRepository? by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        isFirebaseSyncInitialized = true
        try {
            FirebaseSyncRepository(application)
        } catch (_: Throwable) {
            null
        }
    }
    @Volatile
    internal var isWakeWordManagerInitialized: Boolean = false
    val wakeWordManager: WakeWordManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        isWakeWordManagerInitialized = true
        WakeWordManager(application)
    }
    @Volatile
    internal var isStreamingVoicePlayerInitialized: Boolean = false
    val streamingVoicePlayer: com.example.voice.StreamingVoicePlayer by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        isStreamingVoicePlayerInitialized = true
        com.example.voice.StreamingVoicePlayer(scope = viewModelScope).apply {
            attachContext(application)
            setVolume(_assistantVoiceVolume.value)
            setPlaybackPitch(com.example.util.AppSettingsManager.getTtsSpeechPitch(application))
            onPlaybackCompleted = {
                _isOrionPlaybackActive.value = false
                speechRecognitionCoordinator.unlockTurnProcessingForRearm("orion_playback_completed")
                completeVoiceTurnAndRearmIfIdle("post_orion_hands_free_rearm")
            }
            viewModelScope.launch {
                isPlaying.collect { playing ->
                    _isOrionPlaybackActive.value = playing
                }
            }
        }
    }
    @Volatile
    internal var isTextToSpeechManagerInitialized: Boolean = false
    val textToSpeechManager: com.example.voice.TextToSpeechManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        isTextToSpeechManagerInitialized = true
        com.example.voice.TextToSpeechManager(
            context = application,
            scope = viewModelScope,
            onPlaybackStarted = {
                com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("tts_speaking")
                releaseMicAndAudioFocusForWakeHandoffAndTts("tts_speaking", enterProcessing = false)
            },
            onTurnUnlockBeforeRearm = {
                speechRecognitionCoordinator.unlockTurnProcessingForRearm("pre_tts_200ms_rearm_unlock")
            },
            isHandsFreeLoopExpected = {
                _isHandsFreeActive.value && !lowPowerModeEnabled.value && !_isSleepMode.value
            },
            onPlaybackSettledAndReadyToListen = {
                _isTtsPlaybackActive.value = false
                completeVoiceTurnAndRearmIfIdle("post_tts_hands_free_wake_rearm")
            },
            onBargeInStopped = {
                _isTtsPlaybackActive.value = false
                speechRecognitionCoordinator.unlockTurnProcessingForRearm("tts_barge_in_stopped")
                completeVoiceTurnAndRearmIfIdle("tts_barge_in_stopped")
            }
        ).also { instance ->
            viewModelScope.launch {
                instance.isSpeaking.collect { speaking ->
                    _isTtsPlaybackActive.value = speaking
                }
            }
        }
    }

    val isTtsSpeaking: StateFlow<Boolean>
        get() = textToSpeechManager.isSpeaking
    @Volatile
    internal var isProximityGestureControllerInitialized: Boolean = false
    val proximityGestureController: com.example.voice.ProximityGestureController by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        isProximityGestureControllerInitialized = true
        com.example.voice.ProximityGestureController(
            context = getApplication(),
            onProximityMuteTriggered = {
                muteAssistantImmediatelyByProximityGesture()
            }
        )
    }
    internal var postWakeListeningTimeoutJob: Job? = null
    val chromeBridge: ChromeAppBridge by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ChromeAppBridge(application)
    }
    @Volatile
    internal var isBufferManagerInitialized: Boolean = false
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
    internal val defaultGeminiService: GeminiService by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        isGeminiServiceInitialized = true
        GeminiService()
    }
    internal val geminiService: GeminiService
        get() = geminiServiceOverrideForTest ?: defaultGeminiService

    internal val _currentUserUid = MutableStateFlow<String?>(null)
    val currentUserUid: StateFlow<String?> = _currentUserUid.asStateFlow()

    internal val _currentUserEmail = MutableStateFlow<String?>(null)
    val currentUserEmail: StateFlow<String?> = _currentUserEmail.asStateFlow()

    internal val _currentUserDisplayName = MutableStateFlow<String?>(null)
    val currentUserDisplayName: StateFlow<String?> = _currentUserDisplayName.asStateFlow()

    internal val _cloudSyncStatus = MutableStateFlow("Sign in to enable Cloud Firestore sync")
    val cloudSyncStatus: StateFlow<String> = _cloudSyncStatus.asStateFlow()

    internal val _cloudBackupChats = MutableStateFlow<List<com.example.data.firebase.FirestoreChatDoc>>(emptyList())
    val cloudBackupChats: StateFlow<List<com.example.data.firebase.FirestoreChatDoc>> = _cloudBackupChats.asStateFlow()

    internal val _cloudBackupMessages = MutableStateFlow<List<com.example.data.firebase.FirestoreMessageDoc>>(emptyList())
    val cloudBackupMessages: StateFlow<List<com.example.data.firebase.FirestoreMessageDoc>> = _cloudBackupMessages.asStateFlow()

    internal val _cloudBackupWakeWords = MutableStateFlow<List<com.example.data.firebase.FirestoreWakeWordDoc>>(emptyList())
    val cloudBackupWakeWords: StateFlow<List<com.example.data.firebase.FirestoreWakeWordDoc>> = _cloudBackupWakeWords.asStateFlow()

    internal val _isCloudOperationInProgress = MutableStateFlow(false)
    val isCloudOperationInProgress: StateFlow<Boolean> = _isCloudOperationInProgress.asStateFlow()

    internal val _cloudVaultStatusMessage = MutableStateFlow<String?>(null)
    val cloudVaultStatusMessage: StateFlow<String?> = _cloudVaultStatusMessage.asStateFlow()

    internal var cloudSyncJob: Job? = null

    internal val _isCloudSyncFlushing = MutableStateFlow(false)
    val isCloudSyncFlushing: StateFlow<Boolean> = _isCloudSyncFlushing.asStateFlow()

    internal val _lastCloudSyncStatus = MutableStateFlow<String?>(null)
    val lastCloudSyncStatus: StateFlow<String?> = _lastCloudSyncStatus.asStateFlow()

    internal val appPrefs = application.getSharedPreferences("gemini_wake_settings", android.content.Context.MODE_PRIVATE)
    internal val localSettingsBootSnapshot = com.example.util.LocalSettingsAndVoiceStore.ensureLoadedSynchronously(application)

    internal val initialVoiceMode = try {
        val saved = localSettingsBootSnapshot.voiceEngineMode.ifBlank {
            appPrefs.getString("voice_engine_mode", com.example.voice.VoiceEngineMode.GEMINI_ORION.name)
        }
        com.example.voice.VoiceEngineMode.valueOf(saved ?: com.example.voice.VoiceEngineMode.GEMINI_ORION.name)
    } catch (_: Exception) {
        com.example.voice.VoiceEngineMode.GEMINI_ORION
    }
    internal val _voiceEngineMode = MutableStateFlow(initialVoiceMode)
    val voiceEngineMode: StateFlow<com.example.voice.VoiceEngineMode> = _voiceEngineMode.asStateFlow()
    val isOrionVoicePlaying: StateFlow<Boolean>
        get() = streamingVoicePlayer.isPlaying

    internal val initialSelectedVoice = localSettingsBootSnapshot.selectedNeuralVoiceProfile.ifBlank {
        appPrefs.getString("selected_voice", "Fenrir") ?: "Fenrir"
    }
    internal val _selectedVoice = MutableStateFlow(initialSelectedVoice)
    val selectedVoice: StateFlow<String> = _selectedVoice.asStateFlow()

    internal val initialAppTheme = try {
        val saved = appPrefs.getString("app_theme", null)
        if (!saved.isNullOrBlank()) {
            AppTheme.valueOf(saved)
        } else {
            AppSettingsManager.getGlobalAppTheme(application)
        }
    } catch (_: Exception) {
        AppTheme.SYSTEM
    }
    internal val _appTheme = MutableStateFlow(initialAppTheme)
    val appTheme: StateFlow<AppTheme> = _appTheme.asStateFlow()

    val appColorPalette: StateFlow<com.example.ui.theme.AppColorPalette>
        get() = AppSettingsManager.appColorPalette

    val geminiRepository: com.example.ai.GeminiRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        com.example.ai.GeminiRepository.getInstance()
    }

    internal val _currentlyPlayingMessageId = MutableStateFlow<Long?>(null)
    val currentlyPlayingMessageId: StateFlow<Long?> = _currentlyPlayingMessageId.asStateFlow()

    internal val _isAudioTrackPlaying = MutableStateFlow(false)
    val isAudioTrackPlaying: StateFlow<Boolean> = _isAudioTrackPlaying.asStateFlow()

    internal val _playbackProgress = MutableStateFlow(0f)
    val playbackProgress: StateFlow<Float> = _playbackProgress.asStateFlow()

    internal val _currentPositionMs = MutableStateFlow(0L)
    val currentPositionMs: StateFlow<Long> = _currentPositionMs.asStateFlow()

    internal val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    internal val _isAudioMuted = MutableStateFlow(false)
    val isAudioMuted: StateFlow<Boolean> = _isAudioMuted.asStateFlow()

    internal val _playbackSpeed = MutableStateFlow(1.0f)
    val playbackSpeed: StateFlow<Float> = _playbackSpeed.asStateFlow()

    @Volatile
    internal var activeExoPlaybackLeaseToken: Long = 0L

    @Volatile
    internal var isHandsFreePausedForUserPlayback: Boolean = false

    internal fun releaseExoPlaybackLease(reason: String) {
        val token = activeExoPlaybackLeaseToken
        if (token > 0L) {
            activeExoPlaybackLeaseToken = 0L
            com.example.voice.AudioStateMediator.releaseUserPlaybackSession(token, reason)
        }
    }

    @Volatile
    internal var isExoPlayerInitialized: Boolean = false
    internal val exoPlayer: ExoPlayer by lazy {
        isExoPlayerInitialized = true
        ExoPlayer.Builder(application).build().apply {
            runCatching {
                setPreferredAudioDevice(com.example.voice.AudioRouteMonitor.resolvePreferredOutputDevice(application))
            }
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(playing: Boolean) {
                    _isAudioTrackPlaying.value = playing
                }

                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED) {
                        _currentlyPlayingMessageId.value = null
                        _isAudioTrackPlaying.value = false
                        _playbackProgress.value = 0f
                        releaseExoPlaybackLease("exo_state_ended")
                    } else if (state == Player.STATE_IDLE) {
                        releaseExoPlaybackLease("exo_state_idle")
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    android.util.Log.e("MainViewModel", "ExoPlayer error: ${error.message}", error)
                    _currentlyPlayingMessageId.value = null
                    _isAudioTrackPlaying.value = false
                    releaseExoPlaybackLease("exo_player_error:${error.errorCodeName}")
                }
            })
        }
    }

    internal var progressJob: Job? = null

    internal val _convertingAudioMessageIds = MutableStateFlow<Set<Long>>(emptySet())
    val convertingAudioMessageIds: StateFlow<Set<Long>> = _convertingAudioMessageIds.asStateFlow()

    internal val _recentAudioTracks = MutableStateFlow<List<com.example.ui.components.AudioHistoryItem>>(emptyList())
    val recentAudioTracks: StateFlow<List<com.example.ui.components.AudioHistoryItem>> = _recentAudioTracks.asStateFlow()

    internal var audioSleepTimerJob: kotlinx.coroutines.Job? = null
    internal val _audioSleepTimerMinutes = MutableStateFlow<Int?>(null)
    val audioSleepTimerMinutes: StateFlow<Int?> = _audioSleepTimerMinutes.asStateFlow()

    internal val _activeTtsSpeechText = MutableStateFlow("")
    internal val _activeTtsSpeechTitle = MutableStateFlow("Gemini Speech")
    internal val _pausedTtsSpeechText = MutableStateFlow<String?>(null)
    val pausedTtsSpeechText: StateFlow<String?> = _pausedTtsSpeechText.asStateFlow()

    internal val _miniAudioBarDismissed = MutableStateFlow(false)
    internal val _isTtsPlaybackActive = MutableStateFlow(false)
    internal val _isOrionPlaybackActive = MutableStateFlow(false)

    private val exoMiniAudioSnapshotFlow = combine(
        _currentlyPlayingMessageId,
        _isAudioTrackPlaying,
        _playbackProgress,
        _recentAudioTracks
    ) { msgId, playing, progress, tracks ->
        Quad4(msgId, playing, progress, tracks)
    }

    private val ttsMiniAudioSnapshotFlow = combine(
        _isTtsPlaybackActive,
        _isOrionPlaybackActive,
        _pausedTtsSpeechText,
        _miniAudioBarDismissed,
        _activeTtsSpeechTitle
    ) { ttsPlaying, orionPlaying, pausedText, dismissed, title ->
        Tuple5(ttsPlaying, orionPlaying, pausedText, dismissed, title)
    }

    val miniAudioPlayerState: StateFlow<com.example.ui.components.MiniAudioPlayerUiState> = combine(
        exoMiniAudioSnapshotFlow,
        ttsMiniAudioSnapshotFlow
    ) { exo, tts ->
        val activeMsgId = exo.first
        val isTrackPlaying = exo.second
        val trackProgress = exo.third
        val recentTracks = exo.fourth

        val ttsSpeaking = tts.first
        val orionPlaying = tts.second
        val pausedSpeech = tts.third
        val dismissed = tts.fourth
        val speechTitle = tts.fifth

        when {
            activeMsgId != null -> {
                val track = recentTracks.firstOrNull { it.messageId == activeMsgId }
                com.example.ui.components.MiniAudioPlayerUiState(
                    isVisible = true,
                    isPlaying = isTrackPlaying,
                    isPaused = !isTrackPlaying,
                    sourceType = com.example.ui.components.MiniAudioSourceType.VOICE_AUDIO,
                    title = track?.title?.ifBlank { null } ?: "Voice Audio",
                    subtitle = if (isTrackPlaying) "WAV" else "Paused",
                    progressFraction = trackProgress.coerceIn(0f, 1f)
                )
            }
            !dismissed && (ttsSpeaking || orionPlaying || !pausedSpeech.isNullOrBlank()) -> {
                val activelyPlaying = ttsSpeaking || orionPlaying
                com.example.ui.components.MiniAudioPlayerUiState(
                    isVisible = true,
                    isPlaying = activelyPlaying,
                    isPaused = !activelyPlaying && !pausedSpeech.isNullOrBlank(),
                    sourceType = com.example.ui.components.MiniAudioSourceType.TTS,
                    title = speechTitle.ifBlank { "Gemini Speech" },
                    subtitle = if (orionPlaying) "Orion" else if (activelyPlaying) "TTS" else "Paused",
                    progressFraction = null
                )
            }
            else -> com.example.ui.components.MiniAudioPlayerUiState()
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = com.example.ui.components.MiniAudioPlayerUiState()
    )

    internal val _equalizerPalette = MutableStateFlow(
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

    internal val _equalizerSensitivity = MutableStateFlow(
        appPrefs.getFloat("equalizer_sensitivity", 1.0f)
    )
    val equalizerSensitivity: StateFlow<Float> = _equalizerSensitivity.asStateFlow()

    internal val initialGeminiModelTier = com.example.util.GeminiModelTier.fromNameOrLabel(
        appPrefs.getString(
            com.example.util.AppSettingsManager.KEY_GEMINI_MODEL_TIER,
            com.example.util.GeminiModelTier.STANDARD.name
        )
    ).also { tier ->
        com.example.ai.GeminiRepository.onModelTierUpdated(tier)
    }

    internal val _geminiModelTier = MutableStateFlow(initialGeminiModelTier)
    val geminiModelTier: StateFlow<com.example.util.GeminiModelTier> = _geminiModelTier.asStateFlow()

    internal val _activeGeminiModelName = MutableStateFlow(
        com.example.ai.GeminiRepository.resolveModelNameForTier(initialGeminiModelTier)
    )
    val activeGeminiModelName: StateFlow<String> = _activeGeminiModelName.asStateFlow()

    internal val initialGeminiProcessingMode = com.example.util.GeminiProcessingMode.fromName(
        appPrefs.getString(
            com.example.util.AppSettingsManager.KEY_GEMINI_PROCESSING_MODE,
            com.example.util.GeminiProcessingMode.ONLINE.name
        )
    ).also { mode ->
        com.example.util.AppSettingsManager.setGeminiProcessingMode(getApplication(), mode)
    }

    internal val _geminiProcessingMode = MutableStateFlow(initialGeminiProcessingMode)
    val geminiProcessingMode: StateFlow<com.example.util.GeminiProcessingMode> = _geminiProcessingMode.asStateFlow()

    val useGoogleSearch: StateFlow<Boolean> = com.example.util.AppSettingsManager.useGoogleSearch
    val useGoogleMaps: StateFlow<Boolean> = com.example.util.AppSettingsManager.useGoogleMaps

    internal val _defaultPersistenceEnabled = MutableStateFlow(appPrefs.getBoolean("default_persistence", true))
    val defaultPersistenceEnabled: StateFlow<Boolean> = _defaultPersistenceEnabled.asStateFlow()

    internal val _preserveCacheAcrossSessions = MutableStateFlow(appPrefs.getBoolean("preserve_cache_across_sessions", true))
    val preserveCacheAcrossSessions: StateFlow<Boolean> = _preserveCacheAcrossSessions.asStateFlow()

    internal val _heartbeatPingOnlyMode = MutableStateFlow(appPrefs.getBoolean("heartbeat_ping_only_mode", true))
    val heartbeatPingOnlyMode: StateFlow<Boolean> = _heartbeatPingOnlyMode.asStateFlow()

    internal val _dictateTrigger = MutableStateFlow(
        appPrefs.getString("dictate_trigger", com.example.voice.AudioCommandSanitizer.DEFAULT_DICTATE_TRIGGER)
            ?: com.example.voice.AudioCommandSanitizer.DEFAULT_DICTATE_TRIGGER
    )
    val dictateTrigger: StateFlow<String> = _dictateTrigger.asStateFlow()

    internal val _sendTrigger = MutableStateFlow(
        appPrefs.getString("send_trigger", com.example.voice.AudioCommandSanitizer.DEFAULT_SEND_TRIGGER)
            ?: com.example.voice.AudioCommandSanitizer.DEFAULT_SEND_TRIGGER
    )
    val sendTrigger: StateFlow<String> = _sendTrigger.asStateFlow()

    internal val _heartbeatTrigger = MutableStateFlow(
        appPrefs.getString("heartbeat_trigger", com.example.voice.AudioCommandSanitizer.DEFAULT_HEARTBEAT_TRIGGER)
            ?: com.example.voice.AudioCommandSanitizer.DEFAULT_HEARTBEAT_TRIGGER
    )
    val heartbeatTrigger: StateFlow<String> = _heartbeatTrigger.asStateFlow()

    internal val _isHandsFreeActive = MutableStateFlow(appPrefs.getBoolean("hands_free_active", false))
    val isHandsFreeActive: StateFlow<Boolean> = _isHandsFreeActive.asStateFlow()
    val isHandsFreeModeEnabled: StateFlow<Boolean>
        get() = isHandsFreeActive

    val handsFreeVoiceState: StateFlow<com.example.voice.HandsFreeVoiceState> = wakeWordManager.handsFreeState
    val wakeWordLogs: StateFlow<List<com.example.voice.WakeWordLogEntry>> = wakeWordManager.wakeWordLogs
    val isTextInputFocused: StateFlow<Boolean> = wakeWordManager.isTextInputFocused
    val hasExclusiveAudioFocus: StateFlow<Boolean> = combine(
        wakeWordManager.hasAudioFocus,
        com.example.voice.WakeWordVoiceService.hasExclusiveAudioFocus,
        com.example.voice.AudioStateMediator.hasPassiveOrActiveAudioFocus
    ) { managerFocus, serviceFocus, mediatorFocus ->
        managerFocus || serviceFocus || mediatorFocus
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = wakeWordManager.hasAudioFocus.value ||
            com.example.voice.WakeWordVoiceService.hasExclusiveAudioFocus.value ||
            com.example.voice.AudioStateMediator.hasPassiveOrActiveAudioFocus.value
    )
    val isUserVoiceTurn: StateFlow<Boolean> = wakeWordManager.isUserVoiceTurn

    internal val _isInChatDictationActive = MutableStateFlow(false)
    val isInChatDictationActive: StateFlow<Boolean> = _isInChatDictationActive.asStateFlow()

    internal val _isInternalDictationActive: MutableStateFlow<Boolean>
        get() = _isInChatDictationActive
    val isInternalDictationActive: StateFlow<Boolean>
        get() = isInChatDictationActive

    internal val _dictationPreviewText = MutableStateFlow("")
    val dictationPreviewText: StateFlow<String> = _dictationPreviewText.asStateFlow()

    internal val _isVoiceToTextInputActive = MutableStateFlow(false)
    val isVoiceToTextInputActive: StateFlow<Boolean> = _isVoiceToTextInputActive.asStateFlow()

    internal val _voiceToTextLiveTranscript = MutableStateFlow("")
    val voiceToTextLiveTranscript: StateFlow<String> = _voiceToTextLiveTranscript.asStateFlow()

    var onVoiceToTextResultCallback: ((String) -> Unit)? = null
        internal set
    var pendingVoiceToTextCallback: ((String) -> Unit)? = null
        internal set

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

    internal var permissionGrantedOverrideForTest: Boolean? = null

    internal val _hasRecordAudioPermission = MutableStateFlow(
        androidx.core.content.ContextCompat.checkSelfPermission(
            application,
            android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    )
    val hasRecordAudioPermission: StateFlow<Boolean> = _hasRecordAudioPermission.asStateFlow()

    internal val _requiresAudioPermission = MutableStateFlow(false)
    val requiresAudioPermission: StateFlow<Boolean> = _requiresAudioPermission.asStateFlow()

    internal val _requiresNotificationPermission = MutableStateFlow(false)
    val requiresNotificationPermission: StateFlow<Boolean> = _requiresNotificationPermission.asStateFlow()

    internal val _isPermissionGateDialogVisible = MutableStateFlow(false)
    val isPermissionGateDialogVisible: StateFlow<Boolean> = _isPermissionGateDialogVisible.asStateFlow()

    internal val _missingPermissionsForDialog = MutableStateFlow<List<String>>(emptyList())
    val missingPermissionsForDialog: StateFlow<List<String>> = _missingPermissionsForDialog.asStateFlow()

    val voiceInteractionHistory: StateFlow<List<com.example.voice.VoiceInteractionLogEntry>> =
        com.example.voice.WakeWordRoutingEngine.voiceInteractionHistory

    internal val _batteryOptimizationStatus = MutableStateFlow(
        com.example.voice.PermissionGuard.checkBatteryOptimization(application)
    )
    val batteryOptimizationStatus: StateFlow<com.example.voice.BatteryOptimizationStatus> =
        _batteryOptimizationStatus.asStateFlow()

    internal val _isBatteryOptimizationBannerVisible = MutableStateFlow(
        _batteryOptimizationStatus.value.isRestricted
    )
    val isBatteryOptimizationBannerVisible: StateFlow<Boolean> =
        _isBatteryOptimizationBannerVisible.asStateFlow()

    internal val _isBatteryOptimizationDialogVisible = MutableStateFlow(false)
    val isBatteryOptimizationDialogVisible: StateFlow<Boolean> =
        _isBatteryOptimizationDialogVisible.asStateFlow()

    internal val _showNoChatsFoundDialog = MutableStateFlow(false)
    val showNoChatsFoundDialog: StateFlow<Boolean> = _showNoChatsFoundDialog.asStateFlow()

    internal val _isEmptyStateTriggered = MutableStateFlow(false)
    val isEmptyStateTriggered: StateFlow<Boolean> = _isEmptyStateTriggered.asStateFlow()

    internal val _noChatsFoundMessage = MutableStateFlow<String?>(null)
    val noChatsFoundMessage: StateFlow<String?> = _noChatsFoundMessage.asStateFlow()

    internal val _pendingWakePhraseForNewChat = MutableStateFlow<String?>(null)
    val pendingWakePhraseForNewChat: StateFlow<String?> = _pendingWakePhraseForNewChat.asStateFlow()

    internal val _pendingWakeQueryForNewChat = MutableStateFlow<String?>(null)
    val pendingWakeQueryForNewChat: StateFlow<String?> = _pendingWakeQueryForNewChat.asStateFlow()

    internal var pendingWakeStartAfterPermission: Boolean = false
    internal var pendingInChatDictationAfterPermission: Boolean = false
    internal var lastPartialWakeMatchMs: Long = 0L

    internal val _wakeRetriggerEventId = MutableStateFlow(0L)
    val wakeRetriggerEventId: StateFlow<Long> = _wakeRetriggerEventId.asStateFlow()

    internal val _lastDispatchedVoicePrompt = MutableStateFlow<String?>(null)
    val lastDispatchedVoicePrompt: StateFlow<String?> = _lastDispatchedVoicePrompt.asStateFlow()

    internal val _pendingWakeQuery = MutableStateFlow<String?>(null)
    val pendingWakeQuery: StateFlow<String?> = _pendingWakeQuery.asStateFlow()

    internal val _hasWindowFocus = MutableStateFlow(true)
    val hasWindowFocus: StateFlow<Boolean> = _hasWindowFocus.asStateFlow()

    internal val _recentVoiceErrorLabel = MutableStateFlow<String?>(null)
    val recentVoiceErrorLabel: StateFlow<String?> = _recentVoiceErrorLabel.asStateFlow()

    internal val _isVoiceReconnectingHint = MutableStateFlow(false)
    val isVoiceReconnectingHint: StateFlow<Boolean> = _isVoiceReconnectingHint.asStateFlow()

    internal val _pendingDictionaryConfirmation = MutableStateFlow<com.example.voice.PendingDictionaryConfirmation?>(null)
    val pendingDictionaryConfirmation: StateFlow<com.example.voice.PendingDictionaryConfirmation?> =
        _pendingDictionaryConfirmation.asStateFlow()

    val nonAuditoryNavigationGate: com.example.navigation.NonAuditoryNavigationGate by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        com.example.navigation.NonAuditoryNavigationGate()
    }
    val navigationGateState: StateFlow<com.example.navigation.GateState>
        get() = nonAuditoryNavigationGate.gateState

    internal var dictionaryConfirmationJob: Job? = null
    internal var dictionaryGateSequenceEpoch: Long = 0L

    val keywordDictionaryRules: StateFlow<List<com.example.voice.KeywordDictionaryRule>> =
        AppSettingsManager.keywordDictionaryRules
    val keywordDictionaryLogs: StateFlow<List<com.example.voice.KeywordDictionaryLogEntry>> =
        com.example.util.KeywordDictionaryLogManager.logEntries
    val keywordDictionaryStats: StateFlow<com.example.util.KeywordDictionaryStatsSnapshot> =
        com.example.util.KeywordDictionaryLogManager.statsSnapshot

    val voiceSettingsRepository: com.example.data.repository.VoiceSettingsRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        com.example.data.repository.VoiceSettingsRepository.getInstance(getApplication())
    }
    val voiceBookmarkTriggers: StateFlow<List<com.example.voice.CustomWakeTriggerEntity>>
        get() = voiceSettingsRepository.triggers
    val pinnedTurnOptions: StateFlow<List<com.example.voice.PinnedTurnOption>>
        get() = voiceSettingsRepository.pinnedTurnOptions

    @Volatile
    internal var isActivityResumed: Boolean = false
    internal val _dictationSilenceThresholdSec = MutableStateFlow(
        AppSettingsManager.getDictationSilenceThresholdSec(application)
    )
    val dictationSilenceThresholdSec: StateFlow<Int> = _dictationSilenceThresholdSec.asStateFlow()

    internal val _isDictationSilencePromptActive = MutableStateFlow(false)
    val isDictationSilencePromptActive: StateFlow<Boolean> = _isDictationSilencePromptActive.asStateFlow()

    val isManualHoldActive: StateFlow<Boolean>
        get() = speechRecognitionCoordinator.isManualHoldActiveFlow

    val autoSendAfterManualMicDictation: StateFlow<Boolean> =
        AppSettingsManager.autoSendAfterManualMicDictationState

    internal val _restoredChatSnackbarEvent = MutableStateFlow<RestoredChatSnackbarEvent?>(null)
    val restoredChatSnackbarEvent: StateFlow<RestoredChatSnackbarEvent?> = _restoredChatSnackbarEvent.asStateFlow()

    @Volatile
    internal var idleComposerLatchedChatId: Long? = null

    @Volatile
    internal var hasPendingManualMicDraftEdit: Boolean = false

    internal val _selectedCategoryFilter = MutableStateFlow<String?>(null)
    val selectedCategoryFilter: StateFlow<String?> = _selectedCategoryFilter.asStateFlow()

    internal val _homeSearchQuery = MutableStateFlow("")
    val homeSearchQuery: StateFlow<String> = _homeSearchQuery.asStateFlow()

    internal val _pendingVoiceNavigationRoute = MutableStateFlow<String?>(null)
    val pendingVoiceNavigationRoute: StateFlow<String?> = _pendingVoiceNavigationRoute.asStateFlow()

    internal val _isNavigatingViaVoiceCommand = MutableStateFlow(false)
    val isNavigatingViaVoiceCommand: StateFlow<Boolean> = _isNavigatingViaVoiceCommand.asStateFlow()

    val wakeNearMissDiagnostics: StateFlow<List<com.example.voice.WakeNearMissDiagnosticEntry>> =
        com.example.voice.WakeNearMissDiagnosticsRegistry.entriesFlow

    val activeAcousticVault: StateFlow<com.example.profile.DeviceAcousticVault> =
        com.example.profile.AcousticProfileVaultManager.activeVault
    val liveAcousticTelemetry: StateFlow<com.example.profile.LiveAcousticTelemetrySnapshot> =
        com.example.profile.AcousticProfileVaultManager.liveTelemetry
    val inChatAcousticWarningBanner: StateFlow<com.example.profile.InChatAcousticWarningBannerState?> =
        com.example.profile.AcousticProfileVaultManager.inChatWarningBanner
    val timedWakeCueCardState: StateFlow<com.example.profile.TimedWakeCueCardState?> =
        com.example.profile.AcousticProfileVaultManager.timedWakeCueCard

    var awaitingVoiceNavigationCommitRoute: String? = null
        internal set

    internal var voiceNavigationSettleJob: Job? = null
    internal var lastVoiceNavigationAtMs: Long = 0L
    internal var lastDirectVoiceDispatchPrompt: String = ""
    internal var lastDirectVoiceDispatchAtMs: Long = 0L
    internal var lastSentWakeMessageText: String = ""
    internal var lastSentWakeMessageAtMs: Long = 0L

    val speechRecognitionCoordinator: com.example.voice.SpeechRecognitionCoordinator by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        com.example.voice.SpeechRecognitionCoordinator(
            context = getApplication(),
            scope = viewModelScope,
            hasRecordAudioPermission = { checkRecordAudioPermission() },
            isContinuousModeEnabled = { _isHandsFreeActive.value },
            isPassiveWakeListeningEnabled = { _isHandsFreeActive.value },
            shouldKeepContinuousChatDictation = { shouldMaintainContinuousChatDictation() },
            isExternalGuardBlocked = {
                _isGenerating.value ||
                    _isNavigatingViaVoiceCommand.value ||
                    (isTextToSpeechManagerInitialized && textToSpeechManager.isSpeaking.value) ||
                    (isStreamingVoicePlayerInitialized && streamingVoicePlayer.isPlaying.value)
            },
            onPrepareHardwareBeforeStart = {
                com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("coordinator_prepare_start")
                wakeWordManager.stopAndReleaseAudioRecordSynchronously()
                audioRecorder.stopAndReleaseHardware()
            },
            onReadyStateChanged = { listening, status ->
                wakeWordManager.isExternalSpeechRecognizerActive = listening
                wakeWordManager.updateExternalListeningState(listening, status.takeIf { it.isNotBlank() })
                com.example.voice.AudioStateMediator.updateMicOwner(
                    when {
                        !listening -> com.example.voice.VoiceMicOwner.NONE
                        speechRecognitionCoordinator.isInChatDictationMode -> com.example.voice.VoiceMicOwner.DICTATING
                        else -> com.example.voice.VoiceMicOwner.COORDINATOR_PASSIVE
                    }
                )
                if (listening) {
                    _recentVoiceErrorLabel.value = null
                    _isVoiceReconnectingHint.value = false
                    ReplyNotificationHelper.dismissVoiceHealthAlertNotification(getApplication())
                }
                if (listening && _wakeHandoffVisualState.value?.stage == com.example.ui.components.WakeHandoffStage.ROUTING_HANDOFF) {
                    notifyWakeHandoffMicOpened()
                }
            },
            onStatusMessage = { msg ->
                if (msg.isNotBlank()) wakeWordManager.setStatusMessage(msg)
            },
            onRmsChangedCallback = { rms ->
                com.example.haptics.HapticManager.recordAudioWaveformSample(((rms + 2f) / 12f).coerceIn(0f, 1f))
                if (speechRecognitionCoordinator.isListening.value ||
                    _isVoiceToTextInputActive.value ||
                    _isInChatDictationActive.value
                ) {
                    wakeWordManager.updateExternalRmsDb(rms)
                }
            },
            onPartialTranscripts = { candidates ->
                processSpeechRecognizerResults(candidates, isFinal = false)
            },
            onFinalTranscripts = { candidates ->
                processSpeechRecognizerResults(candidates, isFinal = true)
            },
            activeWakeWordsProvider = {
                collectAllActiveWakePhrases()
            },
            onOneBreathWakeQueryFinalized = { matchedWakePhrase, trailingPrompt ->
                handleOneBreathWakeQueryDispatch(matchedWakePhrase, trailingPrompt)
            },
            isTtsSpeakingProvider = {
                (isTextToSpeechManagerInitialized && textToSpeechManager.isSpeaking.value) ||
                    (isStreamingVoicePlayerInitialized && streamingVoicePlayer.isPlaying.value)
            },
            onBargeInSpeechDetected = {
                stopSpeaking()
                if (!_isInChatDictationActive.value && !speechRecognitionCoordinator.isInChatDictationMode) {
                    completeVoiceTurnAndRearmIfIdle("barge_in_detected")
                }
            },
            onInsufficientPermissions = {
                _requiresAudioPermission.value = true
                _isHandsFreeActive.value = false
                appPrefs.edit().putBoolean("hands_free_active", false).apply()
            },
            onSilenceTimeoutDuringVoiceTurn = {
                resumePassiveWakeLoopAfterTurnFinally("dictation_silence_timeout")
            },
            onIdleThresholdReached = {
                if (_isHandsFreeActive.value && !_isSleepMode.value) {
                    enterSleepMode("Idle speech timeout reached")
                }
            },
            onFallbackToPcmRequested = {
                if (_isHandsFreeActive.value && !_isSleepMode.value && checkRecordAudioPermission()) {
                    wakeWordManager.startContinuousListening(forceActiveTurn = false)
                }
            },
            onDictationModeExited = {
                _isInChatDictationActive.value = false
                _isInternalDictationActive.value = false
                isManualDictationOverrideActive = false
                _dictationPreviewText.value = ""
                _isDictationSilencePromptActive.value = false
                wakeWordManager.setUserVoiceTurn(false)
            },
            onDictationErrorClientPartialStaged = { partialText ->
                if (partialText.isNotBlank()) {
                    _currentDraftText.value = partialText
                    _dictationPreviewText.value = partialText
                }
            },
            dictationSilenceThresholdMsProvider = {
                _dictationSilenceThresholdSec.value.coerceAtLeast(0) * 1000L
            },
            onDictationSilencePromptChanged = { active, _ ->
                _isDictationSilencePromptActive.value = active
            },
            onDiagnosticTrace = { stage, details ->
                wakeWordManager.appendDiagnosticTraceLog(stage = stage, details = details)
            },
            onNonSilenceRecognitionError = { errorCode, errorLabel, isDictating ->
                val isListeningEligible = !_isSleepMode.value && !lowPowerModeEnabled.value &&
                    (_isHandsFreeActive.value || isDictating || _isInChatDictationActive.value)
                if (isListeningEligible) {
                    _recentVoiceErrorLabel.value = errorLabel
                    _isVoiceReconnectingHint.value = errorCode != android.speech.SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
                    val appCtx = getApplication<Application>()
                    com.example.voice.AudioStateMediator.dispatchSystemErrorHaptic(
                        context = appCtx,
                        errorReason = errorLabel
                    )
                    ReplyNotificationHelper.notifyVoiceHealthAlertIfListening(
                        context = appCtx,
                        isListeningModeActive = true,
                        title = appCtx.getString(com.example.R.string.voice_health_error_title, errorLabel),
                        message = appCtx.getString(com.example.R.string.voice_health_error_body, errorLabel),
                        alertKey = "sr_error_$errorCode",
                        errorCode = errorCode,
                        coordinatorLoopState = if (isDictating || _isInChatDictationActive.value) {
                            com.example.voice.SpeechRecognitionCoordinator.SpeechLoopUiState.DICTATING
                        } else {
                            com.example.voice.SpeechRecognitionCoordinator.SpeechLoopUiState.PASSIVE_LISTENING
                        }
                    )
                }
            },
            onKeywordBoundaryTranscript = { candidates, isDictationSegment, stabilizationSource ->
                handleStabilizedKeywordBoundaryTranscript(
                    candidates = candidates,
                    isDictationSegment = isDictationSegment,
                    stabilizationSource = stabilizationSource
                )
            },
            postWakeListeningTimeoutMsProvider = {
                AppSettingsManager.getPostWakeListeningTimeoutMs(getApplication())
            },
            onPostWakeListeningTimeoutRevertedToIdle = {
                handlePostWakeListeningTimeoutIdle()
            },
            sensitivityThresholdProvider = {
                _wakeWordSensitivity.value
            },
            onProcessingWatchdogTimeout = {
                viewModelScope.launch(Dispatchers.Main.immediate) {
                    activeTurnWatchdogJob?.cancel()
                    activeTurnWatchdogJob = null
                    _isTurnWatchdogPromptVisible.value = false
                    if (_isGenerating.value) {
                        activeGenerationJob?.cancel()
                        activeGenerationJob = null
                        _isGenerating.value = false
                        _streamingText.value = null
                    }
                    completeVoiceTurnAndRearmIfIdle("processing_watchdog_timeout")
                }
            }
        )
    }

    /**
     * Truthful live passive engine listening indicator derived directly from real hardware/service
     * capture flags (`WakeWordManager.isListening`, `SpeechRecognitionCoordinator.isListening`,
     * `WakeWordVoiceService.isServiceSpeechRecognizerListening`, and `WakeWordVoiceService.isMicrophoneInitialized`),
     * separated from the persisted user toggle preference ([isHandsFreeActive]).
     */
    val isPassiveEngineActivelyListening: StateFlow<Boolean> by lazy(LazyThreadSafetyMode.NONE) {
        combine(
            listOf(
                wakeWordManager.isListening,
                speechRecognitionCoordinator.isListening,
                com.example.voice.WakeWordVoiceService.isServiceSpeechRecognizerListening,
                com.example.voice.WakeWordVoiceService.isMicrophoneInitialized,
                _isSleepMode,
                lowPowerModeEnabled
            )
        ) { states ->
            val wmListening = states[0]
            val srListening = states[1]
            val svcSrListening = states[2]
            val svcMicInit = states[3]
            val sleeping = states[4]
            val lowPower = states[5]
            !sleeping && !lowPower && (wmListening || srListening || svcSrListening || svcMicInit)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = false
        )
    }

    val voiceActivityState: StateFlow<com.example.voice.VoiceActivityIndicatorState> by lazy(LazyThreadSafetyMode.NONE) {
        val coreStateFlow = combine(
            com.example.voice.WakeWordVoiceService.serviceRecognitionState,
            speechRecognitionCoordinator.speechLoopUiState,
            _isHandsFreeActive,
            wakeWordManager.isListening,
            speechRecognitionCoordinator.isListening
        ) { svcState, loopState, handsFree, wmListening, srListening ->
            Tuple5(svcState, loopState, handsFree, wmListening, srListening)
        }
        val networkAndOfflineFlow = combine(
            networkStatusTracker.networkState,
            _geminiProcessingMode
        ) { netState, procMode ->
            netState to (procMode == com.example.util.GeminiProcessingMode.OFFLINE)
        }
        val modeStateFlow = combine(
            isGenerating,
            _isSleepMode,
            lowPowerModeEnabled,
            _isInChatDictationActive,
            networkAndOfflineFlow
        ) { generating, sleeping, lowPower, dictating, netOfflinePair ->
            Tuple5(generating, sleeping, lowPower, dictating, netOfflinePair)
        }
        val healthStateFlow = combine(
            _recentVoiceErrorLabel,
            _isVoiceReconnectingHint,
            wakeWordManager.audioRmsDb,
            _pendingDictionaryConfirmation
        ) { errorLabel, reconnectingHint, rmsDb, pendingConfirm ->
            Quad4(errorLabel, reconnectingHint, rmsDb, pendingConfirm)
        }
        combine(coreStateFlow, modeStateFlow, healthStateFlow) { core, mode, health ->
            com.example.voice.VoiceActivityStateResolver.resolve(
                serviceState = core.first,
                coordinatorLoopState = core.second,
                isHandsFreeActive = core.third,
                isWakeManagerListening = core.fourth,
                isCoordinatorListening = core.fifth,
                isGenerating = mode.first,
                isSleepMode = mode.second,
                lowPowerModeEnabled = mode.third,
                isInChatDictationActive = mode.fourth,
                networkState = mode.fifth.first,
                recentErrorLabel = health.first,
                isReconnectingHint = health.second,
                rmsDb = health.third,
                pendingConfirmation = health.fourth,
                isOfflineProcessingMode = mode.fifth.second
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = com.example.voice.VoiceActivityIndicatorState()
        )
    }

    val audioDisciplineState: StateFlow<com.example.voice.AudioDisciplineState> =
        com.example.voice.AudioStateMediator.disciplineState
    val voiceSessionState: StateFlow<com.example.voice.VoiceSessionState> =
        com.example.voice.AudioStateMediator.voiceSessionState
    val hardwareEffectsStatus: StateFlow<com.example.voice.HardwareAudioEffectsStatus> =
        com.example.voice.AudioStateMediator.hardwareEffectsStatus
    val inAppVisualAlert: StateFlow<com.example.voice.InAppVisualAlertEvent?> =
        com.example.voice.AudioStateMediator.inAppVisualAlert

    val voiceCommandDispatcher: com.example.voice.VoiceCommandDispatcher by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        com.example.voice.VoiceCommandDispatcher(speechRecognitionCoordinator)
    }

    internal val voiceCommandCallbacks: com.example.voice.VoiceCommandDispatcher.Callbacks by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        object : com.example.voice.VoiceCommandDispatcher.Callbacks {
            override fun onNavigateToScreen(
                destination: com.example.voice.VoiceScreenDestination,
                rawTranscript: String
            ): Boolean {
                dispatchVoiceNavigationCommand(destination.route, rawTranscript)
                return true
            }

            override fun onSelectCategoryFilter(
                category: String?,
                displayLabel: String,
                rawTranscript: String
            ): Boolean {
                setSelectedCategoryFilter(category)
                _pendingVoiceNavigationRoute.value = "home"
                wakeWordManager.setStatusMessage("Filtered by $displayLabel")
                return true
            }

            override fun onClearChatHistory(targetChatId: Long?): Boolean {
                val id = targetChatId ?: _currentChatId.value ?: return false
                clearChatHistory(id)
                return true
            }

            override fun onReadLastReply(targetChatId: Long?): Boolean {
                val lastAi = rawCurrentMessages.value.lastOrNull { it.sender != "user" && it.content.isNotBlank() } ?: return false
                speakMessage(lastAi.content)
                return true
            }

            override fun onSetChatPinned(targetChatId: Long?, pinned: Boolean): Boolean {
                val id = targetChatId ?: _currentChatId.value ?: return false
                togglePinnedChat(id)
                return true
            }

            override fun onSetThemeMode(theme: AppTheme, label: String): Boolean {
                setAppTheme(theme)
                wakeWordManager.setStatusMessage("Theme set to $label")
                return true
            }

            override fun onSetThemePalette(
                paletteId: String,
                backgroundStyle: String,
                primaryHex: String,
                label: String
            ): Boolean {
                val chatId = _currentChatId.value ?: return false
                updateChatAppearance(chatId, paletteId, backgroundStyle, primaryHex)
                wakeWordManager.setStatusMessage("Palette set to $label")
                return true
            }

            override fun onOpenExternalUrl(urlOrQuery: String, rawTranscript: String): Boolean {
                openExternalUrlWithTransientGuard(rawUrlOrQuery = urlOrQuery)
                return true
            }

            override fun onOpenAdventureDrawer(tab: com.example.game.AdventureDrawerTab): Boolean {
                openAdventureDrawer(tab)
                return true
            }

            override fun onSaveAdventureGame(): Boolean {
                saveAdventureGameManually()
                return true
            }

            override fun onCloseAdventureDrawer(): Boolean {
                closeAdventureDrawer()
                return true
            }

            override fun onSwitchAcousticMode(
                targetSlot: com.example.profile.AcousticProfileSlot?,
                enableAutoProfile: Boolean,
                spokenLabel: String
            ): Boolean {
                val app = getApplication<Application>()
                if (enableAutoProfile || targetSlot == null) {
                    com.example.profile.AcousticProfileVaultManager.setSilentAutoSwapEnabled(
                        context = app,
                        enabled = true,
                        activateImmediateBandSlotIfVerified = true
                    )
                } else {
                    com.example.profile.AcousticProfileVaultManager.selectAcousticSlot(
                        context = app,
                        slot = targetSlot,
                        fromVoiceCommand = true
                    )
                }
                val activeSlot = com.example.profile.AcousticProfileVaultManager.activeVault.value.activeSlot
                val statusText = if (enableAutoProfile || targetSlot == null) {
                    "Auto profile switching armed (${activeSlot.displayName})"
                } else {
                    "Acoustic profile set to ${activeSlot.displayName}"
                }
                wakeWordManager.setStatusMessage(statusText)
                speakMessage("$spokenLabel active")
                return true
            }

            override fun onCommandCompletedAndRearm(
                action: com.example.voice.VoiceCommandAction,
                reason: String
            ) {
                val commandSummary = when (action) {
                    is com.example.voice.VoiceCommandAction.SelectCategoryFilter -> "Filter: ${action.displayLabel}"
                    is com.example.voice.VoiceCommandAction.ClearChatHistory -> "Cleared active chat history"
                    is com.example.voice.VoiceCommandAction.ReadLastReply -> "Read last AI reply"
                    is com.example.voice.VoiceCommandAction.SetChatPinned -> if (action.pinned) "Pinned chat" else "Unpinned chat"
                    is com.example.voice.VoiceCommandAction.SetThemeMode -> "Theme mode -> ${action.label}"
                    is com.example.voice.VoiceCommandAction.SetThemePalette -> "Theme palette -> ${action.label}"
                    is com.example.voice.VoiceCommandAction.OpenExternalUrl -> "Opened external link"
                    is com.example.voice.VoiceCommandAction.OpenAdventureDrawer -> "Opened ${action.tab.name} drawer"
                    is com.example.voice.VoiceCommandAction.SaveAdventureGame -> "Saved adventure progress"
                    is com.example.voice.VoiceCommandAction.CloseAdventureDrawer -> "Closed adventure drawer"
                    is com.example.voice.VoiceCommandAction.SwitchAcousticMode -> "Switched to ${action.spokenLabel}"
                    is com.example.voice.VoiceCommandAction.NavigateToScreen -> "Navigate -> ${action.destination.displayTitle}"
                    is com.example.voice.VoiceCommandAction.None -> reason
                }
                val commandPhrase = when (action) {
                    is com.example.voice.VoiceCommandAction.NavigateToScreen -> action.rawTranscript
                    is com.example.voice.VoiceCommandAction.SelectCategoryFilter -> action.rawTranscript
                    is com.example.voice.VoiceCommandAction.OpenExternalUrl -> action.rawTranscript
                    else -> commandSummary
                }
                com.example.analytics.WakeAndCommandAnalyticsManager.recordCommandExecution(
                    context = getApplication(),
                    commandText = commandPhrase,
                    actionSummary = commandSummary,
                    routeOrTarget = _currentChatId.value?.let { "chat/$it" } ?: "",
                    success = true
                )
                if (action is com.example.voice.VoiceCommandAction.SwitchAcousticMode &&
                    ((isTextToSpeechManagerInitialized && textToSpeechManager.isSpeaking.value) ||
                        (isStreamingVoicePlayerInitialized && streamingVoicePlayer.isPlaying.value))
                ) {
                    wakeWordManager.setUserVoiceTurn(false)
                    speechRecognitionCoordinator.setProcessingState(false)
                    return
                }
                completeVoiceCommandAndRearm(reason)
            }
        }
    }

    val isSpeechRecognizerListening: StateFlow<Boolean>
        get() = speechRecognitionCoordinator.isListening
    val speechRecognizerRmsDb: StateFlow<Float>
        get() = speechRecognitionCoordinator.liveRmsDb
    val speechLoopUiState: StateFlow<com.example.voice.SpeechRecognitionCoordinator.SpeechLoopUiState>
        get() = speechRecognitionCoordinator.speechLoopUiState
    val speechTraceHistory: StateFlow<List<String>>
        get() = speechRecognitionCoordinator.traceHistory
    val coordinatorMutexSnapshot: StateFlow<com.example.voice.SpeechRecognitionCoordinator.CoordinatorMutexSnapshot>
        get() = speechRecognitionCoordinator.mutexSnapshotFlow
    val speechDebugHudState: StateFlow<com.example.voice.SpeechRecognitionCoordinator.CoordinatorDebugHudState>
        get() = speechRecognitionCoordinator.debugHudState
    val wakeRecognitionListener: android.speech.RecognitionListener
        get() = speechRecognitionCoordinator.recognitionListener

    val UI_MIC_HARDWARE_CLEAR_DELAY_MS: Long = 500L
    internal var uiMicDebounceJob: Job? = null
    internal var isUiMicDebouncePending: Boolean = false

    val latencyMetrics: StateFlow<com.example.util.LatencyDebugMetrics> =
        com.example.util.LatencyTelemetryTracker.metrics

    val silentDebugOverlayEnabled: StateFlow<Boolean> =
        AppSettingsManager.silentDebugOverlayEnabled
    val voiceResponseDelayMs: StateFlow<Long> =
        AppSettingsManager.voiceResponseDelayMs
    val chatResponseDazzlerHapticEnabled: StateFlow<Boolean> =
        AppSettingsManager.chatResponseDazzlerHapticEnabled

    internal val _isSpeechDebugHudExpanded = MutableStateFlow(false)
    val isSpeechDebugHudExpanded: StateFlow<Boolean> = _isSpeechDebugHudExpanded.asStateFlow()

    internal val sessionStartedAtMs: Long = System.currentTimeMillis()
    internal val _currentDraftText = MutableStateFlow("")
    val currentDraftText: StateFlow<String> = _currentDraftText.asStateFlow()

    internal val _activePromptTextSnapshot = MutableStateFlow("")
    internal val _selectionRangeSnapshotStart = MutableStateFlow(0)
    internal val _selectionRangeSnapshotEnd = MutableStateFlow(0)
    internal val _restoredPromptBufferEvent = MutableStateFlow<RestoredPromptBuffer?>(null)
    val restoredPromptBufferEvent: StateFlow<RestoredPromptBuffer?> = _restoredPromptBufferEvent.asStateFlow()

    fun syncActivePromptInputState(text: String, selectionStart: Int, selectionEnd: Int) {
        if (_pendingDictionaryConfirmation.value != null) return
        _activePromptTextSnapshot.value = text
        val len = text.length
        _selectionRangeSnapshotStart.value = selectionStart.coerceIn(0, len)
        _selectionRangeSnapshotEnd.value = selectionEnd.coerceIn(0, len)
    }

    fun consumeRestoredPromptBufferEvent() {
        _restoredPromptBufferEvent.value = null
    }

    val wakeWordStorageManager: WakeWordStorageManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        WakeWordStorageManager(getApplication())
    }
    val audioRecorder: AudioRecorder by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AudioRecorder(getApplication())
    }
    val snippetPlayer: com.example.voice.SnippetAudioPlayer by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        com.example.voice.SnippetAudioPlayer(scope = viewModelScope)
    }

    internal val _activeRecordingSlot = MutableStateFlow<Int?>(null)
    val activeRecordingSlot: StateFlow<Int?> = _activeRecordingSlot.asStateFlow()

    val currentlyPlayingSnippetPath: StateFlow<String?>
        get() = snippetPlayer.currentPlayingPath
    val isSnippetPaused: StateFlow<Boolean>
        get() = snippetPlayer.isPaused
    val snippetPlaybackProgress: StateFlow<Float>
        get() = snippetPlayer.playbackProgress
    val snippetPlaybackPositionMs: StateFlow<Int>
        get() = snippetPlayer.playbackPositionMs
    val snippetPlaybackDurationMs: StateFlow<Int>
        get() = snippetPlayer.playbackDurationMs

    internal val _snippetRecordingDurationMs = MutableStateFlow(0L)
    val snippetRecordingDurationMs: StateFlow<Long> = _snippetRecordingDurationMs.asStateFlow()

    internal val _wakeWordStorageBytes = MutableStateFlow(0L)
    val wakeWordStorageBytes: StateFlow<Long> = _wakeWordStorageBytes.asStateFlow()

    val allWakeWordSamples: StateFlow<List<WakeWordSample>> = flow {
        emitAll(chatRepository.getAllWakeWordSamplesFlow())
    }.flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    internal val wakeHandoffEventCounter = java.util.concurrent.atomic.AtomicLong(0L)
    internal var wakeHandoffAutoHideJob: Job? = null
    internal var wakeHandoffWatchdogJob: Job? = null

    internal val _wakeHandoffVisualState = MutableStateFlow<com.example.ui.components.WakeHandoffVisualState?>(null)
    val wakeHandoffVisualState: StateFlow<com.example.ui.components.WakeHandoffVisualState?> =
        _wakeHandoffVisualState.asStateFlow()

    internal val _wakeReadyVisualCue = MutableStateFlow<WakeReadyCueState?>(null)
    val wakeReadyVisualCue: StateFlow<WakeReadyCueState?> = _wakeReadyVisualCue.asStateFlow()

    internal val _isWakeHandoffInProgress = MutableStateFlow(false)
    val isWakeHandoffInProgress: StateFlow<Boolean> = _isWakeHandoffInProgress.asStateFlow()

    internal val _lastDetectedWakePhrase = MutableStateFlow("")
    val lastDetectedWakePhrase: StateFlow<String> = _lastDetectedWakePhrase.asStateFlow()

    internal val _pendingWakeActivationOverlay = MutableStateFlow<com.example.ui.components.PendingWakeActivationOverlayState?>(null)
    val pendingWakeActivationOverlay: StateFlow<com.example.ui.components.PendingWakeActivationOverlayState?> =
        _pendingWakeActivationOverlay.asStateFlow()

    internal val _showWakeFavoritesPickerDialog = MutableStateFlow(false)
    val showWakeFavoritesPickerDialog: StateFlow<Boolean> = _showWakeFavoritesPickerDialog.asStateFlow()

    internal var hasExplicitSensitivityUpdate: Boolean = false

    internal val _wakeWordSensitivity = MutableStateFlow(
        localSettingsBootSnapshot.autoCalibration.micGainSensitivity.coerceIn(0.50f, 0.98f)
    )
    val wakeWordSensitivity: StateFlow<Float> = _wakeWordSensitivity.asStateFlow()
    val voiceSensitivity: StateFlow<Float>
        get() = wakeWordSensitivity

    val dataStoreCustomWakeWordPhrase: StateFlow<String> =
        com.example.util.WakeWordDataStoreManager.customWakeWordState
    val dataStoreWakeWordSensitivity: StateFlow<Float> =
        com.example.util.WakeWordDataStoreManager.wakeWordSensitivityState
    val wakeSensitivityConfig: StateFlow<com.example.voice.WakeSensitivityConfig> =
        com.example.util.WakeWordDataStoreManager.wakeSensitivityConfigState

    val nexusBridgeClient: com.example.bridge.NexusBridgeClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        com.example.bridge.NexusBridgeClient(context = getApplication(), ioScope = viewModelScope)
    }
    val nexusBridgeState: StateFlow<com.example.bridge.NexusBridgeState>
        get() = nexusBridgeClient.bridgeState

    val localSyncServer: com.example.bridge.LocalSyncRelayServer by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        com.example.bridge.LocalSyncRelayServer(
            scope = viewModelScope,
            onMessageReceivedFromChrome = { incomingMsg ->
                val resolvedChatId = incomingMsg.chatId.takeIf { it > 0L }
                    ?: _currentChatId.value
                    ?: allChats.value.firstOrNull { !it.isDeleted }?.id
                if (resolvedChatId != null && resolvedChatId > 0L) {
                    val savedMsg = incomingMsg.copy(chatId = resolvedChatId)
                    messageRepository.insertMessage(savedMsg)
                    syncMessageToCloudIfSignedIn(savedMsg)
                }
            }
        )
    }
    val relayServerState: StateFlow<com.example.bridge.RelayServerState>
        get() = localSyncServer.serverState

    val geminiCouplerBridge: GeminiCouplerBridge
        get() = GeminiCouplerBridge
    val stagedImageInfo: StateFlow<StagedImageInfo?>
        get() = GeminiCouplerBridge.stagedImageInfo

    val favoriteChatIds: StateFlow<Set<Long>> = AppSettingsManager.favoriteChatIds
    val pinnedChatIds: StateFlow<Set<Long>> = AppSettingsManager.pinnedChatIds
    val chatCategoryMap: StateFlow<Map<Long, String>> = AppSettingsManager.chatCategoryMap
    val chatTagsMap: StateFlow<Map<Long, Set<String>>> = AppSettingsManager.chatTagsMap
    val chatPriorityMap: StateFlow<Map<Long, com.example.util.ChatPriorityLevel>> = AppSettingsManager.chatPriorityMap
    val availableCategories: StateFlow<List<String>> = AppSettingsManager.availableCategories
    val wakeWordActionMap: StateFlow<Map<String, com.example.util.WakeWordActionType>> = AppSettingsManager.wakeWordActionMap
    val contextTriggerRules: StateFlow<Map<com.example.util.ContextTriggerType, com.example.util.ContextChatTriggerRule>> =
        AppSettingsManager.contextTriggerRules
    val categoryWakeWordMap: StateFlow<Map<String, String>> = AppSettingsManager.categoryWakeWordMap
    val offlineQuestQueueingEnabled: StateFlow<Boolean> = AppSettingsManager.offlineQuestQueueingEnabled
    val lastHygieneResetMessage: StateFlow<String?> = AppSettingsManager.lastHygieneResetMessage
    val searchHistory: StateFlow<List<String>> = AppSettingsManager.searchHistory
    val customPrompts: StateFlow<List<com.example.data.model.PromptTemplate>>
        get() = promptRepository.prompts

    val apiKeyManager: ApiKeyManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ApiKeyManager.getInstance(getApplication())
    }
    val activeKeyType: StateFlow<ActiveKeyType>
        get() = apiKeyManager.activeKeyType
    val primaryApiKey: StateFlow<String>
        get() = apiKeyManager.primaryKeyFlow
    val backupApiKey: StateFlow<String>
        get() = apiKeyManager.backupKeyFlow

    internal val _highlightedSearchMessageId = MutableStateFlow<Long?>(null)
    val highlightedSearchMessageId: StateFlow<Long?> = _highlightedSearchMessageId.asStateFlow()

    internal val _batteryDrainEstimate = MutableStateFlow(
        AppSettingsManager.calculateEstimatedBatteryRemaining(
            context = getApplication(),
            lowPowerModeEnabled = AppSettingsManager.lowPowerModeEnabled.value
        )
    )
    val batteryDrainEstimate: StateFlow<com.example.util.BatteryDrainEstimate> = _batteryDrainEstimate.asStateFlow()

    val customWakeWordPhrase: StateFlow<String> = AppSettingsManager.customWakeWordPhrase
    val activeWakeWordPollingIntervalMs: StateFlow<Long> = com.example.voice.WakeWordVoiceService.activeWakeWordPollingIntervalMs
    internal var lastWakeWordSimulationReport: com.example.voice.WakeWordSimulationDiagnosticReport? = null

    internal val _pendingNewChatCategory = MutableStateFlow<String?>(null)
    val pendingNewChatCategory: StateFlow<String?> = _pendingNewChatCategory.asStateFlow()

    internal val _pendingNewChatTags = MutableStateFlow<Set<String>>(emptySet())
    val pendingNewChatTags: StateFlow<Set<String>> = _pendingNewChatTags.asStateFlow()

    internal val _matchedWakeCategory = MutableStateFlow<String?>(null)
    val matchedWakeCategory: StateFlow<String?> = _matchedWakeCategory.asStateFlow()

    internal val _masterVolume = MutableStateFlow(appPrefs.getFloat("master_volume", 1.0f))
    val masterVolume: StateFlow<Float> = _masterVolume.asStateFlow()

    internal val _assistantVoiceVolume = MutableStateFlow(appPrefs.getFloat("assistant_voice_volume", 1.0f))
    val assistantVoiceVolume: StateFlow<Float> = _assistantVoiceVolume.asStateFlow()

    val networkStatusTracker: NetworkStatusTracker by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        NetworkStatusTracker(getApplication())
    }
    val networkState: StateFlow<NetworkConnectionState>
        get() = networkStatusTracker.networkState

    val webLinkHistoryManager: WebLinkHistoryManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        WebLinkHistoryManager(getApplication(), asyncInitialLoad = true)
    }
    val webLinkHistory: StateFlow<List<WebLinkHistoryEntry>>
        get() = webLinkHistoryManager.historyEntries
    val voiceCommandHistory: StateFlow<List<VoiceCommandHistoryEntry>>
        get() = webLinkHistoryManager.voiceCommandEntries

    internal val _notifyActiveChatReplies = MutableStateFlow(appPrefs.getBoolean("notify_active_chat_replies", true))
    val notifyActiveChatReplies: StateFlow<Boolean> = _notifyActiveChatReplies.asStateFlow()

    internal val _permissionRationaleEnabled = MutableStateFlow(appPrefs.getBoolean("permission_rationale_enabled", true))
    val permissionRationaleEnabled: StateFlow<Boolean> = _permissionRationaleEnabled.asStateFlow()

    internal val _permissionsResetCount = MutableStateFlow(appPrefs.getInt("permissions_reset_count", 0))
    val permissionsResetCount: StateFlow<Int> = _permissionsResetCount.asStateFlow()

    @Volatile
    internal var isAppInForeground: Boolean = true

    val allChats: StateFlow<List<ChatSession>> = flow {
        emitAll(chatRepository.allChats)
    }.flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val allWakeWords: StateFlow<List<WakeWord>> = flow {
        emitAll(wakeWordRepository.allWakeWords)
    }.flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val configuredWakeWords: StateFlow<List<WakeWord>> = allWakeWords

    val chatWakeWords: StateFlow<List<WakeWord>> = flow {
        emitAll(wakeWordRepository.chatWakeWords)
    }.flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val activeWakeWords: StateFlow<List<WakeWord>> = allWakeWords

    val handsFreeWakeWords: StateFlow<List<WakeWord>> = flow {
        emitAll(wakeWordRepository.systemTriggers)
    }.flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val filteredWakeWords: StateFlow<List<WakeWord>> = allWakeWords

    internal var cachedActiveChatSession: ChatSession? = null
    internal var initialRestoredChatId: Long? = null

    internal val _currentChatId = MutableStateFlow<Long?>(null)
    val currentChatId: StateFlow<Long?> = _currentChatId.asStateFlow()

    internal val _currentScreen = MutableStateFlow<com.example.Screen>(com.example.Screen.Home)
    val currentScreen: StateFlow<com.example.Screen> = _currentScreen.asStateFlow()

    internal var pendingBackgroundWakeDictationPhrase: String? = null
    internal var pendingBackgroundWakeChatId: Long? = null
    internal var navigationBackStack = com.example.navigation.NavigationBackStackState()

    val recentCommandHistory: StateFlow<List<com.example.analytics.CommandHistoryRecord>> =
        com.example.analytics.WakeAndCommandAnalyticsManager.recent20Commands
    val wakeAndKeywordSyncStatus: StateFlow<com.example.voice.WakeAndKeywordSyncStatus> =
        com.example.voice.WakeAndKeywordCloudSyncEngine.syncStatus

    internal var lastSentWakeMessagePrompt: String = ""
    internal var lastSentWakeMessageChatId: Long = -1L
    internal val voicePcmOutputStream = java.io.ByteArrayOutputStream()
    internal var activeRecordingChatId: Long = -1L
    internal var recordingTimerJob: Job? = null

    internal val _requestedSettingsTab = MutableStateFlow(com.example.ui.components.SettingsSectionTab.GENERAL_SETTINGS)
    val requestedSettingsTab: StateFlow<com.example.ui.components.SettingsSectionTab> = _requestedSettingsTab.asStateFlow()

    val savedContacts: StateFlow<List<com.example.util.ContactChatProfile>> =
        com.example.util.ContactChatManager.savedContacts
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val currentChat: StateFlow<ChatSession?> = combine(_currentChatId, allChats) { chatId, chats ->
        chatId?.let { id -> chats.firstOrNull { it.id == id } }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    internal val _pendingTurnsByChat = MutableStateFlow<Map<Long, List<PendingTurnEntry>>>(emptyMap())
    private val nextPendingTurnClientKey = java.util.concurrent.atomic.AtomicLong(-1L)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val rawCurrentMessages: StateFlow<List<ChatMessage>> = _currentChatId
        .flatMapLatest { chatId ->
            if (chatId != null && chatId > 0L) {
                messageRepository.getMessagesForChat(chatId)
                    .onEach { roomList -> pruneConfirmedPendingTurns(chatId, roomList) }
            } else {
                flowOf(emptyList())
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val hotMessages: StateFlow<List<ChatMessage>> = combine(
        _currentChatId,
        rawCurrentMessages,
        _pendingTurnsByChat
    ) { chatId, roomMessages, pendingMap ->
        ChatMessageTimelineMerger.merge(
            chatId = chatId,
            roomMessages = roomMessages,
            pendingByChat = pendingMap
        )
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val hasMoreOlderMessages: StateFlow<Boolean>
        get() = bufferManager.hasMoreOlderMessages
    val isLoadingOlder: StateFlow<Boolean>
        get() = bufferManager.isLoadingOlder

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val allMessages: StateFlow<List<ChatMessage>> = _currentChatId
        .flatMapLatest { chatId ->
            if (chatId != null && chatId > 0L) {
                messageRepository.getMessagesForChat(chatId)
            } else {
                flowOf(emptyList())
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val messageCategoryMap: StateFlow<Map<Long, String>> = AppSettingsManager.messageCategoryMap

    internal val _streamingText = MutableStateFlow<String?>(null)
    val streamingText: StateFlow<String?> = _streamingText.asStateFlow()

    internal val _isGenerating = MutableStateFlow(false)
    val isGenerating: StateFlow<Boolean> = _isGenerating.asStateFlow()

    internal val _isTurnWatchdogPromptVisible = MutableStateFlow(false)
    val isTurnWatchdogPromptVisible: StateFlow<Boolean> = _isTurnWatchdogPromptVisible.asStateFlow()

    internal var activeGenerationJob: Job? = null
    internal var activeTurnWatchdogJob: Job? = null
    internal var turnWatchdogThresholdMs: Long = 60_000L

    internal val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    internal fun stageOptimisticPendingTurn(chatId: Long, message: ChatMessage): Long {
        if (chatId <= 0L) return 0L
        val clientKey = nextPendingTurnClientKey.decrementAndGet()
        val entry = PendingTurnEntry(
            clientKey = clientKey,
            message = message.copy(id = clientKey),
            confirmedId = null
        )
        _pendingTurnsByChat.update { currentMap ->
            val updatedList = currentMap[chatId].orEmpty() + entry
            currentMap + (chatId to updatedList)
        }
        return clientKey
    }

    internal fun confirmPendingTurn(
        chatId: Long,
        previousClientKey: Long,
        persistedMessage: ChatMessage
    ) {
        if (chatId <= 0L || persistedMessage.id <= 0L) return
        val confirmedEntry = PendingTurnEntry(
            clientKey = persistedMessage.id,
            message = persistedMessage,
            confirmedId = persistedMessage.id
        )
        _pendingTurnsByChat.update { currentMap ->
            val filtered = currentMap[chatId].orEmpty().filterNot {
                (previousClientKey != 0L && it.clientKey == previousClientKey) ||
                    it.confirmedId == persistedMessage.id ||
                    it.clientKey == persistedMessage.id
            }
            currentMap + (chatId to (filtered + confirmedEntry))
        }
    }

    internal fun stageConfirmedPendingTurn(chatId: Long, persistedMessage: ChatMessage) {
        confirmPendingTurn(
            chatId = chatId,
            previousClientKey = 0L,
            persistedMessage = persistedMessage
        )
    }

    internal fun removePendingTurn(chatId: Long, clientKey: Long) {
        if (chatId <= 0L || clientKey == 0L) return
        _pendingTurnsByChat.update { currentMap ->
            val currentList = currentMap[chatId] ?: return@update currentMap
            val nextList = currentList.filterNot { it.clientKey == clientKey }
            if (nextList.isEmpty()) currentMap - chatId else currentMap + (chatId to nextList)
        }
    }

    internal fun clearPendingTurnsForChat(chatId: Long) {
        if (chatId <= 0L) return
        _pendingTurnsByChat.update { currentMap ->
            if (chatId in currentMap) currentMap - chatId else currentMap
        }
    }

    internal fun pruneConfirmedPendingTurns(chatId: Long, roomMessages: List<ChatMessage>) {
        if (chatId <= 0L) return
        val confirmedIds = roomMessages.mapTo(HashSet(roomMessages.size.coerceAtLeast(1))) { it.id }
        _pendingTurnsByChat.update { currentMap ->
            val currentList = currentMap[chatId] ?: return@update currentMap
            val remaining = currentList.filterNot { entry ->
                entry.confirmedId != null && entry.confirmedId in confirmedIds
            }
            when {
                remaining.size == currentList.size -> currentMap
                remaining.isEmpty() -> currentMap - chatId
                else -> currentMap + (chatId to remaining)
            }
        }
    }

    internal val _isAutoSpeakEnabled = MutableStateFlow(localSettingsBootSnapshot.isTtsEnabled)
    val isAutoSpeakEnabled: StateFlow<Boolean> = _isAutoSpeakEnabled.asStateFlow()

    internal val _triggerBanner = MutableStateFlow<TriggerBanner?>(null)
    val triggerBanner: StateFlow<TriggerBanner?> = _triggerBanner.asStateFlow()

    internal val _isAnalyticsDrawerOpen = MutableStateFlow(false)
    val isAnalyticsDrawerOpen: StateFlow<Boolean> = _isAnalyticsDrawerOpen.asStateFlow()
    @Volatile
    var analyticsDrawerOpenedEpochMs: Long = 0L

    internal val _isChatOptionsDrawerOpen = MutableStateFlow(false)
    val isChatOptionsDrawerOpen: StateFlow<Boolean> = _isChatOptionsDrawerOpen.asStateFlow()

    internal val _isWakeRadarOpen = MutableStateFlow(false)
    val isWakeRadarOpen: StateFlow<Boolean> = _isWakeRadarOpen.asStateFlow()

    internal val _showUsageLimitsComparison = MutableStateFlow(false)
    val showUsageLimitsComparison: StateFlow<Boolean> = _showUsageLimitsComparison.asStateFlow()

    internal val _attachedImageUri = MutableStateFlow<Uri?>(null)
    val attachedImageUri: StateFlow<Uri?> = _attachedImageUri.asStateFlow()

    internal val _attachedMediaUris = MutableStateFlow<List<Uri>>(emptyList())
    val attachedMediaUris: StateFlow<List<Uri>> = _attachedMediaUris.asStateFlow()

    internal val _stagedImageUri = MutableStateFlow<Uri?>(null)
    val stagedImageUri: StateFlow<Uri?> = _stagedImageUri.asStateFlow()

    internal val _stagedMediaUri = MutableStateFlow<Uri?>(null)
    val stagedMediaUri: StateFlow<Uri?> = _stagedMediaUri.asStateFlow()

    internal val _stagedMediaType = MutableStateFlow<String?>(null)
    val stagedMediaType: StateFlow<String?> = _stagedMediaType.asStateFlow()

    internal var activeStageFileJob: Job? = null

    internal val _isStagingAttachment = MutableStateFlow(false)
    val isStagingAttachment: StateFlow<Boolean> = _isStagingAttachment.asStateFlow()

    internal val _stagedAttachment = MutableStateFlow<AttachmentPayload?>(null)
    val stagedAttachment: StateFlow<AttachmentPayload?> = _stagedAttachment.asStateFlow()

    internal val _attachmentStagingError = MutableStateFlow<String?>(null)
    val attachmentStagingError: StateFlow<String?> = _attachmentStagingError.asStateFlow()

    @Volatile
    internal var lastStageFileFailedUnacknowledged: Boolean = false

    fun clearAttachmentStagingError() {
        lastStageFileFailedUnacknowledged = false
        _attachmentStagingError.value = null
    }

    fun reportAttachmentStagingError(message: String) {
        lastStageFileFailedUnacknowledged = true
        _isStagingAttachment.value = false
        _attachmentStagingError.value = message
    }

    @Volatile
    internal var isSystemClipboardMonitorInitialized: Boolean = false
    val systemClipboardMonitor: com.example.util.SystemClipboardMonitor by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        isSystemClipboardMonitorInitialized = true
        com.example.util.SystemClipboardMonitor(getApplication())
    }
    val clipboardSnapshot: StateFlow<com.example.util.ClipboardSnapshot?>
        get() = systemClipboardMonitor.snapshot

    @Volatile
    internal var lastAutoStagedClipboardImageUri: Uri? = null

    @Volatile
    internal var lastStagedSourceClipboardUri: Uri? = null

    fun syncClipboardNow(reason: String = "manual_sync") {
        systemClipboardMonitor.startListening()
        systemClipboardMonitor.syncNow(reason)
    }

    fun onAppResumed() {
        isActivityResumed = true
        syncClipboardNow("activity_on_resume")
        if (AppSettingsManager.isProximityGestureMuteEnabled(getApplication()) || isProximityGestureControllerInitialized) {
            proximityGestureController.refreshMonitoringState()
        }
    }

    fun muteAssistantImmediatelyByProximityGesture() {
        viewModelScope.launch(Dispatchers.Main.immediate) {
            if (isExoPlayerInitialized && exoPlayer.isPlaying) {
                runCatching { exoPlayer.pause() }
                _isAudioTrackPlaying.value = false
                releaseExoPlaybackLease("proximity_gesture_mute")
            }
            if (isStreamingVoicePlayerInitialized) {
                streamingVoicePlayer.stop()
            }
            if (isTextToSpeechManagerInitialized) {
                textToSpeechManager.bargeInAndStop()
            }
            setVoiceEngineMode(com.example.voice.VoiceEngineMode.MUTED)
            if (isWakeWordManagerInitialized) {
                wakeWordManager.setStatusMessage("Assistant muted immediately via proximity gesture")
            }
        }
    }

    internal val _stagedPastedText = MutableStateFlow<String?>(null)
    val stagedPastedText: StateFlow<String?> = _stagedPastedText.asStateFlow()

    internal val _activateTextInputEvent = MutableStateFlow(0L)
    val activateTextInputEvent: StateFlow<Long> = _activateTextInputEvent.asStateFlow()

    internal val _focusComposerOnlyEvent = MutableStateFlow(0L)
    val focusComposerOnlyEvent: StateFlow<Long> = _focusComposerOnlyEvent.asStateFlow()

    fun requestActivateTextInput() {
        _activateTextInputEvent.value = _activateTextInputEvent.value + 1L
    }

    fun requestFocusComposerOnly() {
        markManualMicFocusRequested(1800L)
        _focusComposerOnlyEvent.value = _focusComposerOnlyEvent.value + 1L
    }

    fun stagePastedText(text: String) {
        _stagedPastedText.value = text
    }

    fun clearStagedPastedText() {
        _stagedPastedText.value = null
    }

    fun dismissInChatAcousticWarningBanner() {
        com.example.profile.AcousticProfileVaultManager.dismissInChatBanner(permanentForSession = true)
    }

    internal val _pendingComposerPrefillText = MutableStateFlow<String?>(null)
    val pendingComposerPrefillText: StateFlow<String?> = _pendingComposerPrefillText.asStateFlow()

    internal val _chatPdfPreviewSession = MutableStateFlow<com.example.nexus.engine.PdfPreviewRenderer.PdfPreviewSession?>(null)
    val chatPdfPreviewSession: StateFlow<com.example.nexus.engine.PdfPreviewRenderer.PdfPreviewSession?> = _chatPdfPreviewSession.asStateFlow()

    internal val _screenshotBanner = MutableStateFlow<StagedImageInfo?>(null)
    val screenshotBanner: StateFlow<StagedImageInfo?> = _screenshotBanner.asStateFlow()

    @Volatile
    internal var isScreenshotWatcherInitialized: Boolean = false
    val screenshotWatcher: ScreenshotWatcher by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        isScreenshotWatcherInitialized = true
        ScreenshotWatcher(getApplication()) { uri ->
            stageImage(uri)
        }
    }

    val chatImportWorker: ChatImportWorker by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ChatImportWorker(getApplication(), database.chatDao())
    }

    internal val _importProgressState = MutableStateFlow(ImportProgressState())
    val importProgressState: StateFlow<ImportProgressState> = _importProgressState.asStateFlow()

    internal val _wakeConversationSummary = MutableStateFlow<com.example.voice.WakeConversationSummary?>(null)
    val wakeConversationSummary: StateFlow<com.example.voice.WakeConversationSummary?> =
        _wakeConversationSummary.asStateFlow()

    internal var timerTickerJob: Job? = null

    internal val _openChatTimerSeconds = MutableStateFlow(0L)
    val openChatTimerSeconds: StateFlow<Long> = _openChatTimerSeconds.asStateFlow()

    internal val _isOpenChatTimerRunning = MutableStateFlow(false)
    val isOpenChatTimerRunning: StateFlow<Boolean> = _isOpenChatTimerRunning.asStateFlow()

    internal val _activeTimerChatIds = MutableStateFlow<Set<Long>>(emptySet())
    val activeTimerChatIds: StateFlow<Set<Long>> = _activeTimerChatIds.asStateFlow()

    internal val _liveTrackedSeconds = MutableStateFlow<Map<Long, Long>>(emptyMap())
    val liveTrackedSeconds: StateFlow<Map<Long, Long>> = _liveTrackedSeconds.asStateFlow()

    internal val _autoStopLimitSec = MutableStateFlow(0)
    val autoStopLimitSec: StateFlow<Int> = _autoStopLimitSec.asStateFlow()

    internal val _lastAudioPacketTimestampMs = MutableStateFlow(0L)
    val lastAudioPacketTimestampMs: StateFlow<Long> = _lastAudioPacketTimestampMs.asStateFlow()

    internal val _lastHeartbeatPingTime = MutableStateFlow(0L)
    val lastHeartbeatPingTime: StateFlow<Long> = _lastHeartbeatPingTime.asStateFlow()

    internal val _lastCouplerHandoffTime = MutableStateFlow(0L)
    val lastCouplerHandoffTime: StateFlow<Long> = _lastCouplerHandoffTime.asStateFlow()

    val userTurnBufferLimit: StateFlow<Int>
        get() = AppSettingsManager.maxBufferTurnsState
    val pinnedMessageIds: StateFlow<Set<Long>>
        get() = AppSettingsManager.pinnedMessageIds
    val bufferMetrics: StateFlow<BufferMetrics>
        get() = bufferManager.bufferMetrics

    val recordingAudioSource: Int = android.media.MediaRecorder.AudioSource.MIC

    val isLiveDuplexMode: StateFlow<Boolean>
        get() = wakeWordManager.isLiveDuplexMode
    @Volatile
    internal var isManualDictationOverrideActive: Boolean = false

    @Volatile
    internal var manualMicFocusRequestUntilElapsedMs: Long = 0L

    internal fun markManualMicFocusRequested(windowMs: Long = 1800L) {
        manualMicFocusRequestUntilElapsedMs = android.os.SystemClock.elapsedRealtime() + windowMs
    }

    internal fun isWithinManualMicFocusWindow(): Boolean {
        return android.os.SystemClock.elapsedRealtime() <= manualMicFocusRequestUntilElapsedMs
    }
    internal var handsFreeToggleClockMs: () -> Long = { android.os.SystemClock.elapsedRealtime() }
    internal var lastHandsFreeToggleAtMs: Long = 0L
    internal var windowFocusDebounceJob: Job? = null
    val isWakeWordEnrollmentRecording: StateFlow<Boolean>
        get() = wakeWordManager.isEnrollmentRecording
    internal val summaryGenerationInFlight: MutableSet<Long> =
        java.util.Collections.synchronizedSet(mutableSetOf())
    internal var adventureNetworkSyncJob: Job? = null
    internal var networkOnlineOverrideForTest: Boolean? = null

    internal val _deepSearchMatchedChatIds = MutableStateFlow<Set<Long>>(emptySet())
    val deepSearchMatchedChatIds: StateFlow<Set<Long>> = _deepSearchMatchedChatIds.asStateFlow()

    internal val _deepSearchMessageSnippets = MutableStateFlow<Map<Long, String>>(emptyMap())
    val deepSearchMessageSnippets: StateFlow<Map<Long, String>> = _deepSearchMessageSnippets.asStateFlow()

    internal var deepSearchJob: Job? = null

    val allReminders: StateFlow<List<com.example.reminder.ChatReminder>> =
        com.example.reminder.ContextualReminderManager.allReminders

    internal val _pendingReminderCandidate = MutableStateFlow<com.example.reminder.ReminderCandidate?>(null)
    val pendingReminderCandidate: StateFlow<com.example.reminder.ReminderCandidate?> =
        _pendingReminderCandidate.asStateFlow()

    val predefinedWakeWords: List<String> = com.example.voice.LocalKeywordSpotterEngine.PREDEFINED_WAKE_WORDS

    internal val _isTrainingCustomWakeTemplate = MutableStateFlow(false)
    val isTrainingCustomWakeTemplate: StateFlow<Boolean> = _isTrainingCustomWakeTemplate.asStateFlow()

    internal val _customWakeTemplateStatusMessage = MutableStateFlow<String?>(null)
    val customWakeTemplateStatusMessage: StateFlow<String?> = _customWakeTemplateStatusMessage.asStateFlow()

    val defaultWakeRoutingMode: StateFlow<com.example.util.DefaultWakeChatRoutingMode> =
        AppSettingsManager.defaultWakeRoutingMode
    val designatedWakeFavoriteChatId: StateFlow<Long?> =
        AppSettingsManager.designatedWakeFavoriteChatId

    internal val _locationPermissionState = MutableStateFlow(
        com.example.voice.PermissionGuard.checkLocationPermissionState(getApplication())
    )
    val locationPermissionState: StateFlow<com.example.voice.PermissionGuard.LocationPermissionState> =
        _locationPermissionState.asStateFlow()

    internal val smartReplyEngine: com.example.ai.SmartReplyEngine by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        com.example.ai.SmartReplyEngine()
    }
    internal var smartReplyJob: Job? = null
    internal val dismissedSmartReplyFingerprints = mutableSetOf<String>()

    internal val _smartReplyState = MutableStateFlow<com.example.ai.SmartReplyUiState>(com.example.ai.SmartReplyUiState.Idle)
    val smartReplyState: StateFlow<com.example.ai.SmartReplyUiState> = _smartReplyState.asStateFlow()

    val lowPowerModeEnabled: StateFlow<Boolean> = AppSettingsManager.lowPowerModeEnabled
    val screenOffBatterySaverEnabled: StateFlow<Boolean> = AppSettingsManager.screenOffBatterySaverEnabled
    val quietModeEnabled: StateFlow<Boolean> = AppSettingsManager.quietModeEnabled
    val promptFavoritesOnWake: StateFlow<Boolean> = AppSettingsManager.promptFavoritesOnWake
    val contextualRoutingEnabled: StateFlow<Boolean> = AppSettingsManager.contextualRoutingEnabled

    internal val _backgroundCueOnlyMode = MutableStateFlow(false)
    val backgroundCueOnlyMode: StateFlow<Boolean> = _backgroundCueOnlyMode.asStateFlow()

    internal val _isSleepMode = MutableStateFlow(false)
    val isSleepMode: StateFlow<Boolean> = _isSleepMode.asStateFlow()

    internal val _sleepModeReason = MutableStateFlow("")
    val sleepModeReason: StateFlow<String> = _sleepModeReason.asStateFlow()

    private val _cleanMainScreenModeEnabled = MutableStateFlow(false)
    val cleanMainScreenModeEnabled: StateFlow<Boolean> = _cleanMainScreenModeEnabled.asStateFlow()

    private val _handsFreeTaskVoiceEnabled = MutableStateFlow(false)
    val handsFreeTaskVoiceEnabled: StateFlow<Boolean> = _handsFreeTaskVoiceEnabled.asStateFlow()

    fun setCleanMainScreenModeEnabled(enabled: Boolean) {
        viewModelScope.launch {
            com.example.util.TasksDataStoreManager.setCleanMainScreenModeEnabled(getApplication(), enabled)
        }
    }

    fun setHandsFreeTaskVoiceEnabled(enabled: Boolean) {
        viewModelScope.launch {
            com.example.util.TasksDataStoreManager.setHandsFreeTaskVoiceEnabled(getApplication(), enabled)
        }
    }

    init {
        AppSettingsManager.ensureInitialized(getApplication())
        com.example.haptics.HapticFeedbackManager.initContext(getApplication())
        com.example.haptics.HapticLightPreferenceRepository.hydrateHapticAndVisualTogglesFromLocalStore(
            context = getApplication(),
            isHapticEnabled = localSettingsBootSnapshot.isHapticEnabled,
            isVisualPulseEnabled = localSettingsBootSnapshot.isVisualPulseEnabled
        )
        viewModelScope.launch(Dispatchers.IO) {
            val appCtx = getApplication<Application>()
            runCatching {
                appPrefs.edit().remove(KEY_PERSISTED_ACTIVE_CHAT_ID).apply()
                com.example.voice.VoiceGestureManager.init(appCtx)
                AppSettingsManager.setAssistantVoiceEnabled(appCtx, localSettingsBootSnapshot.isTtsEnabled)
                AppSettingsManager.setSelectedOrionVoicePersona(
                    appCtx,
                    localSettingsBootSnapshot.selectedNeuralVoiceProfile
                )
                if (localSettingsBootSnapshot.selectedTtsEngine.isNotBlank()) {
                    AppSettingsManager.setSelectedTtsEngine(
                        appCtx,
                        localSettingsBootSnapshot.selectedTtsEngine
                    )
                }
                if (localSettingsBootSnapshot.selectedTtsVoiceName.isNotBlank()) {
                    AppSettingsManager.setSelectedTtsVoiceName(
                        appCtx,
                        localSettingsBootSnapshot.selectedTtsVoiceName
                    )
                }
                AppSettingsManager.setTtsSpeechRate(appCtx, localSettingsBootSnapshot.ttsSpeechRate)
                AppSettingsManager.setTtsSpeechPitch(appCtx, localSettingsBootSnapshot.ttsSpeechPitch)
                AppSettingsManager.setWakeWordSensitivityThreshold(
                    appCtx,
                    localSettingsBootSnapshot.autoCalibration.wakeSensitivityThreshold
                )
            }
            runCatching {
                com.example.util.KeywordDictionaryLogManager.ensureInitialized(appCtx)
            }
            runCatching {
                com.example.voice.AudioRouteMonitor.registerAudioDeviceCallback(appCtx)
            }
        }
        com.example.voice.AudioRouteMonitor.setOnOutputRouteUpdatedListener {
            if (isExoPlayerInitialized) {
                viewModelScope.launch(Dispatchers.Main.immediate) {
                    runCatching {
                        exoPlayer.setPreferredAudioDevice(
                            com.example.voice.AudioRouteMonitor.resolvePreferredOutputDevice(getApplication())
                        )
                    }
                }
            }
        }
        com.example.util.LocalSettingsAndVoiceStore.seedFromFirestoreOnceIfLocalMissingAsync(getApplication()) { seeded ->
            viewModelScope.launch(Dispatchers.Main.immediate) {
                _isAutoSpeakEnabled.value = seeded.isTtsEnabled
                _selectedVoice.value = seeded.selectedNeuralVoiceProfile
                runCatching {
                    com.example.voice.VoiceEngineMode.valueOf(seeded.voiceEngineMode)
                }.getOrNull()?.let { _voiceEngineMode.value = it }
                _wakeWordSensitivity.value = seeded.autoCalibration.micGainSensitivity.coerceIn(0.50f, 0.98f)
                com.example.haptics.HapticLightPreferenceRepository.hydrateHapticAndVisualTogglesFromLocalStore(
                    context = getApplication(),
                    isHapticEnabled = seeded.isHapticEnabled,
                    isVisualPulseEnabled = seeded.isVisualPulseEnabled
                )
            }
        }

        com.example.voice.AudioStateMediator.registerHandsFreePlaybackHooks(
            isHandsFreeActive = {
                _isHandsFreeActive.value && !_isSleepMode.value && !lowPowerModeEnabled.value
            },
            onPauseForPlayback = { reason ->
                pauseHandsFreeMicForUserPlayback(reason)
            },
            onResumeAfterPlayback = { reason ->
                resumeHandsFreeMicAfterUserPlayback(reason)
            }
        )
        com.example.voice.AudioStateMediator.registerVoiceSessionSyncHook { forceLowPowerOverride, reason ->
            val isSpeakingNow = (isTextToSpeechManagerInitialized && textToSpeechManager.isSpeaking.value) ||
                (isStreamingVoicePlayerInitialized && streamingVoicePlayer.isPlaying.value)
            when {
                isSpeakingNow || _isGenerating.value || speechRecognitionCoordinator.isTurnProcessingLocked ->
                    com.example.voice.VoiceSessionState.PROCESSING_TTS
                _isInChatDictationActive.value || speechRecognitionCoordinator.isListening.value ->
                    com.example.voice.VoiceSessionState.LISTENING
                forceLowPowerOverride && _isHandsFreeActive.value && !_isSleepMode.value -> {
                    viewModelScope.launch(Dispatchers.Main.immediate) {
                        _recentVoiceErrorLabel.value = null
                        _isVoiceReconnectingHint.value = false
                        speechRecognitionCoordinator.setProcessingState(false, lockForActiveTurn = false)
                        com.example.voice.WakeWordVoiceService.setBatterySaverPaused(false)
                        rearmHandsFreeListeningIfEligible(reason = "manual_flush_sync_override:$reason")
                    }
                    com.example.voice.VoiceSessionState.LISTENING
                }
                else -> {
                    viewModelScope.launch(Dispatchers.Main.immediate) {
                        _recentVoiceErrorLabel.value = null
                        _isVoiceReconnectingHint.value = false
                        speechRecognitionCoordinator.setProcessingState(false, lockForActiveTurn = false)
                    }
                    com.example.voice.VoiceSessionState.IDLE
                }
            }
        }
        com.example.voice.AudioStateMediator.registerVoiceSessionAutoResetHooks(
            onAttemptRecovery = { attempt, errorLabel ->
                val canRecover = !_isSleepMode.value &&
                    !lowPowerModeEnabled.value &&
                    !speechRecognitionCoordinator.manualStopLatched.get() &&
                    (_isHandsFreeActive.value || _isInChatDictationActive.value)
                if (!canRecover) {
                    false
                } else {
                    viewModelScope.launch(Dispatchers.Main.immediate) {
                        if (!speechRecognitionCoordinator.isListening.value && !speechRecognitionCoordinator.hasPendingRestart) {
                            if (_isInChatDictationActive.value) {
                                speechRecognitionCoordinator.startListening(
                                    userInitiated = false,
                                    bypassRateLimit = true,
                                    reason = "audio_mediator_auto_reset_dictation_$attempt"
                                )
                            } else if (_isHandsFreeActive.value) {
                                rearmHandsFreeListeningIfEligible(
                                    reason = "audio_mediator_auto_reset_attempt_${attempt}_$errorLabel"
                                )
                            }
                        }
                    }
                    true
                }
            },
            onSettleToIdle = { reason ->
                viewModelScope.launch(Dispatchers.Main.immediate) {
                    _isVoiceReconnectingHint.value = false
                    _recentVoiceErrorLabel.value = null
                    performUnconditionalVoiceTeardown(
                        reason = "auto_reset_idle:$reason",
                        keepDraft = true,
                        enterProcessingTurn = false,
                        abandonAudioFocus = false
                    )
                    ReplyNotificationHelper.dismissVoiceHealthAlertNotification(getApplication())
                }
            }
        )
        com.example.voice.BatterySaverMonitorWorker.registerVoiceComponents(
            coordinator = speechRecognitionCoordinator,
            audioRecorder = audioRecorder,
            activeUseChecker = {
                _isInChatDictationActive.value ||
                    _isGenerating.value ||
                    (isTextToSpeechManagerInitialized && textToSpeechManager.isSpeaking.value) ||
                    (isStreamingVoicePlayerInitialized && streamingVoicePlayer.isPlaying.value)
            }
        )
        com.example.voice.AudioStateMediator.setHandsFreeAutoLoopArmed(
            _isHandsFreeActive.value && !_isSleepMode.value && !lowPowerModeEnabled.value
        )

        viewModelScope.launch {
            voiceActivityState.collect { indicator ->
                val handsFreeActive = _isHandsFreeActive.value &&
                    !_isSleepMode.value &&
                    !lowPowerModeEnabled.value
                val currentSessionState = com.example.voice.AudioStateMediator.voiceSessionState.value
                val mappedActivityState = when {
                    (handsFreeActive || _isInChatDictationActive.value) &&
                        (indicator.phase == com.example.voice.VoiceActivityPhase.ERROR_OFFLINE ||
                            indicator.phase == com.example.voice.VoiceActivityPhase.PAUSED) -> {
                        when {
                            currentSessionState == com.example.voice.VoiceSessionState.PROCESSING_TTS ||
                                _isGenerating.value ||
                                speechRecognitionCoordinator.isTurnProcessingLocked -> {
                                com.example.voice.VoiceActivityState.PROCESSING
                            }
                            _isInChatDictationActive.value -> com.example.voice.VoiceActivityState.DICTATING
                            else -> com.example.voice.VoiceActivityState.LISTENING
                        }
                    }
                    else -> com.example.voice.VoiceActivityState.fromIndicatorState(indicator)
                }
                com.example.voice.AudioStateMediator.updateVoiceActivityState(
                    newState = mappedActivityState,
                    source = "MainViewModel.voiceActivityState"
                )
            }
        }

        viewModelScope.launch {
            var previousNetConnected = networkStatusTracker.networkState.value.isConnected
            networkStatusTracker.networkState.collect { netState ->
                val isListeningMode = !_isSleepMode.value && !lowPowerModeEnabled.value && (
                    _isHandsFreeActive.value ||
                        isPassiveEngineActivelyListening.value ||
                        _isInChatDictationActive.value
                    )
                if (!netState.isConnected && previousNetConnected && isListeningMode) {
                    _recentVoiceErrorLabel.value = "Network Lost"
                    _isVoiceReconnectingHint.value = true
                    val appCtx = getApplication<Application>()
                    ReplyNotificationHelper.notifyVoiceHealthAlertIfListening(
                        context = appCtx,
                        isListeningModeActive = true,
                        title = appCtx.getString(com.example.R.string.voice_health_network_lost_title),
                        message = appCtx.getString(com.example.R.string.voice_health_network_lost_body),
                        alertKey = "network_lost",
                        errorCode = android.speech.SpeechRecognizer.ERROR_NETWORK,
                        coordinatorLoopState = if (_isInChatDictationActive.value) {
                            com.example.voice.SpeechRecognitionCoordinator.SpeechLoopUiState.DICTATING
                        } else {
                            com.example.voice.SpeechRecognitionCoordinator.SpeechLoopUiState.PASSIVE_LISTENING
                        }
                    )
                } else if (netState.isConnected && !previousNetConnected) {
                    if (_recentVoiceErrorLabel.value == "Network Lost") {
                        _recentVoiceErrorLabel.value = null
                    }
                    _isVoiceReconnectingHint.value = false
                    ReplyNotificationHelper.dismissVoiceHealthAlertNotification(getApplication())
                    viewModelScope.launch(Dispatchers.IO) {
                        runCatching {
                            googleTasksRepository.flushOfflineMutationQueue(bypassBatteryGuard = false)
                        }
                    }
                }
                previousNetConnected = netState.isConnected
            }
        }

        viewModelScope.launch {
            com.example.util.TasksDataStoreManager.observeConfig(getApplication()).collect { config ->
                _cleanMainScreenModeEnabled.value = config.cleanMainScreenModeEnabled
                _handsFreeTaskVoiceEnabled.value = config.handsFreeTaskVoiceEnabled
            }
        }

        viewModelScope.launch {
            AppSettingsManager.maxBufferTurnsState.collect { limit ->
                if (isBufferManagerInitialized) {
                    bufferManager.syncMaxBufferTurnsFromSettings(limit)
                }
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
            chatImportWorker.progressState.collect { state ->
                _importProgressState.value = state
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                com.example.util.ContactChatManager.ensureInitialized(getApplication())
            }
        }

        viewModelScope.launch {
            com.example.util.WakeWordDataStoreManager.observeCustomWakeWord(getApplication()).collect { phrase ->
                if (phrase.isNotBlank()) {
                    com.example.voice.WakeWordVoiceService.setCustomWakeWord(
                        phrase = phrase,
                        context = getApplication()
                    )
                }
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                com.example.profile.AcousticProfileVaultManager.ensureInitialized(getApplication())
            }
        }

        viewModelScope.launch {
            var isFirstEmission = true
            combine(
                com.example.util.WakeWordDataStoreManager.observeWakeSensitivityConfig(getApplication()),
                com.example.profile.AcousticProfileVaultManager.activeVault
                    .map { it.activeSlot == com.example.profile.AcousticProfileSlot.DEVELOPER }
                    .distinctUntilChanged()
            ) { config, isDeveloperSlot ->
                config.resolveEffectiveThreshold(isDeveloperSlot)
            }.distinctUntilChanged().collect { effective ->
                if (!isFirstEmission || !hasExplicitSensitivityUpdate) {
                    _wakeWordSensitivity.value = effective.coerceIn(0.50f, 0.98f)
                    AppSettingsManager.setWakeWordSensitivityThreshold(getApplication(), effective)
                }
                isFirstEmission = false
            }
        }

        wakeWordManager.onSleepModeChanged = { sleeping, reason ->
            _isSleepMode.value = sleeping
            _sleepModeReason.value = if (sleeping) reason else ""
        }

        wakeWordManager.onHandsFreePartialText = { partialText ->
            if (!_isNavigatingViaVoiceCommand.value && !speechRecognitionCoordinator.isManualHoldActive) {
                _dictationPreviewText.value = partialText
                _currentDraftText.value = partialText
            }
        }

        wakeWordManager.onHandsFreeSend = { rawFinal ->
            val cleanPrompt = sanitizeValidWakeQuery(rawFinal)
            if (!cleanPrompt.isNullOrBlank() && !_isGenerating.value && !_isNavigatingViaVoiceCommand.value) {
                viewModelScope.launch(Dispatchers.Main.immediate) {
                    if (!executeInChatVoiceActionCommand(cleanPrompt, _currentChatId.value)) {
                        sendMessage(text = cleanPrompt, triggeredByWakeWord = true)
                    }
                }
            }
        }

        wakeWordManager.onHandsFreeHeartbeat = {
            _lastHeartbeatPingTime.value = System.currentTimeMillis()
        }

        wakeWordManager.onBargeInDetected = {
            stopSpeaking()
            completeVoiceTurnAndRearmIfIdle("barge_in_detected")
        }

        wakeWordManager.onStopSpeechRecognizerForWakeHandoff = {
            stopSpeechRecognizerInternal(markIntentionallyPaused = false)
        }

        wakeWordManager.onAudioPacketCaptured = { packet ->
            _lastAudioPacketTimestampMs.value = packet.presentationTimestampMs
        }

        wakeWordManager.onAudioFocusChangeCallback = { focusChange ->
            speechRecognitionCoordinator.handleAudioFocusChange(focusChange)
        }

        wakeWordManager.onWakeAudioHandoff = { handoffBytes ->
            if (handoffBytes.isNotEmpty()) {
                synchronized(voicePcmOutputStream) {
                    voicePcmOutputStream.write(handoffBytes)
                }
            }
        }

        wakeWordManager.onChatTurnCompleted = {
            _isInChatDictationActive.value = false
            _isInternalDictationActive.value = false
            _dictationPreviewText.value = ""
            _isWakeHandoffInProgress.value = false
            isManualDictationOverrideActive = false
            speechRecognitionCoordinator.setInChatDictationMode(false, forceClearWakeLatch = true)
        }

        wakeWordManager.onWakeForceReset = { chatId, chatTitle, keyword, sanitizedQuery ->
            isManualDictationOverrideActive = false
            _currentDraftText.value = ""
            _dictationPreviewText.value = ""
            viewModelScope.launch(Dispatchers.Main.immediate) {
                handleIncomingBackgroundWakeIntent(
                    matchedPhrase = keyword,
                    explicitTargetChatId = chatId.takeIf { it > 0L },
                    initialQuery = sanitizedQuery,
                    autoStartListening = sanitizedQuery.isNullOrBlank()
                )
            }
        }

        com.example.voice.PermissionGuard.onBatteryOptimizationRestrictedDetected = { status, _ ->
            triggerBatteryOptimizationAlert(status = status, showDialog = true)
        }

        com.example.voice.WakeWordVoiceService.onDiagnosticTraceCallback = { stage, details ->
            speechRecognitionCoordinator.recordTrace(stage = stage, details = details)
        }

        com.example.voice.WakeWordVoiceService.onAudioFocusOwnershipChangedCallback = { granted ->
            wakeWordManager.syncExternalAudioFocusState(granted)
        }

        com.example.voice.WakeWordVoiceService.onServiceListeningStateChangedCallback = { svcListening ->
            if (!speechRecognitionCoordinator.isListening.value) {
                val status = if (svcListening) {
                    "Listening for wake word (Hands-Free Service)..."
                } else {
                    null
                }
                wakeWordManager.updateExternalListeningState(svcListening, status)
            }
        }

        com.example.voice.WakeWordVoiceService.onWakeWordDetectedCallback = { matchResult ->
            val explicitTargetId = matchResult.wakeWord.effectiveTargetChatId?.takeIf { it > 0L }
            val followUpQuery = matchResult.followUpQuery?.trim()?.takeIf { it.isNotBlank() }
            val matchedPhrase = matchResult.matchedPhrase.ifBlank { matchResult.wakeWord.phrase }
            viewModelScope.launch(Dispatchers.Main.immediate) {
                handleIncomingBackgroundWakeIntent(
                    matchedPhrase = matchedPhrase,
                    explicitTargetChatId = explicitTargetId,
                    initialQuery = followUpQuery,
                    autoStartListening = followUpQuery.isNullOrBlank()
                )
            }
        }

        com.example.voice.WakeWordVoiceService.onDeepLinkOrThreeWordRouteCallback = { route ->
            viewModelScope.launch(Dispatchers.Main.immediate) {
                executeThreeWordVoiceRoute(route)
            }
        }

        com.example.voice.WakeWordVoiceService.onPersonaWakeTriggeredCallback = { personaProfile ->
            viewModelScope.launch(Dispatchers.Main.immediate) {
                openOrLaunchPersonaProfile(personaProfile)
            }
        }

        com.example.voice.WakeWordVoiceService.onHardwareShortcutVoiceCaptureRequested = { sourceLabel ->
            com.example.voice.HardwareShortcutManager.recordTriggeredSource(sourceLabel)
            viewModelScope.launch(Dispatchers.Main.immediate) {
                if (_isSleepMode.value) {
                    exitSleepModeAndResumeListening(reason = "Triggered by $sourceLabel")
                }
                val screen = _currentScreen.value
                if (screen is com.example.Screen.Chat) {
                    if (!_isInChatDictationActive.value) {
                        onUserTappedInChatMicButton()
                    }
                } else {
                    if (!_isHandsFreeActive.value) {
                        toggleHandsFreeVoice(true)
                    } else {
                        speechRecognitionCoordinator.startListening(userInitiated = true)
                    }
                }
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                com.example.coupler.ChromeBridgeSocketManager.start(getApplication())
            }
        }
        viewModelScope.launch {
            kotlinx.coroutines.yield()
            runCatching { systemClipboardMonitor.startListening() }
        }
    }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                com.example.data.model.MessagePayloadOffloadManager.initialize(getApplication())
                com.example.analytics.WakeAndCommandAnalyticsManager.ensureInitialized(getApplication())
                com.example.voice.HardwareShortcutManager.ensureInitialized(getApplication())
            }
            runCatching {
                com.example.data.model.MessagePayloadOffloadManager.runStartupOversizedRowGuard(
                    context = getApplication(),
                    messageDao = database.messageDao(),
                    chatDao = database.chatDao()
                )
            }
            runCatching {
                com.example.reminder.ContextualReminderManager.initialize(getApplication())
            }
            runCatching {
                AppSettingsManager.getDefaultWakeRoutingMode(getApplication())
                AppSettingsManager.getDesignatedWakeFavoriteChatId(getApplication())
            }
            runCatching {
                voiceSettingsRepository.startBackgroundOrphanSync(
                    pinnedIdsFlow = AppSettingsManager.pinnedMessageIds,
                    chatsFlow = allChats,
                    messagesChangeSignalFlow = messageRepository.allMessages,
                    loadMessagesForChat = { chatId -> messageRepository.getMessagesForChatSync(chatId) },
                    resolveChatIdForMessage = { messageId -> messageRepository.getMessageByIdSync(messageId)?.chatId }
                )
            }
            runCatching {
                com.example.tasks.PrioritizedMessageTaskListenerService.start(
                    context = getApplication(),
                    messagesFlow = messageRepository.observeAllMessages(),
                    chatPriorityMapFlow = AppSettingsManager.chatPriorityMap,
                    pinnedMessageIdsFlow = AppSettingsManager.pinnedMessageIds,
                    tasksRepository = googleTasksRepository,
                    scope = viewModelScope
                )
            }
            runCatching {
                com.example.mesh.MeshPreferencesStore.ensureInitialized(getApplication())
                com.example.mesh.MeshCommandDispatcher.refreshPeerStatus(getApplication())
            }
            while (isActive) {
                try {
                    com.example.reminder.ContextualReminderManager.evaluateAndFireDueReminders(
                        context = getApplication(),
                        onVoiceAnnouncement = { dueReminder ->
                            if (_isAutoSpeakEnabled.value && !_isGenerating.value) {
                                viewModelScope.launch(Dispatchers.Main.immediate) {
                                    speakMessage("Reminder: ${dueReminder.taskText}")
                                }
                            }
                        }
                    )
                } catch (_: Throwable) {
                }
                delay(15_000L)
            }
        }
        viewModelScope.launch {
            AppSettingsManager.proximityGestureMuteEnabledState.collect { enabled ->
                if (enabled) {
                    if (isActivityResumed || isAppInForeground) {
                        proximityGestureController.startMonitoring()
                    }
                } else if (isProximityGestureControllerInitialized) {
                    proximityGestureController.stopMonitoring()
                }
            }
        }
        com.example.util.SyncErrorAndFlushCoordinator.onClearUiErrorsCallback = {
            clearAllErrors(clearCoordinatorToo = false)
        }
        com.example.util.SyncErrorAndFlushCoordinator.onFlushActiveCloudCallback = {
            flushActiveChatToCloud(null)
        }
        viewModelScope.launch {
            _currentUserUid.collect { uid ->
                if (!uid.isNullOrBlank()) {
                    com.example.mesh.MeshCloudSyncRepository.publishCaptureNodePresence(
                        context = getApplication(),
                        isOnline = true
                    )
                } else {
                    com.example.mesh.MeshCloudSyncRepository.stopRealtimeObservers()
                }
            }
        }
    }

    internal fun tearDownForTest() {
        runCatching { viewModelScope.coroutineContext[Job]?.cancelChildren() }
        onCleared()
    }

    override fun onCleared() {
        super.onCleared()
        com.example.mesh.MeshCloudSyncRepository.stopRealtimeObservers()
        com.example.util.SyncErrorAndFlushCoordinator.onClearUiErrorsCallback = null
        com.example.util.SyncErrorAndFlushCoordinator.onFlushActiveCloudCallback = null
        activeTurnWatchdogJob?.cancel()
        activeGenerationJob?.cancel()
        deepSearchJob?.cancel()
        smartReplyJob?.cancel()
        adventureSaveSentinelJob?.cancel()
        adventureNetworkSyncJob?.cancel()
        timerTickerJob?.cancel()
        voiceNavigationSettleJob?.cancel()
        uiMicDebounceJob?.cancel()
        windowFocusDebounceJob?.cancel()
        wakeHandoffAutoHideJob?.cancel()
        wakeHandoffWatchdogJob?.cancel()
        postWakeListeningTimeoutJob?.cancel()
        dictionaryConfirmationJob?.cancel()
        if (isProximityGestureControllerInitialized) {
            runCatching { proximityGestureController.stopMonitoring() }
        }
        nonAuditoryNavigationGate.dispose()
        com.example.voice.AudioStateMediator.setNonAuditoryNavigationGateActive(false)
        audioSleepTimerJob?.cancel()
        progressJob?.cancel()
        cloudSyncJob?.cancel()

        runCatching { destroySpeechRecognizerInternal() }
        if (isExoPlayerInitialized) {
            runCatching { exoPlayer.release() }
        }
        runCatching { releaseExoPlaybackLease("viewmodel_cleared") }
        if (isWakeWordManagerInitialized) {
            runCatching { wakeWordManager.destroy() }
        }
        if (isStreamingVoicePlayerInitialized) {
            runCatching { streamingVoicePlayer.release() }
        }
        if (isTextToSpeechManagerInitialized) {
            runCatching { textToSpeechManager.shutdown() }
        }
        if (isScreenshotWatcherInitialized) {
            runCatching { screenshotWatcher.stopWatching() }
        }
        if (isSystemClipboardMonitorInitialized) {
            runCatching { systemClipboardMonitor.stopListening() }
        }
        runCatching { audioRecorder.stopAndReleaseHardware() }
        runCatching { snippetPlayer.release() }
        runCatching { com.example.voice.AudioStateMediator.forceReleaseAllPlaybackSessions("viewmodel_cleared") }
        runCatching { localSyncServer.stop() }
        runCatching { nexusBridgeClient.unbind() }
        runCatching { networkStatusTracker.stopTracking() }
        runCatching { com.example.voice.VoicePackCloudSyncManager.stopListening() }
        runCatching { com.example.tasks.PrioritizedMessageTaskListenerService.stop() }
        runCatching {
            _chatPdfPreviewSession.value?.closeCleanup()
            _chatPdfPreviewSession.value = null
        }
    }
}

private data class Tuple5<A, B, C, D, E>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D,
    val fifth: E
)

private data class Quad4<A, B, C, D>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D
)
