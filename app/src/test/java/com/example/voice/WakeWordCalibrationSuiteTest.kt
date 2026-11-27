package com.example.voice

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.TriggerType
import com.example.data.model.WakeWord
import com.example.ui.screens.WakeWordCalibrationScreen
import com.example.ui.screens.WakeWordSettingsScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.WakeWordEnvironmentPreset
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import kotlin.math.PI
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class WakeWordCalibrationSuiteTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
        AppSettingsManager.setAmbientNoiseFloorOffsetDb(context, 0f)
        AppSettingsManager.setManualVadOffsetEnabled(context, false)
        AppSettingsManager.setWakeWordEnvironmentPreset(context, WakeWordEnvironmentPreset.RELAXED_FAR_FIELD)
    }

    @After
    fun tearDown() {
        AppSettingsManager.setAmbientNoiseFloorOffsetDb(context, 0f)
        AppSettingsManager.setManualVadOffsetEnabled(context, false)
        AppSettingsManager.setWakeWordEnvironmentPreset(context, WakeWordEnvironmentPreset.RELAXED_FAR_FIELD)
    }

    private fun synthesizeTonePcm(
        durationMs: Int = 1000,
        amplitude: Int = 6000,
        frequencyHz: Double = 320.0,
        syllableBursts: Int = 0
    ): ByteArray {
        val sampleRate = WakeWordCalibrationEngine.DEFAULT_SAMPLE_RATE_HZ
        val totalSamples = (sampleRate * durationMs) / 1000
        val out = ByteArray(totalSamples * 2)
        for (i in 0 until totalSamples) {
            val env = if (syllableBursts > 0) {
                val cycle = (i.toDouble() / totalSamples.toDouble()) * syllableBursts
                val frac = cycle - kotlin.math.floor(cycle)
                if (frac in 0.15..0.75) 1.0 else 0.08
            } else {
                1.0
            }
            val sample = (sin(2.0 * PI * frequencyHz * i / sampleRate) * amplitude * env)
                .toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[i * 2] = (sample and 0xFF).toByte()
            out[i * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
        }
        return out
    }

    @Test
    fun calibrationEngine_detectsQuietVsInterferingNoise_andComputesOptimalRecommendation() {
        val quietPcm = synthesizeTonePcm(durationMs = 1500, amplitude = 12, frequencyHz = 180.0)
        val quietProfile = WakeWordCalibrationEngine.analyzeAmbientBaseline(quietPcm)
        assertEquals(AmbientNoiseClassification.QUIET, quietProfile.classification)
        assertFalse(quietProfile.isInterfering)

        val cleanClips = (0 until 3).map { idx ->
            val speech = synthesizeTonePcm(durationMs = 950, amplitude = 9500, frequencyHz = 280.0, syllableBursts = 4)
            WakeWordCalibrationEngine.analyzeWakeWordClip(
                slotIndex = idx,
                phrase = "Hey Gemini",
                pcmBytes = speech,
                baseline = quietProfile
            ) to speech
        }
        assertTrue(cleanClips.all { (res, _) -> res.clipConfidence >= 0.78f && !res.isNoiseInterfering })

        val cleanRec = WakeWordCalibrationEngine.computeRecommendation(
            phrase = "Hey Gemini",
            baseline = quietProfile,
            clips = cleanClips.map { it.first },
            clipPcmBuffers = cleanClips.map { it.second }
        )
        assertEquals(InterferenceLevel.NONE, cleanRec.interferenceLevel)
        assertFalse(cleanRec.isNoiseInterfering)
        assertTrue(cleanRec.overallConfidence >= 0.80f)
        assertTrue(cleanRec.recommendedSensitivity in 0.50f..0.98f)
        assertEquals(0f, cleanRec.recommendedAmbientOffsetDb, 0.01f)
        assertTrue(cleanRec.bestTemplateBytes.isNotEmpty())

        // High ambient noise floor + fan hiss -> interferes with weak speech
        val noisyPcm = synthesizeTonePcm(durationMs = 1500, amplitude = 3600, frequencyHz = 3400.0)
        val noisyProfile = WakeWordCalibrationEngine.analyzeAmbientBaseline(noisyPcm)
        assertTrue(noisyProfile.isInterfering)

        val maskedClips = (0 until 3).map { idx ->
            val weakSpeech = synthesizeTonePcm(durationMs = 800, amplitude = 4200, frequencyHz = 300.0, syllableBursts = 3)
            WakeWordCalibrationEngine.analyzeWakeWordClip(
                slotIndex = idx,
                phrase = "Hey Gemini",
                pcmBytes = weakSpeech,
                baseline = noisyProfile
            ) to weakSpeech
        }
        val noisyRec = WakeWordCalibrationEngine.computeRecommendation(
            phrase = "Hey Gemini",
            baseline = noisyProfile,
            clips = maskedClips.map { it.first },
            clipPcmBuffers = maskedClips.map { it.second }
        )
        assertTrue(noisyRec.isNoiseInterfering)
        assertEquals(InterferenceLevel.SEVERE, noisyRec.interferenceLevel)
        assertTrue(noisyRec.recommendedAmbientOffsetDb >= 6f)
        assertEquals(WakeWordEnvironmentPreset.STRICT, noisyRec.recommendedEnvironmentPreset)
    }

    @Test
    fun wakeWordSettings_launchesCalibrationScreen_onNote20_5G() {
        var calibrationOpened = false
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            activityController.get().setContent {
                GeminiWakeTheme {
                    WakeWordSettingsScreen(
                        chats = emptyList(),
                        configuredWakeWords = emptyList(),
                        wakeWordSensitivity = 0.78f,
                        isListening = false,
                        isHandsFreeActive = false,
                        onBack = {},
                        onSetWakeWordSensitivity = {},
                        onOpenWakeWordCalibration = { calibrationOpened = true }
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("wake_word_settings_lazy_column")
                .performScrollToKey("wake_settings_calibration_gateway_card")
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("wake_settings_open_calibration_button")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()

            assertTrue("Tapping Open Wake Word Calibration must trigger navigation callback", calibrationOpened)
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-xhdpi")
    fun calibrationScreen_supportsCustomPhrase_displaysNoiseVerdictAndAppliesRecommendation_onIdeaTabGen2() {
        val baseline = AmbientNoiseProfile(
            meanNoiseDb = 38.5f,
            peakNoiseDb = 45.2f,
            noiseZcr = 0.31f,
            sampleDurationMs = 3000L,
            classification = AmbientNoiseClassification.INTERFERING,
            isInterfering = true,
            diagnosticHint = "Loud room fan noise detected."
        )
        val clips = (0 until 3).map { idx ->
            ClipCalibrationResult(
                slotIndex = idx,
                phrase = "Hey Atlas",
                wavFilePath = "",
                durationMs = 980L,
                speechPeakDb = 58.0f,
                speechMeanDb = 47.0f,
                snrDb = 8.5f,
                zcrScore = 0.90f,
                cadenceScore = 0.88f,
                clipConfidence = 0.71f,
                clippingDetected = false,
                isNoiseInterfering = true,
                statusLabel = "Noise Interfering"
            )
        }
        val buffers = List(3) { synthesizeTonePcm(durationMs = 980, amplitude = 5000, syllableBursts = 3) }
        var appliedRecommendation: CalibrationRecommendation? = null

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            activityController.get().setContent {
                GeminiWakeTheme {
                    WakeWordCalibrationScreen(
                        configuredWakeWords = listOf(
                            WakeWord(
                                id = 1L,
                                phrase = "Hey Gemini",
                                triggerType = TriggerType.CHAT,
                                isEnabled = true
                            )
                        ),
                        currentSensitivity = 0.78f,
                        savedCustomWakeWordPhrase = "Hey Atlas",
                        onBack = {},
                        onApplyCalibration = { appliedRecommendation = it },
                        initialBaselineForTest = baseline,
                        initialClipsForTest = clips,
                        initialClipPcmBuffersForTest = buffers
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("calibration_measure_baseline_button")
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("calibration_baseline_classification_badge")
                .assertIsDisplayed()

            composeTestRule.onNodeWithTag("wake_word_calibration_lazy_column")
                .performScrollToKey("calibration_summary_recommendation")
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("calibration_summary_card").assertIsDisplayed()
            composeTestRule.onNodeWithTag("calibration_interference_verdict_banner")
                .assertIsDisplayed()
            composeTestRule.onNodeWithTag("calibration_apply_button")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()

            assertTrue(appliedRecommendation != null && appliedRecommendation!!.applied)
            assertTrue(AppSettingsManager.getAmbientNoiseFloorOffsetDb(context) >= 6f)
            assertEquals(WakeWordEnvironmentPreset.STRICT, AppSettingsManager.getWakeWordEnvironmentPreset(context))
            composeTestRule.onNodeWithTag("calibration_applied_confirmation_banner")
                .assertIsDisplayed()

            // Verify entering custom phrase resets clip slots cleanly
            composeTestRule.onNodeWithTag("wake_word_calibration_lazy_column")
                .performScrollToKey("calibration_phrase_selector")
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("calibration_custom_phrase_input")
                .performTextInput("Okay Oracle")
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("calibration_clip_status_0")
                .assertTextContains("Ready to record wake phrase")
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
