package com.example

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.profile.AcousticOperatingZone
import com.example.profile.AcousticProfileSlot
import com.example.profile.AcousticProfileVaultManager
import com.example.profile.AcousticSlotConfig
import com.example.profile.AcousticVaultDefaults
import com.example.profile.HardwareTargetKey
import com.example.profile.InChatAcousticWarningBannerState
import com.example.profile.ModeDiagnosticEventType
import com.example.profile.TimedWakeCueQuickAction
import com.example.ui.components.InChatAcousticWarningBanner
import com.example.ui.components.TimedWakeUpCueCardHost
import com.example.ui.components.UnifiedAcousticCalibrationPanel
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.voice.SpeechRecognitionCoordinator
import com.example.voice.VoiceCommandAction
import com.example.voice.VoiceCommandDispatcher
import com.example.voice.WakeEvaluationOutcome
import com.example.voice.WakeNearMissDiagnosticsRegistry
import com.example.voice.WakeWordManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class AcousticVaultAutoSwapAndCueCardTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
        AcousticProfileVaultManager.resetStateForTest(HardwareTargetKey.SAMSUNG_SM_N981U)
    }

    @Test
    fun perDeviceFourSlotVault_enforcesHardwareIsolation_generalImmutability_cloneAndPromote() {
        // 1. GENERAL slot must remain strictly immutable even if caller attempts tampered values
        val tamperedGeneral = AcousticSlotConfig(
            slot = AcousticProfileSlot.GENERAL,
            wakeSensitivity = 0.95f,
            rmsNoiseGateDb = -15.0f,
            snrDeltaDb = 20.0f,
            minFloorClampEqDb = 50.0f,
            maxFloorClampEqDb = 75.0f,
            silenceThresholdMs = 9000L,
            calibrationConfidence = 0.10f
        ).sanitizeForSlot(HardwareTargetKey.SAMSUNG_SM_N981U)

        val factoryNote20 = AcousticVaultDefaults.factoryGeneralSlot(HardwareTargetKey.SAMSUNG_SM_N981U)
        assertEquals(factoryNote20.wakeSensitivity, tamperedGeneral.wakeSensitivity, 0.0001f)
        assertEquals(factoryNote20.rmsNoiseGateDb, tamperedGeneral.rmsNoiseGateDb, 0.0001f)
        assertEquals(1.0f, tamperedGeneral.calibrationConfidence, 0.0001f)

        // 2. Manual Developer edits stay strictly isolated to SAMSUNG_SM_N981U DEVELOPER slot
        val origQuiet = AcousticProfileVaultManager.activeVault.value.autoQuietSlot
        val origNoisy = AcousticProfileVaultManager.activeVault.value.autoNoisySlot
        AcousticProfileVaultManager.updateDeveloperSlotParameters(
            context = context,
            wakeSensitivity = 0.84f,
            rmsNoiseGateDb = -28.5f,
            snrDeltaDb = 15.0f
        )

        val note20VaultAfterDevEdit = AcousticProfileVaultManager.activeVault.value
        assertEquals(AcousticProfileSlot.DEVELOPER, note20VaultAfterDevEdit.activeSlot)
        assertFalse(note20VaultAfterDevEdit.autoSwitchingArmed)
        assertEquals(0.84f, note20VaultAfterDevEdit.developerSlot.wakeSensitivity, 0.001f)
        assertEquals(origQuiet.wakeSensitivity, note20VaultAfterDevEdit.autoQuietSlot.wakeSensitivity, 0.001f)
        assertEquals(origNoisy.wakeSensitivity, note20VaultAfterDevEdit.autoNoisySlot.wakeSensitivity, 0.001f)
        assertEquals(factoryNote20.wakeSensitivity, note20VaultAfterDevEdit.generalSlot.wakeSensitivity, 0.001f)

        // 3. Switching hardware target to LENOVO_TB336FU exposes an isolated clean vault
        AcousticProfileVaultManager.onHardwareTargetChanged(context, HardwareTargetKey.LENOVO_TB336FU)
        val ideaTabVault = AcousticProfileVaultManager.activeVault.value
        assertEquals(HardwareTargetKey.LENOVO_TB336FU, ideaTabVault.hardwareKey)
        assertEquals(AcousticProfileSlot.GENERAL, ideaTabVault.activeSlot)
        assertTrue(abs(ideaTabVault.developerSlot.wakeSensitivity - 0.84f) > 0.05f)

        // Switch back to Note 20 and verify Developer edits are still intact
        AcousticProfileVaultManager.onHardwareTargetChanged(context, HardwareTargetKey.SAMSUNG_SM_N981U)
        assertEquals(0.84f, AcousticProfileVaultManager.activeVault.value.developerSlot.wakeSensitivity, 0.001f)

        // 4. Clone AUTO_QUIET template into DEVELOPER, adjust, and promote to AUTO_QUIET
        AcousticProfileVaultManager.cloneTemplateIntoDeveloper(context, AcousticProfileSlot.AUTO_QUIET)
        assertEquals(
            origQuiet.wakeSensitivity,
            AcousticProfileVaultManager.activeVault.value.developerSlot.wakeSensitivity,
            0.001f
        )
        AcousticProfileVaultManager.updateDeveloperSlotParameters(context, wakeSensitivity = 0.58f, snrDeltaDb = 8.5f)
        val promoted = AcousticProfileVaultManager.promoteDeveloperToAutoSlot(
            context = context,
            targetAutoSlot = AcousticProfileSlot.AUTO_QUIET
        )
        assertEquals(AcousticProfileSlot.AUTO_QUIET, promoted.activeSlot)
        assertEquals(0.58f, promoted.autoQuietSlot.wakeSensitivity, 0.001f)
        assertTrue(promoted.autoQuietSlot.calibrationConfidence >= 0.88f)

        // Promoting into GENERAL must be rejected
        var generalPromotionRejected = false
        try {
            AcousticProfileVaultManager.promoteDeveloperToAutoSlot(context, AcousticProfileSlot.GENERAL)
        } catch (_: IllegalArgumentException) {
            generalPromotionRejected = true
        }
        assertTrue("Promoting Developer config to GENERAL must be rejected", generalPromotionRejected)
    }

    @Test
    fun threeZoneDeadband_p20AsymmetricalSmoothing_confidenceGatedSilentSwap_andSensitivityRescue() {
        var nowMs = 1_000_000L
        AcousticProfileVaultManager.setChatSessionActive(true)

        // Prime rolling window with quiet ambient samples (28 dB eq)
        repeat(45) {
            nowMs += 200L
            AcousticProfileVaultManager.ingestEquivalentRoomDbSample(28.0f, nowMs = nowMs, context = context)
        }
        assertTrue(AcousticProfileVaultManager.liveTelemetry.value.rollingP20AmbientEqDb < 32.0f)

        // 1. Long spoken sentence burst (64 dB eq for 2.4s = 12 frames out of 60) must NOT spoof a noisy room
        repeat(12) {
            nowMs += 200L
            AcousticProfileVaultManager.ingestEquivalentRoomDbSample(64.0f, nowMs = nowMs, context = context)
        }
        assertTrue(
            "P20 + 11s slow attack must reject spoken sentences from spoofing a noisy room",
            AcousticProfileVaultManager.liveTelemetry.value.rollingP20AmbientEqDb < AcousticVaultDefaults.QUIET_UPPER_BOUND_EQ_DB
        )

        // 2. Low-Confidence Safety Guard (< 0.75f default on AUTO_NOISY):
        // Select AUTO_QUIET; sustained fan noise (58 dB eq) must NOT auto-swap while uncalibrated,
        // must suppress during TTS/dictation, and must emit a PINNED warning after 12s hold + 15m cooldown.
        AcousticProfileVaultManager.selectAcousticSlot(context, AcousticProfileSlot.AUTO_QUIET)
        val uncalibratedNoisyGateBefore = AcousticProfileVaultManager.activeVault.value.autoNoisySlot.rmsNoiseGateDb

        repeat(90) {
            nowMs += 500L
            AcousticProfileVaultManager.ingestEquivalentRoomDbSample(
                sampleEqDb = 58.0f,
                nowMs = nowMs,
                isTtsOrDictationBusy = true, // Suppressed while TTS/dictation busy!
                context = context
            )
        }
        assertEquals(AcousticProfileSlot.AUTO_QUIET, AcousticProfileVaultManager.activeVault.value.activeSlot)
        assertNull("Manual prompt must never fire while TTS/dictation is busy", AcousticProfileVaultManager.inChatWarningBanner.value)

        // Once TTS/dictation finishes and 12s hold has elapsed, pinned LowConfidenceWarning fires
        nowMs += 500L
        AcousticProfileVaultManager.ingestEquivalentRoomDbSample(
            sampleEqDb = 58.0f,
            nowMs = nowMs,
            isTtsOrDictationBusy = false,
            context = context
        )
        val lowConfBanner = AcousticProfileVaultManager.inChatWarningBanner.value
        assertTrue(lowConfBanner is InChatAcousticWarningBannerState.LowConfidenceWarning)
        assertTrue((lowConfBanner as InChatAcousticWarningBannerState.LowConfidenceWarning).pinned)
        assertEquals(
            "Uncalibrated shift must never overwrite disk slot parameters",
            uncalibratedNoisyGateBefore,
            AcousticProfileVaultManager.activeVault.value.autoNoisySlot.rmsNoiseGateDb,
            0.001f
        )

        // Dismiss banner and verify 15-minute anti-nag cooldown suppresses duplicate prompts
        AcousticProfileVaultManager.dismissInChatBanner()
        nowMs += 60_000L // +1 minute (< 15 minutes)
        AcousticProfileVaultManager.ingestEquivalentRoomDbSample(58.0f, nowMs = nowMs, isTtsOrDictationBusy = false, context = context)
        assertNull("15-minute anti-nag cooldown must suppress repeated prompt", AcousticProfileVaultManager.inChatWarningBanner.value)

        // 3. Verify Silent Auto-Swap activates seamlessly once both AUTO_QUIET and AUTO_NOISY >= 0.75f confidence
        val (_, quietConf) = AcousticProfileVaultManager.recordSlotCalibrationOutcome(
            context = context,
            measuredEqDb = 29.0f,
            recommendedGateDbfs = -47.0f,
            silenceThresholdMs = 2200L,
            sampleDurationMs = 1800L,
            baselineStdDevDb = 1.2f,
            impulseSpikeRatio = 0.0f,
            nowEpochMs = nowMs
        )
        val (_, noisyConf) = AcousticProfileVaultManager.recordSlotCalibrationOutcome(
            context = context,
            measuredEqDb = 54.0f,
            recommendedGateDbfs = -30.5f,
            silenceThresholdMs = 3000L,
            sampleDurationMs = 1800L,
            baselineStdDevDb = 1.6f,
            impulseSpikeRatio = 0.0f,
            nowEpochMs = nowMs
        )
        assertTrue(quietConf >= 0.75f && noisyConf >= 0.75f)
        assertTrue(AcousticProfileVaultManager.activeVault.value.isDualAutoConfidenceVerified())

        // Start in AUTO_QUIET at 28 dB, then run fan at 58 dB -> Silent Auto-Swap to AUTO_NOISY + 4s AutoSwapNotice
        AcousticProfileVaultManager.selectAcousticSlot(context, AcousticProfileSlot.AUTO_QUIET)
        repeat(60) {
            nowMs += 200L
            AcousticProfileVaultManager.ingestEquivalentRoomDbSample(28.0f, nowMs = nowMs, context = context)
        }
        AcousticProfileVaultManager.dismissInChatBanner()

        repeat(80) {
            nowMs += 300L
            AcousticProfileVaultManager.ingestEquivalentRoomDbSample(58.0f, nowMs = nowMs, context = context)
        }
        assertEquals(AcousticProfileSlot.AUTO_NOISY, AcousticProfileVaultManager.activeVault.value.activeSlot)
        val swapBanner = AcousticProfileVaultManager.inChatWarningBanner.value as? InChatAcousticWarningBannerState.AutoSwapNotice
        assertNotNull("Active chat must emit lightweight AutoSwapNotice on silent swap", swapBanner)
        assertEquals(4_000L, swapBanner!!.autoDismissMs)

        // Hover inside 38–42 dB Hysteresis Deadband (40.0 dB) -> must remain in AUTO_NOISY without ping-ponging
        repeat(60) {
            nowMs += 250L
            AcousticProfileVaultManager.ingestEquivalentRoomDbSample(40.0f, nowMs = nowMs, context = context)
        }
        assertEquals(AcousticOperatingZone.ZONE_B_HYSTERESIS_DEADBAND, AcousticProfileVaultManager.liveTelemetry.value.activeZone)
        assertEquals(AcousticProfileSlot.AUTO_NOISY, AcousticProfileVaultManager.activeVault.value.activeSlot)

        // 4. Sensitivity Rescue: Disable Silent Auto-Swap while locked in AUTO_NOISY, drop room to 26 dB for >= 30s
        AcousticProfileVaultManager.setSilentAutoSwapEnabled(context, enabled = false)
        repeat(90) {
            nowMs += 500L // 45s total quiet hold (fast 3.5s release drops P20 < 38 dB within ~4s, then >= 30s hold)
            AcousticProfileVaultManager.ingestEquivalentRoomDbSample(26.0f, nowMs = nowMs, context = context)
        }
        val rescueSnap = AcousticProfileVaultManager.liveTelemetry.value
        assertTrue("Sensitivity Rescue must engage after >=30s quiet floor in AUTO_NOISY", rescueSnap.isSensitivityRescueActive)
        val vault = AcousticProfileVaultManager.activeVault.value
        val expectedHalfway = (vault.autoNoisySlot.wakeSensitivity + vault.autoQuietSlot.wakeSensitivity) * 0.5f
        assertEquals(expectedHalfway, rescueSnap.effectiveSensitivity, 0.01f)
    }

    @Test
    fun handsFreeVoiceModeSwitching_parsesAllAcousticIntents_andPreservesAudioTimingLocks() {
        assertEquals(300L, WakeWordManager.POST_TTS_SETTLE_BUFFER_MS)
        assertEquals(1500L, AppSettingsManager.MIN_DICTATION_SILENCE_FLOOR_MS)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            hasRecordAudioPermission = { false },
            hasActiveWindowFocus = { true },
            isContinuousModeEnabled = { false },
            isPassiveWakeListeningEnabled = { false },
            shouldKeepContinuousChatDictation = { false },
            isExternalGuardBlocked = { false },
            onPrepareHardwareBeforeStart = {},
            onReadyStateChanged = { _, _ -> },
            onStatusMessage = {},
            onRmsChangedCallback = {},
            onPartialTranscripts = {},
            onFinalTranscripts = { false },
            activeWakeWordsProvider = { listOf("Gemi", "Hey Gemini") },
            onOneBreathWakeQueryFinalized = { _, _ -> false },
            onBargeInSpeechDetected = {},
            onInsufficientPermissions = {},
            onSilenceTimeoutDuringVoiceTurn = {},
            onIdleThresholdReached = {},
            onFallbackToPcmRequested = {}
        )
        val dispatcher = VoiceCommandDispatcher(coordinator)

        val cases = listOf(
            "Gemi, quiet mode" to (AcousticProfileSlot.AUTO_QUIET to false),
            "switch to quiet profile" to (AcousticProfileSlot.AUTO_QUIET to false),
            "Gemi, noisy mode" to (AcousticProfileSlot.AUTO_NOISY to false),
            "fan mode" to (AcousticProfileSlot.AUTO_NOISY to false),
            "Gemi, general mode" to (AcousticProfileSlot.GENERAL to false),
            "default baseline" to (AcousticProfileSlot.GENERAL to false),
            "Gemi, developer mode" to (AcousticProfileSlot.DEVELOPER to false),
            "custom profile" to (AcousticProfileSlot.DEVELOPER to false),
            "Gemi, auto profile" to (null to true)
        )

        var lastSpokenConfirmation = ""
        val callbacks = object : VoiceCommandDispatcher.Callbacks {
            override fun onNavigateToScreen(destination: com.example.voice.VoiceScreenDestination, rawTranscript: String) = false
            override fun onSelectCategoryFilter(category: String?, displayLabel: String, rawTranscript: String) = false
            override fun onClearChatHistory(targetChatId: Long?) = false
            override fun onReadLastReply(targetChatId: Long?) = false
            override fun onSetChatPinned(targetChatId: Long?, pinned: Boolean) = false
            override fun onSetThemeMode(theme: com.example.ui.theme.AppTheme, label: String) = false
            override fun onSetThemePalette(paletteId: String, backgroundStyle: String, primaryHex: String, label: String) = false
            override fun onOpenExternalUrl(urlOrQuery: String, rawTranscript: String) = false
            override fun onSwitchAcousticMode(
                targetSlot: AcousticProfileSlot?,
                enableAutoProfile: Boolean,
                spokenLabel: String
            ): Boolean {
                if (enableAutoProfile || targetSlot == null) {
                    AcousticProfileVaultManager.setSilentAutoSwapEnabled(context, enabled = true, activateImmediateBandSlotIfVerified = true)
                } else {
                    AcousticProfileVaultManager.selectAcousticSlot(context, targetSlot, fromVoiceCommand = true)
                }
                lastSpokenConfirmation = "$spokenLabel active"
                return true
            }
            override fun onCommandCompletedAndRearm(action: VoiceCommandAction, reason: String) = Unit
        }

        for ((utterance, expected) in cases) {
            val parsed = dispatcher.parseCommand(utterance, customWakeWords = listOf("Gemi"))
            assertTrue("Expected SwitchAcousticMode for '$utterance' but got $parsed", parsed is VoiceCommandAction.SwitchAcousticMode)
            val modeAction = parsed as VoiceCommandAction.SwitchAcousticMode
            assertEquals(expected.first, modeAction.targetSlot)
            assertEquals(expected.second, modeAction.enableAutoProfile)

            val handled = dispatcher.executeAction(modeAction, targetChatId = 1L, callbacks = callbacks)
            assertTrue(handled)
            if (expected.first != null) {
                assertEquals(expected.first, AcousticProfileVaultManager.activeVault.value.activeSlot)
            } else {
                assertTrue(AcousticProfileVaultManager.activeVault.value.silentAutoSwapEnabled)
            }
            assertTrue(lastSpokenConfirmation.endsWith("active"))
        }
    }

    @Test
    fun modeTaggedDiagnosticsRingBuffer_recordsPhraseUsage_80To95NearMisses_andZeroSecondaryAudioRecord() {
        AcousticProfileVaultManager.selectAcousticSlot(context, AcousticProfileSlot.AUTO_NOISY)

        // Record matched wake trigger via WakeNearMissDiagnosticsRegistry
        WakeNearMissDiagnosticsRegistry.recordEvaluation(
            heardText = "hey gemi",
            matchedOrClosestPhrase = "Hey Gemi",
            confidenceScore = 0.86f,
            threshold = 0.78f,
            peakRmsDb = 8.4f,
            outcome = WakeEvaluationOutcome.MATCHED
        )
        // Record 88% near-miss (0.69 / 0.78 = 88.4%)
        WakeNearMissDiagnosticsRegistry.recordEvaluation(
            heardText = "hey jemmy",
            matchedOrClosestPhrase = "Custom Studio Phrase",
            confidenceScore = 0.69f,
            threshold = 0.78f,
            peakRmsDb = 6.2f,
            outcome = WakeEvaluationOutcome.NEAR_MISS
        )
        AcousticProfileVaultManager.recordAudioFocusInterruption("Test:AUDIOFOCUS_LOSS_TRANSIENT", context = context)
        AcousticProfileVaultManager.recordAudioRouteInterruption("Test:ACTION_AUDIO_BECOMING_NOISY", context = context)
        AcousticProfileVaultManager.recordZeroAmplitudeStall(streakCount = 1, audioSource = 6, context = context)

        val entries = AcousticProfileVaultManager.diagnosticEntries.value
        assertTrue(entries.any { it.eventType == ModeDiagnosticEventType.PHRASE_TRIGGERED && it.activeSlot == AcousticProfileSlot.AUTO_NOISY })
        assertTrue(entries.any { it.eventType == ModeDiagnosticEventType.NEAR_MISS_80_95 && it.activeSlot == AcousticProfileSlot.AUTO_NOISY })
        assertTrue(entries.any { it.eventType == ModeDiagnosticEventType.AUDIO_FOCUS_INTERRUPTION })
        assertTrue(entries.any { it.eventType == ModeDiagnosticEventType.AUDIO_ROUTE_INTERRUPTION })
        assertTrue(entries.any { it.eventType == ModeDiagnosticEventType.ZERO_AMPLITUDE_STALL })

        val (topUsed, leastUsed) = AcousticProfileVaultManager.computeTopAndLeastUsedPhrases(
            listOf("Hey Gemi", "Custom Studio Phrase")
        )
        assertEquals("Hey Gemi", topUsed.first().phrase)
        assertEquals(1, topUsed.first().triggersBySlot[AcousticProfileSlot.AUTO_NOISY])
        assertEquals("Custom Studio Phrase", leastUsed.first().phrase)
        assertEquals(1, leastUsed.first().nearMissCount80To95)

        // Verify Single-Instance Audio Pipeline lock: zero AudioRecord usage in UI & Vault files
        val projectRoot = File(System.getProperty("user.dir") ?: ".").let { dir ->
            if (File(dir, "app/src/main").exists()) dir else dir.parentFile ?: dir
        }
        val filesToInspect = listOf(
            File(projectRoot, "app/src/main/java/com/example/profile/AcousticProfileVaultManager.kt"),
            File(projectRoot, "app/src/main/java/com/example/ui/components/UnifiedAcousticCalibrationPanel.kt"),
            File(projectRoot, "app/src/main/java/com/example/ui/components/TimedWakeUpCueCardAndChatBanner.kt")
        )
        filesToInspect.forEach { file ->
            assertTrue("Expected ${file.path} to exist", file.exists())
            val sourceWithoutComments = file.readText()
                .replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
                .replace(Regex("//.*"), "")
            assertFalse(
                "${file.name} must never instantiate or import AudioRecord",
                sourceWithoutComments.contains("AudioRecord")
            )
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
    fun composeAdaptiveUi_samsungNote20Compact_48dpTouchTargets_thumbZoneCue_andInstantBargeInCollapse() {
        val quickActions = listOf(
            TimedWakeCueQuickAction("summarize", "Summarize", "Summarize thread"),
            TimedWakeCueQuickAction("search", "Search", "__ACTION_OPEN_HISTORY_SEARCH__"),
            TimedWakeCueQuickAction("translate", "Translate", "Translate latest")
        )
        var selectedActionId: String? = null

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()

            // 1. UnifiedAcousticCalibrationPanel >= 48dp touch targets & Developer Promote confirmation dialog
            activity.setContent {
                GeminiWakeTheme {
                    UnifiedAcousticCalibrationPanel()
                }
            }
            composeTestRule.waitForIdle()

            listOf("general", "auto_quiet", "auto_noisy", "developer").forEach { slotName ->
                composeTestRule.onNodeWithTag("acoustic_slot_pill_$slotName")
                    .assertIsDisplayed()
                    .assertWidthIsAtLeast(48.dp)
                    .assertHeightIsAtLeast(48.dp)
            }
            composeTestRule.onNodeWithTag("acoustic_silent_auto_swap_switch")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("acoustic_live_rms_threshold_gauge")
                .assertIsDisplayed()

            // Tap Developer slot pill -> verify promote button opens confirmation dialog
            composeTestRule.onNodeWithTag("acoustic_slot_pill_developer").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("acoustic_dev_promote_quiet_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("acoustic_dev_promote_confirm_dialog").assertIsDisplayed()
            composeTestRule.onNodeWithTag("acoustic_dev_promote_confirm_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()
            assertEquals(AcousticProfileSlot.AUTO_QUIET, AcousticProfileVaultManager.activeVault.value.activeSlot)

            // 2. Samsung Galaxy Note 20 5G (412 x 915 dp) -> Bottom Thumb-Zone Timed Wake-Up Cue Card + Speech Barge-In
            val cueState = AcousticProfileVaultManager.showTimedWakeCueCard(
                matchedWakePhrase = "Hey Gemi",
                targetChatId = 7L,
                targetChatTitle = "Workbench Thread",
                quickActions = quickActions,
                durationMs = 3_500L
            )
            activity.setContent {
                GeminiWakeTheme {
                    Box(modifier = Modifier.size(width = 412.dp, height = 915.dp)) {
                        val liveCue = AcousticProfileVaultManager.timedWakeCueCard.value
                        TimedWakeUpCueCardHost(
                            cueState = liveCue ?: cueState,
                            onSelectQuickAction = { selectedActionId = it.id },
                            onDismiss = { AcousticProfileVaultManager.dismissTimedWakeCueCard() }
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("timed_wake_cue_card_compact_bottom").assertIsDisplayed()
            assertEquals(0, composeTestRule.onAllNodesWithTag("timed_wake_cue_card_expanded_top").fetchSemanticsNodes().size)
            composeTestRule.onNodeWithTag("timed_wake_cue_action_summarize")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            assertEquals("summarize", selectedActionId)

            // Verify immediate speech barge-in collapses TimedWakeCueCardState instantaneously
            assertNotNull(AcousticProfileVaultManager.timedWakeCueCard.value)
            AcousticProfileVaultManager.onImmediateSpeechBargeInDetected("test_speech_onset")
            assertNull("Speech barge-in must collapse Timed Wake-Up Cue Card immediately", AcousticProfileVaultManager.timedWakeCueCard.value)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-xhdpi")
    fun composeAdaptiveUi_lenovoIdeaTabGen2Expanded_topCard_andPinnedLowConfidenceBanner() {
        val quickActions = listOf(
            TimedWakeCueQuickAction("summarize", "Summarize", "Summarize thread"),
            TimedWakeCueQuickAction("search", "Search", "__ACTION_OPEN_HISTORY_SEARCH__"),
            TimedWakeCueQuickAction("translate", "Translate", "Translate latest")
        )
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            val tabletCue = AcousticProfileVaultManager.showTimedWakeCueCard(
                matchedWakePhrase = "Gemi",
                targetChatId = 9L,
                targetChatTitle = "IdeaTab Studio",
                quickActions = quickActions,
                durationMs = 3_500L
            )
            val pinnedWarn = InChatAcousticWarningBannerState.LowConfidenceWarning(
                eventId = 99L,
                targetSlot = AcousticProfileSlot.AUTO_NOISY,
                currentConfidence = 0.50f,
                message = "Noisy environment detected, but Auto-Noisy needs calibration before auto-saving"
            )
            activity.setContent {
                GeminiWakeTheme {
                    Box(modifier = Modifier.size(width = 800.dp, height = 1280.dp)) {
                        InChatAcousticWarningBanner(
                            bannerState = pinnedWarn,
                            onUndoAutoSwap = {},
                            onOpenCalibration = {},
                            onDismiss = {}
                        )
                        TimedWakeUpCueCardHost(
                            cueState = tabletCue,
                            onSelectQuickAction = {},
                            onDismiss = {}
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("timed_wake_cue_card_expanded_top").assertIsDisplayed()
            assertEquals(0, composeTestRule.onAllNodesWithTag("timed_wake_cue_card_compact_bottom").fetchSemanticsNodes().size)
            composeTestRule.onNodeWithTag("in_chat_acoustic_low_confidence_banner").assertIsDisplayed()
            composeTestRule.onNodeWithTag("in_chat_acoustic_banner_calibrate_button")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
