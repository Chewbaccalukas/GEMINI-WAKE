package com.example.voice

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Looper
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import androidx.test.core.app.ApplicationProvider
import com.example.ui.MainViewModel
import com.example.ui.clearDiagnosticTraceLogs
import com.example.ui.onAppForegrounded
import com.example.ui.onWindowFocusChanged
import com.example.ui.setHandsFreeModeEnabled
import com.example.ui.setPermissionGrantedOverrideForTest
import com.example.util.AppSettingsManager
import com.example.util.VoiceCrashlyticsMonitor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import java.time.Duration

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class WakeWordServiceAcousticStarvationFixTest {

    private lateinit var app: Application
    private lateinit var context: Context
    private lateinit var fakeServiceInfo: ServiceInfo
    private val serviceTraces = mutableListOf<Pair<String, String>>()

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app.applicationContext
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        AppSettingsManager.ensureInitialized(context)
        VoiceCrashlyticsMonitor.clearSessionMirror(resetTogglesForTesting = true)
        WakeWordVoiceService.setIntentionallyPaused(false)
        WakeWordVoiceService.setSleepMode(false)
        WakeWordVoiceService.setBatterySaverPaused(false)
        WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
        WakeWordVoiceService.isForegroundCoordinatorOwningMic = false
        WakeWordVoiceService.isForegroundCoordinatorListening = false
        WakeWordVoiceService.isAppRecordingActive = false
        WakeWordVoiceService.setHandsFreeSuspendedForStopSendOrTts(false, "test_setup")
        WakeWordVoiceService.clearDictationHandoffStateInMemory()
        WakeWordVoiceService.resetIdempotentReleaseFlagsForTraceReset()

        val shadowPm = Shadows.shadowOf(context.packageManager)
        fakeServiceInfo = ServiceInfo().apply {
            packageName = "com.example.fake.sr"
            name = "FakeRecognitionService"
        }
        val resolveInfo = ResolveInfo().apply {
            this.serviceInfo = fakeServiceInfo
        }
        shadowPm.addResolveInfoForIntent(Intent(RecognitionService.SERVICE_INTERFACE), resolveInfo)
        Shadows.shadowOf(app.packageManager).addOrUpdateService(fakeServiceInfo)

        serviceTraces.clear()
        WakeWordVoiceService.onDiagnosticTraceCallback = { stage, details ->
            serviceTraces.add(stage to details)
        }
    }

    @After
    fun tearDown() {
        WakeWordVoiceService.onDiagnosticTraceCallback = null
        WakeWordVoiceService.onResumePassiveCoordinatorListeningCallback = null
        WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
        WakeWordVoiceService.isForegroundCoordinatorOwningMic = false
        WakeWordVoiceService.isForegroundCoordinatorListening = false
        WakeWordVoiceService.isAppRecordingActive = false
        WakeWordVoiceService.setBatterySaverPaused(false)
        WakeWordVoiceService.setHandsFreeSuspendedForStopSendOrTts(false, "test_teardown")
        WakeWordVoiceService.setIntentionallyPaused(false)
        WakeWordVoiceService.clearDictationHandoffStateInMemory()
        WakeWordVoiceService.resetIdempotentReleaseFlagsForTraceReset()
        VoiceCrashlyticsMonitor.clearSessionMirror(resetTogglesForTesting = false)

        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        audioManager?.mode = AudioManager.MODE_NORMAL
        @Suppress("DEPRECATION")
        audioManager?.isBluetoothScoOn = false

        Shadows.shadowOf(context.packageManager).removeResolveInfosForIntent(
            Intent(RecognitionService.SERVICE_INTERFACE),
            fakeServiceInfo.packageName
        )
    }

    @Test
    fun scoDisconnectBroadcast_finalizesSco_debouncesDuplicatesWithin500ms_andDelaysRestart650ms() {
        val controller = Robolectric.buildService(
            WakeWordVoiceService::class.java,
            Intent(app, WakeWordVoiceService::class.java)
        )
        val service = controller.create().get()
        try {
            var fakeElapsedMs = 10_000L
            service.elapsedRealtimeClockMs = { fakeElapsedMs }

            val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            @Suppress("DEPRECATION")
            audioManager.isBluetoothScoOn = true

            // Ensure SpeechRecognizer is active before SCO disconnect
            assertTrue(service.startSpeechRecognizerListening())
            assertTrue(WakeWordVoiceService.isServiceSpeechRecognizerListening.value)

            serviceTraces.clear()

            // First SCO_AUDIO_STATE_DISCONNECTED (state=0) event
            service.handleBluetoothOrAudioRouteChanged(
                reason = "ACTION_SCO_AUDIO_STATE_UPDATED(state=0)",
                scoState = AudioManager.SCO_AUDIO_STATE_DISCONNECTED
            )

            @Suppress("DEPRECATION")
            assertFalse(
                "SCO disconnect must finalize audioManager.isBluetoothScoOn = false immediately",
                audioManager.isBluetoothScoOn
            )
            assertFalse(
                "Service SpeechRecognizer must stop listening immediately on SCO disconnect instead of capturing dead 0dB route",
                WakeWordVoiceService.isServiceSpeechRecognizerListening.value
            )
            assertEquals(
                fakeElapsedMs + WakeWordVoiceService.SCO_ROUTE_STABILIZATION_DELAY_MS,
                service.audioRouteStabilizeUntilElapsedMs
            )

            // Duplicate SCO_AUDIO_STATE_UPDATED(state=0) within 500ms debounce window
            fakeElapsedMs += 200L
            service.handleBluetoothOrAudioRouteChanged(
                reason = "ACTION_SCO_AUDIO_STATE_UPDATED(state=0)",
                scoState = AudioManager.SCO_AUDIO_STATE_DISCONNECTED
            )
            assertEquals(1, service.scoDisconnectDebounceSkipCount)
            assertTrue(serviceTraces.any { it.first == "SERVICE_SCO_ROUTE_DEBOUNCED" })

            // Advance 400ms total (< 650ms stabilization window): SpeechRecognizer must still refuse to touch mic
            fakeElapsedMs += 200L
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400L))
            assertFalse(
                "Mic must remain unstarted before 500-800ms stabilization delay completes",
                WakeWordVoiceService.isServiceSpeechRecognizerListening.value
            )
            val directDeferred = service.startSpeechRecognizerListening()
            assertFalse(directDeferred)
            assertTrue(serviceTraces.any { it.first == "SERVICE_SR_DEFERRED_FOR_SCO_STABILIZATION" })

            // Advance past 650ms stabilization window -> SpeechRecognizer cleanly re-arms
            fakeElapsedMs += 300L
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350L))
            assertTrue(
                "Service SpeechRecognizer must resume listening once 650ms SCO route stabilization completes",
                WakeWordVoiceService.isServiceSpeechRecognizerListening.value
            )
        } finally {
            service.stopSpeechRecognizerListening(destroyInstance = true)
            controller.destroy()
        }
    }

    @Test
    fun errorNoMatch7_inServiceAndCoordinator_neverFiresServiceResumedAfterUiMic_andAvoidsDualDispatcherCollision() = runTest {
        val controller = Robolectric.buildService(
            WakeWordVoiceService::class.java,
            Intent(app, WakeWordVoiceService::class.java)
        )
        val service = controller.create().get()
        try {
            // Part A: Service-level ERROR_NO_MATCH(7) lightweight cancel() + 125ms restart without teardown or SERVICE_RESUMED_AFTER_UI_MIC
            assertTrue(service.startSpeechRecognizerListening())
            val recreationsAfterInit = service.speechRecognizerRecreationCount
            serviceTraces.clear()

            service.serviceRecognitionListener.onReadyForSpeech(null)
            service.serviceRecognitionListener.onRmsChanged(3.2f)
            service.serviceRecognitionListener.onError(SpeechRecognizer.ERROR_NO_MATCH)

            assertFalse(
                "ERROR_NO_MATCH in passive wake mode must NEVER emit SERVICE_RESUMED_AFTER_UI_MIC",
                serviceTraces.any { it.first == "SERVICE_RESUMED_AFTER_UI_MIC" }
            )
            assertEquals(
                "Non-zero RMS ERROR_NO_MATCH must NOT tear down/recreate SpeechRecognizer",
                recreationsAfterInit,
                service.speechRecognizerRecreationCount
            )
            assertEquals(0, service.lightweightNoMatchRestartCount)

            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(130L))
            assertEquals(1, service.lightweightNoMatchRestartCount)
            assertTrue(WakeWordVoiceService.isServiceSpeechRecognizerListening.value)
            assertTrue(serviceTraces.any { it.first == "SERVICE_SR_LIGHTWEIGHT_RESTART" })
        } finally {
            service.stopSpeechRecognizerListening(destroyInstance = true)
            controller.destroy()
        }

        // Part B: Foreground Coordinator + MainViewModel in passive wake mode must roll over ONCE at 150ms
        // without calling resumePassiveWakeLoopAfterTurnFinally / SERVICE_RESUMED_AFTER_UI_MIC or colliding
        val viewModel = MainViewModel(app)
        try {
            viewModel.setPermissionGrantedOverrideForTest(true)
            viewModel.onAppForegrounded()
            viewModel.onWindowFocusChanged(true)
            viewModel.setHandsFreeModeEnabled(true)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val coordinator = viewModel.speechRecognitionCoordinator
            if (!coordinator.isListening.value) {
                assertTrue(coordinator.startListening(userInitiated = true))
            }
            assertTrue(coordinator.isListening.value)
            assertFalse(coordinator.isInChatDictationMode)

            val recreationsBeforeNoMatch = coordinator.recognizerRecreationCount
            serviceTraces.clear()
            viewModel.clearDiagnosticTraceLogs()

            coordinator.recognitionListener.onReadyForSpeech(null)
            coordinator.recognitionListener.onRmsChanged(2.8f)
            coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_NO_MATCH)

            // Let MainScope / main looper drain completely across the 150ms silence rollover
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250L))

            assertFalse(
                "Passive coordinator ERROR_NO_MATCH(7) must NEVER trigger SERVICE_RESUMED_AFTER_UI_MIC",
                serviceTraces.any { it.first == "SERVICE_RESUMED_AFTER_UI_MIC" }
            )
            assertFalse(
                "Passive coordinator ERROR_NO_MATCH(7) must NEVER trigger SERVICE_RESUMED_FORCE_REARM collision",
                serviceTraces.any { it.first == "SERVICE_RESUMED_FORCE_REARM" }
            )
            assertFalse(
                "Passive coordinator ERROR_NO_MATCH(7) must NEVER collide with START_LISTENING_SKIPPED_ALREADY_ACTIVE",
                viewModel.speechTraceHistory.value.any { it.contains("START_LISTENING_SKIPPED_ALREADY_ACTIVE") }
            )
            assertFalse(
                "Passive coordinator ERROR_NO_MATCH(7) must NEVER tear down serviceAudioRecord via foreground_viewmodel_owns_mic loop",
                serviceTraces.any { it.first == "SERVICE_AUDIORECORD_NULLIFIED" }
            )
            assertEquals(
                "Passive ERROR_NO_MATCH with non-zero RMS must reuse healthy SpeechRecognizer",
                recreationsBeforeNoMatch,
                coordinator.recognizerRecreationCount
            )
            assertTrue(
                "Coordinator must remain actively listening after single 150ms silence rollover",
                coordinator.isListening.value
            )
        } finally {
            viewModel.speechRecognitionCoordinator.destroy()
        }
    }

    @Test
    fun acousticLivenessWatchdog_resetsAudioModeNormalAndRecreatesRecognizerAfter2ZeroRmsCycles_andResetsOnNonZeroRms() = runTest {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

        // Part A: WakeWordVoiceService 0-RMS Watchdog
        val controller = Robolectric.buildService(
            WakeWordVoiceService::class.java,
            Intent(app, WakeWordVoiceService::class.java)
        )
        val service = controller.create().get()
        try {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            assertTrue(service.startSpeechRecognizerListening())
            val initialRecreations = service.speechRecognizerRecreationCount

            // Cycle 1 with RMS == 0.0f -> counter = 1 (not reset yet)
            service.serviceRecognitionListener.onReadyForSpeech(null)
            service.serviceRecognitionListener.onRmsChanged(0.0f)
            service.serviceRecognitionListener.onError(SpeechRecognizer.ERROR_NO_MATCH)
            assertEquals(1, service.consecutiveZeroRmsCycles)
            assertEquals(0, service.acousticLivenessWatchdogResetCount)
            assertEquals(AudioManager.MODE_IN_COMMUNICATION, audioManager.mode)

            // Non-zero RMS resumes -> counter must immediately reset to 0
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(130L))
            service.serviceRecognitionListener.onReadyForSpeech(null)
            service.serviceRecognitionListener.onRmsChanged(4.2f)
            assertEquals(0, service.consecutiveZeroRmsCycles)
            service.serviceRecognitionListener.onError(SpeechRecognizer.ERROR_NO_MATCH)
            assertEquals(0, service.consecutiveZeroRmsCycles)

            // Now simulate 2 consecutive zero-RMS cycles (~10s of digital silence)
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(130L))
            service.serviceRecognitionListener.onReadyForSpeech(null)
            service.serviceRecognitionListener.onRmsChanged(0.0f)
            service.serviceRecognitionListener.onError(SpeechRecognizer.ERROR_NO_MATCH)
            assertEquals(1, service.consecutiveZeroRmsCycles)

            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(130L))
            service.serviceRecognitionListener.onReadyForSpeech(null)
            service.serviceRecognitionListener.onRmsChanged(0.0f)
            service.serviceRecognitionListener.onError(SpeechRecognizer.ERROR_NO_MATCH)

            assertEquals(1, service.acousticLivenessWatchdogResetCount)
            assertEquals(0, service.consecutiveZeroRmsCycles)
            assertEquals(
                "2 consecutive zero-RMS cycles must reset audioManager.mode to MODE_NORMAL",
                AudioManager.MODE_NORMAL,
                audioManager.mode
            )
            assertTrue(
                "2 consecutive zero-RMS cycles must tear down & recreate SpeechRecognizer",
                service.speechRecognizerRecreationCount > initialRecreations
            )
            assertTrue(serviceTraces.any { it.first == "SERVICE_ACOUSTIC_LIVENESS_WATCHDOG_RESET" })
        } finally {
            service.stopSpeechRecognizerListening(destroyInstance = true)
            controller.destroy()
        }

        // Part B: SpeechRecognitionCoordinator 0-RMS Watchdog
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val coordinatorScope = TestScope(SupervisorJob() + testDispatcher)
        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = coordinatorScope,
            mainDispatcher = testDispatcher,
            hasRecordAudioPermission = { true },
            hasActiveWindowFocus = { true },
            isContinuousModeEnabled = { true },
            isPassiveWakeListeningEnabled = { true }
        )
        try {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            assertTrue(coordinator.startListening(userInitiated = true))
            val initialCoordRecreations = coordinator.recognizerRecreationCount

            // Cycle 1: zero RMS -> counter = 1
            coordinator.recognitionListener.onReadyForSpeech(null)
            coordinator.recognitionListener.onRmsChanged(0.0f)
            coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_NO_MATCH)
            assertEquals(1, coordinator.consecutiveZeroRmsCycles)
            assertEquals(0, coordinator.acousticLivenessWatchdogResetCount)

            // Non-zero RMS resets counter to 0
            testScheduler.advanceTimeBy(160L)
            testScheduler.runCurrent()
            coordinator.recognitionListener.onReadyForSpeech(null)
            coordinator.recognitionListener.onRmsChanged(3.5f)
            assertEquals(0, coordinator.consecutiveZeroRmsCycles)
            coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_NO_MATCH)
            assertEquals(0, coordinator.consecutiveZeroRmsCycles)

            // 2 consecutive zero-RMS cycles -> watchdog triggers MODE_NORMAL + recreate SpeechRecognizer
            testScheduler.advanceTimeBy(160L)
            testScheduler.runCurrent()
            coordinator.recognitionListener.onReadyForSpeech(null)
            coordinator.recognitionListener.onRmsChanged(0.0f)
            coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_NO_MATCH)
            assertEquals(1, coordinator.consecutiveZeroRmsCycles)

            testScheduler.advanceTimeBy(160L)
            testScheduler.runCurrent()
            coordinator.recognitionListener.onReadyForSpeech(null)
            coordinator.recognitionListener.onRmsChanged(0.0f)
            coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_NO_MATCH)

            assertEquals(1, coordinator.acousticLivenessWatchdogResetCount)
            assertEquals(0, coordinator.consecutiveZeroRmsCycles)
            assertEquals(AudioManager.MODE_NORMAL, audioManager.mode)
            assertTrue(coordinator.recognizerRecreationCount > initialCoordRecreations)
            assertTrue(coordinator.traceHistory.value.any { it.contains("ACOUSTIC_LIVENESS_WATCHDOG_RESET") })
        } finally {
            coordinator.destroy()
            coordinatorScope.cancel()
        }
    }

    @Test
    fun v65_scoDisconnectNullifiesWithRepromoteTrue_andLocksBuiltInMicRoute() {
        val controller = Robolectric.buildService(
            WakeWordVoiceService::class.java,
            Intent(app, WakeWordVoiceService::class.java)
        )
        val service = controller.create().get()
        try {
            WakeWordVoiceService.setIntentionallyPaused(false)
            WakeWordVoiceService.setSleepMode(false)
            WakeWordVoiceService.resetIdempotentReleaseFlagsForTraceReset()
            AppSettingsManager.setPreferBuiltInMicEnabled(context, true)

            assertTrue(service.startSpeechRecognizerListening())
            serviceTraces.clear()

            service.handleBluetoothOrAudioRouteChanged(
                reason = "ACTION_SCO_AUDIO_STATE_UPDATED(state=0)",
                scoState = AudioManager.SCO_AUDIO_STATE_DISCONNECTED
            )

            val nullifiedEvent = serviceTraces.firstOrNull { it.first == "SERVICE_AUDIORECORD_NULLIFIED" }
            assertTrue(
                "SCO disconnect while passive listening is active must log SERVICE_AUDIORECORD_NULLIFIED ($serviceTraces)",
                nullifiedEvent != null
            )
            assertTrue(
                "SCO disconnect nullification while active must force repromote=true (${nullifiedEvent?.second})",
                nullifiedEvent!!.second.contains("repromote=true")
            )
        } finally {
            service.stopSpeechRecognizerListening(destroyInstance = true)
            controller.destroy()
        }
    }
}
