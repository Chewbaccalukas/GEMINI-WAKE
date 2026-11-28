package com.example.navigation

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.ui.MainViewModel
import com.example.ui.cancelPendingDictionaryConfirmation
import com.example.ui.evaluateAndExecuteKeywordDictionaryForSpokenInput
import com.example.ui.components.DraggableSyncStatusBarPill
import com.example.ui.theme.AppTheme
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.voice.AudioStateMediator
import com.example.voice.KeywordAppFunction
import com.example.voice.KeywordDictionaryRule
import com.example.voice.KeywordMatchMode
import com.example.voice.KeywordTargetType
import com.example.voice.UtteranceShapeFilter
import com.example.voice.UtteranceShapeResult
import com.example.voice.VoiceActivityIndicatorState
import com.example.voice.VoiceActivityPhase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class Upgrade1UtteranceAndNavigationGateTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
        AudioStateMediator.setNonAuditoryNavigationGateActive(false)
        AudioStateMediator.setIsolatedModalActive("non_auditory_navigation_gate", false)
        AudioStateMediator.setIsolatedModalActive("dictionary_confirmation", false)
    }

    @After
    fun tearDown() {
        composeTestRule.mainClock.autoAdvance = true
        AudioStateMediator.setNonAuditoryNavigationGateActive(false)
        AudioStateMediator.setIsolatedModalActive("non_auditory_navigation_gate", false)
        AudioStateMediator.setIsolatedModalActive("dictionary_confirmation", false)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun utteranceShapeFilter_ignoresSpeculativePartial_unlessFinalOrSilenceAtLeast250ms() {
        val speculative = UtteranceShapeFilter.evaluate(
            transcript = "open settings",
            keyword = "open settings",
            isFinal = false,
            silenceDurationMs = 180L
        )
        assertTrue(speculative is UtteranceShapeResult.IgnoredSpeculativePartial)
        assertFalse(speculative.isAccepted)

        val boundaryStabilized = UtteranceShapeFilter.evaluate(
            transcript = "open settings",
            keyword = "open settings",
            isFinal = false,
            silenceDurationMs = 250L
        )
        assertTrue(boundaryStabilized is UtteranceShapeResult.Accepted)
        assertTrue(boundaryStabilized.isAccepted)

        val finalPacket = UtteranceShapeFilter.evaluate(
            transcript = "open settings",
            keyword = "open settings",
            isFinal = true,
            silenceDurationMs = 0L
        )
        assertTrue(finalPacket is UtteranceShapeResult.Accepted)
        assertTrue(finalPacket.isAccepted)
    }

    @Test
    fun utteranceShapeFilter_enforcesS1AndS2_andRejects14WordIndex8AsConversationalBleed() {
        // S1: TotalTokens <= 6 (6 words, keyword at index 4)
        val shortTail = UtteranceShapeFilter.evaluate(
            transcript = "please go ahead and open settings",
            keyword = "open settings",
            isFinal = true
        )
        assertTrue(shortTail is UtteranceShapeResult.Accepted)
        assertEquals(6, shortTail.totalTokens)
        assertEquals(4, shortTail.keywordIndex)

        // S2: Long sentence (> 6 words) with keyword within [0, 1, 2]
        val leadingLong = UtteranceShapeFilter.evaluate(
            transcript = "please open settings so I can adjust microphone sensitivity before calling the client",
            keyword = "open settings",
            isFinal = true
        )
        assertTrue(leadingLong is UtteranceShapeResult.Accepted)
        assertEquals(1, leadingLong.keywordIndex)

        // Prompt invariant example: 14 words and keyword at index 8 -> ConversationalBleed
        val sentence14WordsIndex8 =
            "we talked during the morning standup meeting about deploy notes and action items today"
        val bleed = UtteranceShapeFilter.evaluate(
            transcript = sentence14WordsIndex8,
            keyword = "deploy",
            isFinal = true
        )
        assertTrue("Expected ConversationalBleed, got $bleed", bleed is UtteranceShapeResult.ConversationalBleed)
        assertFalse(bleed.isAccepted)
        assertEquals(14, bleed.totalTokens)
        assertEquals(8, bleed.keywordIndex)
    }

    @Test
    fun nonAuditoryNavigationGate_tracksProgress0To1Across1500ms_andEnforcesAcousticSilence() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val gate = NonAuditoryNavigationGate(dispatcher = dispatcher, tickIntervalMs = 50L)
        var executed = false

        gate.triggerGate(
            scope = this,
            targetLabel = "Open App Settings",
            isDestructive = false,
            snapshot = PromptBufferSnapshot(
                text = "Draft message untouched",
                selectionStart = 5,
                selectionEnd = 12
            ),
            onConfirmExecute = { executed = true }
        )

        // At start: progress = 0.0f, acoustic silence locked
        val initial = gate.gateState.value
        assertTrue(initial.isActive)
        assertEquals(0.0f, initial.progress, 0.001f)
        assertEquals(1500L, initial.remainingMs)
        assertTrue(initial.acousticSilenceEnforced)
        assertTrue(AudioStateMediator.isNonAuditoryNavigationGateLocked())
        assertTrue(AudioStateMediator.shouldSuppressAudibleFeedback())
        assertFalse(executed)

        // Mid-countdown at 750ms: progress = 0.5f, still silent
        advanceTimeBy(750L)
        runCurrent()
        val mid = gate.gateState.value
        assertTrue(mid.isActive)
        assertEquals(0.5f, mid.progress, 0.05f)
        assertEquals(750L, mid.remainingMs)
        assertTrue(AudioStateMediator.isNonAuditoryNavigationGateLocked())
        assertFalse(executed)

        // At 1500ms: confirms execution, progress = 1.0f, releases silence lock
        advanceTimeBy(750L)
        runCurrent()
        val completed = gate.gateState.value
        assertFalse(completed.isActive)
        assertEquals(1.0f, completed.progress, 0.001f)
        assertEquals(0L, completed.remainingMs)
        assertEquals(GateStatus.CONFIRMED, completed.status)
        assertTrue(executed)
        assertFalse(AudioStateMediator.isNonAuditoryNavigationGateLocked())
    }

    @Test
    fun nonAuditoryNavigationGate_physicalTapAndVocalBailOutsPreservePromptAndSelection() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val gate = NonAuditoryNavigationGate(dispatcher = dispatcher, tickIntervalMs = 50L)

        // 1. Physical tap bail-out
        var restoredTap: PromptBufferSnapshot? = null
        var executedTap = false
        val originalSnapshot = PromptBufferSnapshot(
            text = "Keep my quarterly proposal intact",
            selectionStart = 8,
            selectionEnd = 17,
            dictationSegments = listOf("Keep my quarterly", "proposal intact"),
            previewText = "Keep my quarterly proposal intact",
            wasDictating = true
        )
        gate.triggerGate(
            scope = this,
            targetLabel = "Open History",
            snapshot = originalSnapshot,
            onRestoreSnapshot = { restoredTap = it },
            onConfirmExecute = { executedTap = true }
        )
        advanceTimeBy(400L)
        runCurrent()
        assertTrue(gate.cancelByTap())
        assertFalse(executedTap)
        assertFalse(gate.gateState.value.isActive)
        assertEquals(GateStatus.CANCELLED, gate.gateState.value.status)
        assertEquals("Keep my quarterly proposal intact", restoredTap?.text)
        assertEquals(8, restoredTap?.selectionStart)
        assertEquals(17, restoredTap?.selectionEnd)
        assertEquals(listOf("Keep my quarterly", "proposal intact"), restoredTap?.dictationSegments)
        assertFalse(AudioStateMediator.isNonAuditoryNavigationGateLocked())

        // 2. Vocal bail-outs ("cancel", "abort", "back")
        for (keyword in listOf("cancel", "abort", "back")) {
            var restoredVocal: PromptBufferSnapshot? = null
            var executedVocal = false
            gate.triggerGate(
                scope = this,
                targetLabel = "Open Workspace",
                snapshot = originalSnapshot,
                onRestoreSnapshot = { restoredVocal = it },
                onConfirmExecute = { executedVocal = true }
            )
            advanceTimeBy(250L)
            runCurrent()
            assertTrue("Expected vocal cancel for '$keyword'", gate.onIncomingSpeech(keyword, isFinal = true))
            assertFalse(executedVocal)
            assertEquals(GateStatus.CANCELLED, gate.gateState.value.status)
            assertEquals(originalSnapshot.text, restoredVocal?.text)
            assertEquals(originalSnapshot.selectionStart, restoredVocal?.selectionStart)
            assertEquals(originalSnapshot.selectionEnd, restoredVocal?.selectionEnd)
        }
    }

    @Test
    fun nonAuditoryNavigationGate_destructiveTargetCancelsSafelyOn1500msTimeout() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val gate = NonAuditoryNavigationGate(dispatcher = dispatcher, tickIntervalMs = 50L)
        var executed = false
        var timedOut = false
        var restored: PromptBufferSnapshot? = null

        val snapshot = PromptBufferSnapshot(text = "Unsent important notes", selectionStart = 6, selectionEnd = 22)
        gate.triggerGate(
            scope = this,
            targetLabel = "Clear Active Chat History",
            isDestructive = true,
            snapshot = snapshot,
            onRestoreSnapshot = { restored = it },
            onConfirmExecute = { executed = true },
            onCancelled = { _, wasTimeout, _ -> timedOut = wasTimeout }
        )

        advanceTimeBy(1500L)
        runCurrent()

        assertFalse(executed)
        assertTrue(timedOut)
        assertEquals(GateStatus.TIMED_OUT, gate.gateState.value.status)
        assertEquals("Unsent important notes", restored?.text)
        assertEquals(6, restored?.selectionStart)
        assertEquals(22, restored?.selectionEnd)
    }

    @Test
    fun draggablePill_displaysGateStateProgressAndCancelsOnTap() {
        var tappedCancel = false
        val gateState = GateState(
            isActive = true,
            progress = 0.4f,
            remainingMs = 900L,
            totalDurationMs = 1500L,
            targetLabel = "Open App Settings",
            isDestructive = false,
            status = GateStatus.COUNTING_DOWN
        )

        composeTestRule.mainClock.autoAdvance = false
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme(appTheme = AppTheme.DARK) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        DraggableSyncStatusBarPill(
                            isOfflineLocalOnlyMode = false,
                            onToggleSyncMode = {},
                            activityState = VoiceActivityIndicatorState(phase = VoiceActivityPhase.PROCESSING),
                            gateState = gateState,
                            onCancelPendingConfirmation = { tappedCancel = true }
                        )
                    }
                }
            }
            composeTestRule.mainClock.advanceTimeBy(200L)

            val zone = composeTestRule.onNodeWithTag("voice_activity_pill_zone")
            zone.assertIsDisplayed()
            zone.assertWidthIsAtLeast(48.dp)
            zone.assertHeightIsAtLeast(48.dp)

            composeTestRule.onNodeWithTag("voice_activity_pill_label", useUnmergedTree = true)
                .assertTextContains("Cancel (0.9s)", substring = true)
            composeTestRule.onNodeWithTag("voice_activity_pill_countdown_progress", useUnmergedTree = true)
                .assertIsDisplayed()

            zone.performClick()
            composeTestRule.mainClock.advanceTimeBy(100L)
            assertTrue(tappedCancel)
        } finally {
            composeTestRule.mainClock.autoAdvance = true
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun mainViewModel_wiresNavigationGateStateWithSelectionPreservationOnCancel() {
        val app = context.applicationContext as Application
        val settingsRule = KeywordDictionaryRule(
            id = "rule_upgrade1_settings",
            keyword = "open settings",
            matchMode = KeywordMatchMode.WHOLE_WORD,
            targetType = KeywordTargetType.APP_FUNCTION,
            functionType = KeywordAppFunction.OPEN_SETTINGS
        )
        AppSettingsManager.upsertKeywordDictionaryRule(context, settingsRule)

        val vm = MainViewModel(app)
        try {
            vm.syncActivePromptInputState("Important unsent prompt", selectionStart = 3, selectionEnd = 14)
            vm._currentDraftText.value = "Important unsent prompt"

            val triggered = vm.evaluateAndExecuteKeywordDictionaryForSpokenInput("open settings")
            assertTrue(triggered)
            assertTrue(vm.navigationGateState.value.isActive)
            assertTrue(AudioStateMediator.isNonAuditoryNavigationGateLocked())

            assertTrue(vm.nonAuditoryNavigationGate.onIncomingSpeech("abort", isFinal = true))
            assertFalse(vm.navigationGateState.value.isActive)
            assertFalse(AudioStateMediator.isNonAuditoryNavigationGateLocked())
            assertEquals("Important unsent prompt", vm.currentDraftText.value)
            assertEquals(3, vm.restoredPromptBufferEvent.value?.selectionStart)
            assertEquals(14, vm.restoredPromptBufferEvent.value?.selectionEnd)
        } finally {
            vm.cancelPendingDictionaryConfirmation(reason = "test_cleanup")
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
