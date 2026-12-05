package com.example

import android.Manifest
import android.app.Application
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ChatSession
import com.example.data.model.WakeWord
import com.example.profile.MicHardwareMutex
import com.example.ui.components.WakeWordTrainerWizardDialogHost
import com.example.ui.screens.WakeWordRecordingScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.WakeWordDataStoreManager
import com.example.voice.WakePhraseValidationEngine
import com.example.voice.WakePhraseValidationStatus
import com.example.voice.WakeWordCalibrationEngine
import com.example.voice.WakeWordStorageManager
import com.example.voice.WakeWordTrainerCoordinator
import com.example.voice.WakeWordTrainerStep
import kotlinx.coroutines.flow.flowOf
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
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class WakeWordTrainerWizardAndGuardsTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Shadows.shadowOf(context as Application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        WakeWordTrainerCoordinator.resetForTest()
        WakeWordTrainerCoordinator.purgeAllScratchDirectories(context)
        WakeWordDataStoreManager.clearTrainedWakeWordCalibrationMetaForTest()
        AppSettingsManager.resetCustomWakeWordPhrase(context)
        AppSettingsManager.setWakeWordSensitivityThreshold(context, 0.78f)
        AppSettingsManager.setAmbientNoiseFloorOffsetDb(context, 0f)
        WakeWordStorageManager(context).storageDir.deleteRecursively()
        MicHardwareMutex.releaseSafely()
    }

    @After
    fun tearDown() {
        WakeWordTrainerCoordinator.resetForTest()
        WakeWordTrainerCoordinator.purgeAllScratchDirectories(context)
        WakeWordDataStoreManager.clearTrainedWakeWordCalibrationMetaForTest()
        WakeWordStorageManager(context).storageDir.deleteRecursively()
        MicHardwareMutex.releaseSafely()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun generateModulatedSpeechPcm(
        durationMs: Long = 750L,
        peakAmplitude: Int = 11_000,
        freqHz: Double = 260.0,
        syllableBurstCount: Int = 2,
        sampleRate: Int = 16_000
    ): ByteArray {
        val totalSamples = ((durationMs * sampleRate) / 1000L).toInt().coerceAtLeast(32)
        val out = ByteArray(totalSamples * 2)
        for (i in 0 until totalSamples) {
            val tNorm = i.toDouble() / totalSamples.toDouble()
            val burstPhase = (tNorm * syllableBurstCount * PI)
            val envelope = kotlin.math.abs(sin(burstPhase)).coerceIn(0.05, 1.0)
            val raw = (sin(2.0 * PI * freqHz * i / sampleRate) * peakAmplitude * envelope).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[i * 2] = (raw and 0xFF).toByte()
            out[i * 2 + 1] = ((raw shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun generateQuietRoomPcm(durationMs: Long = 2000L, amplitude: Int = 18): ByteArray {
        return generateModulatedSpeechPcm(
            durationMs = durationMs,
            peakAmplitude = amplitude,
            freqHz = 120.0,
            syllableBurstCount = 1
        )
    }

    private fun generateClippedPcm(durationMs: Long = 600L): ByteArray {
        val sampleRate = 16_000
        val totalSamples = ((durationMs * sampleRate) / 1000L).toInt()
        val out = ByteArray(totalSamples * 2)
        for (i in 0 until totalSamples) {
            val sample = if (i % 2 == 0) 32_760 else -32_760
            out[i * 2] = (sample and 0xFF).toByte()
            out[i * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
        }
        return out
    }

    @Test
    fun guard1_and_guard5_phraseValidation_normalizesCaseWhitespace_blocksDuplicates_andRejectsPunctuation() {
        // Empty / punctuation-only rejected
        assertFalse(WakePhraseValidationEngine.isValidSpeechPhrase(""))
        assertFalse(WakePhraseValidationEngine.isValidSpeechPhrase("???"))
        assertFalse(WakePhraseValidationEngine.isValidSpeechPhrase(" ! . "))
        assertFalse(WakePhraseValidationEngine.isValidSpeechPhrase("a!"))

        val nonSpeechResult = WakePhraseValidationEngine.validatePhraseChange(
            previousPhrase = "Hey Gemini",
            candidatePhrase = "...?!",
            existingPhrases = listOf("Hey Gemini", "Hey Atlas")
        )
        assertEquals(WakePhraseValidationStatus.INVALID_NON_SPEECH, nonSpeechResult.status)
        assertFalse(nonSpeechResult.isAccepted)

        // Case & whitespace-only edit skips retraining cleanly
        val cosmeticResult = WakePhraseValidationEngine.validatePhraseChange(
            previousPhrase = "Hey Gemini",
            candidatePhrase = "  hey   GEMINI  ",
            existingPhrases = listOf("Hey Gemini", "Hey Atlas")
        )
        assertEquals(WakePhraseValidationStatus.COSMETIC_ONLY_NO_TRAINER, cosmeticResult.status)
        assertTrue(cosmeticResult.isAccepted)
        assertFalse(cosmeticResult.shouldLaunchTrainer)
        assertFalse(
            WakeWordTrainerCoordinator.openTrainerIfPhraseChanged(
                context = context,
                previousPhrase = "Hey Gemini",
                candidatePhrase = "  hey   GEMINI  ",
                entrySource = "test"
            )
        )
        assertFalse(WakeWordTrainerCoordinator.state.value.isOpen)

        // Duplicate normalized phrase against another entry is blocked
        val dupResult = WakePhraseValidationEngine.validatePhraseChange(
            previousPhrase = "Hey Gemini",
            candidatePhrase = "  HEY   atlas ",
            existingPhrases = listOf("Hey Gemini", "Hey Atlas")
        )
        assertEquals(WakePhraseValidationStatus.DUPLICATE_BLOCKED, dupResult.status)
        assertFalse(dupResult.isAccepted)

        // Distinct spoken phrase opens trainer
        assertTrue(
            WakeWordTrainerCoordinator.openTrainerIfPhraseChanged(
                context = context,
                previousPhrase = "Hey Gemini",
                candidatePhrase = "Hey   Cobalt",
                entrySource = "test"
            )
        )
        assertTrue(WakeWordTrainerCoordinator.state.value.isOpen)
        assertEquals("Hey Cobalt", WakeWordTrainerCoordinator.state.value.phrase)
    }

    @Test
    fun guard2_allThreeTakesFailed_disablesApplyAndShowsWarning_whileSkipCleansUpAndResumesMic() {
        var listeningActive = true
        var pauseCalls = 0
        var resumeCalls = 0
        WakeWordTrainerCoordinator.bindHostCallbacks(
            isBackgroundListeningActive = { listeningActive },
            pauseBackgroundListener = {
                pauseCalls++
                listeningActive = false
            },
            resumeBackgroundListener = {
                resumeCalls++
                listeningActive = true
            },
            onCalibrationCommitted = {}
        )

        WakeWordTrainerCoordinator.syntheticQuietPcmForTest = generateQuietRoomPcm(amplitude = 20)
        WakeWordTrainerCoordinator.syntheticTakePcmForTest = { slot ->
            when (slot) {
                0 -> generateModulatedSpeechPcm(durationMs = 120L, peakAmplitude = 8000) // Too short (< 250ms)
                1 -> ByteArray(16_000) // Zero silent energy
                else -> generateClippedPcm(durationMs = 600L) // Severe clipping
            }
        }

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                val trainerState by WakeWordTrainerCoordinator.state.collectAsState()
                GeminiWakeTheme {
                    WakeWordTrainerWizardDialogHost(state = trainerState)
                }
            }

            WakeWordTrainerCoordinator.openTrainer(
                context = context,
                phrase = "Hey Vortex",
                chatId = 42L,
                chatTitle = "Workbench",
                entrySource = "test"
            )
            composeTestRule.waitForIdle()
            assertEquals(1, pauseCalls)
            assertFalse(listeningActive)

            composeTestRule.onNodeWithTag("trainer_measure_baseline_button").performClick()
            composeTestRule.waitForIdle()

            repeat(3) {
                composeTestRule.onNodeWithTag("trainer_record_take_button").performScrollTo().performClick()
                composeTestRule.waitForIdle()
            }

            val st = WakeWordTrainerCoordinator.state.value
            assertTrue(st.hasAllThreeTakes)
            assertTrue(st.allTakesFailed)
            assertFalse(st.canApplyCalibration)

            composeTestRule.onNodeWithTag("trainer_all_failed_warning").performScrollTo().assertIsDisplayed()
            composeTestRule.onNodeWithTag("trainer_apply_button").performScrollTo().assertIsNotEnabled()

            // Skip keeps default sensitivity and cleans up scratch + resumes passive listening
            composeTestRule.onNodeWithTag("trainer_skip_button").performScrollTo().performClick()
            composeTestRule.waitForIdle()

            assertFalse(WakeWordTrainerCoordinator.state.value.isOpen)
            assertEquals(1, resumeCalls)
            assertTrue(listeningActive)
            val scratchRoot = File(context.cacheDir, "wake_trainer_scratch")
            assertFalse(scratchRoot.exists() && (scratchRoot.listFiles()?.isNotEmpty() == true))
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun guard3_lifecyclePauseAndStop_releasesMutexAndPreservesCompletedTakesAcrossBundleRestore() {
        var resumeCalls = 0
        WakeWordTrainerCoordinator.bindHostCallbacks(
            isBackgroundListeningActive = { true },
            pauseBackgroundListener = {},
            resumeBackgroundListener = { resumeCalls++ },
            onCalibrationCommitted = {}
        )
        WakeWordTrainerCoordinator.syntheticTakePcmForTest = { slot ->
            generateModulatedSpeechPcm(durationMs = 700L, peakAmplitude = 10_000 + (slot * 500))
        }

        WakeWordTrainerCoordinator.openTrainer(
            context = context,
            phrase = "Hey Nebula",
            chatId = 19L,
            chatTitle = "Rotation Lab",
            entrySource = "test"
        )
        WakeWordTrainerCoordinator.skipBaselineToTakes(context)
        WakeWordTrainerCoordinator.startTakeCapture(context, 0)
        WakeWordTrainerCoordinator.startTakeCapture(context, 1)

        val beforePause = WakeWordTrainerCoordinator.state.value
        assertEquals(2, beforePause.completedCount)
        assertTrue(MicHardwareMutex.tryAcquire().also { if (it) MicHardwareMutex.releaseSafely() })

        val exportedBundle = WakeWordTrainerCoordinator.exportToSavedBundle()
        WakeWordTrainerCoordinator.onLifecyclePauseOrStop(context, reason = "ON_PAUSE")
        assertTrue(resumeCalls >= 1)

        // Simulate process recreation / rotation restoring from SavedStateHandle Bundle
        val savedSession = beforePause.sessionId
        WakeWordTrainerCoordinator.resetForTest()
        assertFalse(WakeWordTrainerCoordinator.state.value.isOpen)

        WakeWordTrainerCoordinator.restoreFromSavedBundle(context, exportedBundle)
        val restored = WakeWordTrainerCoordinator.state.value
        assertTrue(restored.isOpen)
        assertEquals(savedSession, restored.sessionId)
        assertEquals("Hey Nebula", restored.phrase)
        assertEquals(19L, restored.chatId)
        assertEquals(2, restored.completedCount)
        assertTrue(restored.slots[0].isRecorded)
        assertTrue(restored.slots[1].isRecorded)
        assertFalse(restored.slots[2].isRecorded)
    }

    @Test
    fun guard4_previewPlayback_requestsTransientMayDuckMediaFocus_andAbandonsFocusOnStop() {
        WakeWordTrainerCoordinator.syntheticTakePcmForTest = {
            generateModulatedSpeechPcm(durationMs = 650L, peakAmplitude = 10_500)
        }
        WakeWordTrainerCoordinator.openTrainer(
            context = context,
            phrase = "Hey Aurora",
            entrySource = "test"
        )
        WakeWordTrainerCoordinator.skipBaselineToTakes(context)
        WakeWordTrainerCoordinator.startTakeCapture(context, 0)

        WakeWordTrainerCoordinator.playTakePreview(context, 0)
        assertEquals(
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
            WakeWordTrainerCoordinator.lastRequestedAudioFocusTypeForTest
        )
        assertEquals(
            AudioAttributes.USAGE_MEDIA,
            WakeWordTrainerCoordinator.lastRequestedAudioUsageForTest
        )

        WakeWordTrainerCoordinator.stopTakePreview(context)
        assertTrue(WakeWordTrainerCoordinator.audioFocusAbandonedCountForTest >= 1)
    }

    @Test
    fun guard5_acousticOutlierDetection_flagsDivergentThirdTakeOnly() {
        WakeWordTrainerCoordinator.syntheticQuietPcmForTest = generateQuietRoomPcm(amplitude = 16)
        WakeWordTrainerCoordinator.syntheticTakePcmForTest = { slot ->
            if (slot == 2) {
                // Outlier: 3.1x longer duration & distinct multi-burst envelope
                generateModulatedSpeechPcm(
                    durationMs = 2_300L,
                    peakAmplitude = 14_000,
                    freqHz = 510.0,
                    syllableBurstCount = 7
                )
            } else {
                generateModulatedSpeechPcm(
                    durationMs = 700L,
                    peakAmplitude = 11_000,
                    freqHz = 250.0,
                    syllableBurstCount = 2
                )
            }
        }

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                val trainerState by WakeWordTrainerCoordinator.state.collectAsState()
                GeminiWakeTheme {
                    WakeWordTrainerWizardDialogHost(state = trainerState)
                }
            }
            WakeWordTrainerCoordinator.openTrainer(context = context, phrase = "Hey Gemini", entrySource = "test")
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("trainer_skip_baseline_button").performClick()
            composeTestRule.waitForIdle()

            repeat(3) {
                composeTestRule.onNodeWithTag("trainer_record_take_button").performScrollTo().performClick()
                composeTestRule.waitForIdle()
            }

            val st = WakeWordTrainerCoordinator.state.value
            assertEquals(2, st.outlierSlotIndex)
            assertNotNull(st.outlierWarningMessage)
            composeTestRule.onNodeWithTag("trainer_outlier_warning_banner").performScrollTo().assertIsDisplayed()
            composeTestRule.onNodeWithTag("trainer_outlier_badge_2").performScrollTo().assertIsDisplayed()
            assertEquals(
                0,
                composeTestRule.onAllNodesWithTag("trainer_outlier_badge_0").fetchSemanticsNodes().size
            )
            assertEquals(
                0,
                composeTestRule.onAllNodesWithTag("trainer_outlier_badge_1").fetchSemanticsNodes().size
            )
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun guard6_atomicCommitAndCleanup_savesCalibrationValuesAndPromotesThreeWavs() {
        var committedCalled = false
        var resumedAfterCommit = false
        WakeWordTrainerCoordinator.bindHostCallbacks(
            isBackgroundListeningActive = { true },
            pauseBackgroundListener = {},
            resumeBackgroundListener = { resumedAfterCommit = true },
            onCalibrationCommitted = { payload ->
                committedCalled = true
                assertEquals(3, payload.committedSamplePaths.size)
                assertEquals(77L, payload.chatId)
            }
        )
        WakeWordTrainerCoordinator.syntheticQuietPcmForTest = generateQuietRoomPcm(amplitude = 18)
        WakeWordTrainerCoordinator.syntheticTakePcmForTest = { slot ->
            generateModulatedSpeechPcm(durationMs = 720L, peakAmplitude = 10_000 + (slot * 800), syllableBurstCount = 3)
        }

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                val trainerState by WakeWordTrainerCoordinator.state.collectAsState()
                GeminiWakeTheme {
                    WakeWordTrainerWizardDialogHost(state = trainerState)
                }
            }
            WakeWordTrainerCoordinator.openTrainer(
                context = context,
                phrase = "Hey Falcon",
                chatId = 77L,
                chatTitle = "Telemetry",
                entrySource = "test"
            )
            composeTestRule.waitForIdle()

            // Before Apply & Finish: scratch directory holds takes, permanent directory must NOT have them yet
            val storage = WakeWordStorageManager(context)
            assertFalse(storage.getSnippetFile(77L, 0).exists())

            composeTestRule.onNodeWithTag("trainer_measure_baseline_button").performClick()
            composeTestRule.waitForIdle()
            repeat(3) {
                composeTestRule.onNodeWithTag("trainer_record_take_button").performScrollTo().performClick()
                composeTestRule.waitForIdle()
            }

            composeTestRule.onNodeWithTag("trainer_apply_button")
                .performScrollTo()
                .assertIsEnabled()
                .performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeTestRule.waitForIdle()

            // Spin main looper briefly for Dispatchers.IO commit coroutine completion
            val deadline = System.currentTimeMillis() + 3000L
            while (!committedCalled && System.currentTimeMillis() < deadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20L)
            }

            assertTrue("Commit callback should fire on Apply & Finish", committedCalled)
            assertTrue("Background listener must resume cleanly after commit", resumedAfterCommit)
            assertFalse(WakeWordTrainerCoordinator.state.value.isOpen)

            // Permanent WAVs exist, scratch directory was purged
            assertTrue(storage.getSnippetFile(77L, 0).exists())
            assertTrue(storage.getSnippetFile(77L, 1).exists())
            assertTrue(storage.getSnippetFile(77L, 2).exists())
            val scratchRoot = File(context.cacheDir, "wake_trainer_scratch")
            assertFalse(scratchRoot.exists() && (scratchRoot.listFiles()?.isNotEmpty() == true))

            val savedMeta = WakeWordDataStoreManager.getTrainedWakeWordCalibrationMeta(context, "Hey Falcon")
            assertNotNull(savedMeta)
            assertTrue(savedMeta!!.recommendedSensitivity in 0.50f..0.98f)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h1280dp-xhdpi")
    fun tabletStudioLayout_ideaTabGen2AndFireHd10_rendersTwoPaneWith48dpTargets() {
        WakeWordTrainerCoordinator.syntheticTakePcmForTest = {
            generateModulatedSpeechPcm(durationMs = 700L, peakAmplitude = 10_000)
        }
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                val trainerState by WakeWordTrainerCoordinator.state.collectAsState()
                GeminiWakeTheme {
                    WakeWordTrainerWizardDialogHost(state = trainerState)
                }
            }
            WakeWordTrainerCoordinator.openTrainer(
                context = context,
                phrase = "Hey Studio",
                entrySource = "tablet_test"
            )
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("wake_trainer_dialog").assertIsDisplayed()
            composeTestRule.onNodeWithTag("trainer_measure_baseline_button")
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("trainer_skip_baseline_button")
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("trainer_skip_button")
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("trainer_apply_button")
                .assertHeightIsAtLeast(48.dp)
            // All 3 take cards visible in wide right pane concurrently
            composeTestRule.onNodeWithTag("trainer_take_card_0").assertIsDisplayed()
            composeTestRule.onNodeWithTag("trainer_take_card_1").assertIsDisplayed()
            composeTestRule.onNodeWithTag("trainer_take_card_2").assertIsDisplayed()
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(qualifiers = "w640dp-h480dp-mdpi")
    fun compactHandheldLayout_anbernicRg353v_scrollsCleanlyWithMinimum48dpTargets() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                val trainerState by WakeWordTrainerCoordinator.state.collectAsState()
                GeminiWakeTheme {
                    WakeWordTrainerWizardDialogHost(state = trainerState)
                }
            }
            WakeWordTrainerCoordinator.openTrainer(
                context = context,
                phrase = "Hey Handheld",
                entrySource = "rg353v_test"
            )
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("wake_trainer_dialog").assertIsDisplayed()
            composeTestRule.onNodeWithTag("trainer_close_button")
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("trainer_measure_baseline_button")
                .performScrollTo()
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("trainer_skip_button")
                .performScrollTo()
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("trainer_apply_button")
                .performScrollTo()
                .assertHeightIsAtLeast(48.dp)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun wakeWordStudio_autoLaunchesTrainerOnNewPhrase_andSkipsOnCaseOnlyEdit() {
        val chats = listOf(
            ChatSession(id = 1L, title = "Main", wakeWord = "Hey Gemini", isDefaultWakeChat = true)
        )
        val configured = listOf(
            WakeWord(id = 1L, phrase = "Hey Gemini", chatId = 1L, targetChatId = 1L, chatTitle = "Main", isEnabled = true)
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                val trainerState by WakeWordTrainerCoordinator.state.collectAsState()
                GeminiWakeTheme {
                    WakeWordRecordingScreen(
                        chats = chats,
                        configuredWakeWords = configured,
                        allSamples = emptyList(),
                        isListening = false,
                        isSleepMode = false,
                        sleepModeReason = "",
                        backgroundCueOnlyMode = false,
                        wakeReadyVisualCue = null,
                        audioRmsDb = 0f,
                        statusMessage = "Ready",
                        wakeWordSensitivity = 0.78f,
                        activeRecordingSlot = null,
                        recordingDurationMs = 0L,
                        currentlyPlayingPath = null,
                        isSnippetPaused = false,
                        getSamplesFlow = { flowOf(emptyList()) },
                        onBack = {},
                        onToggleListening = {},
                        onEnterSleepMode = {},
                        onExitSleepMode = {},
                        onToggleBackgroundCueOnlyMode = {},
                        onDismissWakeReadyCue = {},
                        onSetWakeWordSensitivity = {},
                        onSetWakeWordSensitivityLevel = {},
                        onStartSnippetRecording = { _, _ -> },
                        onStopSnippetRecording = { _, _ -> },
                        onPlaySnippetPreview = {},
                        onPauseSnippetPreview = {},
                        onResumeSnippetPreview = {},
                        onDeleteSampleById = { _, _, _ -> },
                        onDeleteAllSamplesForChat = {},
                        onSaveCustomWakeWordWithSamples = { _, _, _ -> },
                        onToggleWakeWordEnabled = { _, _ -> },
                        onDeleteWakeWord = {},
                        onTriggerWakeWordAndOpenChat = {},
                        onOpenChat = {}
                    )
                    WakeWordTrainerWizardDialogHost(state = trainerState)
                }
            }
            composeTestRule.waitForIdle()

            // Case-only edit -> does NOT launch trainer
            composeTestRule.onNodeWithTag("custom_wake_word_phrase_input").performScrollTo()
            composeTestRule.onNodeWithTag("custom_wake_word_phrase_input").performTextClearance()
            composeTestRule.onNodeWithTag("custom_wake_word_phrase_input").performTextInput("  hey gemini  ")
            composeTestRule.onNodeWithTag("save_custom_wake_word_button").performScrollTo().performClick()
            composeTestRule.waitForIdle()
            assertFalse(WakeWordTrainerCoordinator.state.value.isOpen)

            // Semantic change -> auto-launches 3-Take Wake-Word Trainer wizard
            composeTestRule.onNodeWithTag("custom_wake_word_phrase_input").performTextClearance()
            composeTestRule.onNodeWithTag("custom_wake_word_phrase_input").performTextInput("Hey Horizon")
            composeTestRule.onNodeWithTag("save_custom_wake_word_button").performScrollTo().performClick()
            composeTestRule.waitForIdle()

            assertTrue(WakeWordTrainerCoordinator.state.value.isOpen)
            assertEquals("Hey Horizon", WakeWordTrainerCoordinator.state.value.phrase)
            composeTestRule.onNodeWithTag("wake_trainer_dialog").assertIsDisplayed()
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
