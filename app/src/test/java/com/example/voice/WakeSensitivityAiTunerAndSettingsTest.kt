package com.example.voice

import android.content.Context
import android.os.Bundle
import android.os.Looper
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ChatSession
import com.example.profile.AcousticProfileSlot
import com.example.profile.AcousticProfileVaultManager
import com.example.profile.HardwareTargetKey
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.WakeWordSettingsScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.WakeWordDataStoreManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class WakeSensitivityAiTunerAndSettingsTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        WakeSensitivityAiTuner.resetForTest()
        WakeNearMissDiagnosticsRegistry.clear()
        com.example.util.RoomFirestoreSyncStatusMonitor.resetForTest()
        AppSettingsManager.ensureInitialized(context)
        AppSettingsManager.setAmbientNoiseFloorOffsetDb(context, 0f)
        AcousticProfileVaultManager.ensureInitialized(context)
        AcousticProfileVaultManager.selectAcousticSlot(context, AcousticProfileSlot.GENERAL)
        WakeWordDataStoreManager.saveWakeSensitivityConfig(
            context = context,
            config = WakeSensitivityConfig(),
            isDeveloperSlotActive = false
        )
        Unit
    }

    @After
    fun tearDown() = runBlocking {
        WakeSensitivityAiTuner.resetForTest()
        WakeNearMissDiagnosticsRegistry.clear()
        com.example.util.RoomFirestoreSyncStatusMonitor.resetForTest()
        AcousticProfileVaultManager.selectAcousticSlot(context, AcousticProfileSlot.GENERAL)
        WakeWordDataStoreManager.saveWakeSensitivityConfig(
            context = context,
            config = WakeSensitivityConfig(),
            isDeveloperSlotActive = false
        )
        Unit
    }

    @Test
    fun wakeSensitivityConfig_resolvesManual_aiBias_andDeveloperOverrideModes() {
        val manual = WakeSensitivityConfig(
            aiAutoEnabled = false,
            manualThreshold = 0.66f,
            lastWorkingCalibratedThreshold = 0.85f,
            aiBiasOffset = 0.10f
        )
        assertEquals(SensitivityControlMode.MANUAL, manual.resolveControlMode(isDeveloperSlotActive = false))
        assertEquals(0.66f, manual.resolveEffectiveThreshold(isDeveloperSlotActive = false), 0.001f)

        val aiBias = WakeSensitivityConfig(
            aiAutoEnabled = true,
            manualThreshold = 0.66f,
            aiTargetThreshold = 0.84f,
            lastWorkingCalibratedThreshold = 0.84f,
            aiBiasOffset = -0.09f
        )
        assertEquals(SensitivityControlMode.AI_AUTO_BIAS, aiBias.resolveControlMode(isDeveloperSlotActive = false))
        assertEquals(0.75f, aiBias.resolveEffectiveThreshold(isDeveloperSlotActive = false), 0.001f)

        // Developer slot always resolves direct manual override
        assertEquals(SensitivityControlMode.DEVELOPER_OVERRIDE, aiBias.resolveControlMode(isDeveloperSlotActive = true))
        assertEquals(0.66f, aiBias.resolveEffectiveThreshold(isDeveloperSlotActive = true), 0.001f)
    }

    @Test
    fun hybridAiTuner_combinesOnDeviceRulesWithGeminiAndBoundsOutput() = runTest {
        val noisyDigest = WakeSensitivityTelemetryDigest(
            hardwareTarget = HardwareTargetKey.SAMSUNG_SM_N981U,
            manufacturerAndModel = "samsung SM-N981U",
            activeAcousticSlot = AcousticProfileSlot.AUTO_NOISY,
            rollingAmbientP20EqDb = 58.0f,
            currentThreshold = 0.78f,
            lastWorkingCalibratedThreshold = 0.78f,
            nearMissCount = 0,
            rejectedCount = 5,
            matchedCount = 2,
            belowVadCount = 0,
            recentRecognitionErrorCount = 0,
            activeAudioRoute = "SPEAKER",
            isNetworkAvailable = true
        )
        val ruleRec = WakeSensitivityAiTuner.computeOnDeviceRuleRecommendation(noisyDigest)
        assertTrue("Noisy SM-N981U with rejections should push threshold >= 0.88f", ruleRec.recommendedThreshold >= 0.88f)

        // Test Gemini recommendation far outside ±0.12f safety guard is clamped around rule baseline
        WakeSensitivityAiTuner.configureForTest(
            inferenceOverride = {
                WakeSensitivityAiTuner.parseStructuredJson(
                    """
                    {
                      "recommendedThresholdPercent": 52,
                      "balanceProfile": "RESPONSIVE",
                      "reasoningSummary": "Forced aggressive lower test suggestion."
                    }
                    """.trimIndent()
                )
            },
            networkAvailableOverride = true
        )
        val outcome = WakeSensitivityAiTuner.tuneSensitivity(noisyDigest)
        assertTrue(outcome is AiTuningOutcome.Success)
        val success = outcome as AiTuningOutcome.Success
        val expectedMinBound = (ruleRec.recommendedThreshold - WakeSensitivityAiTuner.MAX_GEMINI_DELTA_FROM_RULES)
            .coerceAtLeast(WakeSensitivityAiTuner.MIN_SENSITIVITY)
        assertEquals(expectedMinBound, success.recommendedThreshold, 0.015f)

        // Quiet Lenovo IdeaTab Gen 2 digest with near-misses shifts toward higher responsiveness
        val quietTabletDigest = noisyDigest.copy(
            hardwareTarget = HardwareTargetKey.LENOVO_TB336FU,
            manufacturerAndModel = "Lenovo TB336FU",
            activeAcousticSlot = AcousticProfileSlot.AUTO_QUIET,
            rollingAmbientP20EqDb = 29.0f,
            nearMissCount = 4,
            belowVadCount = 2,
            rejectedCount = 0
        )
        val tabletRule = WakeSensitivityAiTuner.computeOnDeviceRuleRecommendation(quietTabletDigest)
        assertTrue("Quiet IdeaTab Gen 2 with near-misses should lower threshold <= 0.66f", tabletRule.recommendedThreshold <= 0.66f)
    }

    @Test
    fun hybridAiTuner_holdsLastWorkingCalibratedThresholdWhenOfflineOrError() = runTest {
        val digest = WakeSensitivityTelemetryDigest(
            hardwareTarget = HardwareTargetKey.SAMSUNG_SM_N981U,
            manufacturerAndModel = "samsung SM-N981U",
            activeAcousticSlot = AcousticProfileSlot.GENERAL,
            rollingAmbientP20EqDb = 44.0f,
            currentThreshold = 0.81f,
            lastWorkingCalibratedThreshold = 0.83f,
            nearMissCount = 1,
            rejectedCount = 2,
            matchedCount = 4,
            belowVadCount = 0,
            recentRecognitionErrorCount = 0,
            activeAudioRoute = "BLUETOOTH_SCO",
            isNetworkAvailable = false
        )

        val offlineOutcome = WakeSensitivityAiTuner.tuneSensitivity(digest)
        assertTrue(offlineOutcome is AiTuningOutcome.HeldLastKnownGood)
        val heldOffline = offlineOutcome as AiTuningOutcome.HeldLastKnownGood
        assertEquals(AiTuningStatus.OFFLINE_HELD, heldOffline.status)
        assertEquals(0.83f, heldOffline.heldThreshold, 0.001f)

        WakeSensitivityAiTuner.configureForTest(
            inferenceOverride = { error("Simulated Gemini outage") },
            networkAvailableOverride = true
        )
        val errorOutcome = WakeSensitivityAiTuner.tuneSensitivity(digest.copy(isNetworkAvailable = true))
        assertTrue(errorOutcome is AiTuningOutcome.HeldLastKnownGood)
        val heldError = errorOutcome as AiTuningOutcome.HeldLastKnownGood
        assertEquals(AiTuningStatus.ERROR_HELD, heldError.status)
        assertEquals(0.83f, heldError.heldThreshold, 0.001f)
    }

    @Test
    fun dataStoreManager_handlesAiAutoBiasAndDeveloperOverrideLifecycle() = runBlocking {
        WakeSensitivityAiTuner.configureForTest(
            inferenceOverride = {
                AiSensitivityRecommendation(
                    recommendedThreshold = 0.82f,
                    balanceProfile = "BALANCED",
                    reasoningSummary = "Balanced against room noise."
                )
            },
            networkAvailableOverride = true
        )

        val enabledConfig = WakeWordDataStoreManager.setAiAutoSensitivityEnabled(
            context = context,
            enabled = true,
            runCalibrationNow = true
        )
        assertTrue(enabledConfig.aiAutoEnabled)
        assertEquals(AiTuningStatus.AI_APPLIED, enabledConfig.tuningStatus)
        assertEquals(0.82f, enabledConfig.lastWorkingCalibratedThreshold, 0.001f)

        // Standard slot slider adjusts bias offset without disabling AI auto-adjust
        val biasedConfig = WakeWordDataStoreManager.applySensitivitySliderChange(
            context = context,
            sliderValue = -0.07f,
            isDeveloperSlotActive = false
        )
        assertTrue(biasedConfig.aiAutoEnabled)
        assertEquals(-0.07f, biasedConfig.aiBiasOffset, 0.001f)
        assertEquals(0.75f, biasedConfig.resolveEffectiveThreshold(isDeveloperSlotActive = false), 0.001f)

        // Developer slot slider overrides AI and turns AI auto-adjust OFF
        val devOverridden = WakeWordDataStoreManager.applySensitivitySliderChange(
            context = context,
            sliderValue = 0.64f,
            isDeveloperSlotActive = true
        )
        assertFalse(devOverridden.aiAutoEnabled)
        assertEquals(0.64f, devOverridden.manualThreshold, 0.001f)
        assertEquals(0.64f, devOverridden.resolveEffectiveThreshold(isDeveloperSlotActive = true), 0.001f)
        assertEquals(
            0.64f,
            AcousticProfileVaultManager.activeVault.value.developerSlot.wakeSensitivity,
            0.001f
        )
    }

    @Test
    fun speechRecognitionCoordinator_wiresSensitivityToVadGateAndSttConfidenceFiltering() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(testDispatcher)
        var currentSensitivity = 0.78f
        val dispatchedTranscripts = mutableListOf<String>()
        val partialTranscripts = mutableListOf<String>()

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            mainDispatcher = testDispatcher,
            isContinuousModeEnabled = { true },
            sensitivityThresholdProvider = { currentSensitivity },
            onPartialTranscripts = { partials ->
                partialTranscripts.addAll(partials)
            },
            onFinalTranscripts = { matches ->
                dispatchedTranscripts.addAll(matches)
                true
            }
        )

        // Baseline 0.78f + 0dB preserves exact 1.5f VAD gate invariant
        assertEquals(1.5f, coordinator.resolveActiveVadRmsGate(), 0.01f)
        assertTrue(coordinator.isActiveVadSpeechAboveNoiseFloor(3.0f))

        // Raising sensitivity to 0.96f raises VAD gate and rejects low-confidence background chatter
        currentSensitivity = 0.96f
        val strictGate = coordinator.resolveActiveVadRmsGate()
        assertTrue("Strict sensitivity must raise VAD gate above 1.5f", strictGate > 2.2f)
        assertFalse("Low RMS 1.8f must be rejected under strict gate", coordinator.isActiveVadSpeechAboveNoiseFloor(1.8f))

        val lowConfidenceBundle = Bundle().apply {
            putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("hello there"))
            putFloatArray(SpeechRecognizer.CONFIDENCE_SCORES, floatArrayOf(0.55f))
        }
        coordinator.recognitionListener.onResults(lowConfidenceBundle)
        assertTrue(
            "Low-confidence (0.55) passive speech must be rejected under strict sensitivity (0.96)",
            dispatchedTranscripts.isEmpty()
        )
        assertTrue(
            "Rejected low-confidence utterance should be recorded in WakeNearMissDiagnosticsRegistry",
            WakeNearMissDiagnosticsRegistry.entriesFlow.value.any { it.outcome == WakeEvaluationOutcome.REJECTED }
        )

        // Lowering sensitivity to 0.56f lowers STT confidence requirement and accepts 0.55f score
        currentSensitivity = 0.56f
        coordinator.recognitionListener.onResults(lowConfidenceBundle)
        assertEquals(listOf("hello there"), dispatchedTranscripts)

        // Active in-chat dictation is never blocked by passive confidence filtering even at strict sensitivity
        partialTranscripts.clear()
        currentSensitivity = 0.98f
        coordinator.setInChatDictationMode(true)
        coordinator.recognitionListener.onResults(lowConfidenceBundle)
        assertEquals(listOf("hello there"), partialTranscripts)

        coordinator.setInChatDictationMode(false, forceClearWakeLatch = true)
        coordinator.destroy()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
    fun note20_5g_generalAndWakeSettings_syncAiToggleBiasAndDeveloperOverride() {
        verifySharedSettingsUiAcrossScreens(deviceLabel = "Galaxy Note 20 5G")
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-xhdpi")
    fun ideaTabGen2_generalAndWakeSettings_syncAiToggleBiasAndDeveloperOverride() {
        verifySharedSettingsUiAcrossScreens(deviceLabel = "Lenovo IdeaTab Gen 2")
    }

    private fun verifySharedSettingsUiAcrossScreens(deviceLabel: String) {
        WakeSensitivityAiTuner.configureForTest(
            inferenceOverride = {
                AiSensitivityRecommendation(
                    recommendedThreshold = 0.82f,
                    balanceProfile = "STRICT_GUARD",
                    reasoningSummary = "$deviceLabel room tuning complete."
                )
            },
            networkAvailableOverride = true
        )

        val sampleChats = listOf(
            ChatSession(id = 1L, title = "Workbench", wakeWord = "Gemi", isDefaultWakeChat = true)
        )

        // 1. Mount General SettingsScreen and scroll to Wake Gateway card
        val generalController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val generalActivity = generalController.get()
        generalActivity.setContent {
            val cfg by WakeWordDataStoreManager.wakeSensitivityConfigState.collectAsState()
            GeminiWakeTheme {
                SettingsScreen(
                    chats = sampleChats,
                    configuredWakeWords = emptyList(),
                    wakeWordSensitivity = cfg.resolveEffectiveThreshold(
                        AcousticProfileVaultManager.activeVault.value.activeSlot == AcousticProfileSlot.DEVELOPER
                    ),
                    isListening = false,
                    isHandsFreeActive = true,
                    onBack = {},
                    onSetWakeWordSensitivity = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_lazy_column")
            .performScrollToKey("settings_wake_word_gateway_item")
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("general_ai_auto_switch")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsOff()
            .performClick()

        composeTestRule.waitUntil(timeoutMillis = 10_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            WakeWordDataStoreManager.wakeSensitivityConfigState.value.tuningStatus == AiTuningStatus.AI_APPLIED &&
                composeTestRule.onAllNodesWithTag("general_bias_equation_text").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("general_ai_auto_switch").assertIsOn()
        composeTestRule.onNodeWithTag("general_bias_equation_text").assertTextContains("82%", substring = true)

        // Adjust bias slider via Compose semantics in AI Auto mode -> sets bias offset (-0.08)
        composeTestRule.onNodeWithTag("settings_unified_wake_sensitivity_slider_container")
            .assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("settings_unified_wake_sensitivity_slider")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.SetProgress) { action ->
                action(-0.08f)
            }
        composeTestRule.waitUntil(timeoutMillis = 10_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            WakeWordDataStoreManager.wakeSensitivityConfigState.value.aiBiasOffset < -0.01f
        }
        composeTestRule.onNodeWithTag("settings_wake_gateway_sensitivity_badge")
            .assertTextContains("74%", substring = true)

        Shadows.shadowOf(Looper.getMainLooper()).idle()
        generalController.pause().stop().destroy()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        // 2. Mount WakeWordSettingsScreen and confirm synchronized AI state, then switch to Developer override
        val wakeController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val wakeActivity = wakeController.get()
        wakeActivity.setContent {
            val cfg by WakeWordDataStoreManager.wakeSensitivityConfigState.collectAsState()
            GeminiWakeTheme {
                WakeWordSettingsScreen(
                    chats = sampleChats,
                    configuredWakeWords = emptyList(),
                    wakeWordSensitivity = cfg.resolveEffectiveThreshold(
                        AcousticProfileVaultManager.activeVault.value.activeSlot == AcousticProfileSlot.DEVELOPER
                    ),
                    isListening = false,
                    isHandsFreeActive = true,
                    onBack = {},
                    onSetWakeWordSensitivity = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("wake_word_settings_lazy_column")
            .performScrollToKey("wake_settings_sensitivity_card")
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("wake_ai_auto_switch")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsOn()
        composeTestRule.onNodeWithTag("settings_global_sensitivity_value_text")
            .assertTextContains("74%", substring = true)

        // Switch Acoustic Vault to DEVELOPER slot -> moving slider overrides AI & turns auto-adjust OFF
        AcousticProfileVaultManager.selectAcousticSlot(context, AcousticProfileSlot.DEVELOPER)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("wake_mode_badge").assertTextContains("Developer Override", substring = true)

        composeTestRule.onNodeWithTag("settings_global_sensitivity_slider_container")
            .assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("settings_global_sensitivity_slider")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.SetProgress) { action ->
                action(0.62f)
            }
        composeTestRule.waitUntil(timeoutMillis = 10_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            !WakeWordDataStoreManager.wakeSensitivityConfigState.value.aiAutoEnabled
        }
        composeTestRule.onNodeWithTag("wake_ai_auto_switch").assertIsOff()
        composeTestRule.onNodeWithTag("settings_global_sensitivity_value_text")
            .assertTextContains("62%", substring = true)

        Shadows.shadowOf(Looper.getMainLooper()).idle()
        wakeController.pause().stop().destroy()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }
}
