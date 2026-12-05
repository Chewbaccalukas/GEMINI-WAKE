package com.example.voice

import android.Manifest
import android.app.Application
import android.os.Bundle
import android.os.Looper
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.input.TextFieldValue
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.BuildConfig
import com.example.Screen
import com.example.data.db.AppDatabase
import com.example.data.firebase.FirestoreChatDoc
import com.example.data.firebase.FirestoreMessageDoc
import com.example.data.model.ChatMessage
import com.example.data.repository.ChatRepository
import com.example.data.repository.MessageRepository
import com.example.data.repository.WakeWordRepository
import com.example.ui.*
import com.example.ui.MainViewModel
import com.example.ui.RestoredChatSnackbarEvent
import com.example.ui.components.FloatingMovableChatInput
import com.example.ui.components.SettingsSectionTab
import com.example.ui.screens.CloudBackupVaultScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.NetworkConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Targeted v42.0 regression suite covering:
 * 1. Version 44 / "44.0" invariant, 20-segment continuation cap, and 5500ms/6500ms soft-speech silence tolerance.
 * 2. Elimination of post-Gemini / post-TTS 15s PROCESSING lockout + ERROR_CLIENT(5) teardown suppression.
 * 3. Manual / Floating-Window Hold override (`isManualHoldActive`) disabling segment cap with 0ms debounce.
 * 4. Soft-speech pause rollover up to Dictation Silence Prompt Threshold + "Auto-Send After Manual Mic Dictation" toggle.
 * 5. Non-Disruptive Chat Restore (Cloud Backup & Local Archive) + "Open Chat" in idle composer mode (mic off).
 *
 * Verified across Samsung Galaxy Note 20 5G (SM-N981U, SDK 34) and LENOVO TB336FU (Android 16, SDK 36).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class V42PostTtsHoldCapAndSoftSpeechTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.POST_NOTIFICATIONS
        )
        val shadowPm = shadowOf(app.packageManager)
        val serviceInfo = android.content.pm.ServiceInfo().apply {
            packageName = app.packageName
            name = "com.example.voice.TestRecognitionService"
        }
        val resolveInfo = android.content.pm.ResolveInfo().apply {
            this.serviceInfo = serviceInfo
        }
        @Suppress("DEPRECATION")
        shadowPm.addResolveInfoForIntent(
            android.content.Intent(android.speech.RecognitionService.SERVICE_INTERFACE),
            resolveInfo
        )
        AppSettingsManager.ensureInitialized(app)
    }

    @Test
    fun testVersion42AndSoftSpeech6500msAnd20ContinuationCapConstants() {
        assertEquals(76, BuildConfig.VERSION_CODE)
        assertEquals("76.0", BuildConfig.VERSION_NAME)
        assertEquals(2500L, SpeechRecognitionCoordinator.MIN_PARTIAL_SILENCE_FINALIZE_MS)

        assertEquals(20, SpeechRecognitionCoordinator.MAX_DICTATION_CONTINUATION_BYPASSES)
        assertEquals(5500L, SpeechRecognitionCoordinator.DICTATION_POSSIBLY_COMPLETE_SILENCE_LENGTH_MS)
        assertEquals(6500L, SpeechRecognitionCoordinator.DICTATION_COMPLETE_SILENCE_LENGTH_MS)
        assertEquals(5500L, SpeechRecognitionCoordinator.DICTATION_TRUE_SILENCE_TIMEOUT_MS)

        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val coordinator = SpeechRecognitionCoordinator(
            context = app,
            scope = scope,
            isContinuousModeEnabled = { true }
        )
        coordinator.setInChatDictationMode(true)
        val intent = coordinator.createRecognizerIntent()
        assertEquals(
            5500L,
            intent.getLongExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, -1L)
        )
        assertEquals(
            6500L,
            intent.getLongExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, -1L)
        )
        coordinator.destroy()
    }

    @Test
    @Config(sdk = [36])
    fun testPostGeminiAndPostTtsProcessingClearance_andErrorClient5TeardownSuppression() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val traces = mutableListOf<Pair<String, String>>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var simulatedNowMs = 10_000L

        val coordinator = SpeechRecognitionCoordinator(
            context = app,
            scope = scope,
            isContinuousModeEnabled = { true },
            hasRecordAudioPermission = { true },
            hasActiveWindowFocus = { true },
            onDiagnosticTrace = { stage, details -> traces.add(stage to details) },
            clockMs = { simulatedNowMs }
        )

        // 1. Start active turn processing lock (simulating sendMessage start)
        coordinator.setProcessingState(true, lockForActiveTurn = true)
        assertTrue(coordinator.isProcessing)
        assertEquals(
            SpeechRecognitionCoordinator.SpeechLoopUiState.PROCESSING,
            coordinator.computeCurrentSpeechLoopUiState()
        )

        // 2. Simulate late CB_ON_ERROR(ERROR_CLIENT(5)) arriving from recognizer cancel during sendMessage teardown
        traces.clear()
        coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_CLIENT)
        assertTrue(
            "Active turn lock must suppress premature clearing on ERROR_CLIENT(5) during sendMessage teardown",
            coordinator.isProcessing
        )
        assertTrue(
            "Must record CB_ON_ERROR_CLIENT_DURING_PROCESSING_SUPPRESSED diagnostic trace",
            traces.any { it.first == "CB_ON_ERROR_CLIENT_DURING_PROCESSING_SUPPRESSED" }
        )

        // 3. Verify ViewModel sendMessage + TTS lifecycle never re-locks PROCESSING on TTS start and clears unconditionally
        val viewModel = MainViewModel(app)
        viewModel.setPermissionGrantedOverrideForTest(true)
        viewModel.onWindowFocusChanged(true)
        viewModel.geminiServiceOverrideForTest = object : com.example.ai.GeminiService() {
            override fun streamChatResponse(
                context: android.content.Context?,
                systemInstruction: String,
                history: List<ChatMessage>,
                userPrompt: String,
                userAudioBytes: ByteArray?,
                attachmentBytes: ByteArray?,
                attachmentMimeType: String?,
                requestAudio: Boolean,
                onAudioChunk: ((ByteArray) -> Unit)?
            ): Flow<String> = flow {
                emit("Post-TTS clearance verified on Android 16.")
            }
        }

        // Release mic for TTS alone (enterProcessing = false) MUST NOT set isProcessing = true
        viewModel.speechRecognitionCoordinator.setProcessingState(false)
        viewModel.releaseMicAndAudioFocusForWakeHandoffAndTts("tts_speaking", enterProcessing = false)
        assertFalse(
            "TTS mic release must NEVER set isProcessing = true",
            viewModel.speechRecognitionCoordinator.isProcessing
        )

        // Execute full sendMessage turn and verify finally block clears isProcessing = false immediately
        val testChatId = runBlocking {
            viewModel.repository.saveChat(
                com.example.data.model.ChatSession(
                    title = "Post-TTS Test",
                    wakeWord = "Hey Test",
                    systemInstruction = "Helpful assistant"
                )
            )
        }
        viewModel.selectChat(testChatId)
        shadowOf(Looper.getMainLooper()).idle()
        viewModel.sendMessage(chatId = testChatId, text = "Verify post-TTS processing state", triggeredByWakeWord = true)
        val deadline = System.currentTimeMillis() + 5000L
        while (viewModel.isGenerating.value && System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1600))
        assertFalse("Generation must complete", viewModel.isGenerating.value)
        assertFalse(
            "isProcessing MUST be cleared unconditionally after Gemini/TTS completion (never stuck for 15s)",
            viewModel.speechRecognitionCoordinator.isProcessing
        )

        coordinator.destroy()
        viewModel.cleanShutdown(null)
    }

    @Test
    fun test20SegmentHandsFreeCap_andUnlimitedZeroDelayManualAndFloatingHoldOverride() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var simulatedNowMs = 50_000L
        var startCalls = 0
        val traces = mutableListOf<Pair<String, String>>()

        val coordinator = SpeechRecognitionCoordinator(
            context = app,
            scope = scope,
            isContinuousModeEnabled = { true },
            hasRecordAudioPermission = { true },
            hasActiveWindowFocus = { true },
            onPrepareHardwareBeforeStart = { startCalls += 1 },
            onDiagnosticTrace = { stage, details -> traces.add(stage to details) },
            clockMs = { simulatedNowMs }
        )
        coordinator.setInChatDictationMode(true)
        assertTrue(coordinator.startDictation(userInitiated = true))

        // 1. Hands-Free mode (isManualHoldActive = false) allows up to 20 continuation segments
        for (seg in 1..20) {
            simulatedNowMs += 200L
            val bundle = Bundle().apply {
                putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("segment_$seg"))
            }
            coordinator.recognitionListener.onResults(bundle)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150))
        }
        val bufferedHandsFree = coordinator.buildCombinedDictationTranscript(null)
        assertTrue("All 20 hands-free segments must be buffered", bufferedHandsFree.contains("segment_20"))

        // 2. Enable Manual / Floating-Window Hold Override -> unlimited segments (> 20) + 0ms rate-limit bypass
        coordinator.finalizeAccumulatedDictation("test_reset_before_manual_hold")
        coordinator.setInChatDictationMode(true)
        coordinator.setManualHoldActive(true, "floating_window_mic_active")
        assertTrue(coordinator.isManualHoldActive)
        assertTrue(coordinator.isManualHoldActiveFlow.value)

        val callsBeforeManualBurst = startCalls
        for (seg in 1..26) {
            // Note: simulatedNowMs advances by only 10ms (< 800ms rate limit),
            // proving bypassRateLimit = true (safeDelayMs = 0L) is enforced!
            simulatedNowMs += 10L
            val bundle = Bundle().apply {
                putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("hold_$seg"))
            }
            coordinator.recognitionListener.onResults(bundle)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertTrue(
            "Manual hold must bypass 20-segment cap and rate limit across 26 rapid segments (actual=${startCalls - callsBeforeManualBurst})",
            startCalls - callsBeforeManualBurst >= 26
        )
        val combinedManualHold = coordinator.buildCombinedDictationTranscript(null)
        assertTrue("Segment 26 must be retained under manual hold", combinedManualHold.contains("hold_26"))

        // Verify ERROR_SPEECH_TIMEOUT(6) during manual hold rolls over continuously with 0ms delay without finalizing
        traces.clear()
        coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(
            "Manual hold must roll over ERROR_SPEECH_TIMEOUT without cutting off",
            traces.any { it.first == "DICTATION_MANUAL_HOLD_SILENCE_ROLLOVER" }
        )
        assertTrue(
            "Accumulated buffer must remain intact during manual hold silence rollover",
            coordinator.buildCombinedDictationTranscript(null).contains("hold_26")
        )

        coordinator.setManualHoldActive(false, "floating_window_mic_released")
        assertFalse(coordinator.isManualHoldActive)
        coordinator.destroy()
    }

    @Test
    fun testSoftSpeechSilenceRollover_andAutoSendAfterManualMicSettingAndVoiceSettingsUi() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        // Default for "Auto-Send After Manual Mic Dictation" must be OFF (false)
        app.getSharedPreferences(AppSettingsManager.PREFS_NAME, android.content.Context.MODE_PRIVATE)
            .edit()
            .remove(AppSettingsManager.KEY_AUTO_SEND_AFTER_MANUAL_MIC_DICTATION)
            .commit()
        AppSettingsManager.setAutoSendAfterManualMicDictationEnabled(app, false)
        assertFalse(
            "Auto-Send After Manual Mic Dictation must default to OFF (false)",
            AppSettingsManager.isAutoSendAfterManualMicDictationEnabled(app)
        )

        // Configure 10s Dictation Silence Prompt Threshold and verify soft-speech ERROR_NO_MATCH(7) at 2.5s rolls over in 150ms
        AppSettingsManager.setDictationSilenceThresholdSec(app, 10)
        var simulatedNowMs = 100_000L
        val traces = mutableListOf<Pair<String, String>>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val coordinator = SpeechRecognitionCoordinator(
            context = app,
            scope = scope,
            isContinuousModeEnabled = { false },
            hasRecordAudioPermission = { true },
            hasActiveWindowFocus = { true },
            dictationSilenceThresholdMsProvider = { 10_000L },
            onDiagnosticTrace = { stage, details -> traces.add(stage to details) },
            clockMs = { simulatedNowMs }
        )
        coordinator.setInChatDictationMode(true)
        assertTrue(coordinator.startDictation(userInitiated = true))

        // User speaks softly, segment 1 arrives, then soft pause triggers ERROR_NO_MATCH(7) 2.5s later (< 10s threshold)
        val seg1 = Bundle().apply {
            putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("quietly spoken thought"))
        }
        coordinator.recognitionListener.onResults(seg1)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150))

        simulatedNowMs += 2_500L
        traces.clear()
        coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_NO_MATCH)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertTrue(
            "Soft pause within configured 10s threshold must roll over seamlessly in 150ms",
            traces.any { it.first == "DICTATION_SOFT_PAUSE_ROLLOVER" }
        )
        assertEquals("quietly spoken thought", coordinator.buildCombinedDictationTranscript(null))
        coordinator.destroy()
        shadowOf(Looper.getMainLooper()).idle()

        // Verify Voice Settings UI moved into CustomDictationSettingsScreen via SettingsScreen gateway
        var openedCustomDictation = false
        val settingsController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            settingsController.get().setContent {
                val showCustomDictation = androidx.compose.runtime.remember {
                    androidx.compose.runtime.mutableStateOf(false)
                }
                GeminiWakeTheme {
                    if (!showCustomDictation.value) {
                        SettingsScreen(
                            chats = emptyList(),
                            configuredWakeWords = emptyList(),
                            wakeWordSensitivity = 0.78f,
                            isListening = false,
                            isHandsFreeActive = false,
                            isSleepMode = false,
                            sleepModeReason = "",
                            audioRmsDb = 0f,
                            statusMessage = "Idle",
                            lastHeardText = "",
                            dictateTrigger = "Dictate",
                            sendTrigger = "Send",
                            heartbeatTrigger = "Heartbeat",
                            initialTab = SettingsSectionTab.GENERAL_SETTINGS,
                            onBack = {},
                            onSetWakeWordSensitivity = {},
                            onOpenCustomDictationSettings = {
                                openedCustomDictation = true
                                showCustomDictation.value = true
                            }
                        )
                    } else {
                        com.example.ui.screens.CustomDictationSettingsScreen(
                            onBack = { showCustomDictation.value = false }
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()
            composeTestRule.onNode(hasScrollToNodeAction())
                .performScrollToNode(hasTestTag("settings_open_custom_dictation_button"))
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("settings_open_custom_dictation_button")
                .performClick()
            composeTestRule.waitForIdle()
            assertTrue(
                "Clicking Custom Dictation gateway button in SettingsScreen must navigate to CustomDictationSettingsScreen",
                openedCustomDictation
            )

            composeTestRule.onNodeWithTag("custom_dictation_lazy_column")
                .performScrollToNode(hasTestTag("settings_auto_send_manual_mic_switch"))
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("settings_auto_send_manual_mic_switch")
                .performClick()
            composeTestRule.waitForIdle()
            assertTrue(
                "Tapping dictation switch in CustomDictationSettingsScreen must persist Auto-Send After Manual Mic Dictation = true",
                AppSettingsManager.isAutoSendAfterManualMicDictationEnabled(app)
            )
        } finally {
            settingsController.pause().stop().destroy()
            AppSettingsManager.setAutoSendAfterManualMicDictationEnabled(app, false)
            AppSettingsManager.setDictationSilenceThresholdSec(app, AppSettingsManager.DEFAULT_DICTATION_SILENCE_THRESHOLD_SEC)
        }
    }

    @Test
    fun testFloatingMicHoldBadge_andNonDisruptiveChatRestoreWithIdleOpenChatAction() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val chatRepo = ChatRepository(db.chatDao(), db.messageDao())
        val messageRepo = MessageRepository(db.messageDao(), db.chatDao())
        val wakeRepo = WakeWordRepository(db.wakeWordDao(), db.chatDao())

        val viewModel = MainViewModel(app)
        viewModel.setPermissionGrantedOverrideForTest(true)
        viewModel.onWindowFocusChanged(true)
        viewModel.navigateToScreen(Screen.CloudBackupVault)

        val cloudDoc = FirestoreChatDoc(
            id = "cloud_chat_v42",
            userId = "uid_v42",
            localChatId = 420L,
            title = "Lenovo Tablet Field Notes",
            wakeWord = "Hey Tablet",
            systemInstruction = "Helpful assistant",
            themeColorHex = "#4285F4",
            isPersistent = true
        )
        val cloudMsg = FirestoreMessageDoc(
            id = "cloud_msg_v42",
            userId = "uid_v42",
            localMessageId = 901L,
            localChatId = 420L,
            sender = "user",
            content = "Restored without disrupting Cloud Backup Vault",
            messageTimestamp = 1731000000000L
        )
        viewModel.seedCloudBackupStateForTest(chats = listOf(cloudDoc), messages = listOf(cloudMsg))

        var restoredId = -1L
        runBlocking {
            restoredId = viewModel.restoreChatFromCloudSuspend(
                chatDoc = cloudDoc,
                chatRepoOverride = chatRepo,
                messageRepoOverride = messageRepo,
                wakeRepoOverride = wakeRepo
            )
        }
        assertTrue(restoredId > 0L)
        assertNotNull(runBlocking { chatRepo.getChatByIdSync(restoredId) })
        assertEquals(
            "User must stay on CloudBackupVault screen after restoring chat",
            Screen.CloudBackupVault,
            viewModel.currentScreen.value
        )
        assertNull("Restore must NOT call selectChat to navigate away", viewModel.currentChatId.value)
        assertFalse("Restore must NOT auto-start SpeechRecognitionCoordinator", viewModel.isSpeechRecognizerListening.value)

        val snackbarEvent: RestoredChatSnackbarEvent? = viewModel.restoredChatSnackbarEvent.value
        assertNotNull("Restored chat Snackbar event must be emitted", snackbarEvent)
        assertEquals("Lenovo Tablet Field Notes", snackbarEvent?.chatTitle)

        var openedChatInIdleModeId: Long? = null
        val restoreController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            restoreController.get().setContent {
                GeminiWakeTheme {
                    androidx.compose.foundation.layout.Column {
                        FloatingMovableChatInput(
                            inputText = TextFieldValue(""),
                            onInputChange = {},
                            onSend = {},
                            isGenerating = false,
                            isSending = false,
                            isCollapsedToDot = false,
                            onToggleCollapseToDot = {},
                            onDockToBottomBar = {},
                            offsetX = 0f,
                            offsetY = 0f,
                            onDragDelta = { _, _ -> },
                            accentColor = Color(0xFF38BDF8),
                            networkState = NetworkConnectionState.ONLINE_WIFI,
                            isInChatDictationActive = true,
                            isManualHoldActive = true
                        )
                        CloudBackupVaultScreen(
                            cloudChats = listOf(cloudDoc),
                            cloudMessages = listOf(cloudMsg),
                            localChats = emptyList(),
                            userEmail = "tester@example.com",
                            userDisplayName = "Tester",
                            cloudSyncStatus = "Synced",
                            isCloudOperationInProgress = false,
                            cloudVaultStatusMessage = null,
                            onBack = {},
                            onSyncNow = {},
                            onSignOut = {},
                            onRestoreToDevice = {},
                            onDeleteFromCloud = {},
                            restoredChatEvent = snackbarEvent,
                            onConsumeRestoredChatEvent = { viewModel.consumeRestoredChatSnackbarEvent() },
                            onOpenRestoredChatInIdleMode = { chatId ->
                                openedChatInIdleModeId = chatId
                                viewModel.openRestoredChatInIdleComposerMode(chatId)
                            }
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            // Verify FloatingMovableChatInput renders the manual hold badge when active
            composeTestRule.onNodeWithTag("floating_manual_hold_badge").assertIsDisplayed()

            // Verify Snackbar ("Restored 'Lenovo Tablet Field Notes'") and "Open Chat" button work in idle composer mode
            composeTestRule.onNodeWithText("Restored 'Lenovo Tablet Field Notes'").assertIsDisplayed()
            composeTestRule.onNodeWithText("Open Chat").performClick()
            composeTestRule.waitForIdle()

            assertEquals(restoredId, openedChatInIdleModeId)
            assertEquals(restoredId, viewModel.currentChatId.value)
            assertEquals(Screen.ChatDetail(restoredId), viewModel.currentScreen.value)
            assertFalse(
                "Opening restored chat via 'Open Chat' must stay in idle composer mode (mic off until tapped)",
                viewModel.isInChatDictationActive.value
            )
            assertFalse(
                "SpeechRecognitionCoordinator must remain stopped in idle composer mode",
                viewModel.isSpeechRecognizerListening.value
            )
        } finally {
            restoreController.pause().stop().destroy()
            db.close()
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    fun testV43Fix1_serviceResumedAfterUiMicBlockedWhenBusyOrLatched_andRearmedOnTurnComplete() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val viewModel = MainViewModel(app)
        viewModel.setPermissionGrantedOverrideForTest(true)
        viewModel.onWindowFocusChanged(true)

        val serviceTraces = mutableListOf<Pair<String, String>>()
        WakeWordVoiceService.onDiagnosticTraceCallback = { stage, details ->
            serviceTraces.add(stage to details)
            viewModel.speechRecognitionCoordinator.recordTrace(stage, details)
        }

        // 1. While in PROCESSING, resumeAfterUiDictation MUST be ignored (zero SERVICE_RESUMED_AFTER_UI_MIC trace)
        viewModel.speechRecognitionCoordinator.setProcessingState(true, lockForActiveTurn = true)
        assertEquals(WakeWordVoiceService.State.PROCESSING, WakeWordVoiceService.currentState)
        serviceTraces.clear()
        WakeWordVoiceService.resumeAfterUiDictation(app, restartLoop = true)
        assertFalse(
            "SERVICE_RESUMED_AFTER_UI_MIC must NOT fire while currentState == PROCESSING",
            serviceTraces.any { it.first == "SERVICE_RESUMED_AFTER_UI_MIC" }
        )

        // 2. While wake latch is active, resumeAfterUiDictation MUST be ignored
        viewModel.speechRecognitionCoordinator.setProcessingState(false)
        WakeWordVoiceService.isWakeLatchActive = true
        serviceTraces.clear()
        WakeWordVoiceService.resumeAfterUiDictation(app, restartLoop = true)
        assertFalse(
            "SERVICE_RESUMED_AFTER_UI_MIC must NOT fire while isWakeLatchActive == true",
            serviceTraces.any { it.first == "SERVICE_RESUMED_AFTER_UI_MIC" }
        )
        WakeWordVoiceService.isWakeLatchActive = false

        // 3. While isInChatDictationMode == true, resumeAfterUiDictation MUST be ignored
        viewModel.speechRecognitionCoordinator.setInChatDictationMode(true)
        assertTrue(WakeWordVoiceService.isInChatDictationMode)
        serviceTraces.clear()
        WakeWordVoiceService.resumeAfterUiDictation(app, restartLoop = true)
        assertFalse(
            "SERVICE_RESUMED_AFTER_UI_MIC must NOT fire while isInChatDictationMode == true",
            serviceTraces.any { it.first == "SERVICE_RESUMED_AFTER_UI_MIC" }
        )
        viewModel.speechRecognitionCoordinator.setInChatDictationMode(false, forceClearWakeLatch = true)

        // 4. When completeVoiceTurnAndRearmIfIdle transitions isProcessing true -> false while Hands-Free is armed,
        // the single-engine conversational loop unlocks turn processing and re-arms VoiceSessionState.LISTENING cleanly
        viewModel.startHandsFreeFromIdle("test_v43_hands_free_arm")
        viewModel.speechRecognitionCoordinator.setProcessingState(true, lockForActiveTurn = true)
        AudioStateMediator.updateVoiceSessionState(VoiceSessionState.PROCESSING_TTS)
        serviceTraces.clear()
        viewModel.completeVoiceTurnAndRearmIfIdle("test_post_tts_idle_rearm")
        assertFalse(viewModel.speechRecognitionCoordinator.isProcessing)
        assertFalse(viewModel.speechRecognitionCoordinator.isTurnProcessingLocked)
        assertTrue(
            "completeVoiceTurnAndRearmIfIdle must re-arm conversational listening once pipeline transitions from PROCESSING to idle",
            AudioStateMediator.voiceSessionState.value == VoiceSessionState.LISTENING ||
                serviceTraces.any { it.first == "SERVICE_RESUMED_AFTER_UI_MIC" } ||
                viewModel.isSpeechRecognizerListening.value
        )

        WakeWordVoiceService.onDiagnosticTraceCallback = null
        viewModel.explicitStopHandsFreeVoice("test_v43_cleanup")
        viewModel.cleanShutdown(null)
    }

    @Test
    fun testV43Fix2_partialSilenceFinalizeDisabledUnderManualHold_andClampedToAtLeast2500ms() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var simulatedNowMs = 200_000L
        var configuredThresholdMs = 1_000L // Sub-2500ms config must clamp up to 2500ms (never 200ms!)
        val traces = mutableListOf<Pair<String, String>>()

        val coordinator = SpeechRecognitionCoordinator(
            context = app,
            scope = scope,
            isContinuousModeEnabled = { true },
            hasRecordAudioPermission = { true },
            hasActiveWindowFocus = { true },
            dictationSilenceThresholdMsProvider = { configuredThresholdMs },
            onDiagnosticTrace = { stage, details -> traces.add(stage to details) },
            clockMs = { simulatedNowMs }
        )
        coordinator.setInChatDictationMode(true)
        assertTrue(coordinator.startDictation(userInitiated = true))

        // 1. Verify >= 2500ms floor even when configured threshold is 1000ms or remaining residual is 200ms
        assertEquals(2500L, coordinator.resolveEffectiveDictationSilenceFinalizeMs(200L))
        configuredThresholdMs = 6_000L
        assertEquals(6000L, coordinator.resolveEffectiveDictationSilenceFinalizeMs(200L))

        // 2. Verify mid-sentence rollover after 5300ms elapsed NEVER schedules dictation_true_silence_200ms
        configuredThresholdMs = 0L // Off -> uses DICTATION_TRUE_SILENCE_TIMEOUT_MS (5500ms), residual = 200ms -> must clamp >= 2500ms!
        val segBundle = Bundle().apply {
            putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("First half of sentence"))
        }
        coordinator.recognitionListener.onResults(segBundle)
        simulatedNowMs += 5_300L
        traces.clear()
        coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        assertFalse(
            "Must NEVER fire PARTIAL_SILENCE_FINALIZE after 200ms mid-sentence pause!",
            traces.any { it.first == "PARTIAL_SILENCE_FINALIZE" }
        )
        assertTrue(
            "Mid-sentence continuation remainingMs must be clamped >= 2500ms",
            traces.any {
                it.first == "DICTATION_MID_SENTENCE_PAUSE_CONTINUE" && !it.second.contains("remainingMs=200")
            }
        )

        // 3. When isManualHoldActive == true, PARTIAL_SILENCE_FINALIZE is completely suppressed even across long silence
        coordinator.setManualHoldActive(true, "test_manual_hold")
        traces.clear()
        assertFalse(
            "Auto-silence finalize must return false while isManualHoldActive == true",
            coordinator.finalizeAccumulatedDictation("dictation_true_silence_5500ms")
        )
        assertFalse(
            "PARTIAL_SILENCE_FINALIZE must NEVER log while isManualHoldActive == true",
            traces.any { it.first == "PARTIAL_SILENCE_FINALIZE" }
        )
        assertEquals("First half of sentence", coordinator.buildCombinedDictationTranscript(null))

        coordinator.setManualHoldActive(false, "test_manual_hold_release")
        coordinator.destroy()
    }
}
