package com.example.voice

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.ui.components.AdaptiveSyncSettingsCard
import com.example.ui.components.GlobalAdaptiveSyncLowPowerBanner
import com.example.ui.components.GlobalTopBarSyncStatusIndicator
import com.example.ui.components.VoiceOutputSettingsCard
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.BridgeAndSyncTelemetryTracker
import com.example.util.RoomFirestoreSyncHistoryManager
import com.example.util.RoomFirestoreSyncStatusMonitor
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class AdaptiveSyncAndVolumeBoostTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.resetForTest(context)
        AppSettingsManager.ensureInitialized(context)
        BatterySaverMonitorWorker.resetTestingOverrides()
        RoomFirestoreSyncStatusMonitor.resetForTest()
        RoomFirestoreSyncHistoryManager.resetForTesting(context)
        BridgeAndSyncTelemetryTracker.clearSyncErrorsForAutoRecovery()
        WakeAndKeywordCloudSyncEngine.clearSyncErrorState()
    }

    @After
    fun tearDown() {
        composeTestRule.mainClock.autoAdvance = true
        BatterySaverMonitorWorker.resetTestingOverrides()
        RoomFirestoreSyncStatusMonitor.resetForTest()
        RoomFirestoreSyncHistoryManager.resetForTesting(context)
        AppSettingsManager.resetForTest(context)
    }

    @Test
    fun adaptiveSyncTiers_andLowPowerPromptBehavior_coverAllThresholds() {
        // Default Adaptive Sync & Auto-Reset options are ON
        assertTrue(AppSettingsManager.isAdaptiveSyncEnabled(context))
        assertTrue(AppSettingsManager.isAdaptiveSyncAutoResetErrorEnabled(context))
        assertTrue(AppSettingsManager.isAutoResetOverrideOnLowBatteryEnabled(context))

        // 75% unplugged -> GREEN_ABOVE_50, banner hidden, sync active
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 75
        BatterySaverMonitorWorker.isChargingOverrideForTesting = false
        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = false
        var state = BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        assertEquals(AdaptiveSyncBatteryTier.GREEN_ABOVE_50, state.adaptiveSyncTier)
        assertFalse(state.isLowPowerReminderPromptVisible)
        assertFalse(state.isRoomFirestoreSyncPausedByAdaptiveSync)

        // 42% unplugged -> HEALTHY_34_TO_50, banner hidden, sync active
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 42
        state = BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        assertEquals(AdaptiveSyncBatteryTier.HEALTHY_34_TO_50, state.adaptiveSyncTier)
        assertFalse(state.isLowPowerReminderPromptVisible)
        assertFalse(state.isRoomFirestoreSyncPausedByAdaptiveSync)

        // 33% unplugged -> ORANGE_LOW_POWER_33 + dismissible Low Power reminder visible
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 33
        state = BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        assertEquals(AdaptiveSyncBatteryTier.ORANGE_LOW_POWER_33, state.adaptiveSyncTier)
        assertTrue(state.isLowPowerReminderPromptVisible)
        assertFalse(state.isRoomFirestoreSyncPausedByAdaptiveSync)

        // Dismiss once -> stays suppressed while still below 34% in same drop
        BatterySaverMonitorWorker.dismissLowPowerReminderPrompt(context)
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 25
        state = BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        assertFalse(state.isLowPowerReminderPromptVisible)

        // 18% unplugged -> RED_PULSE_BELOW_20 (still >= 15%, not paused)
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 18
        state = BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        assertEquals(AdaptiveSyncBatteryTier.RED_PULSE_BELOW_20, state.adaptiveSyncTier)
        assertFalse(state.isRoomFirestoreSyncPausedByAdaptiveSync)

        // Recover above 33% -> re-arms Low Power reminder for the next drop
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 55
        state = BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        assertEquals(AdaptiveSyncBatteryTier.GREEN_ABOVE_50, state.adaptiveSyncTier)
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 32
        state = BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        assertTrue(state.isLowPowerReminderPromptVisible)

        // 12% unplugged -> PAUSED_CRITICAL_OR_SAVER & sync paused
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 12
        state = BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        assertEquals(AdaptiveSyncBatteryTier.PAUSED_CRITICAL_OR_SAVER, state.adaptiveSyncTier)
        assertTrue(state.isRoomFirestoreSyncPausedByAdaptiveSync)
        assertTrue(BatterySaverMonitorWorker.isLowBatterySyncBlocked(context))

        // Manual Flush & Sync Override with notice
        val flushResult = BatterySaverMonitorWorker.triggerManualFlushAndSyncWithOverride(
            context = context,
            source = "unit_test"
        )
        assertTrue(flushResult.usedLowBatteryOverride)
        assertTrue(flushResult.noticeMessage.contains("Low-Battery Notice"))
        assertTrue(AppSettingsManager.isManualLowBatterySyncOverrideEnabled(context))
        assertFalse(BatterySaverMonitorWorker.isLowBatterySyncBlocked(context))

        // Recover above 15%, then re-enter Battery Saver -> edge-triggered auto-reset clears override
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 45
        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = false
        BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = true
        state = BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        assertFalse(AppSettingsManager.isManualLowBatterySyncOverrideEnabled(context))
        assertTrue(state.isRoomFirestoreSyncPausedByAdaptiveSync)
        assertTrue(BatterySaverMonitorWorker.isLowBatterySyncBlocked(context))
    }

    @Test
    fun adaptiveSyncAutoResetErrorCorrection_clearsStaleSyncErrorsOnRecovery() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val activeNet = cm.activeNetwork
        if (activeNet != null) {
            val caps = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
            Shadows.shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            Shadows.shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            Shadows.shadowOf(cm).setNetworkCapabilities(activeNet, caps)
        }

        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 70
        BatterySaverMonitorWorker.isChargingOverrideForTesting = false
        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = false
        AppSettingsManager.setAdaptiveSyncEnabled(context, true)
        AppSettingsManager.setAdaptiveSyncAutoResetErrorEnabled(context, true)

        BridgeAndSyncTelemetryTracker.recordFirestoreSyncOp(
            latencyMs = 45L,
            operation = "WRITE",
            success = false,
            errorMessage = "Simulated transient Firestore timeout"
        )
        assertFalse(BridgeAndSyncTelemetryTracker.telemetryState.value.lastFirestoreSyncSuccess)

        val state = BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        assertTrue(BridgeAndSyncTelemetryTracker.telemetryState.value.lastFirestoreSyncSuccess)
        assertTrue(state.lastAutoCorrectedErrorSummary?.contains("Auto-reset transient sync error") == true)
    }

    @Test
    fun adaptiveSyncTopBarPill_andGlobalLowPowerBanner_renderAndInteractOnPhone() {
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 12
        BatterySaverMonitorWorker.isChargingOverrideForTesting = false
        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = false
        BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)

        composeTestRule.mainClock.autoAdvance = false
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    Column {
                        GlobalTopBarSyncStatusIndicator(
                            testTag = "test_phone_sync_indicator",
                            compactLabel = true
                        )
                        GlobalAdaptiveSyncLowPowerBanner()
                    }
                }
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeTestRule.mainClock.advanceTimeBy(150L)

            composeTestRule.onNodeWithTag("test_phone_sync_indicator_adaptive_pill")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .assertTextContains("12%", substring = true)

            composeTestRule.onNodeWithTag("global_low_power_reminder_banner")
                .assertIsDisplayed()

            // Tap pill -> Quick Control dialog opens with low-battery notice & Manual Flush & Sync button
            composeTestRule.onNodeWithTag("test_phone_sync_indicator_adaptive_pill").performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeTestRule.mainClock.advanceTimeBy(150L)

            composeTestRule.onNodeWithTag("adaptive_sync_dialog_low_battery_notice").assertIsDisplayed()
            composeTestRule.onNodeWithTag("adaptive_sync_dialog_flush_sync_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()

            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeTestRule.mainClock.advanceTimeBy(150L)
            assertTrue(AppSettingsManager.isManualLowBatterySyncOverrideEnabled(context))

            // Dismiss Low Power reminder banner
            composeTestRule.onNodeWithTag("global_low_power_banner_dismiss_text_button")
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeTestRule.mainClock.advanceTimeBy(350L)
            assertFalse(BatterySaverMonitorWorker.batterySaverUiState.value.isLowPowerReminderPromptVisible)
        } finally {
            composeTestRule.mainClock.autoAdvance = true
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-xhdpi")
    fun adaptiveSyncSettingsCard_andVolumeBoostSwitch_persistToDataStoreOnIdeaTabGen2() {
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 14
        BatterySaverMonitorWorker.isChargingOverrideForTesting = false
        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = false
        BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)

        assertFalse(AppSettingsManager.isTtsVolumeBoostEnabled(context))

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        AdaptiveSyncSettingsCard()
                        VoiceOutputSettingsCard(
                            voiceEngineMode = VoiceEngineMode.GEMINI_ORION,
                            isOrionVoicePlaying = false,
                            onSelectVoiceEngineMode = {},
                            onPlayOrionTestSample = {}
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_adaptive_sync_card").assertIsDisplayed()
            composeTestRule.onNodeWithTag("settings_adaptive_sync_switch")
                .assertIsOn()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("settings_adaptive_sync_auto_reset_error_switch").assertIsOn()
            composeTestRule.onNodeWithTag("settings_adaptive_sync_auto_reset_override_switch").assertIsOn()

            // Trigger manual flush & sync override from Settings card on Lenovo IdeaTab Gen 2
            composeTestRule.onNodeWithTag("settings_adaptive_sync_manual_flush_button")
                .performScrollTo()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()
            assertTrue(AppSettingsManager.isManualLowBatterySyncOverrideEnabled(context))

            // Toggle +3 dB Neural TTS Volume Boost and verify DataStore + SharedPreferences persistence
            composeTestRule.onNodeWithTag("voice_card_volume_boost_switch")
                .performScrollTo()
                .assertIsDisplayed()
                .assertIsOff()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .performClick()

            composeTestRule.waitForIdle()
            assertTrue(AppSettingsManager.isTtsVolumeBoostEnabled(context))
            assertTrue(AppSettingsManager.ttsVolumeBoostEnabled.value)
            composeTestRule.onNodeWithTag("voice_card_volume_boost_switch").assertIsOn()
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        // Verify persisted state survives re-initialization from backing storage
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        AppSettingsManager.ensureInitialized(context)
        assertTrue(AppSettingsManager.isTtsVolumeBoostEnabled(context))
        assertEquals(300, AppSettingsManager.TTS_VOLUME_BOOST_MILLIBELS)
    }
}
