package com.example.voice

import com.example.ui.*
import android.Manifest
import android.app.Application
import android.content.Context
import android.speech.SpeechRecognizer
import androidx.test.core.app.ApplicationProvider
import com.example.ai.GeminiApiService
import com.example.ai.GeminiService
import com.example.cache.ChatMemoryBufferManager
import com.example.data.model.ChatMessage
import com.example.util.AppSettingsManager
import com.example.util.VoiceCrashlyticsMonitor
import com.example.voice.SpeechRecognitionCoordinator.SpeechLoopUiState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Targeted regression suite on Samsung Galaxy Note 20 5G (`SM-N981U`, `w412dp-h915dp-xxhdpi`, SDK 34)
 * verifying:
 * 1. `CB_ON_ERROR_CLIENT_TRANSIENT_FOCUS_SKIP` never leaves `LoopState` stranded in `PROCESSING`
 *    with `listening=false` and `extSrActive=false`, schedules a single bounded recovery retry,
 *    and caps `dictation_phrase_continuation` rate-limiter bypasses + rapid recognizer recreations.
 * 2. Passive `AudioRecord` nullification (`SERVICE_AUDIORECORD_NULLIFIED`) and `AudioFocus`
 *    abandonment (`SERVICE_AUDIOFOCUS_ABANDON` / `AUDIOFOCUS_ABANDON`) are strictly idempotent
 *    across duplicate cleanup calls (e.g., 400ms later).
 * 3. Stalled/empty STT turns and text-only Gemini `generateContent` endpoints never forward raw
 *    audio bytes/files and surface the clean retry status cleanly.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class CoordinatorDeadlockAndAudioIdempotencyTest {

    private lateinit var app: Application
    private lateinit var context: Context

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app.applicationContext
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        AppSettingsManager.ensureInitialized(context)
        VoiceCrashlyticsMonitor.clearSessionMirror(resetTogglesForTesting = true)
        WakeWordVoiceService.setBatterySaverPaused(false)
        WakeWordVoiceService.isAppRecordingActive = false
        WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
        WakeWordVoiceService.clearDictationHandoffStateInMemory()
        WakeWordVoiceService.resetIdempotentReleaseFlagsForTraceReset()
        WakeWordVoiceService.abandonCompanionPassiveAudioFocusIfAny(context)
    }

    @After
    fun tearDown() {
        WakeWordVoiceService.onDiagnosticTraceCallback = null
        WakeWordVoiceService.setBatterySaverPaused(false)
        WakeWordVoiceService.isAppRecordingActive = false
        WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
        WakeWordVoiceService.clearDictationHandoffStateInMemory()
        WakeWordVoiceService.resetIdempotentReleaseFlagsForTraceReset()
        WakeWordVoiceService.abandonCompanionPassiveAudioFocusIfAny(context)
        VoiceCrashlyticsMonitor.clearSessionMirror(resetTogglesForTesting = false)
    }

    @Test
    fun errorClientTransientFocusSkip_neverStrandsLoopInProcessing_andSchedulesSingleBoundedRecovery() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val coordinatorScope = TestScope(SupervisorJob() + testDispatcher)
        var simulatedClockMs = 10_000L
        var windowFocusGranted = false
        var passivePcmHandoffCount = 0

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = coordinatorScope,
            mainDispatcher = testDispatcher,
            isContinuousModeEnabled = { true },
            isPassiveWakeListeningEnabled = { true },
            hasActiveWindowFocus = { windowFocusGranted },
            autoStartOnWindowFocus = false,
            onFallbackToPcmRequested = { passivePcmHandoffCount++ },
            clockMs = { simulatedClockMs }
        )

        try {
            // Simulate coordinator entering PROCESSING while handsFree=true and window focus transiently drops
            coordinator.setProcessingState(true)
            WakeWordVoiceService.setExternalSpeechRecognizerActive(true)
            assertEquals(SpeechLoopUiState.PROCESSING, coordinator.debugHudState.value.loopState)

            // Trigger ERROR_CLIENT(5) while window focus is temporarily unavailable -> hits CB_ON_ERROR_CLIENT_TRANSIENT_FOCUS_SKIP
            coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_CLIENT)
            runCurrent()

            // CRITICAL INVARIANT: Loop State MUST NOT remain stranded in PROCESSING!
            val hudAfterError = coordinator.debugHudState.value
            assertEquals(
                "LoopState must exit PROCESSING immediately on CB_ON_ERROR_CLIENT_TRANSIENT_FOCUS_SKIP",
                SpeechLoopUiState.PAUSED_OR_IDLE,
                hudAfterError.loopState
            )
            assertFalse("isListening must be false", hudAfterError.isListening)
            assertFalse(
                "extSrActive must be reset to false",
                WakeWordVoiceService.isExternalSpeechRecognizerActive.value
            )
            assertTrue(
                "Single bounded transient focus recovery must be scheduled",
                coordinator.hasPendingTransientFocusRecovery
            )
            assertTrue(
                coordinator.traceHistory.value.any { it.contains("CB_ON_ERROR_CLIENT_TRANSIENT_FOCUS_SKIP") }
            )

            // Duplicate ERROR_CLIENT calls while waiting for focus must coalesce into the single bounded retry (not stack)
            coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_CLIENT)
            runCurrent()
            assertEquals(
                "Duplicate transient focus errors must not schedule duplicate recovery jobs",
                1,
                coordinator.traceHistory.value.count { it.contains("TRANSIENT_FOCUS_RECOVERY_SCHEDULED") }
            )

            // Restore window focus before the 1800ms recovery timer fires and verify clean recovery handoff
            windowFocusGranted = true
            coordinator.setWindowFocused(true)
            simulatedClockMs += SpeechRecognitionCoordinator.TRANSIENT_FOCUS_RECOVERY_DELAY_MS + 100L
            advanceTimeBy(SpeechRecognitionCoordinator.TRANSIENT_FOCUS_RECOVERY_DELAY_MS + 100L)
            runCurrent()

            assertFalse(coordinator.hasPendingTransientFocusRecovery)
            assertTrue(
                "Passive PCM monitoring handoff or listening recovery must execute once focus stabilizes",
                passivePcmHandoffCount >= 1 || coordinator.traceHistory.value.any {
                    it.contains("TRANSIENT_FOCUS_RECOVERY_EXECUTING") || it.contains("WINDOW_FOCUS_GAINED")
                }
            )
            assertTrue(
                "LoopState must never regress back into a stranded PROCESSING state",
                coordinator.debugHudState.value.loopState != SpeechLoopUiState.PROCESSING
            )
        } finally {
            coordinator.destroy()
            coordinatorScope.cancel()
        }
    }

    @Test
    fun dictationContinuationBypassesAndRapidRecognizerRecreations_areCappedBelowLoopStormThreshold() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val coordinatorScope = TestScope(SupervisorJob() + testDispatcher)
        var simulatedClockMs = 50_000L

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = coordinatorScope,
            mainDispatcher = testDispatcher,
            isContinuousModeEnabled = { true },
            isPassiveWakeListeningEnabled = { true },
            hasActiveWindowFocus = { true },
            autoStartOnWindowFocus = true,
            clockMs = { simulatedClockMs }
        )

        try {
            coordinator.setWindowFocused(true)
            coordinator.setInChatDictationMode(true)

            // Hammer 50 rapid dictation_phrase_continuation restarts + ERROR_CLIENT cycles within a single 15s window
            repeat(50) { idx ->
                simulatedClockMs += 100L
                coordinator.scheduleRestart(
                    delayMs = SpeechRecognitionCoordinator.SILENCE_TIMEOUT_ROLLOVER_DELAY_MS,
                    reason = SpeechRecognitionCoordinator.REASON_DICTATION_PHRASE_CONTINUATION
                )
                advanceTimeBy(160L)
                runCurrent()
                if (idx % 2 == 0) {
                    coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_CLIENT)
                    runCurrent()
                }
            }

            val hud = coordinator.debugHudState.value
            assertTrue(
                "Rapid recognizer recreations (${hud.recognizerRecreationCount}) must be strictly capped (<= ${SpeechRecognitionCoordinator.MAX_RAPID_RECOGNIZER_RECREATIONS}) and never spiral to 45+",
                hud.recognizerRecreationCount <= SpeechRecognitionCoordinator.MAX_RAPID_RECOGNIZER_RECREATIONS
            )
            assertTrue(
                "Trace history must record DICTATION_CONTINUATION_BYPASS_CAPPED or RESET_RECOGNIZER_CAPPED",
                coordinator.traceHistory.value.any {
                    it.contains("DICTATION_CONTINUATION_BYPASS_CAPPED") || it.contains("RESET_RECOGNIZER_CAPPED")
                }
            )
        } finally {
            coordinator.destroy()
            coordinatorScope.cancel()
        }
    }

    @Test
    fun passiveAudioRecordRelease_andAudioFocusAbandonment_areStrictlyIdempotentAcross400msFollowup() {
        val recordedServiceTraces = mutableListOf<Pair<String, String>>()
        val previousCallback = WakeWordVoiceService.onDiagnosticTraceCallback
        WakeWordVoiceService.onDiagnosticTraceCallback = { stage, details ->
            recordedServiceTraces.add(stage to details)
        }

        val serviceController = Robolectric.buildService(WakeWordVoiceService::class.java).create()
        val service = serviceController.get()
        val wakeWordManager = WakeWordManager(context = context)

        try {
            recordedServiceTraces.clear()
            WakeWordVoiceService.resetIdempotentReleaseFlagsForTraceReset()

            // 1st synchronous handoff cleanup -> emits SERVICE_AUDIORECORD_NULLIFIED once
            WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("wake_handoff_t0ms")
            // 2nd & 3rd cleanup calls 400ms / 800ms later while hadActiveRecord=false -> MUST be strict no-ops!
            WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("wake_handoff_t400ms")
            WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("wake_handoff_t800ms")

            val nullifiedStages = recordedServiceTraces.filter { it.first == "SERVICE_AUDIORECORD_NULLIFIED" }
            assertEquals(
                "Repeated passive AudioRecord cleanup must emit SERVICE_AUDIORECORD_NULLIFIED at most once per handoff",
                1,
                nullifiedStages.size
            )

            // Request audio focus once, then call abandonExclusiveAudioFocus() multiple times
            service.requestExclusiveAudioFocus()
            service.abandonExclusiveAudioFocus()
            service.abandonExclusiveAudioFocus() // 400ms duplicate call -> must be a strict no-op!
            service.abandonExclusiveAudioFocus()

            val serviceAbandonStages = recordedServiceTraces.filter { it.first == "SERVICE_AUDIOFOCUS_ABANDON" }
            assertEquals(
                "Duplicate service.abandonExclusiveAudioFocus() calls must not emit duplicate SERVICE_AUDIOFOCUS_ABANDON churn",
                1,
                serviceAbandonStages.size
            )

            // Same idempotent contract on WakeWordManager
            wakeWordManager.requestExclusiveAudioFocus()
            wakeWordManager.abandonExclusiveAudioFocus()
            wakeWordManager.abandonExclusiveAudioFocus()

            val managerAbandonLogs = wakeWordManager.wakeWordLogs.value.filter {
                it.wakeWord.contains("AUDIOFOCUS_ABANDON")
            }
            assertEquals(
                "Duplicate wakeWordManager.abandonExclusiveAudioFocus() calls must be a strict no-op",
                1,
                managerAbandonLogs.size
            )
        } finally {
            WakeWordVoiceService.onDiagnosticTraceCallback = previousCallback
            wakeWordManager.destroy()
            serviceController.destroy()
        }
    }

    @Test
    fun textOnlyGeminiEndpointsAndEmptySttTurns_neverForwardRawAudioBytes() = runBlocking {
        val apiService = GeminiApiService()
        val geminiService = GeminiService()
        val fakeRawAudio = ByteArray(3200) { (it % 127).toByte() }

        // 1. Direct REST payload builder with allowAudioPayload=false (text-only endpoint) must strip raw audio
        val restPayload = apiService.buildDirectRestPayload(
            systemInstruction = "You are Gemi.",
            history = listOf(
                ChatMessage(chatId = 1L, sender = "user", content = "Earlier hello", timestamp = 1000L),
                ChatMessage(chatId = 1L, sender = "gemini", content = "Hi there!", timestamp = 2000L)
            ),
            userPrompt = "What is the weather?",
            userAudioBytes = fakeRawAudio,
            attachmentBytes = null,
            attachmentMimeType = null,
            includeWorkspaceTools = false,
            allowAudioPayload = false
        )
        val payloadJson = restPayload.toString()
        assertFalse(
            "Text-only REST generateContent payload must NEVER inline audio/wav bytes",
            payloadJson.contains("audio/wav")
        )
        assertTrue(payloadJson.contains("What is the weather?"))

        // 2. ChatMemoryBufferManager outbound request with outboundAudioBytes=null on blank STT must NOT synthesize fake voice prompt
        val sanitizedBlankStt = ChatMemoryBufferManager.prepareSanitizedGeminiRequest(
            history = emptyList(),
            rawUserPrompt = "   ",
            attachmentFileName = null,
            attachmentMimeType = null,
            attachmentBytes = null,
            attachmentUriString = null,
            hasAudioInput = false
        )
        assertEquals("", sanitizedBlankStt.userPrompt)

        // 3. GeminiService.streamChatResponse on empty STT turn with raw audio bytes must return immediately with zero network emission
        val chunks = geminiService.streamChatResponse(
            context = context,
            systemInstruction = "You are Gemi.",
            history = emptyList(),
            userPrompt = "   ",
            userAudioBytes = fakeRawAudio,
            attachmentBytes = null,
            attachmentMimeType = null,
            requestAudio = false
        ).toList()
        assertTrue("Empty STT turn with raw audio bytes must emit zero network chunks", chunks.isEmpty())
        assertEquals(
            "Didn't catch clear speech — ready to try again",
            GeminiApiService.STT_EMPTY_RETRY_STATUS
        )
    }

    @Test
    fun srTrace052832AudioFocusSelfLoop_ignoresSameProcessBounce_andGuardsGainRearmAndPcmFallback() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val coordinatorScope = TestScope(SupervisorJob() + testDispatcher)
        var simulatedClockMs = 20_000L
        var fallbackToPcmCount = 0

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = coordinatorScope,
            mainDispatcher = testDispatcher,
            isContinuousModeEnabled = { true },
            isPassiveWakeListeningEnabled = { true },
            shouldKeepContinuousChatDictation = { true },
            hasActiveWindowFocus = { true },
            autoStartOnWindowFocus = false,
            onFallbackToPcmRequested = { fallbackToPcmCount++ },
            clockMs = { simulatedClockMs }
        )

        val serviceController = Robolectric.buildService(WakeWordVoiceService::class.java).create()
        val service = serviceController.get()

        try {
            // 1. Arm coordinator into active DICTATING listening state
            coordinator.setWindowFocused(true)
            coordinator.startDictation(userInitiated = true)
            coordinator.recognitionListener.onReadyForSpeech(android.os.Bundle())
            assertTrue(coordinator.isListening.value)
            assertTrue(coordinator.isInChatDictationMode)
            assertTrue(WakeWordVoiceService.isExternalSpeechRecognizerActive.value)
            assertTrue(WakeWordVoiceService.isForegroundCoordinatorOwningMic)

            // 2. WakeWordVoiceService.requestExclusiveAudioFocus() must be skipped while coordinator owns mic
            assertFalse(
                "Service must skip audio focus request while SpeechRecognitionCoordinator owns foreground mic",
                service.requestExclusiveAudioFocus()
            )

            // 3. Same-process SERVICE_AUDIOFOCUS_REQUEST / SR startup transient loss (-2) must NOT cancel active SpeechRecognizer
            WakeWordVoiceService.lastSameProcessServiceAudioFocusRequestEpochMs = System.currentTimeMillis()
            coordinator.handleAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            assertTrue(
                "Same-process AUDIOFOCUS_LOSS_TRANSIENT(-2) bounce must NOT cancel active SpeechRecognizer",
                coordinator.isListening.value
            )
            assertTrue(
                coordinator.traceHistory.value.any { it.contains("AUDIOFOCUS_SAME_PROCESS_BOUNCE_IGNORED") }
            )

            // 4. AUDIOFOCUS_GAIN(1) while coordinator already listens must NOT queue 500ms AUDIOFOCUS_GAIN_REARM_QUEUED loop
            coordinator.handleAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_GAIN)
            coordinator.scheduleAudioFocusGainRearm(500L)
            assertFalse(
                "AUDIOFOCUS_GAIN_REARM_QUEUED must be suppressed when coordinator already owns active listening",
                coordinator.traceHistory.value.any { it.contains("AUDIOFOCUS_GAIN_REARM_QUEUED") }
            )

            // 5. Continuous Hands-Free Chat silence timeout (ERROR_NO_MATCH / ERROR_SPEECH_TIMEOUT) keeps dictation open & queues 150ms re-arm
            coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_NO_MATCH)
            assertTrue(
                "Continuous Hands-Free Chat must keep isInChatDictationMode=true across ERROR_NO_MATCH silence rollover",
                coordinator.isInChatDictationMode
            )
            assertTrue(
                coordinator.traceHistory.value.any { it.contains("CONTINUOUS_CHAT_HANDS_FREE_SILENCE_REARM") }
            )
            assertTrue(coordinator.hasPendingRestart)

            // 6. Repeated transient errors while coordinator owns active foreground dictation must guard CB_ON_ERROR_FALLBACK_TO_PCM
            repeat(SpeechRecognitionCoordinator.DEFAULT_MAX_TRANSIENT_ERROR_RESTARTS + 1) {
                simulatedClockMs += 2_000L
                coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_NETWORK)
            }
            assertEquals(
                "CB_ON_ERROR_FALLBACK_TO_PCM must NOT spawn competing raw AudioRecord while foreground coordinator owns mic",
                0,
                fallbackToPcmCount
            )
            assertTrue(
                coordinator.traceHistory.value.any { it.contains("CB_ON_ERROR_FALLBACK_TO_PCM_GUARDED_COORDINATOR_ACTIVE") }
            )
        } finally {
            WakeWordVoiceService.lastSameProcessServiceAudioFocusRequestEpochMs = 0L
            WakeWordVoiceService.lastSameProcessSpeechRecognizerStartEpochMs = 0L
            coordinator.destroy()
            serviceController.destroy()
            coordinatorScope.cancel()
        }
    }

    @Test
    fun manualMicPriorityOverride_clearsSleepFocusDrawerCooldowns_andPreemptsAndResumesHandsFree() {
        val viewModel = com.example.ui.MainViewModel(app)
        try {
            viewModel.setPermissionGrantedOverrideForTest(true)
            viewModel.onAppForegrounded()
            viewModel.onWindowFocusChanged(false) // Simulate lost window focus from IME/toolbar
            viewModel.openChatOptionsDrawer()
            viewModel.enterSleepMode("Test sleep state")
            viewModel.speechRecognitionCoordinator.setProcessingState(true)

            assertTrue(viewModel.isSleepMode.value)
            assertTrue(viewModel.isChatOptionsDrawerOpen.value)
            assertFalse(viewModel.hasWindowFocus.value)

            // 1. Tapping manual Chat mic overrides sleep, stale focus loss, open drawer, and processing mutex immediately
            viewModel.onUserTappedInChatMicButton()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            assertFalse("Manual mic tap must exit sleep mode", viewModel.isSleepMode.value)
            assertFalse("Manual mic tap must dismiss open Chat Options Drawer", viewModel.isChatOptionsDrawerOpen.value)
            assertTrue("Manual mic tap must restore foreground window focus", viewModel.hasWindowFocus.value)
            assertTrue("Manual mic tap must activate in-chat dictation immediately", viewModel.isInChatDictationActive.value)
            assertTrue(
                "Coordinator must transition to DICTATING",
                viewModel.speechRecognitionCoordinator.isInChatDictationMode
            )

            // Close manual dictation when Hands-Free is OFF -> cleanly returns to idle
            viewModel.onUserTappedInChatMicButton()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertFalse(viewModel.isInChatDictationActive.value)

            // 2. Enable Hands-Free on Home and verify manual Home search voice-to-text preempts & auto-resumes Hands-Free
            viewModel.navigateToScreen(com.example.Screen.Home)
            viewModel.setHandsFreeModeEnabled(true)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue(viewModel.isHandsFreeActive.value)

            var capturedQuery = ""
            val vttStarted = viewModel.startVoiceToTextInput { capturedQuery = it }
            assertTrue("Home search manual voice-to-text must preempt Hands-Free instead of being blocked", vttStarted)
            assertTrue(viewModel.isVoiceToTextInputActive.value)

            viewModel.stopVoiceToTextInput(flushResult = false)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertFalse(viewModel.isVoiceToTextInputActive.value)
            assertTrue("Hands-Free mode must remain active and auto-resume after voice-to-text stops", viewModel.isHandsFreeActive.value)
            assertEquals("", capturedQuery)
        } finally {
            runCatching { viewModel.audioRecorder.release() }
            runCatching { viewModel.cleanShutdown(null) }
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun srTrace064939WakeToDictationRace_deduplicatesStopListening_defersUntilPostDispatchSettle_andRecoversErrorClientInChat() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val coordinatorScope = TestScope(SupervisorJob() + testDispatcher)
        var simulatedClockMs = 30_000L
        var fallbackToPcmCount = 0
        val chronologicalTraces = mutableListOf<Pair<String, String>>()

        val recognitionIntent = android.content.Intent(android.speech.RecognitionService.SERVICE_INTERFACE)
        val fakeServiceComponent = android.content.ComponentName(
            context.packageName,
            "com.example.voice.FakeTestRecognitionService"
        )
        val shadowPm = Shadows.shadowOf(context.packageManager)
        shadowPm.addServiceIfNotPresent(fakeServiceComponent)
        shadowPm.addIntentFilterForService(
            fakeServiceComponent,
            android.content.IntentFilter(android.speech.RecognitionService.SERVICE_INTERFACE)
        )

        lateinit var coordinator: SpeechRecognitionCoordinator
        var wasDispatchingInsideCallback = false
        var wasListeningInsideCallback = true

        coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = coordinatorScope,
            mainDispatcher = testDispatcher,
            isContinuousModeEnabled = { true },
            isPassiveWakeListeningEnabled = { true },
            shouldKeepContinuousChatDictation = { true },
            hasActiveWindowFocus = { true },
            autoStartOnWindowFocus = false,
            onFallbackToPcmRequested = { fallbackToPcmCount++ },
            onDiagnosticTrace = { stage, details -> chronologicalTraces.add(stage to details) },
            onFinalTranscripts = { matches ->
                if (matches.firstOrNull()?.equals("hey Jimmy", ignoreCase = true) == true) {
                    // Reproduce lines 52-55 of the 06:49:39 SR-Trace: 4 redundant stopListening(false) calls inside onResults
                    repeat(4) {
                        coordinator.stopListening(markIntentionallyPaused = false)
                    }
                    // Reproduce lines 58-59: wake-to-dictation handoff invoked inside onResults stack frame
                    coordinator.startDictation(userInitiated = false)
                    wasDispatchingInsideCallback = coordinator.isDispatchingOnResults
                    wasListeningInsideCallback = coordinator.isListening.value
                    true
                } else {
                    false
                }
            },
            clockMs = { simulatedClockMs }
        )

        try {
            // 1. Start passive wake session with live SpeechRecognizer bound
            coordinator.setWindowFocused(true)
            val passiveStarted = coordinator.startListening(
                userInitiated = false,
                bypassRateLimit = true,
                reason = "hands_free_passive_wake"
            )
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue("Passive wake listening must start when RecognitionService is available", passiveStarted)
            assertTrue(coordinator.isListening.value)
            assertTrue(coordinator.isRecognizerSessionActive)

            chronologicalTraces.clear()

            // 2. Deliver CB_ON_RESULTS("hey Jimmy")
            val wakeResults = android.os.Bundle().apply {
                putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("hey Jimmy"))
            }
            coordinator.recognitionListener.onResults(wakeResults)

            assertTrue("onFinalTranscripts must observe isDispatchingOnResults=true", wasDispatchingInsideCallback)
            assertFalse(
                "startDictation(userInitiated=false) MUST NOT bind SpeechRecognizer synchronously inside onResults()",
                wasListeningInsideCallback
            )
            assertFalse("isDispatchingOnResults must unwind to false after onResults returns", coordinator.isDispatchingOnResults)
            assertTrue("Coordinator must immediately latch DICTATING state", coordinator.isInChatDictationMode)
            assertTrue("Wake handoff settle job must be pending before 180ms", coordinator.hasPendingWakeHandoffSettle)

            val stopCountAfterWakeResults = chronologicalTraces.count { it.first == "STOP_LISTENING" }
            assertEquals(
                "All 4 redundant stopListening(false) calls after CB_ON_RESULTS must be deduplicated to 0",
                0,
                stopCountAfterWakeResults
            )
            assertTrue(
                "CB_ON_RESULTS_POST_DISPATCH must log synchronously as onResults unwinds",
                chronologicalTraces.any { it.first == "CB_ON_RESULTS_POST_DISPATCH" }
            )
            assertFalse(
                "START_LISTENING_SUCCESS for dictation must NOT appear before 180ms settle window completes",
                chronologicalTraces.any { it.first == "START_LISTENING_SUCCESS" && it.second.contains("wake_to_dictation_settled_handoff") }
            )

            // 3. Advance main dispatcher through 180ms post-unwind settle window -> fresh SpeechRecognizer binds dictation cleanly
            runCurrent()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            simulatedClockMs += SpeechRecognitionCoordinator.WAKE_TO_DICTATION_SETTLE_DELAY_MS
            advanceTimeBy(SpeechRecognitionCoordinator.WAKE_TO_DICTATION_SETTLE_DELAY_MS)
            runCurrent()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            val postDispatchIdx = chronologicalTraces.indexOfFirst { it.first == "CB_ON_RESULTS_POST_DISPATCH" }
            val resetIdx = chronologicalTraces.indexOfFirst { it.first == "RESET_RECOGNIZER_INSTANCE" }
            val settledStartIdx = chronologicalTraces.indexOfFirst {
                it.first == "START_LISTENING_SUCCESS" && it.second.contains("wake_to_dictation_settled_handoff")
            }
            assertTrue("CB_ON_RESULTS_POST_DISPATCH must exist in trace", postDispatchIdx >= 0)
            assertTrue("Prior passive SpeechRecognizer must reset AFTER CB_ON_RESULTS_POST_DISPATCH unwinds", resetIdx > postDispatchIdx)
            assertTrue("Settled wake-to-dictation START_LISTENING_SUCCESS must fire after 180ms settle", settledStartIdx > resetIdx)
            assertTrue("Coordinator must now be actively listening in DICTATING mode", coordinator.isListening.value)
            assertTrue(coordinator.isInChatDictationMode)

            // 4. Simulate ERROR_CLIENT(5) during active Hands-Free Chat DICTATING -> must recreate SR and retry dictation without PCM fallback
            val recreationsBeforeErrorClient = coordinator.recognizerRecreationCount
            simulatedClockMs += 500L
            coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_CLIENT)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            assertTrue(
                "Hands-Free Chat must keep isInChatDictationMode=true across ERROR_CLIENT(5)",
                coordinator.isInChatDictationMode
            )
            assertTrue(
                "extSrActive must remain true across ERROR_CLIENT(5) dictation retry so raw AudioRecord never steals mic",
                WakeWordVoiceService.isExternalSpeechRecognizerActive.value
            )
            assertEquals(
                "v49.0: ERROR_CLIENT(5) during Hands-Free Chat DICTATING (extSrActive=true) must self-heal without spiking recognizerRecreationCount",
                recreationsBeforeErrorClient,
                coordinator.recognizerRecreationCount
            )
            assertTrue(
                chronologicalTraces.any { it.first == "CB_ON_ERROR_CLIENT_DICTATION_RECREATE_RETRY" }
            )
            assertEquals("Must NEVER drop out to WakeWordManager raw AudioRecord PCM spotter", 0, fallbackToPcmCount)

            simulatedClockMs += SpeechRecognitionCoordinator.WAKE_TO_DICTATION_SETTLE_DELAY_MS
            advanceTimeBy(SpeechRecognitionCoordinator.WAKE_TO_DICTATION_SETTLE_DELAY_MS)
            runCurrent()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            assertTrue(
                "SpeechRecognizer must re-enter active listening=true after 180ms ERROR_CLIENT(5) recreate retry",
                coordinator.isListening.value
            )
            assertTrue(
                chronologicalTraces.any {
                    it.first == "START_LISTENING_SUCCESS" && it.second.contains("error_client_dictation_recreate_retry")
                }
            )
        } finally {
            coordinator.destroy()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            shadowPm.removeService(fakeServiceComponent)
            coordinatorScope.cancel()
        }
    }

    @Test
    fun v68_passiveStandbyRetainsAudioFocus_manualMicNeverAbortsPaused_andTelemetrySynchronizes() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val fakeServiceComponent = android.content.ComponentName(
            app.packageName,
            "com.example.voice.FakeV68RecognitionService"
        )
        val shadowPm = Shadows.shadowOf(app.packageManager)
        shadowPm.addServiceIfNotPresent(fakeServiceComponent)
        shadowPm.addIntentFilterForService(
            fakeServiceComponent,
            android.content.IntentFilter(android.speech.RecognitionService.SERVICE_INTERFACE)
        )

        val serviceTraces = mutableListOf<Pair<String, String>>()
        val previousTraceCb = WakeWordVoiceService.onDiagnosticTraceCallback
        val serviceController = Robolectric.buildService(WakeWordVoiceService::class.java).create()
        val service = serviceController.get()
        val viewModel = MainViewModel(app, androidx.lifecycle.SavedStateHandle())
        viewModel.setPermissionGrantedOverrideForTest(true)
        viewModel.onWindowFocusChanged(true)
        WakeWordVoiceService.onDiagnosticTraceCallback = { stage, details ->
            serviceTraces.add(stage to details)
            viewModel.speechRecognitionCoordinator.recordTrace(stage, details)
        }

        try {
            // 1. Passive Hands-Free standby holds AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK and NEVER abandons on coordinator_prepare_start / foreground_viewmodel_owns_mic
            assertEquals(
                android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
                WakeWordVoiceService.AUDIO_FOCUS_GAIN_MODE
            )
            viewModel.toggleHandsFreeVoice(true)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            assertTrue(
                "Passive standby must hold audio focus across coordinator_prepare_start without Trace #4 abandon loop",
                WakeWordVoiceService.hasExclusiveAudioFocus.value
            )
            assertTrue(viewModel.hasExclusiveAudioFocus.value)
            assertTrue(viewModel.speechRecognitionCoordinator.isListening.value)
            assertTrue(viewModel.wakeWordManager.isListening.value)
            assertTrue(viewModel.isPassiveEngineActivelyListening.value)
            assertEquals(VoiceMicOwner.COORDINATOR_PASSIVE, AudioStateMediator.micOwner.value)
            assertFalse(
                "Passive coordinator handoff must NOT emit premature SERVICE_AUDIOFOCUS_ABANDON",
                serviceTraces.any { it.first == "SERVICE_AUDIOFOCUS_ABANDON" }
            )

            // Verify diagnostic telemetry and General Session Log report synchronized states
            val sessionLog = viewModel.buildGeneralSessionLogFile()
            assertTrue(sessionLog.contains("Exclusive Audio Focus Held:    true"))
            assertTrue(sessionLog.contains("Recognizer Listening:          true | WakeManager Listening: true"))

            // 2. Inject stale pause flags + delayed pause intent, then start manual mic dictation -> must NEVER emit SERVICE_SR_READY_ABORTED_PAUSED
            serviceTraces.clear()
            WakeWordVoiceService.setIntentionallyPaused(true)
            val startedManualMic = viewModel.toggleInternalDictation()
            assertTrue(startedManualMic)
            val stalePauseIntent = android.content.Intent(app, WakeWordVoiceService::class.java).apply {
                action = WakeWordVoiceService.ACTION_PAUSE_FOR_INPUT_FOCUS
            }
            service.onStartCommand(stalePauseIntent, 0, 1)
            service.serviceRecognitionListener.onReadyForSpeech(android.os.Bundle())
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            assertFalse(
                "manual_mic_priority_override must NEVER self-abort with SERVICE_SR_READY_ABORTED_PAUSED",
                serviceTraces.any { it.first == "SERVICE_SR_READY_ABORTED_PAUSED" }
            )
            assertTrue(viewModel.isInChatDictationActive.value)
            assertEquals(VoiceMicOwner.DICTATING, AudioStateMediator.micOwner.value)

            // 3. Closing in-chat dictation immediately re-arms passive wake standby without waiting for TTS turn
            serviceTraces.clear()
            val stopped = viewModel.toggleInternalDictation()
            assertFalse(stopped)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            assertTrue(
                "Closing manual mic with Hands-Free active must emit SERVICE_RESUMED_AFTER_UI_MIC",
                serviceTraces.any { it.first == "SERVICE_RESUMED_AFTER_UI_MIC" }
            )
            assertTrue(
                "Passive SpeechRecognitionCoordinator must immediately re-arm after UI mic closes",
                viewModel.speechRecognitionCoordinator.isListening.value
            )
            assertTrue(
                "WakeWordManager must remain synchronized (isListening=true) with coordinator standby",
                viewModel.wakeWordManager.isListening.value
            )
            assertTrue(
                "Passive AudioFocus must be held after returning to PASSIVE_LISTENING",
                viewModel.hasExclusiveAudioFocus.value
            )
            assertEquals(VoiceMicOwner.COORDINATOR_PASSIVE, AudioStateMediator.micOwner.value)

            // 4. External AUDIOFOCUS_LOSS_TRANSIENT -> AUDIOFOCUS_GAIN auto-recovers passive listening after debounce
            WakeWordVoiceService.lastSameProcessServiceAudioFocusRequestEpochMs = 0L
            WakeWordVoiceService.lastSameProcessSpeechRecognizerStartEpochMs = 0L
            Shadows.shadowOf(android.os.Looper.getMainLooper())
                .idleFor(java.time.Duration.ofMillis(900L))
            viewModel.speechRecognitionCoordinator.handleAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertFalse(viewModel.speechRecognitionCoordinator.isListening.value)
            viewModel.speechRecognitionCoordinator.handleAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_GAIN)
            Shadows.shadowOf(android.os.Looper.getMainLooper())
                .idleFor(java.time.Duration.ofMillis(SpeechRecognitionCoordinator.AUDIOFOCUS_GAIN_REARM_DEBOUNCE_MS + 100L))
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue(
                "Passive listening must auto-rearm after AUDIOFOCUS_LOSS_TRANSIENT -> AUDIOFOCUS_GAIN",
                viewModel.speechRecognitionCoordinator.isListening.value
            )
            assertTrue(viewModel.wakeWordManager.isListening.value)
            assertTrue(viewModel.hasExclusiveAudioFocus.value)
        } finally {
            WakeWordVoiceService.onDiagnosticTraceCallback = previousTraceCb
            viewModel.cleanShutdown(null)
            serviceController.destroy()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            shadowPm.removeService(fakeServiceComponent)
        }
    }
}
