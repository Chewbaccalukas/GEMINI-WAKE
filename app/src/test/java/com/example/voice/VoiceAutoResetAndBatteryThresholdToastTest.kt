package com.example.voice

import android.content.Context
import android.os.Looper
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.ui.components.AdaptiveSyncSettingsCard
import com.example.ui.components.VoiceOutputSettingsCard
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.BridgeAndSyncTelemetryTracker
import com.example.util.RoomFirestoreSyncHistoryManager
import com.example.util.RoomFirestoreSyncStatusMonitor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class VoiceAutoResetAndBatteryThresholdToastTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AudioStateMediator.resetForTest()
        AppSettingsManager.resetForTest(context)
        AppSettingsManager.ensureInitialized(context)
        BatterySaverMonitorWorker.resetTestingOverrides()
        RoomFirestoreSyncStatusMonitor.resetForTest()
        RoomFirestoreSyncHistoryManager.resetForTesting(context)
        BridgeAndSyncTelemetryTracker.clearSyncErrorsForAutoRecovery()
        WakeAndKeywordCloudSyncEngine.clearSyncErrorState()
    }

    @After
    fun tearDown() {
        composeTestRule.mainClock.autoAdvance = true
        AudioStateMediator.resetForTest()
        BatterySaverMonitorWorker.resetTestingOverrides()
        RoomFirestoreSyncStatusMonitor.resetForTest()
        RoomFirestoreSyncHistoryManager.resetForTesting(context)
        AppSettingsManager.resetForTest(context)
    }

    @Test
    fun batteryThresholdToasts_fireAt33_20_15_oncePerDropCycle_withVisualAlert_andRearmOnCharge() = runTest {
        val collectedToasts = mutableListOf<String>()
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            BatterySaverMonitorWorker.smartBatterySaverToastEvent.collect { msg ->
                collectedToasts += msg
            }
        }

        BatterySaverMonitorWorker.isChargingOverrideForTesting = false
        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = false

        // Above 33% -> no threshold toast or visual alert
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 55
        BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        assertTrue(collectedToasts.isEmpty())
        assertNull(AudioStateMediator.inAppVisualAlert.value)

        // Cross 33% unplugged -> fires 33% toast + AudioStateMediator visual alert
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 33
        BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        assertEquals(1, collectedToasts.size)
        assertTrue(collectedToasts.last().contains("33%"))
        assertEquals("LOW_POWER_BATTERY_THRESHOLD_33", AudioStateMediator.inAppVisualAlert.value?.category)

        // Staying in 33..21% band must NOT repeat 33% toast
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 26
        BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        assertEquals(1, collectedToasts.size)

        // Cross 20% unplugged -> fires 20% toast + AudioStateMediator visual alert
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 20
        BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        assertEquals(2, collectedToasts.size)
        assertTrue(collectedToasts.last().contains("20%"))
        assertEquals("LOW_POWER_BATTERY_THRESHOLD_20", AudioStateMediator.inAppVisualAlert.value?.category)

        // Staying in 19..16% band must NOT repeat 20% toast
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 17
        BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        assertEquals(2, collectedToasts.size)

        // Cross 15% unplugged -> fires 15% toast + AudioStateMediator visual alert
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 15
        BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        assertEquals(3, collectedToasts.size)
        assertTrue(collectedToasts.last().contains("15%"))
        assertEquals("LOW_POWER_BATTERY_THRESHOLD_15", AudioStateMediator.inAppVisualAlert.value?.category)

        // Dropping to 12% in same drop cycle must NOT repeat 15% toast
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 12
        BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        assertEquals(3, collectedToasts.size)

        // Plug in charger & recover -> re-arms all thresholds for next drop cycle
        BatterySaverMonitorWorker.isChargingOverrideForTesting = true
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 45
        BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        assertEquals(3, collectedToasts.size)

        BatterySaverMonitorWorker.isChargingOverrideForTesting = false
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 33
        BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        assertEquals(4, collectedToasts.size)
        assertTrue(collectedToasts.last().contains("33%"))

        collectJob.cancel()
    }

    @Test
    fun manualFlushSyncOverride_inLowPowerMode_resyncsVoiceSessionStateAndQueue() {
        var syncHookInvokedWithOverride: Boolean? = null
        AudioStateMediator.registerVoiceSessionSyncHook { forceOverride, _ ->
            syncHookInvokedWithOverride = forceOverride
            if (forceOverride) VoiceSessionState.LISTENING else VoiceSessionState.IDLE
        }

        // Seed transient recovery error & low battery (<15%)
        AudioStateMediator.reportTransientVoiceError("ERROR_NETWORK", isRecoverable = true, source = "test_seed")
        assertEquals(VoiceSessionRecoveryPhase.RECOVERING, AudioStateMediator.voiceSessionRecoveryState.value.phase)

        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 11
        BatterySaverMonitorWorker.isChargingOverrideForTesting = false
        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = false
        BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        assertTrue(BatterySaverMonitorWorker.isLowBatterySyncBlocked(context))

        val result = BatterySaverMonitorWorker.triggerManualFlushAndSyncWithOverride(
            context = context,
            source = "settings_override_test"
        )

        assertTrue(result.usedLowBatteryOverride)
        assertEquals(true, syncHookInvokedWithOverride)
        assertEquals(VoiceSessionState.LISTENING, result.synchronizedVoiceSessionState)
        assertEquals(VoiceSessionState.LISTENING, AudioStateMediator.voiceSessionState.value)
        assertEquals(VoiceSessionRecoveryPhase.HEALTHY, AudioStateMediator.voiceSessionRecoveryState.value.phase)
        assertTrue(result.noticeMessage.contains("Low-Battery Notice"))
        assertTrue(result.noticeMessage.contains("Voice Session synchronized"))
        assertEquals("ADAPTIVE_FLUSH_SYNC", AudioStateMediator.inAppVisualAlert.value?.category)
    }

    @Test
    fun ttsVolumeBoostToggle_modifiesAudioStateMediatorOutputVolumeAndGain_onNote20_andIdeaTabGen2() {
        AppSettingsManager.setAssistantVoiceVolume(context, 1.0f)
        assertEquals(1.0f, AudioStateMediator.effectiveTtsOutputVolume.value, 0.0001f)
        assertEquals(0, AudioStateMediator.ttsOutputGainMillibels.value)

        // Enable +3 dB boost via Settings UI on Samsung Galaxy Note 20 5G (w412dp)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        AdaptiveSyncSettingsCard()
                        VoiceOutputSettingsCard(
                            voiceEngineMode = VoiceEngineMode.GEMINI_ORION,
                            isOrionVoicePlaying = false,
                            onSelectVoiceEngineMode = {},
                            onPlayOrionTestSample = {}
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_adaptive_sync_voice_session_status")
                .performScrollTo()
                .assertIsDisplayed()
                .assertTextContains("Voice Session:", substring = true)

            composeTestRule.onNodeWithTag("voice_card_volume_boost_switch")
                .performScrollTo()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("voice_card_volume_boost_switch").assertIsOn()
            composeTestRule.onNodeWithTag("voice_card_volume_boost_mediator_status")
                .assertTextContains("+3 dB Boost", substring = true)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        assertTrue(AudioStateMediator.ttsVolumeBoostEnabled.value)
        assertEquals(AudioStateMediator.TTS_BOOST_3DB_MULTIPLIER, AudioStateMediator.effectiveTtsOutputVolume.value, 0.001f)
        assertEquals(AudioStateMediator.TTS_BOOST_3DB_MILLIBELS, AudioStateMediator.ttsOutputGainMillibels.value)
        assertTrue(AudioStateMediator.disciplineState.value.isTtsVolumeBoost3DbEnabled)

        // Half base volume scales proportionally through AudioStateMediator
        AppSettingsManager.setAssistantVoiceVolume(context, 0.5f)
        assertEquals(0.5f * AudioStateMediator.TTS_BOOST_3DB_MULTIPLIER, AudioStateMediator.resolveTrackOutputVolume(), 0.001f)

        // Disable boost restores normal 1.0x output
        AppSettingsManager.setTtsVolumeBoostEnabled(context, false)
        assertFalse(AudioStateMediator.ttsVolumeBoostEnabled.value)
        assertEquals(0.5f, AudioStateMediator.effectiveTtsOutputVolume.value, 0.001f)
        assertEquals(0, AudioStateMediator.ttsOutputGainMillibels.value)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-xhdpi")
    fun adaptiveSyncAndVolumeBoostControls_renderProperlyOnLenovoIdeaTabGen2() {
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 14
        BatterySaverMonitorWorker.isChargingOverrideForTesting = false
        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = false
        BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        AdaptiveSyncSettingsCard()
                        VoiceOutputSettingsCard(
                            voiceEngineMode = VoiceEngineMode.GEMINI_ORION,
                            isOrionVoicePlaying = false,
                            onSelectVoiceEngineMode = {},
                            onPlayOrionTestSample = {}
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_adaptive_sync_manual_flush_button")
                .performScrollTo()
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()

            assertTrue(AppSettingsManager.isManualLowBatterySyncOverrideEnabled(context))
            composeTestRule.onNodeWithTag("voice_card_volume_boost_switch")
                .performScrollTo()
                .assertIsDisplayed()
                .performClick()
            composeTestRule.waitForIdle()
            assertTrue(AudioStateMediator.ttsVolumeBoostEnabled.value)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun voiceSessionAutoReset_usesExponentialBackoff_andSettlesSafelyToIdleOnExhaustion() = runTest {
        val schedulerDispatcher = StandardTestDispatcher(testScheduler)
        AudioStateMediator.configureForTest(dispatcher = schedulerDispatcher)

        val attemptsSeen = mutableListOf<Pair<Int, String>>()
        val settleReasons = mutableListOf<String>()
        AudioStateMediator.registerVoiceSessionAutoResetHooks(
            onAttemptRecovery = { attempt, errorLabel ->
                attemptsSeen += attempt to errorLabel
                true
            },
            onSettleToIdle = { reason ->
                settleReasons += reason
            }
        )

        // Verify exponential backoff curve: 500 -> 1000 -> 2000 -> 4000
        assertEquals(500L, AudioStateMediator.computeExponentialBackoffMs(1))
        assertEquals(1000L, AudioStateMediator.computeExponentialBackoffMs(2))
        assertEquals(2000L, AudioStateMediator.computeExponentialBackoffMs(3))

        // Attempt 1 (500ms) -> then recover cleanly
        val state1 = AudioStateMediator.reportTransientVoiceError("ERROR_NETWORK", isRecoverable = true, source = "test")
        assertEquals(VoiceSessionRecoveryPhase.RECOVERING, state1.phase)
        assertEquals(1, state1.attempt)
        assertEquals(500L, state1.nextBackoffMs)
        assertEquals(VoiceActivityState.RECONNECTING, AudioStateMediator.voiceActivityState.value)

        advanceTimeBy(499L)
        runCurrent()
        assertTrue(attemptsSeen.isEmpty())
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(listOf(1 to "ERROR_NETWORK"), attemptsSeen)

        AudioStateMediator.notifyVoiceSessionRecovered("onReadyForSpeech")
        assertEquals(VoiceSessionRecoveryPhase.HEALTHY, AudioStateMediator.voiceSessionRecoveryState.value.phase)
        assertEquals(0, AudioStateMediator.voiceSessionRecoveryState.value.attempt)
        assertEquals(1, AudioStateMediator.voiceSessionRecoveryState.value.totalAutoResets)

        // Exhaust all 3 exponential backoff attempts (500ms -> 1000ms -> 2000ms), then 4th error settles to IDLE
        attemptsSeen.clear()
        val r1 = AudioStateMediator.reportTransientVoiceError("ERROR_SERVER", isRecoverable = true, source = "test")
        assertEquals(500L, r1.nextBackoffMs)
        advanceTimeBy(500L)
        runCurrent()

        val r2 = AudioStateMediator.reportTransientVoiceError("ERROR_SERVER", isRecoverable = true, source = "test")
        assertEquals(1000L, r2.nextBackoffMs)
        advanceTimeBy(1000L)
        runCurrent()

        val r3 = AudioStateMediator.reportTransientVoiceError("ERROR_SERVER", isRecoverable = true, source = "test")
        assertEquals(2000L, r3.nextBackoffMs)
        advanceTimeBy(2000L)
        runCurrent()

        assertEquals(3, attemptsSeen.size)

        val r4 = AudioStateMediator.reportTransientVoiceError("ERROR_SERVER", isRecoverable = true, source = "test")
        assertEquals(VoiceSessionRecoveryPhase.SETTLED_IDLE, r4.phase)
        assertEquals(VoiceSessionState.IDLE, AudioStateMediator.voiceSessionState.value)
        assertEquals(VoiceActivityState.IDLE, AudioStateMediator.voiceActivityState.value)
        assertEquals(VoiceMicOwner.NONE, AudioStateMediator.micOwner.value)
        assertTrue(settleReasons.any { it.contains("max_retries_exhausted:ERROR_SERVER") })
        assertNotNull(AudioStateMediator.inAppVisualAlert.value)
        assertEquals("VOICE_AUTO_RESET", AudioStateMediator.inAppVisualAlert.value?.category)
    }

    @Test
    fun speechRecognitionCoordinator_transientExhaustion_settlesAudioStateMediatorSafelyToIdle() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(testDispatcher)
        AudioStateMediator.configureForTest(dispatcher = testDispatcher)

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            mainDispatcher = testDispatcher,
            isContinuousModeEnabled = { true },
            isPassiveWakeListeningEnabled = { true }
        )
        try {
            repeat(SpeechRecognitionCoordinator.DEFAULT_MAX_TRANSIENT_ERROR_RESTARTS + 1) {
                coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_NETWORK)
            }
            assertEquals(VoiceSessionState.IDLE, AudioStateMediator.voiceSessionState.value)
            assertEquals(VoiceSessionRecoveryPhase.SETTLED_IDLE, AudioStateMediator.voiceSessionRecoveryState.value.phase)
            assertFalse(coordinator.hasPendingRestart)
        } finally {
            coordinator.destroy()
        }
    }
}
