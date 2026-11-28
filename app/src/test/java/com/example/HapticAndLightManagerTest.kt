package com.example

import android.content.Context
import android.os.Looper
import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.haptics.GeneralHapticElement
import com.example.haptics.HapticConstantKind
import com.example.haptics.HapticFeedbackManager
import com.example.haptics.HapticLightConfig
import com.example.haptics.HapticLightPreferenceRepository
import com.example.haptics.HapticPatternPreset
import com.example.haptics.LightBorderSurfaceTarget
import com.example.haptics.LightColorChoice
import com.example.haptics.WakeWordPatternSet
import com.example.ui.components.GemiLightBorderActiveKey
import com.example.ui.components.GemiLightBorderBrightnessKey
import com.example.ui.components.GemiLightBorderColorHexKey
import com.example.ui.components.GemiLightBorderPulsingKey
import com.example.ui.components.gemiLightBorder
import com.example.ui.screens.GeneralHapticElementsScreen
import com.example.ui.screens.HapticManagerScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.voice.VoiceActivityState
import kotlinx.coroutines.flow.first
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
 * Targeted Robolectric & Compose UI suite verifying the Dual-Layer Haptic & Light Manager,
 * Wake-Word Pattern auto-sync with per-word overrides, Vivid mode cycling, sliding fade toggles,
 * General Haptic Elements, and Zero-Layout-Shift `Modifier.gemiLightBorder`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class HapticAndLightManagerTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        HapticFeedbackManager.resetForTest()
        HapticLightPreferenceRepository.resetForTest()
        runBlocking {
            HapticLightPreferenceRepository.resetToDefaults(context)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        HapticFeedbackManager.resetForTest()
        runBlocking {
            HapticLightPreferenceRepository.resetToDefaults(context)
        }
        HapticLightPreferenceRepository.resetForTest()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun repository_persistsAllFieldsRoundTripInDataStore() = runBlocking {
        val customConfig = HapticLightConfig(
            vibrationEnabled = true,
            vibrationIntensityEnabled = true,
            vibrationIntensity = 0.42f,
            lightEnabled = true,
            lightBrightnessEnabled = false,
            lightBrightness = 0.91f,
            selectedPatternId = HapticPatternPreset.RISING_WAVE.id,
            selectedLightColorId = LightColorChoice.SOLAR_AMBER.id,
            vividModeEnabled = true,
            activeVividPatternId = HapticPatternPreset.CYBER_SURGE.id,
            activeVividColorId = LightColorChoice.ROSE_FLARE.id,
            wakeWordPatternSetId = WakeWordPatternSet.SOLAR_ALERT.id,
            autoSyncWakeWords = true,
            enabledGeneralElements = setOf(
                GeneralHapticElement.VOICE_LISTENING.id,
                GeneralHapticElement.THEME_SWITCH.id
            ),
            lightBordersMasterEnabled = true,
            enabledLightBorderTargets = setOf(
                LightBorderSurfaceTarget.CHAT_COMPOSER.id,
                LightBorderSurfaceTarget.STATUS_PILLS.id
            ),
            lightBorderPulseOnVoice = false
        )

        HapticLightPreferenceRepository.saveConfig(context, customConfig)
        HapticLightPreferenceRepository.resetForTest()

        val reloaded = HapticLightPreferenceRepository.observeFromDataStore(context).first()
        assertEquals(0.42f, reloaded.vibrationIntensity, 0.001f)
        assertFalse(reloaded.lightBrightnessEnabled)
        assertEquals(HapticLightConfig.BASELINE_BRIGHTNESS, reloaded.effectiveLightBrightness, 0.001f)
        assertEquals(HapticPatternPreset.RISING_WAVE.id, reloaded.selectedPatternId)
        assertEquals(LightColorChoice.SOLAR_AMBER.id, reloaded.selectedLightColorId)
        assertTrue(reloaded.vividModeEnabled)
        assertEquals(WakeWordPatternSet.SOLAR_ALERT.id, reloaded.wakeWordPatternSetId)
        assertEquals(
            setOf(GeneralHapticElement.VOICE_LISTENING.id, GeneralHapticElement.THEME_SWITCH.id),
            reloaded.enabledGeneralElements
        )
        assertEquals(
            setOf(LightBorderSurfaceTarget.CHAT_COMPOSER.id, LightBorderSurfaceTarget.STATUS_PILLS.id),
            reloaded.enabledLightBorderTargets
        )
        assertFalse(reloaded.lightBorderPulseOnVoice)
    }

    @Test
    fun wakeWordPatternSetAutoSync_preservesPerWordCustomOverrides_andColorLinking() = runBlocking {
        // Save a per-word custom override for "Hey Gemini"
        HapticLightPreferenceRepository.upsertWakeWordOverride(
            context = context,
            wakeWord = "Hey Gemini",
            patternId = HapticPatternPreset.CALM_SETTLE.id,
            lightColorId = LightColorChoice.CRISP_SILVER.id,
            isCustomOverride = true
        )

        // Switching pattern set to CYBER_PULSE with auto-sync enabled must update un-overridden words
        // while keeping "Hey Gemini" on its custom override.
        val updated = HapticLightPreferenceRepository.selectWakeWordPatternSet(
            context = context,
            setId = WakeWordPatternSet.CYBER_PULSE.id,
            knownWakeWords = listOf("Hey Gemini", "Okay Gemini", "Hey Jarvis")
        )

        val (heyGeminiPattern, heyGeminiColor) = updated.resolveForWakeWord("Hey Gemini")
        assertEquals(HapticPatternPreset.CALM_SETTLE, heyGeminiPattern)
        assertEquals(LightColorChoice.CRISP_SILVER, heyGeminiColor)

        val (okayGeminiPattern, okayGeminiColor) = updated.resolveForWakeWord("Okay Gemini")
        assertEquals(HapticPatternPreset.DOUBLE_PULSE, okayGeminiPattern)
        assertEquals(LightColorChoice.ELECTRIC_CYAN, okayGeminiColor)

        val (customPhrasePattern, customPhraseColor) = updated.resolveForWakeWord("Hey Jarvis")
        assertEquals(HapticPatternPreset.CYBER_SURGE, customPhrasePattern)
        assertEquals(LightColorChoice.NEBULA_VIOLET, customPhraseColor)

        // Linking an individual color directly to a pattern + wake word updates colorLinks & wake word resolution
        HapticLightPreferenceRepository.linkColorToPatternAndWakeWord(
            context = context,
            lightColorId = LightColorChoice.EMERALD_GLOW.id,
            patternId = HapticPatternPreset.RISING_WAVE.id,
            linkedWakeWord = "Workbench"
        )
        val afterColorLink = HapticLightPreferenceRepository.configState.value
        val (wbPattern, wbColor) = afterColorLink.resolveForWakeWord("Workbench")
        assertEquals(HapticPatternPreset.RISING_WAVE, wbPattern)
        assertEquals(LightColorChoice.EMERALD_GLOW, wbColor)
    }

    @Test
    fun dualLayerDispatch_emitsConstantsAndScaledWaveforms_forVoiceThemeWakeAndVividCycling() {
        var clockNow = 10_000L
        val receivedConstants = mutableListOf<Int>()
        val receivedWaveforms = mutableListOf<Pair<LongArray, IntArray>>()

        HapticFeedbackManager.configureForTest(
            clockMs = { clockNow },
            onViewHapticConstant = { constant ->
                receivedConstants += constant
                true
            },
            onHardwareVibrate = { timings, amplitudes ->
                receivedWaveforms += (timings to amplitudes)
                true
            }
        )

        // High intensity vs low intensity amplitude scaling
        HapticLightPreferenceRepository.setVibrationIntensity(context, 1.0f)
        val highRecord = HapticFeedbackManager.onVoiceActivityTransition(
            context = context,
            oldState = VoiceActivityState.IDLE,
            newState = VoiceActivityState.LISTENING
        )
        assertNotNull(highRecord)
        assertTrue(highRecord!!.viewHapticPerformed)
        assertTrue(highRecord.hardwareVibrated)
        val highMaxAmp = receivedWaveforms.last().second.maxOrNull() ?: 0

        clockNow += 500L
        HapticLightPreferenceRepository.setVibrationIntensity(context, 0.25f)
        val lowRecord = HapticFeedbackManager.onVoiceActivityTransition(
            context = context,
            oldState = VoiceActivityState.LISTENING,
            newState = VoiceActivityState.DICTATING
        )
        assertNotNull(lowRecord)
        val lowMaxAmp = receivedWaveforms.last().second.maxOrNull() ?: 0
        assertTrue("Expected lower amplitude at 25% intensity ($lowMaxAmp < $highMaxAmp)", lowMaxAmp < highMaxAmp)

        // Processing transition + Theme switch + Wake Word trigger
        clockNow += 500L
        val processingRecord = HapticFeedbackManager.onVoiceActivityTransition(
            context = context,
            oldState = VoiceActivityState.DICTATING,
            newState = VoiceActivityState.PROCESSING
        )
        assertNotNull(processingRecord)
        assertEquals(HapticConstantKind.CLOCK_TICK.label, processingRecord!!.hapticConstantLabel)

        val themeRecord = HapticFeedbackManager.triggerThemeSwitch(
            context = context,
            themeLabel = "Solar Flare"
        )
        assertNotNull(themeRecord)
        assertEquals(HapticConstantKind.CONFIRM.label, themeRecord!!.hapticConstantLabel)
        assertTrue(receivedConstants.contains(HapticFeedbackConstants.CLOCK_TICK))

        val wakeRecord = HapticFeedbackManager.triggerWakeWordFeedback(
            context = context,
            wakePhrase = "Hey Gemini"
        )
        assertNotNull(wakeRecord)
        assertTrue(wakeRecord!!.triggerLabel.contains("Hey Gemini"))

        // Vivid mode cycles random color + pattern automatically on each voice & UI trigger
        HapticLightPreferenceRepository.setVividModeEnabled(context, true)
        val observedPairs = mutableSetOf<Pair<String, String>>()
        repeat(6) {
            clockNow += 500L
            val r = HapticFeedbackManager.triggerLivePreview(
                context = context,
                triggerLabel = "Vivid Step $it"
            )
            assertNotNull(r)
            assertTrue(r!!.vividCycled)
            observedPairs += (r.lightColorId to r.patternId)
        }
        assertTrue("Expected Vivid mode to cycle across multiple color/pattern pairs", observedPairs.size >= 2)
    }

    @Test
    fun hapticManagerScreen_slidersFadeOutWhenToggledOff_andBackInWhenActivated() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    HapticManagerScreen(
                        knownWakeWords = listOf("Hey Gemini", "Okay Gemini"),
                        onBack = {},
                        onOpenGeneralElements = {}
                    )
                }
            }
            composeTestRule.waitForIdle()

            // Scroll to Vibration Controls and verify Intensity slider is shown initially
            composeTestRule.onNodeWithTag("haptic_manager_scroll_list")
                .performScrollToNode(hasTestTag("haptic_intensity_slider"))
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("haptic_intensity_slider").assertIsDisplayed()
            composeTestRule.onNodeWithTag("haptic_intensity_toggle_switch").assertHeightIsAtLeast(48.dp)

            // Toggle Intensity slider OFF -> gracefully fades out and disappears
            composeTestRule.onNodeWithTag("haptic_intensity_toggle_switch").performClick()
            composeTestRule.waitForIdle()
            assertFalse(HapticLightPreferenceRepository.configState.value.vibrationIntensityEnabled)
            assertTrue(
                composeTestRule.onAllNodesWithTag("haptic_intensity_slider")
                    .fetchSemanticsNodes().isEmpty()
            )

            // Toggle Intensity slider back ON -> fades back in
            composeTestRule.onNodeWithTag("haptic_intensity_toggle_switch").performClick()
            composeTestRule.waitForIdle()
            assertTrue(HapticLightPreferenceRepository.configState.value.vibrationIntensityEnabled)
            composeTestRule.onNodeWithTag("haptic_intensity_slider").assertIsDisplayed()

            // Scroll to Light Controls and test Brightness slider toggle fade-out / fade-in
            composeTestRule.onNodeWithTag("haptic_manager_scroll_list")
                .performScrollToNode(hasTestTag("haptic_brightness_slider"))
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("haptic_brightness_slider").assertIsDisplayed()

            composeTestRule.onNodeWithTag("haptic_brightness_toggle_switch").performClick()
            composeTestRule.waitForIdle()
            assertFalse(HapticLightPreferenceRepository.configState.value.lightBrightnessEnabled)
            assertTrue(
                composeTestRule.onAllNodesWithTag("haptic_brightness_slider")
                    .fetchSemanticsNodes().isEmpty()
            )

            composeTestRule.onNodeWithTag("haptic_brightness_toggle_switch").performClick()
            composeTestRule.waitForIdle()
            assertTrue(HapticLightPreferenceRepository.configState.value.lightBrightnessEnabled)
            composeTestRule.onNodeWithTag("haptic_brightness_slider").assertIsDisplayed()
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun generalHapticElementsScreen_togglesLightBordersAndElements() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    GeneralHapticElementsScreen(
                        knownWakeWords = listOf("Hey Gemini", "Workbench"),
                        onBack = {}
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("general_haptic_light_borders_card").assertIsDisplayed()
            composeTestRule.onNodeWithTag("light_borders_master_switch").assertHeightIsAtLeast(48.dp)

            // Disable CHAT_COMPOSER light border target
            composeTestRule.onNodeWithTag("light_border_target_${LightBorderSurfaceTarget.CHAT_COMPOSER.id}")
                .performClick()
            composeTestRule.waitForIdle()
            assertFalse(
                HapticLightPreferenceRepository.configState.value
                    .isLightBorderActiveFor(LightBorderSurfaceTarget.CHAT_COMPOSER)
            )

            // Re-enable CHAT_COMPOSER light border target
            composeTestRule.onNodeWithTag("light_border_target_${LightBorderSurfaceTarget.CHAT_COMPOSER.id}")
                .performClick()
            composeTestRule.waitForIdle()
            assertTrue(
                HapticLightPreferenceRepository.configState.value
                    .isLightBorderActiveFor(LightBorderSurfaceTarget.CHAT_COMPOSER)
            )

            // Scroll to Theme Switch element card and toggle it off
            composeTestRule.onNodeWithTag("general_haptic_elements_list")
                .performScrollToNode(hasTestTag("general_element_switch_${GeneralHapticElement.THEME_SWITCH.id}"))
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("general_element_switch_${GeneralHapticElement.THEME_SWITCH.id}")
                .performClick()
            composeTestRule.waitForIdle()
            assertFalse(
                HapticLightPreferenceRepository.configState.value
                    .isGeneralElementEnabled(GeneralHapticElement.THEME_SWITCH)
            )
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun gemiLightBorder_zeroLayoutShift_acrossEnabledColorsBrightnessAndVoicePulseStates() {
        val baseOff = HapticLightConfig(
            lightEnabled = true,
            lightBordersMasterEnabled = false
        )
        val cyanLow = HapticLightConfig(
            lightEnabled = true,
            lightBordersMasterEnabled = true,
            selectedLightColorId = LightColorChoice.ELECTRIC_CYAN.id,
            lightBrightness = 0.30f,
            lightBorderPulseOnVoice = true
        )
        val amberBrightVivid = HapticLightConfig(
            lightEnabled = true,
            lightBordersMasterEnabled = true,
            vividModeEnabled = true,
            activeVividColorId = LightColorChoice.SOLAR_AMBER.id,
            lightBrightness = 0.95f,
            lightBorderPulseOnVoice = true
        )

        var currentConfig by mutableStateOf(baseOff)
        var currentVoiceState by mutableStateOf(VoiceActivityState.IDLE)

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(64.dp)
                                .gemiLightBorder(
                                    surfaceTarget = LightBorderSurfaceTarget.CHAT_COMPOSER,
                                    cornerRadius = 16.dp,
                                    configOverride = currentConfig,
                                    voiceStateOverride = currentVoiceState
                                )
                                .testTag("test_composer_border_box")
                        ) {
                            Box(modifier = Modifier.padding(12.dp)) {
                                Text("Composer")
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(24.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .gemiLightBorder(
                                    surfaceTarget = LightBorderSurfaceTarget.STATUS_PILLS,
                                    cornerRadius = 24.dp,
                                    configOverride = currentConfig,
                                    voiceStateOverride = currentVoiceState
                                )
                                .testTag("test_pill_border_box")
                        ) {
                            Box(modifier = Modifier.padding(8.dp)) {
                                Text("Status Pill")
                            }
                        }
                    }
                }
            }
            composeTestRule.waitForIdle()

            val composerBaseline = composeTestRule.onNodeWithTag("test_composer_border_box")
                .fetchSemanticsNode().boundsInRoot
            val pillBaseline = composeTestRule.onNodeWithTag("test_pill_border_box")
                .fetchSemanticsNode().boundsInRoot

            composeTestRule.onNodeWithTag("test_composer_border_box").assert(
                SemanticsMatcher.expectValue(GemiLightBorderActiveKey, false)
                    .and(SemanticsMatcher.expectValue(GemiLightBorderPulsingKey, false))
            )

            // Transition 1: Enable Light Borders (Electric Cyan, 0.30f brightness, IDLE)
            currentConfig = cyanLow
            currentVoiceState = VoiceActivityState.IDLE
            composeTestRule.waitForIdle()

            val composerCyan = composeTestRule.onNodeWithTag("test_composer_border_box")
                .fetchSemanticsNode().boundsInRoot
            val pillCyan = composeTestRule.onNodeWithTag("test_pill_border_box")
                .fetchSemanticsNode().boundsInRoot
            assertEquals("Zero layout shift when enabling border", composerBaseline, composerCyan)
            assertEquals("Zero layout shift on status pill", pillBaseline, pillCyan)

            composeTestRule.onNodeWithTag("test_composer_border_box").assert(
                SemanticsMatcher.expectValue(GemiLightBorderActiveKey, true)
                    .and(SemanticsMatcher.expectValue(GemiLightBorderColorHexKey, LightColorChoice.ELECTRIC_CYAN.colorHex))
                    .and(SemanticsMatcher.expectValue(GemiLightBorderBrightnessKey, 0.30f))
                    .and(SemanticsMatcher.expectValue(GemiLightBorderPulsingKey, false))
            )

            // Transition 2: Vivid Solar Amber + high brightness + LISTENING pulsing
            currentConfig = amberBrightVivid
            currentVoiceState = VoiceActivityState.LISTENING
            composeTestRule.waitForIdle()

            val composerPulse = composeTestRule.onNodeWithTag("test_composer_border_box")
                .fetchSemanticsNode().boundsInRoot
            val pillPulse = composeTestRule.onNodeWithTag("test_pill_border_box")
                .fetchSemanticsNode().boundsInRoot
            assertEquals("Zero layout shift during Vivid + LISTENING pulse", composerBaseline, composerPulse)
            assertEquals("Zero layout shift on status pill during LISTENING pulse", pillBaseline, pillPulse)

            composeTestRule.onNodeWithTag("test_composer_border_box").assert(
                SemanticsMatcher.expectValue(GemiLightBorderActiveKey, true)
                    .and(SemanticsMatcher.expectValue(GemiLightBorderColorHexKey, LightColorChoice.SOLAR_AMBER.colorHex))
                    .and(SemanticsMatcher.expectValue(GemiLightBorderBrightnessKey, 0.95f))
                    .and(SemanticsMatcher.expectValue(GemiLightBorderPulsingKey, true))
            )

            // Transition 3: DICTATING keeps pulsing active without shifting bounds
            currentVoiceState = VoiceActivityState.DICTATING
            composeTestRule.waitForIdle()
            val composerDictating = composeTestRule.onNodeWithTag("test_composer_border_box")
                .fetchSemanticsNode().boundsInRoot
            assertEquals("Zero layout shift during DICTATING pulse", composerBaseline, composerDictating)
            composeTestRule.onNodeWithTag("test_composer_border_box").assert(
                SemanticsMatcher.expectValue(GemiLightBorderPulsingKey, true)
            )
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
