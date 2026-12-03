package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import com.example.cache.ChatMemoryBufferManager
import com.example.coupler.ChromeBridgeSocketManager
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.ui.theme.AppTheme
import com.example.util.ReplyNotificationHelper
import com.example.voice.WakeWordManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun MainViewModel.startProgressTracker() {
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

fun MainViewModel.generateAudioForMessage(messageId: Long) {
    if (messageId in _convertingAudioMessageIds.value) return
    viewModelScope.launch {
        val message = messageRepository.getMessageByIdSync(messageId) ?: return@launch
        val rawSpeechSource = message.sanitizedTextContent.ifBlank { message.content }.trim()
        if (rawSpeechSource.isBlank()) return@launch

        _convertingAudioMessageIds.value = _convertingAudioMessageIds.value + messageId
        try {
            val preferCloudEngine = _voiceEngineMode.value != com.example.voice.VoiceEngineMode.SYSTEM_TTS
            val converted = com.example.voice.NeuralVoiceAudioConverter.convertTextToWav(
                context = getApplication(),
                rawText = rawSpeechSource,
                requestedVoicePersona = com.example.util.AppSettingsManager.getSelectedOrionVoicePersona(getApplication()),
                preferCloud = preferCloudEngine
            )
            if (converted != null) {
                val updatedMessage = message.copy(audioTrackUri = converted.uriString)
                messageRepository.updateMessage(updatedMessage)
                bufferManager.updateMessage(updatedMessage)
                pushTurnToNexusBridge(updatedMessage, audioUri = converted.contentUri)

                if (_voiceEngineMode.value != com.example.voice.VoiceEngineMode.MUTED) {
                    val firstLineTitle = rawSpeechSource.lineSequence()
                        .firstOrNull { it.isNotBlank() }
                        ?.replace(Regex("[#*`_]"), "")
                        ?.trim()
                        ?.let { if (it.length > 45) it.take(45) + "…" else it }
                    val baseSpeaker = if (message.sender.equals("user", ignoreCase = true)) {
                        "You"
                    } else {
                        "Gemini Assistant"
                    }
                    playMessageAudio(
                        messageId = messageId,
                        audioUri = converted.uriString,
                        title = firstLineTitle,
                        artist = "$baseSpeaker · ${converted.formattedBadgeLabel}"
                    )
                }
            } else {
                _errorMessage.value = "Unable to convert message into neural voice WAV audio."
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (e: Exception) {
            android.util.Log.e("MainViewModel", "Neural voice audio conversion failed: ${e.message}", e)
            _errorMessage.value = "Audio conversion failed: ${e.localizedMessage ?: e.message}"
        } finally {
            _convertingAudioMessageIds.value = _convertingAudioMessageIds.value - messageId
        }
    }
}

fun MainViewModel.recordAudioTrackPlayed(messageId: Long, audioUri: String, title: String? = null, artist: String? = null) {
    val entry = com.example.ui.components.AudioHistoryItem(
        messageId = messageId,
        title = title?.takeIf { it.isNotBlank() } ?: "Audio Message",
        artist = artist?.takeIf { it.isNotBlank() } ?: "Gemini Assistant",
        audioUri = audioUri
    )
    _recentAudioTracks.value = (listOf(entry) + _recentAudioTracks.value.filter { it.audioUri != audioUri }).take(5)
}

fun MainViewModel.playMessageAudio(messageId: Long, audioUri: String, title: String? = null, artist: String? = null) {
    recordAudioTrackPlayed(messageId, audioUri, title, artist)
    if (_currentlyPlayingMessageId.value == messageId) {
        if (exoPlayer.isPlaying) {
            try {
                exoPlayer.pause()
            } finally {
                releaseExoPlaybackLease("exo_paused:$messageId")
            }
        } else {
            val leaseToken = com.example.voice.AudioStateMediator.acquireUserPlaybackSession("exo_resume:$messageId")
            activeExoPlaybackLeaseToken = leaseToken
            var started = false
            try {
                runCatching {
                    exoPlayer.setPreferredAudioDevice(
                        com.example.voice.AudioRouteMonitor.resolvePreferredOutputDevice(getApplication())
                    )
                }
                exoPlayer.play()
                started = true
            } catch (t: Throwable) {
                releaseExoPlaybackLease("exo_resume_failed:$messageId")
                throw t
            } finally {
                if (!started) {
                    releaseExoPlaybackLease("exo_resume_aborted:$messageId")
                }
            }
        }
        return
    }

    stopMessageAudio()
    val leaseToken = com.example.voice.AudioStateMediator.acquireUserPlaybackSession("exo_play:$messageId")
    activeExoPlaybackLeaseToken = leaseToken
    var started = false
    try {
        _currentlyPlayingMessageId.value = messageId
        val mediaItem = MediaItem.fromUri(Uri.parse(audioUri))
        exoPlayer.setMediaItem(mediaItem)
        exoPlayer.volume = if (_isAudioMuted.value) 0f else 1f
        exoPlayer.playbackParameters = PlaybackParameters(_playbackSpeed.value)
        runCatching {
            exoPlayer.setPreferredAudioDevice(
                com.example.voice.AudioRouteMonitor.resolvePreferredOutputDevice(getApplication())
            )
        }
        exoPlayer.prepare()
        exoPlayer.play()
        startProgressTracker()
        started = true
    } catch (t: Throwable) {
        android.util.Log.e("MainViewModel", "ExoPlayer failed to start message audio $messageId: ${t.message}", t)
        _currentlyPlayingMessageId.value = null
        _isAudioTrackPlaying.value = false
        releaseExoPlaybackLease("exo_start_error:$messageId")
    } finally {
        if (!started) {
            releaseExoPlaybackLease("exo_start_aborted:$messageId")
        }
    }
}

fun MainViewModel.setPlaybackSpeed(speed: Float) {
    val snappedSpeed = ((speed * 4).toInt() / 4.0f).coerceIn(0.5f, 2.0f)
    _playbackSpeed.value = snappedSpeed
    exoPlayer.playbackParameters = PlaybackParameters(snappedSpeed)
}

fun MainViewModel.stopMessageAudio() {
    try {
        exoPlayer.stop()
    } finally {
        _currentlyPlayingMessageId.value = null
        _isAudioTrackPlaying.value = false
        _playbackProgress.value = 0f
        _currentPositionMs.value = 0L
        _durationMs.value = 0L
        progressJob?.cancel()
        releaseExoPlaybackLease("exo_stop")
    }
}

fun MainViewModel.seekMessageAudio(position: Float) {
    if (exoPlayer.duration > 0) {
        val seekTarget = ((position.coerceIn(0f, 1f)) * exoPlayer.duration).toLong()
        exoPlayer.seekTo(seekTarget)
        _currentPositionMs.value = seekTarget
        _playbackProgress.value = position.coerceIn(0f, 1f)
    }
}

fun MainViewModel.toggleAudioMute() {
    val newMute = !_isAudioMuted.value
    _isAudioMuted.value = newMute
    exoPlayer.volume = if (newMute) 0f else 1f
}

fun MainViewModel.skipMessageAudio(deltaMs: Long) {
    if (exoPlayer.duration > 0) {
        val target = (exoPlayer.currentPosition + deltaMs).coerceIn(0L, exoPlayer.duration)
        exoPlayer.seekTo(target)
        _currentPositionMs.value = target
        _playbackProgress.value = (target.toFloat() / exoPlayer.duration.toFloat()).coerceIn(0f, 1f)
    }
}

fun MainViewModel.setAudioSleepTimer(minutes: Int?) {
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

fun MainViewModel.setEqualizerCustomization(palette: com.example.ui.components.EqualizerPalette, sensitivity: Float) {
    val clampedSensitivity = sensitivity.coerceIn(0.5f, 2.0f)
    _equalizerPalette.value = palette
    _equalizerSensitivity.value = clampedSensitivity
    appPrefs.edit()
        .putString("equalizer_palette", palette.name)
        .putFloat("equalizer_sensitivity", clampedSensitivity)
        .apply()
}

fun MainViewModel.toggleAudioPlayback() {
    if (_isAudioTrackPlaying.value) {
        try {
            exoPlayer.pause()
        } finally {
            releaseExoPlaybackLease("exo_toggle_pause")
        }
        val recent = _recentAudioTracks.value.firstOrNull()
        ReplyNotificationHelper.updatePlaybackNotification(
            getApplication(),
            isPlaying = false,
            trackTitle = recent?.title ?: "Gemini Audio Player",
            trackArtist = recent?.artist ?: "Gemini Assistant"
        )
    } else if (_currentlyPlayingMessageId.value != null) {
        val activeMsgId = _currentlyPlayingMessageId.value ?: 0L
        val leaseToken = com.example.voice.AudioStateMediator.acquireUserPlaybackSession("exo_toggle_resume:$activeMsgId")
        activeExoPlaybackLeaseToken = leaseToken
        var started = false
        try {
            exoPlayer.play()
            started = true
        } catch (t: Throwable) {
            releaseExoPlaybackLease("exo_toggle_resume_failed")
            throw t
        } finally {
            if (!started) {
                releaseExoPlaybackLease("exo_toggle_resume_aborted")
            }
        }
        val recent = _recentAudioTracks.value.firstOrNull()
        ReplyNotificationHelper.updatePlaybackNotification(
            getApplication(),
            isPlaying = true,
            trackTitle = recent?.title ?: "Gemini Audio Player",
            trackArtist = recent?.artist ?: "Gemini Assistant"
        )
    } else if (_recentAudioTracks.value.isNotEmpty()) {
        val mostRecent = _recentAudioTracks.value.first()
        playMessageAudio(mostRecent.messageId, mostRecent.audioUri, mostRecent.title, mostRecent.artist)
        ReplyNotificationHelper.updatePlaybackNotification(
            getApplication(),
            isPlaying = true,
            trackTitle = mostRecent.title,
            trackArtist = mostRecent.artist
        )
    }
}

fun MainViewModel.setGeminiModelTier(tier: com.example.util.GeminiModelTier) {
    _geminiModelTier.value = tier
    val resolvedModel = geminiRepository.setModelTier(tier, getApplication())
    _activeGeminiModelName.value = resolvedModel
}

fun MainViewModel.setGeminiModelTierByLabel(labelOrName: String) {
    val tier = com.example.util.GeminiModelTier.fromNameOrLabel(labelOrName)
    setGeminiModelTier(tier)
}

fun MainViewModel.setGeminiProcessingMode(mode: com.example.util.GeminiProcessingMode) {
    _geminiProcessingMode.value = mode
    geminiRepository.setProcessingMode(mode, getApplication())
    clearSmartRepliesForActiveTurn()
}

fun MainViewModel.toggleGeminiProcessingMode(): com.example.util.GeminiProcessingMode {
    val next = if (_geminiProcessingMode.value == com.example.util.GeminiProcessingMode.ONLINE) {
        com.example.util.GeminiProcessingMode.OFFLINE
    } else {
        com.example.util.GeminiProcessingMode.ONLINE
    }
    setGeminiProcessingMode(next)
    return next
}

fun MainViewModel.setUseGoogleSearch(enabled: Boolean) {
    com.example.util.AppSettingsManager.setUseGoogleSearch(getApplication(), enabled)
}

fun MainViewModel.setUseGoogleMaps(enabled: Boolean) {
    com.example.util.AppSettingsManager.setUseGoogleMaps(getApplication(), enabled)
}

fun MainViewModel.selectVoice(voice: String) {
    val cleanVoice = voice.trim().ifBlank { "Fenrir" }
    _selectedVoice.value = cleanVoice
    appPrefs.edit().putString("selected_voice", cleanVoice).apply()
    com.example.util.AppSettingsManager.setSelectedOrionVoicePersona(getApplication(), cleanVoice)
    com.example.util.LocalSettingsAndVoiceStore.updateAndPersist(getApplication()) { state ->
        state.copy(selectedNeuralVoiceProfile = cleanVoice)
    }
}

fun MainViewModel.testVoice(voice: String) {
    // StreamingVoicePlayer strictly plays Gemini model responses only; do not synthesize local status/test audio.
    streamingVoicePlayer.stop()
}

/**
 * Immediately clears [_pendingWakeQuery] and any unsolicited wake conversation summary
 * when entering ChatScreen so it cannot auto-submit or generate unsolicited summary overlays.
 */
fun MainViewModel.onEnterChatScreen(chatId: Long? = _currentChatId.value) {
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

fun MainViewModel.setPendingNewChatCategory(category: String?, tags: Set<String> = emptySet()) {
    val cleaned = category?.trim()?.takeIf { it.isNotBlank() }
    _pendingNewChatCategory.value = cleaned
    _pendingNewChatTags.value = tags
    if (!cleaned.isNullOrBlank()) {
        com.example.util.AppSettingsManager.addCustomCategory(getApplication(), cleaned)
    }
}

fun MainViewModel.resolveChatForScreen(chatId: Long): ChatSession? {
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
    return wakeWordManager.getActiveChats().firstOrNull { it.id == chatId }?.also {
        cachedActiveChatSession = it
    }
}

fun MainViewModel.openChat(chatId: Long) {
    if (chatId > 0L) {
        selectChat(chatId)
        navigateToScreen(com.example.Screen.ChatDetail(chatId))
    }
}

/**
 * Gemini chat session.
 */
fun MainViewModel.onContactPickedFromSystem(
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
fun MainViewModel.initiateOrOpenContactChat(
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
        savedStateHandle[MainViewModel.KEY_SAVED_ACTIVE_CHAT_ID] = matchedExistingChat.id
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
            savedStateHandle[MainViewModel.KEY_SAVED_ACTIVE_CHAT_ID] = createdChatId
            _currentScreen.value = com.example.Screen.ChatDetail(createdChatId)
            onChatReady(createdChatId)
        }
    }
}

fun MainViewModel.openContactProfileChat(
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

fun MainViewModel.togglePinContactChat(profile: com.example.util.ContactChatProfile): Boolean {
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

fun MainViewModel.removeContactChatProfile(profile: com.example.util.ContactChatProfile) {
    com.example.util.ContactChatManager.removeContactProfile(getApplication(), profile.id)
}

fun MainViewModel.selectChat(chatId: Long?) {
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
        savedStateHandle[MainViewModel.SAVED_STATE_KEY_ACTIVE_CHAT_ID] = chatId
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
        savedStateHandle[MainViewModel.SAVED_STATE_KEY_ACTIVE_CHAT_ID] = null
        appPrefs.edit().remove(MainViewModel.KEY_PERSISTED_ACTIVE_CHAT_ID).apply()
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

fun MainViewModel.toggleAutoSpeak() {
    val next = !_isAutoSpeakEnabled.value
    _isAutoSpeakEnabled.value = next
    appPrefs.edit()
        .putBoolean("auto_speak_enabled", next)
        .putBoolean("assistant_voice_enabled", next)
        .apply()
    com.example.util.AppSettingsManager.setAssistantVoiceEnabled(getApplication(), next)
    com.example.util.LocalSettingsAndVoiceStore.updateAndPersist(getApplication()) { state ->
        state.copy(isTtsEnabled = next)
    }
    if (!next) {
        streamingVoicePlayer.stop()
        if (isTextToSpeechManagerInitialized) {
            textToSpeechManager.stop()
        }
    }
}

/**
 * Resolves an existing chat ID or creates a default Gemini chat session if none exists,
 * ensuring hands-free voice turns always route into a valid active chat session.
 */
internal suspend fun MainViewModel.resolveOrEnsureTargetChatId(preferredChatId: Long? = null): Long {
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

fun MainViewModel.sendMessage(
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

fun MainViewModel.sendMessage(
    chatId: Long,
    text: String,
    audioBytes: ByteArray? = null,
    triggeredByWakeWord: Boolean = false
) {
    clearSmartRepliesForActiveTurn()
    // Capture buffered draft/heard text first, then suspend background hands-free BEFORE
    // stopping SpeechRecognizer so Samsung chimes or spoken "send" never self-dictate.
    val preTeardownDraft = _currentDraftText.value.trim()
    val preTeardownHeard = wakeWordManager.lastHeardText.value.trim()
    speechRecognitionCoordinator.setProcessingState(true, lockForActiveTurn = true)
    com.example.voice.AudioStateMediator.updateVoiceSessionState(com.example.voice.VoiceSessionState.PROCESSING_TTS)
    stopSpeechRecognizerInternal()
    val activeWakeWords = (
        allChats.value.mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
            wakeWordManager.getActiveChats().mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
            allWakeWords.value.filter { it.isEnabled }.map { it.phrase }
        ).distinct()
    val effectiveRawText = text.trim()
        .ifBlank { _currentDraftText.value.trim() }
        .ifBlank { preTeardownDraft }
        .ifBlank { wakeWordManager.lastHeardText.value.trim() }
        .ifBlank { preTeardownHeard }
    val stagedText = _stagedPastedText.value
    _stagedPastedText.value = null
    val rawWithStaged = if (!stagedText.isNullOrBlank()) {
        if (effectiveRawText.isNotBlank()) "$effectiveRawText\n\n$stagedText" else stagedText
    } else {
        effectiveRawText
    }
    val (detectedWakePrefix, strippedWakeText) =
        com.example.voice.SpeechRecognitionCoordinator.extractWakeTriggeredTranscript(
            rawTranscript = rawWithStaged,
            customWakeWords = activeWakeWords
        )
    val effectiveTriggeredByWakeWord = triggeredByWakeWord || detectedWakePrefix
    val trimmed = if (effectiveTriggeredByWakeWord || text.isBlank()) {
        strippedWakeText
    } else {
        rawWithStaged
    }
    val pendingStageJob = activeStageFileJob?.takeIf { it.isActive }
    val currentAttachedUri = _attachedImageUri.value ?: _attachedMediaUris.value.firstOrNull()
    val currentStagedMediaUri = _stagedMediaUri.value
    val currentStagedMediaType = _stagedMediaType.value
    val initialAttachment = _stagedAttachment.value ?: if (currentStagedMediaUri != null || currentAttachedUri != null) {
        try {
            val targetUri = currentStagedMediaUri ?: currentAttachedUri!!
            val cr = getApplication<Application>().contentResolver
            val inferredLeaf = targetUri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.contains('.') }
            val mime = ChatMemoryBufferManager.resolveAttachmentMimeType(
                rawMimeType = currentStagedMediaType ?: cr.getType(targetUri),
                fileName = inferredLeaf,
                uriString = targetUri.toString()
            )
            val fallbackName = inferredLeaf ?: when {
                mime.startsWith("video/") -> "attached_video.mp4"
                mime.startsWith("image/") -> "attached_image.jpg"
                else -> "staged_media"
            }
            // Defer binary read/sampling for video or empty bytes to Dispatchers.IO below
            val inlineBytes = if (mime.startsWith("video/")) {
                byteArrayOf()
            } else {
                cr.openInputStream(targetUri)?.use { it.readBytes() } ?: byteArrayOf()
            }
            AttachmentPayload(
                uri = targetUri,
                fileName = fallbackName,
                mimeType = mime,
                bytes = inlineBytes,
                sizeBytes = inlineBytes.size.toLong()
            )
        } catch (_: Exception) {
            null
        }
    } else null
    val validAudioBytes = audioBytes?.takeIf {
        WakeWordManager.shouldTransmitAudioPacket(it.size, it)
    }
    val hasAudio = validAudioBytes != null
    if (trimmed.isBlank() && initialAttachment == null && currentAttachedUri == null && pendingStageJob == null && !hasAudio) {
        _pendingWakeQuery.value = null
        _currentDraftText.value = ""
        _isWakeHandoffInProgress.value = false
        clearStaleProcessingIfIdle("send_message_blank_abort")
        return
    }
    // Inject default multimodal prompt when user sends a camera capture / image / video with empty composer text
    val initialAttachmentFallbackPrompt = when {
        trimmed.isNotBlank() -> trimmed
        initialAttachment == null && currentAttachedUri == null -> ""
        (initialAttachment?.mimeType ?: currentStagedMediaType.orEmpty()).startsWith("video/", ignoreCase = true) ->
            "Analyze and summarize this video."
        (initialAttachment?.mimeType ?: currentStagedMediaType.orEmpty()).startsWith("image/", ignoreCase = true) ||
            currentAttachedUri != null ->
            "Analyze and describe this image."
        ChatMemoryBufferManager.isPdfAttachment(
            fileName = initialAttachment?.fileName,
            mimeType = initialAttachment?.mimeType,
            uriString = initialAttachment?.uri?.toString()
        ) -> ""
        ChatMemoryBufferManager.isTextDocumentAttachment(
            fileName = initialAttachment?.fileName,
            mimeType = initialAttachment?.mimeType,
            uriString = initialAttachment?.uri?.toString()
        ) -> ""
        else -> "Analyze and describe this attachment."
    }
    // Discard any voice-triggered payload shorter than 2 characters when no attachment or audio is present
    if (effectiveTriggeredByWakeWord && trimmed.length < 2 && initialAttachment == null && currentAttachedUri == null && pendingStageJob == null && !hasAudio) {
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
    if (pendingStageJob == null &&
        initialAttachment == null &&
        _stagedAttachment.value == null &&
        _attachmentStagingError.value != null &&
        lastStageFileFailedUnacknowledged
    ) {
        lastStageFileFailedUnacknowledged = false
        if (trimmed.isNotBlank() && _pendingComposerPrefillText.value.isNullOrBlank()) {
            _pendingComposerPrefillText.value = trimmed
        }
        _pendingWakeQuery.value = null
        _currentDraftText.value = ""
        _isWakeHandoffInProgress.value = false
        clearStaleProcessingIfIdle("send_message_aborted_after_stage_error")
        return
    }
    val effectiveOptimisticText = trimmed.ifBlank { initialAttachmentFallbackPrompt }
    if (trimmed.isNotBlank()) {
        _lastDispatchedVoicePrompt.value = trimmed
        if (effectiveTriggeredByWakeWord) {
            lastSentWakeMessagePrompt = trimmed
            lastSentWakeMessageChatId = immediateChatId
            lastSentWakeMessageAtMs = checkNowMs
            _pendingWakeQuery.value = null
            com.example.analytics.WakeAndCommandAnalyticsManager.recordCommandExecution(
                context = getApplication(),
                commandText = trimmed,
                actionSummary = if (immediateChatId > 0L) "Voice Prompt -> Chat #$immediateChatId" else "Voice Prompt",
                routeOrTarget = if (immediateChatId > 0L) "chat/$immediateChatId" else "chat",
                matchedWakePhrase = activeWakeWords.firstOrNull().orEmpty(),
                success = true
            )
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

    if (pendingStageJob == null) {
        clearStagedAttachment()
        clearStagedMedia()
        _attachedImageUri.value = null
    }

    // Immediately append optimistic user message into pending-turn overlay + memory buffer
    var optimisticPendingClientKey = 0L
    if (pendingStageJob == null &&
        immediateChatId > 0L &&
        (effectiveOptimisticText.isNotEmpty() || initialAttachment != null) &&
        !ChatMessage.isLegacyAudioPlaceholder(effectiveOptimisticText)
    ) {
        val optimisticMsg = ChatMessage(
            chatId = immediateChatId,
            sender = "user",
            content = effectiveOptimisticText,
            timestamp = outgoingTimestamp,
            triggeredByWakeWord = effectiveTriggeredByWakeWord,
            attachmentUri = initialAttachment?.uri?.toString(),
            attachmentName = initialAttachment?.fileName,
            attachmentMimeType = initialAttachment?.mimeType,
            attachmentSizeBytes = initialAttachment?.sizeBytes
        ).sanitizeForPersistence()
        if (optimisticMsg.hasPersistableContent) {
            bufferManager.appendMessage(optimisticMsg)
            optimisticPendingClientKey = stageOptimisticPendingTurn(
                chatId = immediateChatId,
                message = optimisticMsg
            )
        }
    }

    activeGenerationJob?.cancel()
    activeTurnWatchdogJob?.cancel()
    _isTurnWatchdogPromptVisible.value = false
    _errorMessage.value = null
    _isGenerating.value = true
    _streamingText.value = ""
    val watchdogThresholdMs = turnWatchdogThresholdMs.coerceAtLeast(1_000L)
    fun armOrResetTurnBannerWatchdog() {
        activeTurnWatchdogJob?.cancel()
        _isTurnWatchdogPromptVisible.value = false
        activeTurnWatchdogJob = viewModelScope.launch {
            kotlinx.coroutines.delay(watchdogThresholdMs)
            if (_isGenerating.value) {
                _isTurnWatchdogPromptVisible.value = true
            }
        }
    }
    fun resetTurnWatchdogsForMilestone(milestone: String) {
        speechRecognitionCoordinator.resetProcessingWatchdog(milestone)
        armOrResetTurnBannerWatchdog()
    }
    armOrResetTurnBannerWatchdog()
    val launchedJob = viewModelScope.launch(Dispatchers.Main.immediate) {
        var resolvedChatId = chatId.takeIf { it > 0L } ?: _currentChatId.value ?: 0L
        val fullResponse = StringBuilder()
        var hadStreamTimeoutOrWatchdogError = false
        var hadNetworkOrGenerationFailure = false
        try {
            _errorMessage.value = null
            _isGenerating.value = true
            _streamingText.value = ""

            if (pendingStageJob != null && pendingStageJob.isActive) {
                pendingStageJob.join()
            }
            val attachment = if (pendingStageJob != null) {
                val joinedAttachment = _stagedAttachment.value ?: initialAttachment
                val stagingErr = _attachmentStagingError.value
                if (joinedAttachment == null && stagingErr != null) {
                    if (optimisticPendingClientKey != 0L) {
                        removePendingTurn(resolvedChatId, optimisticPendingClientKey)
                        optimisticPendingClientKey = 0L
                    }
                    if (trimmed.isNotBlank() && _pendingComposerPrefillText.value.isNullOrBlank()) {
                        _pendingComposerPrefillText.value = trimmed
                    }
                    _isGenerating.value = false
                    _streamingText.value = null
                    return@launch
                }
                clearStagedAttachment()
                clearStagedMedia()
                _attachedImageUri.value = null
                joinedAttachment
            } else {
                initialAttachment
            }
            val attachmentFallbackPrompt = when {
                trimmed.isNotBlank() -> trimmed
                attachment == null -> initialAttachmentFallbackPrompt
                attachment.mimeType.startsWith("video/", ignoreCase = true) ->
                    "Analyze and summarize this video."
                attachment.mimeType.startsWith("image/", ignoreCase = true) ->
                    "Analyze and describe this image."
                ChatMemoryBufferManager.isPdfAttachment(
                    fileName = attachment.fileName,
                    mimeType = attachment.mimeType,
                    uriString = attachment.uri.toString()
                ) -> ""
                ChatMemoryBufferManager.isTextDocumentAttachment(
                    fileName = attachment.fileName,
                    mimeType = attachment.mimeType,
                    uriString = attachment.uri.toString()
                ) -> ""
                else -> "Analyze and describe this attachment."
            }

            resolvedChatId = resolveOrEnsureTargetChatId(chatId)
            if (_currentChatId.value == null || _currentChatId.value != resolvedChatId) {
                _currentChatId.value = resolvedChatId
                bufferManager.preloadAndAttachChat(resolvedChatId)
            }
            val now = WakeWordManager.resolvePresentationTimestamp(outgoingTimestamp)

            val resolvedUserText = when {
                trimmed.isNotEmpty() && !ChatMessage.isLegacyAudioPlaceholder(trimmed) -> trimmed
                attachmentFallbackPrompt.isNotBlank() && attachment != null -> attachmentFallbackPrompt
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
                if (optimisticPendingClientKey != 0L) {
                    removePendingTurn(resolvedChatId, optimisticPendingClientKey)
                    optimisticPendingClientKey = 0L
                }
                handleBlockedEmptySttVoiceTurn("send_message_empty_stt")
                return@launch
            }

            var effectiveAdditionalParts = attachment?.additionalParts.orEmpty()
            var resolvedAttachmentMimeOverride: String? = null
            var resolvedSummaryNote: String? = attachment?.summaryNote
            val effectiveAttachmentBytes: ByteArray? = if (attachment != null && !isAudioOnlyStagedAttachment) {
                val isVideoAttachment = attachment.mimeType.startsWith("video/", ignoreCase = true) ||
                    com.example.media.MediaAttachmentManager.isVideoUri(getApplication(), attachment.uri)
                val stagedBytes = attachment.bytes
                if (isVideoAttachment && (stagedBytes.isEmpty() || effectiveAdditionalParts.isEmpty())) {
                    val sampled = com.example.media.VideoMultimodalSampler.sampleVideoForGemini(
                        context = getApplication(),
                        videoUri = attachment.uri
                    )
                    if (sampled.primaryBytes.isNotEmpty()) {
                        resolvedAttachmentMimeOverride = sampled.primaryMimeType
                        effectiveAdditionalParts = sampled.additionalParts
                        resolvedSummaryNote = sampled.summaryNote
                        sampled.primaryBytes
                    } else {
                        stagedBytes.takeIf { it.isNotEmpty() }
                    }
                } else if (stagedBytes.isNotEmpty()) {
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
                if (optimisticPendingClientKey != 0L) {
                    removePendingTurn(resolvedChatId, optimisticPendingClientKey)
                    optimisticPendingClientKey = 0L
                }
                _errorMessage.value = "PDF (${attachment?.fileName ?: "document.pdf"}) exceeds Gemini's 20 MB multimodal attachment limit."
                return@launch
            }

            val effectiveAttachmentMimeType = when {
                isPdfAttachment -> "application/pdf"
                resolvedAttachmentMimeOverride != null -> resolvedAttachmentMimeOverride
                attachment != null -> ChatMemoryBufferManager.resolveAttachmentMimeType(
                    rawMimeType = attachment.mimeType,
                    fileName = attachment.fileName,
                    uriString = attachment.uri.toString()
                )
                else -> null
            }
            val effectiveAttachmentSizeBytes = attachment?.sizeBytes?.takeIf { it > 0L }
                ?: effectiveAttachmentBytes?.size?.toLong()

            resetTurnWatchdogsForMilestone("context_attachment_prepared")

            val basePromptText = if (!resolvedSummaryNote.isNullOrBlank() &&
                effectiveAttachmentMimeType?.startsWith("video/", ignoreCase = true) == true
            ) {
                "${resolvedUserText.ifBlank { "Analyze and summarize this video." }}\n$resolvedSummaryNote"
            } else {
                resolvedUserText
            }

            val persistedUserContent = if (isPdfAttachment) {
                val pdfBadge = ChatMemoryBufferManager.formatAttachedPdfBadge(
                    fileName = attachment?.fileName,
                    sizeBytes = effectiveAttachmentSizeBytes
                )
                when {
                    basePromptText.isBlank() -> pdfBadge
                    basePromptText.trimStart().startsWith("[Attached PDF:", ignoreCase = true) -> basePromptText
                    else -> "$pdfBadge\n$basePromptText"
                }
            } else {
                basePromptText
            }

            if (basePromptText.isNotBlank()) {
                _lastDispatchedVoicePrompt.value = basePromptText
            }

            val userMsg = ChatMessage(
                chatId = resolvedChatId,
                sender = "user",
                content = persistedUserContent,
                timestamp = now,
                triggeredByWakeWord = effectiveTriggeredByWakeWord,
                attachmentUri = attachment?.uri?.toString(),
                attachmentName = attachment?.fileName,
                attachmentMimeType = effectiveAttachmentMimeType,
                attachmentSizeBytes = effectiveAttachmentSizeBytes
            ).sanitizeForPersistence()

            if (!userMsg.hasPersistableContent) {
                if (optimisticPendingClientKey != 0L) {
                    removePendingTurn(resolvedChatId, optimisticPendingClientKey)
                    optimisticPendingClientKey = 0L
                }
                // Never insert empty or legacy audio-placeholder-only messages into Room or memory buffer
                if (hasAudio || effectiveTriggeredByWakeWord) {
                    handleBlockedEmptySttVoiceTurn("send_message_non_persistable_stt")
                }
                return@launch
            }

            // Immediately append optimistic userMsg into ChatMemoryBufferManager before Room insertion
            bufferManager.appendMessage(userMsg)
            if (optimisticPendingClientKey == 0L) {
                optimisticPendingClientKey = stageOptimisticPendingTurn(
                    chatId = resolvedChatId,
                    message = userMsg
                )
            }

            // 1. Insert user message into Room safely via MessageDao (@Insert(onConflict = IGNORE))
            //    which also atomically increments ChatSession.totalVoiceCommands when triggeredByWakeWord = true.
            val userMsgId = messageRepository.insertMessage(userMsg)
            if (userMsgId <= 0) {
                if (optimisticPendingClientKey != 0L) {
                    removePendingTurn(resolvedChatId, optimisticPendingClientKey)
                    optimisticPendingClientKey = 0L
                }
                // Duplicate [chatId, timestamp, sender] turn ignored or parent chat missing; abort duplicate AI generation
                return@launch
            }
            val savedUserMsg = userMsg.copy(id = userMsgId)
            confirmPendingTurn(
                chatId = resolvedChatId,
                previousClientKey = optimisticPendingClientKey,
                persistedMessage = savedUserMsg
            )
            optimisticPendingClientKey = 0L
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
            val outboundAudioBytes = if (requestAudio && savedUserMsg.sanitizedTextContent.isNotBlank()) {
                validAudioBytes
            } else {
                null
            }
            val activeOutboundHistory = bufferManager.getOutboundContextWindow(
                chatId = resolvedChatId,
                fallbackMessages = fullDbHistory,
                excludeMessageId = userMsgId
            )
            com.example.util.LocalPinnedTurnsStore.ensureLoadedSynchronously(getApplication())
            val persistentPinnedContext = com.example.util.LocalPinnedTurnsStore
                .buildPersistentPinnedContextBlock(getApplication(), resolvedChatId)
            val initialSanitizedRequest = ChatMemoryBufferManager.prepareSanitizedGeminiRequest(
                history = activeOutboundHistory,
                rawUserPrompt = savedUserMsg.sanitizedTextContent,
                attachmentFileName = attachment?.fileName,
                attachmentMimeType = effectiveAttachmentMimeType,
                attachmentBytes = effectiveAttachmentBytes,
                attachmentUriString = attachment?.uri?.toString(),
                hasAudioInput = outboundAudioBytes != null,
                isAttachmentPreExtractedUtf8 = attachment?.isPreExtractedUtf8Text == true,
                pinnedContextBlock = persistentPinnedContext
            )
            resetTurnWatchdogsForMilestone("chat_buffer_context_assembled")

            com.example.voice.NeuralVoiceAudioConverter.clearStagedToolAudio()
            runCatching { streamingVoicePlayer.stop() }
            runCatching { textToSpeechManager.stop() }
            hadNetworkOrGenerationFailure = false
            var chunksReceived = 0

            suspend fun executeSingleStreamPass(requestSpec: com.example.cache.SanitizedGeminiRequest) {
                chunksReceived = 0
                com.example.util.LatencyTelemetryTracker.onGeminiStreamStarted(
                    modelName = _activeGeminiModelName.value
                )
                kotlinx.coroutines.withTimeout(com.example.voice.SpeechRecognitionCoordinator.STREAMING_TOTAL_TIMEOUT_MS) {
                    kotlinx.coroutines.coroutineScope {
                        val streamScope = this
                        var activityWatchdogJob: kotlinx.coroutines.Job? = null

                        fun armOrResetStreamActivityWatchdog() {
                            activityWatchdogJob?.cancel()
                            val timeoutMs = if (chunksReceived == 0) {
                                com.example.voice.SpeechRecognitionCoordinator.PROCESSING_WATCHDOG_TIMEOUT_MS
                            } else {
                                com.example.voice.SpeechRecognitionCoordinator.STREAMING_INACTIVITY_TIMEOUT_MS
                            }
                            activityWatchdogJob = streamScope.launch {
                                kotlinx.coroutines.delay(timeoutMs)
                                hadStreamTimeoutOrWatchdogError = true
                                val timeoutMsg = if (chunksReceived == 0) {
                                    "Timed out after ${timeoutMs / 1000L} seconds waiting for the first response token from Gemini."
                                } else {
                                    "Streaming timed out after ${timeoutMs / 1000L} seconds of inactivity between chunks."
                                }
                                streamScope.coroutineContext[kotlinx.coroutines.Job]?.cancel(
                                    kotlinx.coroutines.CancellationException(timeoutMsg)
                                )
                            }
                        }

                        armOrResetStreamActivityWatchdog()

                        fun onChunkArrived() {
                            chunksReceived += 1
                            com.example.util.LatencyTelemetryTracker.onGeminiStreamChunkReceived()
                            resetTurnWatchdogsForMilestone("streaming_chunk")
                            armOrResetStreamActivityWatchdog()
                        }

                        try {
                            val chunkHandler: (ByteArray) -> Unit = { pcm ->
                                onChunkArrived()
                                if (_voiceEngineMode.value == com.example.voice.VoiceEngineMode.GEMINI_ORION && _isAutoSpeakEnabled.value) {
                                    streamingVoicePlayer.feedPcmChunk(pcm, System.currentTimeMillis())
                                }
                            }
                            val responseFlow = if (effectiveAdditionalParts.isNotEmpty()) {
                                geminiService.streamChatResponseWithAdditionalParts(
                                    context = getApplication(),
                                    systemInstruction = systemPrompt,
                                    history = requestSpec.history,
                                    userPrompt = requestSpec.userPrompt,
                                    userAudioBytes = outboundAudioBytes,
                                    attachmentBytes = requestSpec.attachmentBytes,
                                    attachmentMimeType = requestSpec.attachmentMimeType,
                                    requestAudio = requestAudio,
                                    onAudioChunk = chunkHandler,
                                    additionalAttachmentParts = effectiveAdditionalParts
                                )
                            } else {
                                geminiService.streamChatResponse(
                                    context = getApplication(),
                                    systemInstruction = systemPrompt,
                                    history = requestSpec.history,
                                    userPrompt = requestSpec.userPrompt,
                                    userAudioBytes = outboundAudioBytes,
                                    attachmentBytes = requestSpec.attachmentBytes,
                                    attachmentMimeType = requestSpec.attachmentMimeType,
                                    requestAudio = requestAudio,
                                    onAudioChunk = chunkHandler
                                )
                            }
                            responseFlow.collect { chunk ->
                                if (chunk.isNotEmpty()) {
                                    onChunkArrived()
                                }
                                fullResponse.append(chunk)
                                _streamingText.value = fullResponse.toString()
                            }
                        } finally {
                            activityWatchdogJob?.cancel()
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
                    )
                    val retryRequest = ChatMemoryBufferManager.prepareSanitizedGeminiRequest(
                        history = trimmedHistory,
                        rawUserPrompt = savedUserMsg.sanitizedTextContent,
                        attachmentFileName = attachment?.fileName,
                        attachmentMimeType = effectiveAttachmentMimeType,
                        attachmentBytes = effectiveAttachmentBytes,
                        attachmentUriString = attachment?.uri?.toString(),
                        hasAudioInput = outboundAudioBytes != null,
                        isAttachmentPreExtractedUtf8 = attachment?.isPreExtractedUtf8Text == true,
                        pinnedContextBlock = persistentPinnedContext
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
                    val stagedToolAudio = com.example.voice.NeuralVoiceAudioConverter.consumeLatestStagedToolAudio()
                    val aiMsg = ChatMessage(
                        chatId = resolvedChatId,
                        sender = "gemini",
                        content = finalAnswer,
                        timestamp = WakeWordManager.resolvePresentationTimestamp(System.currentTimeMillis()),
                        audioTrackUri = stagedToolAudio?.result?.uriString
                    )
                    val aiMsgId = repository.insertMessage(aiMsg)
                    var persistedAiMsg: ChatMessage? = null
                    if (aiMsgId > 0) {
                        val savedAiMsg = aiMsg.copy(id = aiMsgId)
                        persistedAiMsg = savedAiMsg
                        // Atomic handoff: stage confirmed AI turn in _pendingTurnsByChat BEFORE clearing
                        // _streamingText so stale Room emissions can never flash back to the user prompt.
                        stageConfirmedPendingTurn(
                            chatId = resolvedChatId,
                            persistedMessage = savedAiMsg
                        )
                        bufferManager.appendMessage(savedAiMsg)
                        _streamingText.value = null
                        _isTurnWatchdogPromptVisible.value = false
                        activeTurnWatchdogJob?.cancel()
                        com.example.util.AppSettingsManager.applyCategoryToMessage(
                            context = getApplication(),
                            messageId = aiMsgId,
                            chatId = resolvedChatId
                        )
                        localSyncServer.publishOutgoingTurnToSse(savedAiMsg)
                        pushTurnToNexusBridge(savedAiMsg, audioUri = stagedToolAudio?.result?.contentUri)
                        val updatedConversation = fullDbHistory + savedUserMsg + savedAiMsg
                        stageChatAndUrlPassively(chat = chat, messages = updatedConversation)
                        syncMessageToCloudIfSignedIn(savedAiMsg)
                        maybeGenerateAutoSummaryForChat(resolvedChatId, updatedConversation)
                        com.example.profile.AcousticTuningManager.onTurnCompleted(
                            context = getApplication(),
                            isVoiceTurn = triggeredByWakeWord
                        )
                    } else {
                        _streamingText.value = null
                    }
                    val resolvedAiMessageId = aiMsgId.takeIf { it > 0L }
                    if (stagedToolAudio != null &&
                        _voiceEngineMode.value != com.example.voice.VoiceEngineMode.MUTED &&
                        resolvedAiMessageId != null
                    ) {
                        playMessageAudio(
                            messageId = resolvedAiMessageId,
                            audioUri = stagedToolAudio.result.uriString,
                            title = stagedToolAudio.synthesizedText.take(45),
                            artist = "Gemini Assistant · ${stagedToolAudio.result.formattedBadgeLabel}"
                        )
                    } else if (_isAutoSpeakEnabled.value &&
                        _voiceEngineMode.value != com.example.voice.VoiceEngineMode.MUTED
                    ) {
                        if (isStreamingVoicePlayerInitialized && streamingVoicePlayer.isPlaying.value) {
                            streamingVoicePlayer.triggerOrionSentimentHaptic(
                                context = getApplication(),
                                text = finalAnswer,
                                messageId = resolvedAiMessageId
                            )
                        } else if (_voiceEngineMode.value == com.example.voice.VoiceEngineMode.GEMINI_ORION) {
                            val liveConverted = if (_geminiProcessingMode.value != com.example.util.GeminiProcessingMode.OFFLINE) {
                                runCatching {
                                    com.example.voice.NeuralVoiceAudioConverter.convertTextToWav(
                                        context = getApplication(),
                                        rawText = finalAnswer,
                                        requestedVoicePersona = com.example.util.AppSettingsManager.getSelectedOrionVoicePersona(getApplication()),
                                        preferCloud = true
                                    )
                                }.getOrNull()
                            } else {
                                null
                            }

                            if (liveConverted != null && persistedAiMsg != null) {
                                val withAudio = persistedAiMsg.copy(audioTrackUri = liveConverted.uriString)
                                stageConfirmedPendingTurn(
                                    chatId = resolvedChatId,
                                    persistedMessage = withAudio
                                )
                                messageRepository.updateMessage(withAudio)
                                bufferManager.updateMessage(withAudio)
                                pushTurnToNexusBridge(withAudio, audioUri = liveConverted.contentUri)
                            }

                            com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("tts_speaking")
                            releaseMicAndAudioFocusForWakeHandoffAndTts("tts_speaking", enterProcessing = false)
                            val speechTitle = chat?.title?.takeIf { it.isNotBlank() }?.let { "Gemini • $it" } ?: "Gemini Speech"
                            recordActiveSpeechForMiniPlayer(finalAnswer, speechTitle)
                            if (liveConverted != null &&
                                liveConverted.source == com.example.voice.NeuralAudioSource.GEMINI_CLOUD_ORION
                            ) {
                                val rawPcm = runCatching {
                                    com.example.voice.NeuralVoiceAudioConverter.extractRawPcmBytes(
                                        liveConverted.wavFile.readBytes()
                                    )
                                }.getOrDefault(ByteArray(0))
                                if (rawPcm.isNotEmpty()) {
                                    streamingVoicePlayer.feedPcmChunk(rawPcm, System.currentTimeMillis())
                                    streamingVoicePlayer.triggerOrionSentimentHaptic(
                                        context = getApplication(),
                                        text = finalAnswer,
                                        messageId = resolvedAiMessageId
                                    )
                                } else {
                                    textToSpeechManager.speak(finalAnswer, messageId = resolvedAiMessageId)
                                }
                            } else {
                                textToSpeechManager.speak(finalAnswer, messageId = resolvedAiMessageId)
                            }
                        } else {
                            com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("tts_speaking")
                            releaseMicAndAudioFocusForWakeHandoffAndTts("tts_speaking", enterProcessing = false)
                            val speechTitle = chat?.title?.takeIf { it.isNotBlank() }?.let { "Gemini • $it" } ?: "Gemini Speech"
                            recordActiveSpeechForMiniPlayer(finalAnswer, speechTitle)
                            textToSpeechManager.speak(finalAnswer, messageId = resolvedAiMessageId)
                        }
                    }
                    ReplyNotificationHelper.notifyModelReplyIfBackgroundedOrScreenOff(
                        context = getApplication(),
                        notifySettingEnabled = _notifyActiveChatReplies.value,
                        isAppInForeground = isAppInForeground,
                        chatId = resolvedChatId,
                        chatTitle = chat?.title ?: "Gemini Chat",
                        replyText = finalAnswer
                    )
                    if (_voiceEngineMode.value != com.example.voice.VoiceEngineMode.MUTED) {
                        val prewarmHistory = buildList {
                            addAll(fullDbHistory)
                            add(savedUserMsg)
                            if (persistedAiMsg != null) {
                                add(persistedAiMsg)
                            }
                        }
                        com.example.voice.PredictiveNeuralTtsPreloader.schedulePostTurnPrewarm(
                            context = getApplication(),
                            systemInstruction = systemPrompt,
                            history = prewarmHistory,
                            latestAssistantReply = finalAnswer,
                            activeModelTier = _geminiModelTier.value,
                            isTtsCurrentlySpeaking = {
                                isTextToSpeechManagerInitialized && textToSpeechManager.isSpeaking.value
                            }
                        )
                    }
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
                        val partialMsg = ChatMessage(
                            chatId = targetErrorChatId,
                            sender = "gemini",
                            content = preservedText,
                            timestamp = WakeWordManager.resolvePresentationTimestamp(System.currentTimeMillis())
                        )
                        val insertedId = runCatching { repository.insertMessage(partialMsg) }.getOrDefault(0L)
                        val persistedPartialMsg = if (insertedId > 0L) partialMsg.copy(id = insertedId) else partialMsg
                        if (insertedId > 0L) {
                            stageConfirmedPendingTurn(
                                chatId = targetErrorChatId,
                                persistedMessage = persistedPartialMsg
                            )
                        }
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
                        if (insertedErrorId > 0L) {
                            stageConfirmedPendingTurn(
                                chatId = targetErrorChatId,
                                persistedMessage = persistedErrorMsg
                            )
                        }
                        bufferManager.appendMessage(persistedErrorMsg)
                    }
                }
            }
        } finally {
            activeTurnWatchdogJob?.cancel()
            activeTurnWatchdogJob = null
            _isTurnWatchdogPromptVisible.value = false
            if (optimisticPendingClientKey != 0L) {
                removePendingTurn(resolvedChatId, optimisticPendingClientKey)
                optimisticPendingClientKey = 0L
            }
            _isGenerating.value = false
            _streamingText.value = null
            val orionPlaying = isStreamingVoicePlayerInitialized && streamingVoicePlayer.isPlaying.value
            val ttsActive = isTextToSpeechManagerInitialized &&
                (textToSpeechManager.isSpeaking.value || textToSpeechManager.hasPendingSettlingDelay)
            if (orionPlaying || ttsActive) {
                speechRecognitionCoordinator.cancelProcessingWatchdog("awaiting_tts_or_orion_playback_completion")
                speechRecognitionCoordinator.setProcessingState(false)
                com.example.voice.AudioStateMediator.updateVoiceSessionState(com.example.voice.VoiceSessionState.PROCESSING_TTS)
            } else {
                if (hadStreamTimeoutOrWatchdogError || hadNetworkOrGenerationFailure) {
                    com.example.voice.AudioStateMediator.updateVoiceSessionState(
                        com.example.voice.VoiceSessionState.IDLE,
                        source = "turn_timeout_or_failure_recovery"
                    )
                    completeVoiceTurnAndRearmIfIdle("turn_timeout_or_failure_recovery")
                } else {
                    completeVoiceTurnAndRearmIfIdle("post_turn_hands_free_wake_rearm")
                }
            }
        }
    }
    activeGenerationJob = launchedJob
    launchedJob.invokeOnCompletion {
        if (activeGenerationJob === launchedJob) {
            activeTurnWatchdogJob?.cancel()
            activeTurnWatchdogJob = null
            _isTurnWatchdogPromptVisible.value = false
            if (_isGenerating.value) {
                _isGenerating.value = false
                _streamingText.value = null
            }
        }
    }
}

fun MainViewModel.cancelActiveGenerationTurn() {
    activeTurnWatchdogJob?.cancel()
    activeTurnWatchdogJob = null
    _isTurnWatchdogPromptVisible.value = false
    activeGenerationJob?.cancel()
    activeGenerationJob = null
    _isGenerating.value = false
    _streamingText.value = null
    if (isStreamingVoicePlayerInitialized) {
        runCatching { streamingVoicePlayer.stop() }
    }
    if (isTextToSpeechManagerInitialized) {
        runCatching { textToSpeechManager.stop() }
    }
    completeVoiceTurnAndRearmIfIdle("user_tapped_watchdog_cancel")
}

fun MainViewModel.openChatWithBrowserPageContext(url: String, title: String) {
    val cleanUrl = url.trim()
    val cleanTitle = title.trim()
    val prefill = when {
        cleanTitle.isNotBlank() && cleanUrl.isNotBlank() ->
            "Regarding \"$cleanTitle\" ($cleanUrl): "
        cleanUrl.isNotBlank() ->
            "Regarding $cleanUrl: "
        else -> ""
    }
    if (prefill.isNotBlank()) {
        openChatWithPageVisionContext(prefill)
    } else {
        openChatWithPageVisionContext("")
    }
}

/**
 * Pass 4: Prefills extracted Page Vision text (`[PAGE VISION CONTEXT]`) into the active chat
 * composer WITHOUT auto-sending, navigating cleanly into the target chat.
 */
fun MainViewModel.openChatWithPageVisionContext(formattedPageVision: String) {
    val cleanPrefill = formattedPageVision.trim()
    if (cleanPrefill.isNotBlank()) {
        _pendingComposerPrefillText.value = cleanPrefill
    }
    val existingChatId = _currentChatId.value?.takeIf { it > 0L }
        ?: allChats.value.firstOrNull { !it.isDeleted && it.isDefaultWakeChat }?.id
        ?: allChats.value.firstOrNull { !it.isDeleted }?.id
    if (existingChatId != null && existingChatId > 0L) {
        val currentScreenSnapshot = _currentScreen.value
        if (currentScreenSnapshot !is com.example.Screen.Chat || currentScreenSnapshot.chatId != existingChatId) {
            openChat(existingChatId)
        }
    } else {
        viewModelScope.launch {
            val resolvedId = resolveOrEnsureTargetChatId(0L)
            if (resolvedId > 0L) {
                openChat(resolvedId)
            }
        }
    }
}

fun MainViewModel.reloadLastResponse(chatId: Long) {
    activeTurnWatchdogJob?.cancel()
    activeTurnWatchdogJob = null
    _isTurnWatchdogPromptVisible.value = false
    activeGenerationJob?.cancel()
    activeGenerationJob = null
    _isGenerating.value = false
    _streamingText.value = null
    _errorMessage.value = null
    speechRecognitionCoordinator.setProcessingState(false)
    com.example.voice.AudioStateMediator.updateVoiceSessionState(com.example.voice.VoiceSessionState.IDLE)

    val targetId = chatId.takeIf { it > 0L } ?: _currentChatId.value ?: return
    viewModelScope.launch {
        val lastUserMsg = (if (targetId == _currentChatId.value) hotMessages.value else emptyList())
            .lastOrNull { it.sender.equals("user", ignoreCase = true) }
            ?: repository.getMessagesForChatSync(targetId).lastOrNull { it.sender.equals("user", ignoreCase = true) }
        if (lastUserMsg != null && lastUserMsg.content.isNotBlank()) {
            sendMessage(
                chatId = targetId,
                text = lastUserMsg.content,
                triggeredByWakeWord = false
            )
        }
    }
}

fun MainViewModel.toggleChatPersistence(chatId: Long) {
    viewModelScope.launch {
        val chat = repository.getChatByIdSync(chatId) ?: return@launch
        val updated = chat.copy(isPersistent = !chat.isPersistent)
        repository.saveChat(updated)
    }
}

fun MainViewModel.addCustomPrompt(title: String, promptText: String, iconName: String = "Sparkles") {
    promptRepository.addCustomPrompt(title, promptText, iconName)
}

fun MainViewModel.deleteCustomPrompt(id: String) {
    promptRepository.deletePrompt(id)
}

suspend fun MainViewModel.findConflictingWakeWordSession(wakeWord: String, excludeChatId: Long = -1L): ChatSession? {
    return repository.findConflictingWakeWordSession(wakeWord, excludeChatId)
}

suspend fun MainViewModel.isWakeWordUnique(wakeWord: String, excludeChatId: Long = -1L): Boolean {
    return repository.isWakeWordUnique(wakeWord, excludeChatId)
}

fun MainViewModel.saveChat(chat: ChatSession, onComplete: ((Long) -> Unit)? = null) {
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

fun MainViewModel.updateChatTheme(chatId: Long, theme: AppTheme) {
    viewModelScope.launch {
        repository.updateChatTheme(chatId, theme)
    }
}

fun MainViewModel.updateChatAppearance(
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

fun MainViewModel.setDefaultWakeChat(chatId: Long) {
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

fun MainViewModel.deleteChat(chatId: Long) {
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
        clearPendingTurnsForChat(chatId)
        repository.deleteChat(chatId)
    }
}

fun MainViewModel.clearChatHistory(chatId: Long) {
    viewModelScope.launch {
        clearPendingTurnsForChat(chatId)
        repository.clearChatMessages(chatId)
        bufferManager.clearDiskCache(chatId)
        if (_currentChatId.value == chatId) {
            _streamingText.value = null
            _errorMessage.value = null
        }
    }
}

fun MainViewModel.deleteMessage(messageId: Long) {
    viewModelScope.launch {
        repository.deleteMessage(messageId)
        _currentUserUid.value?.let { uid ->
            withContext(Dispatchers.IO) {
                runCatching { firebaseSyncRepository?.deleteMessage(uid, messageId) }
            }
        }
    }
}

fun MainViewModel.recordActiveSpeechForMiniPlayer(text: String, title: String = "Gemini Speech") {
    val clean = text.trim()
    if (clean.isEmpty()) return
    _activeTtsSpeechText.value = clean
    _activeTtsSpeechTitle.value = title.ifBlank { "Gemini Speech" }
    _pausedTtsSpeechText.value = null
    _miniAudioBarDismissed.value = false
}

fun MainViewModel.speakMessage(text: String) {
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
    val speechTitle = currentChat.value?.title?.takeIf { it.isNotBlank() }?.let { "Gemini • $it" } ?: "Gemini Speech"
    recordActiveSpeechForMiniPlayer(text, speechTitle)
    com.example.voice.WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("tts_speaking")
    releaseMicAndAudioFocusForWakeHandoffAndTts("tts_speaking", enterProcessing = false)

    if (_voiceEngineMode.value == com.example.voice.VoiceEngineMode.GEMINI_ORION) {
        viewModelScope.launch {
            val converted = runCatching {
                com.example.voice.NeuralVoiceAudioConverter.convertTextToWav(
                    context = getApplication(),
                    rawText = text,
                    requestedVoicePersona = com.example.util.AppSettingsManager.getSelectedOrionVoicePersona(getApplication()),
                    preferCloud = true
                )
            }.getOrNull()

            if (converted != null && converted.source == com.example.voice.NeuralAudioSource.GEMINI_CLOUD_ORION) {
                val pcm = runCatching {
                    com.example.voice.NeuralVoiceAudioConverter.extractRawPcmBytes(converted.wavFile.readBytes())
                }.getOrDefault(ByteArray(0))
                if (pcm.isNotEmpty()) {
                    streamingVoicePlayer.stop()
                    streamingVoicePlayer.feedPcmChunk(pcm, System.currentTimeMillis())
                    streamingVoicePlayer.triggerOrionSentimentHaptic(
                        context = getApplication(),
                        text = text
                    )
                    return@launch
                }
            }
            textToSpeechManager.speak(text)
        }
    } else {
        textToSpeechManager.speak(text)
    }
}

fun MainViewModel.stopSpeaking() {
    _pausedTtsSpeechText.value = null
    _isOrionPlaybackActive.value = false
    _isTtsPlaybackActive.value = false
    if (isStreamingVoicePlayerInitialized) {
        streamingVoicePlayer.stop()
    }
    if (isTextToSpeechManagerInitialized) {
        textToSpeechManager.bargeInAndStop()
    }
    speechRecognitionCoordinator.unlockTurnProcessingForRearm("stop_speaking")
    completeVoiceTurnAndRearmIfIdle("stop_speaking")
}

fun MainViewModel.toggleMiniAudioPlayPause() {
    if (_currentlyPlayingMessageId.value != null) {
        toggleAudioPlayback()
        return
    }
    val speakingNow = _isTtsPlaybackActive.value || _isOrionPlaybackActive.value
    if (speakingNow) {
        val textToResume = _activeTtsSpeechText.value.trim().ifBlank { null }
        _pausedTtsSpeechText.value = textToResume
        _miniAudioBarDismissed.value = false
        _isOrionPlaybackActive.value = false
        _isTtsPlaybackActive.value = false
        if (isStreamingVoicePlayerInitialized) {
            streamingVoicePlayer.stop()
        }
        if (isTextToSpeechManagerInitialized) {
            textToSpeechManager.bargeInAndStop()
        }
        speechRecognitionCoordinator.unlockTurnProcessingForRearm("mini_audio_pause")
    } else {
        val resumeText = _pausedTtsSpeechText.value?.trim().orEmpty()
        if (resumeText.isNotEmpty()) {
            _pausedTtsSpeechText.value = null
            _miniAudioBarDismissed.value = false
            speakMessage(resumeText)
        }
    }
}

fun MainViewModel.stopAndDismissMiniAudio() {
    if (_currentlyPlayingMessageId.value != null) {
        stopMessageAudio()
    }
    _miniAudioBarDismissed.value = true
    _pausedTtsSpeechText.value = null
    _activeTtsSpeechText.value = ""
    stopSpeaking()
}

fun MainViewModel.setVoiceEngineMode(mode: com.example.voice.VoiceEngineMode) {
    val previous = _voiceEngineMode.value
    _voiceEngineMode.value = mode
    appPrefs.edit().putString("voice_engine_mode", mode.name).apply()
    com.example.util.LocalSettingsAndVoiceStore.updateAndPersist(getApplication()) { state ->
        state.copy(voiceEngineMode = mode.name)
    }
    if (mode != com.example.voice.VoiceEngineMode.MUTED) {
        val isOffline = mode == com.example.voice.VoiceEngineMode.SYSTEM_TTS
        com.example.util.AppSettingsManager.setOfflineVoiceSynthesisModeEnabled(getApplication(), isOffline)
        if (isOffline) {
            com.example.voice.OfflineVoicePreCacheWorker.enqueuePreCacheOnBootOrStart(getApplication())
        }
    }
    if (previous != mode) {
        com.example.voice.AudioCommandSanitizer.playTtsEngineSwitchHaptic(
            context = getApplication(),
            engineLabel = mode.displayName
        )
    }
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

fun MainViewModel.playOrionTestSample() {
    if (_voiceEngineMode.value == com.example.voice.VoiceEngineMode.MUTED) {
        if (isStreamingVoicePlayerInitialized) {
            streamingVoicePlayer.stop()
        }
        return
    }
    val selectedPersona = com.example.util.AppSettingsManager.getSelectedOrionVoicePersona(getApplication())
    val samplePhrase = "Hello from Gemi! Orion $selectedPersona neural voice conversion is online."
    recordActiveSpeechForMiniPlayer(samplePhrase, "Orion • $selectedPersona")
    viewModelScope.launch {
        val converted = runCatching {
            com.example.voice.NeuralVoiceAudioConverter.convertTextToWav(
                context = getApplication(),
                rawText = samplePhrase,
                requestedVoicePersona = selectedPersona,
                preferCloud = true
            )
        }.getOrNull()
        if (converted != null && converted.source == com.example.voice.NeuralAudioSource.GEMINI_CLOUD_ORION) {
            val pcm = runCatching {
                com.example.voice.NeuralVoiceAudioConverter.extractRawPcmBytes(converted.wavFile.readBytes())
            }.getOrDefault(ByteArray(0))
            if (pcm.isNotEmpty()) {
                streamingVoicePlayer.stop()
                streamingVoicePlayer.feedPcmChunk(pcm, System.currentTimeMillis())
                return@launch
            }
        }
        streamingVoicePlayer.playOrionTestSample(getApplication())
    }
}

fun MainViewModel.toggleFavoriteChat(chatId: Long): Boolean {
    val updated = com.example.util.AppSettingsManager.toggleFavoriteChat(getApplication(), chatId)
    return updated.contains(chatId)
}

fun MainViewModel.togglePinnedChat(chatId: Long): Boolean {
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

fun MainViewModel.setChatCategoryAndTags(chatId: Long, category: String, tags: Set<String>) {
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

fun MainViewModel.reassignChatAndMessagesCategory(chatId: Long, category: String) {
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

fun MainViewModel.assignChatFolder(chatId: Long, folder: String) {
    reassignChatAndMessagesCategory(chatId, folder)
}

/**
 * Switches the active chat profile on HomeScreen (or in-app), setting [chatId] as the
 * primary wake-word profile and optionally opening the conversation immediately.
 */
fun MainViewModel.switchActiveChatProfile(chatId: Long, openChatScreen: Boolean = false) {
    if (chatId <= 0L) return
    setDefaultWakeChat(chatId)
    if (openChatScreen) {
        openChat(chatId)
    }
}

/**
 * Silent background trigger on [Dispatchers.IO]: when a chat has 2 or more messages
 * and no summary yet (`summary.isNullOrBlank()`), calls Gemini to generate a concise
 * 3–5 word summary of the conversation and persists it to Room.
 */
fun MainViewModel.maybeGenerateAutoSummaryForChat(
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

fun MainViewModel.detectContextualReminderInMessage(chatId: Long, text: String) {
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

fun MainViewModel.confirmPendingReminderCandidate(explicitCandidate: com.example.reminder.ReminderCandidate? = null) {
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

fun MainViewModel.dismissPendingReminderCandidate() {
    _pendingReminderCandidate.value = null
}

fun MainViewModel.addChatReminder(chatId: Long, taskText: String, triggerAtEpochMs: Long) {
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

fun MainViewModel.completeChatReminder(reminderId: String) {
    viewModelScope.launch(Dispatchers.IO) {
        com.example.reminder.ContextualReminderManager.completeReminder(getApplication(), reminderId)
    }
}

fun MainViewModel.completeReminder(reminderId: String) = completeChatReminder(reminderId)

fun MainViewModel.deleteChatReminder(reminderId: String) {
    viewModelScope.launch(Dispatchers.IO) {
        com.example.reminder.ContextualReminderManager.deleteReminder(getApplication(), reminderId)
    }
}

fun MainViewModel.deleteReminder(reminderId: String) = deleteChatReminder(reminderId)

fun MainViewModel.clearSmartRepliesForActiveTurn() {
    smartReplyJob?.cancel()
    smartReplyJob = null
    if (_smartReplyState.value !is com.example.ai.SmartReplyUiState.Idle) {
        _smartReplyState.value = com.example.ai.SmartReplyUiState.Idle
    }
}

fun MainViewModel.dismissSmartReplies() {
    smartReplyJob?.cancel()
    smartReplyJob = null
    val fp = when (val s = _smartReplyState.value) {
        is com.example.ai.SmartReplyUiState.Success -> s.contextFingerprint
        is com.example.ai.SmartReplyUiState.Loading -> s.contextFingerprint
        is com.example.ai.SmartReplyUiState.Error -> s.contextFingerprint
        is com.example.ai.SmartReplyUiState.Idle -> null
    }
    if (!fp.isNullOrBlank()) {
        dismissedSmartReplyFingerprints.add(fp)
    }
    _smartReplyState.value = com.example.ai.SmartReplyUiState.Idle
}

fun MainViewModel.retrySmartRepliesForActiveChat(
    chatId: Long? = _currentChatId.value,
    messagesOverride: List<ChatMessage>? = null
) {
    val resolvedChatId = chatId ?: return
    val sourceMessages = messagesOverride ?: hotMessages.value
    requestSmartRepliesForConversation(
        chatId = resolvedChatId,
        recentMessages = sourceMessages,
        forceRefresh = true
    )
}

fun MainViewModel.requestSmartRepliesForConversation(
    chatId: Long,
    recentMessages: List<ChatMessage>,
    forceRefresh: Boolean = false
) {
    if (chatId <= 0L || _isGenerating.value) {
        clearSmartRepliesForActiveTurn()
        return
    }
    val window = com.example.ai.SmartReplyEngine.extractRecentConversationWindow(
        messages = recentMessages,
        chatId = chatId
    )
    if (window.isEmpty()) {
        clearSmartRepliesForActiveTurn()
        return
    }
    val fingerprint = com.example.ai.SmartReplyEngine.computeContextFingerprint(chatId, window)
    if (forceRefresh) {
        dismissedSmartReplyFingerprints.remove(fingerprint)
    } else if (dismissedSmartReplyFingerprints.contains(fingerprint)) {
        _smartReplyState.value = com.example.ai.SmartReplyUiState.Idle
        return
    }

    val current = _smartReplyState.value
    if (!forceRefresh) {
        if (current is com.example.ai.SmartReplyUiState.Success &&
            current.contextFingerprint == fingerprint
        ) {
            return
        }
        if (current is com.example.ai.SmartReplyUiState.Loading &&
            current.contextFingerprint == fingerprint &&
            smartReplyJob?.isActive == true
        ) {
            return
        }
        val cached = smartReplyEngine.getCachedChips(fingerprint)
        if (!cached.isNullOrEmpty()) {
            smartReplyJob?.cancel()
            smartReplyJob = null
            _smartReplyState.value = com.example.ai.SmartReplyUiState.Success(
                chips = cached,
                contextFingerprint = fingerprint
            )
            return
        }
    }

    smartReplyJob?.cancel()
    smartReplyJob = viewModelScope.launch {
        _smartReplyState.value = com.example.ai.SmartReplyUiState.Loading(fingerprint)
        try {
            val nextState = smartReplyEngine.generateSmartReplies(
                chatId = chatId,
                messages = window,
                forceRefresh = forceRefresh
            )
            if (!_isGenerating.value && (_currentChatId.value == null || _currentChatId.value == chatId)) {
                _smartReplyState.value = nextState
            } else {
                _smartReplyState.value = com.example.ai.SmartReplyUiState.Idle
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        }
    }
}

fun MainViewModel.openChatPdfPreviewFromUri(
    uriString: String,
    fileNameHint: String? = null,
    fallbackBytes: ByteArray? = null
) {
    val parsedUri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return
    viewModelScope.launch(Dispatchers.IO) {
        val result = runCatching {
            com.example.nexus.engine.PdfPreviewRenderer.openPreviewFromPdfUri(
                context = getApplication(),
                uri = parsedUri,
                displayFileNameHint = fileNameHint,
                fallbackBytes = fallbackBytes
            )
        }
        result.onSuccess { session ->
            val previous = _chatPdfPreviewSession.value
            _chatPdfPreviewSession.value = session
            previous?.closeCleanup()
        }.onFailure { err ->
            withContext(Dispatchers.Main) {
                android.widget.Toast.makeText(
                    getApplication(),
                    err.localizedMessage ?: "Unable to open PDF preview.",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
}

fun MainViewModel.openChatPdfPreviewFromFile(
    file: java.io.File,
    fileName: String = file.name
) {
    viewModelScope.launch(Dispatchers.IO) {
        val result = runCatching {
            com.example.nexus.engine.PdfPreviewRenderer.openPreviewFromPdfFile(
                context = getApplication(),
                sourceFile = file,
                displayFileName = fileName
            )
        }
        result.onSuccess { session ->
            val previous = _chatPdfPreviewSession.value
            _chatPdfPreviewSession.value = session
            previous?.closeCleanup()
        }.onFailure { err ->
            withContext(Dispatchers.Main) {
                android.widget.Toast.makeText(
                    getApplication(),
                    err.localizedMessage ?: "Unable to open PDF preview.",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    }
}

fun MainViewModel.dismissChatPdfPreview() {
    val active = _chatPdfPreviewSession.value ?: return
    _chatPdfPreviewSession.value = null
    viewModelScope.launch(Dispatchers.IO) {
        active.closeCleanup()
    }
}

fun MainViewModel.stageAttachmentFromPdfWorkbench(payload: AttachmentPayload) {
    _attachedImageUri.value = null
    _attachedMediaUris.value = emptyList()
    _stagedImageUri.value = null
    _stagedMediaUri.value = null
    _stagedMediaType.value = null
    _stagedAttachment.value = payload
    _attachmentStagingError.value = null
}

fun MainViewModel.prefillDraftFromPdfWorkbench(snippet: String) {
    val clean = snippet.trim()
    if (clean.isEmpty()) return
    val existing = _pendingComposerPrefillText.value?.trim().orEmpty()
    _pendingComposerPrefillText.value = if (existing.isEmpty()) {
        clean
    } else {
        "$existing\n\n$clean"
    }
}
