package com.example

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.haptics.DeviceMotorCapabilityProfile
import com.example.haptics.HapticLightPreferenceRepository
import com.example.haptics.HapticManager
import com.example.haptics.SmartAiCalibrationResult
import com.example.haptics.SmartHapticAiCalibrator
import com.example.navigation.AppRouteRegistry
import com.example.profile.HardwareTargetKey
import com.example.ui.components.HapticRhythmLabCard
import com.example.ui.components.InAppHapticAudioDiagnosticHud
import com.example.ui.components.computeClampedHapticHudOffsetPx
import com.example.ui.diagnostics.UiRoutingDiagnosticScanner
import com.example.ui.screens.AdaptiveHapticCalibrationScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.voice.AudioCommandSanitizer
import com.example.voice.AudioStateMediator
import com.example.voice.LocalKeywordSpotterEngine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Targeted Robolectric & Compose UI verification suite for Gemi Build v69.0 covering:
 * 1. Persistent, Toggleable Haptic & Audio Confidence HUD Overlay + Debug Mode raw sensor timestamps
 *    and viewport clamping across Samsung Galaxy Note 20 5G (`w412dp-h915dp-xxhdpi`) and
 *    Lenovo IdeaTab Gen 2 (`w800dp-h1280dp-xhdpi`).
 * 2. Haptic Rhythm Lab: button tap interval recorder, DataStore multi-rhythm persistence,
 *    and primary wake-word notification waveform selection.
 * 3. Adaptive Haptic Calibration Wizard + Optional Automated AI Smart Calibration (`SmartHapticAiCalibrator`)
 *    saving device-specific `DeviceHapticOffsetProfile`s applied to all wake-word notifications.
 * 4. Play Store v69 (`versionCode = 69`, `versionName = "69.0"`) & >=48dp touch-target routing compliance.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class V69HapticHudRhythmLabAndAdaptiveCalibrationTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
        HapticLightPreferenceRepository.resetForTest()
        runBlocking {
            HapticLightPreferenceRepository.resetToDefaults(context)
        }
        HapticManager.resetForTest()
        HapticManager.configureForTest()
        LocalKeywordSpotterEngine.configureSensorClockForTest()
        SmartHapticAiCalibrator.resetForTest()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        HapticManager.resetForTest()
        HapticManager.configureForTest()
        LocalKeywordSpotterEngine.configureSensorClockForTest()
        SmartHapticAiCalibrator.resetForTest()
        runBlocking {
            HapticLightPreferenceRepository.resetToDefaults(context)
        }
        HapticLightPreferenceRepository.resetForTest()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun note20_persistentHudOverlay_visualizesIntensityConfidence_andDebugModeRawSensorTimestamps() {
        assertEquals(77, BuildConfig.VERSION_CODE)
        assertEquals("77.0", BuildConfig.VERSION_NAME)

        var fakeMs = 80_000L
        var fakeNanos = 80_000_000_000L
        HapticManager.configureForTest(
            clockMs = { fakeMs },
            motorProfileOverride = DeviceMotorCapabilityProfile.SAMSUNG_LRA_PRECISION,
            onVibrate = { _, _, _ -> true },
            clockNanos = { fakeNanos }
        )
        LocalKeywordSpotterEngine.configureSensorClockForTest { fakeNanos - 22_500_000L }

        // Enable Persistent HUD Overlay
        HapticLightPreferenceRepository.setDiagnosticHudOverlayEnabled(context, true)
        HapticLightPreferenceRepository.setHudExpanded(context, true)
        HapticLightPreferenceRepository.setHudDebugModeEnabled(context, false)

        // Dispatch a wake trigger with known raw sensor timestamps (22.5ms audio-to-haptic sensor skew)
        val audioSensorNanos = fakeNanos - 22_500_000L
        val delivered = HapticManager.triggerWakeWordConfidenceHaptic(
            context = context,
            matchedPhrase = "Hey Gemini",
            confidenceScore = 0.91f,
            threshold = 0.78f,
            audioTriggerTimestampMs = fakeMs - 22L,
            appliedSyncOffsetMs = 18,
            audioSensorElapsedNanos = audioSensorNanos
        )
        assertTrue("Wake haptic should fire on Note 20 LRA", delivered)

        val latestSample = HapticManager.recentStateTimeline.value.firstOrNull()
        assertNotNull(latestSample)
        assertEquals(audioSensorNanos, latestSample!!.audioSensorElapsedNanos)
        assertEquals(fakeNanos, latestSample.hapticSensorElapsedNanos)
        // Residual sync skew = 22.50ms raw sensor delta - 18ms scheduled sync offset = +4.50ms
        assertEquals(4.5, latestSample.sensorSyncSkewMs, 0.25)

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        InAppHapticAudioDiagnosticHud()
                    }
                }
            }
            composeTestRule.waitForIdle()

            // Verify HUD displays real-time Haptic Intensity & Audio Confidence
            composeTestRule.onNodeWithTag("in_app_haptic_audio_hud_overlay").assertIsDisplayed()
            composeTestRule.onNodeWithTag("haptic_hud_intensity_value").assertIsDisplayed()
            composeTestRule.onNodeWithTag("haptic_hud_audio_confidence_value")
                .assertTextContains("91%", substring = true)

            // Verify Debug Mode toggle reveals raw sensor nanosecond timestamps & sync skew
            composeTestRule.onNodeWithTag("haptic_hud_debug_mode_switch")
                .assertIsDisplayed()
                .performClick()
            composeTestRule.waitForIdle()

            assertTrue(HapticLightPreferenceRepository.configState.value.hudDebugModeEnabled)
            composeTestRule.onNodeWithTag("haptic_hud_raw_timestamps_panel").assertIsDisplayed()
            composeTestRule.onNodeWithTag("haptic_hud_audio_sensor_ts_text")
                .assertTextContains("${audioSensorNanos} ns", substring = true)
            composeTestRule.onNodeWithTag("haptic_hud_motor_sensor_ts_text")
                .assertTextContains("${fakeNanos} ns", substring = true)
            composeTestRule.onNodeWithTag("haptic_hud_sync_skew_text")
                .assertTextContains("+4.50 ms", substring = true)

            // Verify >= 48dp touch target on close button and toggle off
            val closeBounds = composeTestRule.onNodeWithTag("in_app_haptic_hud_close_btn")
                .fetchSemanticsNode().boundsInRoot
            val density = controller.get().resources.displayMetrics.density
            assertTrue("HUD close button must be >= 48dp", (closeBounds.width / density) >= 47.5f)

            // Verify viewport clamping on Note 20 (1080x2400px) and IdeaTab Gen 2 (1600x2560px)
            val clampedNote20 = computeClampedHapticHudOffsetPx(
                normX = 2.5f,
                normY = -1.0f,
                containerWidthPx = 1080,
                containerHeightPx = 2400,
                hudWidthPx = 680,
                hudHeightPx = 280
            )
            assertTrue(clampedNote20.x in 16..(1080 - 680 - 16))
            assertEquals(24, clampedNote20.y)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun hapticRhythmLab_capturesTapIntervals_savesToDataStore_andAppliesAsPrimaryWakeNotification() {
        runBlocking {
        val tapClockValues = ArrayDeque(listOf(1_000L, 1_190L, 1_450L, 1_650L))
        var dispatchedTimings: LongArray? = null
        HapticManager.configureForTest(
            motorProfileOverride = DeviceMotorCapabilityProfile.SAMSUNG_LRA_PRECISION,
            onVibrate = { timings, _, _ ->
                dispatchedTimings = timings
                true
            }
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    HapticRhythmLabCard(
                        tapClockMsProvider = {
                            if (tapClockValues.isNotEmpty()) tapClockValues.removeFirst() else 2_000L
                        }
                    )
                }
            }
            composeTestRule.waitForIdle()

            // Tap the rhythm pad 4 times -> 3 inter-tap intervals: 190ms, 260ms, 200ms
            repeat(4) {
                composeTestRule.onNodeWithTag("haptic_rhythm_lab_tap_button").performClick()
                composeTestRule.waitForIdle()
            }

            composeTestRule.onNodeWithTag("haptic_rhythm_lab_intervals_text")
                .assertTextContains("190 ms", substring = true)
                .assertTextContains("260 ms", substring = true)
                .assertTextContains("200 ms", substring = true)

            // Name and save custom rhythm to DataStore
            composeTestRule.onNodeWithTag("haptic_rhythm_lab_name_input")
                .performTextReplacement("Note20 Sync Groove")
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("haptic_rhythm_lab_save_button")
                .assertIsDisplayed()
                .performClick()
            composeTestRule.waitForIdle()

            // Confirm persisted in DataStore and selected as primary wake-word notification
            val reloaded = HapticLightPreferenceRepository.initialize(context)
            assertTrue(reloaded.useCustomWakeHapticPattern)
            assertEquals(1, reloaded.customRhythmLibrary.size)
            val savedRhythm = reloaded.customRhythmLibrary.first()
            assertEquals("Note20 Sync Groove", savedRhythm.name)
            assertEquals(listOf(190L, 260L, 200L), savedRhythm.tapIntervalsMs)
            assertEquals(savedRhythm.id, reloaded.selectedCustomWakeRhythmId)

            // Trigger wake-word notification and verify custom 4-beat (8-segment) waveform is dispatched!
            val fired = HapticManager.triggerWakeWordConfidenceHaptic(
                context = context,
                matchedPhrase = "Hey Gemini",
                confidenceScore = 0.95f,
                threshold = 0.78f
            )
            assertTrue(fired)
            assertNotNull(dispatchedTimings)
            assertEquals("4-tap custom rhythm must produce 8 waveform segments", 8, dispatchedTimings!!.size)
            assertEquals("WAKE_CUSTOM_PATTERN", HapticManager.recentStateTimeline.value.first().eventType)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h1280dp-xhdpi")
    fun ideaTabGen2_adaptiveHapticCalibrationWizard_supportsMsInput_aiSmartCalibration_andAppliesDeviceOffsetProfileToWakeWords() {
        runBlocking {
        var fakeClockMs = 10_000L
        HapticManager.configureForTest(
            clockMs = { fakeClockMs },
            motorProfileOverride = DeviceMotorCapabilityProfile.TABLET_OR_ERM_BOOSTED,
            onVibrate = { _, _, _ -> true }
        )

        // Configure deterministic AI Smart Calibration hook verifying structured telemetry input
        var capturedSnapshotTarget: HardwareTargetKey? = null
        SmartHapticAiCalibrator.configureForTest { snapshot ->
            capturedSnapshotTarget = snapshot.hardwareTarget
            SmartAiCalibrationResult(
                recommendedOffsetMs = -28,
                recommendedIntensity = 0.88f,
                confidenceLabel = "CALIBRATED",
                reasoningSummary = "Lenovo IdeaTab Gen 2 motor curve benefits from -28ms pre-fire lead."
            )
        }

        // Verify route registration & >=48dp audit
        assertTrue(AppRoutes.isValidRoute(AppRoutes.ADAPTIVE_HAPTIC_CALIBRATION))
        assertEquals(
            Screen.AdaptiveHapticCalibration,
            AppRouteRegistry.resolveRouteToScreen(AppRoutes.ADAPTIVE_HAPTIC_CALIBRATION)
        )
        val audit = UiRoutingDiagnosticScanner.runFullAudit(Screen.AdaptiveHapticCalibration)
        assertTrue("All UI routes & >=48dp touch targets must pass", audit.allPassed)

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    AdaptiveHapticCalibrationScreen(
                        onBack = {},
                        clockMsProvider = { fakeClockMs }
                    )
                }
            }
            composeTestRule.waitForIdle()

            // Select Lenovo IdeaTab Gen 2 target chip
            composeTestRule.onNodeWithTag("adaptive_cal_device_chip_LENOVO_TB336FU")
                .performClick()
            composeTestRule.waitForIdle()

            // Scroll to Step 2 and run Optional Automated AI Smart Calibration
            composeTestRule.onNodeWithTag("adaptive_cal_lazy_column")
                .performScrollToKey("step2_ms_and_ai_card")
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("adaptive_cal_ai_smart_button")
                .performClick()
            composeTestRule.waitForIdle()

            assertEquals(HardwareTargetKey.LENOVO_TB336FU, capturedSnapshotTarget)
            composeTestRule.onNodeWithTag("adaptive_cal_ai_result_text")
                .assertTextContains("-28 ms", substring = true)

            // Also verify direct millisecond input adjustment (-28 -> -23 via +5ms stepper)
            composeTestRule.onNodeWithTag("adaptive_cal_plus_5ms_btn")
                .performClick()
            composeTestRule.waitForIdle()

            // Scroll to Step 3 and Save Device Haptic Offset Profile
            composeTestRule.onNodeWithTag("adaptive_cal_lazy_column")
                .performScrollToKey("step3_save_profile_card")
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("adaptive_cal_save_profile_button")
                .performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("adaptive_cal_saved_profile_badge")
                .assertTextContains("-23 ms", substring = true)

            val persisted = HapticLightPreferenceRepository.initialize(context)
            val ideaTabProfile = persisted.resolveDeviceOffsetProfile("LENOVO_TB336FU")
            assertNotNull("Lenovo IdeaTab Haptic Offset Profile must persist in DataStore", ideaTabProfile)
            assertEquals(-23, ideaTabProfile!!.latencyOffsetMs)

            // Verify all wake-word notification paths apply the calibrated -23ms offset
            AudioCommandSanitizer.playWakeWordHaptic(context)
            assertEquals(-23, AudioStateMediator.lastScheduledHapticSyncOffsetMs)

            val preAudioDelay = AudioStateMediator.dispatchSyncedWakeWordHaptic(
                context = context,
                matchedPhrase = "Hey Gemini",
                confidenceScore = 0.92f,
                threshold = 0.75f
            )
            assertEquals("Negative -23ms motor pre-fire offset must return 23ms audio lead", 23L, preAudioDelay)
            assertEquals(-23, AudioStateMediator.lastScheduledHapticSyncOffsetMs)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
        }
    }
}
