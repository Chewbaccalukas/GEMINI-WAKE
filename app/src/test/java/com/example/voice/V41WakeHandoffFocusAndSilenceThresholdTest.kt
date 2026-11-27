package com.example.voice

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.os.Bundle
import android.os.Looper
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.BuildConfig
import com.example.data.db.AppDatabase
import com.example.ui.*
import com.example.ui.MainViewModel
import com.example.ui.components.ChatInputBar
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.ReplyNotificationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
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

/**
 * Unified v41.0 verification suite targeting Samsung Galaxy Note 20 5G (`SM-N981U`,
 * `w412dp-h915dp-xxhdpi`, SDK 34) and Lenovo Idea Tab Gen 2 (SDK 34):
 * 1. `versionCode = 44` / `versionName = "44.0"` and Room Schema `v29` invariants.
 * 2. Protected 180ms wake-to-dictation handoff latch (`SET_DICTATION_FALSE_BLOCKED_BY_WAKE_LATCH`),
 *    idempotent `setProcessingState(true)` deduplication, and zero 15s `PROCESSING` lockouts.
 * 3. Fast 150ms `WINDOW_FOCUS_DEBOUNCE_MS` focus-return re-arm (`DICTATING` & `PASSIVE_LISTENING`)
 *    plus wake-prefix stripping while already in `DICTATING` without aborting dictation.
 * 4. Configurable dictation silence threshold (`Off`..`15s`, `5s` default), keep-listening rollover,
 *    system notification posting/dismissal, and inline composer hint + `>= 48dp` quick actions.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class V41WakeHandoffFocusAndSilenceThresholdTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var app: Application
    private lateinit var context: Context

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app.applicationContext
        AppSettingsManager.ensureInitialized(context)
        AppSettingsManager.setDictationSilenceThresholdSec(
            context,
            AppSettingsManager.DEFAULT_DICTATION_SILENCE_THRESHOLD_SEC
        )
        ReplyNotificationHelper.dismissDictationSilencePromptNotification(context)
        Shadows.shadowOf(app).grantPermissions(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.POST_NOTIFICATIONS
        )
    }

    @After
    fun tearDown() {
        ReplyNotificationHelper.dismissDictationSilencePromptNotification(context)
        AppSettingsManager.setDictationSilenceThresholdSec(
            context,
            AppSettingsManager.DEFAULT_DICTATION_SILENCE_THRESHOLD_SEC
        )
    }

    @Test
    fun version41_packageId_andRoomSchema29_areIntact() {
        assertEquals("com.aistudio.geminiwake.vztrkq", BuildConfig.APPLICATION_ID)
        assertEquals(59, BuildConfig.VERSION_CODE)
        assertEquals("58.1", BuildConfig.VERSION_NAME)

        val memDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .build()
        try {
            assertEquals(29, memDb.openHelper.writableDatabase.version)
        } finally {
            memDb.close()
        }
    }

    @Test
    fun wakeToDictationHandoffLatch_survivesIntermediateStops_andForcedCancelNeverLocksProcessingFor15s() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(testDispatcher)
        var simulatedClockMs = 10_000L

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            mainDispatcher = testDispatcher,
            clockMs = { simulatedClockMs },
            hasRecordAudioPermission = { true },
            hasActiveWindowFocus = { true },
            isContinuousModeEnabled = { true },
            autoStartOnWindowFocus = true
        )

        // 1. Deduplicate redundant setProcessingState(true) calls so watchdog & trace are never spammed 3x
        coordinator.clearTraceHistory()
        coordinator.setProcessingState(true)
        coordinator.setProcessingState(true)
        coordinator.setProcessingState(true)
        val setProcessingTrueLogs = coordinator.traceHistory.value.count {
            it.contains("SET_PROCESSING_STATE") && it.contains("processing=true")
        }
        assertEquals(
            "Redundant setProcessingState(true) calls must be deduplicated",
            1,
            setProcessingTrueLogs
        )
        coordinator.setProcessingState(false)
        assertFalse(coordinator.isProcessing)

        // 2. Simulate passive wake word onResults unwinding -> 180ms deferred wake-to-dictation handoff
        val wakeBundle = Bundle().apply {
            putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("Hey Gemini"))
        }
        coordinator.recognitionListener.onResults(wakeBundle)
        simulatedClockMs += 20L

        val startedDeferred = coordinator.startDictation(userInitiated = false)
        assertTrue(startedDeferred)
        assertTrue(coordinator.isWakeHandoffLatched)
        assertTrue(coordinator.isInChatDictationMode)

        // Simulate concurrent Chat screen transition calling setInChatDictationMode(false) & non-intentional stopListening
        coordinator.setInChatDictationMode(false)
        coordinator.stopListening(markIntentionallyPaused = false)
        assertTrue(
            "Intermediate screen-transition stop must not clear isInChatDictationMode while 180ms wake handoff is latched",
            coordinator.isInChatDictationMode
        )
        assertTrue(
            coordinator.traceHistory.value.any { it.contains("SET_DICTATION_FALSE_BLOCKED_BY_WAKE_LATCH") }
        )

        // Advance past 180ms settle window: handoff fires cleanly without WAKE_TO_DICTATION_HANDOFF_CANCELLED_AT_FIRE
        simulatedClockMs += 200L
        testScheduler.advanceTimeBy(SpeechRecognitionCoordinator.WAKE_TO_DICTATION_SETTLE_DELAY_MS + 40L)
        testScheduler.runCurrent()

        assertTrue(
            coordinator.traceHistory.value.any { it.contains("WAKE_TO_DICTATION_HANDOFF_FIRING") }
        )
        assertFalse(
            "Protected wake handoff must not abort with WAKE_TO_DICTATION_HANDOFF_CANCELLED_AT_FIRE",
            coordinator.traceHistory.value.any { it.contains("WAKE_TO_DICTATION_HANDOFF_CANCELLED_AT_FIRE") }
        )

        // 3. Verify that even if a deferred handoff IS explicitly force-cleared while stale isProcessing=true,
        // WAKE_TO_DICTATION_HANDOFF_CANCELLED_AT_FIRE immediately resets isProcessing=false and schedules passive rearm
        coordinator.stopListening(markIntentionallyPaused = false)
        coordinator.recognitionListener.onResults(wakeBundle)
        simulatedClockMs += 10L
        coordinator.startDictation(userInitiated = false)
        assertTrue(coordinator.isWakeHandoffLatched)
        coordinator.setInChatDictationMode(false, forceClearWakeLatch = true)

        simulatedClockMs += 200L
        testScheduler.advanceTimeBy(SpeechRecognitionCoordinator.WAKE_TO_DICTATION_SETTLE_DELAY_MS + 40L)
        testScheduler.runCurrent()

        assertFalse("Forced handoff cancellation must never leave isProcessing stuck true", coordinator.isProcessing)
        assertTrue(
            "Hands-free passive listening must schedule immediate rearm after cancelled handoff",
            coordinator.hasPendingRestart || coordinator.isListening.value
        )

        // 4. Verify PROCESSING_WATCHDOG_TIMEOUT_RECOVERY clears stale isInputFocusPaused and schedules restart
        coordinator.stopListening(markIntentionallyPaused = false)
        coordinator.setInputFocusPaused(true)
        coordinator.setProcessingState(true)
        testScheduler.advanceTimeBy(SpeechRecognitionCoordinator.PROCESSING_WATCHDOG_TIMEOUT_MS + 100L)
        testScheduler.runCurrent()

        assertFalse(coordinator.isProcessing)
        assertFalse(
            "PROCESSING_WATCHDOG_TIMEOUT_RECOVERY must clear stale isInputFocusPaused when resuming passive listening",
            coordinator.isInputFocusPaused
        )
        assertTrue(
            coordinator.traceHistory.value.any { it.contains("PROCESSING_WATCHDOG_TIMEOUT_RECOVERY") }
        )
    }

    @Test
    fun windowFocus150msFastRearm_andWakePhraseSpokenDuringDictating_stripsPrefixWithoutAborting() = runTest {
        assertEquals(150L, SpeechRecognitionCoordinator.WINDOW_FOCUS_DEBOUNCE_MS)
        assertEquals(150L, WakeWordManager.WINDOW_FOCUS_DEBOUNCE_MS)

        val testDispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(testDispatcher)
        var simulatedClockMs = 50_000L
        var keepChatDictation = true
        val partialUpdates = mutableListOf<String>()

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            mainDispatcher = testDispatcher,
            clockMs = { simulatedClockMs },
            hasRecordAudioPermission = { true },
            hasActiveWindowFocus = { true },
            isContinuousModeEnabled = { true },
            shouldKeepContinuousChatDictation = { keepChatDictation },
            autoStartOnWindowFocus = true,
            dictationSilenceThresholdMsProvider = { 5_000L },
            onPartialTranscripts = { candidates ->
                candidates.firstOrNull()?.let { partialUpdates.add(it) }
            }
        )

        // 1. Fast 150ms focus return into DICTATING without recreating SpeechRecognizer
        coordinator.setInChatDictationMode(true)
        val initialRecreations = coordinator.recognizerRecreationCount
        coordinator.setWindowFocused(false)
        assertTrue(coordinator.isTransientFocusLoss)

        coordinator.setWindowFocused(true)
        assertFalse(coordinator.isTransientFocusLoss)
        testScheduler.advanceTimeBy(160L)
        testScheduler.runCurrent()

        assertTrue(
            coordinator.traceHistory.value.any {
                it.contains("SET_WINDOW_FOCUSED_REARM") && it.contains("mode=DICTATING") && it.contains("150ms")
            }
        )
        assertEquals(initialRecreations, coordinator.recognizerRecreationCount)
        assertTrue(coordinator.isInChatDictationMode)

        // 2. Speaking bare wake phrase ("Hey Jimmy") while already in DICTATING keeps dictation open without aborting
        val bareWakeBundle = Bundle().apply {
            putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("Hey Jimmy"))
        }
        coordinator.recognitionListener.onResults(bareWakeBundle)
        assertTrue(
            "Speaking a wake phrase while already in DICTATING must never abort dictation",
            coordinator.isInChatDictationMode
        )
        assertTrue(
            coordinator.traceHistory.value.any { it.contains("DICTATION_WAKE_PREFIX_STRIPPED_KEEP_LISTENING") }
        )

        // 3. Speaking wake phrase + dictation text ("Hey Gemini deploy release 41") strips wake prefix and appends content
        val prefixedDictationBundle = Bundle().apply {
            putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("Hey Gemini deploy release 41"))
        }
        coordinator.recognitionListener.onResults(prefixedDictationBundle)
        assertEquals("deploy release 41", coordinator.buildCombinedDictationTranscript())
        assertTrue(partialUpdates.last().contains("deploy release 41"))
        assertFalse(partialUpdates.last().lowercase().contains("hey gemini"))

        // 4. Fast 150ms focus return into PASSIVE_LISTENING when active Chat dictation is off
        keepChatDictation = false
        coordinator.setInChatDictationMode(false, forceClearWakeLatch = true)
        coordinator.stopListening(markIntentionallyPaused = false)
        coordinator.setWindowFocused(false)
        coordinator.setWindowFocused(true)
        testScheduler.advanceTimeBy(160L)
        testScheduler.runCurrent()

        assertTrue(
            coordinator.traceHistory.value.any {
                it.contains("SET_WINDOW_FOCUSED_REARM") && it.contains("mode=PASSIVE_LISTENING") && it.contains("150ms")
            }
        )
    }

    @Test
    fun dictationSilenceThreshold_keepsListeningAcrossRollovers_postsNotification_andClearsOnSpeechOrInput() {
        assertEquals(5, AppSettingsManager.DEFAULT_DICTATION_SILENCE_THRESHOLD_SEC)
        assertEquals(listOf(0, 3, 5, 8, 10, 15), AppSettingsManager.PRESET_DICTATION_SILENCE_THRESHOLDS_SEC)
        assertEquals(5, AppSettingsManager.getDictationSilenceThresholdSec(context))
        assertEquals(15, AppSettingsManager.setDictationSilenceThresholdSec(context, 99))
        assertEquals(0, AppSettingsManager.setDictationSilenceThresholdSec(context, -4))
        assertEquals(5, AppSettingsManager.setDictationSilenceThresholdSec(context, 5))

        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNotificationManager = Shadows.shadowOf(notificationManager)
        notificationManager.cancelAll()

        val testScheduler = TestCoroutineScheduler()
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + testDispatcher)
        var simulatedClockMs = 100_000L
        val promptEvents = mutableListOf<Pair<Boolean, Long>>()

        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            mainDispatcher = testDispatcher,
            clockMs = { simulatedClockMs },
            hasRecordAudioPermission = { true },
            hasActiveWindowFocus = { true },
            isContinuousModeEnabled = { true },
            dictationSilenceThresholdMsProvider = {
                AppSettingsManager.getDictationSilenceThresholdSec(context) * 1000L
            },
            onDictationSilencePromptChanged = { active, thresholdMs ->
                promptEvents.add(active to thresholdMs)
                if (active) {
                    ReplyNotificationHelper.notifyDictationSilencePrompt(
                        context = context,
                        thresholdSec = (thresholdMs / 1000L).toInt(),
                        chatId = 7L,
                        chatTitle = "Workbench",
                        hasDraftText = true
                    )
                } else {
                    ReplyNotificationHelper.dismissDictationSilencePromptNotification(context)
                }
            }
        )

        try {
            coordinator.setInChatDictationMode(true)
            coordinator.recognitionListener.onReadyForSpeech(Bundle())
            assertTrue(coordinator.isInChatDictationMode)
            assertFalse(coordinator.isDictationSilencePromptActive.value)

            // Simulate an OS recognizer silence rollover at 3.2s (< 5.0s threshold): dictation MUST stay open and prompt is not active yet
            simulatedClockMs += 3_200L
            testScheduler.advanceTimeBy(3_200L)
            coordinator.recognitionListener.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
            assertTrue(
                "Dictation must keep listening across ERROR_SPEECH_TIMEOUT when silence threshold > 0",
                coordinator.isInChatDictationMode
            )
            assertFalse(coordinator.isDictationSilencePromptActive.value)
            assertTrue(
                coordinator.traceHistory.value.any { it.contains("DICTATION_SILENCE_KEEP_LISTENING_ROLLOVER") }
            )

            // Advance remaining 1.9s+ to cross the 5.0s cumulative silence threshold
            simulatedClockMs += 1_900L
            testScheduler.advanceTimeBy(1_900L)
            testScheduler.runCurrent()

            assertTrue(
                "Silence prompt must activate after 5 seconds of continuous silence while keeping dictation active",
                coordinator.isDictationSilencePromptActive.value
            )
            assertTrue("Dictation must remain active when silence prompt triggers", coordinator.isInChatDictationMode)
            assertTrue(promptEvents.any { it.first && it.second == 5_000L })
            assertTrue(
                "System notification 44000 must be posted when silence threshold is reached",
                shadowNotificationManager.allNotifications.any {
                    it.extras.getString("android.title")?.contains("Dictation still listening", ignoreCase = true) == true
                }
            )

            // Resuming speech immediately clears the silence prompt AND dismisses the notification while staying in dictation
            simulatedClockMs += 400L
            val partialBundle = Bundle().apply {
                putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("continuing my thought"))
            }
            coordinator.recognitionListener.onPartialResults(partialBundle)
            assertFalse(
                "Resumed speech must immediately clear isDictationSilencePromptActive",
                coordinator.isDictationSilencePromptActive.value
            )
            assertEquals(0, shadowNotificationManager.allNotifications.size)
            assertTrue(coordinator.isInChatDictationMode)

            // Trigger silence prompt a second time and verify manual keyboard typing also clears it immediately
            simulatedClockMs += 5_100L
            testScheduler.advanceTimeBy(5_100L)
            testScheduler.runCurrent()
            assertTrue(coordinator.isDictationSilencePromptActive.value)

            simulatedClockMs += 100L
            coordinator.notifyManualComposerActivityDuringDictation()
            assertFalse(
                "Manual composer typing must immediately clear isDictationSilencePromptActive",
                coordinator.isDictationSilencePromptActive.value
            )
        } finally {
            coordinator.stopListening(markIntentionallyPaused = true)
            scope.cancel()
        }
    }

    @Test
    fun chatInputBarSilencePromptUi_andMainViewModelQuickActions_meet48dpTouchTargetsOnNote20() {
        var stopClicks = 0
        var sendClicks = 0
        var textState by mutableStateOf(TextFieldValue("Draft spoken before pause"))

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    ChatInputBar(
                        inputText = textState,
                        onInputChange = { textState = it },
                        onSend = { sendClicks++ },
                        attachedMediaUris = emptyList(),
                        onAddMedia = {},
                        onRemoveMedia = {},
                        isGenerating = false,
                        isSending = false,
                        isInChatDictationActive = true,
                        onToggleInChatDictation = {},
                        isSilencePromptActive = true,
                        silenceThresholdSec = 5,
                        onStopDictationFromSilencePrompt = { stopClicks++ },
                        onSendFromSilencePrompt = { sendClicks++ }
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("dictation_silence_prompt_strip").assertIsDisplayed()
            composeTestRule.onNodeWithTag("dictation_silence_inline_hint")
                .assertIsDisplayed()
                .assertTextContains("Still listening (5s silent)", substring = true)

            composeTestRule.onNodeWithTag("dictation_silence_stop_button")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, stopClicks)

            composeTestRule.onNodeWithTag("dictation_silence_send_button")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, sendClicks)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        // Verify MainViewModel silence threshold persistence + stopDictationFromSilencePrompt cleanup
        val vm = MainViewModel(app)
        try {
            vm.setDictationSilenceThresholdSec(8)
            assertEquals(8, vm.dictationSilenceThresholdSec.value)
            assertEquals(8, AppSettingsManager.getDictationSilenceThresholdSec(context))

            vm.speechRecognitionCoordinator.setInChatDictationMode(true)
            val draftBundle = Bundle().apply {
                putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf("Keep this draft safe"))
            }
            vm.speechRecognitionCoordinator.recognitionListener.onResults(draftBundle)
            val preserved = vm.stopDictationFromSilencePrompt()
            assertEquals("Keep this draft safe", preserved)
            assertFalse(vm.isInChatDictationActive.value)
            assertFalse(vm.speechRecognitionCoordinator.isInChatDictationMode)
        } finally {
            AppSettingsManager.setDictationSilenceThresholdSec(context, 5)
            vm.cleanShutdown(null)
        }
    }
}
