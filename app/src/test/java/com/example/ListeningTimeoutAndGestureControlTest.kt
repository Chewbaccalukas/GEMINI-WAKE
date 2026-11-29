package com.example

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.ui.components.GestureControlSettingsCard
import com.example.ui.components.ListeningTimeoutSettingsCard
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.voice.HandsFreeVoiceState
import com.example.voice.ProximityGestureController
import com.example.voice.SpeechRecognitionCoordinator
import com.example.voice.WakeWordManager
import com.example.voice.WakeWordManagerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class ListeningTimeoutAndGestureControlTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(AppSettingsManager.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        AppSettingsManager.resetForTest(context)
        AppSettingsManager.ensureInitialized(context)
    }

    @After
    fun tearDown() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun appSettingsManager_listeningTimeoutClampsAndPersists() {
        assertEquals(
            AppSettingsManager.DEFAULT_POST_WAKE_LISTENING_TIMEOUT_SEC,
            AppSettingsManager.getPostWakeListeningTimeoutSec(context)
        )
        assertEquals(15_000L, AppSettingsManager.getPostWakeListeningTimeoutMs(context))

        val clampedLow = AppSettingsManager.setPostWakeListeningTimeoutSec(context, 1)
        assertEquals(AppSettingsManager.MIN_POST_WAKE_LISTENING_TIMEOUT_SEC, clampedLow)
        assertEquals(5, AppSettingsManager.getPostWakeListeningTimeoutSec(context))

        val clampedHigh = AppSettingsManager.setPostWakeListeningTimeoutSec(context, 240)
        assertEquals(AppSettingsManager.MAX_POST_WAKE_LISTENING_TIMEOUT_SEC, clampedHigh)
        assertEquals(60_000L, AppSettingsManager.getPostWakeListeningTimeoutMs(context))

        AppSettingsManager.setPostWakeListeningTimeoutSec(context, 25)
        assertEquals(25, AppSettingsManager.postWakeListeningTimeoutSecState.value)
        assertEquals(25_000L, AppSettingsManager.getPostWakeListeningTimeoutMs(context))
    }

    @Test
    fun wakeWordManager_postWakeListeningTimeoutRevertsActiveStreamingToIdle() {
        AppSettingsManager.setPostWakeListeningTimeoutSec(context, 10)
        val wakeWordManager = WakeWordManager(context)
        try {
            wakeWordManager.setHandsFreeMode(false)
            wakeWordManager.setUserVoiceTurn(true)
            wakeWordManager.transitionToActiveStreaming()
            val startedAt = wakeWordManager.activeStreamingStartedAtMs
            assertTrue(startedAt > 0L)
            assertEquals(WakeWordManagerState.ACTIVE_STREAMING, wakeWordManager.engineState.value)

            // Before timeout expires, stay in active streaming
            assertFalse(
                wakeWordManager.checkPostWakeListeningTimeout(
                    nowMs = startedAt + 6_000L,
                    timeoutMs = AppSettingsManager.getPostWakeListeningTimeoutMs(context)
                )
            )
            assertEquals(WakeWordManagerState.ACTIVE_STREAMING, wakeWordManager.engineState.value)

            // Once timeout elapses without active speech, revert to idle mode cleanly
            assertTrue(
                wakeWordManager.checkPostWakeListeningTimeout(
                    nowMs = startedAt + 10_200L,
                    timeoutMs = AppSettingsManager.getPostWakeListeningTimeoutMs(context)
                )
            )
            assertEquals(WakeWordManagerState.IDLE, wakeWordManager.engineState.value)
            assertEquals(HandsFreeVoiceState.IDLE, wakeWordManager.handsFreeState.value)
            assertFalse(wakeWordManager.isUserVoiceTurn.value)
        } finally {
            wakeWordManager.destroy()
        }
    }

    @Test
    fun speechRecognitionCoordinator_postWakeTimeoutRevertsToIdleWhenSilentAndCancelsOnSpeech() {
        var nowMs = 10_000L
        var revertedToIdleCount = 0
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = testScope,
            mainDispatcher = Dispatchers.Main.immediate,
            clockMs = { nowMs },
            postWakeListeningTimeoutMsProvider = { 5_000L },
            onPostWakeListeningTimeoutRevertedToIdle = { revertedToIdleCount++ }
        )
        try {
            // 1. When silent for the full configured Listening Timeout, coordinator reverts to idle
            coordinator.setInChatDictationMode(true)
            coordinator.armPostWakeIdleTimeout(explicitTimeoutMs = 5_000L, resetStartTime = true)
            assertTrue(coordinator.isPostWakeListeningTimeoutActive.value)

            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5_100L))
            assertFalse(coordinator.isInChatDictationMode)
            assertFalse(coordinator.isPostWakeListeningTimeoutActive.value)
            assertEquals(1, revertedToIdleCount)

            // 2. When speech begins before timeout, post-wake idle timeout cancels cleanly
            coordinator.setInChatDictationMode(true)
            coordinator.armPostWakeIdleTimeout(explicitTimeoutMs = 5_000L, resetStartTime = true)
            assertTrue(coordinator.isPostWakeListeningTimeoutActive.value)
            coordinator.markPostWakeSpeechActivity()
            assertFalse(coordinator.isPostWakeListeningTimeoutActive.value)

            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5_500L))
            assertTrue(coordinator.isInChatDictationMode)
            assertEquals(1, revertedToIdleCount)
        } finally {
            coordinator.destroy()
            testScope.cancel()
        }
    }

    @Test
    fun proximityGestureController_edgeDetectsNearHandOverAcrossSensorRanges() {
        // Verify hardware range thresholds (Samsung ~5cm, Lenovo ~8cm, binary 1cm)
        assertTrue(ProximityGestureController.isDistanceConsideredNear(0.0f, 5.0f))
        assertFalse(ProximityGestureController.isDistanceConsideredNear(5.0f, 5.0f))
        assertTrue(ProximityGestureController.isDistanceConsideredNear(1.5f, 8.0f))
        assertFalse(ProximityGestureController.isDistanceConsideredNear(8.0f, 8.0f))
        assertTrue(ProximityGestureController.isDistanceConsideredNear(0.0f, 1.0f))
        assertFalse(ProximityGestureController.isDistanceConsideredNear(1.0f, 1.0f))

        var fakeNowMs = 1_000L
        var muteTriggerCount = 0
        val controller = ProximityGestureController(
            context = context,
            clockMs = { fakeNowMs },
            onProximityMuteTriggered = { muteTriggerCount++ }
        )

        // When toggle is disabled, proximity samples never mute
        AppSettingsManager.setProximityGestureMuteEnabled(context, false)
        assertFalse(controller.onProximityDistanceSample(0.0f, 5.0f, fakeNowMs))
        assertEquals(0, muteTriggerCount)

        // Enable toggle: FAR -> NEAR edge mutes immediately
        AppSettingsManager.setProximityGestureMuteEnabled(context, true)
        assertFalse(controller.onProximityDistanceSample(5.0f, 5.0f, fakeNowMs))
        assertEquals(0, muteTriggerCount)

        fakeNowMs += 100L
        assertTrue(controller.onProximityDistanceSample(0.0f, 5.0f, fakeNowMs))
        assertEquals(1, muteTriggerCount)
        assertTrue(controller.isProximityNear.value)

        // Holding hand steady on sensor should NOT repeatedly fire mute
        fakeNowMs += 500L
        assertFalse(controller.onProximityDistanceSample(0.0f, 5.0f, fakeNowMs))
        assertEquals(1, muteTriggerCount)

        // Moving hand away (FAR) resets edge; rapid jitter inside cooldown is debounced
        fakeNowMs += 100L
        assertFalse(controller.onProximityDistanceSample(5.0f, 5.0f, fakeNowMs))
        assertFalse(controller.isProximityNear.value)
        fakeNowMs += 100L
        assertFalse(controller.onProximityDistanceSample(0.0f, 5.0f, fakeNowMs))
        assertEquals(1, muteTriggerCount)

        // Reset FAR -> wait past cooldown -> covering again mutes cleanly
        fakeNowMs += 500L
        assertFalse(controller.onProximityDistanceSample(5.0f, 5.0f, fakeNowMs))
        fakeNowMs += 500L
        assertTrue(controller.onProximityDistanceSample(0.0f, 5.0f, fakeNowMs))
        assertEquals(2, muteTriggerCount)
    }

    @Test
    fun settingsScreen_listeningTimeoutSliderAndGestureToggleUpdateStateAndTouchTargets() {
        AppSettingsManager.setPostWakeListeningTimeoutSec(context, 15)
        AppSettingsManager.setProximityGestureMuteEnabled(context, false)

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                SettingsScreen(
                    chats = emptyList(),
                    configuredWakeWords = emptyList(),
                    wakeWordSensitivity = 0.75f,
                    isListening = true,
                    isHandsFreeActive = true,
                    assistantVoiceEnabled = true,
                    onBack = {},
                    onSetWakeWordSensitivity = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        // 1. Scroll to Listening Timeout card & verify >= 48dp touch targets + slider + presets
        composeTestRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("settings_listening_timeout_card"))
        composeTestRule.onNodeWithTag("settings_listening_timeout_card")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_listening_timeout_slider_touch_target")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        composeTestRule.onNodeWithTag("settings_listening_timeout_slider")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(42f) }
        composeTestRule.waitForIdle()
        assertEquals(42, AppSettingsManager.getPostWakeListeningTimeoutSec(context))
        composeTestRule.onNodeWithTag("settings_listening_timeout_value_badge")
            .assertTextContains("42s")

        composeTestRule.onNodeWithTag("settings_listening_timeout_chip_30s")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()
        assertEquals(30, AppSettingsManager.getPostWakeListeningTimeoutSec(context))

        composeTestRule.onNodeWithTag("settings_listening_timeout_reset_button")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()
        assertEquals(
            AppSettingsManager.DEFAULT_POST_WAKE_LISTENING_TIMEOUT_SEC,
            AppSettingsManager.getPostWakeListeningTimeoutSec(context)
        )

        // 2. Scroll to Gesture Control card & verify switch toggle + >= 48dp touch target
        composeTestRule.onNodeWithTag("settings_lazy_column")
            .performScrollToNode(hasTestTag("settings_gesture_control_card"))
        composeTestRule.onNodeWithTag("settings_gesture_control_card")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_gesture_control_switch")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsOff()
            .performClick()
        composeTestRule.waitForIdle()

        assertTrue(AppSettingsManager.isProximityGestureMuteEnabled(context))
        composeTestRule.onNodeWithTag("settings_gesture_control_switch").assertIsOn()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-mdpi")
    fun listeningTimeoutAndGestureCards_renderCleanlyOnTabletViewport() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                Box(modifier = Modifier.width(720.dp).verticalScroll(rememberScrollState())) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        ListeningTimeoutSettingsCard()
                        GestureControlSettingsCard()
                    }
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_listening_timeout_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_listening_timeout_chip_45s")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()
        assertEquals(45, AppSettingsManager.getPostWakeListeningTimeoutSec(context))

        composeTestRule.onNodeWithTag("settings_gesture_control_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_gesture_control_switch")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()
        assertTrue(AppSettingsManager.isProximityGestureMuteEnabled(context))
    }
}
