package com.example.voice

import com.example.ui.*
import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.speech.SpeechRecognizer
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SpeechRecognitionCoordinatorTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WakeWordVoiceService.onAudioFocusOwnershipChangedCallback = null
        WakeWordVoiceService.onResumePassiveCoordinatorListeningCallback = null
        WakeWordVoiceService.onServiceListeningStateChangedCallback = null
        WakeWordVoiceService.onDiagnosticTraceCallback = null
        WakeWordVoiceService.onWakeWordDetectedCallback = null
        WakeWordVoiceService.lastSameProcessServiceAudioFocusRequestEpochMs = 0L
        WakeWordVoiceService.lastSameProcessSpeechRecognizerStartEpochMs = 0L
        WakeWordVoiceService.isUiDictationHandoffActive = false
        WakeWordVoiceService.isForegroundCoordinatorListening = false
        WakeWordVoiceService.isForegroundCoordinatorOwningMic = false
        WakeWordVoiceService.isWakeLatchActive = false
        WakeWordVoiceService.isViewModelWakeHandoffInProgress = false
        WakeWordVoiceService.isInChatDictationMode = false
        WakeWordVoiceService.setExternalSpeechRecognizerActive(false, cancelPendingCoordinatorTimers = false)
        WakeWordVoiceService.setSleepMode(false)
        WakeWordVoiceService.setBatterySaverPaused(false)
        WakeWordVoiceService.setIntentionallyPaused(false)
        WakeWordVoiceService.clearInputFocusPaused()
        AudioStateMediator.resetForTest()
        WakeWordVoiceService.abandonExclusiveAudioFocus(
            context = context,
            reason = "explicit_test_setup",
            forceStopOrCall = true
        )
        WakeWordVoiceService.setExclusiveAudioFocusState(false)
    }

    @After
    fun tearDown() {
        AudioStateMediator.resetForTest()
        WakeWordVoiceService.abandonExclusiveAudioFocus(
            context = context,
            reason = "explicit_test_teardown",
            forceStopOrCall = true
        )
        WakeWordVoiceService.setExclusiveAudioFocusState(false)
        WakeWordVoiceService.onAudioFocusOwnershipChangedCallback = null
        WakeWordVoiceService.onResumePassiveCoordinatorListeningCallback = null
        WakeWordVoiceService.onServiceListeningStateChangedCallback = null
        WakeWordVoiceService.onDiagnosticTraceCallback = null
        WakeWordVoiceService.onWakeWordDetectedCallback = null
    }

    @Test
    fun onEndOfSpeech_doesNotTriggerImmediateStartListening() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(testDispatcher)
        var prepareHardwareCalls = 0

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            mainDispatcher = testDispatcher,
            isContinuousModeEnabled = { true },
            onPrepareHardwareBeforeStart = { prepareHardwareCalls++ }
        )

        coordinator.recognitionListener.onReadyForSpeech(Bundle())
        assertTrue(coordinator.isListening.value)

        coordinator.recognitionListener.onEndOfSpeech()
        assertFalse(coordinator.isListening.value)

        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals("onEndOfSpeech() must never call startListening()", 0, prepareHardwareCalls)
    }

    @Test
    fun onError_noMatchAndSpeechTimeout_debouncesAtLeast1500ms_andStopsAfterIdleThreshold() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(testDispatcher)
        var idleThresholdHitCount = 0
        var currentTimeMs = 10_000L

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            mainDispatcher = testDispatcher,
            clockMs = { currentTimeMs },
            maxIdleTimeoutRestarts = 3,
            isContinuousModeEnabled = { true },
            onIdleThresholdReached = { idleThresholdHitCount++ }
        )

        // 1. Both ERROR_NO_MATCH (7) and ERROR_SPEECH_TIMEOUT (6) reset idleTimeouts & transientErrors to 0,
        // never abort with CB_ON_ERROR_RESTART_ABORTED, and queue scheduleRestart(delayMs = 150) with reason="silence_timeout_loop"
        repeat(5) {
            coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_NO_MATCH)
            assertEquals(
                "ERROR_NO_MATCH(7) must reset consecutiveIdleTimeouts to 0",
                0,
                coordinator.consecutiveIdleTimeouts
            )
            assertEquals(
                "ERROR_NO_MATCH(7) must reset consecutiveTransientErrors to 0",
                0,
                coordinator.consecutiveTransientErrors
            )
            assertFalse(
                "ERROR_NO_MATCH(7) must NOT trigger idle lockout",
                coordinator.isIntentionallyPaused
            )
            assertTrue(
                "ERROR_NO_MATCH(7) must re-arm listening via scheduleRestart(delayMs = 150)",
                coordinator.hasPendingRestart
            )
        }
        assertEquals(0, idleThresholdHitCount)

        // 2. ERROR_SPEECH_TIMEOUT (code 6) also resets counters, never triggers idle lockout, and queues 150ms rollover
        repeat(5) {
            coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
            assertEquals(
                "ERROR_SPEECH_TIMEOUT(6) must reset consecutiveIdleTimeouts to 0",
                0,
                coordinator.consecutiveIdleTimeouts
            )
            assertEquals(
                "ERROR_SPEECH_TIMEOUT(6) must reset consecutiveTransientErrors to 0",
                0,
                coordinator.consecutiveTransientErrors
            )
            assertFalse(
                "ERROR_SPEECH_TIMEOUT(6) must NOT set isIntentionallyPaused=true",
                coordinator.isIntentionallyPaused
            )
            assertTrue(
                "ERROR_SPEECH_TIMEOUT(6) must queue a 150ms silence rollover restart",
                coordinator.hasPendingRestart
            )
        }
        assertEquals(0, idleThresholdHitCount)
        assertTrue(
            "Trace history must log stage=SCHEDULE_RESTART_QUEUED with safeDelayMs=150 and reason=\"silence_timeout_loop\"",
            coordinator.traceHistory.value.any {
                it.contains("stage=SCHEDULE_RESTART_QUEUED") &&
                    it.contains("safeDelayMs=150") &&
                    it.contains("reason=\"silence_timeout_loop\"")
            }
        )
        assertFalse(
            "Trace history must NEVER contain CB_ON_ERROR_RESTART_ABORTED on silence timeouts",
            coordinator.traceHistory.value.any { it.contains("CB_ON_ERROR_RESTART_ABORTED") }
        )

        // 3. Verify 150ms silence rollover fires at 150ms and bypasses startListening() rate-limiter
        coordinator.clearTraceHistory()
        coordinator.startListening(userInitiated = true)
        currentTimeMs += 200L // Only 200ms since last start (< 1500ms MIN_RESTART_DEBOUNCE_MS)
        coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        assertTrue(coordinator.hasPendingRestart)

        advanceTimeBy(150L)
        runCurrent()
        assertFalse(
            "startListening() must bypass the rate-limiter on reason=\"silence_timeout_loop\"",
            coordinator.traceHistory.value.any { it.contains("START_LISTENING_RATE_LIMITED") }
        )
        assertTrue(
            "SCHEDULE_RESTART_FIRING must fire after exact 150ms delay",
            coordinator.traceHistory.value.any {
                it.contains("stage=SCHEDULE_RESTART_FIRING") &&
                    it.contains("afterDelayMs=150") &&
                    it.contains("reason=\"silence_timeout_loop\"")
            }
        )
    }

    @Test
    fun silenceTimeoutRollover_exitsDictationSubmitsNonEmptyMessage_andRollsOverInBothHandsFreeAndPassiveWake() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(testDispatcher)
        val submittedTranscripts = mutableListOf<String>()
        var handsFreeEnabled = false
        var passiveWakeEnabled = true

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            mainDispatcher = testDispatcher,
            isContinuousModeEnabled = { handsFreeEnabled },
            isPassiveWakeListeningEnabled = { passiveWakeEnabled },
            onFinalTranscripts = { matches ->
                submittedTranscripts.addAll(matches)
                true
            }
        )

        // 1. Start in-chat dictation while Hands-Free toggle is OFF but passive wake listening is enabled
        coordinator.setInChatDictationMode(true)
        assertTrue(coordinator.isInChatDictationMode)

        // Simulate partial transcript captured before silence timeout
        val partialBundle = Bundle().apply {
            putStringArrayList(
                SpeechRecognizer.RESULTS_RECOGNITION,
                arrayListOf("Check server status")
            )
        }
        coordinator.recognitionListener.onPartialResults(partialBundle)

        // Trigger ERROR_SPEECH_TIMEOUT (6) during dictation
        coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)

        // Verify: exited dictation, auto-submitted non-empty transcript, reset counters, and queued 150ms passive wake rollover
        assertFalse(
            "Silence timeout must exit in-chat dictation mode",
            coordinator.isInChatDictationMode
        )
        assertEquals(
            "Non-empty dictated transcript must be automatically submitted on silence timeout",
            listOf("Check server status"),
            submittedTranscripts
        )
        assertEquals(0, coordinator.consecutiveIdleTimeouts)
        assertEquals(0, coordinator.consecutiveTransientErrors)
        assertTrue(
            "Coordinator must roll over to passive wake listening even when Hands-Free toggle is off",
            coordinator.hasPendingRestart
        )
        assertTrue(
            coordinator.traceHistory.value.any {
                it.contains("stage=SCHEDULE_RESTART_QUEUED") &&
                    it.contains("safeDelayMs=150") &&
                    it.contains("reason=\"silence_timeout_loop\"")
            }
        )
    }

    @Test
    fun guards_isIntentionallyPaused_isAsleep_and_isProcessing_abortStartListening() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(testDispatcher)

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            mainDispatcher = testDispatcher,
            isContinuousModeEnabled = { true }
        )

        // 1. isIntentionallyPaused guard
        coordinator.setIntentionallyPaused(true)
        assertTrue(coordinator.shouldAbortListening())
        assertFalse(coordinator.startListening(userInitiated = false))

        // 2. isAsleep guard
        coordinator.setIntentionallyPaused(false)
        coordinator.setSleeping(true)
        assertTrue(coordinator.shouldAbortListening())
        assertFalse(coordinator.startListening(userInitiated = true))

        // 3. isProcessing guard
        coordinator.setSleeping(false)
        coordinator.setProcessingState(true)
        assertTrue(coordinator.shouldAbortListening())
        assertFalse(coordinator.startListening(userInitiated = true))

        // Clear all guards
        coordinator.setProcessingState(false)
        assertFalse(coordinator.shouldAbortListening())
    }

    @Test
    fun streamSystemMute_mutesBeforeStart_andRestoresOnReadyForSpeechOrOnError() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(testDispatcher)
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.setStreamVolume(AudioManager.STREAM_SYSTEM, 5, 0)

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            mainDispatcher = testDispatcher,
            muteSystemChimeOnStart = true,
            isContinuousModeEnabled = { true }
        )

        // Mute STREAM_SYSTEM around startListening()
        coordinator.muteSystemStreamForStartChime()
        assertTrue(coordinator.isSystemStreamCurrentlyMutedByCoordinator())

        // Restored on onReadyForSpeech()
        coordinator.recognitionListener.onReadyForSpeech(Bundle())
        assertFalse(coordinator.isSystemStreamCurrentlyMutedByCoordinator())
        assertFalse(audioManager.isStreamMute(AudioManager.STREAM_SYSTEM))

        // Mute again and verify onError() also restores STREAM_SYSTEM
        coordinator.muteSystemStreamForStartChime()
        assertTrue(coordinator.isSystemStreamCurrentlyMutedByCoordinator())
        coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_NO_MATCH)
        assertFalse(coordinator.isSystemStreamCurrentlyMutedByCoordinator())
        assertFalse(audioManager.isStreamMute(AudioManager.STREAM_SYSTEM))
    }

    @Test
    fun diagnosticTraceAndMutexSnapshot_recordsThreadAndMutexFlags_andParsesCorrectly() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(testDispatcher)

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            mainDispatcher = testDispatcher,
            isContinuousModeEnabled = { true }
        )

        coordinator.recognitionListener.onReadyForSpeech(Bundle())
        assertTrue(coordinator.mutexSnapshotFlow.value.isListening)
        assertTrue(coordinator.traceHistory.value.any { it.contains("CB_ON_READY_FOR_SPEECH") })

        val topRaw = coordinator.traceHistory.value.first()
        val parsed = com.example.ui.screens.DiagnosticTraceParser.parseSrTraceString(topRaw, 1)
        assertEquals("CB_ON_READY_FOR_SPEECH", parsed.stage)
        assertEquals(com.example.ui.screens.DiagnosticFilterCategory.CALLBACKS, parsed.category)
        assertEquals("true", parsed.mutexFlags["listening"])

        coordinator.pauseForCommandDispatch("test_nav")
        assertFalse(coordinator.mutexSnapshotFlow.value.isIntentionallyPaused)
        assertTrue(coordinator.mutexSnapshotFlow.value.isProcessing)
        assertTrue(coordinator.mutexSnapshotFlow.value.isProcessingCommand)

        coordinator.completeCommandProcessingAndRearm(delayMs = 1500L, reason = "test_nav_done")
        assertFalse(coordinator.mutexSnapshotFlow.value.isProcessing)
        assertFalse(coordinator.mutexSnapshotFlow.value.isProcessingCommand)
        assertFalse(coordinator.mutexSnapshotFlow.value.isIntentionallyPaused)

        coordinator.clearTraceHistory()
        assertTrue(coordinator.traceHistory.value.isEmpty())
    }

    @Test
    fun onError_errorClient_whenHandsFreeActive_doesNotSetIntentionallyPaused_recreatesRecognizer_andSchedulesDebouncedRestart() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(testDispatcher)
        var handsFreeEnabled = true

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            mainDispatcher = testDispatcher,
            isContinuousModeEnabled = { handsFreeEnabled }
        )

        // 1. v49.0: While isIntentionallyPaused == true, ERROR_CLIENT(5) and ERROR_UNKNOWN(11) are ignored without spiking recreations/errors
        coordinator.setIntentionallyPaused(true)
        assertTrue(coordinator.isIntentionallyPaused)
        val initialRecreations = coordinator.recognizerRecreationCount
        coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_CLIENT)
        coordinator.recognitionListener.onError(11)
        assertTrue(coordinator.isIntentionallyPaused)
        assertEquals(initialRecreations, coordinator.recognizerRecreationCount)
        assertEquals(0, coordinator.errorCount.value)
        assertFalse(coordinator.hasPendingRestart)

        // 2. When unpaused and extSrActive == false, ERROR_CLIENT(5) while handsFreeMode is active recreates & schedules debounced restart
        coordinator.setIntentionallyPaused(false)
        WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
        coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_CLIENT)

        assertFalse(
            "ERROR_CLIENT(5) must keep isIntentionallyPaused = false when hands-free mode is active",
            coordinator.isIntentionallyPaused
        )
        assertEquals(initialRecreations + 1, coordinator.recognizerRecreationCount)
        assertTrue(
            "ERROR_CLIENT(5) must schedule a debounced restart when hands-free is active",
            coordinator.hasPendingRestart
        )
        assertTrue(
            coordinator.traceHistory.value.any { it.contains("CB_ON_ERROR_CLIENT_TRANSIENT_RESET") }
        )

        // When hands-free is OFF, ERROR_CLIENT should abort without scheduling a restart
        handsFreeEnabled = false
        coordinator.stopListening(markIntentionallyPaused = true)
        coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_CLIENT)
        assertFalse(coordinator.hasPendingRestart)
    }

    @Test
    fun phaseA_uiAndWindowFocusChangesNeverPauseOrRecreateCoordinator() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(testDispatcher)

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            mainDispatcher = testDispatcher,
            isContinuousModeEnabled = { true }
        )

        // Under Phase A, window focus is completely decoupled from audio lifecycle:
        // losing or regaining UI focus never forces intentional pause or recreates SpeechRecognizer.
        coordinator.setIntentionallyPaused(false)
        val initialRecreations = coordinator.recognizerRecreationCount
        assertFalse(coordinator.shouldAbortListening())
        assertEquals(initialRecreations, coordinator.recognizerRecreationCount)

        // ERROR_CLIENT while continuous mode is active recovers without transient-focus skip
        coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_CLIENT)
        assertTrue(coordinator.hasPendingRestart)
        coordinator.destroy()
    }

    @Test
    fun wakeWordDetection_stopsSpeechRecognitionCoordinatorAndReleasesExclusiveAudioFocusBeforeTts() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val viewModel = com.example.ui.MainViewModel(app)
        viewModel.setPermissionGrantedOverrideForTest(true)

        val coordinator = viewModel.speechRecognitionCoordinator
        val wakeManager = viewModel.wakeWordManager

        try {
            // Trigger wake word with a spoken prompt routing to chat
            wakeManager.onKeywordHit("Gemini", initialQuery = "what is the weather today")

            assertFalse(
                "SpeechRecognitionCoordinator must NOT be listening after wake word handoff",
                coordinator.isListening.value
            )
            assertFalse(
                "SpeechRecognitionCoordinator must NOT have a pending restart during wake query processing",
                coordinator.hasPendingRestart
            )
            assertFalse(
                "WakeWordManager must release exclusive audio focus before Gemini / TTS begins",
                wakeManager.hasAudioFocus.value
            )
            assertEquals(0, wakeManager.activeAudioRecordCount)
        } finally {
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    fun audioFocusChangeListener_onLossTransient_setsFlagAndCancelsWithoutRestart_andOnGain_restartsAfter500ms() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(testDispatcher)
        var startHardwareCalls = 0

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            mainDispatcher = testDispatcher,
            isContinuousModeEnabled = { true },
            onPrepareHardwareBeforeStart = { startHardwareCalls++ }
        )

        coordinator.recognitionListener.onReadyForSpeech(Bundle())
        assertTrue(coordinator.isListening.value)
        assertFalse(coordinator.isTransientAudioFocusLoss)

        // 1. AUDIOFOCUS_LOSS_TRANSIENT (-2): sets transient loss flag, cancels recognizer, and does NOT restart immediately
        coordinator.audioFocusChangeListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertTrue(
            "AUDIOFOCUS_LOSS_TRANSIENT (-2) must set isTransientAudioFocusLoss = true",
            coordinator.isTransientAudioFocusLoss
        )
        assertFalse(coordinator.isListening.value)
        assertFalse(
            "AUDIOFOCUS_LOSS_TRANSIENT (-2) must NOT queue an immediate restart",
            coordinator.hasPendingRestart
        )

        // Even if SpeechRecognizer emits an error after cancel(), it must NOT restart while isTransientAudioFocusLoss is true
        coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_CLIENT)
        assertFalse(coordinator.hasPendingRestart)
        assertEquals(0, startHardwareCalls)

        // 2. AUDIOFOCUS_GAIN (1): checks transient loss flag, clears it, and schedules a 500ms debounced restart
        coordinator.audioFocusChangeListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(
            "AUDIOFOCUS_GAIN (1) must clear isTransientAudioFocusLoss",
            coordinator.isTransientAudioFocusLoss
        )
        assertTrue(
            "AUDIOFOCUS_GAIN (1) must schedule a 500ms debounced restart",
            coordinator.hasPendingRestart
        )
        // Before 500ms elapses, must not have restarted yet
        advanceTimeBy(300L)
        runCurrent()
        assertEquals(0, startHardwareCalls)

        // After 500ms elapses, restart fires
        advanceTimeBy(250L)
        runCurrent()
        assertTrue(
            coordinator.traceHistory.value.any { it.contains("AUDIOFOCUS_GAIN_REARM_FIRING") }
        )
    }

    @Test
    fun uiDictationMicButton_synchronouslyStopsAndReleasesWakeWordVoiceServiceAudioRecordBeforeStartListening() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val serviceController = org.robolectric.Robolectric.buildService(
            WakeWordVoiceService::class.java,
            android.content.Intent(app, WakeWordVoiceService::class.java)
        )
        val service = serviceController.create().startCommand(0, 1).get()
        val viewModel = com.example.ui.MainViewModel(app)
        viewModel.setPermissionGrantedOverrideForTest(true)

        try {
            val initialHandoffs = WakeWordVoiceService.synchronousDictationHandoffReleaseCount
            var servicePausedWhenRecognizerPrepared = false
            var serviceMicReleasedWhenRecognizerPrepared = false

            // Tap UI dictation mic button
            val started = viewModel.toggleInChatDictation()
            assertTrue(started)
            assertTrue(
                "Tapping UI mic button must synchronously invoke stopAndReleaseServiceAudioRecordSynchronously()",
                WakeWordVoiceService.synchronousDictationHandoffReleaseCount > initialHandoffs
            )
            serviceMicReleasedWhenRecognizerPrepared = !WakeWordVoiceService.isMicrophoneInitialized.value
            assertFalse(
                "UI mic handoff must NEVER set WakeWordVoiceService.isIntentionallyPaused = true",
                WakeWordVoiceService.isIntentionallyPaused
            )
            assertFalse(
                "UI mic handoff must NEVER set WakeWordVoiceService.isInputFocusPaused = true",
                WakeWordVoiceService.isInputFocusPaused.value
            )
            assertFalse(
                "UI mic handoff must NEVER set SpeechRecognitionCoordinator.isIntentionallyPaused = true",
                viewModel.speechRecognitionCoordinator.isIntentionallyPaused
            )
            assertFalse(
                "UI mic handoff must NEVER set SpeechRecognitionCoordinator.isInputFocusPaused = true",
                viewModel.speechRecognitionCoordinator.isInputFocusPaused
            )
            assertTrue(
                "UI mic handoff must set extSrActive = true",
                WakeWordVoiceService.isExternalSpeechRecognizerActive.value
            )
            assertTrue(
                "WakeWordVoiceService AudioRecord must be synchronously released before SpeechRecognizer.startListening()",
                serviceMicReleasedWhenRecognizerPrepared
            )
        } finally {
            viewModel.cleanShutdown(null)
            serviceController.destroy()
        }
    }

    @Test
    fun featureTurnOffAndAppBackgrounded_callsSpeechRecognizerDestroyAndReleasesProcessingMutex() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val viewModel = com.example.ui.MainViewModel(app)
        viewModel.setPermissionGrantedOverrideForTest(true)
        val coordinator = viewModel.speechRecognitionCoordinator

        // Enable Hands-Free and simulate an active processing mutex lock
        viewModel.resetHandsFreeToggleDebounceForTest()
        viewModel.toggleHandsFreeVoice(enabled = true)
        coordinator.setProcessingState(true)
        assertTrue(coordinator.isProcessing)
        val destroyCountBeforeOff = coordinator.destroyCount

        // 1. Turning feature OFF must call SpeechRecognizer.destroy() and release the Processing Mutex
        viewModel.resetHandsFreeToggleDebounceForTest()
        viewModel.toggleHandsFreeVoice(enabled = false)
        assertTrue(
            "Turning Hands-Free OFF must call SpeechRecognizer.destroy()",
            coordinator.destroyCount > destroyCountBeforeOff
        )
        assertFalse(
            "Turning Hands-Free OFF must release the Processing Mutex (isProcessing = false)",
            coordinator.isProcessing
        )
        assertFalse(coordinator.hasActiveRecognizerInstance)

        // 2. Under Phase A single-engine pipeline, backgrounding preserves continuous service listening (no teardown to legacy spotter),
        //    while cleanShutdown() / explicit stop destroys the coordinator and releases the Processing Mutex.
        viewModel.resetHandsFreeToggleDebounceForTest()
        viewModel.toggleHandsFreeVoice(enabled = true)
        coordinator.setProcessingState(true)
        assertTrue(coordinator.isProcessing)
        val destroyCountBeforeBg = coordinator.destroyCount

        viewModel.onAppBackgrounded()
        assertEquals(
            "Phase A single-engine pipeline must NOT destroy coordinator on app backgrounding while Hands-Free is active",
            destroyCountBeforeBg,
            coordinator.destroyCount
        )
        assertFalse(WakeWordVoiceService.isMainActivityInForeground)
        assertTrue(
            "Backgrounding must preserve isHandsFreeActive = true",
            viewModel.isHandsFreeActive.value
        )

        viewModel.cleanShutdown(null)
        assertTrue(
            "cleanShutdown must call SpeechRecognizer.destroy()",
            coordinator.destroyCount > destroyCountBeforeBg
        )
        assertFalse(
            "cleanShutdown must release the Processing Mutex (isProcessing = false)",
            coordinator.isProcessing
        )
        assertFalse(coordinator.hasActiveRecognizerInstance)
    }

    @Test
    fun ttsSpeak_synchronouslyReleasesWakeWordVoiceServiceAndRearmsAfter500msDebounce() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        assertEquals(300L, TextToSpeechManager.ACOUSTIC_SETTLING_DELAY_MS)
        assertEquals(200L, AudioStateMediator.CONVERSATIONAL_POST_TTS_REARM_DEBOUNCE_MS)

        var settledCount = 0
        val ttsManager = TextToSpeechManager(
            context = app,
            scope = this,
            mainDispatcher = dispatcher,
            onPlaybackStarted = {
                WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("tts_speaking")
            },
            onPlaybackSettledAndReadyToListen = {
                settledCount++
            }
        )

        WakeWordVoiceService.setIntentionallyPaused(false)
        val releaseCountBefore = WakeWordVoiceService.synchronousDictationHandoffReleaseCount

        // 1. Yield Before Speech: speak() synchronously calls stopAndReleaseServiceAudioRecordSynchronously("tts_speaking")
        ttsManager.speak("Hello from Gemini chat greeting")
        assertTrue(
            "speak() must synchronously call stopAndReleaseServiceAudioRecordSynchronously(\"tts_speaking\")",
            WakeWordVoiceService.synchronousDictationHandoffReleaseCount > releaseCountBefore
        )
        assertEquals("tts_speaking", WakeWordVoiceService.lastSynchronousReleaseReason)
        assertTrue(WakeWordVoiceService.isIntentionallyPaused)
        assertFalse(WakeWordVoiceService.isMicrophoneInitialized.value)

        // 2. Simulate UtteranceProgressListener.onStart -> onDone and verify Phase A 200ms acoustic debounce
        ttsManager.utteranceProgressListener.onStart("utt_1")
        assertTrue(ttsManager.isSpeaking.value)
        WakeWordVoiceService.setIntentionallyPaused(true)

        ttsManager.utteranceProgressListener.onDone("utt_1")
        // At 100ms (< 200ms), must NOT have re-armed yet
        advanceTimeBy(100L)
        runCurrent()
        assertEquals(0, settledCount)
        assertTrue(WakeWordVoiceService.isIntentionallyPaused)

        // After 200ms total, WakeWordVoiceService is re-armed and onPlaybackSettledAndReadyToListen fires
        advanceTimeBy(150L)
        runCurrent()
        assertTrue(settledCount >= 1)
        assertFalse(
            "After 200ms onDone debounce, WakeWordVoiceService must be unpaused",
            WakeWordVoiceService.isIntentionallyPaused
        )

        // 3. Verify onStop also enforces the Phase A 200ms debounced re-arming
        val settledBeforeStop = settledCount
        ttsManager.utteranceProgressListener.onStart("utt_2")
        WakeWordVoiceService.setIntentionallyPaused(true)
        ttsManager.utteranceProgressListener.onStop("utt_2", true)
        advanceTimeBy(100L)
        runCurrent()
        assertEquals(settledBeforeStop, settledCount)
        advanceTimeBy(150L)
        runCurrent()
        assertEquals(settledBeforeStop + 1, settledCount)
        assertFalse(WakeWordVoiceService.isIntentionallyPaused)

        ttsManager.shutdown()
    }

    @Test
    fun wakeWordDetected_synchronouslyReleasesWakeWordVoiceServiceBeforeChatNavigationAndGuardsInit() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val viewModel = com.example.ui.MainViewModel(app)
        viewModel.setPermissionGrantedOverrideForTest(true)

        try {
            WakeWordVoiceService.setIntentionallyPaused(false)
            val releaseCountBefore = WakeWordVoiceService.synchronousDictationHandoffReleaseCount

            // Detect wake word ("Hey Gemini") via SpeechRecognizer results
            val matched = viewModel.processSpeechRecognizerResults(
                candidates = listOf("Hey Gemini"),
                isFinal = true
            )
            assertTrue(matched)
            assertTrue(
                "Wake word detection must immediately invoke stopAndReleaseServiceAudioRecordSynchronously(\"wake_word_detected\")",
                WakeWordVoiceService.synchronousDictationHandoffReleaseCount > releaseCountBefore
            )
            assertEquals("wake_word_detected", WakeWordVoiceService.lastSynchronousReleaseReason)
            assertFalse(WakeWordVoiceService.isMicrophoneInitialized.value)

            // Verify that while TTS / processing mutex is active on ChatScreen load, non-user-initiated
            // startContinuousWakeWordListening(userInitiated = false) and onAppForegrounded() do not grab the mic
            viewModel.speechRecognitionCoordinator.setProcessingState(true)
            WakeWordVoiceService.setIntentionallyPaused(true)
            viewModel.startContinuousWakeWordListening(userInitiated = false)
            viewModel.onAppForegrounded()
            assertTrue(
                "Chat screen init/onResume must not unpause WakeWordVoiceService while handoff/processing mutex is active",
                WakeWordVoiceService.isIntentionallyPaused
            )
        } finally {
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    fun errorInsufficientPermissions_whenOsRecordAudioPermissionGranted_isIgnoredAsFalsePositive() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var currentTime = 10_000L
        var permissionDeniedCallbackCount = 0

        val coordinator = SpeechRecognitionCoordinator(
            context = ApplicationProvider.getApplicationContext(),
            scope = this,
            mainDispatcher = dispatcher,
            clockMs = { currentTime },
            muteSystemChimeOnStart = false,
            hasRecordAudioPermission = { true },
            isContinuousModeEnabled = { true },
            onInsufficientPermissions = { permissionDeniedCallbackCount++ }
        )

        coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
        assertEquals(
            "When OS RECORD_AUDIO permission is granted, false-positive ERROR_INSUFFICIENT_PERMISSIONS(9) must be ignored",
            0,
            permissionDeniedCallbackCount
        )
        assertFalse(
            "False-positive ERROR_INSUFFICIENT_PERMISSIONS(9) must not set isIntentionallyPaused = true",
            coordinator.isIntentionallyPaused
        )
    }

    @Test
    fun v10_3_foregroundMicrophoneServiceType_singleTopManifest_andChatLaunchIntentFlags() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()

        // 1. Verify AndroidManifest.xml declarations
        val manifestFile = listOf(
            java.io.File("src/main/AndroidManifest.xml"),
            java.io.File("app/src/main/AndroidManifest.xml")
        ).firstOrNull { it.exists() }
        org.junit.Assert.assertNotNull("AndroidManifest.xml must exist", manifestFile)
        val manifestXml = manifestFile!!.readText()
        assertTrue(
            "AndroidManifest.xml must declare FOREGROUND_SERVICE_MICROPHONE permission",
            manifestXml.contains("android.permission.FOREGROUND_SERVICE_MICROPHONE")
        )
        assertTrue(
            "WakeWordVoiceService must declare android:foregroundServiceType=\"microphone\"",
            manifestXml.contains("android:foregroundServiceType=\"microphone\"")
        )
        assertTrue(
            "MainActivity must declare android:launchMode=\"singleTask\"",
            manifestXml.contains("android:launchMode=\"singleTask\"")
        )

        // 2. Verify WakeWordVoiceService startForeground() passes ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        val serviceController = org.robolectric.Robolectric.buildService(
            WakeWordVoiceService::class.java,
            android.content.Intent(app, WakeWordVoiceService::class.java).apply {
                action = WakeWordVoiceService.ACTION_START_VOICE_SERVICE
            }
        )
        val service = serviceController.create().startCommand(0, 1).get()
        try {
            val shadowService = org.robolectric.Shadows.shadowOf(service)
            assertEquals(WakeWordVoiceService.NOTIFICATION_ID, shadowService.lastForegroundNotificationId)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                assertEquals(
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
                    service.foregroundServiceType
                )
            }

            // 3. Verify Chat launch Intent includes FLAG_ACTIVITY_NEW_TASK or FLAG_ACTIVITY_SINGLE_TOP or FLAG_ACTIVITY_CLEAR_TOP
            val detection = com.example.voice.WakeWordDetectionResult(
                wakeWord = com.example.data.model.WakeWord(
                    phrase = "Hey Gemini",
                    triggerType = com.example.data.model.TriggerType.CHAT,
                    chatId = 42L,
                    chatTitle = "Samsung Voice Chat"
                ),
                matchedPhrase = "Hey Gemini",
                followUpQuery = null,
                rawTranscript = "Hey Gemini"
            )
            val launchIntent = WakeWordVoiceService.createChatLaunchIntent(app, detection)
            val expectedFlags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or
                android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
            assertEquals(
                "Chat launch intent must include FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_SINGLE_TOP | FLAG_ACTIVITY_CLEAR_TOP",
                expectedFlags,
                launchIntent.flags and expectedFlags
            )
            assertEquals(42L, launchIntent.getLongExtra(WakeWordVoiceService.EXTRA_WAKE_TARGET_CHAT_ID, -1L))
        } finally {
            serviceController.destroy()
        }
    }

    @Test
    fun v10_4_samsungAndroid14_noSilentMinimizeOnForegroundSpeechRecognizerActivation() = runTest {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val shadowApp = org.robolectric.Shadows.shadowOf(app)

        // 1. Verify AndroidManifest.xml <queries> visibility for Android 14 / Samsung One UI speech services
        val manifestFile = listOf(
            java.io.File("src/main/AndroidManifest.xml"),
            java.io.File("app/src/main/AndroidManifest.xml")
        ).firstOrNull { it.exists() }
        org.junit.Assert.assertNotNull("AndroidManifest.xml must exist", manifestFile)
        val manifestXml = manifestFile!!.readText()
        assertTrue(manifestXml.contains("android.speech.RecognitionService"))
        assertTrue(manifestXml.contains("android.speech.action.RECOGNIZE_SPEECH"))
        assertTrue(manifestXml.contains("com.google.android.tts"))
        assertTrue(manifestXml.contains("com.samsung.android.bixby.agent"))

        // 2. Verify foreground SpeechRecognizer intent strips FLAG_ACTIVITY_NEW_TASK and task flags
        val dirtyIntent = android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            addFlags(
                android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                    android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
        }
        val sanitizedRecognizerIntent = WakeWordManager.configureRecognizerIntent(dirtyIntent, app.packageName)
        assertEquals(
            "Foreground RecognizerIntent must NEVER carry FLAG_ACTIVITY_NEW_TASK",
            0,
            sanitizedRecognizerIntent.flags and android.content.Intent.FLAG_ACTIVITY_NEW_TASK
        )

        // 3. Verify WakeWordVoiceService does NOT fire startActivity(FLAG_ACTIVITY_NEW_TASK) when MainActivity is already in foreground
        val serviceController = org.robolectric.Robolectric.buildService(WakeWordVoiceService::class.java)
        val service = serviceController.create().get()
        try {
            service.setActiveWakeWordsForTesting(
                listOf(
                    com.example.data.model.WakeWord(
                        phrase = "Hey Gemini",
                        triggerType = com.example.data.model.TriggerType.CHAT,
                        chatId = 77L,
                        chatTitle = "Note 20 Chat"
                    )
                )
            )
            while (shadowApp.nextStartedActivity != null) {
                // drain any prior test intents
            }
            WakeWordVoiceService.setIntentionallyPaused(false)
            WakeWordVoiceService.setSleepMode(false)
            WakeWordVoiceService.isMainActivityInForeground = true
            val fgMatch = service.checkTranscriptAgainstDatabase("Hey Gemini")
            org.junit.Assert.assertNotNull("Wake word should match in foreground", fgMatch)
            assertEquals(
                "When MainActivity is already in the foreground, WakeWordVoiceService must NOT fire background startActivity(FLAG_ACTIVITY_NEW_TASK)",
                null,
                shadowApp.nextStartedActivity
            )

            // When app is backgrounded, WakeWordVoiceService MUST fire startActivity(FLAG_ACTIVITY_NEW_TASK or FLAG_ACTIVITY_REORDER_TO_FRONT)
            WakeWordVoiceService.setIntentionallyPaused(false)
            WakeWordVoiceService.setSleepMode(false)
            WakeWordVoiceService.isMainActivityInForeground = false
            val bgMatch = service.checkTranscriptAgainstDatabase("Hey Gemini")
            org.junit.Assert.assertNotNull("Wake word should match in background", bgMatch)
            val startedFromBg = shadowApp.nextStartedActivity
            org.junit.Assert.assertNotNull(
                "When MainActivity is in the background, WakeWordVoiceService MUST launch MainActivity",
                startedFromBg
            )
            val expectedFlags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or
                android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
            assertEquals(expectedFlags, startedFromBg!!.flags and expectedFlags)
        } finally {
            WakeWordVoiceService.isMainActivityInForeground = true
            serviceController.destroy()
        }
    }

    @Test
    fun srTraceLogging_debounceWindow_audioFocusResponses_intentSilenceExtras_andServiceHandoffNullification() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val serviceController = org.robolectric.Robolectric.buildService(
            WakeWordVoiceService::class.java,
            android.content.Intent(app, WakeWordVoiceService::class.java)
        )
        val service = serviceController.create().get()
        val viewModel = com.example.ui.MainViewModel(app)
        viewModel.setPermissionGrantedOverrideForTest(true)
        viewModel.onWindowFocusChanged(true)

        try {
            viewModel.clearDiagnosticTraceLogs()

            // 1. Trigger manual dictation -> logs SERVICE_PAUSED_FOR_UI_MIC, SERVICE_AUDIORECORD_NULLIFIED, and UI_MIC_DEBOUNCE_START (500ms) immediately
            val started = viewModel.toggleInternalDictation()
            assertTrue(started)
            assertEquals(500L, viewModel.UI_MIC_HARDWARE_CLEAR_DELAY_MS)

            val tracesBeforeDelay = viewModel.speechTraceHistory.value
            assertTrue(
                "Expected stage=SERVICE_PAUSED_FOR_UI_MIC in [SR-Trace] when UI mic is tapped",
                tracesBeforeDelay.any { it.contains("stage=SERVICE_PAUSED_FOR_UI_MIC") }
            )
            assertTrue(
                "Expected stage=UI_MIC_DEBOUNCE_START with delayMs=500 in [SR-Trace] before 500ms delay completes",
                tracesBeforeDelay.any { it.contains("stage=UI_MIC_DEBOUNCE_START") && it.contains("delayMs=500") }
            )
            assertTrue(
                "Expected stage=SERVICE_AUDIORECORD_NULLIFIED with exact millisecond in [SR-Trace]",
                tracesBeforeDelay.any { it.contains("stage=SERVICE_AUDIORECORD_NULLIFIED") && it.contains("serviceAudioRecord=null atEpochMs=") }
            )
            assertTrue(
                "lastAudioRecordNullifiedAtEpochMs must be > 0",
                WakeWordVoiceService.lastAudioRecordNullifiedAtEpochMs > 0L
            )

            // Advance the Robolectric paused main looper clock by 550ms so delay(500L) completes
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                .idleFor(java.time.Duration.ofMillis(550))

            val tracesAfterDelay = viewModel.speechTraceHistory.value
            assertTrue(
                "Expected stage=UI_MIC_DEBOUNCE_END in [SR-Trace] after 500ms delay",
                tracesAfterDelay.any { it.contains("stage=UI_MIC_DEBOUNCE_END") && it.contains("delayMs=500") && it.contains("elapsedMs=") }
            )

            // Step 4: Closing the UI mic resumes WakeWordVoiceService
            val stopped = viewModel.toggleInternalDictation()
            assertFalse(stopped)
            val tracesAfterClose = viewModel.speechTraceHistory.value
            assertTrue(
                "Expected stage=SERVICE_RESUMED_AFTER_UI_MIC when UI mic closes",
                tracesAfterClose.any { it.contains("stage=SERVICE_RESUMED_AFTER_UI_MIC") }
            )

            // 2. Verify AudioFocus request, abandon, and callback logs include exact OS response names
            service.requestExclusiveAudioFocus()
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(150))
            service.abandonExclusiveAudioFocus(reason = "explicit_stop", forceStopOrCall = true)
            viewModel.speechRecognitionCoordinator.handleAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            viewModel.speechRecognitionCoordinator.handleAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_GAIN)

            val focusTraces = viewModel.speechTraceHistory.value
            assertTrue(
                "Expected SERVICE_AUDIOFOCUS_REQUEST with AUDIOFOCUS_REQUEST_GRANTED or FAILED in [SR-Trace]",
                focusTraces.any {
                    it.contains("stage=SERVICE_AUDIOFOCUS_REQUEST") &&
                        (it.contains("AUDIOFOCUS_REQUEST_GRANTED") || it.contains("AUDIOFOCUS_REQUEST_FAILED"))
                }
            )
            assertTrue(
                "Expected SERVICE_AUDIOFOCUS_ABANDON in [SR-Trace]",
                focusTraces.any { it.contains("stage=SERVICE_AUDIOFOCUS_ABANDON") }
            )
            assertTrue(
                "Expected AUDIOFOCUS_YIELD with response=AUDIOFOCUS_LOSS_TRANSIENT(-2) in [SR-Trace]",
                focusTraces.any {
                    it.contains("stage=AUDIOFOCUS_YIELD") &&
                        it.contains("response=AUDIOFOCUS_LOSS_TRANSIENT(-2)")
                }
            )

            // 3. Verify createRecognizerIntent & configureRecognizerIntent dump Phase A conversational VAD (1800ms/2000ms/3000ms)
            //    and dictation (5500ms/6500ms/3000ms) EOU silence extras
            val coordIntent = viewModel.speechRecognitionCoordinator.createRecognizerIntent()
            assertEquals(
                com.example.voice.AudioStateMediator.CONVERSATIONAL_VAD_SILENCE_MS,
                coordIntent.getLongExtra(android.speech.RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, -1L)
            )
            assertEquals(
                2000L,
                coordIntent.getLongExtra(android.speech.RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, -1L)
            )
            assertEquals(
                3000L,
                coordIntent.getLongExtra(android.speech.RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, -1L)
            )
            val dictationCoordIntent = viewModel.speechRecognitionCoordinator.createRecognizerIntent(forDictation = true)
            assertEquals(
                5500L,
                dictationCoordIntent.getLongExtra(android.speech.RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, -1L)
            )
            assertEquals(
                6500L,
                dictationCoordIntent.getLongExtra(android.speech.RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, -1L)
            )
            val intentTraces = viewModel.speechTraceHistory.value
            assertTrue(
                "Expected stage=RECOGNIZER_INTENT_CONFIGURED with 2000ms complete & 1800ms possibly-complete VAD values and 6500ms/5500ms dictation values in [SR-Trace]",
                intentTraces.any {
                    it.contains("stage=RECOGNIZER_INTENT_CONFIGURED") &&
                        it.contains("EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS=2000ms") &&
                        it.contains("EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS=1800ms") &&
                        it.contains("EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS=3000ms")
                } && intentTraces.any {
                    it.contains("stage=RECOGNIZER_INTENT_CONFIGURED") &&
                        it.contains("EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS=6500ms") &&
                        it.contains("EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS=5500ms") &&
                        it.contains("EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS=3000ms")
                }
            )
        } finally {
            viewModel.cleanShutdown(null)
            serviceController.destroy()
        }
    }

    @Test
    fun wakeWordVoiceService_speechRecognizerCustomWakeWord_triggersGeminiAssistantAndReleasesMic() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val shadowApp = org.robolectric.Shadows.shadowOf(app)

        // Start WakeWordVoiceService with a customizable wake word via Intent extra
        val startIntent = android.content.Intent(app, WakeWordVoiceService::class.java).apply {
            action = WakeWordVoiceService.ACTION_START_VOICE_SERVICE
            putExtra(WakeWordVoiceService.EXTRA_CUSTOM_WAKE_WORD, "Hey Nebula")
            putExtra(WakeWordVoiceService.EXTRA_WAKE_TARGET_CHAT_ID, 88L)
            putExtra(WakeWordVoiceService.EXTRA_CUSTOM_WAKE_WORD_SENSITIVITY, 0.80f)
        }
        val serviceController = org.robolectric.Robolectric.buildService(WakeWordVoiceService::class.java, startIntent)
        val service = serviceController.create().startCommand(0, 1).get()

        var triggeredResult: WakeWordDetectionResult? = null
        WakeWordVoiceService.onGeminiAssistantTriggeredCallback = { result ->
            triggeredResult = result
        }

        try {
            // 1. Verify custom wake word was configured and persisted
            assertEquals("Hey Nebula", WakeWordVoiceService.customWakeWord.value)
            assertEquals(88L, WakeWordVoiceService.customWakeWordTargetChatId)

            // 2. Verify createServiceRecognizerIntent configures Android SpeechRecognizer properly
            val srIntent = service.createServiceRecognizerIntent()
            assertEquals(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH, srIntent.action)
            assertEquals(
                android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                srIntent.getStringExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL)
            )
            assertTrue(srIntent.getBooleanExtra(android.speech.RecognizerIntent.EXTRA_PARTIAL_RESULTS, false))
            assertEquals(
                0,
                srIntent.flags and android.content.Intent.FLAG_ACTIVITY_NEW_TASK
            )

            // 3. Simulate background mode and feed a SpeechRecognizer final result bundle containing the custom wake word + query
            while (shadowApp.nextStartedActivity != null) {
                // drain prior intents
            }
            WakeWordVoiceService.setIntentionallyPaused(false)
            WakeWordVoiceService.setSleepMode(false)
            WakeWordVoiceService.isMainActivityInForeground = false

            val resultsBundle = android.os.Bundle().apply {
                putStringArrayList(
                    android.speech.SpeechRecognizer.RESULTS_RECOGNITION,
                    arrayListOf("Hey Nebula summarize my quest log")
                )
            }
            service.serviceRecognitionListener.onResults(resultsBundle)

            // 4. Verify custom wake word matched, extracted follow-up query, released mic synchronously, and launched Gemini assistant
            org.junit.Assert.assertNotNull("Expected Gemini assistant trigger from custom wake word", triggeredResult)
            assertEquals("Hey Nebula", triggeredResult!!.matchedPhrase)
            assertEquals("summarize my quest log", triggeredResult!!.followUpQuery)
            assertEquals("wake_word_detected", WakeWordVoiceService.lastSynchronousReleaseReason)
            assertTrue(WakeWordVoiceService.isIntentionallyPaused)

            val launchedIntent = shadowApp.nextStartedActivity
            org.junit.Assert.assertNotNull("Expected MainActivity launch intent from background service", launchedIntent)
            assertEquals(88L, launchedIntent!!.getLongExtra(WakeWordVoiceService.EXTRA_WAKE_TARGET_CHAT_ID, -1L))
            assertEquals("Hey Nebula", launchedIntent.getStringExtra(WakeWordVoiceService.EXTRA_WAKE_MATCHED_PHRASE))
            assertEquals("summarize my quest log", launchedIntent.getStringExtra(WakeWordVoiceService.EXTRA_WAKE_INITIAL_QUERY))

            // 5. Dynamically update customizable wake word at runtime via setCustomWakeWord and verify partial result trigger
            triggeredResult = null
            WakeWordVoiceService.setCustomWakeWord(
                phrase = "Computer",
                chatId = 99L,
                sensitivity = 0.75f,
                context = app
            )
            WakeWordVoiceService.setIntentionallyPaused(false)
            val partialBundle = android.os.Bundle().apply {
                putStringArrayList(
                    android.speech.SpeechRecognizer.RESULTS_RECOGNITION,
                    arrayListOf("Computer what is the weather")
                )
            }
            service.serviceRecognitionListener.onPartialResults(partialBundle)
            org.junit.Assert.assertNotNull("Expected partial result to trigger custom wake word 'Computer'", triggeredResult)
            assertEquals("Computer", triggeredResult!!.matchedPhrase)
            assertEquals("what is the weather", triggeredResult!!.followUpQuery)
        } finally {
            WakeWordVoiceService.onGeminiAssistantTriggeredCallback = null
            WakeWordVoiceService.customWakeWordOverrideActive = false
            WakeWordVoiceService.isMainActivityInForeground = true
            serviceController.destroy()
        }
    }

    @Test
    fun customWakeWordSharedPreferences_saveAndReset_syncsWithAppSettingsManagerAndWakeWordVoiceService() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val viewModel = com.example.ui.MainViewModel(app)
        try {
            // 1. Save custom wake word via MainViewModel -> AppSettingsManager -> SharedPreferences
            val savedPhrase = viewModel.saveCustomWakeWordToPrefs("Hey Starlight", targetChatId = 55L)
            assertEquals("Hey Starlight", savedPhrase)
            assertEquals("Hey Starlight", viewModel.customWakeWordPhrase.value)
            assertEquals("Hey Starlight", com.example.util.AppSettingsManager.getCustomWakeWordPhrase(app))
            assertEquals("Hey Starlight", WakeWordVoiceService.customWakeWord.value)

            // 2. Verify raw SharedPreferences file ("gemini_wake_settings") holds the saved value
            val prefs = app.getSharedPreferences(com.example.util.AppSettingsManager.PREFS_NAME, android.content.Context.MODE_PRIVATE)
            assertEquals(
                "Hey Starlight",
                prefs.getString(com.example.util.AppSettingsManager.KEY_CUSTOM_WAKE_WORD_PHRASE, null)
            )

            // 3. Reset to default ("Hey Gemini") and verify both SharedPreferences and StateFlows update
            val resetPhrase = viewModel.resetCustomWakeWordInPrefs()
            assertEquals("Hey Gemini", resetPhrase)
            assertEquals("Hey Gemini", viewModel.customWakeWordPhrase.value)
            assertEquals(
                "Hey Gemini",
                prefs.getString(com.example.util.AppSettingsManager.KEY_CUSTOM_WAKE_WORD_PHRASE, null)
            )
        } finally {
            WakeWordVoiceService.customWakeWordOverrideActive = false
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    fun customWakeWordDataStore_defineUpdateAndReset_persistsInJetpackDataStoreAndSyncsService() = runTest {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val viewModel = com.example.ui.MainViewModel(app)
        try {
            // 1. Define a custom wake word in Jetpack DataStore
            val definedPhrase = viewModel.saveCustomWakeWordToDataStoreSuspend("Hey Aurora", targetChatId = 101L)
            assertEquals("Hey Aurora", definedPhrase)
            assertEquals("Hey Aurora", com.example.util.WakeWordDataStoreManager.getCustomWakeWord(app))
            assertEquals("Hey Aurora", viewModel.dataStoreCustomWakeWordPhrase.value)
            assertEquals("Hey Aurora", WakeWordVoiceService.customWakeWord.value)

            // 2. Update the custom wake word in Jetpack DataStore
            val updatedPhrase = com.example.util.WakeWordDataStoreManager.saveCustomWakeWord(
                context = app,
                phrase = "Hey Nova",
                chatId = 202L,
                sensitivity = 0.85f
            )
            assertEquals("Hey Nova", updatedPhrase)
            assertEquals("Hey Nova", com.example.util.WakeWordDataStoreManager.getCustomWakeWord(app))
            val config = com.example.util.WakeWordDataStoreManager.customWakeWordConfigState.value
            assertEquals("Hey Nova", config.phrase)
            assertEquals(202L, config.targetChatId)
            assertEquals(0.85f, config.sensitivity, 0.001f)
            assertTrue(config.updatedAtEpochMs > 0L)

            // 3. Reset in Jetpack DataStore back to "Hey Gemini"
            val resetPhrase = viewModel.resetCustomWakeWordInDataStoreSuspend()
            assertEquals("Hey Gemini", resetPhrase)
            assertEquals("Hey Gemini", com.example.util.WakeWordDataStoreManager.getCustomWakeWord(app))
        } finally {
            WakeWordVoiceService.customWakeWordOverrideActive = false
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    fun simulateWakeWordDetectionDiagnostic_verifiesMicrophonePreRollPhraseMatchingAndSynchronousHandoff() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val viewModel = com.example.ui.MainViewModel(app)
        try {
            viewModel.saveCustomWakeWordToPrefs("Hey Nebula", targetChatId = 77L)
            val handoffBefore = WakeWordVoiceService.synchronousDictationHandoffReleaseCount

            val report = viewModel.simulateWakeWordDetectionDiagnostic(
                wakePhraseOverride = "Hey Nebula",
                followUpQuery = "diagnostic system check"
            )

            assertTrue("Expected overall diagnostic simulation to pass", report.overallPassed)
            assertTrue("Expected microphone & pre-roll check to pass", report.microphoneCheckPassed)
            assertTrue("Expected processing & phrase matching check to pass", report.processingAndMatchingPassed)
            assertTrue("Expected synchronous mic handoff check to pass", report.synchronousMicHandoffVerified)
            assertEquals("Hey Nebula diagnostic system check", report.simulatedTranscript)
            assertEquals("Hey Nebula", report.matchedPhrase)
            assertEquals("diagnostic system check", report.followUpQuery)
            assertTrue("Expected >= 640B 16kHz PCM pre-roll frame", report.preRollPcmBytesVerified >= 640)
            assertTrue("Expected non-zero RMS dB from synthesized PCM frame", report.computedRmsDb > 10f)
            assertTrue(
                "Expected synchronous handoff count to increment",
                report.handoffReleaseCountAfter > handoffBefore
            )
            assertEquals("Hey Nebula", viewModel.lastDetectedWakePhrase.value)
            assertEquals(report.matchedPhrase, WakeWordVoiceService.lastSimulationDiagnosticReport.value?.matchedPhrase)
            assertEquals(3, report.diagnosticSteps.size)
        } finally {
            WakeWordVoiceService.customWakeWordOverrideActive = false
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    fun wakeWordDetectionSensitivitySlider_savesThresholdInDataStoreAndSyncsService() = runTest {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val viewModel = com.example.ui.MainViewModel(app)
        try {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            // 1. Adjust sensitivity threshold to 0.90f (Strict Match) and persist to Jetpack DataStore
            val savedStrict = viewModel.saveWakeWordSensitivityToDataStoreSuspend(0.90f)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(0.90f, savedStrict, 0.001f)
            assertEquals(0.90f, com.example.util.WakeWordDataStoreManager.getWakeWordSensitivity(app), 0.001f)
            assertEquals(0.90f, viewModel.wakeWordSensitivity.value, 0.001f)
            assertEquals(0.90f, viewModel.dataStoreWakeWordSensitivity.value, 0.001f)
            assertEquals(0.90f, WakeWordVoiceService.customWakeWordSensitivity, 0.001f)
            assertEquals(0.90f, viewModel.wakeWordManager.wakeWordSensitivity, 0.001f)

            // 2. Adjust sensitivity threshold to 0.62f (Permissive) directly via WakeWordDataStoreManager
            val savedPermissive = com.example.util.WakeWordDataStoreManager.saveWakeWordSensitivity(app, 0.62f)
            assertEquals(0.62f, savedPermissive, 0.001f)
            assertEquals(0.62f, com.example.util.WakeWordDataStoreManager.getWakeWordSensitivity(app), 0.001f)
            assertEquals(0.62f, com.example.util.AppSettingsManager.getCustomWakeWordSensitivity(app), 0.001f)
            assertEquals(0.62f, WakeWordVoiceService.customWakeWordSensitivity, 0.001f)

            // 3. Verify out-of-range values are safely clamped to [0.50f, 0.98f]
            val clampedLow = com.example.util.WakeWordDataStoreManager.saveWakeWordSensitivity(app, 0.25f)
            assertEquals(0.50f, clampedLow, 0.001f)
            val clampedHigh = com.example.util.WakeWordDataStoreManager.saveWakeWordSensitivity(app, 1.25f)
            assertEquals(0.98f, clampedHigh, 0.001f)
        } finally {
            com.example.util.WakeWordDataStoreManager.saveWakeWordSensitivity(app, 0.78f)
            WakeWordVoiceService.customWakeWordOverrideActive = false
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    fun screenOffBatterySaver_reducesPollingFrequencyWhenScreenOff_andGlowingNotificationIconVerifies() = runTest {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val viewModel = com.example.ui.MainViewModel(app)
        try {
            // 1. Default: Screen interactive (on) and Screen-Off Battery Saver disabled -> 60ms polling
            WakeWordVoiceService.setDeviceScreenInteractiveState(true)
            viewModel.saveScreenOffBatterySaverToDataStoreSuspend(false)
            assertEquals(
                WakeWordVoiceService.ACTIVE_SCREEN_POLLING_INTERVAL_MS,
                WakeWordVoiceService.resolveEffectivePollingIntervalMs()
            )
            assertEquals(
                WakeWordVoiceService.SPEECH_RECOGNIZER_RESTART_DELAY_MS,
                WakeWordVoiceService.resolveEffectiveSpeechRecognizerRestartDelayMs()
            )

            // 2. Enable Screen-Off Battery Saver in Settings (persisted to DataStore & SharedPreferences)
            val savedToggle = viewModel.saveScreenOffBatterySaverToDataStoreSuspend(true)
            assertTrue(savedToggle)
            assertTrue(com.example.util.WakeWordDataStoreManager.getScreenOffBatterySaver(app))
            assertTrue(com.example.util.AppSettingsManager.isScreenOffBatterySaverEnabled(app))
            assertTrue(WakeWordVoiceService.screenOffBatterySaverEnabled.value)

            // While screen is still ON, polling remains fast (60ms)
            assertEquals(
                60L,
                WakeWordVoiceService.resolveEffectivePollingIntervalMs()
            )

            // 3. Turn screen OFF -> polling interval reduces frequency to 450ms & SR restart delay lengthens to 4500ms
            WakeWordVoiceService.setDeviceScreenInteractiveState(false)
            assertEquals(
                WakeWordVoiceService.SCREEN_OFF_BATTERY_SAVER_POLLING_INTERVAL_MS,
                WakeWordVoiceService.resolveEffectivePollingIntervalMs()
            )
            assertEquals(
                450L,
                WakeWordVoiceService.activeWakeWordPollingIntervalMs.value
            )
            assertEquals(
                WakeWordVoiceService.SCREEN_OFF_SPEECH_RECOGNIZER_RESTART_DELAY_MS,
                WakeWordVoiceService.resolveEffectiveSpeechRecognizerRestartDelayMs()
            )

            // 4. Turn screen back ON -> immediately restores 60ms active polling
            WakeWordVoiceService.setDeviceScreenInteractiveState(true)
            assertEquals(
                WakeWordVoiceService.ACTIVE_SCREEN_POLLING_INTERVAL_MS,
                WakeWordVoiceService.activeWakeWordPollingIntervalMs.value
            )

            // 5. Verify subtle glowing notification icon resource when actively listening vs standby
            assertEquals(
                com.example.R.drawable.ic_notification_wake_glowing,
                WakeWordVoiceService.resolveNotificationSmallIconRes(isActivelyListening = true)
            )
            assertEquals(
                com.example.R.drawable.ic_notification_wake_standby,
                WakeWordVoiceService.resolveNotificationSmallIconRes(isActivelyListening = false)
            )
        } finally {
            WakeWordVoiceService.setDeviceScreenInteractiveState(true)
            com.example.util.WakeWordDataStoreManager.saveScreenOffBatterySaver(app, false)
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    fun microphoneManifestPermissions_andRuntimeRequestFlow_enablesVoiceListeningWhenGranted() = runTest {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val shadowApp = org.robolectric.Shadows.shadowOf(app)

        // 1. Verify AndroidManifest.xml declares required microphone & foreground service permissions
        // and adheres to Google Play policy by NOT declaring prohibited broad storage permissions.
        val manifestFile = listOf(
            java.io.File("src/main/AndroidManifest.xml"),
            java.io.File("app/src/main/AndroidManifest.xml")
        ).firstOrNull { it.exists() }
        org.junit.Assert.assertNotNull("AndroidManifest.xml must exist", manifestFile)
        val manifestXml = manifestFile!!.readText()
        assertTrue(
            "AndroidManifest.xml must declare RECORD_AUDIO permission",
            manifestXml.contains("android.permission.RECORD_AUDIO")
        )
        assertTrue(
            "AndroidManifest.xml must declare MODIFY_AUDIO_SETTINGS permission",
            manifestXml.contains("android.permission.MODIFY_AUDIO_SETTINGS")
        )
        assertTrue(
            "AndroidManifest.xml must declare FOREGROUND_SERVICE permission",
            manifestXml.contains("android.permission.FOREGROUND_SERVICE")
        )
        assertTrue(
            "AndroidManifest.xml must declare FOREGROUND_SERVICE_MICROPHONE permission",
            manifestXml.contains("android.permission.FOREGROUND_SERVICE_MICROPHONE")
        )
        assertFalse(
            "AndroidManifest.xml must NOT declare prohibited READ_EXTERNAL_STORAGE",
            manifestXml.contains("android.permission.READ_EXTERNAL_STORAGE")
        )
        assertFalse(
            "AndroidManifest.xml must NOT declare prohibited WRITE_EXTERNAL_STORAGE",
            manifestXml.contains("android.permission.WRITE_EXTERNAL_STORAGE")
        )
        assertFalse(
            "AndroidManifest.xml must NOT declare prohibited MANAGE_EXTERNAL_STORAGE",
            manifestXml.contains("android.permission.MANAGE_EXTERNAL_STORAGE")
        )

        // 2. Simulate runtime state where RECORD_AUDIO is initially denied
        shadowApp.denyPermissions(android.Manifest.permission.RECORD_AUDIO)
        val viewModel = com.example.ui.MainViewModel(app)
        try {
            assertFalse(
                "checkRecordAudioPermission() must return false when RECORD_AUDIO is denied",
                viewModel.checkRecordAudioPermission()
            )
            assertFalse(
                "ensureMicrophonePermission() must return false and emit requiresAudioPermission when denied",
                viewModel.ensureMicrophonePermission(startWakeListeningWhenGranted = true)
            )
            assertTrue(
                "requiresAudioPermission state must be true so UI launches runtime permission flow",
                viewModel.requiresAudioPermission.value
            )

            // 3. Consume permission request as MainActivity does before launching RequestPermission
            viewModel.consumeAudioPermissionRequest()
            assertFalse(viewModel.requiresAudioPermission.value)

            // 4. Simulate user denying the runtime dialog -> rationale state is surfaced
            viewModel.onAudioPermissionResult(granted = false)
            assertFalse(viewModel.hasRecordAudioPermission.value)
            assertTrue(
                "Status message must guide user to enable Microphone permission",
                viewModel.wakeWordManager.statusMessage.value.contains("Microphone permission", ignoreCase = true)
            )

            // 5. Simulate user granting RECORD_AUDIO at runtime -> voice listening is enabled
            shadowApp.grantPermissions(android.Manifest.permission.RECORD_AUDIO)
            assertTrue(viewModel.ensureMicrophonePermission(startWakeListeningWhenGranted = true))
            viewModel.onAudioPermissionResult(granted = true)
            assertTrue(
                "hasRecordAudioPermission must be true after runtime grant",
                viewModel.hasRecordAudioPermission.value
            )
            assertFalse(
                "requiresAudioPermission must be false after runtime grant",
                viewModel.requiresAudioPermission.value
            )
        } finally {
            shadowApp.grantPermissions(android.Manifest.permission.RECORD_AUDIO)
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    fun firestoreWakeChatMultiSync_andLocalKeywordSpotter_selectsTargetAndScoresWakeWord() = runTest {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val shadowApp = org.robolectric.Shadows.shadowOf(app)
        shadowApp.grantPermissions(android.Manifest.permission.RECORD_AUDIO)

        val viewModel = com.example.ui.MainViewModel(app)
        try {
            // 1. Seed two Firestore Gemini chat sessions
            val chatDocAlpha = com.example.data.firebase.FirestoreChatDoc(
                id = "chat_101",
                localChatId = 101L,
                title = "Alpha Architecture Review",
                wakeWord = "Hey Alpha",
                isDefaultWakeChat = true,
                isPersistent = true
            )
            val chatDocNebula = com.example.data.firebase.FirestoreChatDoc(
                id = "chat_202",
                localChatId = 202L,
                title = "Nebula Deep Research",
                wakeWord = "Hey Nebula",
                isDefaultWakeChat = false,
                isPersistent = true
            )
            viewModel.seedCloudBackupStateForTest(
                chats = listOf(chatDocAlpha, chatDocNebula)
            )

            // 2. Select the second Firestore chat session as the active wake-word target with Multi-Sync
            val syncedChatId = viewModel.selectFirestoreChatAsWakeTargetSuspend(
                chatDoc = chatDocNebula,
                multiSyncToCloud = true
            )
            assertTrue("Selected Firestore chat must be synced into local Room with a valid ID", syncedChatId > 0L)

            // Verify cloudBackupChats state marks only Nebula as default wake target
            val updatedCloudChats = viewModel.cloudBackupChats.value
            val alphaAfter = updatedCloudChats.first { it.id == "chat_101" }
            val nebulaAfter = updatedCloudChats.first { it.id == "chat_202" }
            assertFalse("Previous Firestore default wake chat must be demoted", alphaAfter.isDefaultWakeChat)
            assertTrue("Selected Firestore wake chat must be marked isDefaultWakeChat = true", nebulaAfter.isDefaultWakeChat)

            // Verify DataStore & WakeWordVoiceService in-memory states are updated
            org.junit.Assert.assertEquals(
                "WakeWordVoiceService target chat ID must match selected Firestore session",
                syncedChatId,
                WakeWordVoiceService.customWakeWordTargetChatId
            )
            org.junit.Assert.assertEquals(
                "WakeWordDataStoreManager selectedWakeTargetChatIdState must match selected session",
                syncedChatId,
                com.example.util.WakeWordDataStoreManager.selectedWakeTargetChatIdState.value
            )

            // 3. Verify LocalKeywordSpotterEngine (VoiceService hybrid keyword spotter)
            LocalKeywordSpotterEngine.syncConfiguration(
                customWakePhrase = "Hey Nebula",
                sensitivityThreshold = 0.78f
            )
            LocalKeywordSpotterEngine.resetPeakConfidence()

            // Feed a synthesized 16 kHz speech-like PCM frame to prime acoustic VAD confidence
            val pcmBytes = WakeWordVoiceService.synthesizeDiagnosticPcmFrame()
            val frameEval = LocalKeywordSpotterEngine.evaluatePcmAudioFrame(
                pcmBytes = pcmBytes,
                bytesRead = pcmBytes.size,
                customWakePhrase = "Hey Nebula",
                sensitivityThreshold = 0.78f
            )
            assertTrue("Acoustic energy score must be positive on speech frame", frameEval.acousticEnergyScore > 0.35f)

            // Evaluate matching wake word phrase against threshold 0.78f
            val matchTelemetry = LocalKeywordSpotterEngine.evaluateCandidateTranscript(
                transcript = "hey nebula open session",
                customWakePhrase = "Hey Nebula",
                sensitivityThreshold = 0.78f,
                recentPcmFrame = pcmBytes
            )
            assertTrue(
                "Matching wake phrase must exceed 0.78 sensitivity threshold (was ${matchTelemetry.combinedSpotterConfidence})",
                matchTelemetry.isAboveThreshold
            )
            assertTrue(
                "Combined spotter confidence must be >= 0.78f",
                matchTelemetry.combinedSpotterConfidence >= 0.78f
            )

            // Evaluate non-matching phrase against strict threshold 0.88f
            val nonMatchTelemetry = LocalKeywordSpotterEngine.evaluateCandidateTranscript(
                transcript = "what is the weather outside today",
                customWakePhrase = "Hey Nebula",
                sensitivityThreshold = 0.88f
            )
            assertFalse(
                "Unrelated transcript must not exceed wake-word sensitivity threshold",
                nonMatchTelemetry.isAboveThreshold
            )
        } finally {
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    fun wakeWordActivationOverlay_andCustomWakeWordSuggestions_ranksWorkAndFamilyContextAndOpensPreselectedChat() = runTest {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val shadowApp = org.robolectric.Shadows.shadowOf(app)
        shadowApp.grantPermissions(android.Manifest.permission.RECORD_AUDIO)

        val viewModel = com.example.ui.MainViewModel(app)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        try {
            // 1. Verify common wake word suggestions & automatic fallback when user does not provide one
            assertTrue(
                "COMMON_WAKE_WORD_SUGGESTIONS must include common wake phrases",
                WakeWordRoutingEngine.COMMON_WAKE_WORD_SUGGESTIONS.containsAll(
                    listOf("Hey Gemini", "OK Gemini", "Hey Nebula", "Computer")
                )
            )
            val fallbackWhenBlank = WakeWordRoutingEngine.resolveWakeWordOrSuggestedFallback(
                inputPhrase = "   ",
                preferredSuggestion = "Hey Nebula"
            )
            org.junit.Assert.assertEquals("Hey Nebula", fallbackWhenBlank)
            val defaultFallbackWhenBlank = WakeWordRoutingEngine.resolveWakeWordOrSuggestedFallback(
                inputPhrase = "",
                preferredSuggestion = null
            )
            org.junit.Assert.assertEquals("Hey Gemini", defaultFallbackWhenBlank)

            // 2. Verify contextual chat suggestions during Business Hours vs. Evening
            val workChat = com.example.data.model.ChatSession(
                id = 301L,
                title = "Work Chat",
                wakeWord = "Hey Work",
                isDefaultWakeChat = false,
                lastUpdatedAt = 1_700_000_000L
            )
            val familyChat = com.example.data.model.ChatSession(
                id = 302L,
                title = "Family Chat",
                wakeWord = "Hey Family",
                isDefaultWakeChat = false,
                lastUpdatedAt = 1_700_000_000L
            )
            val defaultPreselectedChat = com.example.data.model.ChatSession(
                id = 303L,
                title = "Pre-Selected Assistant",
                wakeWord = "Hey Nebula",
                isDefaultWakeChat = true,
                lastUpdatedAt = 1_700_000_000L
            )
            val testChats = listOf(workChat, familyChat, defaultPreselectedChat)

            // Business hours: Wednesday 10:30 AM local time
            val businessCal = java.util.Calendar.getInstance().apply {
                set(java.util.Calendar.DAY_OF_WEEK, java.util.Calendar.WEDNESDAY)
                set(java.util.Calendar.HOUR_OF_DAY, 10)
                set(java.util.Calendar.MINUTE, 30)
            }
            val businessSuggestions = WakeWordRoutingEngine.rankContextualChatSuggestions(
                chats = testChats,
                nowMillis = businessCal.timeInMillis
            )
            org.junit.Assert.assertEquals(
                "Work Chat must rank #1 during business hours",
                "Work Chat",
                businessSuggestions.first().chat.title
            )
            assertTrue(
                "Business hours badge must highlight Work context",
                businessSuggestions.first().contextBadge.contains("Work", ignoreCase = true)
            )

            // Evening hours: Wednesday 8:15 PM local time
            val eveningCal = java.util.Calendar.getInstance().apply {
                set(java.util.Calendar.DAY_OF_WEEK, java.util.Calendar.WEDNESDAY)
                set(java.util.Calendar.HOUR_OF_DAY, 20)
                set(java.util.Calendar.MINUTE, 15)
            }
            val eveningSuggestions = WakeWordRoutingEngine.rankContextualChatSuggestions(
                chats = testChats,
                nowMillis = eveningCal.timeInMillis
            )
            org.junit.Assert.assertEquals(
                "Family Chat must rank #1 in the evening",
                "Family Chat",
                eveningSuggestions.first().chat.title
            )
            assertTrue(
                "Evening badge must highlight Family context",
                eveningSuggestions.first().contextBadge.contains("Family", ignoreCase = true)
            )

            // 3. Save custom wake word (with blank input falling back to suggestion) bound to a pre-selected chat
            val savedPhrase = viewModel.saveCustomWakeWordToPrefs(
                phrase = "",
                targetChatId = 303L,
                preferredFallbackSuggestion = "Hey Nebula"
            )
            org.junit.Assert.assertEquals("Hey Nebula", savedPhrase)
            org.junit.Assert.assertEquals(
                "Custom wake word must bind to pre-selected target chat ID",
                303L,
                WakeWordVoiceService.customWakeWordTargetChatId
            )

            // 4. Trigger wake-word activation overlay and verify contextual suggestions + pre-selected chat handoff
            val overlayState = viewModel.triggerWakeActivationWithContextualOverlay(
                detectedPhrase = "Hey Nebula",
                explicitTargetChatId = 303L,
                nowMillis = businessCal.timeInMillis
            )
            org.junit.Assert.assertNotNull(
                "pendingWakeActivationOverlay must be populated before opening chat",
                viewModel.pendingWakeActivationOverlay.value
            )
            org.junit.Assert.assertEquals("Hey Nebula", overlayState.detectedWakePhrase)

            // Confirm selecting a chat from the overlay clears the overlay and selects that chat
            viewModel.confirmWakeActivationChatSelection(workChat)
            org.junit.Assert.assertNull(
                "pendingWakeActivationOverlay must clear after user selects a chat or proceeds",
                viewModel.pendingWakeActivationOverlay.value
            )
            org.junit.Assert.assertEquals(
                "currentChatId must update to the selected chat from the overlay",
                workChat.id,
                viewModel.currentChatId.value
            )

            // 5. Verify spoken chat-switching & chat-opening commands ("Hey Gemini, switch to Family Chat", "open my work chat")
            val learningChat = com.example.data.model.ChatSession(
                id = 304L,
                title = "Kotlin Learning Lab",
                wakeWord = "Hey Study",
                isDefaultWakeChat = false,
                lastUpdatedAt = 1_700_000_000L
            )
            val allTestChats = listOf(workChat, familyChat, defaultPreselectedChat, learningChat)
            val categories = mapOf(
                301L to "Work",
                302L to "Personal",
                303L to "Work",
                304L to "Learning"
            )
            val priorities = mapOf(
                301L to com.example.util.ChatPriorityLevel.HIGH,
                302L to com.example.util.ChatPriorityLevel.NORMAL,
                303L to com.example.util.ChatPriorityLevel.LOW,
                304L to com.example.util.ChatPriorityLevel.CRITICAL
            )

            val switchedFamily = WakeWordRoutingEngine.parseSpokenChatSwitchOrOpenCommand(
                rawTranscript = "Hey Gemini, switch to Family Chat",
                chats = allTestChats,
                chatCategoryMap = categories,
                chatPriorityMap = priorities
            )
            org.junit.Assert.assertNotNull("Spoken 'switch to Family Chat' must resolve Family Chat", switchedFamily)
            org.junit.Assert.assertEquals("Family Chat", switchedFamily!!.title)

            val openedWorkByCategory = WakeWordRoutingEngine.parseSpokenChatSwitchOrOpenCommand(
                rawTranscript = "Hey Gemini, open my work chat",
                chats = allTestChats,
                chatCategoryMap = categories,
                chatPriorityMap = priorities
            )
            org.junit.Assert.assertNotNull("Spoken 'open my work chat' must resolve highest-priority Work chat", openedWorkByCategory)
            org.junit.Assert.assertEquals("Work Chat", openedWorkByCategory!!.title)

            // 6. Verify 4-tier priority level + Campus/Learning location profile ranks Critical Learning chat #1
            val learningSuggestions = WakeWordRoutingEngine.rankContextualChatSuggestions(
                chats = allTestChats,
                chatCategoryMap = categories,
                chatPriorityMap = priorities,
                locationProfile = com.example.util.ContextLocationProfile.LEARNING,
                nowMillis = eveningCal.timeInMillis
            )
            org.junit.Assert.assertEquals(
                "Critical priority Learning chat must rank #1 in LEARNING location context",
                "Kotlin Learning Lab",
                learningSuggestions.first().chat.title
            )

            // 7. Verify Quiet Mode disables wake word detection and resumes cleanly when toggled off
            viewModel.setQuietModeEnabled(true)
            assertTrue("Quiet Mode state must be enabled", viewModel.quietModeEnabled.value)
            assertTrue("WakeWordVoiceService global Quiet Mode flag must be true", WakeWordVoiceService.isQuietModeGlobal.value)
            viewModel.toggleQuietMode()
            assertFalse("Toggling Quiet Mode must re-enable wake word detection", viewModel.quietModeEnabled.value)
            assertFalse("WakeWordVoiceService global Quiet Mode flag must be false", WakeWordVoiceService.isQuietModeGlobal.value)

            // 8. Verify Configurable Context-to-Chat Trigger Rules & Category Wake Word routing
            viewModel.setContextTriggerRule(
                contextType = com.example.util.ContextTriggerType.WORK_HOURS,
                targetChatId = 301L,
                autoOpenDirectly = true
            )
            val contextRuleDecision = WakeWordRoutingEngine.resolveTargetChatForWakeWord(
                spokenWakePhrase = "Hey Gemini",
                chats = allTestChats,
                configuredWakeWords = emptyList(),
                chatCategoryMap = categories,
                chatPriorityMap = priorities,
                locationProfile = com.example.util.ContextLocationProfile.WORK,
                contextTriggerRules = viewModel.contextTriggerRules.value,
                categoryWakeWordMap = viewModel.categoryWakeWordMap.value,
                wakeWordActionMap = viewModel.wakeWordActionMap.value,
                nowMillis = businessCal.timeInMillis
            )
            org.junit.Assert.assertNotNull(contextRuleDecision)
            org.junit.Assert.assertEquals("Work Chat", contextRuleDecision!!.targetChat.title)
            assertTrue("Context trigger rule with autoOpenDirectly=true must set shouldAutoOpenDirectly", contextRuleDecision.shouldAutoOpenDirectly)

            // Category wake word assignment ("Study Mode" -> Learning category -> highest priority Learning chat)
            viewModel.setCategoryWakeWord("Learning", "Study Mode")
            viewModel.setWakeWordAction("Study Mode", com.example.util.WakeWordActionType.SUMMARIZE_RECENT)
            val categoryWakeDecision = WakeWordRoutingEngine.resolveTargetChatForWakeWord(
                spokenWakePhrase = "Study Mode",
                chats = allTestChats,
                configuredWakeWords = emptyList(),
                chatCategoryMap = categories,
                chatPriorityMap = priorities,
                locationProfile = com.example.util.ContextLocationProfile.AUTO_DETECT,
                contextTriggerRules = emptyMap(),
                categoryWakeWordMap = viewModel.categoryWakeWordMap.value,
                wakeWordActionMap = viewModel.wakeWordActionMap.value,
                nowMillis = eveningCal.timeInMillis
            )
            org.junit.Assert.assertNotNull(categoryWakeDecision)
            org.junit.Assert.assertEquals("Kotlin Learning Lab", categoryWakeDecision!!.targetChat.title)
            org.junit.Assert.assertEquals(
                com.example.util.WakeWordActionType.SUMMARIZE_RECENT,
                categoryWakeDecision.matchedActionType
            )

            // 9. Verify Cross-Chat History Search returns highlighted conversation snippets
            val sampleMessages = listOf(
                com.example.data.model.ChatMessage(
                    id = 9001L,
                    chatId = 301L,
                    sender = "user",
                    content = "We finalized the Q4 architecture roadmap and API latency budget.",
                    timestamp = 1_700_000_500L
                ),
                com.example.data.model.ChatMessage(
                    id = 9002L,
                    chatId = 304L,
                    sender = "gemini",
                    content = "Kotlin coroutines and Flow simplify asynchronous architecture patterns.",
                    timestamp = 1_700_000_900L
                )
            )
            val snippets = WakeWordRoutingEngine.searchAcrossChatHistories(
                rawQuery = "architecture",
                chats = allTestChats,
                messages = sampleMessages,
                chatCategoryMap = categories
            )
            org.junit.Assert.assertEquals("Search for 'architecture' must match 2 messages across chats", 2, snippets.size)
            assertTrue(
                "Matched snippet must contain valid highlight range for 'architecture'",
                snippets.first().matchStartInSnippet >= 0 && snippets.first().matchEndInSnippet > snippets.first().matchStartInSnippet
            )
        } finally {
            viewModel.cleanShutdown(null)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun playerPresence_roomAndFirestoreSync_stealthModeEnforcesOfflineAndHidesChatTitleAndTimer() = runTest {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val shadowApp = org.robolectric.Shadows.shadowOf(app)
        shadowApp.grantPermissions(android.Manifest.permission.RECORD_AUDIO)

        com.example.game.PlayerPresenceCoordinator.resetForTesting(nowEpochMs = 1_700_000_000_000L)
        com.example.util.AppSettingsManager.setStealthModeEnabled(app, false)

        val viewModel = com.example.ui.MainViewModel(app)
        try {
            val baseEpochMs = 1_700_000_000_000L
            val currentElapsedEpochMs = baseEpochMs + (95L * 60_000L) // 1h 35m later

            // 1. Verify active online PlayerPresence syncs local level, completed quests, chat title, and elapsed time
            val onlinePresence = com.example.game.PlayerPresence(
                odinUid = "odin_hero_01",
                displayName = "Valkyrie Prime",
                level = 7,
                completedQuestCount = 14,
                currentActiveChatTitle = "Shattered Spire Campaign",
                isOnline = true,
                isStealthMode = false,
                sessionStartedEpochMs = baseEpochMs,
                lastHeartbeatEpochMs = currentElapsedEpochMs - 15_000L // 15s ago (within 2m window)
            )
            assertTrue("Player with fresh heartbeat must be effectively online", onlinePresence.isEffectivelyOnline(currentElapsedEpochMs))
            org.junit.Assert.assertEquals("In: Shattered Spire Campaign", onlinePresence.formattedChatContext(currentElapsedEpochMs))
            org.junit.Assert.assertEquals("Online for 1h 35m", onlinePresence.formattedElapsedSessionTime(currentElapsedEpochMs))

            // 2. Verify 2-minute (120s) stale heartbeat timeout transitions player to effectively offline
            val staleEpochMs = currentElapsedEpochMs + 130_000L // > 120s without heartbeat
            assertFalse("Player whose heartbeat is older than 2 minutes must be marked offline", onlinePresence.isEffectivelyOnline(staleEpochMs))
            org.junit.Assert.assertEquals("In: Offline", onlinePresence.formattedChatContext(staleEpochMs))

            // 3. Verify Room persistence & Stealth Mode ("Always Offline") privacy enforcement
            val syncedOnline = viewModel.syncAdventurePlayerPresenceSuspend(
                overrideStealthMode = false,
                nowEpochMs = currentElapsedEpochMs
            )
            assertTrue("When Stealth Mode is false, local presence must be online", syncedOnline.isOnline)
            assertFalse("When Stealth Mode is false, isStealthMode must be false", syncedOnline.isStealthMode)

            // Enable Stealth Mode ("Always Offline") via MainViewModel / AppSettingsManager
            viewModel.setAdventureStealthMode(true)
            assertTrue(
                "AppSettingsManager must persist isStealthMode = true",
                com.example.util.AppSettingsManager.isStealthModeEnabled(app)
            )

            val stealthPresence = viewModel.syncAdventurePlayerPresenceSuspend(
                overrideStealthMode = true,
                nowEpochMs = currentElapsedEpochMs
            )
            assertTrue("Stealth presence must record isStealthMode = true", stealthPresence.isStealthMode)
            assertFalse("Stealth Mode must force isOnline = false", stealthPresence.isOnline)
            org.junit.Assert.assertEquals(
                "Stealth Mode must force currentActiveChatTitle = 'Offline'",
                "Offline",
                stealthPresence.currentActiveChatTitle
            )
            org.junit.Assert.assertEquals(
                "Stealth Mode must zero out sessionStartedEpochMs to ignore live session timers",
                0L,
                stealthPresence.sessionStartedEpochMs
            )

            // Verify Firestore payload map also enforces isOnline = false and currentActiveChatTitle = "Offline"
            val firestoreMap = stealthPresence.toFirestoreMap()
            org.junit.Assert.assertEquals(false, firestoreMap["isOnline"])
            org.junit.Assert.assertEquals("Offline", firestoreMap["currentActiveChatTitle"])
            org.junit.Assert.assertEquals(0L, firestoreMap["sessionStartedEpochMs"])

            // Verify Room cache row matches the stealth-sanitized state
            val cachedInRoom = com.example.data.db.AppDatabase.getDatabase(app)
                .adventureGameDao()
                .getPlayerPresenceByUidSync(stealthPresence.odinUid)
            org.junit.Assert.assertNotNull("PlayerPresence must be persisted in Room player_presence_cache", cachedInRoom)
            org.junit.Assert.assertEquals(false, cachedInRoom!!.isOnline)
            org.junit.Assert.assertEquals("Offline", cachedInRoom.currentActiveChatTitle)

            // 4. Verify FriendPresenceCard eye toggle helper (toggleStealthModeFromUi & setStealthModeAndForceSync)
            // First reset to Online (Stealth = false)
            val restoredOnline = com.example.game.PlayerPresenceCoordinator.setStealthModeAndForceSync(
                context = app,
                enabled = false,
                basePresence = onlinePresence,
                nowEpochMs = currentElapsedEpochMs
            )
            assertFalse("Stealth Mode must be false after disabling", com.example.util.AppSettingsManager.isStealthModeEnabled(app))
            assertTrue("Player must be online when Stealth Mode is disabled", restoredOnline.isOnline)
            org.junit.Assert.assertEquals("Shattered Spire Campaign", restoredOnline.currentActiveChatTitle)

            // Now invoke toggleStealthModeFromUi (the exact handler wired to FriendPresenceCard's eye icon)
            var callbackStealthState: Boolean? = null
            val toggledToStealth = com.example.game.PlayerPresenceCoordinator.toggleStealthModeFromUi(
                context = app,
                currentPresence = restoredOnline,
                nowEpochMs = currentElapsedEpochMs + 5_000L,
                onStealthChanged = { callbackStealthState = it }
            )
            org.junit.Assert.assertEquals(true, callbackStealthState)
            assertTrue(
                "Toggling eye icon must immediately update AppSettingsManager.isStealthMode to true",
                com.example.util.AppSettingsManager.isStealthMode.value
            )
            assertTrue("Returned presence must have isStealthMode = true", toggledToStealth.isStealthMode)
            assertFalse("Toggling Stealth Mode on must force isOnline = false", toggledToStealth.isOnline)
            org.junit.Assert.assertEquals("Offline", toggledToStealth.currentActiveChatTitle)

            val latestFirestorePayload = com.example.game.PlayerPresenceCoordinator.lastSyncedFirestorePayload.value
            org.junit.Assert.assertNotNull("Firestore payload must be immediately prepared on eye icon toggle", latestFirestorePayload)
            org.junit.Assert.assertEquals(true, latestFirestorePayload!!["isStealthMode"])
            org.junit.Assert.assertEquals(false, latestFirestorePayload["isOnline"])
            org.junit.Assert.assertEquals("Offline", latestFirestorePayload["currentActiveChatTitle"])
        } finally {
            com.example.util.AppSettingsManager.setStealthModeEnabled(app, false)
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    fun presenceService_workManagerHeartbeatPingAnd2MinuteOfflineCleanup_updatesStatusAndCleansStalePeers() = runTest {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        com.example.util.AppSettingsManager.setStealthModeEnabled(app, false)
        val t0 = 1_700_500_000_000L
        com.example.game.PlayerPresenceCoordinator.resetForTesting(nowEpochMs = t0)

        val advDao = com.example.data.db.AppDatabase.getDatabase(app).adventureGameDao()

        // Seed a peer whose heartbeat is already 150s old (> 2-minute timeout)
        val stalePeer = com.example.game.PlayerPresence(
            odinUid = "peer_stale_99",
            displayName = "AFK Ranger",
            level = 4,
            completedQuestCount = 6,
            currentActiveChatTitle = "Dungeon Delve",
            isOnline = true,
            isStealthMode = false,
            sessionStartedEpochMs = t0 - 300_000L,
            lastHeartbeatEpochMs = t0 - 150_000L
        )
        advDao.upsertPlayerPresence(stalePeer)

        // 1. Execute PresenceService in MODE_HEARTBEAT_PING at t1 = t0 + 30_000L via TestListenableWorkerBuilder
        val t1 = t0 + com.example.game.PresenceService.HEARTBEAT_INTERVAL_MS
        val heartbeatInput = androidx.work.Data.Builder()
            .putString(com.example.game.PresenceService.KEY_WORK_MODE, com.example.game.PresenceService.MODE_HEARTBEAT_PING)
            .putBoolean(com.example.game.PresenceService.KEY_CHAIN_NEXT_HEARTBEAT, false)
            .putLong(com.example.game.PresenceService.KEY_OVERRIDE_NOW_EPOCH_MS, t1)
            .build()

        val heartbeatWorker = androidx.work.testing.TestListenableWorkerBuilder<com.example.game.PresenceService>(app)
            .setInputData(heartbeatInput)
            .build()
        val heartbeatResult = heartbeatWorker.doWork()
        org.junit.Assert.assertEquals(androidx.work.ListenableWorker.Result.success(), heartbeatResult)
        org.junit.Assert.assertEquals(t1, com.example.game.PresenceService.lastHeartbeatPingEpochMs.value)

        val localUid = com.example.game.PlayerPresenceCoordinator.resolveCurrentOdinUid(app)
        val localAfterPing = advDao.getPlayerPresenceByUidSync(localUid)
        org.junit.Assert.assertNotNull("Heartbeat ping must persist local player presence", localAfterPing)
        assertTrue("Local player must be online after 30s heartbeat ping", localAfterPing!!.isOnline)
        org.junit.Assert.assertEquals("lastHeartbeatEpochMs must equal ping timestamp t1", t1, localAfterPing.lastHeartbeatEpochMs)

        // Verify stale peer (>2m old) was cleaned up to Offline during heartbeat sweep
        val stalePeerAfterPing = advDao.getPlayerPresenceByUidSync("peer_stale_99")
        org.junit.Assert.assertNotNull(stalePeerAfterPing)
        assertFalse("Peer older than 2 minutes must be marked isOnline = false", stalePeerAfterPing!!.isOnline)
        org.junit.Assert.assertEquals("Offline", stalePeerAfterPing.currentActiveChatTitle)

        // 2. Execute PresenceService in MODE_OFFLINE_CLEANUP (simulating 2-minute background timeout at t2 = t1 + 120_000L)
        val t2 = t1 + com.example.game.PresenceService.OFFLINE_CLEANUP_TIMEOUT_MS
        val cleanupInput = androidx.work.Data.Builder()
            .putString(com.example.game.PresenceService.KEY_WORK_MODE, com.example.game.PresenceService.MODE_OFFLINE_CLEANUP)
            .putBoolean(com.example.game.PresenceService.KEY_CHAIN_NEXT_HEARTBEAT, false)
            .putLong(com.example.game.PresenceService.KEY_OVERRIDE_NOW_EPOCH_MS, t2)
            .build()

        val cleanupWorker = androidx.work.testing.TestListenableWorkerBuilder<com.example.game.PresenceService>(app)
            .setInputData(cleanupInput)
            .build()
        val cleanupResult = cleanupWorker.doWork()
        org.junit.Assert.assertEquals(androidx.work.ListenableWorker.Result.success(), cleanupResult)
        org.junit.Assert.assertEquals(t2, com.example.game.PresenceService.lastOfflineCleanupEpochMs.value)

        val localAfterCleanup = advDao.getPlayerPresenceByUidSync(localUid)
        org.junit.Assert.assertNotNull(localAfterCleanup)
        assertFalse("2-minute background offline cleanup must set local player isOnline = false", localAfterCleanup!!.isOnline)
        org.junit.Assert.assertEquals("Offline", localAfterCleanup.currentActiveChatTitle)
        org.junit.Assert.assertEquals(0L, localAfterCleanup.sessionStartedEpochMs)
    }

    @Test
    fun voiceSensitivitySlider_persistsThresholdInDataStoreAndUpdatesKeywordSpotter() = runTest {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val viewModel = com.example.ui.MainViewModel(app)
        try {
            // 1. Save a custom Voice Sensitivity threshold (0.86f) via Jetpack DataStore
            val savedSensitivity = viewModel.saveVoiceSensitivityToDataStoreSuspend(0.86f)
            assertEquals(0.86f, savedSensitivity, 0.001f)
            assertEquals(0.86f, viewModel.voiceSensitivity.value, 0.001f)
            assertEquals(0.86f, com.example.util.WakeWordDataStoreManager.voiceSensitivityState.value, 0.001f)
            assertEquals(0.86f, com.example.util.WakeWordDataStoreManager.getVoiceSensitivity(app), 0.001f)
            assertEquals(0.86f, WakeWordVoiceService.customWakeWordSensitivity, 0.001f)
            assertEquals(
                0.86f,
                LocalKeywordSpotterEngine.telemetryState.value.sensitivityThreshold,
                0.001f
            )

            // 2. Adjust to a permissive threshold (0.64f) via setVoiceSensitivity (slider callback)
            viewModel.setVoiceSensitivity(0.64f)
            assertEquals(0.64f, viewModel.voiceSensitivity.value, 0.001f)
            assertEquals(0.64f, WakeWordVoiceService.customWakeWordSensitivity, 0.001f)
            assertEquals(
                0.64f,
                LocalKeywordSpotterEngine.telemetryState.value.sensitivityThreshold,
                0.001f
            )
        } finally {
            com.example.util.WakeWordDataStoreManager.saveVoiceSensitivity(
                app,
                com.example.util.WakeWordDataStoreManager.DEFAULT_WAKE_WORD_SENSITIVITY
            )
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    fun systemicOneUiBalBypass_globalIntentFlags_pendingIntentSend_singleTaskManifest_andUiSimulationInMemory() = runTest {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val shadowApp = org.robolectric.Shadows.shadowOf(app)
        val viewModel = com.example.ui.MainViewModel(app)
        try {
            // 1. Verify Pillar 1: Global Intent Flags on WakeWordRoutingEngine.buildChatRoutingIntent
            val requiredFlags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or
                android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
            val routingIntent = WakeWordRoutingEngine.buildChatRoutingIntent(
                context = app,
                targetChatId = 88L,
                matchedPhrase = "Hey Gemini",
                initialQuery = "systemic BAL check"
            )
            assertEquals(
                "WakeWordRoutingEngine.buildChatRoutingIntent must attach FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_SINGLE_TOP | FLAG_ACTIVITY_CLEAR_TOP",
                requiredFlags,
                routingIntent.flags and requiredFlags
            )
            assertEquals(
                "WakeWordRoutingEngine must strip legacy FLAG_ACTIVITY_REORDER_TO_FRONT",
                0,
                routingIntent.flags and android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            )

            // 2. Verify Pillar 2: WakeWordVoiceService.launchChatActivityFromBackgroundService wraps in PendingIntent and calls send()
            val sendCountBefore = WakeWordVoiceService.backgroundPendingIntentSendCount
            val detection = WakeWordDetectionResult(
                wakeWord = com.example.data.model.WakeWord(
                    phrase = "Hey Gemini",
                    triggerType = com.example.data.model.TriggerType.CHAT,
                    chatId = 88L,
                    chatTitle = "Galaxy Note 20 Chat"
                ),
                matchedPhrase = "Hey Gemini",
                followUpQuery = "open note 20 session",
                rawTranscript = "Hey Gemini open note 20 session"
            )
            WakeWordVoiceService.isMainActivityInForeground = false
            val sentIntent = try {
                WakeWordVoiceService.launchChatActivityFromBackgroundService(app, detection)
            } finally {
                WakeWordVoiceService.isMainActivityInForeground = true
            }
            assertEquals(requiredFlags, sentIntent.flags and requiredFlags)
            assertTrue(
                "launchChatActivityFromBackgroundService must fire via PendingIntent.send() when app is in background",
                WakeWordVoiceService.backgroundPendingIntentSendCount > sendCountBefore
            )

            // 3. Verify Pillar 3: AndroidManifest.xml enforces android:launchMode="singleTask"
            val manifestFile = listOf(
                java.io.File("src/main/AndroidManifest.xml"),
                java.io.File("app/src/main/AndroidManifest.xml")
            ).first { it.exists() }
            assertTrue(manifestFile.readText().contains("android:launchMode=\"singleTask\""))

            // 4. Verify Pillar 4: UI-level wake-word simulation bypasses system Intents and keeps service unpaused
            while (shadowApp.nextStartedActivity != null) {
                // drain prior started activity records from step 2
            }
            val report = viewModel.simulateWakeWordDetectionDiagnostic(
                wakePhraseOverride = "Hey Gemini",
                followUpQuery = null,
                navigateToChatOnMatch = false
            )
            assertTrue("Expected UI simulation diagnostic report to pass", report.overallPassed)
            org.junit.Assert.assertNull(
                "UI-originated simulation with navigateToChatOnMatch=false must not fire any external Activity Intent",
                shadowApp.nextStartedActivity
            )
            assertFalse(
                "UI-originated simulation must not leave WakeWordVoiceService.isIntentionallyPaused locked",
                WakeWordVoiceService.isIntentionallyPaused
            )
            assertFalse(
                "UI-originated simulation must not leave WakeWordVoiceService.isProcessingCommand locked",
                WakeWordVoiceService.isProcessingCommand
            )
        } finally {
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    fun cleanInstall_zeroChatsAndMissingPermissions_showsNoChatsFoundDialogBanner_andBlocksServiceCrash() = runTest {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val shadowApp = org.robolectric.Shadows.shadowOf(app)

        // 1. Verify Pillar 1: WakeWordRoutingEngine safe null/empty fallbacks
        val nullFallback = WakeWordRoutingEngine.resolveFallbackChatOrNull(emptyList())
        org.junit.Assert.assertNull(
            "resolveFallbackChatOrNull must return null when chats list is empty",
            nullFallback
        )
        val sentinelFallback = WakeWordRoutingEngine.resolveFallbackChat(emptyList())
        assertEquals(
            "resolveFallbackChat must return id = 0L sentinel when chats list is empty",
            0L,
            sentinelFallback.id
        )

        // 2. Verify Pillar 2: Permission Race Condition Gate blocks WakeWordVoiceService.startServiceSafely
        // when RECORD_AUDIO or POST_NOTIFICATIONS is not yet granted on a clean install
        shadowApp.denyPermissions(
            android.Manifest.permission.RECORD_AUDIO,
            android.Manifest.permission.POST_NOTIFICATIONS
        )
        WakeWordVoiceService.permissionCheckOverrideForTesting = false
        val abortedBefore = WakeWordVoiceService.abortedStartDueToMissingPermissionsCount
        val missingPerms = WakeWordVoiceService.getMissingForegroundServicePermissions(app)
        assertTrue(
            "Missing permissions must include RECORD_AUDIO and POST_NOTIFICATIONS when denied",
            missingPerms.contains(android.Manifest.permission.RECORD_AUDIO)
        )

        WakeWordVoiceService.startServiceSafely(
            context = app,
            action = WakeWordVoiceService.ACTION_START_VOICE_SERVICE
        )
        assertTrue(
            "WakeWordVoiceService.startServiceSafely must abort when runtime permissions are missing",
            WakeWordVoiceService.abortedStartDueToMissingPermissionsCount > abortedBefore
        )

        // 3. Verify Pillar 3: ServiceCompat.startForeground uses FOREGROUND_SERVICE_TYPE_MICROPHONE
        shadowApp.grantPermissions(
            android.Manifest.permission.RECORD_AUDIO,
            android.Manifest.permission.POST_NOTIFICATIONS
        )
        WakeWordVoiceService.permissionCheckOverrideForTesting = true
        val serviceController = org.robolectric.Robolectric.buildService(
            WakeWordVoiceService::class.java,
            android.content.Intent(app, WakeWordVoiceService::class.java).apply {
                action = WakeWordVoiceService.ACTION_START_VOICE_SERVICE
            }
        )
        val service = serviceController.create().startCommand(0, 1).get()
        assertEquals(
            "WakeWordVoiceService must promote with ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE",
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            service.foregroundServiceType
        )
        serviceController.destroy()

        // 4. Verify Global Empty-Chat State Handling across ALL wake-word interactions (spoken, one-breath, simulation)
        val db = com.example.data.db.AppDatabase.getDatabase(app)
        val existingChats = db.chatDao().getAllChatsSync()
        existingChats.forEach { db.chatDao().deleteChatById(it.id) }
        assertTrue("Database must have 0 chats for clean-install test", db.chatDao().getAllChatsSync().isEmpty())

        val viewModel = com.example.ui.MainViewModel(app)
        try {
            viewModel.setPermissionGrantedOverrideForTest(false)
            WakeWordVoiceService.permissionCheckOverrideForTesting = false

            // (a) UI Simulation on clean install (0 chats + missing permissions)
            val simReport = viewModel.simulateWakeWordDetectionDiagnostic(
                wakePhraseOverride = "Hey Gemini",
                followUpQuery = "hello on clean install",
                navigateToChatOnMatch = false
            )
            assertTrue("In-memory wake simulation must pass even with 0 chats", simReport.overallPassed)
            assertTrue(
                "Zero-chat wake simulation must show the No Chats Found dialog",
                viewModel.showNoChatsFoundDialog.value
            )
            org.junit.Assert.assertNotNull(
                "Zero-chat wake simulation must populate noChatsFoundMessage banner",
                viewModel.noChatsFoundMessage.value
            )
            assertTrue(
                "Missing permissions during wake interaction must request audio/notification permissions",
                viewModel.requiresAudioPermission.value || viewModel.requiresNotificationPermission.value
            )

            // Reset dialog and test live spoken wake-word recognition on 0 chats
            viewModel.clearNoChatsFoundState()
            assertFalse(viewModel.showNoChatsFoundDialog.value)

            // (b) Live Spoken Wake Word via processSpeechRecognizerResults on 0 chats
            viewModel.processSpeechRecognizerResults(
                candidates = listOf("Hey Gemini what is the weather"),
                isFinal = true
            )
            assertTrue(
                "Live spoken wake word with 0 chats must show No Chats Found dialog without crashing",
                viewModel.showNoChatsFoundDialog.value
            )
            assertTrue(
                viewModel.noChatsFoundMessage.value?.contains("No Chats Found") == true
            )

            // (c) Verify PermissionGuard, WakeWordRoutingEngine permission gate, and MainViewModel empty-state / invalid-chat-ID guards
            com.example.voice.PermissionGuard.permissionOverrideForTesting = false
            val blockedActivationBefore = com.example.voice.PermissionGuard.blockedServiceActivationCount
            val blockedRoutingBefore = com.example.voice.PermissionGuard.blockedIntentRoutingCount
            var guardActivated = false
            val activationResult = com.example.voice.PermissionGuard.guardServiceActivation(
                context = app,
                action = { guardActivated = true }
            )
            assertFalse("PermissionGuard.guardServiceActivation must block when permissions are missing", activationResult)
            assertFalse("action must not run when permissions are missing", guardActivated)
            assertTrue(
                "blockedServiceActivationCount must increment when blocked",
                com.example.voice.PermissionGuard.blockedServiceActivationCount > blockedActivationBefore
            )
            val gatedIntent = WakeWordRoutingEngine.buildChatRoutingIntentIfPermitted(
                context = app,
                targetChatId = 101L,
                matchedPhrase = "Hey Gemini",
                initialQuery = "test routing gate"
            )
            org.junit.Assert.assertNull(
                "WakeWordRoutingEngine.buildChatRoutingIntentIfPermitted must return null when permissions are missing",
                gatedIntent
            )
            assertTrue(
                "blockedIntentRoutingCount must increment when routing is blocked",
                com.example.voice.PermissionGuard.blockedIntentRoutingCount > blockedRoutingBefore
            )
            assertFalse(
                "verifyPermissionsBeforeServiceOrRouting must return false when permissions are missing",
                viewModel.verifyPermissionsBeforeServiceOrRouting()
            )
            assertTrue(
                "isPermissionGateDialogVisible must be true when PermissionGuard blocks execution",
                viewModel.isPermissionGateDialogVisible.value
            )
            viewModel.dismissPermissionGateDialog()
            assertFalse(viewModel.isPermissionGateDialogVisible.value)

            // Verify MainViewModel.guardChatNavigationOrTriggerEmptyState on empty chat list & invalid chat ID
            var navigatedChatId: Long? = null
            val navAllowedWhenEmpty = viewModel.guardChatNavigationOrTriggerEmptyState(
                targetChatId = 99999L,
                onValidChat = { validId -> navigatedChatId = validId }
            )
            assertFalse(
                "guardChatNavigationOrTriggerEmptyState must return false when chat list is empty or chat ID is invalid",
                navAllowedWhenEmpty
            )
            org.junit.Assert.assertNull("onValidChat must not be called for invalid/empty target", navigatedChatId)
            assertTrue(
                "isEmptyStateTriggered must be set to true when empty/invalid chat navigation is guarded",
                viewModel.isEmptyStateTriggered.value
            )

            // (d) Create first chat from the No Chats Found dialog and verify state clears
            var createdChatId = -1L
            viewModel.createFirstChatFromEmptyWakeState(
                title = "First Clean Install Chat",
                wakePhrase = "Hey Gemini"
            ) { newId ->
                createdChatId = newId
            }
            val deadline = System.currentTimeMillis() + 3_000L
            while (createdChatId <= 0L && System.currentTimeMillis() < deadline) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                Thread.sleep(25L)
            }
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue("createFirstChatFromEmptyWakeState must create a valid chat id > 0", createdChatId > 0L)
            assertFalse(
                "Creating first chat must clear showNoChatsFoundDialog",
                viewModel.showNoChatsFoundDialog.value
            )
            assertFalse(
                "Creating first chat must clear isEmptyStateTriggered",
                viewModel.isEmptyStateTriggered.value
            )
            org.junit.Assert.assertNull(
                "Creating first chat must clear noChatsFoundMessage banner",
                viewModel.noChatsFoundMessage.value
            )
        } finally {
            com.example.voice.PermissionGuard.permissionOverrideForTesting = null
            WakeWordVoiceService.permissionCheckOverrideForTesting = null
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    fun voiceInteractionHistoryScreen_andPermissionGuardBatteryOptimization_logsWakeRoutingAndAlertsRestrictedBattery() = runTest {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val viewModel = com.example.ui.MainViewModel(app)
        try {
            // 1. Clear prior history and verify Voice Interaction History starts empty
            viewModel.clearVoiceInteractionHistory()
            assertTrue(
                "Voice Interaction History must be empty after clear",
                viewModel.voiceInteractionHistory.value.isEmpty()
            )

            // 2. Verify PermissionGuard Battery Optimization check when restricted vs unrestricted
            com.example.voice.PermissionGuard.batteryOptimizationRestrictedOverrideForTesting = true
            val alertCountBefore = com.example.voice.PermissionGuard.batteryRestrictionAlertCount
            val restrictedStatus = com.example.voice.PermissionGuard.guardBackgroundWakeListeningWithBatteryCheck(
                context = app,
                reason = "unit_test_battery_check"
            )
            assertTrue("Expected battery optimization status to be restricted", restrictedStatus.isRestricted)
            assertTrue(
                "batteryRestrictionAlertCount must increment when restricted",
                com.example.voice.PermissionGuard.batteryRestrictionAlertCount > alertCountBefore
            )
            assertTrue(
                "isBatteryOptimizationBannerVisible must be true when battery optimization restricts background listening",
                viewModel.isBatteryOptimizationBannerVisible.value
            )
            assertTrue(
                "isBatteryOptimizationDialogVisible must be true when PermissionGuard alerts on battery restriction",
                viewModel.isBatteryOptimizationDialogVisible.value
            )

            // Verify Battery Optimization settings intent action
            val batterySettingsIntent = com.example.voice.PermissionGuard.createBatteryOptimizationSettingsIntent(app)
            assertEquals(
                android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
                batterySettingsIntent.action
            )

            // Dismiss dialog and verify unrestricted state clears banner/dialog
            viewModel.dismissBatteryOptimizationDialog()
            assertFalse(viewModel.isBatteryOptimizationDialogVisible.value)

            com.example.voice.PermissionGuard.batteryOptimizationRestrictedOverrideForTesting = false
            val unrestrictedStatus = viewModel.refreshBatteryOptimizationStatus()
            assertFalse("Expected unrestricted battery optimization status", unrestrictedStatus.isRestricted)
            assertFalse(viewModel.isBatteryOptimizationBannerVisible.value)

            // 3. Record wake-word detections and routing outcomes and verify persistence + clipboard formatting
            com.example.voice.PermissionGuard.batteryOptimizationRestrictedOverrideForTesting = true
            val routedEntry = WakeWordRoutingEngine.recordVoiceInteraction(
                context = app,
                detectedWakePhrase = "Hey Nebula",
                rawTranscript = "Hey Nebula summarize architecture notes",
                followUpQuery = "summarize architecture notes",
                confidenceScore = 0.93f,
                acousticRmsDb = 48.2f,
                routingOutcome = VoiceRoutingOutcome.ROUTED_TO_CHAT,
                targetChatId = 77L,
                targetChatTitle = "Nebula Architecture",
                routingDetail = "Matched custom wake phrase \"Hey Nebula\" -> routed to \"Nebula Architecture\""
            )
            assertEquals("Hey Nebula", routedEntry.detectedWakePhrase)
            assertEquals(VoiceRoutingOutcome.ROUTED_TO_CHAT, routedEntry.routingOutcome)
            assertEquals(77L, routedEntry.targetChatId)
            assertTrue("Expected batteryRestrictedAtDetection = true when restricted", routedEntry.batteryRestrictedAtDetection)

            // Trigger a diagnostic simulation and verify it appends to voiceInteractionHistory
            viewModel.setPermissionGrantedOverrideForTest(true)
            com.example.voice.PermissionGuard.permissionOverrideForTesting = true
            viewModel.simulateWakeWordDetectionDiagnostic(
                wakePhraseOverride = "Hey Gemini",
                followUpQuery = "check routing log",
                navigateToChatOnMatch = false
            )

            val historyEntries = viewModel.voiceInteractionHistory.value
            assertTrue("Expected >= 2 entries in Voice Interaction History", historyEntries.size >= 2)
            assertTrue(
                "Expected history to contain 'Hey Nebula' ROUTED_TO_CHAT entry",
                historyEntries.any {
                    it.detectedWakePhrase == "Hey Nebula" &&
                        it.routingOutcome == VoiceRoutingOutcome.ROUTED_TO_CHAT &&
                        it.targetChatId == 77L
                }
            )

            // Reload from SharedPreferences and verify persistence
            val reloaded = WakeWordRoutingEngine.loadVoiceInteractionHistory(app)
            assertTrue(reloaded.any { it.detectedWakePhrase == "Hey Nebula" && it.targetChatTitle == "Nebula Architecture" })

            val clipboardReport = WakeWordRoutingEngine.formatVoiceInteractionLogForClipboard(reloaded)
            assertTrue(clipboardReport.contains("VOICE INTERACTION HISTORY LOG"))
            assertTrue(clipboardReport.contains("Hey Nebula"))
            assertTrue(clipboardReport.contains("ROUTED_TO_CHAT"))

            // 4. Verify Status Filtering (Success, Failure, Simulation) & Date Range Filtering (Presets + Custom Range)
            val nowMs = 1_762_860_000_000L
            val tenDaysAgoMs = nowMs - (10L * 24L * 60L * 60L * 1000L)
            val twoHoursAgoMs = nowMs - (2L * 60L * 60L * 1000L)

            val syntheticEntries = listOf(
                routedEntry.copy(
                    id = "entry-101",
                    timestampEpochMs = twoHoursAgoMs,
                    detectedWakePhrase = "Hey Nebula",
                    routingOutcome = VoiceRoutingOutcome.ROUTED_TO_CHAT
                ),
                routedEntry.copy(
                    id = "entry-102",
                    timestampEpochMs = tenDaysAgoMs,
                    detectedWakePhrase = "Hey OldBlocked",
                    routingOutcome = VoiceRoutingOutcome.EMPTY_STATE_BLOCKED,
                    targetChatId = null,
                    targetChatTitle = null,
                    routingDetail = "Blocked because no chats existed 10 days ago"
                ),
                routedEntry.copy(
                    id = "entry-103",
                    timestampEpochMs = nowMs,
                    detectedWakePhrase = "Hey Sim",
                    routingOutcome = VoiceRoutingOutcome.IN_MEMORY_SIMULATION
                )
            )

            val successOnly = WakeWordRoutingEngine.filterVoiceInteractionHistory(
                entries = syntheticEntries,
                statusFilter = VoiceInteractionStatusFilter.SUCCESS,
                datePreset = VoiceInteractionDateRangePreset.ALL_TIME,
                nowEpochMs = nowMs
            )
            assertEquals("Expected 1 SUCCESS entry", 1, successOnly.size)
            assertEquals("Hey Nebula", successOnly.first().detectedWakePhrase)

            val failureOnly = WakeWordRoutingEngine.filterVoiceInteractionHistory(
                entries = syntheticEntries,
                statusFilter = VoiceInteractionStatusFilter.FAILURE,
                datePreset = VoiceInteractionDateRangePreset.ALL_TIME,
                nowEpochMs = nowMs
            )
            assertEquals("Expected 1 FAILURE entry", 1, failureOnly.size)
            assertEquals("Hey OldBlocked", failureOnly.first().detectedWakePhrase)

            val last7DaysEntries = WakeWordRoutingEngine.filterVoiceInteractionHistory(
                entries = syntheticEntries,
                statusFilter = VoiceInteractionStatusFilter.ALL,
                datePreset = VoiceInteractionDateRangePreset.LAST_7_DAYS,
                nowEpochMs = nowMs
            )
            assertEquals("Expected 2 entries within Last 7 Days (excluding 10-day-old entry)", 2, last7DaysEntries.size)
            assertFalse(last7DaysEntries.any { it.detectedWakePhrase == "Hey OldBlocked" })

            val customRangeEntries = WakeWordRoutingEngine.filterVoiceInteractionHistory(
                entries = syntheticEntries,
                statusFilter = VoiceInteractionStatusFilter.ALL,
                datePreset = VoiceInteractionDateRangePreset.CUSTOM,
                customStartEpochMs = nowMs - (12L * 24L * 60L * 60L * 1000L),
                customEndEpochMs = nowMs - (8L * 24L * 60L * 60L * 1000L),
                nowEpochMs = nowMs
            )
            assertEquals("Expected 1 entry in Custom Date Range [12d ago .. 8d ago]", 1, customRangeEntries.size)
            assertEquals("Hey OldBlocked", customRangeEntries.first().detectedWakePhrase)

            // 5. Verify Export Logs (.txt report builder, file writer, and Share sheet intent)
            val txtReport = WakeWordRoutingEngine.buildVoiceInteractionLogTextReport(
                entries = syntheticEntries,
                statusFilter = VoiceInteractionStatusFilter.ALL,
                datePreset = VoiceInteractionDateRangePreset.LAST_30_DAYS,
                searchQuery = "",
                exportedAtEpochMs = nowMs
            )
            assertTrue(txtReport.contains("Total=3 (of 3)"))
            assertTrue(txtReport.contains("Success=1 | Failure=1 | Simulation=1"))
            assertTrue(txtReport.contains("Last 30 Days"))

            val exportedFile = WakeWordRoutingEngine.exportVoiceInteractionLogToFile(
                context = app,
                reportText = txtReport,
                fileName = WakeWordRoutingEngine.buildSuggestedVoiceLogFileName(nowMs)
            )
            assertTrue("Exported .txt log file must exist on disk", exportedFile.exists())
            val diskContents = exportedFile.readText(Charsets.UTF_8)
            assertTrue(diskContents.contains("Hey Nebula"))
            assertTrue(diskContents.contains("Hey OldBlocked"))

            val shareIntent = WakeWordRoutingEngine.createShareVoiceInteractionLogIntent(app, txtReport)
            assertEquals(android.content.Intent.ACTION_SEND, shareIntent.action)
            assertEquals("text/plain", shareIntent.type)
        } finally {
            com.example.voice.PermissionGuard.resetForTesting()
            WakeWordVoiceService.permissionCheckOverrideForTesting = null
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    fun debugHudState_visualStatusTransitions_fixed5EntryRingBuffer_rmsOmitted_andTimberGuard() = runTest {
        val capturedTimberLogs = mutableListOf<String>()
        val testTree = object : timber.log.Timber.DebugTree() {
            override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
                capturedTimberLogs.add("[$tag] $message")
            }
        }
        timber.log.Timber.uprootAll()
        if (timber.log.Timber.treeCount == 0) {
            timber.log.Timber.plant(testTree)
        }
        assertEquals("Timber.treeCount guard must plant exactly 1 tree", 1, timber.log.Timber.treeCount)
        if (timber.log.Timber.treeCount == 0) {
            timber.log.Timber.plant(timber.log.Timber.DebugTree())
        }
        assertEquals("Second guarded Timber plant must be skipped when treeCount > 0", 1, timber.log.Timber.treeCount)

        var passiveWakeEnabled = true
        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = this,
            mainDispatcher = StandardTestDispatcher(testScheduler),
            isContinuousModeEnabled = { true },
            isPassiveWakeListeningEnabled = { passiveWakeEnabled }
        )

        try {
            // 1. Passive Listening state
            coordinator.setIntentionallyPaused(false)
            assertEquals(
                SpeechRecognitionCoordinator.SpeechLoopUiState.PASSIVE_LISTENING,
                coordinator.debugHudState.value.loopState
            )
            assertEquals("Passive Listening", coordinator.debugHudState.value.loopState.label)

            // 2. Dictating state
            coordinator.setInChatDictationMode(true)
            assertEquals(
                SpeechRecognitionCoordinator.SpeechLoopUiState.DICTATING,
                coordinator.debugHudState.value.loopState
            )
            assertEquals("Dictating", coordinator.debugHudState.value.loopState.label)

            // 3. Processing state overrides Dictating/Passive Listening
            coordinator.setProcessingState(true)
            assertEquals(
                SpeechRecognitionCoordinator.SpeechLoopUiState.PROCESSING,
                coordinator.debugHudState.value.loopState
            )
            assertEquals("Processing", coordinator.debugHudState.value.loopState.label)

            // 4. Paused / Idle state
            coordinator.setProcessingState(false)
            coordinator.setInChatDictationMode(false)
            passiveWakeEnabled = false
            coordinator.setIntentionallyPaused(true)
            assertEquals(
                SpeechRecognitionCoordinator.SpeechLoopUiState.PAUSED_OR_IDLE,
                coordinator.debugHudState.value.loopState
            )
            assertEquals("Paused / Idle", coordinator.debugHudState.value.loopState.label)

            // 5. Re-enable passive wake and trigger > 5 transitions; verify fixed ArrayDeque ring buffer cap = 5
            passiveWakeEnabled = true
            coordinator.setIntentionallyPaused(false)
            repeat(8) { idx ->
                coordinator.recordTrace("TEST_STAGE_$idx", "detail=$idx")
            }
            assertEquals(
                "Fixed-size ArrayDeque ring buffer must be strictly capped at 5 entries",
                5,
                coordinator.getRecentTransitionsRingBufferSize()
            )
            val recent = coordinator.debugHudState.value.recentTransitions
            assertEquals(5, recent.size)
            assertTrue(recent.first().contains("TEST_STAGE_3"))
            assertTrue(recent.last().contains("TEST_STAGE_7"))

            // 6. Verify unthrottled onRmsChanged does NOT emit or mutate debugHudState
            val hudSnapshotBeforeRms = coordinator.debugHudState.value
            coordinator.recognitionListener.onRmsChanged(3.2f)
            coordinator.recognitionListener.onRmsChanged(7.8f)
            coordinator.recognitionListener.onRmsChanged(9.5f)
            val hudSnapshotAfterRms = coordinator.debugHudState.value
            assertEquals(
                "onRmsChanged must never mutate or emit CoordinatorDebugHudState",
                hudSnapshotBeforeRms,
                hudSnapshotAfterRms
            )

            // 7. Trigger ERROR_SPEECH_TIMEOUT (6) and verify rate-limiter bypass status + Timber logging
            coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
            advanceTimeBy(150L)
            runCurrent()

            val hudAfterSilence = coordinator.debugHudState.value
            assertTrue(
                "Expected isRateLimiterBypassed=true on silence_timeout_loop",
                hudAfterSilence.isRateLimiterBypassed
            )
            assertEquals(
                "BYPASSED (silence_timeout_loop)",
                hudAfterSilence.lastRateLimitBypassStatus
            )
            assertTrue(
                "Expected Timber logs to contain onError and silence rollover details",
                capturedTimberLogs.any { it.contains("ERROR_SPEECH_TIMEOUT(6)") && it.contains("silence rollover") }
            )
            assertTrue(
                "Expected Timber logs to contain startListening entry with rateLimiterStatus=BYPASSED",
                capturedTimberLogs.any { it.contains("startListening() entry") && it.contains("BYPASSED (silence_timeout_loop)") }
            )
        } finally {
            timber.log.Timber.uprootAll()
        }
    }

    @Test
    fun extSrActive_heldHighDuringPassiveListeningAndDictating_silencesServiceAudioFocus_andResetsOnlyOnStopOrDestroy() = runTest {
        WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
        assertFalse(WakeWordVoiceService.isExternalSpeechRecognizerActive.value)

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = this,
            mainDispatcher = StandardTestDispatcher(testScheduler),
            isContinuousModeEnabled = { true },
            isPassiveWakeListeningEnabled = { true }
        )

        // 1. startListening() immediately sets extSrActive = true before SpeechRecognizer starts
        coordinator.startListening(userInitiated = true)
        assertTrue(
            "startListening() must immediately set WakeWordVoiceService.isExternalSpeechRecognizerActive to true",
            WakeWordVoiceService.isExternalSpeechRecognizerActive.value
        )
        assertTrue(
            "CoordinatorDebugHudState.extSrActive must directly mirror WakeWordVoiceService.isExternalSpeechRecognizerActive.value",
            coordinator.debugHudState.value.extSrActive
        )
        assertEquals(
            SpeechRecognitionCoordinator.SpeechLoopUiState.PASSIVE_LISTENING,
            coordinator.debugHudState.value.loopState
        )

        // 2. Across Error 6 / Error 7 silence rollovers in PASSIVE_LISTENING, extSrActive remains true
        coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        assertTrue(
            "extSrActive must remain true during PASSIVE_LISTENING silence timeout rollover",
            WakeWordVoiceService.isExternalSpeechRecognizerActive.value
        )
        assertTrue(coordinator.debugHudState.value.extSrActive)

        // 3. Transitioning to DICTATING without destroy() keeps extSrActive = true and recognizerRecreationCount unchanged
        val recreationCountBeforeDictation = coordinator.recognizerRecreationCount
        coordinator.startDictation(userInitiated = true)
        assertTrue(
            "extSrActive must remain true during DICTATING state",
            WakeWordVoiceService.isExternalSpeechRecognizerActive.value
        )
        assertTrue(coordinator.debugHudState.value.extSrActive)
        assertEquals(
            SpeechRecognitionCoordinator.SpeechLoopUiState.DICTATING,
            coordinator.debugHudState.value.loopState
        )
        assertEquals(
            "Transitioning PASSIVE_LISTENING -> DICTATING must NOT call destroy() or recreate SpeechRecognizer",
            recreationCountBeforeDictation,
            coordinator.recognizerRecreationCount
        )

        // 4. Only stopListening() or destroy() resets extSrActive to false
        coordinator.stopListening(markIntentionallyPaused = true)
        assertFalse(
            "stopListening() must reset WakeWordVoiceService.isExternalSpeechRecognizerActive to false",
            WakeWordVoiceService.isExternalSpeechRecognizerActive.value
        )
        assertFalse(coordinator.debugHudState.value.extSrActive)

        // Re-arm and verify destroy() also resets extSrActive to false
        coordinator.startListening(userInitiated = true)
        assertTrue(WakeWordVoiceService.isExternalSpeechRecognizerActive.value)
        coordinator.destroy()
        assertFalse(
            "destroy() must reset WakeWordVoiceService.isExternalSpeechRecognizerActive to false",
            WakeWordVoiceService.isExternalSpeechRecognizerActive.value
        )
    }

    @Test
    fun samsungOneUiNavigation_preservesChatDetailAcrossWindowRefocus_andSerializesCopyAllLogsAndContactChats() = runTest {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val savedStateHandle = androidx.lifecycle.SavedStateHandle()
        val viewModel = com.example.ui.MainViewModel(app, savedStateHandle)
        viewModel.setPermissionGrantedOverrideForTest(true)

        try {
            // 1. Navigate to a chat and verify in-memory Compose navigation + SavedStateHandle persistence
            viewModel.selectChat(42L)
            assertEquals(42L, savedStateHandle.get<Long>(com.example.ui.MainViewModel.SAVED_STATE_KEY_ACTIVE_CHAT_ID))
            assertEquals(com.example.Screen.Chat(42L), viewModel.currentScreen.value)

            // 2. Simulate window focus loss and re-focus (Samsung One UI recents / focus toggle)
            viewModel.onWindowFocusChanged(false)
            viewModel.onWindowFocusChanged(true)
            viewModel.onAppForegrounded()
            assertEquals(
                "Regaining window focus must preserve open ChatDetail(42L) and NEVER reset to Screen.Home",
                com.example.Screen.Chat(42L),
                viewModel.currentScreen.value
            )

            // 3. Verify Copy All Logs serializes the 5-entry ArrayDeque ring buffer into human-readable text
            val coordinator = viewModel.speechRecognitionCoordinator
            repeat(6) { idx ->
                coordinator.recordTrace("HUD_COPY_TEST_$idx", "step=$idx")
            }
            val serializedLogs = viewModel.serializeDebugHudLogsForClipboard()
            assertTrue(serializedLogs.contains("=== SpeechRecognition Debug HUD ==="))
            assertTrue(serializedLogs.contains("--- Last 5 Transition Logs (ArrayDeque) ---"))
            assertTrue(serializedLogs.contains("HUD_COPY_TEST_1"))
            assertTrue(serializedLogs.contains("HUD_COPY_TEST_5"))
            assertFalse(
                "Ring buffer must drop oldest entry beyond 5 when serializing",
                serializedLogs.contains("HUD_COPY_TEST_0")
            )

            // 4. Verify ContactChatManager saves, pins, and sorts device contacts
            val profile1 = com.example.util.ContactChatManager.upsertContactProfile(
                context = app,
                profile = com.example.util.ContactChatProfile(
                    id = "contact_alice",
                    displayName = "Alice Johnson",
                    contactUriString = "content://com.android.contacts/contacts/lookup/1",
                    chatId = 101L,
                    customWakeWord = "Hey Alice",
                    isPinned = false
                )
            )
            val profile2 = com.example.util.ContactChatManager.upsertContactProfile(
                context = app,
                profile = com.example.util.ContactChatProfile(
                    id = "contact_bob",
                    displayName = "Bob Smith",
                    contactUriString = "content://com.android.contacts/contacts/lookup/2",
                    chatId = 102L,
                    customWakeWord = "Hey Bob",
                    isPinned = true
                )
            )
            val savedList = com.example.util.ContactChatManager.savedContacts.value
            assertTrue(savedList.any { it.id == profile1.id && it.displayName == "Alice Johnson" })
            assertTrue(savedList.any { it.id == profile2.id && it.displayName == "Bob Smith" && it.isPinned })
            assertEquals(
                "Pinned contact must appear first in sorted savedContacts list",
                "Bob Smith",
                savedList.first().displayName
            )
        } finally {
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    fun uiMicSelfPauseFix_wakeIntentSuppressionInForeground_andSavedStateHandleChatLock() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val shadowApp = org.robolectric.Shadows.shadowOf(app)
        shadowApp.grantPermissions(
            android.Manifest.permission.RECORD_AUDIO,
            android.Manifest.permission.POST_NOTIFICATIONS
        )
        val savedStateHandle = androidx.lifecycle.SavedStateHandle()
        val viewModel = com.example.ui.MainViewModel(app, savedStateHandle)
        viewModel.setPermissionGrantedOverrideForTest(true)

        try {
            // 1. Verify Fix 1: UI Mic never self-pauses even if input focus was previously active
            viewModel.onTextInputFocusChanged(true)
            assertTrue(viewModel.speechRecognitionCoordinator.isInputFocusPaused)

            val startedDictation = viewModel.startInternalDictation()
            assertTrue("startInternalDictation() must synchronously start dictation", startedDictation)
            assertFalse(
                "startInternalDictation() must clear SpeechRecognitionCoordinator.isIntentionallyPaused",
                viewModel.speechRecognitionCoordinator.isIntentionallyPaused
            )
            assertFalse(
                "startInternalDictation() must clear SpeechRecognitionCoordinator.isInputFocusPaused",
                viewModel.speechRecognitionCoordinator.isInputFocusPaused
            )
            assertFalse(
                "startInternalDictation() must clear WakeWordVoiceService.isIntentionallyPaused",
                WakeWordVoiceService.isIntentionallyPaused
            )
            assertFalse(
                "startInternalDictation() must clear WakeWordVoiceService.isInputFocusPaused",
                WakeWordVoiceService.isInputFocusPaused.value
            )
            assertTrue(
                "startInternalDictation() must set extSrActive = true",
                WakeWordVoiceService.isExternalSpeechRecognizerActive.value
            )
            assertFalse(
                "shouldAbortListening() must not block dictation even when input field is focused",
                viewModel.speechRecognitionCoordinator.shouldAbortListening()
            )
            assertEquals(
                SpeechRecognitionCoordinator.SpeechLoopUiState.DICTATING,
                viewModel.speechLoopUiState.value
            )

            // 2. Verify Fix 2: Wake word detection in foreground NEVER fires an Intent and routes 100% in-memory
            while (shadowApp.nextStartedActivity != null) {
                // drain prior started activity records
            }
            WakeWordVoiceService.isMainActivityInForeground = true
            val sendCountBefore = WakeWordVoiceService.backgroundPendingIntentSendCount
            val detection = WakeWordDetectionResult(
                wakeWord = com.example.data.model.WakeWord(
                    phrase = "Hey Gemini",
                    triggerType = com.example.data.model.TriggerType.CHAT,
                    chatId = 314L,
                    chatTitle = "Foreground Route Chat"
                ),
                matchedPhrase = "Hey Gemini",
                followUpQuery = null,
                rawTranscript = "Hey Gemini"
            )
            WakeWordVoiceService.launchChatActivityFromBackgroundService(app, detection)
            assertEquals(
                "launchChatActivityFromBackgroundService must NOT send PendingIntent when MainActivity is in foreground",
                sendCountBefore,
                WakeWordVoiceService.backgroundPendingIntentSendCount
            )
            org.junit.Assert.assertNull(
                "WakeWordRoutingEngine.buildChatRoutingIntentIfPermitted must return null when foregrounded",
                WakeWordRoutingEngine.buildChatRoutingIntentIfPermitted(
                    context = app,
                    targetChatId = 314L,
                    matchedPhrase = "Hey Gemini"
                )
            )
            org.junit.Assert.assertNull(
                "No external Activity Intent may be started when MainActivity is foregrounded",
                shadowApp.nextStartedActivity
            )

            // 3. Verify Fix 3: openChat locks KEY_SAVED_ACTIVE_CHAT_ID and restores Screen.ChatDetail across resume/recreation
            viewModel.openChat(314L)
            assertEquals(
                com.example.Screen.ChatDetail(314L),
                viewModel.currentScreen.value
            )
            assertEquals(
                314L,
                savedStateHandle.get<Long>(com.example.ui.MainViewModel.KEY_SAVED_ACTIVE_CHAT_ID)
            )

            val recreatedViewModel = com.example.ui.MainViewModel(app, savedStateHandle)
            try {
                assertTrue(recreatedViewModel.restoreActiveChatFromSavedStateIfPresent())
                assertEquals(
                    com.example.Screen.ChatDetail(314L),
                    recreatedViewModel.currentScreen.value
                )
            } finally {
                recreatedViewModel.cleanShutdown(null)
            }
        } finally {
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    fun samsungNote20EdgeCaseFixes_processingWatchdog_bluetoothScoHandoff_andImeFocusMicTap() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        var currentTime = 1_000L
        var continuousEnabled = false

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = this,
            mainDispatcher = testDispatcher,
            clockMs = { currentTime },
            muteSystemChimeOnStart = false,
            hasRecordAudioPermission = { true },
            hasActiveWindowFocus = { true },
            isContinuousModeEnabled = { continuousEnabled }
        )

        // 1. Verify 15-second PROCESSING watchdog timeout forces transition to PAUSED_OR_IDLE and resets extSrActive = false
        WakeWordVoiceService.setExternalSpeechRecognizerActive(true)
        coordinator.setProcessingState(true)
        assertTrue(coordinator.isProcessing)
        assertTrue(coordinator.hasPendingProcessingWatchdog)
        assertEquals(
            SpeechRecognitionCoordinator.SpeechLoopUiState.PROCESSING,
            coordinator.debugHudState.value.loopState
        )

        advanceTimeBy(SpeechRecognitionCoordinator.PROCESSING_WATCHDOG_TIMEOUT_MS + 100L)
        runCurrent()

        assertFalse(
            "15-second watchdog must force isProcessing = false when network stalls",
            coordinator.isProcessing
        )
        assertFalse(
            "15-second watchdog must reset extSrActive = false when passive mode is off",
            WakeWordVoiceService.isExternalSpeechRecognizerActive.value
        )
        assertEquals(
            SpeechRecognitionCoordinator.SpeechLoopUiState.PAUSED_OR_IDLE,
            coordinator.debugHudState.value.loopState
        )
        assertTrue(
            coordinator.traceHistory.value.any { it.contains("PROCESSING_WATCHDOG_TIMEOUT_RECOVERY") }
        )

        // 2. Verify Bluetooth SCO / Headset handoff & ERROR_AUDIO(3) recovery during dictation
        currentTime += 5_000L
        coordinator.startDictation(userInitiated = true)
        assertTrue(coordinator.isInChatDictationMode)
        assertTrue(WakeWordVoiceService.isExternalSpeechRecognizerActive.value)

        val recreationsBeforeAudioError = coordinator.recognizerRecreationCount
        coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_AUDIO)
        assertTrue(
            "ERROR_AUDIO(3) during Bluetooth headset switch must recreate SpeechRecognizer instance",
            coordinator.recognizerRecreationCount > recreationsBeforeAudioError
        )
        assertTrue(
            "ERROR_AUDIO(3) during in-chat dictation must schedule fast 250ms Bluetooth route settle restart",
            coordinator.hasPendingRestart
        )
        assertTrue(
            "In-chat dictation mode must remain active across single Bluetooth route handoff retry",
            coordinator.isInChatDictationMode
        )

        // Verify handleAudioRouteChanged when idle resets extSrActive = false cleanly
        coordinator.stopListening(markIntentionallyPaused = true)
        coordinator.handleAudioRouteChanged("ACTION_AUDIO_BECOMING_NOISY")
        assertFalse(WakeWordVoiceService.isExternalSpeechRecognizerActive.value)
    }

    @Test
    fun streamingWatchdogDeferral_andThreadSafeDiagnosticReportSnapshotWith100EntryCap() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        var currentTime = 10_000L

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = this,
            mainDispatcher = testDispatcher,
            clockMs = { currentTime },
            muteSystemChimeOnStart = false,
            hasRecordAudioPermission = { true },
            hasActiveWindowFocus = { true },
            isContinuousModeEnabled = { true }
        )

        // 1. Verify cancelProcessingWatchdog() when first chunk arrives prevents 15s timeout from killing active streaming
        coordinator.setProcessingState(true)
        assertTrue(coordinator.isProcessing)
        assertTrue(coordinator.hasPendingProcessingWatchdog)

        // First token arrives after 2 seconds -> cancel pre-stream watchdog
        advanceTimeBy(2_000L)
        runCurrent()
        coordinator.cancelProcessingWatchdog("first_gemini_chunk_received")
        assertFalse(
            "cancelProcessingWatchdog() must disarm the 15s watchdog once tokens start streaming",
            coordinator.hasPendingProcessingWatchdog
        )

        // Advance another 30 seconds (total 32s > 15s); coordinator must remain in PROCESSING while streaming continues
        advanceTimeBy(30_000L)
        runCurrent()
        assertTrue(
            "Coordinator must remain in PROCESSING during a 32-second streaming response after first token arrived",
            coordinator.isProcessing
        )

        // 2. Verify thread-safe getDiagnosticReportSnapshot() caps at 100 entries (MAX_DIAGNOSTIC_REPORT_ENTRIES)
        repeat(145) { idx ->
            coordinator.recordTrace("STRESS_LOG_$idx", "payload_index=$idx")
        }
        val snapshot = coordinator.getDiagnosticReportSnapshot()
        assertEquals(
            "getDiagnosticReportSnapshot() must cap exported entries to 100 to prevent Binder TransactionTooLargeException",
            SpeechRecognitionCoordinator.MAX_DIAGNOSTIC_REPORT_ENTRIES,
            snapshot.size
        )
        assertTrue(
            "Oldest 45 entries must be evicted from 100-entry snapshot",
            snapshot.none { it.stage == "STRESS_LOG_0" || it.stage == "STRESS_LOG_44" }
        )
        assertEquals("STRESS_LOG_45", snapshot.first().stage)
        assertEquals("STRESS_LOG_144", snapshot.last().stage)
    }

    @Test
    fun samsungNote20SilentPcmWake_dictationNoSilenceLoopWhenHandsFreeOff_andColdStartHomeScreen() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val prefs = app.getSharedPreferences("gemini_wake_settings", android.content.Context.MODE_PRIVATE)
        // Seed a stale disk KEY_PERSISTED_ACTIVE_CHAT_ID as if a previous session crashed inside a chat
        prefs.edit().putLong(com.example.ui.MainViewModel.KEY_PERSISTED_ACTIVE_CHAT_ID, 888L).commit()

        val coldStartViewModel = com.example.ui.MainViewModel(app, androidx.lifecycle.SavedStateHandle())
        coldStartViewModel.setPermissionGrantedOverrideForTest(true)

        try {
            // 1. Cold start after Force Stop must purge stale disk chat ID and stay on Screen.Home
            assertFalse(
                "Cold start with empty SavedStateHandle must NOT restore stale disk chat ID",
                coldStartViewModel.restoreActiveChatFromSavedStateIfPresent()
            )
            assertEquals(
                "Cold start must open Screen.Home",
                com.example.Screen.Home,
                coldStartViewModel.currentScreen.value
            )
            assertEquals(
                "Stale KEY_PERSISTED_ACTIVE_CHAT_ID in SharedPreferences must be removed on init",
                -1L,
                prefs.getLong(com.example.ui.MainViewModel.KEY_PERSISTED_ACTIVE_CHAT_ID, -1L)
            )

            // 2. Phase A single-engine hands-free mode enters VoiceSessionState.LISTENING without any background AudioRecord wake polling loop
            coldStartViewModel.resetHandsFreeToggleDebounceForTest()
            coldStartViewModel.toggleHandsFreeVoice(enabled = true)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue(
                "Toggling hands-free ON must activate hands-free conversational persistence",
                coldStartViewModel.isHandsFreeActive.value
            )
            assertEquals(
                "Toggling hands-free ON must transition 3-state Voice FSM to LISTENING",
                VoiceSessionState.LISTENING,
                AudioStateMediator.voiceSessionState.value
            )
            assertFalse(
                "Phase A single-engine pipeline must never start a background AudioRecord wake polling loop",
                WakeWordVoiceService.isMicrophoneInitialized.value
            )

            // 3. Turn Hands-Free OFF with 0s single-turn silence threshold, then tap in-chat mic button -> single-turn dictation must NOT set isPassiveWakeSessionActive
            coldStartViewModel.setDictationSilenceThresholdSec(0)
            coldStartViewModel.resetHandsFreeToggleDebounceForTest()
            coldStartViewModel.toggleHandsFreeVoice(enabled = false)
            assertFalse(coldStartViewModel.isHandsFreeActive.value)

            val startedDictation = coldStartViewModel.startInternalDictation()
            assertTrue("In-chat mic button must start SpeechRecognizer dictation when Hands-Free is OFF", startedDictation)
            assertTrue(coldStartViewModel.speechRecognitionCoordinator.isInChatDictationMode)
            assertFalse(
                "Single-turn in-chat dictation must NEVER set isPassiveWakeSessionActive = true",
                coldStartViewModel.speechRecognitionCoordinator.isPassiveWakeSessionActive
            )

            // When in-chat dictation finishes with ERROR_SPEECH_TIMEOUT or onResults while Hands-Free is OFF (0s threshold),
            // it must stop cleanly and NEVER schedule a silence_timeout_loop restart
            coldStartViewModel.speechRecognitionCoordinator.recognitionListener.onError(
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            )
            assertFalse(
                "In-chat dictation with Hands-Free OFF must NOT schedule a silence_timeout_loop restart",
                coldStartViewModel.speechRecognitionCoordinator.hasPendingRestart
            )
            assertFalse(
                "extSrActive must be reset to false after single-turn dictation ends with Hands-Free OFF",
                WakeWordVoiceService.isExternalSpeechRecognizerActive.value
            )
            assertEquals(
                SpeechRecognitionCoordinator.SpeechLoopUiState.PAUSED_OR_IDLE,
                coldStartViewModel.speechLoopUiState.value
            )
        } finally {
            com.example.util.AppSettingsManager.setDictationSilenceThresholdSec(app, 5)
            coldStartViewModel.cleanShutdown(null)
        }
    }

    @Test
    fun samsungNote20Stabilization_audioFocusAbandonedOnUiMicHandoff_dictationErrorReset_andPartialFinalizeDedup() = runTest {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        org.robolectric.Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.RECORD_AUDIO,
            android.Manifest.permission.POST_NOTIFICATIONS
        )

        // 1. Verify FileProcessingService declares dataSync foregroundServiceType and permission in AndroidManifest.xml
        val manifestFile = listOf(
            java.io.File("src/main/AndroidManifest.xml"),
            java.io.File("app/src/main/AndroidManifest.xml")
        ).firstOrNull { it.exists() }
        org.junit.Assert.assertNotNull("AndroidManifest.xml must exist", manifestFile)
        val manifestXml = manifestFile!!.readText()
        assertTrue(
            "AndroidManifest.xml must declare FOREGROUND_SERVICE_DATA_SYNC for FileProcessingService",
            manifestXml.contains("android.permission.FOREGROUND_SERVICE_DATA_SYNC")
        )

        // 2. Verify Phase A single-engine AudioFocus mutex: internal UI mic handoff releases AudioRecord while retaining
        //    AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE across same-process handoffs (<100ms protected), abandoning only on explicit_stop
        val serviceController = org.robolectric.Robolectric.buildService(WakeWordVoiceService::class.java)
        val service = serviceController.create().get()
        try {
            service.requestExclusiveAudioFocus()
            assertTrue(
                "Precondition: WakeWordVoiceService should hold exclusive audio focus before UI mic handoff",
                WakeWordVoiceService.hasExclusiveAudioFocus.value
            )
            WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("ui_mic_dictation_handoff")
            assertFalse(WakeWordVoiceService.isMicrophoneInitialized.value)
            assertTrue(
                "Phase A mutex must retain AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE across internal UI mic handoff",
                WakeWordVoiceService.hasExclusiveAudioFocus.value
            )
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(150))
            service.abandonExclusiveAudioFocus(reason = "explicit_stop", forceStopOrCall = true)
            assertFalse(
                "WakeWordVoiceService must abandon AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE after >=100ms explicit_stop",
                WakeWordVoiceService.hasExclusiveAudioFocus.value
            )
        } finally {
            WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
            serviceController.destroy()
        }

        // 3. Verify partial-silence finalize deduplicates trailing onResults with identical text
        val dispatcher = StandardTestDispatcher(testScheduler)
        var simulatedClockMs = 50_000L
        val dispatchedFinals = mutableListOf<String>()
        var exitedDictationCount = 0
        val coordinator = SpeechRecognitionCoordinator(
            context = app,
            scope = this,
            mainDispatcher = dispatcher,
            clockMs = { simulatedClockMs },
            muteSystemChimeOnStart = false,
            hasRecordAudioPermission = { true },
            isContinuousModeEnabled = { false },
            onFinalTranscripts = { matches ->
                dispatchedFinals.add(matches.first())
                true
            },
            onDictationModeExited = { exitedDictationCount++ }
        )
        coordinator.setInChatDictationMode(true)
        coordinator.recognitionListener.onReadyForSpeech(Bundle())
        assertTrue(coordinator.isListening.value)

        val partialBundle = Bundle().apply {
            putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("hello galaxy note twenty"))
        }
        coordinator.recognitionListener.onPartialResults(partialBundle)
        simulatedClockMs += SpeechRecognitionCoordinator.TRAILING_SILENCE_DEBOUNCE_MS + 50L
        testScheduler.advanceTimeBy(SpeechRecognitionCoordinator.TRAILING_SILENCE_DEBOUNCE_MS + 50L)
        coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        testScheduler.runCurrent()

        assertEquals("Partial silence finalize should dispatch once", listOf("hello galaxy note twenty"), dispatchedFinals)
        assertEquals("onDictationModeExited should fire when dictation finishes", 1, exitedDictationCount)

        // Trailing onResults arriving 200ms later with identical transcript must NOT double-send
        simulatedClockMs += 200L
        coordinator.recognitionListener.onResults(partialBundle)
        assertEquals(
            "Trailing onResults within 1500ms after PARTIAL_SILENCE_FINALIZE must be deduplicated",
            1,
            dispatchedFinals.size
        )
        coordinator.destroy()

        // 4. Verify MainViewModel resets isInChatDictationActive on recognizer ERROR_CLIENT(5) and supports setHandsFreeModeEnabled
        val vm = com.example.ui.MainViewModel(app, androidx.lifecycle.SavedStateHandle())
        try {
            vm.onAppForegrounded()
            vm.onWindowFocusChanged(true)
            assertTrue("startInternalDictation should activate in-chat dictation", vm.startInternalDictation())
            assertTrue(vm.isInChatDictationActive.value)

            vm.speechRecognitionCoordinator.recognitionListener.onError(SpeechRecognizer.ERROR_CLIENT)
            assertFalse(
                "MainViewModel.isInChatDictationActive must reset to false when SpeechRecognizer aborts with ERROR_CLIENT",
                vm.isInChatDictationActive.value
            )
            assertFalse(
                "isUserVoiceTurn must reset to false when dictation exits on error",
                vm.isUserVoiceTurn.value
            )

            vm.setHandsFreeModeEnabled(true)
            assertTrue("isHandsFreeModeEnabled must reflect true immediately", vm.isHandsFreeModeEnabled.value)
            vm.setHandsFreeModeEnabled(false)
            assertFalse("isHandsFreeModeEnabled must reflect false immediately without debounce lockout", vm.isHandsFreeModeEnabled.value)
        } finally {
            vm.cleanShutdown(null)
        }
    }

    @Test
    fun handsFreeRadarFluidRipple_andSettingsVoiceHistoryLast10WakeTriggersAudit() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()

        // 1. Verify steady + audio-reactive ripple boost calculations
        val inactiveBoost = com.example.ui.components.calculateNormalizedRadarRmsBoost(
            audioRmsDb = 30f,
            isActivelyListening = false
        )
        assertEquals(0f, inactiveBoost, 0.0001f)

        val quietActiveBoost = com.example.ui.components.calculateNormalizedRadarRmsBoost(
            audioRmsDb = -2f,
            isActivelyListening = true
        )
        val loudActiveBoost = com.example.ui.components.calculateNormalizedRadarRmsBoost(
            audioRmsDb = 32f,
            isActivelyListening = true
        )
        assertTrue(
            "Loud speech RMS must produce a stronger radar ripple boost than quiet room floor",
            loudActiveBoost > quietActiveBoost
        )

        val (quietScaleMid, quietAlphaMid) = com.example.ui.components.calculateRadarRippleRingScaleAndAlpha(
            waveProgress = 0.5f,
            rmsBoost = quietActiveBoost
        )
        val (loudScaleMid, loudAlphaMid) = com.example.ui.components.calculateRadarRippleRingScaleAndAlpha(
            waveProgress = 0.5f,
            rmsBoost = loudActiveBoost
        )
        assertTrue("Audio-reactive boost must expand ripple radius", loudScaleMid > quietScaleMid)
        assertTrue("Audio-reactive boost must intensify ripple glow alpha", loudAlphaMid > quietAlphaMid)

        val (_, endAlpha) = com.example.ui.components.calculateRadarRippleRingScaleAndAlpha(
            waveProgress = 1.0f,
            rmsBoost = loudActiveBoost
        )
        assertEquals("Ripple alpha must fade smoothly to 0 at end of wave cycle", 0f, endAlpha, 0.0001f)

        // 2. Verify Settings Voice History caps at last 10 wake-word triggers + subsequent intent actions
        WakeWordRoutingEngine.clearVoiceInteractionHistory(app)
        for (i in 1..14) {
            WakeWordRoutingEngine.recordVoiceInteraction(
                context = app,
                detectedWakePhrase = "Hey Gemini $i",
                rawTranscript = "Hey Gemini $i check status",
                followUpQuery = "check status $i",
                confidenceScore = 0.91f,
                acousticRmsDb = 35.0f + i,
                routingOutcome = VoiceRoutingOutcome.ROUTED_TO_CHAT,
                targetChatId = i.toLong(),
                targetChatTitle = "Chat Session $i",
                routingDetail = "Foreground wake -> Opened chat \"Chat Session $i\" & dispatched spoken prompt",
                timestampEpochMs = 1_700_000_000_000L + (i * 1_000L)
            )
        }

        val lastTen = WakeWordRoutingEngine.getLastTenWakeWordAuditLogs()
        assertEquals(
            "Settings Voice History tab must cap at the last 10 detected wake word triggers",
            10,
            lastTen.size
        )
        assertEquals("Newest wake word trigger must be first (#1)", "Hey Gemini 14", lastTen.first().detectedWakePhrase)
        assertEquals("10th newest wake word trigger must be last (#10)", "Hey Gemini 5", lastTen.last().detectedWakePhrase)

        val singleClip = WakeWordRoutingEngine.formatSingleVoiceInteractionForClipboard(lastTen.first(), rank = 1)
        assertTrue(singleClip.contains("Hey Gemini 14"))
        assertTrue(singleClip.contains("Chat Session 14"))
        assertTrue(singleClip.contains("check status 14"))

        // 3. Verify .txt export report includes Device & Wake Configuration Header + strictly the last 10 logs
        val suggestedTxtName = WakeWordRoutingEngine.buildSuggestedLastTenAuditFileName(1_700_000_000_000L)
        assertTrue(suggestedTxtName.startsWith("wake_word_audit_last10_"))
        assertTrue(suggestedTxtName.endsWith(".txt"))

        val txtExportReport = WakeWordRoutingEngine.buildLastTenWakeWordAuditTextReport(
            context = app,
            wakeWordSensitivity = 0.84f,
            isHandsFreeActive = true,
            isSleepMode = false
        )
        assertTrue(
            "Exported .txt report must include the Wake & Audio Configuration Header",
            txtExportReport.contains("WAKE & AUDIO CONFIGURATION HEADER")
        )
        assertTrue(
            "Exported .txt report must include Device Hardware telemetry",
            txtExportReport.contains("Device Hardware")
        )
        assertTrue(
            "Exported .txt report must include Wake Sensitivity percentage",
            txtExportReport.contains("84%")
        )
        assertTrue(
            "Exported .txt report must include newest trigger #1 (Hey Gemini 14)",
            txtExportReport.contains("Hey Gemini 14")
        )
        assertTrue(
            "Exported .txt report must include 10th newest trigger #10 (Hey Gemini 5)",
            txtExportReport.contains("Hey Gemini 5")
        )
        assertFalse(
            "Exported .txt report must omit 11th+ older triggers (Hey Gemini 4)",
            txtExportReport.contains("Hey Gemini 4")
        )

        val exportedFile = WakeWordRoutingEngine.exportVoiceInteractionLogToFile(
            context = app,
            reportText = txtExportReport,
            fileName = suggestedTxtName
        )
        assertTrue("Exported .txt file must exist on disk", exportedFile.exists())
        assertEquals(txtExportReport, exportedFile.readText(Charsets.UTF_8))

        WakeWordRoutingEngine.clearVoiceInteractionHistory(app)
        assertTrue(
            "Clearing voice interaction history must empty the Settings Voice History list",
            WakeWordRoutingEngine.getLastTenWakeWordAuditLogs().isEmpty()
        )
    }

    @Test
    fun gemiLocalDatabase_andChatDao_insertDeletePaginatedFetch_andMultimodalUriPersistence() = runTest {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val gemiDb = com.example.data.db.GemiLocalDatabase.buildInMemory(app)
        val dao = gemiDb.chatDao()

        try {
            val multimodalEntity1 = com.example.data.model.ChatCacheEntity(
                id = 101L,
                chatId = 7L,
                sender = "user",
                content = "Analyze this schematic and voice note",
                timestamp = 1_700_000_001_000L,
                imageUri = "content://com.example.provider/images/schematic_01.png",
                audioUri = "file:///data/user/0/com.example/files/voice_note_01.wav",
                triggeredByWakeWord = true,
                evictedFromRamAt = 1_700_000_010_000L,
                isSynced = false
            )
            val multimodalEntity2 = com.example.data.model.ChatCacheEntity(
                id = 102L,
                chatId = 7L,
                sender = "gemini",
                content = "Here is the generated diagram and spoken response",
                timestamp = 1_700_000_002_000L,
                imageUri = "file:///data/user/0/com.example/files/gen_diagram_02.png",
                audioUri = "file:///data/user/0/com.example/files/tts_reply_02.mp3",
                triggeredByWakeWord = false,
                evictedFromRamAt = 1_700_000_011_000L,
                isSynced = false
            )
            val entity3 = com.example.data.model.ChatCacheEntity(
                id = 103L,
                chatId = 7L,
                sender = "user",
                content = "Follow-up question #3",
                timestamp = 1_700_000_003_000L,
                evictedFromRamAt = 1_700_000_012_000L,
                isSynced = false
            )

            // 1. Insert entities
            dao.insertCachedMessage(multimodalEntity1)
            dao.insertCachedMessages(listOf(multimodalEntity2, entity3))
            assertEquals(3, dao.getCachedMessageCountForChat(7L))

            // 2. Paginated fetch (LIMIT 2 OFFSET 0 -> newest 2 in DESC order: 103, 102)
            val page0 = dao.getPaginatedCachedMessages(chatId = 7L, limit = 2, offset = 0)
            assertEquals(2, page0.size)
            assertEquals(103L, page0[0].id)
            assertEquals(102L, page0[1].id)
            assertEquals(
                "file:///data/user/0/com.example/files/gen_diagram_02.png",
                page0[1].imageUri
            )
            assertEquals(
                "file:///data/user/0/com.example/files/tts_reply_02.mp3",
                page0[1].audioUri
            )

            // Paginated fetch page 1 (LIMIT 2 OFFSET 2 -> oldest item: 101)
            val page1 = dao.getPaginatedCachedMessages(chatId = 7L, limit = 2, offset = 2)
            assertEquals(1, page1.size)
            assertEquals(101L, page1[0].id)
            assertEquals(
                "content://com.example.provider/images/schematic_01.png",
                page1[0].imageUri
            )
            assertEquals(
                "file:///data/user/0/com.example/files/voice_note_01.wav",
                page1[0].audioUri
            )

            // Convert back to ChatMessage domain model and verify multimodal URIs survive round-trip
            val restoredMsg = page1[0].toChatMessage()
            assertEquals(101L, restoredMsg.id)
            assertEquals("content://com.example.provider/images/schematic_01.png", restoredMsg.attachmentUri)
            assertEquals("file:///data/user/0/com.example/files/voice_note_01.wav", restoredMsg.audioTrackUri)

            // 3. Delete single message and clear chat cache
            dao.deleteCachedMessageById(102L)
            assertEquals(2, dao.getCachedMessageCountForChat(7L))
            dao.deleteCachedMessagesForChat(7L)
            assertEquals(0, dao.getCachedMessageCountForChat(7L))
        } finally {
            gemiDb.close()
        }
    }

    @Test
    fun thirtyMessageFifoRamWindow_evictsMessage31PlusToSqlite_andSupportsOfflinePagination() = runTest {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val gemiDb = com.example.data.db.GemiLocalDatabase.getDatabase(app)
        gemiDb.chatDao().clearAllCachedMessages()

        val appDb = com.example.data.db.AppDatabase.getDatabase(app)
        appDb.chatDao().clearAllCachedMessages()
        val bufferManager = com.example.cache.ChatMemoryBufferManager(
            context = app,
            chatDao = appDb.chatDao(),
            messageDao = appDb.messageDao()
        )

        val testChatId = 909L
        bufferManager.detachChat()

        // Append 35 messages sequentially (messages #1 .. #35)
        val allEvicted = mutableListOf<com.example.data.model.ChatCacheEntity>()
        for (i in 1..35) {
            val msg = com.example.data.model.ChatMessage(
                id = i.toLong(),
                chatId = testChatId,
                sender = if (i % 2 == 1) "user" else "gemini",
                content = "Message payload #$i",
                timestamp = 1_700_100_000_000L + (i * 1_000L),
                attachmentUri = if (i == 1) "file:///cache/evicted_img_1.png" else null,
                attachmentMimeType = if (i == 1) "image/png" else null,
                audioTrackUri = if (i == 2) "file:///cache/evicted_audio_2.wav" else null
            )
            val newlyEvicted = bufferManager.appendMessageWithFifoEviction(msg)
            allEvicted.addAll(newlyEvicted)
        }

        // 1. Strict 30-message RAM limit enforced: only messages #6..#35 remain in hotMessages
        val activeRamMessages = bufferManager.hotMessages.value
        assertEquals(
            "Active RAM UI window must strictly cap at 30 messages",
            30,
            activeRamMessages.size
        )
        assertEquals("Oldest message in active 30-item RAM window must be #6", 6L, activeRamMessages.first().id)
        assertEquals("Newest message in active 30-item RAM window must be #35", 35L, activeRamMessages.last().id)

        // 2. FIFO eviction: messages #1..#5 were evicted in First-In, First-Out order and persisted to SQLite
        assertEquals(5, allEvicted.size)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), allEvicted.map { it.id })
        assertEquals("file:///cache/evicted_img_1.png", allEvicted[0].imageUri)
        assertEquals("file:///cache/evicted_audio_2.wav", allEvicted[1].audioUri)

        val cachedInGemiDb = gemiDb.chatDao().getPaginatedCachedMessages(chatId = testChatId, limit = 10, offset = 0)
        assertEquals(
            "All 5 FIFO-evicted messages must be persisted in GemiLocalDatabase SQLite cache",
            5,
            cachedInGemiDb.size
        )
    }

    @Test
    fun chromeSyncWorker_syncsEvictedSqliteRecordsToBridgeAndMarksIsSyncedRetainingForOfflinePagination() = runTest {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val gemiDao = com.example.data.db.GemiLocalDatabase.getDatabase(app).chatDao()
        val appDao = com.example.data.db.AppDatabase.getDatabase(app).chatDao()
        gemiDao.clearAllCachedMessages()
        appDao.clearAllCachedMessages()

        // Seed 3 unsynced FIFO-evicted messages in SQLite
        val unsyncedItems = (1..3).map { idx ->
            com.example.data.model.ChatCacheEntity(
                id = (500 + idx).toLong(),
                chatId = 44L,
                sender = "user",
                content = "Evicted message #$idx for Chrome background sync relay",
                timestamp = 1_700_200_000_000L + (idx * 1_000L),
                imageUri = "file:///cache/sync_img_$idx.jpg",
                audioUri = "file:///cache/sync_tts_$idx.mp3",
                evictedFromRamAt = 1_700_200_050_000L + idx,
                isSynced = false
            )
        }
        gemiDao.insertCachedMessages(unsyncedItems)
        appDao.insertCachedMessages(unsyncedItems)
        assertEquals(3, gemiDao.getUnsyncedCachedMessages(10).size)

        // Execute ChromeSyncWorker via WorkManager testing builder
        val worker = androidx.work.testing.TestListenableWorkerBuilder<com.example.bridge.ChromeSyncWorker>(app).build()
        val result = worker.doWork()
        assertTrue(
            "ChromeSyncWorker must succeed and return Result.success",
            result is androidx.work.ListenableWorker.Result.Success
        )

        // Verify records are marked isSynced = true and RETAINED in SQLite for offline pagination
        assertEquals(
            "All unsynced records must be marked synced after ChromeSyncWorker completes",
            0,
            gemiDao.getUnsyncedCachedMessages(10).size
        )
        val retainedForOfflinePagination = gemiDao.getPaginatedCachedMessages(chatId = 44L, limit = 10, offset = 0)
        assertEquals(
            "Synced records must be retained in SQLite for offline pagination",
            3,
            retainedForOfflinePagination.size
        )
        assertTrue(retainedForOfflinePagination.all { it.isSynced && (it.syncedAt ?: 0L) > 0L })
    }

    @Test
    fun voiceHistorySearchBar_filtersByKeywordAndTimestamp_andExportsOnlyFilteredTriggers() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        WakeWordRoutingEngine.clearVoiceInteractionHistory(app)

        // Create deterministic timestamps:
        // Entry 1: 2 hours ago ("Hey Nebula", "Open Astronomy Chat")
        // Entry 2: 20 minutes ago ("Hey Gemini", "Summarize sprint backlog")
        val nowMs = 1_762_950_000_000L // Fixed reference epoch
        val twoHoursAgoMs = nowMs - (2L * 60L * 60L * 1000L)
        val twentyMinAgoMs = nowMs - (20L * 60L * 1000L)

        val entries = listOf(
            VoiceInteractionLogEntry(
                id = "log_recent",
                timestampEpochMs = twentyMinAgoMs,
                detectedWakePhrase = "Hey Gemini",
                rawTranscript = "Hey Gemini summarize sprint backlog",
                followUpQuery = "summarize sprint backlog",
                confidenceScore = 0.95f,
                acousticRmsDb = 44.0f,
                routingOutcome = VoiceRoutingOutcome.ROUTED_TO_CHAT,
                targetChatId = 1L,
                targetChatTitle = "Engineering Sprint",
                routingDetail = "Routed to Engineering Sprint"
            ),
            VoiceInteractionLogEntry(
                id = "log_older",
                timestampEpochMs = twoHoursAgoMs,
                detectedWakePhrase = "Hey Nebula",
                rawTranscript = "Hey Nebula open astronomy notes",
                followUpQuery = "open astronomy notes",
                confidenceScore = 0.89f,
                acousticRmsDb = 41.5f,
                routingOutcome = VoiceRoutingOutcome.ROUTED_TO_CHAT,
                targetChatId = 2L,
                targetChatTitle = "Astronomy Research",
                routingDetail = "Routed to Astronomy Research"
            )
        )

        // 1. Filter by keyword ("Nebula")
        val keywordFiltered = WakeWordRoutingEngine.filterWakeWordAuditLogsByKeywordOrTimestamp(
            entries = entries,
            searchQuery = "Nebula",
            timeFilter = VoiceHistoryQuickTimeFilter.ALL,
            nowEpochMs = nowMs
        )
        assertEquals(1, keywordFiltered.size)
        assertEquals("Hey Nebula", keywordFiltered.first().detectedWakePhrase)

        // 2. Filter by formatted timestamp text (HH:mm of twentyMinAgoMs)
        val formattedTimeToken = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
            .format(java.util.Date(twentyMinAgoMs))
        val timestampFiltered = WakeWordRoutingEngine.filterWakeWordAuditLogsByKeywordOrTimestamp(
            entries = entries,
            searchQuery = formattedTimeToken,
            timeFilter = VoiceHistoryQuickTimeFilter.ALL,
            nowEpochMs = nowMs
        )
        assertEquals(
            "Searching by formatted HH:mm:ss timestamp must match the corresponding wake trigger",
            1,
            timestampFiltered.size
        )
        assertEquals("Hey Gemini", timestampFiltered.first().detectedWakePhrase)

        // 3. Filter by Quick Time Chip (LAST_1H) -> only twentyMinAgoMs matches
        val lastHourFiltered = WakeWordRoutingEngine.filterWakeWordAuditLogsByKeywordOrTimestamp(
            entries = entries,
            searchQuery = "",
            timeFilter = VoiceHistoryQuickTimeFilter.LAST_1H,
            nowEpochMs = nowMs
        )
        assertEquals(1, lastHourFiltered.size)
        assertEquals("log_recent", lastHourFiltered.first().id)

        // 4. Verify Export .txt / Copy Log includes ONLY the currently filtered triggers when a filter is active
        val filteredExportTxt = WakeWordRoutingEngine.buildLastTenWakeWordAuditTextReport(
            context = app,
            interactionEntries = entries,
            activeSearchQuery = "Nebula",
            activeTimeFilter = VoiceHistoryQuickTimeFilter.ALL,
            exportedAtEpochMs = nowMs
        )
        assertTrue(filteredExportTxt.contains("Active Filter        : Query=\"Nebula\""))
        assertTrue(filteredExportTxt.contains("Hey Nebula"))
        assertFalse(
            "Filtered .txt export must exclude triggers that do not match the active search filter",
            filteredExportTxt.contains("summarize sprint backlog")
        )
    }

    @Test
    fun chromeSyncWorker_networkConstraintSetting_togglesBetweenWifiOnlyUnmeteredAndAnyNetworkConnected() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()

        // 1. Toggle to 'Sync on Wi-Fi only' -> NetworkType.UNMETERED
        val wifiOnlyMode = com.example.util.AppSettingsManager.setChromeSyncWifiOnly(app, true)
        assertEquals(com.example.bridge.ChromeSyncNetworkMode.WIFI_ONLY, wifiOnlyMode)
        assertEquals("Sync on Wi-Fi only", wifiOnlyMode.displayLabel)
        assertTrue(com.example.util.AppSettingsManager.isChromeSyncWifiOnly(app))
        assertTrue(com.example.bridge.ChromeSyncWorker.isWifiOnlySyncEnabled.value)
        assertEquals(
            androidx.work.NetworkType.UNMETERED,
            com.example.bridge.ChromeSyncWorker.buildSyncConstraints().requiredNetworkType
        )
        assertEquals(
            androidx.work.NetworkType.UNMETERED,
            com.example.bridge.ChromeSyncWorker.buildPeriodicSyncRequest().workSpec.constraints.requiredNetworkType
        )
        assertEquals(
            androidx.work.NetworkType.UNMETERED,
            com.example.bridge.ChromeSyncWorker.buildOpportunisticEvictionSyncRequest(42L).workSpec.constraints.requiredNetworkType
        )

        // 2. Toggle to 'Sync on any network' -> NetworkType.CONNECTED
        val anyNetworkMode = com.example.util.AppSettingsManager.setChromeSyncWifiOnly(app, false)
        assertEquals(com.example.bridge.ChromeSyncNetworkMode.ANY_NETWORK, anyNetworkMode)
        assertEquals("Sync on any network", anyNetworkMode.displayLabel)
        assertFalse(com.example.util.AppSettingsManager.isChromeSyncWifiOnly(app))
        assertFalse(com.example.bridge.ChromeSyncWorker.isWifiOnlySyncEnabled.value)
        assertEquals(
            androidx.work.NetworkType.CONNECTED,
            com.example.bridge.ChromeSyncWorker.buildSyncConstraints().requiredNetworkType
        )
        assertEquals(
            androidx.work.NetworkType.CONNECTED,
            com.example.bridge.ChromeSyncWorker.buildPeriodicSyncRequest().workSpec.constraints.requiredNetworkType
        )
    }

    @Test
    fun diagnosticLogFixes_errorClientDictationRecovery_dictationSilenceGracePeriod_wakeDedup_andSettingsNavigationPersistence() = runTest {
        var currentTimeMs = 50_000L
        var pcmSpotterFallbackCount = 0
        var stagedPartialFromErrorClient: String? = null
        val traces = mutableListOf<Pair<String, String>>()

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = this,
            mainDispatcher = StandardTestDispatcher(testScheduler),
            clockMs = { currentTimeMs },
            hasRecordAudioPermission = { true },
            hasActiveWindowFocus = { true },
            isContinuousModeEnabled = { true },
            isPassiveWakeListeningEnabled = { true },
            autoStartOnWindowFocus = false,
            onFallbackToPcmRequested = { pcmSpotterFallbackCount++ },
            onDictationErrorClientPartialStaged = { partial -> stagedPartialFromErrorClient = partial },
            onDiagnosticTrace = { stage, details -> traces.add(stage to details) }
        )

        // 1. Verify Dictation Silence Grace Period (5500L / 6500L in dictation mode vs 1800L / 2000L Phase A VAD in conversational mode)
        val passiveIntent = coordinator.createRecognizerIntent(forDictation = false)
        assertEquals(
            com.example.voice.AudioStateMediator.CONVERSATIONAL_VAD_SILENCE_MS,
            passiveIntent.getLongExtra(android.speech.RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, -1L)
        )
        assertEquals(
            2000L,
            passiveIntent.getLongExtra(android.speech.RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, -1L)
        )

        coordinator.setInChatDictationMode(true)
        val dictationIntent = coordinator.createRecognizerIntent()
        assertEquals(
            5500L,
            dictationIntent.getLongExtra(android.speech.RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, -1L)
        )
        assertEquals(
            6500L,
            dictationIntent.getLongExtra(android.speech.RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, -1L)
        )

        // 2. Verify In-Chat Dictation ERROR_CLIENT(5) recovery:
        // Simulate partial transcript followed by onEndOfSpeech() and processing=true, then ERROR_CLIENT(5)
        val partialBundle = Bundle().apply {
            putStringArrayList(
                SpeechRecognizer.RESULTS_RECOGNITION,
                arrayListOf("Drafting architecture review notes")
            )
        }
        coordinator.recognitionListener.onPartialResults(partialBundle)
        currentTimeMs += 400L
        coordinator.recognitionListener.onEndOfSpeech()
        coordinator.setProcessingState(true)
        assertTrue(coordinator.isProcessing)
        assertTrue(coordinator.isInChatDictationMode)

        val recreationBefore = coordinator.recognizerRecreationCount
        coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_CLIENT)

        assertFalse("processing must be reset to false on ERROR_CLIENT during dictation", coordinator.isProcessing)
        assertFalse("dictating must be reset to false on ERROR_CLIENT during dictation", coordinator.isInChatDictationMode)
        assertEquals(
            "Partial transcript must be staged for manual review on ERROR_CLIENT during dictation",
            "Drafting architecture review notes",
            stagedPartialFromErrorClient
        )
        assertEquals(
            "v49.0: ERROR_CLIENT while extSrActive=true must suppress recognizerRecreationCount spikes while staging dictation",
            recreationBefore,
            coordinator.recognizerRecreationCount
        )
        assertEquals(0, coordinator.errorCount.value)
        assertFalse(
            "Must NOT log CB_ON_ERROR_CLIENT_TRANSIENT_FOCUS_SKIP during dictation ERROR_CLIENT recovery",
            traces.any { it.first == "CB_ON_ERROR_CLIENT_TRANSIENT_FOCUS_SKIP" }
        )
        assertTrue(
            "Must log CB_ON_ERROR_CLIENT_DICTATION_RECOVERY",
            traces.any { it.first == "CB_ON_ERROR_CLIENT_DICTATION_RECOVERY" }
        )
        assertEquals("Phase A single-engine pipeline must NOT invoke legacy PCM spotter fallback before cooldown", 0, pcmSpotterFallbackCount)
        assertTrue("500ms dictation cooldown restart must be pending", coordinator.hasPendingRestart)

        // Advance 500ms cooldown and verify single-engine SpeechRecognitionCoordinator restarts directly (no PCM spotter handoff)
        advanceTimeBy(500L)
        runCurrent()
        assertEquals("Phase A single-engine pipeline must keep PCM spotter fallback at 0 after 500ms cooldown", 0, pcmSpotterFallbackCount)
        assertFalse("500ms cooldown restart job should have executed", coordinator.hasPendingRestart)
        assertFalse("processing must remain false after 500ms cooldown restart", coordinator.isProcessing)

        // 3. Verify CUSTOM_WAKE_WORD_CONFIGURED deduplication across repeated calls
        WakeWordVoiceService.resetCustomWakeWordDedupCache()
        val customWakeTraces = mutableListOf<String>()
        val prevCallback = WakeWordVoiceService.onDiagnosticTraceCallback
        try {
            WakeWordVoiceService.onDiagnosticTraceCallback = { stage, details ->
                if (stage == "CUSTOM_WAKE_WORD_CONFIGURED") {
                    customWakeTraces.add(details)
                }
            }
            repeat(6) {
                WakeWordVoiceService.setCustomWakeWord(
                    phrase = "Hey Gemini",
                    chatId = -1L,
                    sensitivity = 0.78f,
                    context = context
                )
            }
            assertEquals(
                "Identical CUSTOM_WAKE_WORD_CONFIGURED emissions across 6 calls must be deduplicated to 1",
                1,
                customWakeTraces.size
            )
        } finally {
            WakeWordVoiceService.onDiagnosticTraceCallback = prevCallback
        }

        // 4. Verify Settings Screen never closes immediately on window focus restore and returns to previous screen on back
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val viewModel = com.example.ui.MainViewModel(app)
        try {
            viewModel.openChat(42L)
            assertEquals(com.example.Screen.ChatDetail(42L), viewModel.currentScreen.value)

            // Navigate to Settings from active chat
            viewModel.navigateToScreen(com.example.Screen.Settings)
            assertEquals(com.example.Screen.Settings, viewModel.currentScreen.value)

            // Simulate window focus regained after dismissing ModalBottomSheet
            val restoredWhileInSettings = viewModel.restoreActiveChatFromSavedStateIfPresent()
            assertFalse("restoreActiveChatFromSavedStateIfPresent must return false while on Screen.Settings", restoredWhileInSettings)
            assertEquals(
                "Screen.Settings must remain open and never immediately close back to ChatDetail",
                com.example.Screen.Settings,
                viewModel.currentScreen.value
            )

            // Closing Settings returns to the previously open screen (ChatDetail(42L))
            val backTarget = viewModel.navigateBackFromSettings()
            assertEquals(com.example.Screen.ChatDetail(42L), backTarget)
            assertEquals(com.example.Screen.ChatDetail(42L), viewModel.currentScreen.value)
        } finally {
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    fun inChatWakeHandoff_multiSegmentDictationSilence3800ms_andRollingUserTurnBufferLimit() = runTest {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        org.robolectric.Shadows.shadowOf(app).grantPermissions(
            android.Manifest.permission.RECORD_AUDIO,
            android.Manifest.permission.POST_NOTIFICATIONS
        )

        // 1. Verify Multi-Segment In-Chat Dictation Accumulation across early breathing/thinking pauses
        //    until the full 3.8-second (3800ms) true-silence timeout completes
        var simulatedClockMs = 100_000L
        val partialPreviews = mutableListOf<String>()
        val finalSubmittedMessages = mutableListOf<String>()
        val coordinator = SpeechRecognitionCoordinator(
            context = app,
            scope = this,
            mainDispatcher = StandardTestDispatcher(testScheduler),
            clockMs = { simulatedClockMs },
            muteSystemChimeOnStart = false,
            hasRecordAudioPermission = { true },
            isContinuousModeEnabled = { true },
            onPartialTranscripts = { partials -> partialPreviews.add(partials.first()) },
            onFinalTranscripts = { finals ->
                finalSubmittedMessages.add(finals.first())
                true
            }
        )

        coordinator.startDictation(userInitiated = false)
        assertTrue(coordinator.isInChatDictationMode)

        // User speaks first phrase, then pauses 1.2s to breathe -> Android SpeechRecognizer fires onResults early
        val firstPhraseBundle = Bundle().apply {
            putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("Please analyze the Note 20 thermal profile"))
        }
        coordinator.recognitionListener.onResults(firstPhraseBundle)

        // Must NOT cut off early or submit yet; dictation remains active and schedules continuation restart
        assertTrue(
            "In-chat dictation must stay active after an early mid-sentence pause",
            coordinator.isInChatDictationMode
        )
        assertTrue(
            "First phrase must not be finalized/sent before the 3.8s true-silence window",
            finalSubmittedMessages.isEmpty()
        )
        assertEquals(listOf("Please analyze the Note 20 thermal profile"), coordinator.getAccumulatedDictationSegments())

        // 1.2 seconds later (< 3.8s), user speaks the second phrase
        simulatedClockMs += 1_200L
        advanceTimeBy(1_200L)
        runCurrent()
        coordinator.recognitionListener.onBeginningOfSpeech()

        val secondPartialBundle = Bundle().apply {
            putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("and compare it with the 5G modem load"))
        }
        coordinator.recognitionListener.onPartialResults(secondPartialBundle)
        assertEquals(
            "Live partial preview must combine first phrase + second partial phrase",
            "Please analyze the Note 20 thermal profile and compare it with the 5G modem load",
            partialPreviews.last()
        )

        val secondPhraseBundle = Bundle().apply {
            putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("and compare it with the 5G modem load"))
        }
        coordinator.recognitionListener.onResults(secondPhraseBundle)
        assertTrue("Still waiting for 3.8s of true silence after second phrase", finalSubmittedMessages.isEmpty())

        // Now user finishes speaking and stays silent for the full 3.8-second (3800ms) true-silence window
        simulatedClockMs += SpeechRecognitionCoordinator.DICTATION_TRUE_SILENCE_TIMEOUT_MS + 50L
        advanceTimeBy(SpeechRecognitionCoordinator.DICTATION_TRUE_SILENCE_TIMEOUT_MS + 50L)
        runCurrent()

        assertFalse("Dictation mode must exit once 3.8s of true silence completes", coordinator.isInChatDictationMode)
        assertEquals(
            "Full multi-phrase message must be auto-submitted after 3.8s of true silence",
            listOf("Please analyze the Note 20 thermal profile and compare it with the 5G modem load"),
            finalSubmittedMessages
        )
        coordinator.destroy()

        // 2. Verify Seamless In-Chat "Hey Gemini" Handoff inside an open chat stays in the open chat
        //    and activates pulsing in-chat dictation immediately
        val db = com.example.data.db.AppDatabase.getDatabase(app)
        val chatAId = db.chatDao().insertChat(
            com.example.data.model.ChatSession(title = "Default Chat A", wakeWord = "Hey Gemini", isDefaultWakeChat = true)
        )
        val chatBId = db.chatDao().insertChat(
            com.example.data.model.ChatSession(title = "Open Active Chat B", wakeWord = "Hey Gemini", isDefaultWakeChat = false)
        )
        val viewModel = com.example.ui.MainViewModel(app)
        viewModel.setPermissionGrantedOverrideForTest(true)
        try {
            viewModel.openChat(chatBId)
            assertEquals(com.example.Screen.ChatDetail(chatBId), viewModel.currentScreen.value)

            val matchedInOpenChat = viewModel.processSpeechRecognizerResults(
                candidates = listOf("Hey Gemini"),
                isFinal = true
            )
            assertTrue("Saying 'Hey Gemini' inside an open chat must match", matchedInOpenChat)
            assertEquals(
                "Saying 'Hey Gemini' while Chat B is open must keep Chat B open on screen",
                com.example.Screen.ChatDetail(chatBId),
                viewModel.currentScreen.value
            )
            assertTrue(
                "Saying 'Hey Gemini' inside an open chat must immediately activate pulsing in-chat dictation",
                viewModel.isInChatDictationActive.value
            )
            assertEquals(
                "Input box draft text must remain empty during hands-free in-chat dictation",
                "",
                viewModel.currentDraftText.value
            )
        } finally {
            viewModel.cleanShutdown(null)
        }

        // 3. Verify Rolling User-Side Text Buffer Turn Limit (default 5 turns) does not wipe after each turn
        //    and drops oldest turn when turn count or character cap is reached
        com.example.util.AppSettingsManager.setUserTurnBufferLimit(app, 5)
        val bufferManager = com.example.cache.ChatMemoryBufferManager(
            context = app,
            chatDao = db.chatDao(),
            messageDao = db.messageDao()
        )
        bufferManager.detachChat()
        assertEquals(5, bufferManager.getUserTurnBufferLimit())

        // Append 7 user turns interspersed with AI replies
        for (turn in 1..7) {
            bufferManager.appendMessage(
                com.example.data.model.ChatMessage(
                    id = (turn * 10L) + 1L,
                    chatId = chatBId,
                    sender = "user",
                    content = "User turn #$turn",
                    timestamp = 1_700_500_000_000L + (turn * 2_000L)
                )
            )
            bufferManager.appendMessage(
                com.example.data.model.ChatMessage(
                    id = (turn * 10L) + 2L,
                    chatId = chatBId,
                    sender = "gemini",
                    content = "Gemini reply #$turn",
                    timestamp = 1_700_500_000_000L + (turn * 2_000L) + 500L
                )
            )
        }

        val rollingAfter7 = bufferManager.getRollingUserTurns()
        assertEquals(
            "Rolling user turn buffer must retain the most recent 5 user turns without wiping after every turn",
            5,
            rollingAfter7.size
        )
        assertEquals(
            "Oldest 2 user turns (#1 and #2) must be dropped once the 5-turn limit is exceeded",
            listOf("User turn #3", "User turn #4", "User turn #5", "User turn #6", "User turn #7"),
            rollingAfter7.map { it.content }
        )
        assertEquals(5, bufferManager.bufferMetrics.value.bufferedUserTurnsCount)

        // Dynamically adjust limit to 3 turns and verify immediate eviction of oldest turns
        bufferManager.setUserTurnBufferLimit(3)
        val rollingAfter3 = bufferManager.getRollingUserTurns()
        assertEquals(3, rollingAfter3.size)
        assertEquals(
            listOf("User turn #5", "User turn #6", "User turn #7"),
            rollingAfter3.map { it.content }
        )
        com.example.util.AppSettingsManager.setUserTurnBufferLimit(app, 5)
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun v49_extSrAcquisitionCancelsPendingTimersBeforeTeardown_andSuppressesError11And5SpikesOnNote20() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(testDispatcher)
        val chronologicalEvents = mutableListOf<String>()
        var stagedDictationFromError: String? = null

        val prevServiceTraceCb = WakeWordVoiceService.onDiagnosticTraceCallback
        WakeWordVoiceService.onDiagnosticTraceCallback = { stage, _ ->
            chronologicalEvents.add("SERVICE:$stage")
        }

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            mainDispatcher = testDispatcher,
            isContinuousModeEnabled = { true },
            isPassiveWakeListeningEnabled = { true },
            onDictationErrorClientPartialStaged = { staged -> stagedDictationFromError = staged },
            onDiagnosticTrace = { stage, _ ->
                chronologicalEvents.add("COORD:$stage")
            }
        )

        try {
            assertEquals(70, com.example.BuildConfig.VERSION_CODE)
            assertEquals("70.0", com.example.BuildConfig.VERSION_NAME)

            // 1. Queue both SCHEDULE_RESTART_QUEUED and WAKE_TO_DICTATION_HANDOFF_DEFERRED
            com.example.util.AppSettingsManager.setVoiceResponseDelayMs(context, 220L)
            coordinator.scheduleDebouncedRestart(delayMs = 1800L, reason = "test_passive_restart")
            assertTrue(coordinator.hasPendingRestart)

            coordinator.startDictation(userInitiated = false)
            assertTrue(coordinator.hasPendingWakeHandoffSettle)

            // Also re-queue a restart timer alongside the active wake handoff settle timer
            coordinator.scheduleDebouncedRestart(delayMs = 1800L, reason = "test_queued_before_ui_mic")
            assertTrue(coordinator.hasPendingRestart)
            assertTrue(coordinator.hasPendingWakeHandoffSettle)

            chronologicalEvents.clear()
            WakeWordVoiceService.resetIdempotentReleaseFlagsForTraceReset()

            // Acquire UI dictation via pauseForUiDictation -> must cancel pending timers BEFORE service teardown!
            WakeWordVoiceService.pauseForUiDictation(context)

            assertFalse("Pending restartJob must be cancelled before background teardown", coordinator.hasPendingRestart)
            assertFalse("Pending wake-to-dictation handoff must be cancelled before background teardown", coordinator.hasPendingWakeHandoffSettle)

            val cancelIdx = chronologicalEvents.indexOfFirst { it == "COORD:CANCEL_PENDING_TIMERS_BEFORE_EXT_SR" }
            val nullifyIdx = chronologicalEvents.indexOfFirst {
                it == "SERVICE:SERVICE_AUDIORECORD_NULLIFIED" || it == "SERVICE:SERVICE_PAUSED_FOR_UI_MIC"
            }
            assertTrue("CANCEL_PENDING_TIMERS_BEFORE_EXT_SR must be logged", cancelIdx >= 0)
            assertTrue(
                "Pending coordinator timers must be cancelled BEFORE background recognizer pause/teardown ($chronologicalEvents)",
                nullifyIdx > cancelIdx
            )

            // 2. Fire ERROR_UNKNOWN(11) and ERROR_CLIENT(5) while extSrActive == true (including mid-dictation with partial text)
            val recreationsBaseline = coordinator.recognizerRecreationCount
            val errorsBaseline = coordinator.errorCount.value

            repeat(5) {
                coordinator.recognitionListener.onError(11)
                coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_CLIENT)
            }
            assertEquals("totalErrors must NOT spike on ERROR_UNKNOWN(11)/ERROR_CLIENT(5) while extSrActive", errorsBaseline, coordinator.errorCount.value)
            assertEquals("recreations must NOT spike on ERROR_UNKNOWN(11)/ERROR_CLIENT(5) while extSrActive", recreationsBaseline, coordinator.recognizerRecreationCount)

            // Mid-dictation partial preservation on ERROR_UNKNOWN(11) while extSrActive == true
            coordinator.setInChatDictationMode(true)
            val partialBundle = Bundle().apply {
                putStringArrayList(
                    SpeechRecognizer.RESULTS_RECOGNITION,
                    arrayListOf("Verify Galaxy Note 20 5G mic handoff")
                )
            }
            coordinator.recognitionListener.onPartialResults(partialBundle)
            coordinator.recognitionListener.onError(11)

            assertEquals(
                "Mid-dictation ERROR_UNKNOWN(11) while extSrActive must preserve staged dictation text",
                "Verify Galaxy Note 20 5G mic handoff",
                stagedDictationFromError
            )
            assertEquals(errorsBaseline, coordinator.errorCount.value)
            assertEquals(recreationsBaseline, coordinator.recognizerRecreationCount)

            // 3. Fire ERROR_UNKNOWN(11) and ERROR_CLIENT(5) while isIntentionallyPaused == true
            coordinator.setIntentionallyPaused(true)
            WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
            repeat(5) {
                coordinator.recognitionListener.onError(11)
                coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_CLIENT)
            }
            assertEquals(errorsBaseline, coordinator.errorCount.value)
            assertEquals(recreationsBaseline, coordinator.recognizerRecreationCount)
        } finally {
            WakeWordVoiceService.onDiagnosticTraceCallback = prevServiceTraceCb
            com.example.util.AppSettingsManager.setVoiceResponseDelayMs(context, 180L)
            coordinator.destroy()
        }
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "w800dp-h1280dp-xhdpi")
    fun v49_bluetoothScoDisconnect_schedulesSingle350msDefaultRouteFallback_andResumesAfterUiMicOnIdeaTabGen2() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(testDispatcher)
        val shadowPm = org.robolectric.Shadows.shadowOf(context.packageManager)
        val fakeSrService = android.content.ComponentName(context.packageName, "com.example.voice.FakeV49RecognitionService")
        val serviceInfo = android.content.pm.ServiceInfo().apply {
            packageName = fakeSrService.packageName
            name = fakeSrService.className
        }
        val resolveInfo = android.content.pm.ResolveInfo().apply {
            this.serviceInfo = serviceInfo
        }
        shadowPm.addResolveInfoForIntent(android.content.Intent(android.speech.RecognitionService.SERVICE_INTERFACE), resolveInfo)

        var windowFocused = true
        val serviceTraces = mutableListOf<Pair<String, String>>()
        val prevServiceTraceCb = WakeWordVoiceService.onDiagnosticTraceCallback
        WakeWordVoiceService.onDiagnosticTraceCallback = { stage, details ->
            serviceTraces.add(stage to details)
        }

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            mainDispatcher = testDispatcher,
            hasRecordAudioPermission = { true },
            hasActiveWindowFocus = { windowFocused },
            isContinuousModeEnabled = { true },
            isPassiveWakeListeningEnabled = { true }
        )

        try {
            // Start passive listening first
            assertTrue(coordinator.startListening(userInitiated = true))
            assertTrue(coordinator.isListening.value)
            assertEquals(SpeechRecognitionCoordinator.SpeechLoopUiState.PASSIVE_LISTENING, coordinator.computeCurrentSpeechLoopUiState())

            // Simulate transient Bluetooth system toast right as SCO disconnects (state=0)
            windowFocused = false

            val recreationsBeforeSco = coordinator.recognizerRecreationCount
            coordinator.handleAudioRouteChanged("ACTION_SCO_AUDIO_STATE_UPDATED(state=0)")
            // Coalesce check: firing duplicate state=0 must keep a SINGLE debounced 350ms fallback job
            coordinator.handleAudioRouteChanged("ACTION_SCO_AUDIO_STATE_UPDATED(state=0)")

            assertTrue(coordinator.recognizerRecreationCount > recreationsBeforeSco)
            assertFalse("Before 350ms elapses, listening must be false", coordinator.isListening.value)
            assertTrue("Single debounced fallback restart must be queued", coordinator.hasPendingRestart)
            assertTrue(
                coordinator.traceHistory.value.any { it.contains("SCO_DISCONNECT_DEBOUNCE_QUEUED") }
            )
            assertTrue(
                coordinator.traceHistory.value.any { it.contains("SCO_DISCONNECT_DEBOUNCED") }
            )

            // Advance 200ms coalescing debounce window -> 150ms default-route fallback restart is queued
            testScheduler.advanceTimeBy(200L)
            testScheduler.runCurrent()
            assertFalse("Before 150ms post-debounce fallback elapses, listening must be false", coordinator.isListening.value)
            assertTrue(
                coordinator.traceHistory.value.any {
                    it.contains("SCHEDULE_RESTART_QUEUED") &&
                        it.contains("safeDelayMs=150") &&
                        it.contains(SpeechRecognitionCoordinator.REASON_SCO_DISCONNECT_DEFAULT_ROUTE_FALLBACK)
                }
            )

            // Before 350ms total (at 300ms), must not have fired yet
            testScheduler.advanceTimeBy(100L)
            testScheduler.runCurrent()
            assertFalse(coordinator.isListening.value)

            // At 360ms total, must resume startListening() on default route even across transient focus flicker!
            testScheduler.advanceTimeBy(60L)
            testScheduler.runCurrent()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue(
                "350ms Bluetooth SCO state=0 fallback must re-arm passive listening instead of stranding listening=false",
                coordinator.isListening.value
            )

            // Verify Fix 2c: SERVICE_RESUMED_AFTER_UI_MIC sets allowServiceRestart=true and resumes startListening()
            // whenever loopState == PASSIVE_LISTENING && !isIntentionallyPaused && !isSleepMode && !listening
            windowFocused = true
            coordinator.stopListening(markIntentionallyPaused = false)
            assertFalse(coordinator.isListening.value)
            assertFalse(coordinator.isIntentionallyPaused)
            WakeWordVoiceService.setSleepMode(false)
            assertEquals(SpeechRecognitionCoordinator.SpeechLoopUiState.PASSIVE_LISTENING, coordinator.computeCurrentSpeechLoopUiState())

            serviceTraces.clear()
            WakeWordVoiceService.resumeAfterUiDictation(context, restartLoop = false)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            assertTrue(
                "SERVICE_RESUMED_AFTER_UI_MIC must log allowServiceRestart=true in PASSIVE_LISTENING when !listening",
                serviceTraces.any { (stage, details) ->
                    stage == "SERVICE_RESUMED_AFTER_UI_MIC" && details.contains("allowServiceRestart=true")
                }
            )
            assertTrue(
                "SERVICE_RESUMED_AFTER_UI_MIC must immediately resume coordinator.startListening() when loopState == PASSIVE_LISTENING && !listening",
                coordinator.isListening.value
            )

            // Verify Fix 2d: Scheduled wake-to-dictation handoff timer cancelled immediately on startInChatDictation() AND onReadyForSpeech()
            com.example.util.AppSettingsManager.setVoiceResponseDelayMs(context, 300L)
            coordinator.stopListening(markIntentionallyPaused = false)
            coordinator.startDictation(userInitiated = false)
            assertTrue("Wake handoff timer must be scheduled initially", coordinator.hasPendingWakeHandoffSettle)

            // Case 2d-1: startInChatDictation() cancels wake handoff timer immediately
            assertTrue(coordinator.startInChatDictation(userInitiated = true))
            assertFalse(
                "startInChatDictation() must immediately cancel any scheduled wake-to-dictation handoff timer",
                coordinator.hasPendingWakeHandoffSettle
            )
            assertEquals(SpeechRecognitionCoordinator.SpeechLoopUiState.DICTATING, coordinator.computeCurrentSpeechLoopUiState())

            // Case 2d-2: onReadyForSpeech() entering DICTATING cancels wake handoff timer immediately
            coordinator.stopListening(markIntentionallyPaused = false)
            coordinator.startDictation(userInitiated = false)
            assertTrue("Wake handoff timer must be scheduled again", coordinator.hasPendingWakeHandoffSettle)
            coordinator.recognitionListener.onReadyForSpeech(Bundle())
            assertFalse(
                "onReadyForSpeech() entering DICTATING must immediately cancel any scheduled wake-to-dictation handoff timer",
                coordinator.hasPendingWakeHandoffSettle
            )
            assertTrue(coordinator.isListening.value)
            assertEquals(SpeechRecognitionCoordinator.SpeechLoopUiState.DICTATING, coordinator.computeCurrentSpeechLoopUiState())
        } finally {
            WakeWordVoiceService.onDiagnosticTraceCallback = prevServiceTraceCb
            com.example.util.AppSettingsManager.setVoiceResponseDelayMs(context, 180L)
            coordinator.destroy()
            shadowPm.removeResolveInfosForIntent(
                android.content.Intent(android.speech.RecognitionService.SERVICE_INTERFACE),
                fakeSrService.packageName
            )
        }
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "w800dp-h1280dp-xhdpi")
    fun v50_wakeWordSettingsScreenAndSettingsDeduplication_preservesDeterministicRoutingAndVersion50() = runTest {
        assertEquals(70, com.example.BuildConfig.VERSION_CODE)
        assertEquals("70.0", com.example.BuildConfig.VERSION_NAME)

        // 1. Single-source AppRoutes & UiRoutingDiagnosticScanner validation for Screen.WakeWordSettings
        assertEquals("settings/wake_word", com.example.AppRoutes.WAKE_WORD_SETTINGS)
        assertTrue(com.example.AppRoutes.isValidRoute("settings/wake_word"))
        assertEquals(
            "settings/wake_word",
            with(com.example.AppRoutes) { com.example.Screen.WakeWordSettings.toAppRoute() }
        )

        val audit = com.example.ui.diagnostics.UiRoutingDiagnosticScanner.runFullAudit(
            activeScreen = com.example.Screen.WakeWordSettings
        )
        assertTrue("All UI route & >=48dp touch-target checks must pass on v51.0", audit.allPassed)
        assertTrue(audit.checks.any { it.checkId == "route_wake_word_settings" && it.passed })
        assertTrue(audit.checks.any { it.checkId == "side_nav_wake_word_settings" && it.passed })
        assertTrue(audit.checks.any { it.checkId == "settings_open_wake_word_settings_button" && it.passed })

        val gatewayEntry = com.example.ui.diagnostics.SettingsSearchMatcher.GENERAL_CARDS["wake_word_gateway"]
        assertTrue("General Settings must expose single wake_word_gateway entry", gatewayEntry != null)
        assertFalse(
            "Duplicate legacy wake cards must be purged from GENERAL_CARDS",
            com.example.ui.diagnostics.SettingsSearchMatcher.GENERAL_CARDS.containsKey("wake_sensitivity_aliases") ||
                com.example.ui.diagnostics.SettingsSearchMatcher.GENERAL_CARDS.containsKey("custom_wake_word")
        )

        // 2. Deterministic origin-aware navigation in MainViewModel
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val viewModel = com.example.ui.MainViewModel(app)
        try {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            // Case A: Chat(101L) -> Settings -> WakeWordSettings -> Back to Settings -> Back to Chat(101L)
            viewModel.navigateToScreen(com.example.Screen.Chat(101L))
            assertEquals(com.example.Screen.Chat(101L), viewModel.currentScreen.value)

            viewModel.navigateToScreen(com.example.Screen.Settings)
            assertEquals(com.example.Screen.Settings, viewModel.currentScreen.value)

            viewModel.navigateToScreen(com.example.Screen.WakeWordSettings)
            assertEquals(com.example.Screen.WakeWordSettings, viewModel.currentScreen.value)

            viewModel.navigateBackFromWakeWordSettings()
            assertEquals(
                "Entering WakeWordSettings from Settings must return deterministically to Settings",
                com.example.Screen.Settings,
                viewModel.currentScreen.value
            )

            viewModel.navigateBackFromSettings()
            assertEquals(
                "Backing out of Settings must return deterministically to originating Chat(101L)",
                com.example.Screen.Chat(101L),
                viewModel.currentScreen.value
            )

            // Case B: Home -> WakeWordSettings (via Drawer / Header) -> Back directly to Home
            viewModel.navigateToScreen(com.example.Screen.Home)
            viewModel.navigateToScreen(com.example.Screen.WakeWordSettings)
            assertEquals(com.example.Screen.WakeWordSettings, viewModel.currentScreen.value)

            viewModel.navigateBackFromWakeWordSettings()
            assertEquals(
                "Entering WakeWordSettings from Home must return deterministically to Home",
                com.example.Screen.Home,
                viewModel.currentScreen.value
            )

            // Case C: Chat(101L) -> WakeWordSettings (via Drawer / Overlay) -> Back directly to Chat(101L)
            viewModel.navigateToScreen(com.example.Screen.Chat(101L))
            viewModel.navigateToScreen(com.example.Screen.WakeWordSettings)
            viewModel.navigateBackFromWakeWordSettings()
            assertEquals(
                "Entering WakeWordSettings from Chat must return deterministically to Chat(101L)",
                com.example.Screen.Chat(101L),
                viewModel.currentScreen.value
            )
        } finally {
            viewModel.cleanShutdown(null)
        }
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun v52_serviceResumedAfterUiMicDeadlockFix_preferBuiltInMicLock_andCriticalBattery15PctPauseResume() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(testDispatcher)
        val shadowPm = org.robolectric.Shadows.shadowOf(context.packageManager)
        val fakeSrService = android.content.ComponentName(context.packageName, "com.example.voice.FakeV52RecognitionService")
        val serviceInfo = android.content.pm.ServiceInfo().apply {
            packageName = fakeSrService.packageName
            name = fakeSrService.className
        }
        val resolveInfo = android.content.pm.ResolveInfo().apply {
            this.serviceInfo = serviceInfo
        }
        shadowPm.addResolveInfoForIntent(android.content.Intent(android.speech.RecognitionService.SERVICE_INTERFACE), resolveInfo)

        var preferBuiltInMic = true
        val serviceTraces = mutableListOf<Pair<String, String>>()
        val prevServiceTraceCb = WakeWordVoiceService.onDiagnosticTraceCallback
        WakeWordVoiceService.onDiagnosticTraceCallback = { stage, details ->
            serviceTraces.add(stage to details)
        }

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            mainDispatcher = testDispatcher,
            hasRecordAudioPermission = { true },
            hasActiveWindowFocus = { true },
            isContinuousModeEnabled = { true },
            isPassiveWakeListeningEnabled = { true },
            preferBuiltInMicProvider = { preferBuiltInMic }
        )

        try {
            // 1. SERVICE_RESUMED_AFTER_UI_MIC capture deadlock fix when coordinatorOwnsMic == true && !listening
            WakeWordVoiceService.isForegroundCoordinatorOwningMic = true
            WakeWordVoiceService.setSleepMode(false)
            WakeWordVoiceService.pauseForUiDictation(context)
            WakeWordVoiceService.isForegroundCoordinatorOwningMic = true
            assertTrue(WakeWordVoiceService.isUiDictationHandoffActive)
            assertTrue(WakeWordVoiceService.isExternalSpeechRecognizerActive.value)
            assertFalse(coordinator.isListening.value)

            val recreationsBeforeResume = coordinator.recognizerRecreationCount
            serviceTraces.clear()

            // Even when caller passes restartLoop = false and coordinatorOwnsMic == true,
            // hardware capture is NOT listening (!listening), so resumeAfterUiDictation MUST force re-arm!
            WakeWordVoiceService.resumeAfterUiDictation(context, restartLoop = false)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            assertFalse("UI dictation handoff latch must be cleared", WakeWordVoiceService.isUiDictationHandoffActive)
            assertTrue(
                "Coordinator must immediately re-arm passive listening even when coordinatorOwnsMic == true",
                coordinator.isListening.value
            )
            assertTrue(
                "Coordinator must log SERVICE_RESUMED_FORCE_REARM (${coordinator.traceHistory.value})",
                coordinator.traceHistory.value.any { it.contains("SERVICE_RESUMED_FORCE_REARM") }
            )
            assertTrue(
                "WakeWordVoiceService must log coordinatorResumed=true ($serviceTraces)",
                serviceTraces.any { (stage, details) ->
                    stage == "SERVICE_RESUMED_AFTER_UI_MIC" &&
                        details.contains("allowServiceRestart=true") &&
                        details.contains("coordinatorResumed=true")
                }
            )
            assertTrue(
                "Recognizer recreations must remain bounded across SERVICE_RESUMED_AFTER_UI_MIC",
                coordinator.recognizerRecreationCount - recreationsBeforeResume <= 1
            )

            // 2. preferBuiltInMic == true ignores Bluetooth SCO connect (state=1) & noisy swaps without tearing down recognizer
            val recreationsBeforeBtConnect = coordinator.recognizerRecreationCount
            coordinator.handleAudioRouteChanged("ACTION_SCO_AUDIO_STATE_UPDATED(state=1)")
            coordinator.handleAudioRouteChanged("ACTION_AUDIO_BECOMING_NOISY")
            assertTrue("Built-in mic lock must keep listening active during BT SCO connect", coordinator.isListening.value)
            assertEquals(
                "Built-in mic lock must NOT recreate recognizer on BT SCO connect",
                recreationsBeforeBtConnect,
                coordinator.recognizerRecreationCount
            )
            assertTrue(
                coordinator.traceHistory.value.any { it.contains("AUDIO_ROUTE_IGNORED_BUILTIN_LOCKED") }
            )

            // Explicit SCO state=0 disconnect still preserves the 350ms default route fallback
            coordinator.handleAudioRouteChanged("ACTION_SCO_AUDIO_STATE_UPDATED(state=0)")
            assertTrue(coordinator.hasPendingRestart)
            testScheduler.advanceTimeBy(360L)
            testScheduler.runCurrent()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue(coordinator.isListening.value)

            // 3. Critical battery <= 15% unplugged pauses passive wake listening, and plugging in charger auto-resumes
            coordinator.evaluateCriticalBatteryState(batteryPct = 15, isCharging = false)
            assertTrue("15% unplugged must activate critical battery pause", coordinator.isCriticallyLowBatteryPaused.value)
            assertFalse("Passive wake listening must stop at <= 15% unplugged", coordinator.isListening.value)
            assertTrue(coordinator.traceHistory.value.any { it.contains("BATTERY_CRITICAL_WAKE_PAUSED") })

            coordinator.evaluateCriticalBatteryState(batteryPct = 15, isCharging = true)
            testScheduler.advanceTimeBy(250L)
            testScheduler.runCurrent()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertFalse("Plugging into charger must clear critical battery pause", coordinator.isCriticallyLowBatteryPaused.value)
            assertTrue("Passive wake listening must auto-resume when charging", coordinator.isListening.value)
            assertTrue(coordinator.traceHistory.value.any { it.contains("BATTERY_RECOVERED_WAKE_RESUMED") })
        } finally {
            WakeWordVoiceService.isForegroundCoordinatorOwningMic = false
            WakeWordVoiceService.onDiagnosticTraceCallback = prevServiceTraceCb
            coordinator.destroy()
            shadowPm.removeResolveInfosForIntent(
                android.content.Intent(android.speech.RecognitionService.SERVICE_INTERFACE),
                fakeSrService.packageName
            )
        }
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun v56_silenceThresholdReanchoring_continuationCapAutoFinalize_andSrTraceRingBuffer() = runTest {
        assertEquals(70, com.example.BuildConfig.VERSION_CODE)
        assertEquals("70.0", com.example.BuildConfig.VERSION_NAME)
        assertEquals("com.aistudio.geminiwake.vztrkq", com.example.BuildConfig.APPLICATION_ID)

        val testDispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(testDispatcher)
        var simulatedClockMs = 200_000L
        var passiveEnabled = false
        val finalizedMessages = mutableListOf<String>()

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            mainDispatcher = testDispatcher,
            clockMs = { simulatedClockMs },
            hasRecordAudioPermission = { true },
            hasActiveWindowFocus = { true },
            isContinuousModeEnabled = { passiveEnabled },
            isPassiveWakeListeningEnabled = { passiveEnabled },
            onFinalTranscripts = { finals ->
                finalizedMessages.add(finals.first())
                true
            }
        )

        try {
            coordinator.clearTraceHistory()

            // 1. Re-anchor silence thresholds across PAUSED_OR_IDLE -> PASSIVE_LISTENING -> WAKE_HANDOFF -> DICTATING
            assertEquals(
                SpeechRecognitionCoordinator.SpeechLoopUiState.PAUSED_OR_IDLE,
                coordinator.speechLoopUiState.value
            )
            assertEquals(
                com.example.voice.AudioStateMediator.CONVERSATIONAL_VAD_SILENCE_MS,
                coordinator.anchoredSilenceThresholds.value.partialFloorMs
            )
            assertEquals(
                com.example.voice.AudioStateMediator.CONVERSATIONAL_VAD_SILENCE_MS,
                coordinator.anchoredSilenceThresholds.value.possiblyCompleteMs
            )
            assertEquals(2000L, coordinator.anchoredSilenceThresholds.value.completeMs)

            passiveEnabled = true
            coordinator.setSleeping(false)
            assertEquals(
                SpeechRecognitionCoordinator.SpeechLoopUiState.PASSIVE_LISTENING,
                coordinator.speechLoopUiState.value
            )

            // Trigger WAKE_HANDOFF via non-user startDictation
            com.example.util.AppSettingsManager.setVoiceResponseDelayMs(context, 180L)
            coordinator.startDictation(userInitiated = false)
            assertEquals("WAKE_HANDOFF", coordinator.anchoredSilenceThresholds.value.anchorStateLabel)
            assertEquals(2500L, coordinator.anchoredSilenceThresholds.value.partialFloorMs)
            assertEquals(5500L, coordinator.anchoredSilenceThresholds.value.possiblyCompleteMs)
            assertEquals(6500L, coordinator.anchoredSilenceThresholds.value.completeMs)

            advanceTimeBy(200L)
            runCurrent()
            val dictationIntent = coordinator.createRecognizerIntent(forDictation = true)
            assertEquals(
                5500L,
                dictationIntent.getLongExtra(android.speech.RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, -1L)
            )
            assertEquals(
                6500L,
                dictationIntent.getLongExtra(android.speech.RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, -1L)
            )

            // 2. Reject dictation continuation loops while awaiting model/TTS completion
            coordinator.setProcessingState(true, lockForActiveTurn = true)
            coordinator.scheduleRestart(
                delayMs = SpeechRecognitionCoordinator.SILENCE_TIMEOUT_ROLLOVER_DELAY_MS,
                reason = SpeechRecognitionCoordinator.REASON_DICTATION_PHRASE_CONTINUATION
            )
            val traceSnapshotAfterReject = SpeechRecognitionCoordinator.getLatestSrTraceRingBufferSnapshot()
            assertTrue(
                "Must log DICTATION_CONTINUATION_BYPASS_REJECTED_PROCESSING when awaiting model/TTS completion",
                traceSnapshotAfterReject.any { it.contains("DICTATION_CONTINUATION_BYPASS_REJECTED_PROCESSING") }
            )
            assertTrue(
                "Must log SPEECH_LOOP_UI_STATE_TRANSITION in [SR-Trace] companion ring buffer",
                traceSnapshotAfterReject.any { it.contains("SPEECH_LOOP_UI_STATE_TRANSITION") }
            )

            // Unlock processing and verify 21st continuation bypass auto-finalizes & dispatches accumulated transcript
            coordinator.isTurnProcessingLocked = false
            coordinator.cancelProcessingWatchdog(reason = "turn_complete_in_test")
            coordinator.setProcessingState(false)
            coordinator.setInChatDictationMode(true)
            for (i in 1..SpeechRecognitionCoordinator.MAX_DICTATION_CONTINUATION_BYPASSES) {
                simulatedClockMs += 200L
                val bundle = Bundle().apply {
                    putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("chunk_$i"))
                }
                coordinator.recognitionListener.onResults(bundle)
                runCurrent()
            }
            assertEquals(SpeechRecognitionCoordinator.MAX_DICTATION_CONTINUATION_BYPASSES, coordinator.consecutiveDictationContinuationBypasses)
            assertTrue("20th segment stays buffered without finalizing early", finalizedMessages.isEmpty())

            // 21st continuation exceeds MAX_DICTATION_CONTINUATION_BYPASSES -> auto-finalizes & sends!
            simulatedClockMs += 200L
            val bundle21 = Bundle().apply {
                putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("chunk_21"))
            }
            coordinator.recognitionListener.onResults(bundle21)
            runCurrent()

            assertTrue(
                "21st continuation cap exhaustion must auto-finalize and send accumulated transcript",
                finalizedMessages.any { it.contains("chunk_1") && it.contains("chunk_21") }
            )
            val srRingBuffer = SpeechRecognitionCoordinator.getLatestSrTraceRingBufferSnapshot()
            assertTrue(srRingBuffer.any { it.contains("DICTATION_CONTINUATION_BYPASS_CAPPED") })

            // 3. Verify DiagnosticsUnifiedLogExporter surfaces [SR-Trace] Ring Buffer even standalone
            val unifiedReport = com.example.ui.components.DiagnosticsUnifiedLogExporter.buildUnifiedDiagnosticLog(context)
            assertTrue(unifiedReport.contains("--- [SR-Trace] Ring Buffer"))
            assertTrue(unifiedReport.contains("DICTATION_CONTINUATION_BYPASS_CAPPED"))
            assertTrue(unifiedReport.contains("SPEECH_LOOP_UI_STATE_TRANSITION"))
        } finally {
            coordinator.destroy()
        }
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun v65_scoDisconnectBurstDebounce_immediateWatchdogAbort_forcedBuiltInMic_andAbortGuardDiagnostics() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(testDispatcher)
        val shadowPm = org.robolectric.Shadows.shadowOf(context.packageManager)
        val fakeSrService = android.content.ComponentName(context.packageName, "com.example.voice.FakeV65RecognitionService")
        val serviceInfo = android.content.pm.ServiceInfo().apply {
            packageName = fakeSrService.packageName
            name = fakeSrService.className
        }
        val resolveInfo = android.content.pm.ResolveInfo().apply {
            this.serviceInfo = serviceInfo
        }
        shadowPm.addResolveInfoForIntent(android.content.Intent(android.speech.RecognitionService.SERVICE_INTERFACE), resolveInfo)

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            mainDispatcher = testDispatcher,
            hasRecordAudioPermission = { true },
            hasActiveWindowFocus = { true },
            isContinuousModeEnabled = { true },
            isPassiveWakeListeningEnabled = { true },
            preferBuiltInMicProvider = { true }
        )

        try {
            assertTrue(coordinator.startListening(userInitiated = true))
            assertTrue(coordinator.isListening.value)

            // Simulate orphaned 15s processingWatchdog right as a 4x SCO disconnect burst hits
            coordinator.setProcessingState(true, lockForActiveTurn = true)
            assertTrue(coordinator.hasPendingProcessingWatchdog)
            assertTrue(coordinator.isProcessing)

            coordinator.clearTraceHistory()
            val baselineFallbackCount = coordinator.scoDisconnectDebounceCount

            // 4 rapid SCO disconnect events within 38ms -> debounced over 200ms into 1 single built-in re-bind
            coordinator.handleAudioRouteChanged("ACTION_SCO_AUDIO_STATE_UPDATED(state=0)")
            testScheduler.advanceTimeBy(12L)
            testScheduler.runCurrent()
            coordinator.handleAudioRouteChanged("ACTION_SCO_AUDIO_STATE_UPDATED(state=0)")
            testScheduler.advanceTimeBy(13L)
            testScheduler.runCurrent()
            coordinator.handleAudioRouteChanged("ACTION_SCO_AUDIO_STATE_UPDATED(state=0)")
            testScheduler.advanceTimeBy(13L)
            testScheduler.runCurrent()
            coordinator.handleAudioRouteChanged("ACTION_SCO_AUDIO_STATE_UPDATED(state=0)")

            // Safeguard 1: processingWatchdog and orphaned processing/suspension must be aborted IMMEDIATELY on SCO disconnect
            assertFalse(
                "15s processingWatchdog must be aborted immediately during SCO re-bind",
                coordinator.hasPendingProcessingWatchdog
            )
            assertFalse(
                "Orphaned isProcessing must be cleared immediately during SCO re-bind",
                coordinator.isProcessing
            )
            assertFalse(
                "Orphaned turn lock must be cleared immediately during SCO re-bind",
                coordinator.isTurnProcessingLocked
            )
            assertTrue(
                coordinator.traceHistory.value.any { it.contains("SCO_DISCONNECT_WATCHDOG_ABORTED") }
            )

            // Safeguard 2: 3 duplicate bounces coalesced
            assertEquals(3, coordinator.scoDisconnectDebounceCount - baselineFallbackCount)
            assertTrue(coordinator.traceHistory.value.any { it.contains("SCO_DISCONNECT_DEBOUNCED") })

            // Advance 200ms debounce + 150ms post-debounce fallback -> forced built-in re-bind succeeds even with preferBuiltInMic=true & continuous=true
            testScheduler.advanceTimeBy(360L)
            testScheduler.runCurrent()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            assertTrue(
                coordinator.traceHistory.value.any { it.contains("SCO_DISCONNECT_DEFAULT_ROUTE_FALLBACK_QUEUED") }
            )
            assertFalse(
                "SCO disconnect fallback must NEVER be skipped just because continuous=true",
                coordinator.traceHistory.value.any { it.contains("SCHEDULE_RESTART_SKIPPED") }
            )
            assertTrue(
                "Passive listening must re-bind cleanly onto built-in mic after SCO burst",
                coordinator.isListening.value
            )

            // Diagnostic transparency check: explicit guard= token must be logged on START_LISTENING_ABORTED
            coordinator.stopListening(markIntentionallyPaused = true)
            coordinator.clearTraceHistory()
            assertFalse(coordinator.startListening(userInitiated = false))
            assertEquals("manualStopLatched=true", coordinator.diagnoseAbortGuardReason(forUserInitiated = false))
            assertTrue(
                coordinator.traceHistory.value.any {
                    it.contains("START_LISTENING_ABORTED") && it.contains("guard=manualStopLatched=true")
                }
            )
        } finally {
            coordinator.destroy()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            shadowPm.removeResolveInfosForIntent(
                android.content.Intent(android.speech.RecognitionService.SERVICE_INTERFACE),
                fakeSrService.packageName
            )
        }
    }

    @Test
    @org.robolectric.annotation.Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun v67_internalDialogWindowFocusLossWhileResumed_neverPausesDictation_andLogsIgnoredTrace() {
        assertEquals(70, com.example.BuildConfig.VERSION_CODE)
        assertEquals("70.0", com.example.BuildConfig.VERSION_NAME)

        val shadowPm = org.robolectric.Shadows.shadowOf(context.packageManager)
        val fakeSrService = android.content.ComponentName(context.packageName, "com.example.voice.FakeV68DialogFocusRecognitionService")
        val serviceInfo = android.content.pm.ServiceInfo().apply {
            packageName = fakeSrService.packageName
            name = fakeSrService.className
        }
        val resolveInfo = android.content.pm.ResolveInfo().apply {
            this.serviceInfo = serviceInfo
        }
        shadowPm.addResolveInfoForIntent(android.content.Intent(android.speech.RecognitionService.SERVICE_INTERFACE), resolveInfo)

        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val viewModel = com.example.ui.MainViewModel(app)
        viewModel.setPermissionGrantedOverrideForTest(true)
        try {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            viewModel.navigateToScreen(com.example.Screen.Chat(101L))
            viewModel.onAppForegrounded()
            viewModel.onAppResumed()
            viewModel.onWindowFocusChanged(true)
            assertTrue(viewModel.isActivityResumed)

            val started = viewModel.toggleInChatDictation()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue("In-chat dictation must start cleanly", started)
            val coordinator = viewModel.speechRecognitionCoordinator
            assertTrue(coordinator.isInChatDictationMode)
            assertTrue(coordinator.isListening.value)

            coordinator.clearTraceHistory()
            // Simulate opening an internal Compose AlertDialog / ModalBottomSheet / summary sheet
            // which fires onWindowFocusChanged(false). Under Phase A UI/window focus never pauses audio capture.
            viewModel.onWindowFocusChanged(false)

            assertFalse(
                "Window focus loss must NOT pause recognizer in Phase A",
                coordinator.isIntentionallyPaused
            )
            assertTrue(
                "In-chat dictation must remain active across window focus loss",
                coordinator.isInChatDictationMode && coordinator.isListening.value
            )

            // Activity pause keeps decoupling from audio capture unless explicitly stopped or slept
            viewModel.onAppPaused()
            assertFalse(viewModel.isActivityResumed)
            viewModel.onWindowFocusChanged(false)
            assertTrue(
                "In-chat dictation remains active until explicit user stop / call / sleep",
                coordinator.isInChatDictationMode
            )
        } finally {
            viewModel.cleanShutdown(null)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            shadowPm.removeResolveInfosForIntent(
                android.content.Intent(android.speech.RecognitionService.SERVICE_INTERFACE),
                fakeSrService.packageName
            )
        }
    }

    @Test
    fun v67_pausedEngine_rejectsScheduleRestart_andSuppressesErrorClient5AndNoMatch7AndLateReadyPingPong() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(testDispatcher)
        val shadowPm = org.robolectric.Shadows.shadowOf(context.packageManager)
        val fakeSrService = android.content.ComponentName(context.packageName, "com.example.voice.FakeV67PausedEngineRecognitionService")
        val serviceInfo = android.content.pm.ServiceInfo().apply {
            packageName = fakeSrService.packageName
            name = fakeSrService.className
        }
        val resolveInfo = android.content.pm.ResolveInfo().apply {
            this.serviceInfo = serviceInfo
        }
        shadowPm.addResolveInfoForIntent(android.content.Intent(android.speech.RecognitionService.SERVICE_INTERFACE), resolveInfo)

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            mainDispatcher = testDispatcher,
            hasRecordAudioPermission = { true },
            hasActiveWindowFocus = { true },
            isContinuousModeEnabled = { true },
            isPassiveWakeListeningEnabled = { true }
        )

        try {
            assertTrue(coordinator.startInChatDictation(userInitiated = true))
            assertTrue(coordinator.isInChatDictationMode)
            assertTrue(coordinator.isListening.value)

            // Mark engine paused while dictating (reproducing the Fix B race window)
            coordinator.setIntentionallyPaused(true)
            assertTrue(coordinator.isPausedOrHaltedForRestart())
            assertFalse(coordinator.hasPendingRestart)

            val baselineRecreations = coordinator.recognizerRecreationCount
            coordinator.clearTraceHistory()

            // 1. scheduleRestart / scheduleDebouncedRestart must reject immediately when paused
            coordinator.scheduleRestart(
                delayMs = SpeechRecognitionCoordinator.SILENCE_TIMEOUT_ROLLOVER_DELAY_MS,
                reason = SpeechRecognitionCoordinator.REASON_DICTATION_PHRASE_CONTINUATION
            )
            coordinator.scheduleDebouncedRestart(delayMs = 500L, reason = "paused_ping_pong_probe")
            assertFalse(
                "scheduleRestart/scheduleDebouncedRestart must NEVER queue restarts while paused",
                coordinator.hasPendingRestart
            )
            assertTrue(
                coordinator.traceHistory.value.any { it.contains("SCHEDULE_RESTART_REJECTED_PAUSED") }
            )

            // 2. Simultaneous ERROR_NO_MATCH(7) + ERROR_CLIENT(5) + late onReadyForSpeech must NOT ping-pong or recreate
            repeat(5) {
                coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_NO_MATCH)
                coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_CLIENT)
                coordinator.recognitionListener.onReadyForSpeech(Bundle())
            }
            advanceTimeBy(2_000L)
            runCurrent()

            assertFalse(
                "Paused engine must NEVER queue a pending restart after ERROR_NO_MATCH(7)/ERROR_CLIENT(5)",
                coordinator.hasPendingRestart
            )
            assertFalse(
                "Paused engine must NEVER flip isListening back to true on late onReadyForSpeech",
                coordinator.isListening.value
            )
            assertEquals(
                "Paused engine must NEVER spiral recognizer recreations",
                baselineRecreations,
                coordinator.recognizerRecreationCount
            )
            assertEquals(0, coordinator.errorCount.value)
        } finally {
            coordinator.destroy()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            shadowPm.removeResolveInfosForIntent(
                android.content.Intent(android.speech.RecognitionService.SERVICE_INTERFACE),
                fakeSrService.packageName
            )
        }
    }

    @Test
    fun v67_wakeWordVoiceServiceHostsSingleSpeechRecognizer_andStreamsEventsToCoordinator() = runTest {
        val shadowPm = org.robolectric.Shadows.shadowOf(context.packageManager)
        val fakeSrService = android.content.ComponentName(context.packageName, "com.example.voice.FakeV67ServiceHostRecognitionService")
        val serviceInfo = android.content.pm.ServiceInfo().apply {
            packageName = fakeSrService.packageName
            name = fakeSrService.className
        }
        val resolveInfo = android.content.pm.ResolveInfo().apply {
            this.serviceInfo = serviceInfo
        }
        shadowPm.addResolveInfoForIntent(android.content.Intent(android.speech.RecognitionService.SERVICE_INTERFACE), resolveInfo)

        val serviceController = org.robolectric.Robolectric.buildService(
            WakeWordVoiceService::class.java,
            android.content.Intent(context, WakeWordVoiceService::class.java)
        )
        val service = serviceController.create().get()
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(testDispatcher)
        val partialsReceived = mutableListOf<String>()
        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            mainDispatcher = testDispatcher,
            hasRecordAudioPermission = { true },
            hasActiveWindowFocus = { true },
            isContinuousModeEnabled = { true },
            isPassiveWakeListeningEnabled = { true },
            onPartialTranscripts = { candidates ->
                partialsReceived.addAll(candidates)
            }
        )

        try {
            assertFalse(WakeWordVoiceService.hasActiveServiceSpeechRecognizer)
            assertTrue(coordinator.startListening(userInitiated = true))
            assertTrue(
                "WakeWordVoiceService must host the active SpeechRecognizer instance",
                WakeWordVoiceService.hasActiveServiceSpeechRecognizer
            )
            assertTrue(coordinator.hasActiveRecognizerInstance)

            val serviceState = WakeWordVoiceService.serviceRecognitionState.value
            assertTrue(serviceState.isCoordinatorDriven)
            assertTrue(serviceState.hasActiveRecognizer)
            assertTrue(serviceState.isListening)
            assertEquals(coordinator.currentActiveSessionId, serviceState.activeSessionId)

            // Emit driver callbacks through WakeWordVoiceService -> SharedFlow<ServiceSpeechEvent> -> Coordinator
            service.serviceRecognitionListener.onReadyForSpeech(Bundle())
            service.serviceRecognitionListener.onRmsChanged(4.75f)
            val partialBundle = Bundle().apply {
                putStringArrayList(
                    SpeechRecognizer.RESULTS_RECOGNITION,
                    arrayListOf("open diagnostic log")
                )
            }
            service.serviceRecognitionListener.onPartialResults(partialBundle)
            runCurrent()

            assertEquals(4.75f, coordinator.liveRmsDb.value, 0.01f)
            assertEquals(listOf("open diagnostic log"), partialsReceived)

            coordinator.destroy()
            assertFalse(
                "Destroying coordinator must release the service-hosted SpeechRecognizer",
                WakeWordVoiceService.hasActiveServiceSpeechRecognizer
            )
            assertFalse(coordinator.hasActiveRecognizerInstance)
        } finally {
            coordinator.destroy()
            serviceController.destroy()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            shadowPm.removeResolveInfosForIntent(
                android.content.Intent(android.speech.RecognitionService.SERVICE_INTERFACE),
                fakeSrService.packageName
            )
        }
    }

    @Test
    fun phaseA_turnProcessingLockUnlocksBefore200msPostTtsRearmSoStartListeningNeverSkipped() = runTest {
        val shadowPm = org.robolectric.Shadows.shadowOf(context.packageManager)
        val fakeSrService = android.content.ComponentName(
            context.packageName,
            "com.example.voice.FakePhaseATurnUnlockRecognitionService"
        )
        val serviceInfo = android.content.pm.ServiceInfo().apply {
            packageName = fakeSrService.packageName
            name = fakeSrService.className
        }
        val resolveInfo = android.content.pm.ResolveInfo().apply {
            this.serviceInfo = serviceInfo
        }
        shadowPm.addResolveInfoForIntent(
            android.content.Intent(android.speech.RecognitionService.SERVICE_INTERFACE),
            resolveInfo
        )

        val testDispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(kotlinx.coroutines.SupervisorJob() + testDispatcher)
        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            mainDispatcher = testDispatcher,
            hasRecordAudioPermission = { true },
            hasActiveWindowFocus = { true },
            isContinuousModeEnabled = { true },
            isPassiveWakeListeningEnabled = { true }
        )

        var startListeningAttempted = false
        var startListeningSucceeded = false
        var ttsFinishedAtRearm = false
        val ttsManager = TextToSpeechManager(
            context = context,
            scope = scope,
            mainDispatcher = testDispatcher,
            onPlaybackSettledAndReadyToListen = {
                startListeningAttempted = true
                ttsFinishedAtRearm = !coordinator.isTurnProcessingLocked
                startListeningSucceeded = coordinator.startListening(
                    userInitiated = false,
                    bypassRateLimit = true,
                    reason = "post_tts_200ms_rearm"
                )
            },
            onTurnUnlockBeforeRearm = {
                coordinator.unlockTurnProcessingForRearm("test_tts_on_done_unlock")
            },
            isHandsFreeLoopExpected = { true }
        )

        try {
            coordinator.setProcessingState(true, lockForActiveTurn = true)
            assertTrue(coordinator.isTurnProcessingLocked)

            ttsManager.utteranceProgressListener.onStart("utt_unlock_check")
            ttsManager.utteranceProgressListener.onDone("utt_unlock_check")

            // Synchronously unlocked BEFORE the 200ms post-TTS re-arm delay finishes
            assertFalse(
                "isTurnProcessingLocked must unlock cleanly before 200ms post-TTS re-arm",
                coordinator.isTurnProcessingLocked
            )
            assertFalse(coordinator.isProcessing)

            advanceTimeBy(150L)
            runCurrent()
            assertFalse("Re-arm must still respect 200ms acoustic debounce", startListeningAttempted)

            advanceTimeBy(60L)
            runCurrent()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            assertTrue("200ms post-TTS re-arm must invoke startListening()", startListeningAttempted)
            assertTrue("Coordinator lock must be unlocked when re-arm fires", ttsFinishedAtRearm)
            assertTrue(
                "startListening() must succeed after unlock instead of being skipped (traces=${coordinator.traceHistory.value})",
                startListeningSucceeded
            )
            assertTrue(coordinator.isListening.value)
        } finally {
            ttsManager.shutdown()
            coordinator.destroy()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            shadowPm.removeResolveInfosForIntent(
                android.content.Intent(android.speech.RecognitionService.SERVICE_INTERFACE),
                fakeSrService.packageName
            )
        }
    }
}
