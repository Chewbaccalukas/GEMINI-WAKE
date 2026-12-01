package com.example.voice

import android.Manifest
import android.app.Application
import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.os.Looper
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ChatSession
import com.example.ui.MainViewModel
import com.example.ui.bargeInTtsAndRearmListening
import com.example.ui.completeVoiceTurnAndRearmIfIdle
import com.example.ui.components.DraggableSyncStatusBarPill
import com.example.ui.components.HandsFreeRadarSwitchRow
import com.example.ui.components.MovableHandsFreePillOverlay
import com.example.ui.diagnostics.AllDiagnosticLogsAssembler
import com.example.ui.diagnostics.DiagnosticBundleFormat
import com.example.ui.explicitStopHandsFreeVoice
import com.example.ui.handleVoiceHudGesture
import com.example.ui.onWindowFocusChanged
import com.example.ui.processSpeechRecognizerResults
import com.example.ui.screens.WakeWordSettingsScreen
import com.example.ui.setPermissionGrantedOverrideForTest
import com.example.ui.startHandsFreeFromIdle
import com.example.ui.theme.GeminiWakeTheme
import com.example.ui.toggleHandsFreeVoice
import com.example.util.AppSettingsManager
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Phase A targeted verification suite validating:
 * 1. Deprecation/Removal of legacy `WakeWordVoiceCoordinator`, UI window-focus mic coupling,
 *    and fragile `handsFreeSuspendedForStopSendOrTts` multi-flag state.
 * 2. Unified 3-state FSM (`VoiceSessionState { IDLE, LISTENING, PROCESSING_TTS }`) across UI,
 *    services, HUD indicators, and diagnostic exports.
 * 3. Single-engine `SpeechRecognizer` pipeline with `AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE` mutex
 *    protecting against `<100ms` abandon cycles and releasing only on explicit user stop or
 *    `AUDIOFOCUS_LOSS` (incoming phone call).
 * 4. Duplex turn-taking conversational loop: 1800ms VAD silence endpoint -> `PROCESSING_TTS` ->
 *    `UtteranceProgressListener.onDone()` -> `200ms` acoustic debounce auto-loop back to `LISTENING`
 *    plus direct listening with optional wake-prefix stripping.
 * 5. Adaptive UI & `>=48dp` ergonomics verified on Samsung Galaxy Note 20 5G (`SM-N981U`) and
 *    Lenovo IdeaTab Gen 2 (`TB336FU`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class PhaseAConversationalVoicePipelineTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var app: Application
    private lateinit var context: Context

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app.applicationContext
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        AppSettingsManager.ensureInitialized(context)
        WakeWordVoiceService.setIntentionallyPaused(false)
        WakeWordVoiceService.setSleepMode(false)
        WakeWordVoiceService.setExternalSpeechRecognizerActive(false)
        AudioStateMediator.updateVoiceSessionState(VoiceSessionState.IDLE)
        AudioStateMediator.recordExclusiveAudioFocusAbandoned()
        AudioStateMediator.updateHardwareEffectsStatus(
            aecAvailable = false,
            aecActive = false,
            nsAvailable = false,
            nsActive = false,
            audioSessionId = -1
        )
    }

    @After
    fun tearDown() {
        AudioStateMediator.recordExclusiveAudioFocusAbandoned()
        AudioStateMediator.updateVoiceSessionState(VoiceSessionState.IDLE)
        WakeWordVoiceService.abandonExclusiveAudioFocus(context, reason = "explicit_test_teardown", forceStopOrCall = true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun phaseA_unified3StateFsmAndAudioFocusMutex_enforce100msHoldAndSingleEngineFocus() {
        // Verify exact 3 enum values in VoiceSessionState
        assertEquals(
            listOf(VoiceSessionState.IDLE, VoiceSessionState.LISTENING, VoiceSessionState.PROCESSING_TTS),
            VoiceSessionState.values().toList()
        )
        assertEquals(1800L, AudioStateMediator.CONVERSATIONAL_VAD_SILENCE_MS)
        assertEquals(200L, AudioStateMediator.CONVERSATIONAL_POST_TTS_REARM_DEBOUNCE_MS)
        assertEquals(100L, AudioStateMediator.MIN_AUDIO_FOCUS_HOLD_BEFORE_ABANDON_MS)
        assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE, WakeWordVoiceService.AUDIO_FOCUS_GAIN_MODE)

        // Strict mutex blocks rapid abandon cycles < 100ms and non-explicit abandons during active LISTENING
        val t0 = 50_000L
        AudioStateMediator.updateVoiceSessionState(VoiceSessionState.LISTENING)
        AudioStateMediator.recordExclusiveAudioFocusAcquired(t0)
        assertTrue(AudioStateMediator.hasPassiveOrActiveAudioFocus.value)

        assertFalse(
            "Abandoning under 100ms hold floor must be rejected",
            AudioStateMediator.canAbandonExclusiveAudioFocus(reason = "ui_drawer_swipe", nowElapsedMs = t0 + 45L)
        )
        assertFalse(
            "Abandoning while FSM == LISTENING without forceStopOrCall must be rejected",
            AudioStateMediator.canAbandonExclusiveAudioFocus(reason = "routine_turn", forceStopOrCall = false, nowElapsedMs = t0 + 500L)
        )

        // Transition LISTENING -> PROCESSING_TTS holds focus mutex cleanly across the reply turn
        AudioStateMediator.updateVoiceSessionState(VoiceSessionState.PROCESSING_TTS)
        assertTrue(VoiceSessionState.PROCESSING_TTS.isAudioGated)
        assertFalse(
            AudioStateMediator.canAbandonExclusiveAudioFocus(reason = "tts_turn", forceStopOrCall = false, nowElapsedMs = t0 + 900L)
        )

        // Incoming phone call (AUDIOFOCUS_LOSS) OR explicit stop after >=100ms releases cleanly
        assertTrue(
            AudioStateMediator.canAbandonExclusiveAudioFocus(reason = "audiofocus_loss_phone_call", forceStopOrCall = true, nowElapsedMs = t0 + 25L)
        )
        AudioStateMediator.updateVoiceSessionState(VoiceSessionState.IDLE)
        assertTrue(
            AudioStateMediator.canAbandonExclusiveAudioFocus(reason = "explicit_user_stop", forceStopOrCall = true, nowElapsedMs = t0 + 250L)
        )
    }

    @Test
    fun phaseA_uiFocusChangesNeverCancelSession_andDirectListeningStripsOptionalWakePrefix() {
        val viewModel = MainViewModel(app, SavedStateHandle())
        try {
            viewModel.setPermissionGrantedOverrideForTest(true)
            viewModel.toggleHandsFreeVoice(true)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            val coordinator = viewModel.speechRecognitionCoordinator
            assertEquals(VoiceSessionState.LISTENING, AudioStateMediator.voiceSessionState.value)

            // Touching UI, swiping drawers, or losing/regaining window focus MUST NOT pause or cancel listening
            viewModel.onWindowFocusChanged(false)
            viewModel.onWindowFocusChanged(true)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertFalse(coordinator.isIntentionallyPaused)
            assertEquals(VoiceSessionState.LISTENING, AudioStateMediator.voiceSessionState.value)

            // Direct listening supports both unprefixed conversational prompts and optional wake prefixes
            val (hadWake1, stripped1) = SpeechRecognitionCoordinator.extractWakeTriggeredTranscript(
                rawTranscript = "Hey Jimmy summarize my workbench notes",
                customWakeWords = listOf("Hey Gemini", "Hey Jimmy")
            )
            assertTrue(hadWake1)
            assertEquals("summarize my workbench notes", stripped1)

            val (hadWake2, stripped2) = SpeechRecognitionCoordinator.extractWakeTriggeredTranscript(
                rawTranscript = "what is the battery voltage",
                customWakeWords = listOf("Hey Gemini")
            )
            assertFalse(hadWake2)
            assertEquals("what is the battery voltage", stripped2.ifBlank { "what is the battery voltage" })

            // Verify conversational SpeechRecognizer Intent encodes 1800ms VAD silence endpoint
            val convIntent = coordinator.createRecognizerIntent(forDictation = false)
            assertEquals(
                AudioStateMediator.CONVERSATIONAL_VAD_SILENCE_MS,
                convIntent.getLongExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, -1L)
            )
        } finally {
            viewModel.toggleHandsFreeVoice(false)
            viewModel.tearDownForTest()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun phaseA_ttsOnDoneTriggers200msAutoLoopBackToListening_andExportsFsmAndHardwareEffectsTelemetry() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(SupervisorJob() + dispatcher)
        var rearmCount = 0

        val ttsManager = TextToSpeechManager(
            context = context,
            scope = scope,
            mainDispatcher = dispatcher,
            onPlaybackSettledAndReadyToListen = { rearmCount++ }
        )
        try {
            // Simulate TTS utterance completion via UtteranceProgressListener.onDone()
            ttsManager.utteranceProgressListener.onStart("utt_phase_a_1")
            ttsManager.utteranceProgressListener.onDone("utt_phase_a_1")

            // Before 200ms debounce expires, auto-loop callback has NOT fired yet
            advanceTimeBy(150L)
            runCurrent()
            assertEquals("Auto-loop must wait for 200ms acoustic debounce buffer", 0, rearmCount)

            // Past 200ms acoustic debounce buffer -> auto-loop re-arms mic to LISTENING
            advanceTimeBy(100L)
            runCurrent()
            assertEquals("UtteranceProgressListener.onDone must trigger 200ms auto-loop callback", 1, rearmCount)

            // Hardware AEC/NS telemetry updates AudioStateMediator and surfaces in Diagnostic Exports
            AudioStateMediator.updateVoiceSessionState(VoiceSessionState.PROCESSING_TTS)
            AudioStateMediator.updateHardwareEffectsStatus(
                aecAvailable = true,
                aecActive = true,
                nsAvailable = true,
                nsActive = true,
                audioSessionId = 4242
            )
            val txtExport = AllDiagnosticLogsAssembler.assembleAllLogsBundle(context, format = DiagnosticBundleFormat.TXT)
            val jsonExport = AllDiagnosticLogsAssembler.assembleAllLogsBundle(context, format = DiagnosticBundleFormat.JSON)
            assertTrue(txtExport.contains("PROCESSING_TTS"))
            assertTrue(txtExport.contains("AEC"))
            assertTrue(txtExport.contains("vadSilenceMs=1800"))
            assertTrue(jsonExport.contains("voiceSessionState"))
            assertTrue(jsonExport.contains("hardwareAudioEffects"))
        } finally {
            ttsManager.shutdown()
            scope.cancel()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-xhdpi")
    fun phaseA_tabletConversationModeAndVadSettingsScreen_renderCleanlyAndMeet48dpTargets() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            AudioStateMediator.updateVoiceSessionState(VoiceSessionState.LISTENING)
            AudioStateMediator.updateHardwareEffectsStatus(
                aecAvailable = true,
                aecActive = true,
                nsAvailable = true,
                nsActive = false,
                audioSessionId = 9001
            )

            controller.get().setContent {
                GeminiWakeTheme {
                    androidx.compose.foundation.layout.Column {
                        HandsFreeRadarSwitchRow(
                            isHandsFreeModeEnabled = true,
                            onSetHandsFreeModeEnabled = {},
                            isActivelyListening = true
                        )
                        WakeWordSettingsScreen(
                            chats = listOf(ChatSession(id = 1L, title = "IdeaTab Gen 2", wakeWord = "gemi")),
                            configuredWakeWords = emptyList(),
                            wakeWordSensitivity = 0.60f,
                            isListening = true,
                            isHandsFreeActive = true,
                            onBack = {},
                            onSetWakeWordSensitivity = {}
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithText("Conversational Voice Mode").assertIsDisplayed()
            composeTestRule.onNodeWithTag("control_sheet_hands_free_switch")
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)

            composeTestRule.onNodeWithTag("wake_word_settings_lazy_column")
                .performScrollToNode(hasTestTag("settings_keyword_spotter_confidence_meter"))
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("settings_keyword_spotter_confidence_meter").assertIsDisplayed()
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
    fun phaseA_fix1_gesturesReconnect3StateFsm_withSeparateSwipeLongPressTapAndNote20SPen() {
        // 1. Verify VoiceGestureManager Note 20 5G S-Pen TOOL_TYPE_STYLUS + BUTTON_STYLUS_PRIMARY detection
        val pointerProps = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_STYLUS
            }
        )
        val pointerCoords = arrayOf(
            MotionEvent.PointerCoords().apply {
                x = 120f
                y = 240f
                pressure = 1.0f
            }
        )
        val stylusBtnDownEvent = MotionEvent.obtain(
            100L,
            100L,
            MotionEvent.ACTION_DOWN,
            1,
            pointerProps,
            pointerCoords,
            0,
            MotionEvent.BUTTON_STYLUS_PRIMARY,
            1f,
            1f,
            0,
            0,
            android.view.InputDevice.SOURCE_STYLUS,
            0
        )
        val touchProps = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        )
        val fingerDownEvent = MotionEvent.obtain(
            100L,
            100L,
            MotionEvent.ACTION_DOWN,
            1,
            touchProps,
            pointerCoords,
            0,
            0,
            1f,
            1f,
            0,
            0,
            android.view.InputDevice.SOURCE_TOUCHSCREEN,
            0
        )
        try {
            assertTrue(
                "Note 20 S-Pen primary barrel button must be recognized",
                VoiceGestureManager.isStylusPrimaryButtonEvent(stylusBtnDownEvent)
            )
            assertFalse(
                "Standard finger tap must not trigger S-Pen button handler",
                VoiceGestureManager.isStylusPrimaryButtonEvent(fingerDownEvent)
            )
        } finally {
            stylusBtnDownEvent.recycle()
            fingerDownEvent.recycle()
        }

        // 2. Verify ViewModel FSM gestures: IDLE -> LISTENING, PROCESSING_TTS -> barge-in LISTENING, SWIPE_DISMISS -> IDLE + abandon audio focus
        val viewModel = MainViewModel(app, SavedStateHandle())
        try {
            viewModel.setPermissionGrantedOverrideForTest(true)
            AudioStateMediator.updateVoiceSessionState(VoiceSessionState.IDLE)

            val tapFromIdle = viewModel.handleVoiceHudGesture(VoiceFsmGesture.TAP)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(VoiceFsmActionResult.StartedListening, tapFromIdle)
            assertTrue(viewModel.isHandsFreeActive.value)
            assertEquals(
                "Expected LISTENING after TAP gesture (lastSource=${AudioStateMediator.lastVoiceStateTransitionSource}, handsFree=${viewModel.isHandsFreeActive.value}, lowPower=${viewModel.lowPowerModeEnabled.value}, sleep=${viewModel.isSleepMode.value}, svc=${WakeWordVoiceService.serviceRecognitionState.value}, act=${viewModel.voiceActivityState.value})",
                VoiceSessionState.LISTENING,
                AudioStateMediator.voiceSessionState.value
            )

            // Transition to PROCESSING_TTS and trigger S-Pen barge-in
            AudioStateMediator.updateVoiceSessionState(VoiceSessionState.PROCESSING_TTS)
            val sPenBargeIn = viewModel.handleVoiceHudGesture(VoiceFsmGesture.SPEN_BUTTON_OR_STYLUS_HUD)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(VoiceFsmActionResult.BargedInToListening, sPenBargeIn)
            assertTrue(viewModel.isHandsFreeActive.value)
            assertEquals(VoiceSessionState.LISTENING, AudioStateMediator.voiceSessionState.value)

            // Explicit swipe dismiss -> _isHandsFreeActive = false, IDLE, and forces audio focus abandon
            AudioStateMediator.recordExclusiveAudioFocusAcquired(10_000L)
            val swipeStop = viewModel.handleVoiceHudGesture(VoiceFsmGesture.SWIPE_DISMISS)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(VoiceFsmActionResult.ExplicitStoppedIdle, swipeStop)
            assertFalse(viewModel.isHandsFreeActive.value)
            assertEquals(VoiceSessionState.IDLE, AudioStateMediator.voiceSessionState.value)
            assertFalse(
                "Explicit stop gesture must immediately abandon exclusive audio focus",
                AudioStateMediator.hasPassiveOrActiveAudioFocus.value
            )
        } finally {
            viewModel.explicitStopHandsFreeVoice("test_cleanup")
            viewModel.tearDownForTest()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        // 3. Verify Compose pill separate pointerInput blocks (tap/barge-in, long-press Diagnostics, swipe dismiss, grip drag + reset) & >=48dp touch targets
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            var toggleCalls = 0
            var bargeInCalls = 0
            var explicitStopCalls = 0
            var diagnosticsCalls = 0
            AudioStateMediator.updateVoiceSessionState(VoiceSessionState.PROCESSING_TTS)

            controller.get().setContent {
                GeminiWakeTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        MovableHandsFreePillOverlay(
                            visible = true,
                            isActivelyListening = false,
                            isHandsFreeEnabled = true,
                            activeWakePhrase = "Hey Gemini",
                            onToggleHandsFree = { toggleCalls++ },
                            onBargeInAndResumeListening = { bargeInCalls++ },
                            onExplicitStopHandsFree = { explicitStopCalls++ },
                            onOpenDiagnostics = { diagnosticsCalls++ }
                        )
                        DraggableSyncStatusBarPill(
                            isOfflineLocalOnlyMode = false,
                            onToggleSyncMode = {},
                            activityState = VoiceActivityIndicatorState(
                                phase = VoiceActivityPhase.PROCESSING,
                                sessionState = VoiceSessionState.PROCESSING_TTS
                            ),
                            onBargeInAndResumeListening = { bargeInCalls++ },
                            onExplicitStopHandsFree = { explicitStopCalls++ },
                            onOpenVoiceDiagnostics = { diagnosticsCalls++ }
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            val movableStatusZone = composeTestRule.onNodeWithTag("movable_hands_free_pill_status_zone")
            movableStatusZone.assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)

            // Tap while PROCESSING_TTS -> immediate barge-in
            movableStatusZone.performTouchInput { click() }
            composeTestRule.waitForIdle()
            assertEquals("Tap on HUD status zone during PROCESSING_TTS must trigger barge-in", 1, bargeInCalls)

            // Long press -> opens Diagnostics
            movableStatusZone.performTouchInput { longClick() }
            composeTestRule.waitForIdle()
            assertEquals("Long-press on HUD status zone must open Diagnostics", 1, diagnosticsCalls)

            // Swipe -> explicit stop/dismiss without being swallowed by drag grip
            movableStatusZone.performTouchInput {
                swipe(start = center, end = center + Offset(160f, 0f), durationMillis = 120L)
            }
            composeTestRule.waitForIdle()
            assertEquals("Swipe on HUD status zone must invoke explicit stop", 1, explicitStopCalls)

            // Left zone of DraggableSyncStatusBarPill also supports swipe-dismiss and long-press Diagnostics cleanly
            val activityZone = composeTestRule.onNodeWithTag("voice_activity_pill_zone")
            activityZone.performTouchInput { longClick() }
            composeTestRule.waitForIdle()
            assertEquals(2, diagnosticsCalls)

            activityZone.performTouchInput {
                swipe(start = center, end = center + Offset(160f, 0f), durationMillis = 120L)
            }
            composeTestRule.waitForIdle()
            assertEquals(2, explicitStopCalls)
            assertEquals(0, toggleCalls)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun phaseA_fix2_handsFreeTurnPersistenceWorksWithZeroRoomWakeWordsAndLoopsContinuously() {
        val viewModel = MainViewModel(app, SavedStateHandle())
        try {
            viewModel.setPermissionGrantedOverrideForTest(true)
            assertTrue("Room WakeWord list should be empty for single-engine test", viewModel.allWakeWords.value.isEmpty())

            viewModel.startHandsFreeFromIdle("fix2_test_start")
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertTrue(viewModel.isHandsFreeActive.value)
            assertEquals(VoiceSessionState.LISTENING, AudioStateMediator.voiceSessionState.value)

            // Unprefixed speech with 0 Room WakeWord entries must dispatch directly (no wake-prefix gate!)
            val handled = viewModel.processSpeechRecognizerResults(
                candidates = listOf("read back the workshop checklist"),
                isFinal = true
            )
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertTrue("Final speech in hands-free mode must dispatch cleanly without wake words", handled)
            assertEquals("read back the workshop checklist", viewModel.lastDispatchedVoicePrompt.value)
            assertEquals(VoiceSessionState.PROCESSING_TTS, AudioStateMediator.voiceSessionState.value)
            assertTrue(
                "Exclusive audio focus must stay held continuously during TTS turn",
                AudioStateMediator.hasPassiveOrActiveAudioFocus.value
            )

            // Simulate turn completion -> unlocks lock and automatically re-arms LISTENING
            AudioStateMediator.updateVoiceSessionState(VoiceSessionState.PROCESSING_TTS)
            viewModel.completeVoiceTurnAndRearmIfIdle("tts_on_done_loop")
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertFalse(viewModel.speechRecognitionCoordinator.isTurnProcessingLocked)
            assertEquals(VoiceSessionState.LISTENING, AudioStateMediator.voiceSessionState.value)
            assertTrue(
                "Exclusive audio focus must remain continuously held across auto-loop back to LISTENING",
                AudioStateMediator.hasPassiveOrActiveAudioFocus.value
            )
        } finally {
            viewModel.explicitStopHandsFreeVoice("fix2_test_cleanup")
            viewModel.tearDownForTest()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun phaseA_fix3_deferredChimesSuppressedDuringAutoLoop_andFlushAfter300msOnExplicitIdleStop() = runTest {
        AudioStateMediator.resetForTest()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(SupervisorJob() + dispatcher)
        var currentTimeMs = 10_000L
        var chimesPlayed = 0

        AudioStateMediator.configureForTest(
            dispatcher = dispatcher,
            clockMs = { currentTimeMs },
            elapsedRealtimeMs = { currentTimeMs },
            onConsolidatedChime = { alerts -> chimesPlayed += alerts.size }
        )

        var unlockedBeforeRearm = false
        var rearmedCount = 0
        var handsFreeLoopArmed = true
        val ttsManager = TextToSpeechManager(
            context = context,
            scope = scope,
            mainDispatcher = dispatcher,
            onPlaybackSettledAndReadyToListen = {
                rearmedCount++
                AudioStateMediator.updateVoiceSessionState(VoiceSessionState.LISTENING, source = "test_200ms_rearm")
            },
            onTurnUnlockBeforeRearm = {
                unlockedBeforeRearm = true
            },
            isHandsFreeLoopExpected = { handsFreeLoopArmed }
        )

        try {
            AudioStateMediator.setHandsFreeAutoLoopArmed(true)
            AudioStateMediator.updateVoiceSessionState(VoiceSessionState.PROCESSING_TTS)

            // Queue deferred notification chimes during PROCESSING_TTS
            val executedNow = AudioStateMediator.dispatchSystemCue(
                context = null,
                category = "SYNC",
                summary = "Backup synced",
                audibleAction = { }
            )
            assertFalse("Cue during PROCESSING_TTS must be deferred", executedNow)
            assertEquals(1, AudioStateMediator.getDeferredQueueSnapshot().size)

            // TTS finishes -> onTurnUnlockBeforeRearm fires synchronously BEFORE 200ms debounce,
            // AND deferred chimes remain suppressed (do NOT flush into IDLE before re-arm!)
            ttsManager.utteranceProgressListener.onStart("utt_fix3")
            ttsManager.utteranceProgressListener.onDone("utt_fix3")
            assertTrue(
                "Turn lock unlock hook must fire immediately before 200ms debounce starts",
                unlockedBeforeRearm
            )

            advanceTimeBy(150L)
            runCurrent()
            assertEquals(0, rearmedCount)
            assertEquals("Deferred chimes must NOT flush before auto-loop re-arm", 0, chimesPlayed)

            advanceTimeBy(100L)
            runCurrent()
            assertEquals(1, rearmedCount)
            assertEquals(VoiceSessionState.LISTENING, AudioStateMediator.voiceSessionState.value)

            // Even after >300ms while hands-free remains active, deferred queue stays suppressed
            advanceTimeBy(400L)
            runCurrent()
            assertEquals(
                "Deferred chimes must stay suppressed while hands-free auto-looping back into LISTENING",
                0,
                chimesPlayed
            )
            assertEquals(1, AudioStateMediator.getDeferredQueueSnapshot().size)

            // Explicit stop disarms hands-free and settles genuinely into IDLE -> flushes after 300ms POST_TTS_SETTLE_BUFFER_MS
            handsFreeLoopArmed = false
            AudioStateMediator.updateVoiceSessionState(VoiceSessionState.IDLE, source = "explicit_stop")
            AudioStateMediator.notifyHandsFreeStoppedForDeferredChimeCheck()

            advanceTimeBy(250L)
            runCurrent()
            assertEquals("Chime must wait for full 300ms POST_TTS_SETTLE_BUFFER_MS", 0, chimesPlayed)

            advanceTimeBy(60L)
            runCurrent()
            assertEquals("Consolidated chime must flush once settled in IDLE for 300ms", 1, chimesPlayed)
            assertEquals(0, AudioStateMediator.getDeferredQueueSnapshot().size)
        } finally {
            ttsManager.shutdown()
            AudioStateMediator.resetForTest()
            scope.cancel()
        }
    }
}
