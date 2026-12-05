package com.example.ui

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.data.model.TriggerType
import com.example.data.model.WakeWord
import com.example.util.AppSettingsManager
import com.example.util.VoiceCommandType
import com.example.voice.WakeWordManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Unified post-Gemini / post-TTS / post-Orion completion gate:
 * Unconditionally clears `speechRecognitionCoordinator.setProcessingState(false)` as soon as
 * streaming and voice playback settle, error out, stop, or are skipped—before re-arming Hands-Free.
 */
internal fun MainViewModel.completeVoiceTurnAndRearmIfIdle(reason: String) {
    val orionPlaying = isStreamingVoicePlayerInitialized && streamingVoicePlayer.isPlaying.value
    val ttsActive = isTextToSpeechManagerInitialized &&
        (textToSpeechManager.isSpeaking.value || textToSpeechManager.hasPendingSettlingDelay)
    val isDictating = _isInChatDictationActive.value || speechRecognitionCoordinator.isInChatDictationMode
    if (!orionPlaying && !ttsActive) {
        _isWakeHandoffInProgress.value = false
        speechRecognitionCoordinator.clearWakeHandoffLatch(reason)
        speechRecognitionCoordinator.unlockTurnProcessingForRearm(reason)
        val isPipelineIdle = !_isGenerating.value && !isDictating
        if (isPipelineIdle) {
            val handsFreeEligible = _isHandsFreeActive.value &&
                !lowPowerModeEnabled.value &&
                !_isSleepMode.value &&
                !speechRecognitionCoordinator.isInputFocusPaused
            if (handsFreeEligible) {
                com.example.voice.AudioStateMediator.setHandsFreeAutoLoopArmed(true)
                speechRecognitionCoordinator.manualStopLatched.set(false)
                rearmHandsFreeListeningIfEligible(reason = reason)
            } else {
                com.example.voice.AudioStateMediator.setHandsFreeAutoLoopArmed(false)
                com.example.voice.AudioStateMediator.updateVoiceSessionState(
                    com.example.voice.VoiceSessionState.IDLE,
                    source = reason
                )
                wakeWordManager.isExternalSpeechRecognizerActive = false
                com.example.voice.WakeWordVoiceService.isForegroundCoordinatorOwningMic = false
                com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
                com.example.voice.AudioStateMediator.notifyHandsFreeStoppedForDeferredChimeCheck()
            }
        }
    }
}

/**
 * Builds the RecognizerIntent for continuous wake-word and hands-free speech recognition.
 * Uses explicit 3000ms/3000ms/5000ms timeout overrides and LANGUAGE_MODEL_FREE_FORM to prevent mid-sentence cutoff.
 */
fun MainViewModel.createWakeRecognizerIntent(): android.content.Intent {
    val intent = android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
    return WakeWordManager.configureRecognizerIntent(
        intent = intent,
        callingPackage = getApplication<Application>().packageName
    )
}

internal fun MainViewModel.collectAllActiveWakePhrases(): List<String> = (
    allChats.value.mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
        wakeWordManager.getActiveChats().mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
        allWakeWords.value.filter { it.isEnabled }.map { it.phrase }
    ).distinct()

fun MainViewModel.setAutoSendAfterManualMicDictation(enabled: Boolean) {
    com.example.util.AppSettingsManager.setAutoSendAfterManualMicDictationEnabled(getApplication(), enabled)
}

fun MainViewModel.setManualHoldActive(active: Boolean, reason: String = "ui_manual_hold") {
    speechRecognitionCoordinator.setManualHoldActive(active, reason)
}

fun MainViewModel.emitRestoredChatSnackbar(chatId: Long, chatTitle: String) {
    if (chatId <= 0L) return
    val resolvedTitle = chatTitle.trim().ifBlank { "Restored Chat" }
    _restoredChatSnackbarEvent.value = RestoredChatSnackbarEvent(
        chatId = chatId,
        chatTitle = resolvedTitle
    )
}

fun MainViewModel.consumeRestoredChatSnackbarEvent() {
    _restoredChatSnackbarEvent.value = null
}

/**
 * Invoked when the user taps the optional "Open Chat" Snackbar button after restoring a chat:
 * Opens the restored chat in idle composer mode with the microphone strictly OFF until explicitly tapped.
 */
fun MainViewModel.openRestoredChatInIdleComposerMode(chatId: Long) {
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

fun MainViewModel.setDictationSilenceThresholdSec(seconds: Int) {
    val clamped = com.example.util.AppSettingsManager.setDictationSilenceThresholdSec(getApplication(), seconds)
    _dictationSilenceThresholdSec.value = clamped
    speechRecognitionCoordinator.refreshDictationSilenceThresholdConfig()
}

fun MainViewModel.onComposerManualInputDuringDictation() {
    speechRecognitionCoordinator.notifyManualComposerActivityDuringDictation()
}

/**
 * Shared voice capture & dictation teardown path used by:
 * - "Stop Mic" (`keepDraft = true`)
 * - Red "X" cancel (`keepDraft = false`)
 * - Outgoing voice send / dispatch (`keepDraft = false, enterProcessingTurn = true`)
 * - Explicit stop or call loss (`abandonAudioFocus = true`)
 */
fun MainViewModel.performUnconditionalVoiceTeardown(
    reason: String,
    keepDraft: Boolean,
    enterProcessingTurn: Boolean = false,
    abandonAudioFocus: Boolean = reason.contains("explicit_stop", ignoreCase = true) ||
        reason.contains("sleep", ignoreCase = true) ||
        reason.contains("call", ignoreCase = true)
): String {
    com.example.util.ReplyNotificationHelper.dismissDictationSilencePromptNotification(getApplication())
    uiMicDebounceJob?.cancel()
    uiMicDebounceJob = null
    isManualDictationOverrideActive = false
    speechRecognitionCoordinator.setManualHoldActive(false, reason)
    _isInChatDictationActive.value = false
    _isInternalDictationActive.value = false

    val previewHint = _dictationPreviewText.value.trim().ifBlank { null }
    val existingDraft = _currentDraftText.value.trim()
    val preservedRaw = speechRecognitionCoordinator.hardTeardownRecognitionSession(
        reason = reason,
        preserveAccumulatedSegments = keepDraft,
        activePartialHint = previewHint
    ).trim()

    _dictationPreviewText.value = ""
    audioRecorder.stopAndReleaseHardware()
    wakeWordManager.setUserVoiceTurn(false)
    wakeWordManager.isExternalSpeechRecognizerActive = false
    wakeWordManager.completeChatTurnAndReleaseMic()
    wakeWordManager.stopAndReleaseAudioRecordSynchronously()
    com.example.voice.WakeWordVoiceService.isForegroundCoordinatorOwningMic = false
    if (abandonAudioFocus) {
        wakeWordManager.abandonExclusiveAudioFocus(reason = reason, forceStopOrCall = true)
        com.example.voice.WakeWordVoiceService.hardTeardownServiceCaptureAndAbandonFocus(reason)
        com.example.voice.WakeWordVoiceService.setIntentionallyPaused(true)
        com.example.voice.AudioStateMediator.updateVoiceSessionState(com.example.voice.VoiceSessionState.IDLE)
    } else {
        com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously(reason)
        if (enterProcessingTurn) {
            speechRecognitionCoordinator.setProcessingState(true, lockForActiveTurn = true)
            com.example.voice.AudioStateMediator.updateVoiceSessionState(com.example.voice.VoiceSessionState.PROCESSING_TTS)
        } else {
            com.example.voice.AudioStateMediator.updateVoiceSessionState(com.example.voice.VoiceSessionState.IDLE)
        }
    }
    wakeWordManager.clearLastHeardText()

    return if (keepDraft) {
        val candidate = preservedRaw.ifBlank { existingDraft }
        if (candidate.isNotBlank()) {
            val adapted = applyCustomDictationPatternAdaptation(candidate)
            hasPendingManualMicDraftEdit = true
            _currentDraftText.value = adapted
            adapted
        } else {
            ""
        }
    } else {
        hasPendingManualMicDraftEdit = false
        _currentDraftText.value = ""
        synchronized(voicePcmOutputStream) {
            voicePcmOutputStream.reset()
        }
        ""
    }
}

/**
 * Quick action invoked from the inline dictation silence prompt or active dictation bar ("Stop Mic"):
 * Unconditionally tears down active recognition regardless of engine state without auto-sending,
 * keeping spoken draft text in `_currentDraftText` for review or manual editing.
 */
fun MainViewModel.stopDictationFromSilencePrompt(): String {
    return performUnconditionalVoiceTeardown(
        reason = "stop_mic_button",
        keepDraft = true,
        enterProcessingTurn = false
    )
}

/**
 * Quick action invoked from the inline dictation silence prompt ("Send"):
 * Tears down active dictation unconditionally, retains the exclusive AudioFocus mutex across the
 * turn, and dispatches the transcript immediately.
 */
fun MainViewModel.sendDictationFromSilencePrompt(manualText: String = ""): Boolean {
    val combinedFromCoordinator = speechRecognitionCoordinator.buildCombinedDictationTranscript(
        _dictationPreviewText.value.trim().ifBlank { null }
    ).trim()
    val rawToSend = manualText.trim()
        .ifBlank { combinedFromCoordinator }
        .ifBlank { _dictationPreviewText.value.trim() }
        .ifBlank { _currentDraftText.value.trim() }
    performUnconditionalVoiceTeardown(
        reason = "silence_prompt_send",
        keepDraft = false,
        enterProcessingTurn = rawToSend.isNotBlank()
    )
    if (rawToSend.isBlank()) {
        speechRecognitionCoordinator.setProcessingState(false)
        if (_isHandsFreeActive.value && !_isSleepMode.value && !lowPowerModeEnabled.value) {
            speechRecognitionCoordinator.manualStopLatched.set(false)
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
    val cleanPrompt = applyCustomDictationPatternAdaptation(
        sanitizeValidWakeQuery(scrubbed.trim().ifBlank { rawToSend }) ?: rawToSend
    )
    _lastDispatchedVoicePrompt.value = cleanPrompt
    if (!executeInChatVoiceActionCommand(cleanPrompt, _currentChatId.value)) {
        sendMessage(text = cleanPrompt, triggeredByWakeWord = true)
    } else {
        clearStaleProcessingIfIdle("silence_prompt_voice_action_complete")
    }
    return true
}

internal fun MainViewModel.clearStaleProcessingIfIdle(reason: String) {
    val activelyGeneratingOrSpeaking = _isGenerating.value ||
        (isTextToSpeechManagerInitialized && (textToSpeechManager.isSpeaking.value || textToSpeechManager.hasPendingSettlingDelay)) ||
        (isStreamingVoicePlayerInitialized && streamingVoicePlayer.isPlaying.value)
    if (!activelyGeneratingOrSpeaking) {
        speechRecognitionCoordinator.setProcessingState(false)
        if (!wakeWordManager.isTextInputFocused.value) {
            speechRecognitionCoordinator.setInputFocusPaused(false)
            rearmHandsFreeListeningIfEligible(reason = reason)
        }
    }
}

internal fun MainViewModel.handleOneBreathWakeQueryDispatch(matchedWake: String, strippedPrompt: String): Boolean {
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
    updateWakeHandoffVisualStage(
        stage = com.example.ui.components.WakeHandoffStage.ROUTING_HANDOFF,
        followUpQuery = cleanPrompt
    )
    _lastDispatchedVoicePrompt.value = cleanPrompt
    _pendingWakeQuery.value = cleanPrompt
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
        parsedCommand is com.example.voice.VoiceCommandAction.OpenExternalUrl ||
        parsedCommand is com.example.voice.VoiceCommandAction.SwitchAcousticMode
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
        savedStateHandle[MainViewModel.KEY_SAVED_ACTIVE_CHAT_ID] = spokenChatSwitchTarget.id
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
        runCatching {
            com.example.analytics.WakeAndCommandAnalyticsManager.recordWakeAttempt(
                context = getApplication(),
                phrase = matchedWake,
                success = true,
                targetSummary = "chat/${spokenChatSwitchTarget.id}"
            )
        }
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
            savedStateHandle[MainViewModel.KEY_SAVED_ACTIVE_CHAT_ID] = createdChatId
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
        savedStateHandle[MainViewModel.KEY_SAVED_ACTIVE_CHAT_ID] = resolvedTargetId
    }

    val queryToDispatch = sanitizeValidWakeQuery(_pendingWakeQuery.value ?: cleanPrompt)
    _pendingWakeQuery.value = null
    if (queryToDispatch == null) {
        _isWakeHandoffInProgress.value = false
        clearStaleProcessingIfIdle("one_breath_wake_invalid_query")
        return false
    }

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
        autoHideAfterMs = MainViewModel.WAKE_HANDOFF_QUERY_DISPATCH_AUTO_HIDE_MS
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

fun MainViewModel.setWakeWordSensitivityThreshold(threshold: Float) {
    val clamped = threshold.coerceIn(0.50f, 0.98f)
    _wakeWordSensitivity.value = clamped
    appPrefs.edit().putFloat("wake_word_sensitivity", clamped).apply()
    wakeWordManager.wakeWordSensitivity = clamped
    com.example.util.AppSettingsManager.setWakeWordSensitivityThreshold(getApplication(), clamped)
    com.example.voice.LocalKeywordSpotterEngine.syncConfiguration(
        customWakePhrase = customWakeWordPhrase.value,
        sensitivityThreshold = clamped,
        targetChatId = _currentChatId.value
    )
}

fun MainViewModel.setWakeWordEnvironmentPreset(preset: com.example.util.WakeWordEnvironmentPreset) {
    com.example.util.AppSettingsManager.setWakeWordEnvironmentPreset(getApplication(), preset)
}

fun MainViewModel.addCustomWakeAlias(alias: String) {
    com.example.util.AppSettingsManager.addCustomWakeAlias(getApplication(), alias)
}

fun MainViewModel.removeCustomWakeAlias(alias: String) {
    com.example.util.AppSettingsManager.removeCustomWakeAlias(getApplication(), alias)
}

fun MainViewModel.clearWakeNearMissDiagnostics() {
    com.example.voice.WakeNearMissDiagnosticsRegistry.clear()
}

/**
 * Returns true when Hands-Free mode is active on a foreground Chat screen without an isolated
 * search/note voice-to-text capture running, meaning continuous active Chat listening must remain open.
 */
fun MainViewModel.shouldMaintainContinuousChatDictation(): Boolean {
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

internal fun MainViewModel.pauseHandsFreeMicForUserPlayback(reason: String) {
    isHandsFreePausedForUserPlayback = true
    runCatching { stopSpeechRecognizerInternal(markIntentionallyPaused = false) }
    runCatching { wakeWordManager.stopAndReleaseAudioRecordSynchronously() }
    runCatching { com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously(reason) }
    com.example.voice.AudioStateMediator.updateVoiceSessionState(com.example.voice.VoiceSessionState.IDLE)
    wakeWordManager.setStatusMessage("Hands-Free mic paused for audio playback")
}

internal fun MainViewModel.resumeHandsFreeMicAfterUserPlayback(reason: String) {
    isHandsFreePausedForUserPlayback = false
    val canRearm = _isHandsFreeActive.value &&
        !_isSleepMode.value &&
        !lowPowerModeEnabled.value &&
        !wakeWordManager.isTextInputFocused.value
    if (canRearm) {
        viewModelScope.launch(Dispatchers.Main.immediate) {
            rearmHandsFreeListeningIfEligible(reason = reason)
        }
    }
}

/**
 * Single-owner Hands-Free microphone re-arm coordinator.
 * Immune to window-focus changes, drawer swipes, and UI touches.
 */
fun MainViewModel.rearmHandsFreeListeningIfEligible(
    reason: String = "hands_free_rearm",
    userInitiated: Boolean = false
) {
    val handsFreeEligible = _isHandsFreeActive.value &&
        !lowPowerModeEnabled.value &&
        !_isSleepMode.value &&
        !speechRecognitionCoordinator.isInputFocusPaused
    val isBusy = _isGenerating.value ||
        isHandsFreePausedForUserPlayback ||
        com.example.voice.AudioStateMediator.disciplineState.value.isHandsFreePausedForUserPlayback ||
        speechRecognitionCoordinator.isProcessing ||
        speechRecognitionCoordinator.isTurnProcessingLocked ||
        (isStreamingVoicePlayerInitialized && streamingVoicePlayer.isPlaying.value) ||
        (isTextToSpeechManagerInitialized && (textToSpeechManager.isSpeaking.value || textToSpeechManager.hasPendingSettlingDelay)) ||
        _isNavigatingViaVoiceCommand.value
    if (!handsFreeEligible || isBusy) {
        return
    }
    if (!userInitiated && speechRecognitionCoordinator.manualStopLatched.get()) {
        return
    }
    com.example.voice.AudioStateMediator.setHandsFreeAutoLoopArmed(true)
    speechRecognitionCoordinator.manualStopLatched.set(false)
    speechRecognitionCoordinator.clearWakeHandoffLatch(reason)
    com.example.voice.WakeWordVoiceService.clearDictationHandoffStateInMemory()
    com.example.voice.WakeWordVoiceService.setIntentionallyPaused(false)
    speechRecognitionCoordinator.setIntentionallyPaused(false)

    val isInternalSilenceTimeout = reason.contains("silence_timeout", ignoreCase = true)

    if (checkRecordAudioPermission()) {
        com.example.voice.WakeWordVoiceService.isForegroundHandsFreeClientActive = isAppInForeground
        if (isInternalSilenceTimeout &&
            (speechRecognitionCoordinator.isListening.value || speechRecognitionCoordinator.hasPendingRestart)
        ) {
            return
        }
        com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("single_engine_coordinator_owns_mic")
        com.example.voice.WakeWordVoiceService.ensurePassiveStandbyAudioFocusHeld(
            context = getApplication(),
            useExclusive = true
        )
        if (android.speech.SpeechRecognizer.isRecognitionAvailable(getApplication())) {
            wakeWordManager.isExternalSpeechRecognizerActive = true
            com.example.voice.WakeWordVoiceService.isForegroundCoordinatorOwningMic = true
            com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(true)
            speechRecognitionCoordinator.startListening(
                userInitiated = userInitiated,
                bypassRateLimit = true,
                reason = reason
            )
            com.example.voice.AudioStateMediator.updateVoiceSessionState(
                com.example.voice.VoiceSessionState.LISTENING,
                source = reason
            )
        } else {
            // Single-engine conversational mode never falls back to a background AudioRecord wake polling loop
            com.example.voice.AudioStateMediator.updateVoiceSessionState(
                com.example.voice.VoiceSessionState.LISTENING,
                source = "${reason}_no_recognizer"
            )
        }
    }
}

/**
 * Guaranteed `finally`-safe recovery helper invoked whenever a conversational or dictation turn
 * finishes, times out, or encounters a recognizer error so unified LISTENING resumes cleanly.
 */
fun MainViewModel.resumePassiveWakeLoopAfterTurnFinally(reason: String = "voice_turn_finally") {
    if (_isInChatDictationActive.value || speechRecognitionCoordinator.isInChatDictationMode) {
        return
    }
    val isInternalSilenceTimeout = reason.contains("silence_timeout", ignoreCase = true)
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
        handsFreeWakeEligible && isAppInForeground
    if (!isInternalSilenceTimeout) {
        com.example.voice.WakeWordVoiceService.resumeAfterUiDictation(
            context = getApplication(),
            restartLoop = handsFreeWakeEligible && !isBusyGeneratingOrSpeaking
        )
    } else {
        com.example.voice.WakeWordVoiceService.clearDictationHandoffStateInMemory()
    }
    if (!handsFreeWakeEligible) {
        com.example.voice.WakeWordVoiceService.setIntentionallyPaused(true)
        com.example.voice.AudioStateMediator.updateVoiceSessionState(com.example.voice.VoiceSessionState.IDLE)
    } else if (isBusyGeneratingOrSpeaking) {
        com.example.voice.WakeWordVoiceService.pauseMicrophoneForCommandDispatch(getApplication())
        com.example.voice.AudioStateMediator.updateVoiceSessionState(com.example.voice.VoiceSessionState.PROCESSING_TTS)
    } else {
        speechRecognitionCoordinator.setProcessingState(false)
        speechRecognitionCoordinator.setIntentionallyPaused(false)
        wakeWordManager.transitionToPassiveListening()
        if (checkRecordAudioPermission()) {
            wakeWordManager.startContinuousListening(forceActiveTurn = false)
        }
    }
}

/**
 * Evaluates partial or final SpeechRecognizer transcripts for wake-words, follow-up queries,
 * and hands-free commands (Dictate, Send, Heartbeat).
 * Returns true if a wake-word or terminal command was triggered.
 */
fun MainViewModel.processSpeechRecognizerResults(candidates: List<String>?, isFinal: Boolean): Boolean {
    val rawList = candidates
        ?.map { it.trim() }
        ?.filter { it.isNotBlank() && !ChatMessage.isLegacyAudioPlaceholder(it) }
        .orEmpty()
    if (rawList.isEmpty()) return false

    val primaryTranscript = rawList.first().trim()
    if (primaryTranscript.isNotBlank() && com.example.profile.AcousticProfileVaultManager.timedWakeCueCard.value != null) {
        val stripped = com.example.voice.VoiceCommandDispatcher.stripLeadingWakeWordPrefix(
            rawTranscript = primaryTranscript,
            customWakeWords = collectAllActiveWakePhrases()
        )
        if (stripped.isNotBlank() && !stripped.equals(primaryTranscript, ignoreCase = true) ||
            primaryTranscript.split(Regex("\\s+")).size >= 2
        ) {
            com.example.profile.AcousticProfileVaultManager.onImmediateSpeechBargeInDetected("transcript_barge_in")
        }
    }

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

    if (_isSleepMode.value) {
        return false
    }

    val isCurrentlyDictating = _isVoiceToTextInputActive.value ||
        _isInChatDictationActive.value ||
        speechRecognitionCoordinator.isInChatDictationMode
    val currentMediatorVoiceState = if (isCurrentlyDictating) {
        com.example.voice.VoiceActivityState.DICTATING
    } else {
        com.example.voice.AudioStateMediator.voiceActivityState.value
    }

    val hasPendingTrackerConfirm = com.example.tracker.ProgrammableTrackerManager.pendingVoiceConfirmation.value != null
    val hasPendingDictConfirm = _pendingDictionaryConfirmation.value != null
    val hasPendingWakeOverlay = _pendingWakeActivationOverlay.value != null
    val hasPendingFavoritesPicker = _showWakeFavoritesPickerDialog.value
    val hasAnyIsolatedModal = hasPendingTrackerConfirm ||
        hasPendingDictConfirm ||
        hasPendingWakeOverlay ||
        hasPendingFavoritesPicker ||
        com.example.tracker.ProgrammableTrackerManager.activeFileConflict.value != null

    if (hasPendingDictConfirm) {
        if (!isFinal) {
            return false
        }
        if (handleActiveNavigationGateFinalPacket(primaryTranscript)) {
            return true
        }
    }

    if (hasAnyIsolatedModal && !isCurrentlyDictating && isFinal) {
        val activeWakePhrasesForModal = collectAllActiveWakePhrases()
        when (
            val modalEval = com.example.voice.CommandUtteranceFilter.evaluateModalCommand(
                rawTranscript = primaryTranscript,
                voiceActivityState = currentMediatorVoiceState,
                customWakeWords = activeWakePhrasesForModal
            )
        ) {
            is com.example.voice.ModalUtteranceFilterResult.QualifiedConfirm -> {
                if (hasPendingDictConfirm &&
                    _pendingDictionaryConfirmation.value?.timeoutPolicy ==
                    com.example.voice.NavigationGateTimeoutPolicy.REQUIRE_CONFIRMATION_OR_CANCEL_ON_TIMEOUT
                ) {
                    confirmPendingDictionaryConfirmationNow(reason = "modal_confirm:${modalEval.matchedCommand}")
                    return true
                }
                if (hasPendingTrackerConfirm) {
                    com.example.tracker.ProgrammableTrackerManager.evaluateSpokenUtteranceForConfirmationOrTracking(
                        context = getApplication(),
                        rawTranscript = primaryTranscript,
                        voiceActivityState = currentMediatorVoiceState,
                        customWakeWords = activeWakePhrasesForModal
                    )
                    return true
                }
                val wakeOverlay = _pendingWakeActivationOverlay.value
                if (wakeOverlay != null) {
                    confirmWakeActivationChatSelection(wakeOverlay.preselectedTargetChat)
                    return true
                }
            }
            is com.example.voice.ModalUtteranceFilterResult.QualifiedCancel -> {
                var dismissedAny = false
                if (hasPendingTrackerConfirm) {
                    com.example.tracker.ProgrammableTrackerManager.cancelPendingVoiceAction()
                    dismissedAny = true
                }
                if (hasPendingDictConfirm) {
                    cancelPendingDictionaryConfirmation(reason = "modal_cancel:${modalEval.matchedCommand}")
                    dismissedAny = true
                }
                if (hasPendingWakeOverlay) {
                    dismissPendingWakeActivationOverlay()
                    dismissedAny = true
                }
                if (hasPendingFavoritesPicker) {
                    dismissWakeFavoritesPicker()
                    dismissedAny = true
                }
                if (dismissedAny) {
                    return true
                }
            }
            is com.example.voice.ModalUtteranceFilterResult.BlockedDuringDictation -> Unit
            is com.example.voice.ModalUtteranceFilterResult.RejectedConversational -> Unit
        }
    }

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
            cb?.invoke(applyCustomDictationPatternAdaptation(liveText.trim()))
            speechRecognitionCoordinator.stopListening(markIntentionallyPaused = !_isHandsFreeActive.value)
            wakeWordManager.setUserVoiceTurn(false)
            rearmHandsFreeListeningIfEligible(reason = "voice_to_text_final_resume")
            return true
        }
        return false
    }

    if (isFinal && !isCurrentlyDictating && !hasPendingTrackerConfirm) {
        com.example.voice.VoiceStudioRouteEngine.init(getApplication())
        val activeWakePrefixes = collectAllActiveWakePhrases()
        val matchedAppRule = com.example.voice.VoiceStudioRouteEngine.matchExternalAppWakePhrase(primaryTranscript)
        if (matchedAppRule != null) {
            val extIntent = com.example.voice.SafeTriggerIntentDispatcher.buildExternalAppIntent(
                context = getApplication(),
                mode = matchedAppRule.appTargetMode,
                commonPreset = matchedAppRule.commonIntent,
                packageName = matchedAppRule.packageName,
                shortcutUri = matchedAppRule.shortcutUri
            )
            if (extIntent != null) {
                com.example.voice.AudioCommandSanitizer.playVoiceCommandHaptic(
                    getApplication(),
                    "App Launch (\"${matchedAppRule.displayLabel}\")"
                )
                com.example.voice.SafeTriggerIntentDispatcher.launchExternalIntentSafely(
                    context = getApplication(),
                    intent = extIntent,
                    displayTitle = "Launch ${matchedAppRule.displayLabel}",
                    displayBody = "Triggered by \"${matchedAppRule.wakePhrase}\"",
                    allowNotificationFallback = true
                )
                return true
            }
        }
        val matchedThreeWord = com.example.voice.VoiceStudioRouteEngine.matchThreeWordRoute(
            rawTranscript = primaryTranscript,
            confidenceScore = null,
            knownWakePrefixes = activeWakePrefixes,
            consumeCooldown = true
        )
        if (matchedThreeWord != null) {
            com.example.voice.AudioCommandSanitizer.playVoiceCommandHaptic(
                getApplication(),
                "3-Word Route (\"${matchedThreeWord.route.normalizedThreeWordPhrase}\")"
            )
            executeThreeWordVoiceRoute(matchedThreeWord.route)
            return true
        }
        val matchedPersona = com.example.voice.VoiceStudioRouteEngine.matchPersonaWakePhrase(primaryTranscript)
        if (matchedPersona != null) {
            com.example.voice.AudioCommandSanitizer.playVoiceCommandHaptic(
                getApplication(),
                "Persona Wake (\"${matchedPersona.personaTitle}\")"
            )
            openOrLaunchPersonaProfile(matchedPersona)
            return true
        }

        val dictRules = collectCombinedKeywordAndBookmarkRules()
        if (dictRules.isNotEmpty() && evaluateAndExecuteKeywordDictionaryForSpokenInput(
                spokenTranscript = primaryTranscript,
                stabilizationSource = com.example.voice.TranscriptStabilizationSource.FINAL_PACKET,
                isDuringContinuousDictation = false
            )
        ) {
            return true
        }
    }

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

    val matchedMeshCandidate = rawList.firstOrNull { candidate ->
        val stripped = com.example.voice.VoiceCommandDispatcher.stripLeadingWakeWordPrefix(
            rawTranscript = candidate,
            customWakeWords = activeWakeWordsForHistory
        ).ifBlank { candidate }
        com.example.mesh.MeshCommandDispatcher.tryParseVoiceCommand(stripped) != null ||
            com.example.mesh.MeshCommandDispatcher.tryParseVoiceCommand(candidate) != null
    }
    if (matchedMeshCandidate != null) {
        wakeWordManager.updateLastHeardText(matchedMeshCandidate)
        if (isFinal) {
            tryExecuteHardwareMeshVoiceCommand(
                rawTranscript = matchedMeshCandidate,
                targetChatId = _currentChatId.value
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
            action is com.example.voice.VoiceCommandAction.OpenExternalUrl ||
            action is com.example.voice.VoiceCommandAction.SwitchAcousticMode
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

    if (com.example.voice.AudioCommandSanitizer.containsHeartbeatTrigger(primaryTranscript, _heartbeatTrigger.value)) {
        if (isFinal) {
            wakeWordManager.onHandsFreeHeartbeat?.invoke()
            com.example.voice.AudioCommandSanitizer.playHeartbeatConfirmation(getApplication())
        }
        return isFinal
    }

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
            speechRecognitionCoordinator.setInChatDictationMode(true)
            return true
        }
        val cleanPrompt = sanitizeValidWakeQuery(scrubbed)?.let {
            if (isFinal) applyCustomDictationPatternAdaptation(it) else it
        }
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
        } else if (isFinal) {
            // Blank or whitespace-only STT result: abort cleanly without send animation or locking mic
            if (isManualDictationOverrideActive &&
                _dictationPreviewText.value.isBlank() &&
                _currentDraftText.value.isBlank()
            ) {
                isManualDictationOverrideActive = false
                speechRecognitionCoordinator.setManualHoldActive(false, "blank_stt_abort")
                _isInChatDictationActive.value = false
                _isInternalDictationActive.value = false
                _dictationPreviewText.value = ""
                speechRecognitionCoordinator.setInChatDictationMode(false, forceClearWakeLatch = true)
                speechRecognitionCoordinator.setProcessingState(false)
                _isGenerating.value = false
                wakeWordManager.setUserVoiceTurn(false)
                resumePassiveWakeLoopAfterTurnFinally("blank_stt_abort")
                return true
            }
        }
        return false
    }

    val isConversationalHandsFree = _isHandsFreeActive.value && !_isSleepMode.value && !lowPowerModeEnabled.value
    if (!isConversationalHandsFree) {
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

            if (!isFinal && !strippedFollowUp.isNullOrBlank()) {
                wakeWordManager.updateLastHeardText(strippedFollowUp)
                return false
            }
            if (!isFinal && now - lastPartialWakeMatchMs < 1500L) {
                return false
            }
            lastPartialWakeMatchMs = now
            _isWakeHandoffInProgress.value = true
            com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("wake_word_detected")
            com.example.voice.AudioCommandSanitizer.playWakeWordHaptic(
                getApplication(),
                wakeMatch.matchedWakeWord
            )
            stopSpeechRecognizerInternal(markIntentionallyPaused = false)
            audioRecorder.stopAndReleaseHardware()
            wakeWordManager.stopAndReleaseAudioRecordSynchronously()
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
            if (targetChatId > 0L && !isWakeAutoNavigationBlockedOnCurrentScreen()) {
                if (!wasAlreadyInTargetChat) {
                    openChat(targetChatId)
                }
                navigateToScreen(com.example.Screen.ChatDetail(targetChatId))
                savedStateHandle[MainViewModel.KEY_SAVED_ACTIVE_CHAT_ID] = targetChatId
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
            runCatching {
                com.example.analytics.WakeAndCommandAnalyticsManager.recordWakeAttempt(
                    context = getApplication(),
                    phrase = wakeMatch.matchedWakeWord,
                    success = true,
                    targetSummary = routedTargetChat?.id?.let { "chat/$it" } ?: "active_chat",
                    confidence = spotterTel.combinedSpotterConfidence.takeIf { it > 0f } ?: 0.91f
                )
            }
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
    }

    if (isUserVoiceTurn.value || isConversationalHandsFree) {
        val activeWakeWords = collectAllActiveWakePhrases()
        val (detectedWakePrefix, scrubbed) = com.example.voice.SpeechRecognitionCoordinator.extractWakeTriggeredTranscript(
            rawTranscript = primaryTranscript,
            customWakeWords = activeWakeWords
        )
        val normalizedInput = if (detectedWakePrefix && scrubbed.isNotBlank()) {
            scrubbed
        } else {
            primaryTranscript
        }
        val cleanPrompt = sanitizeValidWakeQuery(normalizedInput)
        if (cleanPrompt != null &&
            !com.example.voice.AudioCommandSanitizer.isSystemOrCommandStatusString(
                text = cleanPrompt,
                dictateTrigger = _dictateTrigger.value,
                sendTrigger = _sendTrigger.value,
                heartbeatTrigger = _heartbeatTrigger.value
            )
        ) {
            if (isFinal) {
                _currentDraftText.value = ""
                _lastDispatchedVoicePrompt.value = cleanPrompt
                if (isConversationalHandsFree) {
                    com.example.voice.AudioStateMediator.setHandsFreeAutoLoopArmed(true)
                }
                speechRecognitionCoordinator.setProcessingState(true, lockForActiveTurn = true)
                com.example.voice.AudioStateMediator.updateVoiceSessionState(
                    com.example.voice.VoiceSessionState.PROCESSING_TTS,
                    source = "speech_turn_dispatched"
                )
                webLinkHistoryManager.recordVoiceCommand(
                    commandType = VoiceCommandType.VOICE_TURN,
                    triggerPhrase = currentChat.value?.wakeWord?.ifBlank { "Voice Input" } ?: "Voice Input",
                    recognizedTranscript = cleanPrompt,
                    chatTitle = currentChat.value?.title
                )
                if (!executeInChatVoiceActionCommand(cleanPrompt, _currentChatId.value)) {
                    sendMessage(text = cleanPrompt, triggeredByWakeWord = detectedWakePrefix || _isHandsFreeActive.value)
                } else {
                    clearStaleProcessingIfIdle("voice_turn_action_complete")
                }
                return true
            }
        }
    }
    return false
}

internal fun MainViewModel.scheduleSpeechRecognizerRestart(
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

fun MainViewModel.releaseAllNativeAudioRecordTracksForSpeechRecognizer(
    reason: String = "prepare_hardware_for_speech_recognizer"
) {
    com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously(reason)
    audioRecorder.stopAndReleaseHardware()
    wakeWordManager.stopAndReleaseAudioRecordSynchronously()
}

internal fun MainViewModel.startSpeechRecognizerInternal(userInitiated: Boolean = false): Boolean {
    wakeWordManager.isExternalSpeechRecognizerActive = true
    return speechRecognitionCoordinator.startListening(userInitiated = userInitiated)
}

internal fun MainViewModel.stopSpeechRecognizerInternal(markIntentionallyPaused: Boolean = false) {
    postWakeListeningTimeoutJob?.cancel()
    postWakeListeningTimeoutJob = null
    wakeWordManager.updateExternalListeningState(false)
    if (markIntentionallyPaused || (!speechRecognitionCoordinator.isInChatDictationMode && !_isWakeHandoffInProgress.value)) {
        wakeWordManager.isExternalSpeechRecognizerActive = false
        com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
    }
    speechRecognitionCoordinator.stopListening(markIntentionallyPaused = markIntentionallyPaused)
}

internal fun MainViewModel.destroySpeechRecognizerInternal(markIntentionallyPaused: Boolean = true) {
    wakeWordManager.updateExternalListeningState(false)
    wakeWordManager.isExternalSpeechRecognizerActive = false
    speechRecognitionCoordinator.destroy(markIntentionallyPaused = markIntentionallyPaused)
}

fun MainViewModel.startContinuousWakeWordListening(userInitiated: Boolean = false) {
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
                speechRecognitionCoordinator.manualStopLatched.get() ||
                wakeWordManager.isTextInputFocused.value ||
                _isNavigatingViaVoiceCommand.value ||
                _isGenerating.value
            )
    ) {
        return
    }
    if (userInitiated) {
        speechRecognitionCoordinator.manualStopLatched.set(false)
    }
    speechRecognitionCoordinator.setIntentionallyPaused(false)
    com.example.voice.WakeWordVoiceService.setIntentionallyPaused(false)
    com.example.voice.WakeWordVoiceService.isForegroundHandsFreeClientActive = isAppInForeground
    if (isAppInForeground) {
        com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("single_engine_coordinator_owns_mic")
    }
    viewModelScope.launch(Dispatchers.Main.immediate) {
        if (_isInChatDictationActive.value ||
            speechRecognitionCoordinator.isInChatDictationMode ||
            isUiMicDebouncePending
        ) {
            return@launch
        }
        if (_isHandsFreeActive.value) {
            com.example.voice.AudioStateMediator.setHandsFreeAutoLoopArmed(true)
            com.example.voice.WakeWordVoiceService.ensurePassiveStandbyAudioFocusHeld(
                context = getApplication(),
                useExclusive = true
            )
            if (android.speech.SpeechRecognizer.isRecognitionAvailable(getApplication())) {
                wakeWordManager.isExternalSpeechRecognizerActive = true
                com.example.voice.WakeWordVoiceService.isForegroundCoordinatorOwningMic = true
                com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(true)
                speechRecognitionCoordinator.startListening(
                    userInitiated = userInitiated,
                    bypassRateLimit = true,
                    reason = if (userInitiated) "user_hands_free_toggle" else "hands_free_conversational_loop"
                )
            }
            com.example.voice.AudioStateMediator.updateVoiceSessionState(
                com.example.voice.VoiceSessionState.LISTENING,
                source = "startContinuousWakeWordListening"
            )
            return@launch
        }
    }
}

fun MainViewModel.stopContinuousWakeWordListening(markIntentionallyPaused: Boolean = true) {
    _isInChatDictationActive.value = false
    speechRecognitionCoordinator.setInChatDictationMode(false, forceClearWakeLatch = true)
    com.example.voice.WakeWordVoiceService.isForegroundHandsFreeClientActive = false
    if (markIntentionallyPaused) {
        com.example.voice.AudioStateMediator.setHandsFreeAutoLoopArmed(false)
        com.example.voice.WakeWordVoiceService.setIntentionallyPaused(true)
        destroySpeechRecognizerInternal(markIntentionallyPaused = true)
        com.example.voice.AudioStateMediator.updateVoiceSessionState(
            com.example.voice.VoiceSessionState.IDLE,
            source = "stopContinuousWakeWordListening"
        )
        com.example.voice.WakeWordVoiceService.abandonExclusiveAudioFocus(
            context = getApplication(),
            reason = "explicit_user_stop",
            forceStopOrCall = true
        )
        com.example.voice.WakeWordVoiceService.hardTeardownServiceCaptureAndAbandonFocus("explicit_user_stop")
        wakeWordManager.abandonExclusiveAudioFocus(reason = "explicit_user_stop", forceStopOrCall = true)
        com.example.voice.AudioStateMediator.notifyHandsFreeStoppedForDeferredChimeCheck()
    } else {
        stopSpeechRecognizerInternal(markIntentionallyPaused = false)
    }
    wakeWordManager.stopContinuousListening()
}

fun MainViewModel.releaseMicAndAudioFocusForWakeHandoffAndTts(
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
        com.example.voice.AudioStateMediator.updateVoiceSessionState(com.example.voice.VoiceSessionState.PROCESSING_TTS)
    }
    stopSpeechRecognizerInternal(markIntentionallyPaused = false)
    com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously(reason)
    audioRecorder.stopAndReleaseHardware()
    val keepConversationalSessionAlive = _isHandsFreeActive.value && !lowPowerModeEnabled.value && !_isSleepMode.value
    if (keepConversationalSessionAlive) {
        wakeWordManager.setUserVoiceTurn(false)
        wakeWordManager.isExternalSpeechRecognizerActive = false
        wakeWordManager.stopAndReleaseAudioRecordSynchronously()
    } else {
        wakeWordManager.completeChatTurnAndReleaseMic()
        wakeWordManager.stopAndReleaseAudioRecordSynchronously()
    }
}

fun MainViewModel.toggleContinuousWakeWordListening() {
    toggleHandsFreeVoice()
}

fun MainViewModel.setBackgroundCueOnlyMode(enabled: Boolean) {
    _backgroundCueOnlyMode.value = enabled
    appPrefs.edit().putBoolean("background_cue_only_mode", enabled).apply()
}

fun MainViewModel.dismissWakeReadyVisualCue() {
    _wakeReadyVisualCue.value = null
}

fun MainViewModel.isCustomWakePhrase(phrase: String): Boolean {
    val clean = phrase.trim()
    if (clean.isEmpty()) return false
    if (com.example.voice.LocalKeywordSpotterEngine.hasCustomWakeWordTemplate(clean)) {
        return true
    }
    return clean.lowercase(java.util.Locale.US) !in MainViewModel.BUILT_IN_DEFAULT_WAKE_PHRASES
}

fun MainViewModel.triggerWakeHandoffVisualIndicator(
    matchedPhrase: String,
    targetChatId: Long = 0L,
    targetChatTitle: String = "",
    initialStage: com.example.ui.components.WakeHandoffStage = com.example.ui.components.WakeHandoffStage.DETECTED,
    detectedInBackground: Boolean = false,
    followUpQuery: String? = null,
    watchdogTimeoutMs: Long = MainViewModel.WAKE_HANDOFF_SAFETY_WATCHDOG_MS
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
            delay(watchdogTimeoutMs)
            if (_wakeHandoffVisualState.value?.eventId == eventId) {
                dismissWakeHandoffVisualIndicator()
            }
        }
    }
}

fun MainViewModel.updateWakeHandoffVisualStage(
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
            delay(autoHideAfterMs.coerceAtLeast(100L))
            if (_wakeHandoffVisualState.value?.eventId == expectedEventId) {
                dismissWakeHandoffVisualIndicator()
            }
        }
    }
}

fun MainViewModel.notifyWakeHandoffMicOpened() {
    val current = _wakeHandoffVisualState.value ?: return
    if (current.stage == com.example.ui.components.WakeHandoffStage.DETECTED ||
        current.stage == com.example.ui.components.WakeHandoffStage.ROUTING_HANDOFF
    ) {
        updateWakeHandoffVisualStage(
            stage = com.example.ui.components.WakeHandoffStage.MIC_READY,
            autoHideAfterMs = MainViewModel.WAKE_HANDOFF_MIC_READY_AUTO_HIDE_MS
        )
    }
}

fun MainViewModel.dismissWakeHandoffVisualIndicator() {
    wakeHandoffAutoHideJob?.cancel()
    wakeHandoffAutoHideJob = null
    wakeHandoffWatchdogJob?.cancel()
    wakeHandoffWatchdogJob = null
    _wakeHandoffVisualState.value = null
    com.example.util.VoiceCrashlyticsMonitor.setVoiceCustomKey("wake_handoff_stage", "IDLE")
}

fun MainViewModel.enterSleepMode(reason: String = "Say \"Gemini, wake up\" or tap Wake Up to resume") {
    postWakeListeningTimeoutJob?.cancel()
    postWakeListeningTimeoutJob = null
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
    com.example.voice.WakeWordVoiceService.hardTeardownServiceCaptureAndAbandonFocus("sleep_mode")
    wakeWordManager.abandonExclusiveAudioFocus(reason = "sleep_mode", forceStopOrCall = true)
    com.example.voice.AudioStateMediator.updateVoiceSessionState(com.example.voice.VoiceSessionState.IDLE)
    com.example.voice.WakeWordVoiceService.startServiceSafely(
        context = getApplication(),
        action = com.example.voice.WakeWordVoiceService.ACTION_ENTER_SLEEP_MODE
    )
    wakeWordManager.stopContinuousListening()
    wakeWordManager.setStatusMessage("Sleep Mode active — tap Wake Up or say \"Gemini, wake up\"")
}

fun MainViewModel.exitSleepModeAndResumeListening(reason: String = "Listening resumed") {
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
    wakeWordManager.setStatusMessage("$reason — conversational listening ready")
    startContinuousWakeWordListening()
}

fun MainViewModel.setVoiceSensitivity(sensitivity: Float) {
    setWakeWordSensitivity(sensitivity)
}

fun MainViewModel.setWakeWordSensitivity(sensitivity: Float) {
    hasExplicitSensitivityUpdate = true
    val clamped = sensitivity.coerceIn(0.50f, 0.98f)
    _wakeWordSensitivity.value = clamped
    appPrefs.edit().putFloat("wake_word_sensitivity", clamped).apply()
    wakeWordManager.wakeWordSensitivity = clamped
    com.example.util.AppSettingsManager.setWakeWordSensitivityThreshold(getApplication(), clamped)
    com.example.util.AppSettingsManager.saveCustomWakeWordSensitivity(getApplication(), clamped)
    com.example.voice.LocalKeywordSpotterEngine.syncConfiguration(
        customWakePhrase = customWakeWordPhrase.value,
        sensitivityThreshold = clamped,
        targetChatId = _currentChatId.value
    )
    viewModelScope.launch(Dispatchers.IO) {
        wakeWordRepository.updateSensitivity(clamped)
    }
}

suspend fun MainViewModel.saveVoiceSensitivityToDataStoreSuspend(sensitivity: Float): Float =
    saveWakeWordSensitivityToDataStoreSuspend(sensitivity)

suspend fun MainViewModel.saveWakeWordSensitivityToDataStoreSuspend(sensitivity: Float): Float {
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

fun MainViewModel.setWakeWordSensitivityLevel(level: com.example.voice.WakeSensitivityLevel) {
    setWakeWordSensitivity(level.sensitivityValue)
}

fun MainViewModel.setAiAutoSensitivityEnabled(enabled: Boolean) {
    hasExplicitSensitivityUpdate = true
    val appCtx = getApplication<Application>()
    viewModelScope.launch {
        val isDev = com.example.profile.AcousticProfileVaultManager.activeVault.value.activeSlot ==
            com.example.profile.AcousticProfileSlot.DEVELOPER
        val updated = com.example.util.WakeWordDataStoreManager.setAiAutoSensitivityEnabled(
            context = appCtx,
            enabled = enabled,
            runCalibrationNow = enabled
        )
        val effective = updated.resolveEffectiveThreshold(isDev)
        _wakeWordSensitivity.value = effective
        appPrefs.edit().putFloat("wake_word_sensitivity", effective).apply()
        com.example.util.AppSettingsManager.setWakeWordSensitivityThreshold(appCtx, effective)
        com.example.util.AppSettingsManager.saveCustomWakeWordSensitivity(appCtx, effective)
    }
}

fun MainViewModel.onSensitivitySliderChanged(sliderValue: Float) {
    hasExplicitSensitivityUpdate = true
    val appCtx = getApplication<Application>()
    viewModelScope.launch {
        val isDev = com.example.profile.AcousticProfileVaultManager.activeVault.value.activeSlot ==
            com.example.profile.AcousticProfileSlot.DEVELOPER
        val updated = com.example.util.WakeWordDataStoreManager.applySensitivitySliderChange(
            context = appCtx,
            sliderValue = sliderValue,
            isDeveloperSlotActive = isDev
        )
        val effective = updated.resolveEffectiveThreshold(isDev)
        _wakeWordSensitivity.value = effective
        appPrefs.edit().putFloat("wake_word_sensitivity", effective).apply()
        com.example.util.AppSettingsManager.setWakeWordSensitivityThreshold(appCtx, effective)
        com.example.util.AppSettingsManager.saveCustomWakeWordSensitivity(appCtx, effective)
    }
}

fun MainViewModel.resetAiSensitivityBias() {
    hasExplicitSensitivityUpdate = true
    val appCtx = getApplication<Application>()
    viewModelScope.launch {
        val isDev = com.example.profile.AcousticProfileVaultManager.activeVault.value.activeSlot ==
            com.example.profile.AcousticProfileSlot.DEVELOPER
        val updated = com.example.util.WakeWordDataStoreManager.resetAiSensitivityBias(appCtx)
        val effective = updated.resolveEffectiveThreshold(isDev)
        _wakeWordSensitivity.value = effective
        appPrefs.edit().putFloat("wake_word_sensitivity", effective).apply()
        com.example.util.AppSettingsManager.setWakeWordSensitivityThreshold(appCtx, effective)
        com.example.util.AppSettingsManager.saveCustomWakeWordSensitivity(appCtx, effective)
    }
}

fun MainViewModel.runAiSensitivityCalibrationNow() {
    hasExplicitSensitivityUpdate = true
    val appCtx = getApplication<Application>()
    viewModelScope.launch {
        val isDev = com.example.profile.AcousticProfileVaultManager.activeVault.value.activeSlot ==
            com.example.profile.AcousticProfileSlot.DEVELOPER
        val updated = com.example.util.WakeWordDataStoreManager.runAiSensitivityCalibrationNow(appCtx)
        val effective = updated.resolveEffectiveThreshold(isDev)
        _wakeWordSensitivity.value = effective
        appPrefs.edit().putFloat("wake_word_sensitivity", effective).apply()
        com.example.util.AppSettingsManager.setWakeWordSensitivityThreshold(appCtx, effective)
        com.example.util.AppSettingsManager.saveCustomWakeWordSensitivity(appCtx, effective)
    }
}

fun MainViewModel.setScreenOffBatterySaverEnabled(enabled: Boolean) {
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

suspend fun MainViewModel.saveScreenOffBatterySaverToDataStoreSuspend(enabled: Boolean): Boolean {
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

fun MainViewModel.saveCustomWakeWordToPrefs(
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
        ?: com.example.util.AppSettingsManager.getCustomWakeWordTargetChatId(getApplication())
        ?: allChats.value.firstOrNull { it.isDefaultWakeChat }?.id
        ?: _currentChatId.value
    val resolvedTargetTitle = effectiveTargetId?.takeIf { it > 0L }?.let { id ->
        allChats.value.firstOrNull { it.id == id }?.title
    }
    val saved = com.example.util.AppSettingsManager.saveCustomWakeWordPhrase(
        context = getApplication(),
        phrase = resolvedPhrase,
        chatId = effectiveTargetId,
        sensitivity = _wakeWordSensitivity.value,
        chatTitle = resolvedTargetTitle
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
            sensitivity = _wakeWordSensitivity.value,
            chatTitle = resolvedTargetTitle
        )
        if (effectiveTargetId != null && effectiveTargetId > 0L) {
            val targetTitle = resolvedTargetTitle ?: "Gemini Assistant"
            com.example.util.WakeWordDataStoreManager.saveSelectedWakeTargetChat(
                context = getApplication(),
                localChatId = effectiveTargetId,
                remoteDocId = "chat_$effectiveTargetId",
                chatTitle = targetTitle,
                wakePhrase = saved,
                sensitivity = _wakeWordSensitivity.value
            )
            withContext(Dispatchers.IO) {
                wakeWordRepository.addCustomChatWakeWord(
                    chatId = effectiveTargetId,
                    chatTitle = targetTitle,
                    phrase = saved,
                    sensitivity = _wakeWordSensitivity.value,
                    metadata = targetTitle
                )
            }
        }
    }
    wakeWordManager.setStatusMessage(
        if (!resolvedTargetTitle.isNullOrBlank()) {
            "Custom wake word saved: \"$saved\" → $resolvedTargetTitle"
        } else {
            "Custom wake word saved: \"$saved\""
        }
    )
    return saved
}

fun MainViewModel.saveCustomWakeWordAssociation(
    phrase: String,
    targetChatId: Long?
): String = saveCustomWakeWordToPrefs(
    phrase = phrase,
    targetChatId = targetChatId
)

suspend fun MainViewModel.saveCustomWakeWordToDataStoreSuspend(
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
        ?: com.example.util.AppSettingsManager.getCustomWakeWordTargetChatId(getApplication())
        ?: allChats.value.firstOrNull { it.isDefaultWakeChat }?.id
        ?: _currentChatId.value
    val resolvedTargetTitle = effectiveTargetId?.takeIf { it > 0L }?.let { id ->
        allChats.value.firstOrNull { it.id == id }?.title
    }
    val saved = com.example.util.WakeWordDataStoreManager.saveCustomWakeWord(
        context = getApplication(),
        phrase = resolvedPhrase,
        chatId = effectiveTargetId,
        sensitivity = _wakeWordSensitivity.value,
        chatTitle = resolvedTargetTitle
    )
    if (effectiveTargetId != null && effectiveTargetId > 0L) {
        com.example.voice.WakeWordVoiceService.customWakeWordTargetChatId = effectiveTargetId
        val targetTitle = resolvedTargetTitle ?: "Gemini Assistant"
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

fun MainViewModel.resetCustomWakeWordInPrefs(): String {
    val resetPhrase = com.example.util.AppSettingsManager.resetCustomWakeWordPhrase(getApplication())
    viewModelScope.launch {
        com.example.util.WakeWordDataStoreManager.resetCustomWakeWord(getApplication())
    }
    wakeWordManager.setStatusMessage("Custom wake word reset to default: \"$resetPhrase\"")
    return resetPhrase
}

suspend fun MainViewModel.resetCustomWakeWordInDataStoreSuspend(): String {
    val resetPhrase = com.example.util.WakeWordDataStoreManager.resetCustomWakeWord(getApplication())
    wakeWordManager.setStatusMessage("Custom wake word reset in DataStore: \"$resetPhrase\"")
    return resetPhrase
}

fun MainViewModel.refreshWakeWordStorageStats() {
    viewModelScope.launch(Dispatchers.IO) {
        _wakeWordStorageBytes.value = runCatching {
            wakeWordStorageManager.getTotalStorageBytes()
        }.getOrDefault(0L)
    }
}

fun MainViewModel.applyWakeWordCalibrationRecommendation(
    recommendation: com.example.voice.CalibrationRecommendation
) {
    val app = getApplication<Application>()
    setWakeWordSensitivity(recommendation.recommendedSensitivity)
    com.example.util.AppSettingsManager.setAmbientNoiseFloorOffsetDb(
        context = app,
        offsetDb = recommendation.recommendedAmbientOffsetDb
    )
    com.example.util.AppSettingsManager.setManualVadOffsetEnabled(
        context = app,
        enabled = recommendation.recommendedAmbientOffsetDb > 0f
    )
    com.example.util.AppSettingsManager.setWakeWordEnvironmentPreset(
        context = app,
        preset = recommendation.recommendedEnvironmentPreset
    )
    if (recommendation.bestTemplateBytes.isNotEmpty()) {
        com.example.voice.LocalKeywordSpotterEngine.registerCustomWakeWordTemplate(
            wakePhrase = recommendation.phrase,
            pcmBytes = recommendation.bestTemplateBytes
        )
    }
    com.example.voice.LocalKeywordSpotterEngine.syncConfiguration(
        customWakePhrase = recommendation.phrase,
        sensitivityThreshold = recommendation.recommendedSensitivity
    )
}

fun MainViewModel.pauseBackgroundAudioForCustomDictationCapture() {
    snippetPlayer.stop()
    destroySpeechRecognizerInternal()
    wakeWordManager.completeChatTurnAndReleaseMic()
    com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("custom_dictation_capture")
}

fun MainViewModel.resumeBackgroundAudioAfterCustomDictationCapture() {
    resumePassiveWakeLoopAfterTurnFinally("custom_dictation_capture_complete")
}

fun MainViewModel.applyCustomDictationPatternAdaptation(
    rawText: String,
    audioPcmOpt: ByteArray? = null
): String {
    if (rawText.isBlank()) return rawText
    val app = getApplication<Application>()
    if (!com.example.util.AppSettingsManager.isCustomDictationPatternAdaptationEnabled(app)) {
        return rawText
    }
    return com.example.voice.CustomDictationManager
        .adaptDictationTranscript(app, rawText, audioPcmOpt)
        .adaptedTranscript
        .ifBlank { rawText }
}

fun MainViewModel.setLiveDuplexMode(enabled: Boolean) {
    wakeWordManager.setLiveDuplexMode(enabled)
    if (enabled && !_isHandsFreeActive.value) {
        toggleHandsFreeMode(true)
    }
}

fun MainViewModel.calculateRecordingBufferSize(): Int {
    val minBuf = android.media.AudioRecord.getMinBufferSize(
        16000,
        android.media.AudioFormat.CHANNEL_IN_MONO,
        android.media.AudioFormat.ENCODING_PCM_16BIT
    )
    val bufferSize = maxOf(minBuf * 2, 4096)
    return bufferSize
}

/**
 * Releases `SpeechRecognizer`, `AudioRecord`, and exclusive audio focus immediately whenever
 * Gboard or any soft keyboard / composer text field takes focus so keyboard typing and Gboard
 * voice dictation never trigger wake-app dings or audio-focus contention.
 */
fun MainViewModel.onTextInputFocusChanged(focused: Boolean) {
    if (focused) {
        syncClipboardNow("text_input_focused")
        val preservingManualMicDictation = isWithinManualMicFocusWindow() ||
            (isManualDictationOverrideActive &&
                (_isInChatDictationActive.value || speechRecognitionCoordinator.isInChatDictationMode))
        if (preservingManualMicDictation) {
            wakeWordManager.onTextInputFocusChanged(false)
            speechRecognitionCoordinator.setInputFocusPaused(false)
            com.example.voice.WakeWordVoiceService.pauseForUiDictation(getApplication())
            return
        }
        val anyCaptureActive = _isInChatDictationActive.value ||
            speechRecognitionCoordinator.isInChatDictationMode ||
            speechRecognitionCoordinator.isListening.value ||
            speechRecognitionCoordinator.hasPendingRestart ||
            isUiMicDebouncePending ||
            wakeWordManager.isListening.value ||
            com.example.voice.WakeWordVoiceService.isServiceSpeechRecognizerListening.value
        if (anyCaptureActive) {
            performUnconditionalVoiceTeardown(
                reason = "ime_gboard_input_focused",
                keepDraft = true,
                enterProcessingTurn = false,
                abandonAudioFocus = false
            )
        }
        speechRecognitionCoordinator.setInputFocusPaused(true)
        wakeWordManager.onTextInputFocusChanged(true)
        com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("ime_gboard_input_focused")
        return
    }

    if (isManualDictationOverrideActive &&
        (_isInChatDictationActive.value || speechRecognitionCoordinator.isInChatDictationMode)
    ) {
        return
    }

    if (!wakeWordManager.isTextInputFocused.value) {
        speechRecognitionCoordinator.setInputFocusPaused(false)
        return
    }
    speechRecognitionCoordinator.setInputFocusPaused(false)
    wakeWordManager.onTextInputFocusChanged(false)
    if (_isHandsFreeActive.value &&
        !isUserVoiceTurn.value &&
        !_isInChatDictationActive.value &&
        !speechRecognitionCoordinator.isInChatDictationMode &&
        !speechRecognitionCoordinator.isProcessing &&
        !speechRecognitionCoordinator.manualStopLatched.get() &&
        !hasPendingManualMicDraftEdit &&
        !isUiMicDebouncePending &&
        !_isGenerating.value &&
        checkRecordAudioPermission()
    ) {
        scheduleSpeechRecognizerRestart(delayMs = 250L)
    }
}

/**
 * Window-inset IME visibility hook invoked from `MainActivity` whenever Gboard / soft keyboard
 * opens (`imeBottomPx > 0`) or closes (`imeBottomPx == 0`).
 */
fun MainViewModel.onImeVisibilityChanged(imeVisible: Boolean) {
    if (imeVisible) {
        onTextInputFocusChanged(true)
    } else if (wakeWordManager.isTextInputFocused.value) {
        onTextInputFocusChanged(false)
    }
}

fun MainViewModel.getBufferedVoiceTurnBytes(): ByteArray {
    synchronized(voicePcmOutputStream) {
        return voicePcmOutputStream.toByteArray()
    }
}

fun MainViewModel.handleIncomingBackgroundWakeIntent(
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

    val shortcutIntentProbe = listOfNotNull(
        initialQuery?.trim()?.takeIf { it.isNotBlank() },
        cleanPhrase
    ).joinToString(" ").trim()
    val parsedChatIntent = if (shortcutIntentProbe.isNotBlank()) {
        com.example.voice.WakeWordRoutingEngine.parseAndNavigateChatIntentFromWake(
            context = getApplication(),
            rawTranscript = shortcutIntentProbe,
            matchedWakePhrase = cleanPhrase,
            chats = availableChats,
            configuredWakeWords = allWakeWords.value,
            chatCategoryMap = chatCategoryMap.value,
            chatPriorityMap = chatPriorityMap.value,
            dispatchNavigation = false
        )
    } else {
        null
    }
    val customShortcutHit = parsedChatIntent?.matchedShortcut != null && parsedChatIntent.targetChat != null

    val resolvedLoc = com.example.util.AppSettingsManager.resolveCurrentLocationContext(getApplication())
    val routingDecision = if (customShortcutHit) {
        null
    } else {
        com.example.voice.WakeWordRoutingEngine.resolveTargetChatForWakeWord(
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
    }

    val validTarget = (if (customShortcutHit) parsedChatIntent?.targetChat else null)
        ?: explicitTargetChatId?.takeIf { it > 0L }?.let { id ->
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

    val effectivePrompt = if (customShortcutHit) {
        parsedChatIntent?.remainingQuery
    } else {
        sanitizedQuery ?: routingDecision?.starterPrompt?.trim()?.takeIf { it.isNotBlank() }
    }
    val shouldStartDictationNow = if (customShortcutHit) {
        parsedChatIntent?.startImmediateDictation == true
    } else {
        autoStartListening
    }

    if (matchedAction == com.example.util.WakeWordActionType.START_NEW_CHAT) {
        val newTitle = routingDecision?.newChatTitle?.takeIf { it.isNotBlank() } ?: "$cleanPhrase Chat"
        val nowMs = System.currentTimeMillis()
        _triggerBanner.value = TriggerBanner(
            chatTitle = newTitle,
            matchedWord = cleanPhrase,
            query = effectivePrompt
        )
        viewModelScope.launch(Dispatchers.IO) {
            val createdId = repository.saveChat(
                ChatSession(
                    title = newTitle,
                    wakeWord = cleanPhrase,
                    systemInstruction = "You are Gemini, an intelligent and helpful AI assistant.",
                    isPersistent = true,
                    createdAt = nowMs,
                    lastUpdatedAt = nowMs
                )
            )
            val createdSession = if (createdId > 0L) {
                repository.getChatByIdSync(createdId) ?: validTarget.copy(id = createdId, title = newTitle)
            } else {
                validTarget
            }
            if (createdId > 0L) {
                syncChatToCloudIfSignedIn(createdId)
            }
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                if (isWakeAutoNavigationBlockedOnCurrentScreen() &&
                    com.example.voice.WakeWordVoiceService.isMainActivityInForeground
                ) {
                    _isWakeHandoffInProgress.value = false
                    wakeWordManager.setUserVoiceTurn(false)
                    return@withContext
                }
                _wakeReadyVisualCue.value = WakeReadyCueState(
                    wakePhrase = cleanPhrase,
                    chatId = createdSession.id,
                    chatTitle = createdSession.title,
                    followUpQuery = effectivePrompt,
                    detectedInBackground = true
                )
                triggerWakeHandoffVisualIndicator(
                    matchedPhrase = cleanPhrase,
                    targetChatId = createdSession.id,
                    targetChatTitle = createdSession.title,
                    initialStage = com.example.ui.components.WakeHandoffStage.ROUTING_HANDOFF,
                    detectedInBackground = true,
                    followUpQuery = effectivePrompt
                )
                openChat(createdSession.id)
                _currentScreen.value = com.example.Screen.ChatDetail(createdSession.id)
                savedStateHandle[MainViewModel.KEY_SAVED_ACTIVE_CHAT_ID] = createdSession.id
                _wakeRetriggerEventId.update { it + 1L }
                if (effectivePrompt != null && !_isGenerating.value) {
                    pendingBackgroundWakeDictationPhrase = null
                    _pendingWakeQuery.value = null
                    releaseMicAndAudioFocusForWakeHandoffAndTts("wake_word_detected", enterProcessing = true)
                    updateWakeHandoffVisualStage(
                        stage = com.example.ui.components.WakeHandoffStage.DISPATCHING_QUERY,
                        targetChatId = createdSession.id,
                        targetChatTitle = createdSession.title,
                        followUpQuery = effectivePrompt,
                        autoHideAfterMs = MainViewModel.WAKE_HANDOFF_QUERY_DISPATCH_AUTO_HIDE_MS
                    )
                    sendMessage(
                        chatId = createdSession.id,
                        text = effectivePrompt,
                        triggeredByWakeWord = true
                    )
                } else if (shouldStartDictationNow && !_isSleepMode.value) {
                    _pendingWakeQuery.value = null
                    startHandsFreeInChatDictationAfterWake(cleanPhrase)
                } else {
                    _pendingWakeQuery.value = null
                    _isWakeHandoffInProgress.value = false
                    wakeWordManager.setUserVoiceTurn(false)
                    com.example.voice.WakeWordVoiceService.resumeAfterInternalDictationInMemory()
                }
            }
        }
        return validTarget.copy(title = newTitle)
    }

    val effectiveTarget = validTarget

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
    if (isWakeAutoNavigationBlockedOnCurrentScreen() &&
        com.example.voice.WakeWordVoiceService.isMainActivityInForeground
    ) {
        _isWakeHandoffInProgress.value = false
        wakeWordManager.setUserVoiceTurn(false)
        return effectiveTarget
    }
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
    savedStateHandle[MainViewModel.KEY_SAVED_ACTIVE_CHAT_ID] = effectiveTarget.id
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
            autoHideAfterMs = MainViewModel.WAKE_HANDOFF_QUERY_DISPATCH_AUTO_HIDE_MS
        )
        sendMessage(
            chatId = effectiveTarget.id,
            text = effectivePrompt,
            triggeredByWakeWord = true
        )
    } else if (shouldStartDictationNow && !_isSleepMode.value) {
        _pendingWakeQuery.value = null
        startHandsFreeInChatDictationAfterWake(cleanPhrase)
    } else {
        _pendingWakeQuery.value = null
    }

    return effectiveTarget
}

fun MainViewModel.startHandsFreeInChatDictationAfterWake(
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

    com.example.voice.WakeWordVoiceService.ensurePassiveStandbyAudioFocusHeld(
        context = getApplication(),
        useExclusive = true
    )
    wakeWordManager.isExternalSpeechRecognizerActive = true
    com.example.voice.WakeWordVoiceService.isForegroundCoordinatorOwningMic = true
    com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(true)
    releaseAllNativeAudioRecordTracksForSpeechRecognizer(reason = "wake_word_detected")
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
    if (started) {
        val targetChat = currentChat.value
        val prompts = runCatching { promptRepository.prompts.value }.getOrDefault(emptyList())
        val summarizePrompt = prompts.firstOrNull { it.id == "default_summarize" }?.promptText
            ?: "Please summarize our discussion so far into clear, bulleted takeaways."
        val (topUsedPhrases, _) = com.example.profile.AcousticProfileVaultManager.computeTopAndLeastUsedPhrases(
            collectAllActiveWakePhrases()
        )
        val quickActions = buildList {
            add(
                com.example.profile.TimedWakeCueQuickAction(
                    id = "summarize",
                    label = "Summarize",
                    promptText = summarizePrompt
                )
            )
            add(
                com.example.profile.TimedWakeCueQuickAction(
                    id = "search",
                    label = "Search",
                    promptText = "__ACTION_OPEN_HISTORY_SEARCH__"
                )
            )
            add(
                com.example.profile.TimedWakeCueQuickAction(
                    id = "translate",
                    label = "Translate",
                    promptText = "Translate the latest message into clear, natural English (or Spanish if already in English)."
                )
            )
            prompts.firstOrNull { it.isCustom }?.let { customPreset ->
                add(
                    com.example.profile.TimedWakeCueQuickAction(
                        id = "preset_${customPreset.id}",
                        label = customPreset.title.take(18),
                        promptText = customPreset.promptText
                    )
                )
            }
            topUsedPhrases.firstOrNull { it.totalTriggers > 0 && !it.phrase.startsWith("voice_mode:") }?.let { topStat ->
                add(
                    com.example.profile.TimedWakeCueQuickAction(
                        id = "top_wake_${topStat.phrase}",
                        label = "Action Items",
                        promptText = prompts.firstOrNull { it.id == "default_action_items" }?.promptText
                            ?: "Extract all actionable tasks and next steps mentioned in this thread.",
                        frequencyCount = topStat.totalTriggers
                    )
                )
            }
        }
        com.example.profile.AcousticProfileVaultManager.showTimedWakeCueCard(
            matchedWakePhrase = matchedWakePhrase,
            targetChatId = targetChat?.id ?: (_currentChatId.value ?: -1L),
            targetChatTitle = targetChat?.title ?: "Active Chat",
            quickActions = quickActions
        )
        armPostWakeListeningTimeoutWatchdog()
    }
    return true
}

internal fun MainViewModel.armPostWakeListeningTimeoutWatchdog() {
    postWakeListeningTimeoutJob?.cancel()
    val timeoutMs = com.example.util.AppSettingsManager.getPostWakeListeningTimeoutMs(getApplication())
    postWakeListeningTimeoutJob = viewModelScope.launch {
        kotlinx.coroutines.delay(timeoutMs)
        val hasBufferedOrDraftSpeech = _currentDraftText.value.isNotBlank() ||
            _dictationPreviewText.value.isNotBlank() ||
            speechRecognitionCoordinator.getAccumulatedDictationSegments().isNotEmpty()
        if (_isInChatDictationActive.value &&
            !_isGenerating.value &&
            !speechRecognitionCoordinator.isProcessing &&
            !hasBufferedOrDraftSpeech
        ) {
            speechRecognitionCoordinator.revertPostWakeListeningSessionToIdle(
                reason = "viewmodel_listening_timeout_${timeoutMs}ms"
            )
        }
    }
}

fun MainViewModel.handlePostWakeListeningTimeoutIdle() {
    postWakeListeningTimeoutJob?.cancel()
    postWakeListeningTimeoutJob = null
    com.example.profile.AcousticProfileVaultManager.dismissTimedWakeCueCard()
    dismissWakeHandoffVisualIndicator()
    _isInChatDictationActive.value = false
    _isInternalDictationActive.value = false
    _dictationPreviewText.value = ""
    _isDictationSilencePromptActive.value = false
    isManualDictationOverrideActive = false
    wakeWordManager.completeChatTurnAndReleaseMic()
    val timeoutSec = com.example.util.AppSettingsManager.getPostWakeListeningTimeoutSec(getApplication())
    wakeWordManager.setStatusMessage("Listening timed out after ${timeoutSec}s — returned to idle")
    resumePassiveWakeLoopAfterTurnFinally("post_wake_listening_timeout")
}

fun MainViewModel.executeTimedWakeCueQuickAction(action: com.example.profile.TimedWakeCueQuickAction) {
    com.example.profile.AcousticProfileVaultManager.dismissTimedWakeCueCard()
    if (action.promptText == "__ACTION_OPEN_HISTORY_SEARCH__") {
        stopSpeechRecognizerInternal(markIntentionallyPaused = false)
        dispatchVoiceNavigationCommand(route = "history", rawTranscript = "Search history")
        return
    }
    stopSpeechRecognizerInternal(markIntentionallyPaused = false)
    _isInChatDictationActive.value = false
    _isInternalDictationActive.value = false
    speechRecognitionCoordinator.setInChatDictationMode(false, forceClearWakeLatch = true)
    sendMessage(text = action.promptText, triggeredByWakeWord = true)
}

fun MainViewModel.startInternalDictation(): Boolean {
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

    speechRecognitionCoordinator.cancelPendingTimersBeforeExternalSrAcquire(reason = "start_internal_dictation")
    com.example.voice.WakeWordVoiceService.ensurePassiveStandbyAudioFocusHeld(
        context = getApplication(),
        useExclusive = true
    )
    wakeWordManager.isExternalSpeechRecognizerActive = true
    com.example.voice.WakeWordVoiceService.isForegroundCoordinatorOwningMic = true
    com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(
        active = true,
        cancelPendingCoordinatorTimers = false
    )
    com.example.voice.WakeWordVoiceService.pauseForUiDictation(getApplication())
    audioRecorder.stopAndReleaseHardware()
    wakeWordManager.stopAndReleaseAudioRecordSynchronously()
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
    speechRecognitionCoordinator.manualStopLatched.set(false)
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
        val startedOk = speechRecognitionCoordinator.startInChatDictation(userInitiated = true)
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

fun MainViewModel.toggleInternalDictation(manualDraftText: String = ""): Boolean {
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

        if (_isHandsFreeActive.value &&
            !isManualDictationOverrideActive &&
            capturedSpeech.isBlank()
        ) {
            return startInternalDictation()
        }

        val wasManualDictation = isManualDictationOverrideActive
        val autoSendManualMic = com.example.util.AppSettingsManager.isAutoSendAfterManualMicDictationEnabled(getApplication())
        val shouldAutoSend = !wasManualDictation || autoSendManualMic

        performUnconditionalVoiceTeardown(
            reason = if (shouldAutoSend && capturedSpeech.isNotBlank()) "toggle_dictation_send" else "toggle_dictation_stop",
            keepDraft = !shouldAutoSend,
            enterProcessingTurn = shouldAutoSend && capturedSpeech.isNotBlank()
        )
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
                ?.let { applyCustomDictationPatternAdaptation(it) }
            if (cleanPrompt != null) {
                if (shouldAutoSend) {
                    hasPendingManualMicDraftEdit = false
                    _currentDraftText.value = ""
                    _lastDispatchedVoicePrompt.value = cleanPrompt
                    if (!executeInChatVoiceActionCommand(cleanPrompt, _currentChatId.value)) {
                        sendMessage(text = cleanPrompt, triggeredByWakeWord = true)
                        dispatchedSend = true
                    } else {
                        clearStaleProcessingIfIdle("toggle_dictation_voice_action_complete")
                    }
                } else {
                    hasPendingManualMicDraftEdit = true
                    _currentDraftText.value = cleanPrompt
                }
            }
        }
        if (!dispatchedSend) {
            isManualDictationOverrideActive = false
            _isInternalDictationActive.value = false
            _isInChatDictationActive.value = false
            _isGenerating.value = false
            wakeWordManager.setUserVoiceTurn(false)
            speechRecognitionCoordinator.setManualHoldActive(false, "toggle_dictation_blank_or_stopped")
            speechRecognitionCoordinator.unlockTurnProcessingForRearm("toggle_dictation_blank_or_stopped")
            val canImmediatelyRearmPassiveWake = _isHandsFreeActive.value &&
                !_isSleepMode.value &&
                !lowPowerModeEnabled.value &&
                !wakeWordManager.isTextInputFocused.value
            if (canImmediatelyRearmPassiveWake) {
                speechRecognitionCoordinator.manualStopLatched.set(false)
                speechRecognitionCoordinator.setIntentionallyPaused(false)
                com.example.voice.WakeWordVoiceService.setIntentionallyPaused(false)
                com.example.voice.WakeWordVoiceService.resumeAfterUiDictation(
                    context = getApplication(),
                    restartLoop = true
                )
                if (!speechRecognitionCoordinator.isListening.value) {
                    rearmHandsFreeListeningIfEligible(reason = "service_resumed_after_ui_mic")
                }
            } else {
                com.example.voice.WakeWordVoiceService.resumeAfterUiDictation(
                    context = getApplication(),
                    restartLoop = false
                )
            }
        }
        return false
    }
    requestFocusComposerOnly()
    com.example.voice.WakeWordVoiceService.pauseForUiDictation(getApplication())
    return startInternalDictation()
}

fun MainViewModel.toggleInChatDictation(manualDraftText: String = ""): Boolean {
    return toggleInternalDictation(manualDraftText)
}

fun MainViewModel.onUserTappedInChatMicButton(manualDraftText: String = ""): Boolean {
    _isChatOptionsDrawerOpen.value = false
    val isDictatingNow = _isInChatDictationActive.value || speechRecognitionCoordinator.isInChatDictationMode
    val isStartingFirstTap = !isDictatingNow || (_isHandsFreeActive.value && !isManualDictationOverrideActive && manualDraftText.isBlank() && _dictationPreviewText.value.isBlank() && _currentDraftText.value.isBlank())
    if (isStartingFirstTap) {
        requestFocusComposerOnly()
        com.example.voice.WakeWordVoiceService.pauseForUiDictation(getApplication())
        return startInternalDictation()
    }
    return toggleInternalDictation(manualDraftText)
}

/**
 * Toggles quickly between **Standard Chat Mode** (idle text composer, mic off) and
 * **Continuous 'Neural Voice' Dictation Mode** (activates `VoiceEngineMode.GEMINI_ORION` +
 * continuous in-chat dictation with manual hold lock).
 */
fun MainViewModel.toggleStandardChatVsNeuralVoiceDictationMode(): Boolean {
    _isChatOptionsDrawerOpen.value = false
    val currentlyContinuousNeural = (_isInChatDictationActive.value || speechRecognitionCoordinator.isInChatDictationMode) &&
        _voiceEngineMode.value == com.example.voice.VoiceEngineMode.GEMINI_ORION
    return if (currentlyContinuousNeural) {
        performUnconditionalVoiceTeardown(
            reason = "fab_switch_to_standard_chat_mode",
            keepDraft = true,
            enterProcessingTurn = false,
            abandonAudioFocus = false
        )
        wakeWordManager.setStatusMessage("Standard Chat Mode active")
        false
    } else {
        setVoiceEngineMode(com.example.voice.VoiceEngineMode.GEMINI_ORION)
        speechRecognitionCoordinator.setManualHoldActive(true, "neural_voice_dictation_fab")
        val started = if (!_isInChatDictationActive.value || !speechRecognitionCoordinator.isInChatDictationMode) {
            startInternalDictation()
        } else {
            true
        }
        if (!started) {
            speechRecognitionCoordinator.setManualHoldActive(false, "neural_voice_dictation_fab_failed")
        } else {
            wakeWordManager.setStatusMessage("Continuous Neural Voice Dictation active")
        }
        started
    }
}

fun MainViewModel.onFloatingMicTapped(manualDraftText: String = ""): Boolean {
    _isChatOptionsDrawerOpen.value = false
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

fun MainViewModel.onManualMicHoldStarted(source: String = "manual_mic_hold"): Boolean {
    _isChatOptionsDrawerOpen.value = false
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

fun MainViewModel.onManualMicHoldReleased(source: String = "manual_mic_hold", manualDraftText: String = "") {
    speechRecognitionCoordinator.setManualHoldActive(false, "${source}_released")
    if (_isInChatDictationActive.value || speechRecognitionCoordinator.isInChatDictationMode) {
        toggleInternalDictation(manualDraftText)
    }
}

fun MainViewModel.startVoiceToTextInput(onResult: (String) -> Unit): Boolean {
    if (!checkRecordAudioPermission()) {
        pendingVoiceToTextCallback = onResult
        _requiresAudioPermission.value = true
        wakeWordManager.setStatusMessage("Microphone permission required for voice-to-text")
        return false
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

fun MainViewModel.stopVoiceToTextInput(flushResult: Boolean = true) {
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

fun MainViewModel.toggleVoiceToTextInput(onResult: (String) -> Unit): Boolean {
    return if (_isVoiceToTextInputActive.value) {
        stopVoiceToTextInput(flushResult = true)
        false
    } else {
        startVoiceToTextInput(onResult)
    }
}

fun MainViewModel.startVoiceRecording() {
    startInternalDictation()
}

fun MainViewModel.cancelVoiceRecording() {
    performUnconditionalVoiceTeardown(
        reason = "red_x_cancel_button",
        keepDraft = false,
        enterProcessingTurn = false
    )
    if (_isHandsFreeActive.value &&
        !_isSleepMode.value &&
        !lowPowerModeEnabled.value &&
        !wakeWordManager.isTextInputFocused.value
    ) {
        speechRecognitionCoordinator.manualStopLatched.set(false)
        speechRecognitionCoordinator.setIntentionallyPaused(false)
        com.example.voice.WakeWordVoiceService.setIntentionallyPaused(false)
        rearmHandsFreeListeningIfEligible(reason = "red_x_cancel_resume")
    }
}

fun MainViewModel.finishVoiceRecordingAndSend(manualPromptText: String = "") {
    val bufferedCoordinator = speechRecognitionCoordinator.buildCombinedDictationTranscript(
        _dictationPreviewText.value.trim().ifBlank { null }
    ).trim()
    val bufferedDraft = _currentDraftText.value.trim()
    val bufferedHeard = wakeWordManager.lastHeardText.value.trim()
    val rawBytes: ByteArray
    synchronized(voicePcmOutputStream) {
        rawBytes = voicePcmOutputStream.toByteArray()
        voicePcmOutputStream.reset()
    }

    performUnconditionalVoiceTeardown(
        reason = "finish_voice_recording_and_send",
        keepDraft = false,
        enterProcessingTurn = true
    )

    val hasValidAudio = WakeWordManager.shouldTransmitAudioPacket(rawBytes.size, rawBytes)
    val activeWakeWords = (allChats.value + wakeWordManager.getActiveChats())
        .mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } }
        .distinct()
    val rawCandidateText = manualPromptText.trim()
        .ifBlank { bufferedCoordinator }
        .ifBlank { bufferedDraft }
        .ifBlank { bufferedHeard }
    val sanitizedPrompt = com.example.voice.AudioCommandSanitizer.stripWakeWordTrigger(
        rawText = rawCandidateText,
        customWakeWords = activeWakeWords
    )

    if (!hasValidAudio && sanitizedPrompt.isEmpty()) {
        val notice = "No speech detected — voice turn cancelled"
        wakeWordManager.setStatusMessage(notice)
        _errorMessage.value = notice
        speechRecognitionCoordinator.setProcessingState(false)
        if (_isHandsFreeActive.value && !_isSleepMode.value && !lowPowerModeEnabled.value) {
            speechRecognitionCoordinator.manualStopLatched.set(false)
            rearmHandsFreeListeningIfEligible(reason = "finish_voice_recording_empty_resume")
        } else {
            com.example.voice.AudioStateMediator.updateVoiceSessionState(com.example.voice.VoiceSessionState.IDLE)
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

internal fun MainViewModel.handleBlockedEmptySttVoiceTurn(reason: String) {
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

fun MainViewModel.sendAudioTurn(chatId: Long? = _currentChatId.value) {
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

fun MainViewModel.transcribeVoiceInput(onResult: (String) -> Unit) {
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

fun MainViewModel.setDictateTrigger(trigger: String) {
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

fun MainViewModel.setSendTrigger(trigger: String) {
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

fun MainViewModel.setHeartbeatTrigger(trigger: String) {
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

fun MainViewModel.resetTriggersToDefaults() {
    setDictateTrigger(com.example.voice.AudioCommandSanitizer.DEFAULT_DICTATE_TRIGGER)
    setSendTrigger(com.example.voice.AudioCommandSanitizer.DEFAULT_SEND_TRIGGER)
    setHeartbeatTrigger(com.example.voice.AudioCommandSanitizer.DEFAULT_HEARTBEAT_TRIGGER)
    viewModelScope.launch(Dispatchers.IO) {
        wakeWordRepository.resetSystemTriggersToDefaults(_wakeWordSensitivity.value)
    }
}

fun MainViewModel.addWakeWord(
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

fun MainViewModel.removeWakeWord(wakeWord: WakeWord) {
    viewModelScope.launch(Dispatchers.IO) {
        wakeWordRepository.removeWakeWord(wakeWord)
        _currentUserUid.value?.let { uid ->
            runCatching { firebaseSyncRepository?.deleteWakeWord(uid, wakeWord.id) }
        }
        com.example.voice.WakeAndKeywordCloudSyncEngine.scheduleSyncAfterLocalEdit(
            context = getApplication(),
            wakeWordRepository = wakeWordRepository,
            reason = "wake_word_deleted"
        )
    }
}

fun MainViewModel.removeWakeWordById(id: Long) {
    viewModelScope.launch(Dispatchers.IO) {
        wakeWordRepository.removeWakeWordById(id)
        _currentUserUid.value?.let { uid ->
            runCatching { firebaseSyncRepository?.deleteWakeWord(uid, id) }
        }
        com.example.voice.WakeAndKeywordCloudSyncEngine.scheduleSyncAfterLocalEdit(
            context = getApplication(),
            wakeWordRepository = wakeWordRepository,
            reason = "wake_word_deleted"
        )
    }
}

fun MainViewModel.removeWakeWordByPhrase(phrase: String) {
    viewModelScope.launch(Dispatchers.IO) {
        wakeWordRepository.removeWakeWordByPhrase(phrase)
        com.example.voice.WakeAndKeywordCloudSyncEngine.scheduleSyncAfterLocalEdit(
            context = getApplication(),
            wakeWordRepository = wakeWordRepository,
            reason = "wake_word_deleted"
        )
    }
}

fun MainViewModel.addCustomWakeWord(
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

fun MainViewModel.addCustomWakeWordWithNewChat(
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

fun MainViewModel.setIndividualWakeWordSensitivity(id: Long, sensitivity: Float) {
    val clamped = sensitivity.coerceIn(0.50f, 0.98f)
    viewModelScope.launch(Dispatchers.IO) {
        wakeWordRepository.updateWakeWordSensitivity(id, clamped)
        wakeWordManager.updateWakeWordItemSensitivity(id, clamped)
        syncWakeWordToCloudIfSignedIn(id)
    }
}

fun MainViewModel.setIndividualWakeWordSensitivityPercent(id: Long, sensitivityPercent: Int) {
    val clampedInt = sensitivityPercent.coerceIn(0, 100)
    val floatVal = WakeWord.fromSensitivityInt(clampedInt)
    viewModelScope.launch(Dispatchers.IO) {
        wakeWordRepository.updateWakeWordSensitivity(id, clampedInt)
        wakeWordManager.updateWakeWordItemSensitivity(id, floatVal)
        syncWakeWordToCloudIfSignedIn(id)
    }
}

fun MainViewModel.setIndividualWakeWordSensitivityLevel(id: Long, level: com.example.voice.WakeSensitivityLevel) {
    setIndividualWakeWordSensitivity(id, level.sensitivityValue)
}

fun MainViewModel.reassignWakeWordToChat(wakeWordId: Long, targetChatId: Long) {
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

fun MainViewModel.reassignWakeWordToNewChat(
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

fun MainViewModel.updateConfiguredWakeWordPhrase(id: Long, newPhrase: String) {
    val trimmed = newPhrase.trim()
    if (trimmed.isBlank()) return
    viewModelScope.launch(Dispatchers.IO) {
        wakeWordRepository.updateWakeWordPhrase(id, trimmed)
        syncWakeWordToCloudIfSignedIn(id)
    }
}

fun MainViewModel.toggleConfiguredWakeWord(id: Long, enabled: Boolean) {
    viewModelScope.launch(Dispatchers.IO) {
        wakeWordRepository.setWakeWordEnabled(id, enabled)
        syncWakeWordToCloudIfSignedIn(id)
    }
}

fun MainViewModel.deleteConfiguredWakeWord(id: Long) {
    viewModelScope.launch(Dispatchers.IO) {
        wakeWordRepository.removeWakeWordById(id)
        _currentUserUid.value?.let { uid ->
            runCatching { firebaseSyncRepository?.deleteWakeWord(uid, id) }
        }
        com.example.voice.WakeAndKeywordCloudSyncEngine.scheduleSyncAfterLocalEdit(
            context = getApplication(),
            wakeWordRepository = wakeWordRepository,
            reason = "wake_word_deleted"
        )
    }
}

internal fun MainViewModel.resetHandsFreeToggleDebounceForTest() {
    lastHandsFreeToggleAtMs = 0L
}

fun MainViewModel.toggleHandsFreeVoice(enabled: Boolean? = null) {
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
    com.example.voice.AudioStateMediator.setHandsFreeAutoLoopArmed(next && !lowPowerModeEnabled.value && !_isSleepMode.value)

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
            wakeWordManager.setStatusMessage("Low Power Mode active — background listener disabled (UI mic button ready)")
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
        speechRecognitionCoordinator.setInChatDictationMode(false, forceClearWakeLatch = true)
        com.example.voice.WakeWordVoiceService.setIntentionallyPaused(true)
        stopContinuousWakeWordListening(markIntentionallyPaused = true)
        wakeWordManager.setStatusMessage("Hands-free voice standby")
    }
}

fun MainViewModel.toggleHandsFreeMode(enabled: Boolean? = null) {
    toggleHandsFreeVoice(enabled)
}

fun MainViewModel.setHandsFreeModeEnabled(enabled: Boolean) {
    _hasRecordAudioPermission.value = checkRecordAudioPermission()
    if (enabled) {
        _requiresAudioPermission.value = !_hasRecordAudioPermission.value
    }
    if (enabled != _isHandsFreeActive.value) {
        lastHandsFreeToggleAtMs = 0L
    }
    toggleHandsFreeVoice(enabled)
}

fun MainViewModel.updateCurrentDraftText(text: String) {
    _currentDraftText.value = text
}

fun MainViewModel.triggerManualHeartbeatPing() {
    _lastHeartbeatPingTime.value = System.currentTimeMillis()
    com.example.coupler.ChromeBridgeSocketManager.recordHeartbeatPing()
    com.example.heartbeat.HeartbeatAlarmReceiver.scheduleHeartbeatPing(getApplication(), 0L)
    com.example.voice.AudioCommandSanitizer.playHeartbeatConfirmation(getApplication())
}

fun MainViewModel.startRecordingWakeSnippet(chatId: Long, slotIndex: Int): Boolean {
    if (!ensureMicrophonePermission(startWakeListeningWhenGranted = false)) {
        _activeRecordingSlot.value = null
        return false
    }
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

internal fun MainViewModel.startRecordingTimer() {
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

internal fun MainViewModel.stopRecordingTimer() {
    recordingTimerJob?.cancel()
    recordingTimerJob = null
    _snippetRecordingDurationMs.value = 0L
}

fun MainViewModel.stopRecordingWakeSnippet(chatId: Long, slotIndex: Int) {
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

fun MainViewModel.saveCustomWakeWordWithSamples(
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

fun MainViewModel.cancelRecordingWakeSnippet() {
    audioRecorder.cancel()
    _activeRecordingSlot.value = null
    stopRecordingTimer()
    if (_isHandsFreeActive.value) {
        wakeWordManager.restartWakeListeningAfterTurn()
        scheduleSpeechRecognizerRestart(delayMs = 250L)
    }
}

fun MainViewModel.playSnippetPreview(filePath: String) {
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

fun MainViewModel.playCapturedSnippetTestBuffer() {
    val wavBytes = wakeWordManager.getCapturedSnippetWav()
    if (wavBytes.isNotEmpty()) {
        snippetPlayer.playPcmOrWavBytes(wavBytes, WakeWordManager.SAMPLE_RATE_HZ, "captured_snippet_buffer")
    }
}

fun MainViewModel.pauseSnippetPreview() {
    snippetPlayer.pause()
}

fun MainViewModel.resumeSnippetPreview() {
    snippetPlayer.resume()
}

fun MainViewModel.stopSnippetPreview() {
    snippetPlayer.stop()
}

fun MainViewModel.playAllWakeSnippets(chatId: Long) {
    viewModelScope.launch(Dispatchers.IO) {
        val samples = repository.getSamplesForChat(chatId).sortedBy { it.sampleIndex }
        val files = samples.map { java.io.File(it.samplePath) }
        snippetPlayer.playSequence(files)
    }
}

fun MainViewModel.deleteWakeWordSampleById(chatId: Long, sampleId: Long, filePath: String) {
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

fun MainViewModel.pruneOrphanedWakeSnippets() {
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

fun MainViewModel.startWakeWordEnrollment(onSampleCaptured: (ShortArray) -> Unit) {
    wakeWordManager.startEnrollmentCapture(onSampleCaptured)
}

fun MainViewModel.stopWakeWordEnrollment() {
    wakeWordManager.stopEnrollmentCapture()
}

fun MainViewModel.saveWakeWordSample(chatId: Long, sampleIndex: Int, pcm: ShortArray) {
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

            loadWakeWordSamples(chatId)
            _wakeWordStorageBytes.value = wakeWordStorageManager.getTotalStorageBytes()
        } catch (e: Exception) {
            android.util.Log.e("MainViewModel", "Failed to save wake word sample", e)
        }
    }
}

fun MainViewModel.deleteWakeWordSamples(chatId: Long) {
    viewModelScope.launch(Dispatchers.IO) {
        snippetPlayer.stop()
        wakeWordStorageManager.deleteAllSnippetsForChat(chatId)
        repository.deleteSamplesForChat(chatId)
        wakeWordManager.updateEnrollmentSamples(chatId, emptyList())
        _wakeWordStorageBytes.value = wakeWordStorageManager.getTotalStorageBytes()
    }
}

fun MainViewModel.loadWakeWordSamples(chatId: Long) {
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

fun MainViewModel.getSamplesForChatFlow(chatId: Long) = repository.getSamplesForChatFlow(chatId)

fun MainViewModel.setContextualRoutingEnabled(enabled: Boolean) {
    com.example.util.AppSettingsManager.setContextualRoutingEnabled(getApplication(), enabled)
}

fun MainViewModel.setPromptFavoritesOnWake(enabled: Boolean) {
    com.example.util.AppSettingsManager.setPromptFavoritesOnWake(getApplication(), enabled)
}

fun MainViewModel.openWakeFavoritesPicker() {
    _showWakeFavoritesPickerDialog.value = true
    com.example.voice.AudioStateMediator.setIsolatedModalActive("wake_favorites_picker", true)
}

fun MainViewModel.dismissWakeFavoritesPicker() {
    _showWakeFavoritesPickerDialog.value = false
    com.example.voice.AudioStateMediator.setIsolatedModalActive("wake_favorites_picker", false)
}

fun MainViewModel.triggerWakeActivationWithContextualOverlay(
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
        com.example.voice.AudioStateMediator.setIsolatedModalActive("wake_activation_overlay", true)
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

    val showWakeOverlay = !executeDirectlyWithoutOverlay
    _pendingWakeActivationOverlay.value = if (showWakeOverlay) overlayState else null
    com.example.voice.AudioStateMediator.setIsolatedModalActive("wake_activation_overlay", showWakeOverlay)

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

fun MainViewModel.confirmWakeActivationChatSelection(selectedChat: ChatSession) {
    val pendingState = _pendingWakeActivationOverlay.value
    _pendingWakeActivationOverlay.value = null
    com.example.voice.AudioStateMediator.setIsolatedModalActive("wake_activation_overlay", false)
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

fun MainViewModel.dismissPendingWakeActivationOverlay() {
    _pendingWakeActivationOverlay.value = null
    com.example.voice.AudioStateMediator.setIsolatedModalActive("wake_activation_overlay", false)
}

fun MainViewModel.dismissWakeConversationSummary() {
    _wakeConversationSummary.value = null
}

fun MainViewModel.generateWakeAiSummary() {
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

fun MainViewModel.selectPredefinedWakeWord(phrase: String) {
    val clean = phrase.trim().ifBlank { "Hey Gemini" }
    saveCustomWakeWordToPrefs(clean)
    com.example.voice.LocalKeywordSpotterEngine.syncConfiguration(
        customWakePhrase = clean,
        sensitivityThreshold = _wakeWordSensitivity.value,
        targetChatId = _currentChatId.value
    )
    _customWakeTemplateStatusMessage.value = "Active wake word set to \"$clean\"."
}

fun MainViewModel.trainCustomWakeWordTemplate(phrase: String, pcmBytes: ByteArray? = null) {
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

fun MainViewModel.setDefaultWakeRoutingMode(mode: com.example.util.DefaultWakeChatRoutingMode) {
    com.example.util.AppSettingsManager.setDefaultWakeRoutingMode(getApplication(), mode)
}

fun MainViewModel.setDesignatedWakeFavoriteChatId(chatId: Long?) {
    if (chatId != null && chatId > 0L) {
        com.example.util.AppSettingsManager.setDesignatedWakeFavoriteChatId(getApplication(), chatId)
    }
}

fun MainViewModel.refreshLocationPermissionState(): com.example.voice.PermissionGuard.LocationPermissionState {
    val current = com.example.voice.PermissionGuard.checkLocationPermissionState(getApplication())
    _locationPermissionState.value = current
    return current
}

/**
 * Starts hands-free persistence directly from IDLE into the single-engine LISTENING state.
 */
fun MainViewModel.startHandsFreeFromIdle(reason: String = "gesture_tap_start") {
    lastHandsFreeToggleAtMs = 0L
    if (_isSleepMode.value) {
        _isSleepMode.value = false
        _sleepModeReason.value = ""
        audioRecorder.setIntentionallyPaused(false)
        speechRecognitionCoordinator.setSleeping(false)
        com.example.voice.WakeWordVoiceService.setSleepMode(false)
    }
    _isHandsFreeActive.value = true
    appPrefs.edit().putBoolean("hands_free_active", true).apply()
    com.example.voice.AudioStateMediator.setHandsFreeAutoLoopArmed(!lowPowerModeEnabled.value)
    speechRecognitionCoordinator.manualStopLatched.set(false)
    speechRecognitionCoordinator.setIntentionallyPaused(false)
    speechRecognitionCoordinator.unlockTurnProcessingForRearm(reason)
    com.example.voice.WakeWordVoiceService.setIntentionallyPaused(false)
    if (checkRecordAudioPermission() && !lowPowerModeEnabled.value) {
        com.example.voice.WakeWordVoiceService.ensurePassiveStandbyAudioFocusHeld(
            context = getApplication(),
            useExclusive = true
        )
        if (android.speech.SpeechRecognizer.isRecognitionAvailable(getApplication())) {
            wakeWordManager.isExternalSpeechRecognizerActive = true
            com.example.voice.WakeWordVoiceService.isForegroundCoordinatorOwningMic = true
            com.example.voice.WakeWordVoiceService.setExternalSpeechRecognizerActive(true)
            speechRecognitionCoordinator.startListening(
                userInitiated = true,
                bypassRateLimit = true,
                reason = reason
            )
        }
        com.example.voice.AudioStateMediator.updateVoiceSessionState(
            com.example.voice.VoiceSessionState.LISTENING,
            source = reason
        )
    } else if (!hasAllForegroundVoicePermissions()) {
        pendingWakeStartAfterPermission = true
        requestMissingVoicePermissions()
    }
}

/**
 * Triggers immediate TTS barge-in from PROCESSING_TTS -> LISTENING while keeping hands-free active.
 */
fun MainViewModel.bargeInTtsAndRearmListening(reason: String = "gesture_barge_in") {
    _isHandsFreeActive.value = true
    appPrefs.edit().putBoolean("hands_free_active", true).apply()
    _isSleepMode.value = false
    _sleepModeReason.value = ""
    com.example.voice.AudioStateMediator.setHandsFreeAutoLoopArmed(!lowPowerModeEnabled.value)
    if (isStreamingVoicePlayerInitialized) {
        runCatching { streamingVoicePlayer.stop() }
    }
    if (isTextToSpeechManagerInitialized) {
        runCatching { textToSpeechManager.bargeInAndStop() }
    }
    speechRecognitionCoordinator.unlockTurnProcessingForRearm(reason)
    speechRecognitionCoordinator.manualStopLatched.set(false)
    speechRecognitionCoordinator.setIntentionallyPaused(false)
    com.example.voice.WakeWordVoiceService.setIntentionallyPaused(false)
    if (checkRecordAudioPermission() && !lowPowerModeEnabled.value) {
        com.example.voice.WakeWordVoiceService.ensurePassiveStandbyAudioFocusHeld(
            context = getApplication(),
            useExclusive = true
        )
        rearmHandsFreeListeningIfEligible(reason = reason, userInitiated = true)
    }
}

/**
 * Explicitly stops hands-free persistence, settles FSM to IDLE, and calls
 * [WakeWordVoiceService.abandonExclusiveAudioFocus] with `forceStopOrCall = true`.
 */
fun MainViewModel.explicitStopHandsFreeVoice(reason: String = "explicit_user_stop") {
    lastHandsFreeToggleAtMs = 0L
    if (isStreamingVoicePlayerInitialized) {
        runCatching { streamingVoicePlayer.stop() }
    }
    if (isTextToSpeechManagerInitialized) {
        runCatching { textToSpeechManager.stop(notifyStopped = false) }
    }
    _isHandsFreeActive.value = false
    appPrefs.edit().putBoolean("hands_free_active", false).apply()
    _isInChatDictationActive.value = false
    com.example.voice.AudioStateMediator.setHandsFreeAutoLoopArmed(false)
    speechRecognitionCoordinator.setInChatDictationMode(false, forceClearWakeLatch = true)
    speechRecognitionCoordinator.unlockTurnProcessingForRearm(reason)
    speechRecognitionCoordinator.stopListening(markIntentionallyPaused = true)
    com.example.voice.WakeWordVoiceService.setIntentionallyPaused(true)
    com.example.voice.AudioStateMediator.updateVoiceSessionState(
        com.example.voice.VoiceSessionState.IDLE,
        source = reason
    )
    com.example.voice.WakeWordVoiceService.abandonExclusiveAudioFocus(
        context = getApplication(),
        reason = reason,
        forceStopOrCall = true
    )
    wakeWordManager.abandonExclusiveAudioFocus(reason = reason, forceStopOrCall = true)
    com.example.voice.AudioStateMediator.notifyHandsFreeStoppedForDeferredChimeCheck()
}

/**
 * Unified 3-state Voice FSM gesture dispatcher bound directly to [AudioStateMediator.voiceSessionState].
 */
fun MainViewModel.handleVoiceHudGesture(
    gesture: com.example.voice.VoiceFsmGesture,
    onOpenDiagnostics: () -> Unit = {},
    onResetPillPosition: () -> Unit = {}
): com.example.voice.VoiceFsmActionResult {
    return com.example.voice.VoiceGestureManager.handleVoiceFsmGesture(
        currentSessionState = com.example.voice.AudioStateMediator.voiceSessionState.value,
        gesture = gesture,
        isHandsFreeActive = _isHandsFreeActive.value && !_isSleepMode.value,
        onStartListening = { startHandsFreeFromIdle("hud_gesture_${gesture.name.lowercase()}") },
        onBargeInToListening = { bargeInTtsAndRearmListening("hud_gesture_barge_in_${gesture.name.lowercase()}") },
        onToggleWhileListening = { explicitStopHandsFreeVoice("hud_gesture_toggle_stop_${gesture.name.lowercase()}") },
        onExplicitStopIdle = { explicitStopHandsFreeVoice("hud_gesture_swipe_dismiss") },
        onOpenDiagnostics = onOpenDiagnostics,
        onResetPillPosition = onResetPillPosition
    )
}

/**
 * Routes single tap on the Voice Activity pill / TopBar radar badge directly through the
 * 3-state Voice FSM (`IDLE` -> `LISTENING`, `PROCESSING_TTS` -> barge-in `LISTENING`,
 * `LISTENING` -> explicit stop `IDLE`).
 */
fun MainViewModel.toggleActivityListeningPauseResume() {
    if (_pendingDictionaryConfirmation.value != null) {
        cancelPendingDictionaryConfirmation()
        return
    }
    when (com.example.voice.AudioStateMediator.voiceSessionState.value) {
        com.example.voice.VoiceSessionState.PROCESSING_TTS -> {
            bargeInTtsAndRearmListening(reason = "activity_pill_barge_in")
        }
        com.example.voice.VoiceSessionState.IDLE -> {
            if (_isSleepMode.value) {
                exitSleepModeAndResumeListening(reason = "Resumed via Activity indicator")
            } else {
                startHandsFreeFromIdle(reason = "activity_pill_start")
            }
        }
        com.example.voice.VoiceSessionState.LISTENING -> {
            if (_isHandsFreeActive.value || isPassiveEngineActivelyListening.value || _isInChatDictationActive.value) {
                explicitStopHandsFreeVoice(reason = "activity_pill_explicit_stop")
            } else {
                startHandsFreeFromIdle(reason = "activity_pill_start")
            }
        }
    }
}

fun MainViewModel.upsertKeywordDictionaryRule(rule: com.example.voice.KeywordDictionaryRule) {
    AppSettingsManager.upsertKeywordDictionaryRule(getApplication(), rule)
}

fun MainViewModel.deleteKeywordDictionaryRule(ruleId: String) {
    AppSettingsManager.deleteKeywordDictionaryRule(getApplication(), ruleId)
}

fun MainViewModel.toggleKeywordDictionaryRuleEnabled(ruleId: String, enabled: Boolean) {
    AppSettingsManager.toggleKeywordDictionaryRuleEnabled(getApplication(), ruleId, enabled)
}

fun MainViewModel.installDefaultKeywordDictionaryPresets() {
    AppSettingsManager.installDefaultKeywordDictionaryPresets(getApplication())
}

fun MainViewModel.clearKeywordDictionaryLogs() {
    com.example.util.KeywordDictionaryLogManager.clearLogs(getApplication())
}

internal fun MainViewModel.collectCombinedKeywordAndBookmarkRules(): List<com.example.voice.KeywordDictionaryRule> {
    val staticRules = AppSettingsManager.keywordDictionaryRules.value
    val bookmarkRules = runCatching { voiceSettingsRepository.toKeywordDictionaryRules() }.getOrDefault(emptyList())
    return staticRules + bookmarkRules
}

fun MainViewModel.validateCustomWakeTriggerPhrase(
    rawPhrase: String,
    editingTriggerId: String? = null
): com.example.voice.TriggerPhraseValidationResult {
    return voiceSettingsRepository.validatePhrase(
        rawPhrase = rawPhrase,
        editingTriggerId = editingTriggerId,
        activeWakeWords = collectAllActiveWakePhrases() + MainViewModel.BUILT_IN_DEFAULT_WAKE_PHRASES,
        activeKeywordRules = AppSettingsManager.keywordDictionaryRules.value
    )
}

suspend fun MainViewModel.saveCustomWakeTrigger(
    id: String? = null,
    rawPhrase: String,
    targetConversationId: String,
    targetTurnId: String,
    label: String,
    isEnabled: Boolean = true
): com.example.data.repository.VoiceBookmarkSaveResult {
    return voiceSettingsRepository.upsertTrigger(
        id = id,
        rawPhrase = rawPhrase,
        targetConversationId = targetConversationId,
        targetTurnId = targetTurnId,
        label = label,
        isEnabled = isEnabled,
        activeWakeWords = collectAllActiveWakePhrases() + MainViewModel.BUILT_IN_DEFAULT_WAKE_PHRASES,
        activeKeywordRules = AppSettingsManager.keywordDictionaryRules.value
    )
}

fun MainViewModel.toggleCustomWakeTriggerEnabled(triggerId: String, enabled: Boolean) {
    viewModelScope.launch {
        voiceSettingsRepository.setTriggerEnabled(triggerId, enabled)
    }
}

fun MainViewModel.deleteCustomWakeTrigger(
    triggerId: String,
    onDeleted: (com.example.voice.CustomWakeTriggerEntity?) -> Unit = {}
) {
    viewModelScope.launch {
        val removed = voiceSettingsRepository.deleteTrigger(triggerId)
        withContext(Dispatchers.Main.immediate) {
            onDeleted(removed)
        }
    }
}

fun MainViewModel.restoreCustomWakeTrigger(entity: com.example.voice.CustomWakeTriggerEntity) {
    viewModelScope.launch {
        voiceSettingsRepository.restoreTrigger(entity)
        voiceSettingsRepository.refreshOrphanedStatus(AppSettingsManager.pinnedMessageIds.value)
    }
}

fun MainViewModel.evaluateKeywordDictionaryDryRun(transcript: String): com.example.voice.KeywordDictionaryEvaluationResult {
    val rules = collectCombinedKeywordAndBookmarkRules()
    val availableIds = allChats.value.map { it.id }.toSet().takeIf { it.isNotEmpty() }
    val result = com.example.voice.KeywordDictionaryEngine.evaluateSpokenInput(
        spokenTranscript = transcript,
        rules = rules,
        activeChatId = _currentChatId.value,
        availableChatIds = availableIds
    )
    com.example.util.KeywordDictionaryLogManager.recordEvaluation(getApplication(), result.logEntry)
    return result
}

fun MainViewModel.handleStabilizedKeywordBoundaryTranscript(
    candidates: List<String>,
    isDictationSegment: Boolean,
    stabilizationSource: com.example.voice.TranscriptStabilizationSource
): Boolean {
    if (!com.example.voice.UtteranceShapeFilter.isStabilizedSource(stabilizationSource)) {
        return false
    }
    if (_isSleepMode.value || _isVoiceToTextInputActive.value) {
        return false
    }
    val primaryTranscript = candidates.firstOrNull()?.trim().orEmpty()
    if (primaryTranscript.isBlank()) return false

    val activeGate = _pendingDictionaryConfirmation.value
    if (activeGate != null) {
        if (stabilizationSource == com.example.voice.TranscriptStabilizationSource.FINAL_PACKET) {
            return handleActiveNavigationGateFinalPacket(primaryTranscript)
        }
        val incomingFingerprint = com.example.voice.UtteranceShapeFilter.buildFingerprint(primaryTranscript)
        return activeGate.triggerFingerprint.isNotBlank() && incomingFingerprint == activeGate.triggerFingerprint
    }

    val rules = collectCombinedKeywordAndBookmarkRules()
    if (rules.isEmpty()) return false
    return evaluateAndExecuteKeywordDictionaryForSpokenInput(
        spokenTranscript = primaryTranscript,
        stabilizationSource = stabilizationSource,
        isDuringContinuousDictation = isDictationSegment
    )
}

internal fun MainViewModel.handleActiveNavigationGateFinalPacket(primaryTranscript: String): Boolean {
    val active = _pendingDictionaryConfirmation.value
        ?: if (nonAuditoryNavigationGate.gateState.value.isActive) null else return false
    val activeFingerprint = active?.triggerFingerprint
        ?: nonAuditoryNavigationGate.gateState.value.triggerFingerprint
    val activeEpoch = active?.triggerSequenceEpoch ?: nonAuditoryNavigationGate.gateState.value.gateId
    val incomingFingerprint = com.example.voice.UtteranceShapeFilter.buildFingerprint(primaryTranscript)
    // Revision #2: Drop duplicate onResults ACK matching the active countdown's triggering payload
    if (activeFingerprint.isNotBlank() && incomingFingerprint == activeFingerprint) {
        wakeWordManager.appendDiagnosticTraceLog(
            stage = "NAV_GATE_DUPLICATE_ACK_DROPPED",
            details = "epoch=$activeEpoch fingerprint=\"${incomingFingerprint.take(40)}\""
        )
        return true
    }

    if (nonAuditoryNavigationGate.gateState.value.isActive &&
        nonAuditoryNavigationGate.onIncomingSpeech(primaryTranscript, isFinal = true)
    ) {
        return true
    }

    val controlEval = com.example.voice.UtteranceShapeFilter.evaluateGateControlIntent(
        rawTranscript = primaryTranscript,
        isFinal = true
    )
    when (controlEval.intent) {
        com.example.voice.GateControlIntentType.CANCEL -> {
            cancelPendingDictionaryConfirmation(
                reason = "voice_cancel:${controlEval.matchedToken ?: "cancel"}",
                timedOutWithoutConfirmation = false
            )
            return true
        }
        com.example.voice.GateControlIntentType.CONFIRM -> {
            confirmPendingDictionaryConfirmationNow(
                reason = "voice_confirm:${controlEval.matchedToken ?: "confirm"}"
            )
            return true
        }
        com.example.voice.GateControlIntentType.NONE -> Unit
    }
    return false
}

fun MainViewModel.evaluateAndExecuteKeywordDictionaryForSpokenInput(
    spokenTranscript: String,
    stabilizationSource: com.example.voice.TranscriptStabilizationSource =
        com.example.voice.TranscriptStabilizationSource.FINAL_PACKET,
    isDuringContinuousDictation: Boolean = _isInChatDictationActive.value || speechRecognitionCoordinator.isInChatDictationMode
): Boolean {
    if (!com.example.voice.UtteranceShapeFilter.isStabilizedSource(stabilizationSource)) {
        return false
    }
    val activeGate = _pendingDictionaryConfirmation.value
    if (activeGate != null || nonAuditoryNavigationGate.gateState.value.isActive) {
        if (stabilizationSource == com.example.voice.TranscriptStabilizationSource.FINAL_PACKET) {
            return handleActiveNavigationGateFinalPacket(spokenTranscript)
        }
        val fp = com.example.voice.UtteranceShapeFilter.buildFingerprint(spokenTranscript)
        val activeFp = activeGate?.triggerFingerprint ?: nonAuditoryNavigationGate.gateState.value.triggerFingerprint
        return activeFp.isNotBlank() && fp == activeFp
    }

    val rules = collectCombinedKeywordAndBookmarkRules()
    if (rules.isEmpty()) return false
    val availableIds = allChats.value.map { it.id }.toSet().takeIf { it.isNotEmpty() }
    val result = com.example.voice.KeywordDictionaryEngine.evaluateSpokenInput(
        spokenTranscript = spokenTranscript,
        rules = rules,
        activeChatId = _currentChatId.value,
        availableChatIds = availableIds,
        stabilizationSource = stabilizationSource
    )
    // Log meaningful evaluations (matches, Guard 1 ignored conversational hits, unavailable, disabled)
    if (result.outcome != com.example.voice.KeywordEvaluationOutcome.NO_MATCH) {
        com.example.util.KeywordDictionaryLogManager.recordEvaluation(getApplication(), result.logEntry)
    }

    val matchedRule = result.matchedRule ?: return false
    if (!result.outcome.isPositiveTrigger) return false

    // Revision #1: Capture clean pre-command dictation & composer prompt buffer snapshot BEFORE ingesting command tokens
    val preGateSegments = if (isDuringContinuousDictation) {
        speechRecognitionCoordinator.snapshotAccumulatedDictationSegments()
    } else {
        emptyList()
    }
    val cleanPreGatePreview = if (isDuringContinuousDictation) {
        preGateSegments.joinToString(" ").trim()
    } else {
        _dictationPreviewText.value
    }
    val preGateDraft = _currentDraftText.value
    val activePromptSnap = _activePromptTextSnapshot.value.ifEmpty { preGateDraft }
    val selStartSnap = _selectionRangeSnapshotStart.value.coerceIn(0, activePromptSnap.length)
    val selEndSnap = _selectionRangeSnapshotEnd.value.coerceIn(0, activePromptSnap.length)

    if (!matchedRule.id.startsWith(com.example.data.repository.VoiceSettingsRepository.BOOKMARK_RULE_ID_PREFIX)) {
        AppSettingsManager.recordKeywordDictionaryRuleHit(getApplication(), matchedRule.id)
    }

    if (result.requiresCancellableConfirmation) {
        if (isDuringContinuousDictation) {
            _dictationPreviewText.value = cleanPreGatePreview
            speechRecognitionCoordinator.pauseDictationFinalizeTimersForGate()
        }
        scheduleKeywordDictionaryConfirmedExecution(
            rule = matchedRule,
            spokenTranscript = spokenTranscript,
            trailingPrompt = result.trailingPrompt,
            timeoutPolicy = result.timeoutPolicy,
            triggerFingerprint = result.triggerFingerprint,
            wasDictatingBeforeGate = isDuringContinuousDictation,
            preGateDraftSnapshot = preGateDraft,
            preGatePreviewSnapshot = cleanPreGatePreview,
            preGateAccumulatedSegmentsSnapshot = preGateSegments,
            activePromptTextSnapshot = activePromptSnap,
            selectionRangeSnapshotStart = selStartSnap,
            selectionRangeSnapshotEnd = selEndSnap
        )
    } else {
        if (isDuringContinuousDictation) {
            _dictationPreviewText.value = cleanPreGatePreview
        }
        com.example.voice.AudioCommandSanitizer.playVoiceCommandHaptic(
            getApplication(),
            "Keyword: ${matchedRule.keyword}"
        )
        executeKeywordDictionaryActionImmediate(
            rule = matchedRule,
            spokenTranscript = spokenTranscript,
            trailingPrompt = result.trailingPrompt
        )
    }
    return true
}

internal fun MainViewModel.scheduleKeywordDictionaryConfirmedExecution(
    rule: com.example.voice.KeywordDictionaryRule,
    spokenTranscript: String,
    trailingPrompt: String?,
    timeoutPolicy: com.example.voice.NavigationGateTimeoutPolicy =
        com.example.voice.NavigationGateTimeoutPolicy.AUTO_EXECUTE_ON_TIMEOUT,
    triggerFingerprint: String = com.example.voice.UtteranceShapeFilter.buildFingerprint(spokenTranscript),
    wasDictatingBeforeGate: Boolean = false,
    preGateDraftSnapshot: String = _currentDraftText.value,
    preGatePreviewSnapshot: String = _dictationPreviewText.value,
    preGateAccumulatedSegmentsSnapshot: List<String> = emptyList(),
    activePromptTextSnapshot: String = _activePromptTextSnapshot.value.ifEmpty { preGateDraftSnapshot },
    selectionRangeSnapshotStart: Int = _selectionRangeSnapshotStart.value.coerceIn(0, activePromptTextSnapshot.length),
    selectionRangeSnapshotEnd: Int = _selectionRangeSnapshotEnd.value.coerceIn(0, activePromptTextSnapshot.length)
) {
    dictionaryConfirmationJob?.cancel()
    dictionaryConfirmationJob = null
    val totalMs = com.example.navigation.NonAuditoryNavigationGate.DEFAULT_COUNTDOWN_MS
    val confirmId = System.nanoTime()
    val sequenceEpoch = ++dictionaryGateSequenceEpoch
    val targetLabel = rule.targetSummary()
    val isDestructive = timeoutPolicy ==
        com.example.voice.NavigationGateTimeoutPolicy.REQUIRE_CONFIRMATION_OR_CANCEL_ON_TIMEOUT

    // Acoustic Silence Invariant: strictly zero chimes, TTS prompts, or system notifications during 1.5s gate
    com.example.voice.AudioStateMediator.setIsolatedModalActive("dictionary_confirmation", true)
    com.example.voice.AudioCommandSanitizer.playNavigationGateStartTickHaptic(getApplication())

    val pendingSnapshot = com.example.voice.PendingDictionaryConfirmation(
        confirmationId = confirmId,
        ruleId = rule.id,
        matchedKeyword = rule.keyword,
        targetLabel = targetLabel,
        targetChatId = rule.targetChatId,
        targetTurnId = rule.targetTurnId,
        functionType = if (rule.targetType == com.example.voice.KeywordTargetType.CHAT_ID) null else rule.functionType,
        starterPrompt = rule.starterPrompt ?: trailingPrompt,
        spokenTranscript = spokenTranscript,
        remainingMs = totalMs,
        totalDurationMs = totalMs,
        timeoutPolicy = timeoutPolicy,
        triggerSequenceEpoch = sequenceEpoch,
        triggerFingerprint = triggerFingerprint,
        wasDictatingBeforeGate = wasDictatingBeforeGate,
        preGateDraftSnapshot = preGateDraftSnapshot,
        preGatePreviewSnapshot = preGatePreviewSnapshot,
        preGateAccumulatedSegmentsSnapshot = preGateAccumulatedSegmentsSnapshot,
        activePromptTextSnapshot = activePromptTextSnapshot,
        selectionRangeSnapshotStart = selectionRangeSnapshotStart,
        selectionRangeSnapshotEnd = selectionRangeSnapshotEnd,
        dictationSegmentBufferSnapshot = preGateAccumulatedSegmentsSnapshot
    )
    _pendingDictionaryConfirmation.value = pendingSnapshot

    wakeWordManager.setStatusMessage(
        if (isDestructive) {
            "Confirm \"$targetLabel\" in 1.5s or tap capsule to cancel"
        } else {
            "Executing \"$targetLabel\" in 1.5s — tap capsule to cancel"
        }
    )

    val gateSnapshot = com.example.navigation.PromptBufferSnapshot(
        text = activePromptTextSnapshot.ifEmpty { preGateDraftSnapshot },
        selectionStart = selectionRangeSnapshotStart,
        selectionEnd = selectionRangeSnapshotEnd,
        dictationSegments = preGateAccumulatedSegmentsSnapshot,
        previewText = preGatePreviewSnapshot,
        wasDictating = wasDictatingBeforeGate
    )

    nonAuditoryNavigationGate.triggerGate(
        scope = viewModelScope,
        targetLabel = targetLabel,
        isDestructive = isDestructive,
        snapshot = gateSnapshot,
        triggerFingerprint = triggerFingerprint,
        totalDurationMs = totalMs,
        onTick = { remainingMs, _ ->
            val current = _pendingDictionaryConfirmation.value
            if (current != null && current.confirmationId == confirmId) {
                _pendingDictionaryConfirmation.value = current.copy(remainingMs = remainingMs)
            }
        },
        onConfirmExecute = {
            val active = _pendingDictionaryConfirmation.value ?: pendingSnapshot
            _pendingDictionaryConfirmation.value = null
            com.example.voice.AudioStateMediator.setIsolatedModalActive("dictionary_confirmation", false)
            if (active.wasDictatingBeforeGate) {
                _dictationPreviewText.value = active.preGatePreviewSnapshot
                speechRecognitionCoordinator.restoreAccumulatedDictationSegments(
                    active.dictationSegmentBufferSnapshot.ifEmpty {
                        active.preGateAccumulatedSegmentsSnapshot
                    }
                )
            }
            executeKeywordDictionaryActionImmediate(
                rule = rule,
                spokenTranscript = spokenTranscript,
                trailingPrompt = rule.starterPrompt ?: trailingPrompt
            )
        },
        onCancelled = { reason, timedOutWithoutConfirmation, _ ->
            val active = _pendingDictionaryConfirmation.value ?: pendingSnapshot
            finalizeCancelledDictionaryConfirmation(
                active = active,
                reason = reason,
                timedOutWithoutConfirmation = timedOutWithoutConfirmation
            )
        }
    )
}

fun MainViewModel.confirmPendingDictionaryConfirmationNow(reason: String = "explicit_confirm") {
    val active = _pendingDictionaryConfirmation.value
    if (nonAuditoryNavigationGate.gateState.value.isActive) {
        wakeWordManager.appendDiagnosticTraceLog(
            stage = "NAV_GATE_CONFIRMED",
            details = "reason=$reason target=${active?.targetLabel ?: nonAuditoryNavigationGate.gateState.value.targetLabel} epoch=${active?.triggerSequenceEpoch ?: nonAuditoryNavigationGate.gateState.value.gateId}"
        )
        if (nonAuditoryNavigationGate.confirmNow(reason)) {
            return
        }
    }
    if (active == null) return
    val matchedRule = collectCombinedKeywordAndBookmarkRules()
        .firstOrNull { it.id == active.ruleId }
        ?: com.example.voice.KeywordDictionaryRule(
            id = active.ruleId,
            keyword = active.matchedKeyword,
            targetType = if (active.targetChatId != null && (active.functionType == null || active.targetTurnId != null)) {
                com.example.voice.KeywordTargetType.CHAT_ID
            } else {
                com.example.voice.KeywordTargetType.APP_FUNCTION
            },
            targetChatId = active.targetChatId,
            targetTurnId = active.targetTurnId,
            functionType = active.functionType ?: com.example.voice.KeywordAppFunction.OPEN_CHAT,
            starterPrompt = active.starterPrompt
        )
    dictionaryConfirmationJob?.cancel()
    dictionaryConfirmationJob = null
    _pendingDictionaryConfirmation.value = null
    com.example.voice.AudioStateMediator.setIsolatedModalActive("dictionary_confirmation", false)
    com.example.voice.AudioStateMediator.setNonAuditoryNavigationGateActive(false)
    if (active.wasDictatingBeforeGate) {
        _dictationPreviewText.value = active.preGatePreviewSnapshot
        speechRecognitionCoordinator.restoreAccumulatedDictationSegments(
            active.dictationSegmentBufferSnapshot.ifEmpty {
                active.preGateAccumulatedSegmentsSnapshot
            }
        )
    }
    wakeWordManager.appendDiagnosticTraceLog(
        stage = "NAV_GATE_CONFIRMED",
        details = "reason=$reason target=${active.targetLabel} epoch=${active.triggerSequenceEpoch}"
    )
    executeKeywordDictionaryActionImmediate(
        rule = matchedRule,
        spokenTranscript = active.spokenTranscript,
        trailingPrompt = active.starterPrompt
    )
}

/**
 * Restores prompt input text, cursor [TextRange] selection, and accumulated dictation
 * segments from the snapshot captured prior to entering the 1.5s Draggable Capsule gate.
 */
fun MainViewModel.restoreDictationBuffer(active: com.example.voice.PendingDictionaryConfirmation) {
    val restoredPrompt = active.activePromptTextSnapshot.ifEmpty { active.preGateDraftSnapshot }
    val safeStart = active.selectionRangeSnapshotStart.coerceIn(0, restoredPrompt.length)
    val safeEnd = active.selectionRangeSnapshotEnd.coerceIn(0, restoredPrompt.length)
    _currentDraftText.value = restoredPrompt
    _activePromptTextSnapshot.value = restoredPrompt
    _selectionRangeSnapshotStart.value = safeStart
    _selectionRangeSnapshotEnd.value = safeEnd
    _restoredPromptBufferEvent.value = RestoredPromptBuffer(
        text = restoredPrompt,
        selectionStart = safeStart,
        selectionEnd = safeEnd
    )

    val restoredSegments = active.dictationSegmentBufferSnapshot.ifEmpty {
        active.preGateAccumulatedSegmentsSnapshot
    }
    _dictationPreviewText.value = active.preGatePreviewSnapshot
    if (active.wasDictatingBeforeGate) {
        _isInChatDictationActive.value = true
        speechRecognitionCoordinator.resumeContinuousDictationAfterGateCancel(
            snapshot = restoredSegments,
            reason = "restore_dictation_buffer"
        )
    } else if (restoredSegments.isNotEmpty()) {
        speechRecognitionCoordinator.restoreAccumulatedDictationSegments(restoredSegments)
    }
}

private fun MainViewModel.finalizeCancelledDictionaryConfirmation(
    active: com.example.voice.PendingDictionaryConfirmation,
    reason: String,
    timedOutWithoutConfirmation: Boolean
) {
    dictionaryConfirmationJob?.cancel()
    dictionaryConfirmationJob = null
    _pendingDictionaryConfirmation.value = null
    com.example.voice.AudioStateMediator.setIsolatedModalActive("dictionary_confirmation", false)
    com.example.voice.AudioStateMediator.setNonAuditoryNavigationGateActive(false)

    // Restore prompt input text, TextRange cursor/selection, and dictation segment buffers cleanly
    restoreDictationBuffer(active)

    wakeWordManager.setStatusMessage(
        if (timedOutWithoutConfirmation) {
            "Timed out without confirmation: ${active.targetLabel}"
        } else {
            "Cancelled keyword navigation: ${active.targetLabel}"
        }
    )
    com.example.util.KeywordDictionaryLogManager.recordEvaluation(
        getApplication(),
        com.example.voice.KeywordDictionaryLogEntry(
            spokenTranscript = active.spokenTranscript,
            normalizedInput = com.example.voice.KeywordDictionaryEngine.normalizeText(active.spokenTranscript),
            wordCount = com.example.voice.KeywordDictionaryEngine.tokenize(
                com.example.voice.KeywordDictionaryEngine.normalizeText(active.spokenTranscript)
            ).size,
            outcome = com.example.voice.KeywordEvaluationOutcome.CANCELLED_BY_USER,
            matchedRuleId = active.ruleId,
            matchedKeyword = active.matchedKeyword,
            resolvedTargetSummary = active.targetLabel,
            utteranceShapePassed = true,
            confirmationCancelled = true,
            debugTrace = if (timedOutWithoutConfirmation) {
                "1.5s destructive gate timed out without confirmation ($reason); dictation snapshot restored=${active.wasDictatingBeforeGate}"
            } else {
                "Cancelled pending 1.5s gate ($reason) for ${active.targetLabel}; dictation snapshot restored=${active.wasDictatingBeforeGate}"
            }
        )
    )
}

fun MainViewModel.cancelPendingDictionaryConfirmation(
    reason: String = "user_tap_cancel",
    timedOutWithoutConfirmation: Boolean = false
) {
    if (nonAuditoryNavigationGate.gateState.value.isActive) {
        if (nonAuditoryNavigationGate.cancel(
                reason = reason,
                timedOutWithoutConfirmation = timedOutWithoutConfirmation
            )
        ) {
            return
        }
    }
    val active = _pendingDictionaryConfirmation.value ?: return
    finalizeCancelledDictionaryConfirmation(
        active = active,
        reason = reason,
        timedOutWithoutConfirmation = timedOutWithoutConfirmation
    )
}

internal fun MainViewModel.executeKeywordDictionaryActionImmediate(
    rule: com.example.voice.KeywordDictionaryRule,
    spokenTranscript: String,
    trailingPrompt: String?
) {
    val promptToSend = rule.starterPrompt?.takeIf { it.isNotBlank() }
        ?: trailingPrompt?.takeIf { it.isNotBlank() }

    if (rule.targetType == com.example.voice.KeywordTargetType.CHAT_ID) {
        val chatId = rule.targetChatId?.takeIf { it > 0L } ?: return
        val turnId = rule.targetTurnId?.takeIf { it > 0L }
        if (turnId != null) {
            viewModelScope.launch(Dispatchers.Main.immediate) {
                val validTarget = withContext(Dispatchers.IO) {
                    val chat = runCatching { repository.getChatByIdSync(chatId) }.getOrNull()
                        ?.takeIf { !it.isDeleted }
                    val msg = runCatching { messageRepository.getMessageByIdSync(turnId) }.getOrNull()
                        ?.takeIf { !it.isDeleted && it.chatId == chatId && it.hasPersistableContent }
                    val isPinned = turnId in AppSettingsManager.pinnedMessageIds.value
                    chat != null && msg != null && isPinned
                }
                if (!validTarget) {
                    voiceSettingsRepository.refreshOrphanedStatus(AppSettingsManager.pinnedMessageIds.value)
                    com.example.analytics.WakeAndCommandAnalyticsManager.recordKeywordUsage(
                        context = getApplication(),
                        keyword = rule.keyword,
                        actionSummary = "Bookmark Missing (${rule.targetSummary()})",
                        routeOrTarget = "chat/$chatId",
                        spokenTranscript = spokenTranscript,
                        success = false
                    )
                    wakeWordManager.setStatusMessage(
                        "Bookmark \"${rule.keyword}\" target turn was unpinned or deleted"
                    )
                    return@launch
                }
                com.example.analytics.WakeAndCommandAnalyticsManager.recordKeywordUsage(
                    context = getApplication(),
                    keyword = rule.keyword,
                    actionSummary = "Keyword -> ${rule.targetSummary()}",
                    routeOrTarget = "chat/$chatId",
                    spokenTranscript = spokenTranscript,
                    success = true
                )
                dispatchVoiceNavigationCommand(
                    route = "chat/$chatId",
                    rawTranscript = spokenTranscript
                )
                openChatAtMessage(chatId = chatId, messageId = turnId)
                if (!promptToSend.isNullOrBlank()) {
                    sendMessage(chatId = chatId, text = promptToSend, triggeredByWakeWord = true)
                }
            }
            return
        }
        com.example.analytics.WakeAndCommandAnalyticsManager.recordKeywordUsage(
            context = getApplication(),
            keyword = rule.keyword,
            actionSummary = "Keyword -> ${rule.targetSummary()}",
            routeOrTarget = "chat/$chatId",
            spokenTranscript = spokenTranscript,
            success = true
        )
        dispatchVoiceNavigationCommand(
            route = "chat/$chatId",
            rawTranscript = spokenTranscript
        )
        if (!promptToSend.isNullOrBlank()) {
            sendMessage(chatId = chatId, text = promptToSend, triggeredByWakeWord = true)
        }
        return
    }

    val routeTarget = when (rule.functionType) {
        com.example.voice.KeywordAppFunction.OPEN_CHAT ->
            (rule.targetChatId ?: _currentChatId.value ?: allChats.value.firstOrNull()?.id)?.let { "chat/$it" } ?: "chat"
        else -> rule.functionType.routeHint
    }
    com.example.analytics.WakeAndCommandAnalyticsManager.recordKeywordUsage(
        context = getApplication(),
        keyword = rule.keyword,
        actionSummary = "Keyword -> ${rule.functionType.displayLabel}",
        routeOrTarget = routeTarget,
        spokenTranscript = spokenTranscript,
        success = true
    )

    when (rule.functionType) {
        com.example.voice.KeywordAppFunction.OPEN_CHAT -> {
            val chatId = rule.targetChatId ?: _currentChatId.value ?: allChats.value.firstOrNull()?.id
            if (chatId != null && chatId > 0L) {
                dispatchVoiceNavigationCommand("chat/$chatId", spokenTranscript)
            }
        }
        com.example.voice.KeywordAppFunction.START_NEW_CHAT -> {
            val newSession = com.example.data.model.ChatSession(
                title = rule.targetChatTitle?.takeIf { it.isNotBlank() } ?: "Gemini Chat",
                wakeWord = rule.keyword,
                systemInstruction = "You are Gemini, an intelligent and helpful AI assistant.",
                themeColorHex = "#38BDF8",
                iconName = "Sparkles",
                isPersistent = _defaultPersistenceEnabled.value
            )
            saveChat(newSession) { createdId ->
                if (createdId > 0L) {
                    dispatchVoiceNavigationCommand("chat/$createdId", spokenTranscript)
                    if (!promptToSend.isNullOrBlank()) {
                        sendMessage(chatId = createdId, text = promptToSend, triggeredByWakeWord = true)
                    }
                }
            }
        }
        com.example.voice.KeywordAppFunction.SUMMARIZE_RECENT -> {
            val chatId = _currentChatId.value ?: allChats.value.firstOrNull()?.id
            if (chatId != null && chatId > 0L) {
                sendMessage(
                    chatId = chatId,
                    text = promptToSend ?: "Summarize the recent messages in this conversation cleanly.",
                    triggeredByWakeWord = true
                )
            }
        }
        com.example.voice.KeywordAppFunction.OPEN_SEARCH,
        com.example.voice.KeywordAppFunction.OPEN_HISTORY -> {
            dispatchVoiceNavigationCommand("history", spokenTranscript)
        }
        com.example.voice.KeywordAppFunction.TOGGLE_QUIET_MODE -> {
            val enabled = toggleQuietMode()
            wakeWordManager.setStatusMessage(if (enabled) "Quiet Mode enabled" else "Quiet Mode disabled")
        }
        com.example.voice.KeywordAppFunction.OPEN_SETTINGS -> {
            dispatchVoiceNavigationCommand("settings", spokenTranscript)
        }
        com.example.voice.KeywordAppFunction.OPEN_WAKE_SETTINGS -> {
            dispatchVoiceNavigationCommand("wake_word_settings", spokenTranscript)
        }
        com.example.voice.KeywordAppFunction.OPEN_VOICE_DIAGNOSTICS -> {
            dispatchVoiceNavigationCommand("settings/diagnostics", spokenTranscript)
        }
        com.example.voice.KeywordAppFunction.OPEN_TASKS -> {
            dispatchVoiceNavigationCommand("tasks", spokenTranscript)
        }
        com.example.voice.KeywordAppFunction.OPEN_WORKSPACE -> {
            dispatchVoiceNavigationCommand("workspace", spokenTranscript)
        }
        com.example.voice.KeywordAppFunction.CLEAR_CHAT_CONTEXT -> {
            val chatId = rule.targetChatId ?: _currentChatId.value
            if (chatId != null && chatId > 0L) {
                clearChatHistory(chatId)
                wakeWordManager.setStatusMessage("Cleared active chat context")
            }
        }
        com.example.voice.KeywordAppFunction.PAUSE_LISTENING -> {
            enterSleepMode(reason = "Paused via keyword \"${rule.keyword}\"")
        }
        com.example.voice.KeywordAppFunction.OPEN_ANALYTICS -> {
            dispatchVoiceNavigationCommand("analytics_dashboard", spokenTranscript)
        }
    }
}

fun MainViewModel.bindWakeWordTrainerCallbacks() {
    com.example.voice.WakeWordTrainerCoordinator.bindHostCallbacks(
        isBackgroundListeningActive = {
            isPassiveEngineActivelyListening.value ||
                wakeWordManager.isListening.value ||
                speechRecognitionCoordinator.isListening.value ||
                _isHandsFreeActive.value
        },
        pauseBackgroundListener = {
            pauseBackgroundAudioForCustomDictationCapture()
            com.example.voice.WakeWordVoiceService.pauseForUiDictation(getApplication())
        },
        resumeBackgroundListener = {
            com.example.voice.WakeWordVoiceService.resumeAfterUiDictation(
                context = getApplication(),
                restartLoop = _isHandsFreeActive.value && !_isSleepMode.value && !lowPowerModeEnabled.value
            )
            resumeBackgroundAudioAfterCustomDictationCapture()
        },
        onCalibrationCommitted = { payload ->
            applyCommittedWakeWordTrainerCalibration(payload)
        }
    )
}

fun MainViewModel.applyCommittedWakeWordTrainerCalibration(
    payload: com.example.voice.TrainerCommitPayload
) {
    applyWakeWordCalibrationRecommendation(payload.recommendation)
    val chatId = payload.chatId?.takeIf { it > 0L }
    val targetWakeWordId = payload.wakeWordId?.takeIf { it > 0L }
    val recSensitivity = payload.recommendation.recommendedSensitivity.coerceIn(0.50f, 0.98f)
    wakeWordManager.wakeWordSensitivity = recSensitivity
    _wakeWordSensitivity.value = recSensitivity
    viewModelScope.launch(Dispatchers.IO) {
        if (targetWakeWordId != null) {
            wakeWordRepository.updateWakeWordSensitivity(targetWakeWordId, recSensitivity)
            wakeWordManager.updateWakeWordItemSensitivity(targetWakeWordId, recSensitivity)
            syncWakeWordToCloudIfSignedIn(targetWakeWordId)
        } else if (chatId != null) {
            val matching = wakeWordRepository.getChatWakeWordsForChatSync(chatId)
                .firstOrNull {
                    com.example.voice.WakePhraseValidationEngine.normalizePhrase(it.phrase) ==
                        payload.normalizedPhrase
                }
            if (matching != null) {
                wakeWordRepository.updateWakeWordSensitivity(matching.id, recSensitivity)
                wakeWordManager.updateWakeWordItemSensitivity(matching.id, recSensitivity)
                syncWakeWordToCloudIfSignedIn(matching.id)
            }
        }
        if (chatId != null && payload.committedSamplePaths.isNotEmpty()) {
            val existingSamples = repository.getSamplesForChat(chatId)
            val committedSet = payload.committedSamplePaths.toSet()
            existingSamples.filter { it.samplePath !in committedSet }.forEach { oldSample ->
                repository.deleteSampleById(oldSample.id)
                wakeWordStorageManager.deleteFile(oldSample.samplePath)
            }
            payload.committedSamplePaths.forEach { path ->
                val f = java.io.File(path)
                val meta = wakeWordStorageManager.extractMetadata(f)
                val existingForPath = existingSamples.firstOrNull { it.samplePath == path }
                if (existingForPath != null) {
                    repository.deleteSampleById(existingForPath.id)
                }
                repository.insertWakeWordSample(
                    com.example.data.model.WakeWordSample(
                        chatId = chatId,
                        wakeWordId = targetWakeWordId,
                        sampleUuid = java.util.UUID.randomUUID().toString(),
                        wakePhrase = payload.phrase,
                        samplePath = path,
                        recordedAt = System.currentTimeMillis(),
                        durationMs = meta.durationMs,
                        sizeBytes = meta.sizeBytes,
                        mimeType = meta.mimeType
                    )
                )
            }
            loadWakeWordSamples(chatId)
            _wakeWordStorageBytes.value = wakeWordStorageManager.getTotalStorageBytes()
        }
        wakeWordManager.setStatusMessage(
            "Calibrated \"${payload.phrase}\" (${(recSensitivity * 100).toInt()}%, +${payload.recommendation.recommendedAmbientOffsetDb.toInt()} dB offset)"
        )
    }
}

