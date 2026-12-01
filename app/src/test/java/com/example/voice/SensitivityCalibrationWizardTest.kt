package com.example.voice

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ChatSession
import com.example.profile.AcousticProfileSlot
import com.example.profile.AcousticProfileVaultManager
import com.example.profile.HardwareTargetKey
import com.example.profile.MicHardwareMutex
import com.example.ui.components.SensitivityCalibrationWizardDialog
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.WakeWordDataStoreManager
import kotlinx.coroutines.runBlocking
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
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class SensitivityCalibrationWizardTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        MicHardwareMutex.releaseSafely()
        SensitivityCalibrationWizardEngine.resetForTest()
        WakeSensitivityAiTuner.resetForTest()
        AppSettingsManager.ensureInitialized(context)
        AcousticProfileVaultManager.ensureInitialized(context)
        AcousticProfileVaultManager.selectAcousticSlot(context, AcousticProfileSlot.GENERAL)
        WakeWordDataStoreManager.saveWakeSensitivityConfig(
            context = context,
            config = WakeSensitivityConfig(),
            isDeveloperSlotActive = false
        )
        WakeWordDataStoreManager.resetSensitivityWizardForTest(context)
        Unit
    }

    @After
    fun tearDown() = runBlocking {
        MicHardwareMutex.releaseSafely()
        SensitivityCalibrationWizardEngine.resetForTest()
        WakeSensitivityAiTuner.resetForTest()
        com.example.util.RoomFirestoreSyncStatusMonitor.resetForTest()
        AcousticProfileVaultManager.selectAcousticSlot(context, AcousticProfileSlot.GENERAL)
        WakeWordDataStoreManager.saveWakeSensitivityConfig(
            context = context,
            config = WakeSensitivityConfig(),
            isDeveloperSlotActive = false
        )
        WakeWordDataStoreManager.resetSensitivityWizardForTest(context)
        Unit
    }

    @Test
    fun wizardEngine_runsQuietAndNoisyTests_populatesAiBaselineAndBias_andReleasesMutex() {
        SensitivityCalibrationWizardEngine.configureForTest(
            sampleProvider = { step ->
                if (step == SensitivityWizardStep.QUIET_TEST) -64.0f else -31.0f
            },
            tickDelayMs = 2L
        )
        WakeSensitivityAiTuner.configureForTest(
            inferenceOverride = {
                AiSensitivityRecommendation(
                    recommendedThreshold = 0.80f,
                    balanceProfile = "BALANCED",
                    reasoningSummary = "Quiet -64 dBFS & noisy -31 dBFS baseline calibrated."
                )
            },
            networkAvailableOverride = true
        )

        val initialState = WakeWordDataStoreManager.refreshSensitivityWizardPersistedStateSync(context)
        assertTrue(initialState.shouldAutoLaunchAtInstall)
        assertTrue(initialState.shouldShowUnconfiguredCard)

        SensitivityCalibrationWizardEngine.openWizard(context)
        assertEquals(SensitivityWizardStep.INTRO, SensitivityCalibrationWizardEngine.wizardState.value.currentStep)

        SensitivityCalibrationWizardEngine.advanceFromIntro(context, autoStartQuietTest = true)
        waitUntilCondition {
            SensitivityCalibrationWizardEngine.wizardState.value.currentStep == SensitivityWizardStep.NOISY_TEST
        }
        assertFalse(
            "MicHardwareMutex must be unlocked immediately after quiet countdown finishes",
            MicHardwareMutex.isLocked()
        )

        SensitivityCalibrationWizardEngine.startCurrentStepCountdown(context)
        waitUntilCondition {
            SensitivityCalibrationWizardEngine.wizardState.value.currentStep == SensitivityWizardStep.COMPLETE
        }
        assertFalse(
            "MicHardwareMutex must be unlocked immediately after noisy countdown finishes",
            MicHardwareMutex.isLocked()
        )

        val wizardState = SensitivityCalibrationWizardEngine.wizardState.value
        assertEquals(0.80f, wizardState.computedBaselineThreshold, 0.001f)
        assertTrue(
            "Noisy room baseline (-31 dBFS) should produce positive protective bias offset",
            wizardState.computedBiasOffset > 0f
        )

        val persistedConfig = WakeWordDataStoreManager.wakeSensitivityConfigState.value
        assertTrue(persistedConfig.aiAutoEnabled)
        assertEquals(0.80f, persistedConfig.aiTargetThreshold, 0.001f)
        assertEquals(wizardState.computedBiasOffset, persistedConfig.aiBiasOffset, 0.001f)

        val persistedWizard = WakeWordDataStoreManager.refreshSensitivityWizardPersistedStateSync(context)
        assertTrue(persistedWizard.hasCompletedWizard)
        assertFalse(persistedWizard.shouldAutoLaunchAtInstall)
        assertFalse(persistedWizard.shouldShowUnconfiguredCard)
        assertEquals(-64.0f, persistedWizard.quietFloorDbfs, 0.5f)
        assertEquals(-31.0f, persistedWizard.noisyFloorDbfs, 0.5f)
    }

    @Test
    fun wizardEngine_skipAndCancelAndClose_releaseMicHardwareMutexUnconditionally() {
        SensitivityCalibrationWizardEngine.configureForTest(
            sampleProvider = { -58.0f },
            tickDelayMs = 40L
        )
        WakeSensitivityAiTuner.configureForTest(
            inferenceOverride = {
                AiSensitivityRecommendation(
                    recommendedThreshold = 0.76f,
                    balanceProfile = "BALANCED",
                    reasoningSummary = "Skipped test fallback baseline."
                )
            },
            networkAvailableOverride = true
        )

        SensitivityCalibrationWizardEngine.openWizard(context, startImmediately = true)
        SensitivityCalibrationWizardEngine.startCurrentStepCountdown(context)
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(10, TimeUnit.MILLISECONDS)

        // Skip active Quiet step -> must cancel job, release mutex, move to NOISY_TEST
        SensitivityCalibrationWizardEngine.skipCurrentStep(context)
        assertFalse(MicHardwareMutex.isLocked())
        assertEquals(SensitivityWizardStep.NOISY_TEST, SensitivityCalibrationWizardEngine.wizardState.value.currentStep)
        assertTrue(SensitivityCalibrationWizardEngine.wizardState.value.quietSkipped)

        // Start Noisy countdown then immediately cancelAndClose -> must unlock mutex & reset to IDLE
        SensitivityCalibrationWizardEngine.startCurrentStepCountdown(context)
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(10, TimeUnit.MILLISECONDS)
        SensitivityCalibrationWizardEngine.cancelAndClose()
        assertFalse(MicHardwareMutex.isLocked())
        assertEquals(SensitivityWizardStep.IDLE, SensitivityCalibrationWizardEngine.wizardState.value.currentStep)
        assertFalse(SensitivityCalibrationWizardEngine.wizardState.value.isDialogOpen)

        // Now skip both Quiet and Noisy cleanly to COMPLETE
        SensitivityCalibrationWizardEngine.openWizard(context, startImmediately = true)
        SensitivityCalibrationWizardEngine.skipCurrentStep(context)
        SensitivityCalibrationWizardEngine.skipCurrentStep(context)
        waitUntilCondition {
            SensitivityCalibrationWizardEngine.wizardState.value.currentStep == SensitivityWizardStep.COMPLETE
        }
        assertFalse(MicHardwareMutex.isLocked())
        assertTrue(SensitivityCalibrationWizardEngine.wizardState.value.quietSkipped)
        assertTrue(SensitivityCalibrationWizardEngine.wizardState.value.noisySkipped)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
    fun note20_5g_homeCardDismiss_settingsRetrigger_andWizardSkipFlow() {
        SensitivityCalibrationWizardEngine.configureForTest(
            sampleProvider = { -61.0f },
            tickDelayMs = 15L
        )
        WakeSensitivityAiTuner.configureForTest(
            inferenceOverride = {
                AiSensitivityRecommendation(
                    recommendedThreshold = 0.78f,
                    balanceProfile = "BALANCED",
                    reasoningSummary = "Note 20 5G quiet & noisy baseline saved."
                )
            },
            networkAvailableOverride = true
        )

        val chats = listOf(ChatSession(id = 1L, title = "Gemi Bench", wakeWord = "Gemi", isDefaultWakeChat = true))

        // 1. HomeScreen displays dismissible unconfigured card and dismisses cleanly
        val homeController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        homeController.get().setContent {
            GeminiWakeTheme {
                HomeScreen(
                    chats = chats,
                    isListening = false,
                    audioRmsDb = -60f,
                    statusMessage = "Ready",
                    lastHeardText = "",
                    onToggleListening = {},
                    onSelectChat = {},
                    onCreateChat = {},
                    onEditChat = {},
                    onDeleteChat = {},
                    onSetDefaultWakeChat = {},
                    onOpenWakeSettings = {},
                    onOpenImportDialog = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("home_sensitivity_wizard_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("home_sensitivity_wizard_dismiss_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeTestRule.waitUntil(timeoutMillis = 8_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(15, TimeUnit.MILLISECONDS)
            !WakeWordDataStoreManager.refreshSensitivityWizardPersistedStateSync(context).shouldShowUnconfiguredCard &&
                composeTestRule.onAllNodesWithTag("home_sensitivity_wizard_card").fetchSemanticsNodes().isEmpty()
        }

        homeController.pause().stop().destroy()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        // 2. SettingsScreen permanent "Run AI Calibration Wizard" button re-triggers wizard & completes via Skip
        val settingsController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        settingsController.get().setContent {
            val cfg by WakeWordDataStoreManager.wakeSensitivityConfigState.collectAsState()
            val wizardState by SensitivityCalibrationWizardEngine.wizardState.collectAsState()
            GeminiWakeTheme {
                SettingsScreen(
                    chats = chats,
                    configuredWakeWords = emptyList(),
                    wakeWordSensitivity = cfg.resolveEffectiveThreshold(false),
                    isListening = false,
                    isHandsFreeActive = true,
                    onBack = {},
                    onSetWakeWordSensitivity = {}
                )
                SensitivityCalibrationWizardDialog(
                    state = wizardState,
                    onBeginFromIntro = { SensitivityCalibrationWizardEngine.advanceFromIntro(context) },
                    onStartStepCountdown = { SensitivityCalibrationWizardEngine.startCurrentStepCountdown(context) },
                    onSkipStep = { SensitivityCalibrationWizardEngine.skipCurrentStep(context) },
                    onRerunWizard = { SensitivityCalibrationWizardEngine.openWizard(context, startImmediately = true) },
                    onDismissClose = { SensitivityCalibrationWizardEngine.cancelAndClose() }
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_lazy_column")
            .performScrollToKey("settings_wake_word_gateway_item")
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("general_run_calibration_wizard_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("sensitivity_wizard_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("sensitivity_wizard_begin_intro_button").performClick()

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("sensitivity_wizard_skip_button")
            .assertIsDisplayed()
            .performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("sensitivity_wizard_skip_button")
            .assertIsDisplayed()
            .performClick()

        composeTestRule.waitUntil(timeoutMillis = 8_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(15, TimeUnit.MILLISECONDS)
            composeTestRule.onAllNodesWithTag("sensitivity_wizard_result_summary").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("sensitivity_wizard_done_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()
        assertFalse(MicHardwareMutex.isLocked())

        settingsController.pause().stop().destroy()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-xhdpi")
    fun ideaTabGen2_tabletLayout_rendersMultiTileCompleteSummaryAndSettingsCard() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val tabletCompleteState = SensitivityCalibrationWizardState(
            isDialogOpen = true,
            currentStep = SensitivityWizardStep.COMPLETE,
            quietFloorDbfs = -66f,
            noisyFloorDbfs = -39f,
            computedBaselineThreshold = 0.72f,
            computedBiasOffset = -0.04f,
            computedEffectiveThreshold = 0.68f,
            computedAiStatus = AiTuningStatus.AI_APPLIED,
            aiReasoning = "Calibrated for IdeaTab Gen 2 multi-mic quiet study room.",
            hardwareTarget = HardwareTargetKey.LENOVO_TB336FU
        )

        controller.get().setContent {
            GeminiWakeTheme {
                SensitivityCalibrationWizardDialog(
                    state = tabletCompleteState,
                    onBeginFromIntro = {},
                    onStartStepCountdown = {},
                    onSkipStep = {},
                    onRerunWizard = {},
                    onDismissClose = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("sensitivity_wizard_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithText("Quiet Floor").assertIsDisplayed()
        composeTestRule.onNodeWithText("Noisy Floor").assertIsDisplayed()
        composeTestRule.onNodeWithText("AI Baseline").assertIsDisplayed()
        composeTestRule.onNodeWithText("Slider Bias").assertIsDisplayed()
        composeTestRule.onNodeWithTag("sensitivity_wizard_result_summary")
            .assertTextContains("IdeaTab", substring = true)

        controller.pause().stop().destroy()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun waitUntilCondition(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            if (predicate()) return
            Thread.sleep(10L)
        }
        assertTrue("Condition timed out after ${timeoutMs}ms", predicate())
    }
}
