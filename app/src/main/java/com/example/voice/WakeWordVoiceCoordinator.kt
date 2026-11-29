package com.example.voice

import android.content.Context
import android.media.AudioManager
import com.example.data.model.ChatSession
import com.example.data.model.TriggerType
import com.example.data.model.WakeWord
import com.example.haptics.HapticManager
import com.example.util.AppSettingsManager
import com.example.util.WakeWordDataStoreManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Unified facade coordinating local keyword-to-chat wake-word spotting, microphone ownership
 * synchronization, passive `AudioFocus` retention (`AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`),
 * post-UI-dictation auto-rearm, Battery Saver polling throttling, and unified sensitivity sync.
 *
 * Bridges:
 * - [LocalKeywordSpotterEngine] (on-device hybrid acoustic + phonetic spotter)
 * - [WakeWordRoutingEngine] (multi-tier keyword -> `ChatSession` ID routing & last-10 audit log)
 * - [WakeWordManager] (16 kHz PCM capture & standby state)
 * - [SpeechRecognitionCoordinator] (Android `SpeechRecognizer` loop & mutex telemetry)
 * - [WakeWordVoiceService] (foreground microphone service & `AudioFocus` lease)
 * - [AudioStateMediator] & [HapticManager] (delay-synced confidence haptics & error feedback)
 */
class WakeWordVoiceCoordinator(
    private val context: Context,
    private val wakeWordManager: WakeWordManager,
    private val speechRecognitionCoordinator: SpeechRecognitionCoordinator,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val isHandsFreeRadarEnabledProvider: () -> Boolean = { true },
    private val isSleepingOrBatteryPausedProvider: () -> Boolean = {
        WakeWordVoiceService.isSleepModeGlobal.value ||
            BatterySaverMonitorWorker.isPausedByBatterySaver.value
    }
) {
    companion object {
        const val NORMAL_BACKGROUND_POLLING_INTERVAL_MS = 250L
        const val BATTERY_SAVER_POLLING_INTERVAL_MS = 1200L
        const val DEEP_SAVER_POLLING_INTERVAL_MS = 2400L

        const val BYPASS_MANUAL_MIC_PRIORITY_OVERRIDE = "manual_mic_priority_override"
        const val REASON_SERVICE_RESUMED_AFTER_UI_MIC =
            SpeechRecognitionCoordinator.REASON_SERVICE_RESUMED_AFTER_UI_MIC

        fun normalizeKeywordKey(raw: String): String {
            return raw.trim()
                .lowercase(Locale.ROOT)
                .replace(Regex("[^a-z0-9\\s]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
        }
    }

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _isHandsFreeRadarActive = MutableStateFlow(false)
    val isHandsFreeRadarActive: StateFlow<Boolean> = _isHandsFreeRadarActive.asStateFlow()

    private val _keywordToChatIdMap = MutableStateFlow<Map<String, Long>>(emptyMap())
    val keywordToChatIdMap: StateFlow<Map<String, Long>> = _keywordToChatIdMap.asStateFlow()

    private val _effectivePollingIntervalMs = MutableStateFlow(NORMAL_BACKGROUND_POLLING_INTERVAL_MS)
    val effectivePollingIntervalMs: StateFlow<Long> = _effectivePollingIntervalMs.asStateFlow()

    val micOwner: StateFlow<VoiceMicOwner> = AudioStateMediator.micOwner

    val passiveAudioFocusGainMode: Int = AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK

    init {
        scope.launch {
            BatterySaverMonitorWorker.batterySaverUiState.collect { batteryState ->
                refreshPollingInterval(batteryState)
            }
        }
        scope.launch {
            WakeWordDataStoreManager.screenOffBatterySaverState.collect {
                refreshPollingInterval(BatterySaverMonitorWorker.batterySaverUiState.value)
            }
        }
    }

    /**
     * Rebuilds the normalized spoken-keyword -> `ChatSession.id` lookup table from active
     * [ChatSession.wakeWord] bindings, [WakeWord] table rows (`TriggerType.CHAT`), and the
     * primary DataStore custom wake-word target.
     */
    fun syncKeywordRoutingTable(
        chats: List<ChatSession>,
        configuredWakeWords: List<WakeWord> = emptyList()
    ): Map<String, Long> {
        val activeChats = chats.filter { !it.isDeleted && it.id > 0L }
        val activeChatIds = activeChats.map { it.id }.toSet()
        val mapping = LinkedHashMap<String, Long>()

        for (chat in activeChats) {
            val key = normalizeKeywordKey(chat.wakeWord)
            if (key.isNotBlank() && !mapping.containsKey(key)) {
                mapping[key] = chat.id
            }
        }

        for (wake in configuredWakeWords) {
            if (!wake.isEnabled || wake.isDeleted || wake.triggerType != TriggerType.CHAT) continue
            val targetId = wake.effectiveTargetChatId?.takeIf { it in activeChatIds }
                ?: activeChats.firstOrNull {
                    wake.chatTitle.isNotBlank() && it.title.equals(wake.chatTitle.trim(), ignoreCase = true)
                }?.id
            val key = normalizeKeywordKey(wake.phrase)
            if (targetId != null && key.isNotBlank()) {
                mapping[key] = targetId
            }
        }

        val dataStoreConfig = WakeWordDataStoreManager.customWakeWordConfigState.value
        val dsTargetId = dataStoreConfig.targetChatId?.takeIf { it in activeChatIds }
        val dsKey = normalizeKeywordKey(dataStoreConfig.phrase)
        if (dsTargetId != null && dsKey.isNotBlank() && !mapping.containsKey(dsKey)) {
            mapping[dsKey] = dsTargetId
        }

        _keywordToChatIdMap.value = mapping
        return mapping
    }

    /**
     * Resolves a direct `ChatSession.id` mapped to [spokenPhrase] (exact or sliding-window match).
     */
    fun resolveMappedChatIdForKeyword(
        spokenPhrase: String,
        threshold: Float = wakeWordManager.wakeWordSensitivity
    ): Pair<String, Long>? {
        val cleanInput = normalizeKeywordKey(spokenPhrase)
        if (cleanInput.isBlank()) return null
        val table = _keywordToChatIdMap.value
        if (table.isEmpty()) return null

        table[cleanInput]?.let { return cleanInput to it }

        var bestEntry: Pair<String, Long>? = null
        var bestScore = 0f
        for ((keyword, chatId) in table) {
            val sim = LocalKeywordSpotterEngine.computeBestSlidingWindowSimilarity(
                transcript = cleanInput,
                targetWakePhrase = keyword
            )
            if (sim >= threshold.coerceIn(0.45f, 0.98f) && sim > bestScore) {
                bestScore = sim
                bestEntry = keyword to chatId
            }
        }
        return bestEntry
    }

    /**
     * Updates whether Hands-Free Radar is enabled and synchronizes unified listening indicators.
     */
    fun setHandsFreeRadarActive(active: Boolean) {
        _isHandsFreeRadarActive.value = active
        if (!active && !speechRecognitionCoordinator.isInChatDictationMode) {
            _isListening.value = false
            wakeWordManager.isExternalSpeechRecognizerActive = false
            wakeWordManager.updateExternalListeningState(false, null)
            AudioStateMediator.updateMicOwner(VoiceMicOwner.NONE)
        }
    }

    /**
     * Invoked when `SpeechRecognizer.onReadyForSpeech` fires.
     *
     * Fixes `SERVICE_SR_READY_ABORTED_PAUSED`:
     * - Never forces `PAUSED_OR_IDLE` when `bypassReason == "manual_mic_priority_override"` or
     *   [WakeWordVoiceService.isManualMicPriorityOverrideActive] is true.
     * - Synchronizes `WakeWordManager.isListening` and `SpeechRecognitionCoordinator.isListening`
     *   through a unified [VoiceMicOwner] lease so neither manager enters a split listening state.
     */
    fun onSpeechRecognizerReady(
        bypassReason: String? = null,
        isDictating: Boolean = speechRecognitionCoordinator.isInChatDictationMode,
        statusLabel: String = "Listening for wake word"
    ): Boolean {
        val manualOverride = bypassReason == BYPASS_MANUAL_MIC_PRIORITY_OVERRIDE ||
            WakeWordVoiceService.isManualMicPriorityOverrideActive
        if (!manualOverride && isSleepingOrBatteryPausedProvider()) {
            _isListening.value = false
            wakeWordManager.isExternalSpeechRecognizerActive = false
            wakeWordManager.updateExternalListeningState(false, null)
            AudioStateMediator.updateMicOwner(VoiceMicOwner.NONE)
            return false
        }

        if (manualOverride) {
            WakeWordVoiceService.setIntentionallyPaused(false)
        }

        wakeWordManager.isExternalSpeechRecognizerActive = true
        wakeWordManager.updateExternalListeningState(true, statusLabel)
        _isListening.value = true
        val owner = if (isDictating) {
            VoiceMicOwner.DICTATING
        } else {
            VoiceMicOwner.COORDINATOR_PASSIVE
        }
        AudioStateMediator.updateMicOwner(owner)
        return true
    }

    /**
     * Handles the state transition from UI Dictation / Speech-to-Text or transient `AudioFocus`
     * interruption back to `PASSIVE_LISTENING`.
     *
     * Fixes premature `abandonAudioFocus()` & post-dictation deadlock:
     * 1. NEVER calls `abandonAudioFocus()` while Hands-Free Radar (`isHandsFreeRadarActive`) is active;
     *    retains `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` via [WakeWordVoiceService.ensurePassiveStandbyAudioFocusHeld].
     * 2. When `reason == "service_resumed_after_ui_mic"` (or audio focus recovers), clears manual mic
     *    override, explicitly sets `WakeManager.isListening = true`, and immediately re-arms the
     *    passive capture loop without waiting for a touch event or TTS completion.
     */
    fun transitionToPassiveListening(
        reason: String = REASON_SERVICE_RESUMED_AFTER_UI_MIC,
        rearmCaptureLoop: Boolean = true
    ): Boolean {
        val radarActive = _isHandsFreeRadarActive.value || isHandsFreeRadarEnabledProvider()
        _isHandsFreeRadarActive.value = radarActive

        if (!radarActive || isSleepingOrBatteryPausedProvider()) {
            _isListening.value = false
            wakeWordManager.isExternalSpeechRecognizerActive = false
            wakeWordManager.updateExternalListeningState(false, null)
            AudioStateMediator.updateMicOwner(VoiceMicOwner.NONE)
            return false
        }

        // 1. Retain passive standby AudioFocus (AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK) — NEVER abandon!
        val focusHeld = WakeWordVoiceService.ensurePassiveStandbyAudioFocusHeld(context)
        wakeWordManager.syncExternalAudioFocusState(focusHeld || wakeWordManager.hasAudioFocus.value)

        // 2. Clear manual UI dictation override and synchronize both managers to listening = true
        if (reason == REASON_SERVICE_RESUMED_AFTER_UI_MIC ||
            reason.contains("audiofocus", ignoreCase = true) ||
            reason.contains("dictation", ignoreCase = true)
        ) {
            WakeWordVoiceService.setManualMicPriorityOverrideActive(false)
        }

        wakeWordManager.setUserVoiceTurn(false)
        wakeWordManager.isExternalSpeechRecognizerActive = true
        wakeWordManager.updateExternalListeningState(true, "Listening for wake word")
        _isListening.value = true
        AudioStateMediator.updateMicOwner(VoiceMicOwner.WAKE_STANDBY)

        if (rearmCaptureLoop) {
            val rearmedByCoordinator = speechRecognitionCoordinator.resumePassiveListeningAfterUiMic()
            if (!rearmedByCoordinator) {
                WakeWordVoiceService.resumeAfterUiDictation(context, restartLoop = true)
            }
        }
        return true
    }

    /**
     * Recovers passive wake detection automatically after headphones, phone calls, or transient
     * system prompts release `AudioFocus`.
     */
    fun onAudioFocusChange(focusChange: Int): Boolean {
        return when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN,
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK -> {
                wakeWordManager.syncExternalAudioFocusState(true)
                if ((_isHandsFreeRadarActive.value || isHandsFreeRadarEnabledProvider()) &&
                    !isSleepingOrBatteryPausedProvider()
                ) {
                    transitionToPassiveListening(
                        reason = "audiofocus_gain_auto_rearm",
                        rearmCaptureLoop = true
                    )
                } else {
                    false
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                // Keep passive wake radar alive under ducking
                true
            }
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                wakeWordManager.syncExternalAudioFocusState(false)
                _isListening.value = false
                wakeWordManager.updateExternalListeningState(false, "Paused for audio interruption")
                AudioStateMediator.updateMicOwner(VoiceMicOwner.NONE)
                speechRecognitionCoordinator.handleAudioFocusChange(focusChange)
                false
            }
            else -> false
        }
    }

    /**
     * Evaluates a spoken candidate transcript (and optional 16 kHz PCM frame) against all mapped
     * chat keywords & custom wake words, triggers delay-synced confidence haptics (`PARTIAL_MATCH`
     * vs `CONFIRMED_TRIGGER`), records into the Last-10 Voice Interaction audit log, and opens
     * the mapped `ChatSession` automatically when above the sensitivity threshold.
     */
    fun evaluateSpokenKeywordAndRoute(
        transcript: String,
        pcmBytes: ByteArray? = null,
        chats: List<ChatSession>,
        configuredWakeWords: List<WakeWord> = emptyList(),
        onOpenChat: ((targetChat: ChatSession, followUpQuery: String?, startDictation: Boolean) -> Unit)? = null
    ): WakeRoutingDecision? {
        val cleanTranscript = transcript.trim()
        if (cleanTranscript.isBlank()) return null

        val activeChats = chats.filter { !it.isDeleted && it.id > 0L }
        syncKeywordRoutingTable(activeChats, configuredWakeWords)

        val threshold = wakeWordManager.wakeWordSensitivity.coerceIn(0.50f, 0.98f)
        val candidatePhrases = LinkedHashSet<String>().apply {
            add(WakeWordDataStoreManager.customWakeWordState.value)
            addAll(_keywordToChatIdMap.value.keys)
            configuredWakeWords.filter { it.isEnabled && !it.isDeleted }.forEach { add(it.phrase) }
            activeChats.map { it.wakeWord }.filter { it.isNotBlank() }.forEach { add(it) }
        }.filter { it.isNotBlank() }

        var bestTelemetry: LocalKeywordSpotterTelemetry? = null
        var bestPhrase = WakeWordDataStoreManager.customWakeWordState.value.ifBlank { "Hey Gemini" }
        for (phrase in candidatePhrases) {
            val mappedId = _keywordToChatIdMap.value[normalizeKeywordKey(phrase)]
            val mappedTitle = activeChats.firstOrNull { it.id == mappedId }?.title ?: "Gemini Assistant"
            val eval = LocalKeywordSpotterEngine.evaluateCandidateTranscript(
                transcript = cleanTranscript,
                customWakePhrase = phrase,
                sensitivityThreshold = threshold,
                recentPcmFrame = pcmBytes,
                targetChatId = mappedId,
                targetChatTitle = mappedTitle
            )
            if (bestTelemetry == null || eval.combinedSpotterConfidence > bestTelemetry.combinedSpotterConfidence) {
                bestTelemetry = eval
                bestPhrase = phrase
            }
        }

        val telemetry = bestTelemetry ?: return null
        HapticManager.recordAudioWaveformSample((telemetry.computedRmsDb / 85f).coerceIn(0.05f, 1f))

        // Dispatch delay-synced haptic pulse (fires PARTIAL_MATCH tick if near threshold, or CONFIRMED_TRIGGER if >= threshold)
        AudioStateMediator.dispatchSyncedWakeWordHaptic(
            context = context,
            matchedPhrase = bestPhrase,
            confidenceScore = telemetry.combinedSpotterConfidence,
            threshold = threshold
        )

        if (!telemetry.isAboveThreshold) {
            return null
        }

        if (activeChats.isEmpty()) {
            WakeWordRoutingEngine.recordVoiceInteraction(
                context = context,
                detectedWakePhrase = bestPhrase,
                rawTranscript = cleanTranscript,
                followUpQuery = null,
                confidenceScore = telemetry.combinedSpotterConfidence,
                acousticRmsDb = telemetry.computedRmsDb,
                routingOutcome = VoiceRoutingOutcome.EMPTY_STATE_BLOCKED,
                targetChatId = null,
                targetChatTitle = null,
                routingDetail = "Keyword \"$bestPhrase\" detected, no active chats exist"
            )
            return null
        }

        val directMappedId = resolveMappedChatIdForKeyword(bestPhrase, threshold)?.second
        val directChat = directMappedId?.let { id -> activeChats.firstOrNull { it.id == id } }

        val trailingQuery = AudioCommandSanitizer.stripWakeWordTrigger(
            rawText = cleanTranscript,
            customWakeWords = candidatePhrases
        ).trim().takeIf { it.length >= 2 && !it.equals(bestPhrase, ignoreCase = true) }

        val decision = if (directChat != null) {
            val fallback = activeChats.firstOrNull { it.isDefaultWakeChat } ?: activeChats.first()
            WakeRoutingDecision(
                targetChat = directChat,
                routingSource = WakeRoutingSource.SPECIFIC_WAKE_WORD,
                routingReason = "Local keyword map \"$bestPhrase\" → ${directChat.title}",
                matchedWakePhrase = bestPhrase,
                shouldPromptFavoritesSheet = false,
                favoriteChats = emptyList(),
                contextualSuggestions = emptyList(),
                fallbackChat = fallback,
                shouldAutoOpenDirectly = true,
                bypassConfirmationOverlay = true
            )
        } else {
            WakeWordRoutingEngine.resolveTargetChatForWakeWord(
                spokenWakePhrase = bestPhrase,
                chats = activeChats,
                configuredWakeWords = configuredWakeWords,
                spokenContextOrTranscript = trailingQuery.orEmpty()
            )
        } ?: return null

        WakeWordRoutingEngine.recordVoiceInteraction(
            context = context,
            detectedWakePhrase = decision.matchedWakePhrase,
            rawTranscript = cleanTranscript,
            followUpQuery = trailingQuery,
            confidenceScore = telemetry.combinedSpotterConfidence,
            acousticRmsDb = telemetry.computedRmsDb,
            routingOutcome = if (decision.routingSource == WakeRoutingSource.FALLBACK_DEFAULT) {
                VoiceRoutingOutcome.FALLBACK_CHAT
            } else {
                VoiceRoutingOutcome.ROUTED_TO_CHAT
            },
            targetChatId = decision.targetChat.id,
            targetChatTitle = decision.targetChat.title,
            routingDetail = decision.routingReason
        )

        onOpenChat?.invoke(decision.targetChat, trailingQuery, trailingQuery == null)
        return decision
    }

    /**
     * Persists and broadcasts a single unified wake-word sensitivity threshold (`0.50f..0.98f`)
     * across DataStore, SharedPreferences, [WakeWordManager], [WakeWordVoiceService], and
     * [LocalKeywordSpotterEngine].
     */
    fun syncUnifiedSensitivityImmediate(sensitivity: Float): Float {
        val coerced = sensitivity.coerceIn(0.50f, 0.98f)
        val activePhrase = WakeWordDataStoreManager.customWakeWordState.value
        wakeWordManager.wakeWordSensitivity = coerced
        WakeWordVoiceService.setCustomWakeWord(
            phrase = activePhrase,
            chatId = WakeWordVoiceService.customWakeWordTargetChatId,
            sensitivity = coerced,
            context = context
        )
        AppSettingsManager.setWakeWordSensitivityThreshold(context, coerced)
        AppSettingsManager.saveCustomWakeWordSensitivity(context, coerced)
        LocalKeywordSpotterEngine.syncConfiguration(
            customWakePhrase = activePhrase,
            sensitivityThreshold = coerced
        )
        scope.launch {
            WakeWordDataStoreManager.saveVoiceSensitivity(context, coerced)
        }
        return coerced
    }

    suspend fun syncUnifiedSensitivity(sensitivity: Float): Float {
        val coerced = sensitivity.coerceIn(0.50f, 0.98f)
        val activePhrase = WakeWordDataStoreManager.customWakeWordState.value
        wakeWordManager.wakeWordSensitivity = coerced
        val saved = WakeWordDataStoreManager.saveVoiceSensitivity(context, coerced)
        WakeWordVoiceService.setCustomWakeWord(
            phrase = activePhrase,
            chatId = WakeWordVoiceService.customWakeWordTargetChatId,
            sensitivity = saved,
            context = context
        )
        AppSettingsManager.setWakeWordSensitivityThreshold(context, saved)
        AppSettingsManager.saveCustomWakeWordSensitivity(context, saved)
        LocalKeywordSpotterEngine.syncConfiguration(
            customWakePhrase = activePhrase,
            sensitivityThreshold = saved
        )
        return saved
    }

    /**
     * Computes the effective background wake-word polling interval (`ms`) based on Battery Saver Mode
     * and Screen-Off Battery Saver state so low-battery scenarios automatically reduce CPU/mic wakeups.
     */
    fun computeEffectivePollingIntervalMs(
        batteryState: WakeBatterySaverUiState = BatterySaverMonitorWorker.batterySaverUiState.value,
        screenOffSaverEnabled: Boolean = WakeWordDataStoreManager.screenOffBatterySaverState.value,
        lowPowerModePreference: Boolean = AppSettingsManager.lowPowerModeEnabled.value
    ): Long {
        return when {
            batteryState.isWakeBatterySaverActive || batteryState.isBelowThresholdUnplugged ->
                DEEP_SAVER_POLLING_INTERVAL_MS
            batteryState.isSmartBatterySaverThrottled || lowPowerModePreference || screenOffSaverEnabled ->
                BATTERY_SAVER_POLLING_INTERVAL_MS
            else ->
                NORMAL_BACKGROUND_POLLING_INTERVAL_MS
        }
    }

    private fun refreshPollingInterval(batteryState: WakeBatterySaverUiState) {
        _effectivePollingIntervalMs.value = computeEffectivePollingIntervalMs(batteryState)
    }
}
