package com.example.ui

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.example.coupler.ChromeBridgeSocketManager
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.ui.theme.AppTheme
import com.example.util.AppSettingsManager
import com.example.util.VoiceCommandHistoryEntry
import com.example.util.VoiceCommandType
import com.example.util.WebLinkHistoryEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun MainViewModel.setAppTheme(theme: AppTheme) {
    _appTheme.value = theme
    appPrefs.edit().putString("app_theme", theme.name).apply()
    AppSettingsManager.setGlobalAppTheme(getApplication(), theme)
}

fun MainViewModel.setAppColorPalette(palette: com.example.ui.theme.AppColorPalette) {
    AppSettingsManager.setAppColorPalette(getApplication(), palette)
}

/**
 * Returns all non-deleted chats currently available in memory or persisted in Room.
 */
fun MainViewModel.getAvailableActiveChatsSync(): List<ChatSession> {
    val inMemory = allChats.value.filter { !it.isDeleted && it.id > 0L }
    if (inMemory.isNotEmpty()) return inMemory
    val managerChats = wakeWordManager.getActiveChats().filter { !it.isDeleted && it.id > 0L }
    if (managerChats.isNotEmpty()) return managerChats
    return runCatching {
        kotlinx.coroutines.runBlocking(Dispatchers.IO) {
            kotlinx.coroutines.withTimeoutOrNull(2_000L) {
                repository.getAllChatsSync().filter { !it.isDeleted && it.id > 0L }
            }.orEmpty()
        }
    }.getOrDefault(emptyList())
}

/**
 * Surfaces a "No Chats Found" status banner and modal dialog to create a new chat whenever
 * any wake-word interaction (spoken, one-breath, background, or simulated) occurs on a clean
 * install or wiped database where zero chats exist.
 */
fun MainViewModel.triggerNoChatsFoundEmptyState(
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
    if (source != "incoming_wake_intent") {
        runCatching {
            com.example.analytics.WakeAndCommandAnalyticsManager.recordWakeAttempt(
                context = getApplication(),
                phrase = cleanPhrase,
                success = false,
                targetSummary = "no_chats_empty_state",
                confidence = 0.85f
            )
        }
    }
}

/**
 * Checks whether the chat list is empty or whether [targetChatId] is null, `<= 0L`, or missing
 * from the active chat list.
 */
fun MainViewModel.isChatListEmptyOrInvalidTarget(targetChatId: Long? = null): Boolean {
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
fun MainViewModel.guardChatNavigationOrTriggerEmptyState(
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

fun MainViewModel.dismissNoChatsFoundDialog() {
    _showNoChatsFoundDialog.value = false
}

fun MainViewModel.clearNoChatsFoundState() {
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
fun MainViewModel.createFirstChatFromEmptyWakeState(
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
fun MainViewModel.sanitizeValidWakeQuery(query: String?): String? {
    val cleaned = query?.trim()
        ?.takeIf {
            it.length >= 2 &&
                it.isNotBlank() &&
                !ChatMessage.isLegacyAudioPlaceholder(it) &&
                !com.example.voice.AudioCommandSanitizer.isPureWakeWordTrigger(it)
        }
    return cleaned
}

fun MainViewModel.setPendingWakeQuery(query: String?) {
    val cleaned = sanitizeValidWakeQuery(query)
    _pendingWakeQuery.value = cleaned
    _currentDraftText.value = ""
}

fun MainViewModel.consumePendingWakeQuery(): String? {
    val current = _pendingWakeQuery.value
    _pendingWakeQuery.value = null
    _currentDraftText.value = ""
    return sanitizeValidWakeQuery(current)
}

internal fun MainViewModel.setPermissionGrantedOverrideForTest(granted: Boolean?) {
    permissionGrantedOverrideForTest = granted
    if (granted != null) {
        _hasRecordAudioPermission.value = granted
    }
}

/**
 * Checks whether Manifest.permission.RECORD_AUDIO is currently granted.
 */
fun MainViewModel.checkRecordAudioPermission(): Boolean {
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
fun MainViewModel.checkPostNotificationsPermission(): Boolean {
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
fun MainViewModel.hasAllForegroundVoicePermissions(): Boolean {
    return checkRecordAudioPermission() && checkPostNotificationsPermission()
}

/**
 * Emits runtime permission request flags and shows the in-app permission request dialog
 * for any missing `RECORD_AUDIO` or `POST_NOTIFICATIONS` permissions so the UI can prompt
 * the user without crashing the service.
 */
fun MainViewModel.requestMissingVoicePermissions() {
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
fun MainViewModel.triggerPermissionGateDialog(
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

fun MainViewModel.dismissPermissionGateDialog() {
    _isPermissionGateDialogVisible.value = false
}

/**
 * Evaluates whether system battery savers or battery optimizations are restricting
 * background wake-word listening via [com.example.voice.PermissionGuard].
 */
fun MainViewModel.refreshBatteryOptimizationStatus(showDialogIfRestricted: Boolean = false): com.example.voice.BatteryOptimizationStatus {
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

fun MainViewModel.triggerBatteryOptimizationAlert(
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

fun MainViewModel.dismissBatteryOptimizationDialog() {
    _isBatteryOptimizationDialogVisible.value = false
}

fun MainViewModel.dismissBatteryOptimizationBanner() {
    _isBatteryOptimizationBannerVisible.value = false
}

fun MainViewModel.openBatteryOptimizationSettings(): Boolean {
    _isBatteryOptimizationDialogVisible.value = false
    return com.example.voice.PermissionGuard.openBatteryOptimizationSettings(getApplication())
}

fun MainViewModel.clearVoiceInteractionHistory() {
    com.example.voice.WakeWordRoutingEngine.clearVoiceInteractionHistory(getApplication())
    wakeWordManager.clearWakeWordLogs()
}

/**
 * Permission-gate utility in [MainViewModel] that verifies `RECORD_AUDIO` and
 * `POST_NOTIFICATIONS` permissions via [com.example.voice.PermissionGuard] before initiating
 * any service startup or intent routing. If missing, prevents execution and triggers the
 * in-app permission request dialog.
 */
fun MainViewModel.verifyPermissionsBeforeServiceOrRouting(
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

fun MainViewModel.consumeNotificationPermissionRequest() {
    _requiresNotificationPermission.value = false
}

/**
 * Verifies RECORD_AUDIO permission before starting continuous wake-word listening or voice capture.
 * Emits requiresAudioPermission = true if permission must be requested from the UI.
 */
fun MainViewModel.ensureMicrophonePermission(startWakeListeningWhenGranted: Boolean = true): Boolean {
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

fun MainViewModel.consumeAudioPermissionRequest() {
    _requiresAudioPermission.value = false
}

/**
 * Handles the runtime RECORD_AUDIO permission result from the Activity/Compose launcher.
 * Automatically invokes `speechRecognitionCoordinator.startListening()` when granted so
 * the user never needs to tap the radar toggle or mic button a second time.
 */
fun MainViewModel.onAudioPermissionResult(granted: Boolean) {
    if (permissionGrantedOverrideForTest != null) {
        permissionGrantedOverrideForTest = granted
    }
    _hasRecordAudioPermission.value = granted
    _requiresAudioPermission.value = false
    if (granted) {
        _hasWindowFocus.value = true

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

fun MainViewModel.setSelectedCategoryFilter(category: String?) {
    _selectedCategoryFilter.value = category
}

fun MainViewModel.setHomeSearchQuery(query: String) {
    updateHomeSearchQuery(query)
}

fun MainViewModel.setWakeRadarOpen(open: Boolean) {
    _isWakeRadarOpen.value = open
}

fun MainViewModel.toggleWakeRadar() {
    _isWakeRadarOpen.update { !it }
}

fun MainViewModel.setAnalyticsDrawerOpen(open: Boolean, force: Boolean = false) {
    val now = System.currentTimeMillis()
    if (open) {
        analyticsDrawerOpenedEpochMs = now
        _isAnalyticsDrawerOpen.value = true
    } else {
        if (!force && (now - analyticsDrawerOpenedEpochMs) < 350L) {
            return // Guard against rapid same-frame dismiss jitter
        }
        _isAnalyticsDrawerOpen.value = false
    }
}

fun MainViewModel.toggleAnalyticsDrawer() {
    val now = System.currentTimeMillis()
    val willOpen = !_isAnalyticsDrawerOpen.value
    if (willOpen) {
        analyticsDrawerOpenedEpochMs = now
        _isAnalyticsDrawerOpen.value = true
    } else {
        if ((now - analyticsDrawerOpenedEpochMs) < 350L) {
            return // Guard against rapid same-frame dismiss jitter
        }
        _isAnalyticsDrawerOpen.value = false
    }
}

fun MainViewModel.openChatOptionsDrawer() {
    _isChatOptionsDrawerOpen.value = true
}

fun MainViewModel.closeChatOptionsDrawer() {
    _isChatOptionsDrawerOpen.value = false
}

fun MainViewModel.setChatOptionsDrawerOpen(open: Boolean) {
    _isChatOptionsDrawerOpen.value = open
}

fun MainViewModel.toggleChatOptionsDrawer() {
    _isChatOptionsDrawerOpen.update { !it }
}

fun MainViewModel.consumePendingVoiceNavigationRoute() {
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
fun MainViewModel.dispatchVoiceNavigationCommand(route: String, rawTranscript: String) {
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
            savedStateHandle[MainViewModel.KEY_SAVED_ACTIVE_CHAT_ID] = resolvedChatId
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
        cleanRoute.equals("settings/keyword_dictionary", ignoreCase = true) ||
            cleanRoute.equals("keyword_dictionary", ignoreCase = true) -> {
            _requestedSettingsTab.value = com.example.ui.components.SettingsSectionTab.KEYWORD_DICTIONARY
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
fun MainViewModel.onVoiceNavigationDestinationCommitted(committedRoute: String, settleDelayMs: Long = 450L) {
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

internal fun MainViewModel.completeVoiceNavigationMutexResume(committedRoute: String, triggerSource: String) {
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
fun MainViewModel.tryExecuteHardwareMeshVoiceCommand(
    rawTranscript: String,
    targetChatId: Long? = _currentChatId.value
): Boolean {
    val activeWakePhrases = (
        allChats.value.mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
            wakeWordManager.getActiveChats().mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
            allWakeWords.value.filter { it.isEnabled }.map { it.phrase }
        ).distinct()
    val strippedTranscript = com.example.voice.VoiceCommandDispatcher.stripLeadingWakeWordPrefix(
        rawTranscript = rawTranscript,
        customWakeWords = activeWakePhrases
    ).ifBlank { rawTranscript }
    val match = com.example.mesh.MeshCommandDispatcher.tryParseVoiceCommand(strippedTranscript)
        ?: com.example.mesh.MeshCommandDispatcher.tryParseVoiceCommand(rawTranscript)
        ?: return false

    val appCtx = getApplication<android.app.Application>()
    com.example.voice.AudioCommandSanitizer.playVoiceCommandHaptic(
        appCtx,
        "Mesh: ${match.matchedPrefix}"
    )
    val outcome = com.example.mesh.MeshCommandDispatcher.dispatchMatchedVoiceCommand(
        context = appCtx,
        match = match,
        activeChatId = targetChatId ?: _currentChatId.value
    )
    com.example.analytics.WakeAndCommandAnalyticsManager.recordCommandExecution(
        context = appCtx,
        commandText = rawTranscript,
        actionSummary = "Mesh ${match.commandType.name}: ${match.matchedPrefix}",
        routeOrTarget = "mesh/${match.commandType.name}",
        matchedWakePhrase = match.matchedPrefix,
        success = true
    )
    wakeWordManager.setStatusMessage(outcome.confirmationMessage)
    android.widget.Toast.makeText(appCtx, outcome.confirmationMessage, android.widget.Toast.LENGTH_SHORT).show()
    if (_isAutoSpeakEnabled.value) {
        speakMessage("${match.matchedPrefix.trimEnd(':')} staged for hardware mesh")
    }
    completeVoiceCommandAndRearm("hardware_mesh_command")
    return true
}

fun MainViewModel.executeInChatVoiceActionCommand(rawTranscript: String, targetChatId: Long? = _currentChatId.value): Boolean {
    if (tryExecuteHardwareMeshVoiceCommand(rawTranscript, targetChatId)) {
        return true
    }
    val routerAction = com.example.voice.VoiceActionCommandRouter.parseCommand(rawTranscript)
    if (routerAction is com.example.voice.VoiceActionCommandAction.VoiceGestureTrigger) {
        val shortcut = routerAction.shortcut
        val context = getApplication<android.app.Application>()
        val success = when (shortcut.actionType) {
            com.example.voice.VoiceGestureActionType.CLEAR_DASHBOARD -> {
                val chatId = targetChatId ?: _currentChatId.value ?: allChats.value.firstOrNull()?.id
                if (chatId != null) {
                    clearChatHistory(chatId)
                    true
                } else false
            }
            com.example.voice.VoiceGestureActionType.TOGGLE_OFFLINE_ONLINE_AI -> {
                toggleGeminiProcessingMode()
                true
            }
            com.example.voice.VoiceGestureActionType.OPEN_CHAT_AND_DICTATE -> {
                val chats = allChats.value.filter { !it.isDeleted }
                val targetChat = shortcut.targetChatId?.let { id ->
                    chats.firstOrNull { it.id == id }
                } ?: shortcut.targetChatTitle?.let { title ->
                    chats.firstOrNull { it.title.equals(title.trim(), ignoreCase = true) }
                } ?: chats.firstOrNull { it.id == (targetChatId ?: _currentChatId.value ?: -1L) }
                    ?: chats.firstOrNull()
                if (targetChat != null) {
                    val contextApp = getApplication<android.app.Application>()
                    val entry = com.example.voice.VoiceGestureLogEntry(
                        timestamp = System.currentTimeMillis(),
                        commandPhrase = shortcut.triggerPhrase,
                        actionExecuted = "OPEN_CHAT_AND_DICTATE -> ${targetChat.title}",
                        success = true,
                        details = "Focused \"${targetChat.title}\" (#${targetChat.id}) and started live voice-to-text dictation"
                    )
                    com.example.voice.VoiceGestureManager.logReaction(contextApp, entry)
                    com.example.voice.VoiceGestureManager.triggerVisualState(contextApp, shortcut)
                    com.example.analytics.WakeAndCommandAnalyticsManager.recordCommandExecution(
                        context = contextApp,
                        commandText = rawTranscript,
                        actionSummary = "Voice Shortcut: ${targetChat.title}",
                        routeOrTarget = "chat/${targetChat.id}",
                        matchedWakePhrase = shortcut.triggerPhrase,
                        success = true
                    )
                    openChat(targetChat.id)
                    _currentScreen.value = com.example.Screen.ChatDetail(targetChat.id)
                    savedStateHandle[MainViewModel.KEY_SAVED_ACTIVE_CHAT_ID] = targetChat.id
                    _currentDraftText.value = ""
                    _dictationPreviewText.value = ""
                    wakeWordManager.setStatusMessage("Switched to ${targetChat.title} — Dictating...")
                    startHandsFreeInChatDictationAfterWake(
                        matchedWakePhrase = shortcut.triggerPhrase,
                        playHaptic = true
                    )
                    return true
                }
                false
            }
            com.example.voice.VoiceGestureActionType.CUSTOM_ACTION -> {
                true
            }
        }
        val entry = com.example.voice.VoiceGestureLogEntry(
            timestamp = System.currentTimeMillis(),
            commandPhrase = shortcut.triggerPhrase,
            actionExecuted = shortcut.actionType.name,
            success = success,
            details = "Triggered via voice gesture shortcut [${shortcut.id}]"
        )
        com.example.voice.VoiceGestureManager.logReaction(context, entry)
        com.example.voice.VoiceGestureManager.triggerVisualState(context, shortcut)
        com.example.analytics.WakeAndCommandAnalyticsManager.recordCommandExecution(
            context = context,
            commandText = rawTranscript,
            actionSummary = "Voice Gesture: ${shortcut.actionType.name}",
            routeOrTarget = targetChatId?.let { "chat/$it" } ?: "",
            matchedWakePhrase = shortcut.triggerPhrase,
            success = success
        )
        wakeWordManager.setStatusMessage("Voice Gesture Executed: ${shortcut.actionType.name}")
        completeVoiceCommandAndRearm("voice_gesture_shortcut")
        return true
    }

    val normalized = rawTranscript.trim().lowercase(java.util.Locale.US)
        .trimEnd('.', '!', '?')
        .trim()
    if (normalized.isBlank()) return false

    val activeWakeWords = (
        allChats.value.mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
            wakeWordManager.getActiveChats().mapNotNull { it.wakeWord.takeIf { w -> w.isNotBlank() } } +
            allWakeWords.value.filter { it.isEnabled }.map { it.phrase }
        ).distinct()
    if (RouterHit@ com.example.voice.AudioCommandSanitizer.isVoiceHistoryNavigationCommand(rawTranscript, activeWakeWords)) {
        com.example.analytics.WakeAndCommandAnalyticsManager.recordCommandExecution(
            context = getApplication(),
            commandText = rawTranscript,
            actionSummary = "Navigate -> History",
            routeOrTarget = "history",
            success = true
        )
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
        normalized.contains("diagnostic log") ||
            normalized.contains("export diagnostic") ||
            normalized.contains("copy diagnostic") ||
            normalized.contains("save log file") -> {
            try {
                copyDiagnosticReportToClipboard(getApplication())
                wakeWordManager.setStatusMessage("Diagnostic report copied to clipboard")
            } catch (_: Exception) {
            }
            true
        }
        else -> false
    }
    if (legacyHandled) {
        com.example.analytics.WakeAndCommandAnalyticsManager.recordCommandExecution(
            context = getApplication(),
            commandText = rawTranscript,
            actionSummary = "In-Chat Voice Command",
            routeOrTarget = "chat/$chatId",
            success = true
        )
        completeVoiceCommandAndRearm("legacy_in_chat_command")
    }
    return legacyHandled
}

fun MainViewModel.retriggerVoiceCommandFromHistory(record: com.example.analytics.CommandHistoryRecord): Boolean {
    val cleanCmd = record.commandText.trim()
    if (cleanCmd.isEmpty()) return false
    val handled = executeInChatVoiceActionCommand(cleanCmd, _currentChatId.value)
    if (handled) {
        wakeWordManager.setStatusMessage("Re-triggered: \"$cleanCmd\"")
        return true
    }

    val rules = collectCombinedKeywordAndBookmarkRules()
    if (rules.isNotEmpty()) {
        val availableIds = allChats.value.map { it.id }.toSet().takeIf { it.isNotEmpty() }
        val eval = com.example.voice.KeywordDictionaryEngine.evaluateSpokenInput(
            spokenTranscript = cleanCmd,
            rules = rules,
            activeChatId = _currentChatId.value,
            availableChatIds = availableIds,
            stabilizationSource = com.example.voice.TranscriptStabilizationSource.FINAL_PACKET
        )
        val matchedRule = eval.matchedRule
        if (eval.outcome.isPositiveTrigger && matchedRule != null) {
            executeKeywordDictionaryActionImmediate(
                rule = matchedRule,
                spokenTranscript = cleanCmd,
                trailingPrompt = eval.trailingPrompt
            )
            wakeWordManager.setStatusMessage("Re-triggered keyword \"${matchedRule.keyword}\"")
            return true
        }
    }

    if (record.routeOrTarget.isNotBlank()) {
        val targetScreen = com.example.navigation.AppRouteRegistry.resolveRouteToScreen(
            rawRoute = record.routeOrTarget,
            activeChatId = _currentChatId.value
        )
        if (targetScreen != null) {
            navigateToScreen(targetScreen)
            if (targetScreen is com.example.Screen.Chat &&
                record.actionSummary.startsWith("Voice Prompt", ignoreCase = true)
            ) {
                sendMessage(
                    chatId = targetScreen.chatId,
                    text = cleanCmd,
                    triggeredByWakeWord = true
                )
            } else {
                com.example.analytics.WakeAndCommandAnalyticsManager.recordCommandExecution(
                    context = getApplication(),
                    commandText = cleanCmd,
                    actionSummary = "Re-triggered: ${record.actionSummary}",
                    routeOrTarget = record.routeOrTarget,
                    matchedWakePhrase = record.matchedWakePhrase,
                    success = true
                )
            }
            wakeWordManager.setStatusMessage("Re-triggered: \"$cleanCmd\"")
            return true
        }
    }

    com.example.analytics.WakeAndCommandAnalyticsManager.recordCommandExecution(
        context = getApplication(),
        commandText = cleanCmd,
        actionSummary = "Re-trigger no-op (unavailable target)",
        routeOrTarget = record.routeOrTarget,
        matchedWakePhrase = record.matchedWakePhrase,
        success = false
    )
    wakeWordManager.setStatusMessage("Target unavailable for \"$cleanCmd\"")
    return false
}

/**
 * Manually simulates a specific recorded [VoiceInteractionLogEntry] wake event from the
 * Wake Trigger Log screen so the user can test assistant routing, prompt dispatch, or vocal response.
 */
fun MainViewModel.retriggerWakeEventFromLog(
    entry: com.example.voice.VoiceInteractionLogEntry
): com.example.voice.WakeWordSimulationDiagnosticReport {
    val cleanPhrase = entry.detectedWakePhrase.trim().ifBlank {
        customWakeWordPhrase.value.ifBlank { "Hey Gemini" }
    }
    val followUp = entry.followUpQuery?.trim()?.takeIf { it.isNotBlank() }
    val activeChats = allChats.value.filter { !it.isDeleted }
    val targetChat = entry.targetChatId?.takeIf { it > 0L }?.let { tid ->
        activeChats.firstOrNull { it.id == tid }
    } ?: entry.targetChatTitle?.takeIf { it.isNotBlank() }?.let { title ->
        activeChats.firstOrNull { it.title.equals(title.trim(), ignoreCase = true) }
    }

    val report = com.example.voice.WakeWordVoiceService.simulateWakeWordDetectionFlow(
        context = getApplication(),
        wakePhraseOverride = cleanPhrase,
        simulatedFollowUpQuery = followUp,
        configuredWakeWords = allWakeWords.value,
        sensitivityOverride = _wakeWordSensitivity.value,
        dispatchToDetectionCallbacks = false
    )

    com.example.voice.WakeWordRoutingEngine.recordVoiceInteraction(
        context = getApplication(),
        detectedWakePhrase = cleanPhrase,
        rawTranscript = entry.rawTranscript.ifBlank { cleanPhrase },
        followUpQuery = followUp,
        confidenceScore = report.phraseSimilarityScore.coerceIn(0f, 1f),
        acousticRmsDb = report.computedRmsDb,
        routingOutcome = com.example.voice.VoiceRoutingOutcome.IN_MEMORY_SIMULATION,
        targetChatId = targetChat?.id ?: entry.targetChatId,
        targetChatTitle = targetChat?.title ?: entry.targetChatTitle,
        routingDetail = "Re-triggered from Wake Trigger Log: \"${entry.detectedWakePhrase}\""
    )

    if (followUp != null && targetChat != null) {
        handleIncomingBackgroundWakeIntent(
            matchedPhrase = cleanPhrase,
            explicitTargetChatId = targetChat.id,
            initialQuery = followUp,
            autoStartListening = false
        )
    } else {
        val targetLabel = targetChat?.title ?: entry.targetChatTitle?.takeIf { it.isNotBlank() } ?: "default assistant chat"
        val spokenTestReply = "Wake event re-triggered for $cleanPhrase, targeting $targetLabel."
        wakeWordManager.setStatusMessage(spokenTestReply)
        speakMessage(spokenTestReply)
    }

    com.example.analytics.WakeAndCommandAnalyticsManager.recordCommandExecution(
        context = getApplication(),
        commandText = entry.rawTranscript.ifBlank { cleanPhrase },
        actionSummary = "Re-triggered Wake Event",
        routeOrTarget = targetChat?.let { "chat/${it.id}" } ?: "",
        matchedWakePhrase = cleanPhrase,
        success = true
    )
    return report
}

fun MainViewModel.setSilentDebugOverlayEnabled(enabled: Boolean) {
    AppSettingsManager.setSilentDebugOverlayEnabled(getApplication(), enabled)
}

fun MainViewModel.setVoiceResponseDelayMs(delayMs: Long) {
    AppSettingsManager.setVoiceResponseDelayMs(getApplication(), delayMs)
}

fun MainViewModel.setChatResponseDazzlerHapticEnabled(enabled: Boolean) {
    AppSettingsManager.setChatResponseDazzlerHapticEnabled(getApplication(), enabled)
}

fun MainViewModel.toggleSpeechDebugHudExpanded() {
    _isSpeechDebugHudExpanded.update { !it }
}

fun MainViewModel.setSpeechDebugHudExpanded(expanded: Boolean) {
    _isSpeechDebugHudExpanded.value = expanded
}

fun MainViewModel.serializeDebugHudLogsForClipboard(): String {
    return buildString {
        appendLine(speechRecognitionCoordinator.serializeRecentTransitionsForClipboard())
        append(com.example.util.LatencyTelemetryTracker.buildClipboardSummary())
    }.trimEnd()
}

fun MainViewModel.buildFormattedSpeechDebugHudCopyText(): String {
    return serializeDebugHudLogsForClipboard()
}

/**
 * Asynchronously snapshots the Debug HUD logs on [Dispatchers.Default] and copies them to the
 * system clipboard on [Dispatchers.Main] with IPC size capping.
 */
fun MainViewModel.copyDebugHudLogsToClipboard(
    context: android.content.Context = getApplication(),
    onComplete: ((String) -> Unit)? = null
) {
    viewModelScope.launch(Dispatchers.Default) {
        val reportText = serializeDebugHudLogsForClipboard()
            .take(com.example.voice.SpeechRecognitionCoordinator.MAX_CLIPBOARD_CHARS)
        withContext(Dispatchers.Main) {
            try {
                val copied = com.example.util.ClipboardHelper.copyPlainText(
                    context = context,
                    label = "GeminiWake Diagnostics",
                    text = reportText,
                    toastMessage = "Copied SpeechRecognition Debug HUD logs to clipboard"
                )
                if (copied) {
                    onComplete?.invoke(reportText)
                }
            } catch (e: Exception) {
                android.util.Log.e("DebugHUD", "Clipboard copy failed", e)
            }
        }
    }
}

fun MainViewModel.clearDiagnosticTraceLogs() {
    speechRecognitionCoordinator.clearTraceHistory()
    wakeWordManager.clearWakeWordLogs()
}

fun MainViewModel.toggleDiagnosticSpeechRecognizer(): Boolean {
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

fun MainViewModel.simulateDiagnosticWakeWordEvent(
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

fun MainViewModel.resetDiagnosticAudioMutexLocks() {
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

fun MainViewModel.buildDiagnosticReportString(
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
    val unifiedFocusHeld = hasExclusiveAudioFocus.value ||
        wakeWordManager.hasAudioFocus.value ||
        com.example.voice.WakeWordVoiceService.hasExclusiveAudioFocus.value ||
        com.example.voice.AudioStateMediator.hasPassiveOrActiveAudioFocus.value
    val unifiedWakeListening = isPassiveEngineActivelyListening.value || wakeWordManager.isListening.value
    val micOwnerLabel = com.example.voice.AudioStateMediator.micOwner.value.label
    return buildString {
        appendLine("=== GEMINI WAKE SPEECHRECOGNIZER & MUTEX DIAGNOSTIC REPORT ===")
        appendLine("Generated: ${sdf.format(java.util.Date(System.currentTimeMillis()))}")
        appendLine("Recognizer Listening: ${snap.isListening} | WakeManager Listening: $unifiedWakeListening | Mic Owner: $micOwnerLabel")
        appendLine("Session State: ${snap.voiceSessionState.name} | Intentionally Paused: ${snap.isIntentionallyPaused}")
        appendLine("Processing Mutex: ${snap.isProcessing} | Sleep Mode: ${snap.isAsleep || _isSleepMode.value}")
        appendLine("In-Chat Dictation: ${snap.isInChatDictationMode} | Voice Nav Mutex Locked: ${_isNavigatingViaVoiceCommand.value}")
        appendLine("Exclusive Audio Focus: $unifiedFocusHeld | Hands-Free Mode: ${_isHandsFreeActive.value}")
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

fun MainViewModel.buildDiagnosticReportText(): String {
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
fun MainViewModel.copyDiagnosticReportToClipboard(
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
                val copied = com.example.util.ClipboardHelper.copyPlainText(
                    context = context,
                    label = "GeminiWake Diagnostics",
                    text = reportText,
                    toastMessage = "Diagnostic report copied to clipboard!"
                )
                if (copied) {
                    onComplete?.invoke(reportText)
                }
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
fun MainViewModel.buildGeneralSessionLogFile(): String {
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
        val unifiedFocusHeld = hasExclusiveAudioFocus.value ||
            wakeWordManager.hasAudioFocus.value ||
            com.example.voice.WakeWordVoiceService.hasExclusiveAudioFocus.value ||
            com.example.voice.AudioStateMediator.hasPassiveOrActiveAudioFocus.value
        val unifiedWakeListening = isPassiveEngineActivelyListening.value || wakeWordManager.isListening.value
        val micOwnerLabel = com.example.voice.AudioStateMediator.micOwner.value.label
        appendLine("Exclusive Audio Focus Held:    $unifiedFocusHeld | Window Focus: ${_hasWindowFocus.value} | Mic Owner: $micOwnerLabel")
        val engineListening = snap.isListening ||
            unifiedWakeListening ||
            com.example.voice.WakeWordVoiceService.isServiceSpeechRecognizerListening.value ||
            com.example.voice.WakeWordVoiceService.isMicrophoneInitialized.value
        val effectiveRadarActive = _isHandsFreeActive.value && !_isSleepMode.value && engineListening
        val radarStateLabel = when {
            effectiveRadarActive -> "ACTIVE"
            _isHandsFreeActive.value && !_isSleepMode.value -> "RECONNECTING_OR_PAUSED"
            else -> "OFF"
        }
        appendLine("Hands-Free Radar Active:       $effectiveRadarActive (Toggle=${_isHandsFreeActive.value}, State=$radarStateLabel) | Sleep Mode: ${_isSleepMode.value} (${_sleepModeReason.value.ifBlank { "Awake" }})")
        appendLine("Recognizer Listening:          ${snap.isListening} | WakeManager Listening: $unifiedWakeListening | Mic Owner: $micOwnerLabel")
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
fun MainViewModel.createAndCopyGeneralLogFileToClipboard(context: android.content.Context = getApplication()): String {
    val logContent = buildGeneralSessionLogFile()
    com.example.util.ClipboardHelper.copyPlainText(
        context = context,
        label = "Gemini Wake General Session Log",
        text = logContent
    )
    speechRecognitionCoordinator.recordTrace(
        stage = "GENERAL_LOG_FILE_CREATED",
        details = "Copied session general diagnostic log (${logContent.length} chars) to clipboard"
    )
    return logContent
}

fun MainViewModel.setChatPriorityLevel(chatId: Long, priority: com.example.util.ChatPriorityLevel) {
    AppSettingsManager.setChatPriorityLevel(getApplication(), chatId, priority)
}

fun MainViewModel.cycleChatPriorityLevel(chatId: Long): com.example.util.ChatPriorityLevel {
    val current = chatPriorityMap.value[chatId] ?: com.example.util.ChatPriorityLevel.NORMAL
    val next = current.nextCycledTier()
    setChatPriorityLevel(chatId, next)
    return next
}

fun MainViewModel.moveChatImportanceOrder(chatId: Long, currentOrderedChatIds: List<Long>, moveUp: Boolean) {
    AppSettingsManager.moveChatImportanceOrder(
        context = getApplication(),
        chatId = chatId,
        currentOrderedChatIds = currentOrderedChatIds,
        moveUp = moveUp
    )
}

fun MainViewModel.setQuietModeEnabled(enabled: Boolean): Boolean {
    val updated = AppSettingsManager.setQuietModeEnabled(getApplication(), enabled)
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

fun MainViewModel.toggleQuietMode(): Boolean {
    return setQuietModeEnabled(!quietModeEnabled.value)
}

fun MainViewModel.setContextTriggerRule(
    contextType: com.example.util.ContextTriggerType,
    targetChatId: Long,
    autoOpenDirectly: Boolean = false,
    isEnabled: Boolean = true
) {
    AppSettingsManager.setContextTriggerRule(
        context = getApplication(),
        contextType = contextType,
        targetChatId = targetChatId,
        autoOpenDirectly = autoOpenDirectly,
        isEnabled = isEnabled
    )
}

fun MainViewModel.removeContextTriggerRule(contextType: com.example.util.ContextTriggerType) {
    AppSettingsManager.removeContextTriggerRule(getApplication(), contextType)
}

fun MainViewModel.setWakeWordAction(phrase: String, actionType: com.example.util.WakeWordActionType) {
    AppSettingsManager.setWakeWordAction(getApplication(), phrase, actionType)
}

fun MainViewModel.updateWakeWordActionAndPrompt(
    wakeWordId: Long,
    phrase: String,
    actionType: com.example.util.WakeWordActionType,
    newChatTitle: String? = null,
    starterPrompt: String? = null
) {
    AppSettingsManager.setWakeWordAction(getApplication(), phrase, actionType)
    AppSettingsManager.setWakeWordStarterPrompt(
        context = getApplication(),
        phrase = phrase,
        starterPrompt = starterPrompt,
        newChatTitle = newChatTitle
    )
    if (wakeWordId > 0L) {
        val encodedMeta = AppSettingsManager.encodeWakeWordActionMetadata(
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

fun MainViewModel.setCategoryWakeWord(category: String, wakePhrase: String?) {
    AppSettingsManager.setCategoryWakeWord(getApplication(), category, wakePhrase)
}

fun MainViewModel.setChatProfileAvatar(chatId: Long, avatarPresetOrUri: String?) {
    AppSettingsManager.setChatProfileAvatar(getApplication(), chatId, avatarPresetOrUri)
}

fun MainViewModel.setChatInitialPrompt(chatId: Long, initialPrompt: String?) {
    AppSettingsManager.setChatInitialPrompt(getApplication(), chatId, initialPrompt)
}

fun MainViewModel.openChatAtMessage(chatId: Long, messageId: Long) {
    if (chatId <= 0L) return
    selectChat(chatId)
    _highlightedSearchMessageId.value = messageId.takeIf { it > 0L }
    navigateToScreen(com.example.Screen.ChatDetail(chatId))
    if (messageId > 0L) {
        viewModelScope.launch(Dispatchers.IO) {
            val targetMsg = runCatching { messageRepository.getMessageByIdSync(messageId) }.getOrNull()
                ?.takeIf { !it.isDeleted && it.chatId == chatId && it.hasPersistableContent }
            if (targetMsg == null) {
                withContext(Dispatchers.Main.immediate) {
                    _highlightedSearchMessageId.value = null
                    voiceSettingsRepository.refreshOrphanedStatus(AppSettingsManager.pinnedMessageIds.value)
                    wakeWordManager.setStatusMessage("Bookmarked turn is no longer available in this conversation")
                }
                return@launch
            }
            val hydrated = repository.getMessagesHydratedThroughMessage(chatId, messageId)
            if (hydrated.isNotEmpty()) {
                bufferManager.injectHydratedMessagesForJump(chatId, hydrated)
            }
        }
    }
}

fun MainViewModel.clearHighlightedSearchMessage() {
    _highlightedSearchMessageId.value = null
}

suspend fun MainViewModel.searchHistoryMessages(
    query: String,
    senderFilter: String = "ALL"
): List<ChatMessage> {
    return repository.searchHistoryMessages(query = query, senderFilter = senderFilter)
}

fun MainViewModel.setActiveLocationProfile(profile: com.example.util.ContextLocationProfile) {
    AppSettingsManager.setActiveLocationProfile(getApplication(), profile)
}

fun MainViewModel.resolveCurrentLocationContext(nowMillis: Long = System.currentTimeMillis()): com.example.util.ResolvedLocationContext {
    return AppSettingsManager.resolveCurrentLocationContext(getApplication(), nowMillis)
}

fun MainViewModel.refreshBatteryDrainEstimate(
    batteryPercentOverride: Int? = null,
    measuredCurrentMaOverride: Float? = null
): com.example.util.BatteryDrainEstimate {
    val estimate = AppSettingsManager.calculateEstimatedBatteryRemaining(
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
fun MainViewModel.setLowPowerModeEnabled(enabled: Boolean) {
    AppSettingsManager.setLowPowerModeEnabled(getApplication(), enabled)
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
 * Simulates the wake word detection flow from the Settings screen to verify the microphone
 * pre-roll pipeline, phrase matching, and synchronous microphone handoff without speaking out loud.
 */
fun MainViewModel.simulateWakeWordDetectionDiagnostic(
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

fun MainViewModel.setAutoStopLimit(seconds: Int) {
    _autoStopLimitSec.value = seconds.coerceAtLeast(0)
    appPrefs.edit().putInt("auto_stop_limit_sec", _autoStopLimitSec.value).apply()
}

fun MainViewModel.setMasterVolume(volume: Float) {
    val clamped = volume.coerceIn(0f, 1f)
    _masterVolume.value = clamped
    appPrefs.edit().putFloat("master_volume", clamped).apply()
    snippetPlayer.setVolume(clamped)
}

fun MainViewModel.setAssistantVoiceEnabled(enabled: Boolean) {
    _isAutoSpeakEnabled.value = enabled
    appPrefs.edit()
        .putBoolean("assistant_voice_enabled", enabled)
        .putBoolean("auto_speak_enabled", enabled)
        .apply()
    AppSettingsManager.setAssistantVoiceEnabled(getApplication(), enabled)
    com.example.util.LocalSettingsAndVoiceStore.updateAndPersist(getApplication()) { state ->
        state.copy(isTtsEnabled = enabled)
    }
}

fun MainViewModel.setAssistantVoiceVolume(volume: Float) {
    val clamped = volume.coerceIn(0f, 1f)
    _assistantVoiceVolume.value = clamped
    appPrefs.edit().putFloat("assistant_voice_volume", clamped).apply()
    AppSettingsManager.setAssistantVoiceVolume(getApplication(), clamped)
    streamingVoicePlayer.setVolume(clamped)
    if (isTextToSpeechManagerInitialized) {
        textToSpeechManager.setVolume(clamped)
    }
}

fun MainViewModel.refreshNetworkStatus() {
    networkStatusTracker.refresh()
}

fun MainViewModel.submitWebSearchOrUrl(input: String): WebLinkHistoryEntry? {
    val entry = webLinkHistoryManager.recordSearchOrUrl(input)
    if (entry != null) {
        stageChatAndUrlPassively(stagedUrl = entry.url)
    }
    return entry
}

fun MainViewModel.recordChatLinkOpened(url: String, label: String? = null, chatTitle: String? = null): WebLinkHistoryEntry? {
    val entry = webLinkHistoryManager.recordChatLink(url, label, chatTitle)
    if (entry != null) {
        stageChatAndUrlPassively(stagedUrl = entry.url)
    }
    return entry
}

fun MainViewModel.recordIncomingExternalLink(url: String): WebLinkHistoryEntry? {
    val entry = webLinkHistoryManager.recordIncomingExternalLink(url)
    if (entry != null) {
        stageChatAndUrlPassively(stagedUrl = entry.url)
    }
    return entry
}

fun MainViewModel.deleteWebHistoryEntry(id: String) {
    webLinkHistoryManager.deleteEntry(id)
}

fun MainViewModel.clearAllWebHistory() {
    webLinkHistoryManager.clearAllHistory()
}

fun MainViewModel.recordVoiceCommand(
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

fun MainViewModel.deleteVoiceCommandEntry(id: String) {
    webLinkHistoryManager.deleteVoiceCommandEntry(id)
}

fun MainViewModel.clearAllVoiceCommandHistory() {
    webLinkHistoryManager.clearAllVoiceCommandHistory()
}

/**
 * Purges or repairs any corrupted JSON entries in web/voice history, chat disk caches,
 * and legacy audio placeholder rows in Room.
 */
fun MainViewModel.clearCorruptedHistory(): Int {
    val repairedWebAndVoice = webLinkHistoryManager.repairOrClearCorruptedHistory()
    val repairedDiskCaches = bufferManager.repairOrClearCorruptedDiskCaches()
    viewModelScope.launch(Dispatchers.IO) {
        repository.pruneLegacyAudioPlaceholders()
    }
    return repairedWebAndVoice + repairedDiskCaches
}

fun MainViewModel.setNotifyActiveChatReplies(enabled: Boolean) {
    _notifyActiveChatReplies.value = enabled
    appPrefs.edit().putBoolean("notify_active_chat_replies", enabled).apply()
}

fun MainViewModel.resetPermissionsState() {
    val nextCount = _permissionsResetCount.value + 1
    _permissionsResetCount.value = nextCount
    _permissionRationaleEnabled.value = true
    appPrefs.edit()
        .putBoolean("permission_rationale_enabled", true)
        .putInt("permissions_reset_count", nextCount)
        .apply()
}

/**
 * Returns true when the active foreground screen must not be interrupted
 * by automatic ambient wake-word navigation.
 */
fun MainViewModel.isWakeAutoNavigationBlockedOnCurrentScreen(): Boolean {
    return !com.example.navigation.AppRouteRegistry.allowsAutomaticWakeChatJump(_currentScreen.value)
}

fun MainViewModel.restoreActiveChatFromSavedStateIfPresent(): Boolean {
    val current = _currentScreen.value
    if (current is com.example.Screen.Chat && current.chatId > 0L) {
        // Foreground preservation: chat is already open in the foreground; suppress redundant navigation
        return true
    }
    if (current !is com.example.Screen.Home) {
        // Never override explicit secondary screens (Settings, WakeWordSettings, History, Voice Studio, etc.) on window focus gain
        return false
    }
    val persistedChatId = savedStateHandle.get<Long>(MainViewModel.KEY_SAVED_ACTIVE_CHAT_ID)?.takeIf { it > 0L }
        ?: return false
    if (_currentChatId.value != persistedChatId) {
        selectChat(persistedChatId)
    }
    navigateToScreen(com.example.Screen.ChatDetail(persistedChatId))
    savedStateHandle[MainViewModel.KEY_SAVED_ACTIVE_CHAT_ID] = persistedChatId
    return true
}

fun MainViewModel.setRequestedSettingsTab(tab: com.example.ui.components.SettingsSectionTab) {
    _requestedSettingsTab.value = tab
}

fun MainViewModel.navigateToSettingsTab(tab: com.example.ui.components.SettingsSectionTab) {
    _requestedSettingsTab.value = tab
    navigateToScreen(com.example.Screen.Settings)
}

fun MainViewModel.navigateToScreen(screen: com.example.Screen) {
    val previous = _currentScreen.value
    // Universal drawer dismissal & transient banner hygiene on any screen transition
    com.example.ui.components.GlobalDrawerController.closeLeftNavDrawer()
    com.example.ui.components.GlobalDrawerController.closeRightQuickActionDrawer()
    _isChatOptionsDrawerOpen.value = false
    if (screen !is com.example.Screen.Home && screen !is com.example.Screen.Chat) {
        _triggerBanner.value = null
    }
    if (screen is com.example.Screen.CloudBackupVault && previous !is com.example.Screen.CloudBackupVault) {
        rehydrateAuthSessionNonDestructively()
    }

    navigationBackStack = navigationBackStack.navigateTo(screen)
    applyCommittedNavigationScreen(previous = previous, target = navigationBackStack.current)
}

internal fun MainViewModel.applyCommittedNavigationScreen(
    previous: com.example.Screen,
    target: com.example.Screen
) {
    _currentScreen.value = target
    when (target) {
        is com.example.Screen.Chat -> {
            if (target.chatId > 0L) {
                savedStateHandle[MainViewModel.KEY_SAVED_ACTIVE_CHAT_ID] = target.chatId
            }
            if (shouldMaintainContinuousChatDictation() &&
                !_isWakeHandoffInProgress.value &&
                !speechRecognitionCoordinator.hasPendingWakeHandoffSettle
            ) {
                rearmHandsFreeListeningIfEligible(reason = "navigate_to_chat_hands_free")
            }
        }
        is com.example.Screen.Home -> {
            savedStateHandle[MainViewModel.KEY_SAVED_ACTIVE_CHAT_ID] = null
            appPrefs.edit().remove(MainViewModel.KEY_PERSISTED_ACTIVE_CHAT_ID).apply()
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

fun MainViewModel.popBackStack(
    fallbackScreen: com.example.Screen = com.example.Screen.Home
): com.example.Screen {
    val previous = _currentScreen.value
    com.example.ui.components.GlobalDrawerController.closeLeftNavDrawer()
    com.example.ui.components.GlobalDrawerController.closeRightQuickActionDrawer()
    _isChatOptionsDrawerOpen.value = false
    val (nextStack, destination) = navigationBackStack.popBackStack(
        activeChatId = _currentChatId.value,
        fallbackScreen = fallbackScreen
    )
    navigationBackStack = nextStack
    applyCommittedNavigationScreen(previous = previous, target = destination)
    return destination
}

internal fun MainViewModel.resolveFallbackChatOrHomeScreen(savedPrev: com.example.Screen?): com.example.Screen {
    return when (savedPrev) {
        is com.example.Screen.Chat -> {
            val validChatId = savedPrev.chatId.takeIf { it > 0L }
                ?: _currentChatId.value?.takeIf { it > 0L }
            if (validChatId != null) com.example.Screen.ChatDetail(validChatId) else com.example.Screen.Home
        }
        is com.example.Screen.Home -> com.example.Screen.Home
        else -> {
            val activeId = savedStateHandle.get<Long>(MainViewModel.KEY_SAVED_ACTIVE_CHAT_ID)?.takeIf { it > 0L }
            if (activeId != null) com.example.Screen.ChatDetail(activeId) else com.example.Screen.Home
        }
    }
}

fun MainViewModel.navigateBackFromSettings(): com.example.Screen = popBackStack(com.example.Screen.Home)

fun MainViewModel.navigateBackFromWakeWordSettings(): com.example.Screen = popBackStack(com.example.Screen.Home)

fun MainViewModel.navigateBackFromWakeWordStudio(): com.example.Screen = popBackStack(com.example.Screen.WakeWordSettings)

fun MainViewModel.navigateBackFromWakeWordCalibration(): com.example.Screen = popBackStack(com.example.Screen.WakeWordSettings)

fun MainViewModel.navigateBackFromNeuralVoicesSettings(): com.example.Screen = popBackStack(com.example.Screen.Settings)

fun MainViewModel.navigateBackFromCustomDictationSettings(): com.example.Screen = popBackStack(com.example.Screen.Settings)

fun MainViewModel.navigateBackFromVoiceBookmarksSettings(): com.example.Screen = popBackStack(com.example.Screen.Settings)

fun MainViewModel.openRedditPostStudio() {
    navigateToScreen(com.example.Screen.RedditPostStudio)
}

fun MainViewModel.navigateBackFromRedditStudio(): com.example.Screen = popBackStack(com.example.Screen.Home)

fun MainViewModel.openRedditWatchedPosts() {
    navigateToScreen(com.example.Screen.RedditWatchedPosts)
}

fun MainViewModel.navigateBackFromRedditWatcher(): com.example.Screen = popBackStack(com.example.Screen.RedditPostStudio)

fun MainViewModel.navigateBackFromHapticManager(): com.example.Screen = popBackStack(com.example.Screen.Settings)

fun MainViewModel.navigateBackFromGeneralHapticElements(): com.example.Screen = popBackStack(com.example.Screen.HapticManager)

fun MainViewModel.navigateBackFromAdaptiveHapticCalibration(): com.example.Screen = popBackStack(com.example.Screen.Settings)

fun MainViewModel.navigateBackFromAnalyticsDashboard(): com.example.Screen = popBackStack(com.example.Screen.Home)

fun MainViewModel.setDefaultPersistenceEnabled(enabled: Boolean) {
    _defaultPersistenceEnabled.value = enabled
    appPrefs.edit().putBoolean("default_persistence", enabled).apply()
}

fun MainViewModel.setPreserveCacheAcrossSessions(enabled: Boolean) {
    _preserveCacheAcrossSessions.value = enabled
    appPrefs.edit().putBoolean("preserve_cache_across_sessions", enabled).apply()
}

fun MainViewModel.setHeartbeatPingOnlyMode(enabled: Boolean) {
    _heartbeatPingOnlyMode.value = enabled
    appPrefs.edit().putBoolean("heartbeat_ping_only_mode", enabled).apply()
}

fun MainViewModel.onWindowFocusChanged(hasFocus: Boolean) {
    _hasWindowFocus.value = hasFocus
    if (!hasFocus) {
        return
    }
    // Preserve ChatDetail navigation state across window re-focus via in-memory SavedStateHandle["activeChatId"] only
    val persistedChatId = savedStateHandle.get<Long>(MainViewModel.SAVED_STATE_KEY_ACTIVE_CHAT_ID)?.takeIf { it > 0L }
        ?: _currentChatId.value?.takeIf { it > 0L }
    if (persistedChatId != null && _currentScreen.value is com.example.Screen.Home) {
        openChat(persistedChatId)
    }
    com.example.voice.WakeWordVoiceService.cancelWakeWordReadyCueNotification(getApplication())
    syncClipboardNow("window_focus_gained")
}

/**
 * Invoked from `MainActivity.onPause()`. Preserves `_isHandsFreeActive` (`TRUE`) and active mic
 * session so UI navigation, drawers, or focus shifts never cancel or tear down audio capture.
 */
fun MainViewModel.onAppPaused() {
    isActivityResumed = false
    if (isProximityGestureControllerInitialized) {
        proximityGestureController.stopMonitoring()
    }
    if (_isHandsFreeActive.value &&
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

fun MainViewModel.onAppBackgrounded() {
    isActivityResumed = false
    isAppInForeground = false
    if (isProximityGestureControllerInitialized) {
        proximityGestureController.stopMonitoring()
    }
    com.example.voice.WakeWordVoiceService.isMainActivityInForeground = false
    com.example.voice.WakeWordVoiceService.isForegroundHandsFreeClientActive = false
    com.example.voice.WakeWordVoiceService.setAppInBackground(true)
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

fun MainViewModel.onAppForegrounded() {
    isAppInForeground = true
    com.example.voice.WakeWordVoiceService.isMainActivityInForeground = true
    com.example.voice.WakeWordVoiceService.setAppInBackground(false)
    _hasWindowFocus.value = true
    val persistedChatId = savedStateHandle.get<Long>(MainViewModel.SAVED_STATE_KEY_ACTIVE_CHAT_ID)?.takeIf { it > 0L }
        ?: _currentChatId.value?.takeIf { it > 0L }
    if (persistedChatId != null && _currentScreen.value is com.example.Screen.Home) {
        openChat(persistedChatId)
    }
    syncClipboardNow("app_foregrounded")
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

fun MainViewModel.scheduleChatTimerAlarm(chatId: Long, delaySeconds: Long, chatTitle: String, alarmMessage: String? = null) {
    com.example.heartbeat.HeartbeatAlarmReceiver.scheduleChatTimerAlarm(
        context = getApplication(),
        chatId = chatId,
        chatTitle = chatTitle,
        delaySeconds = delaySeconds,
        alarmMessage = alarmMessage
    )
}

fun MainViewModel.cancelChatTimerAlarm(chatId: Long) {
    com.example.heartbeat.HeartbeatAlarmReceiver.cancelChatTimerAlarm(getApplication(), chatId)
}

internal fun MainViewModel.startTickerIfNeeded() {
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
fun MainViewModel.toggleOpenChatTimer() {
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
fun MainViewModel.resetOpenChatTimer() {
    _openChatTimerSeconds.value = 0L
    _currentChatId.value?.let { id ->
        _liveTrackedSeconds.update { it + (id to 0L) }
    }
}

/**
 * Toggles the Usage Limits vs Cache Bars comparison UI element.
 */
fun MainViewModel.toggleUsageLimitsComparison(enabled: Boolean? = null) {
    _showUsageLimitsComparison.value = enabled ?: !_showUsageLimitsComparison.value
}

/**
 * Toggles stopwatch timer for the specified chat ON or OFF.
 */
fun MainViewModel.toggleChatTimer(chatId: Long) {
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
fun MainViewModel.resetChatTimer(chatId: Long) {
    _liveTrackedSeconds.update { it + (chatId to 0L) }
    viewModelScope.launch {
        repository.updateTrackedSeconds(chatId, 0L)
    }
}

fun MainViewModel.cleanShutdown(activity: android.app.Activity?) {
    try {
        runCatching { savedStateHandle[MainViewModel.KEY_SAVED_ACTIVE_CHAT_ID] = null }
        runCatching { appPrefs.edit().remove(MainViewModel.KEY_PERSISTED_ACTIVE_CHAT_ID).apply() }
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
        com.example.voice.WakeWordVoiceService.onDeepLinkOrThreeWordRouteCallback = null
        com.example.voice.WakeWordVoiceService.onPersonaWakeTriggeredCallback = null
        com.example.voice.WakeWordVoiceService.onHardwareShortcutVoiceCaptureRequested = null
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

fun MainViewModel.updateHomeSearchQuery(query: String) {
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

fun MainViewModel.recordSearchQuery(query: String) {
    val clean = query.trim()
    if (clean.length >= 2) {
        AppSettingsManager.addSearchHistoryQuery(getApplication(), clean)
    }
}

fun MainViewModel.recordSearchQueryToHistory(query: String) = recordSearchQuery(query)

fun MainViewModel.selectSearchHistoryQuery(query: String) {
    val clean = query.trim()
    updateHomeSearchQuery(clean)
    recordSearchQuery(clean)
}

fun MainViewModel.removeSearchHistoryItem(query: String) {
    AppSettingsManager.removeSearchHistoryQuery(getApplication(), query)
}

fun MainViewModel.removeSearchHistoryQuery(query: String) = removeSearchHistoryItem(query)

fun MainViewModel.clearSearchHistory() {
    AppSettingsManager.clearSearchHistory(getApplication())
}

fun MainViewModel.openOrLaunchPersonaProfile(
    profile: com.example.voice.AiPersonaWakeProfile,
    autoStartDictation: Boolean = false
) {
    com.example.voice.UnifiedNeuralVoiceConversionEngine.init(getApplication())
    com.example.voice.UnifiedNeuralVoiceConversionEngine.updateProfile(getApplication()) { current ->
        current.copy(
            timbrePreset = profile.timbrePreset,
            orionVoicePersona = profile.orionVoicePersona.ifBlank { current.orionVoicePersona },
            basePitch = com.example.voice.NeuralVoiceBounds.clampPitch(profile.pitch),
            baseSpeechRate = com.example.voice.NeuralVoiceBounds.clampSpeechRate(profile.speechRate)
        )
    }

    val personaMarker = "[persona:${profile.personaKey}]"
    val existingChat = allChats.value.firstOrNull { chat ->
        !chat.isDeleted && (
            chat.systemInstruction.contains(personaMarker, ignoreCase = true) ||
                chat.title.equals(profile.personaTitle, ignoreCase = true)
            )
    }
    if (existingChat != null) {
        openChat(existingChat.id)
        if (autoStartDictation && !_isInChatDictationActive.value) {
            viewModelScope.launch(Dispatchers.Main.immediate) {
                kotlinx.coroutines.delay(180L)
                onUserTappedInChatMicButton()
            }
        }
        return
    }

    val newSession = com.example.data.model.ChatSession(
        title = profile.personaTitle.ifBlank { "AI Persona" },
        systemInstruction = "${profile.systemInstruction.trim()}\n$personaMarker".trim(),
        wakeWord = "",
        isPersistent = true
    )
    saveChat(newSession) { createdId ->
        if (createdId > 0L) {
            openChat(createdId)
            if (autoStartDictation && !_isInChatDictationActive.value) {
                viewModelScope.launch(Dispatchers.Main.immediate) {
                    kotlinx.coroutines.delay(180L)
                    onUserTappedInChatMicButton()
                }
            }
        }
    }
}

fun MainViewModel.executeThreeWordVoiceRoute(
    route: com.example.voice.VoiceStudioThreeWordRoute,
    onOpenExternalHttps: (String) -> Unit = {}
) {
    when (route.targetType) {
        com.example.voice.VoiceStudioTargetType.SAVED_CHAT_THREAD -> {
            val chatId = route.targetChatId ?: 0L
            if (chatId > 0L) {
                openChat(chatId)
            } else {
                allChats.value.firstOrNull { !it.isDeleted }?.id?.let { openChat(it) }
            }
        }
        com.example.voice.VoiceStudioTargetType.PINNED_CHAT_TURN -> {
            val chatId = route.targetChatId ?: 0L
            val turnId = route.targetTurnId ?: 0L
            when {
                chatId > 0L && turnId > 0L -> openChatAtMessage(chatId, turnId)
                chatId > 0L -> openChat(chatId)
                else -> allChats.value.firstOrNull { !it.isDeleted }?.id?.let { openChat(it) }
            }
        }
        com.example.voice.VoiceStudioTargetType.AI_PERSONA_CHAT -> {
            val existingProfile = com.example.voice.VoiceStudioRouteEngine.findPersonaByKey(route.personaKey)
            val resolvedProfile = existingProfile ?: com.example.voice.AiPersonaWakeProfile(
                wakePhrase = route.normalizedThreeWordPhrase,
                personaKey = route.personaKey.ifBlank { "custom_persona" },
                personaTitle = route.personaName.ifBlank { route.label },
                systemInstruction = route.personaSystemPrompt.ifBlank { "Persona: ${route.label}" },
                orionVoicePersona = route.personaVoiceName,
                pitch = route.personaPitch,
                speechRate = route.personaSpeechRate
            )
            openOrLaunchPersonaProfile(resolvedProfile)
        }
        com.example.voice.VoiceStudioTargetType.HTTPS_WEBLINK -> {
            val safeUrl = com.example.navigation.GemiDeepLinkRouter.normalizeHttpsWeblinkOrNull(route.httpsWeblink)
            if (safeUrl != null) {
                com.example.voice.SafeTriggerIntentDispatcher.launchHttpsWeblink(
                    context = getApplication(),
                    rawUrl = safeUrl,
                    label = route.label,
                    allowNotificationFallback = true
                )
                onOpenExternalHttps(safeUrl)
            } else {
                wakeWordManager.setStatusMessage("Blocked non-HTTPS or malformed weblink.")
            }
        }
        com.example.voice.VoiceStudioTargetType.EXTERNAL_APP -> {
            val appIntent = com.example.voice.SafeTriggerIntentDispatcher.buildExternalAppIntent(
                context = getApplication(),
                mode = route.appTargetMode,
                commonPreset = route.appCommonIntent,
                packageName = route.appPackageName,
                shortcutUri = route.appShortcutUri
            )
            if (appIntent != null) {
                com.example.voice.SafeTriggerIntentDispatcher.launchExternalIntentSafely(
                    context = getApplication(),
                    intent = appIntent,
                    displayTitle = route.label.ifBlank { "Open External App" },
                    displayBody = "Triggered by \"${route.normalizedThreeWordPhrase}\"",
                    allowNotificationFallback = true
                )
            } else {
                wakeWordManager.setStatusMessage("External app trigger is missing a valid package or intent.")
            }
        }
    }
}

fun MainViewModel.executeGemiDeepLinkTarget(
    target: com.example.navigation.GemiDeepLinkTarget,
    onOpenExternalHttps: (String) -> Unit = {}
) {
    when (target) {
        is com.example.navigation.GemiDeepLinkTarget.OpenChat -> {
            val turnId = target.turnId
            if (turnId != null && turnId > 0L) {
                openChatAtMessage(target.chatId, turnId)
            } else {
                openChat(target.chatId)
            }
            if (target.autoDictate && !_isInChatDictationActive.value) {
                viewModelScope.launch(Dispatchers.Main.immediate) {
                    kotlinx.coroutines.delay(180L)
                    onUserTappedInChatMicButton()
                }
            }
        }
        is com.example.navigation.GemiDeepLinkTarget.OpenPersona -> {
            com.example.voice.VoiceStudioRouteEngine.init(getApplication())
            val found = com.example.voice.VoiceStudioRouteEngine.findPersonaByKey(target.personaKey)
            val fallbackTitle = target.personaKey.split('_', '-')
                .filter { it.isNotBlank() }
                .joinToString(" ") { part -> part.replaceFirstChar { it.uppercase() } }
                .ifBlank { "AI Persona" }
            val profile = found ?: com.example.voice.AiPersonaWakeProfile(
                wakePhrase = "hey ${target.personaKey}",
                personaKey = target.personaKey,
                personaTitle = fallbackTitle,
                systemInstruction = "Act as specialized assistant persona: $fallbackTitle."
            )
            openOrLaunchPersonaProfile(profile, autoStartDictation = target.autoDictate)
        }
        is com.example.navigation.GemiDeepLinkTarget.ReplayVoiceTrigger -> {
            com.example.voice.VoiceStudioRouteEngine.init(getApplication())
            val route = com.example.voice.VoiceStudioRouteEngine.matchThreeWordRoute(
                rawTranscript = target.normalizedPhrase,
                confidenceScore = 1.0f,
                consumeCooldown = false
            )?.route
            if (route != null) {
                executeThreeWordVoiceRoute(route, onOpenExternalHttps = onOpenExternalHttps)
            } else {
                wakeWordManager.setStatusMessage("No active 3-word route found for \"${target.normalizedPhrase}\".")
            }
        }
        is com.example.navigation.GemiDeepLinkTarget.Invalid -> {
            wakeWordManager.setStatusMessage("Ignored unsafe deep link: ${target.reason}")
        }
    }
}

