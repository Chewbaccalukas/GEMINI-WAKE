package com.example.voice

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.AppRoutes
import com.example.Screen
import com.example.navigation.AppRouteRegistry
import com.example.ui.screens.HiddenSyncDiagnosticsScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.BridgeAndSyncTelemetryTracker
import com.example.util.RoomFirestoreSyncHistoryManager
import com.example.util.RoomFirestoreSyncOutcome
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class HiddenSyncDiagnosticsTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
        BatterySaverMonitorWorker.resetTestingOverrides()
        BridgeAndSyncTelemetryTracker.resetForTest()
        RoomFirestoreSyncStatusMonitor.resetForTest()
        RoomFirestoreSyncHistoryManager.resetForTesting(context)
        RoomFirestoreSyncHistoryManager.initialize(context)
    }

    @After
    fun tearDown() {
        BatterySaverMonitorWorker.resetTestingOverrides()
        BridgeAndSyncTelemetryTracker.resetForTest()
        RoomFirestoreSyncStatusMonitor.resetForTest()
        RoomFirestoreSyncHistoryManager.resetForTesting(context)
    }

    @Test
    fun syncHistoryManager_capturesBatteryStatusAtSyncTimeAndPersistsJson() {
        // 1. High battery, AC charging -> SYNCED
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 82
        BatterySaverMonitorWorker.isChargingOverrideForTesting = true
        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = false
        RoomFirestoreSyncHistoryManager.chargeSourceOverrideForTesting = "AC"

        BridgeAndSyncTelemetryTracker.recordFirestoreSyncOp(
            latencyMs = 45L,
            operation = "SAVE_CHAT",
            success = true,
            queuedOffline = false,
            docPath = "users/u1/chats/chat_1",
            context = context,
            summary = "Saved chat_1 to Cloud Firestore"
        )

        // 2. Low battery 18%, Battery Saver ON -> OFFLINE_QUEUED
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 18
        BatterySaverMonitorWorker.isChargingOverrideForTesting = false
        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = true
        RoomFirestoreSyncHistoryManager.chargeSourceOverrideForTesting = "Battery"

        RoomFirestoreSyncHistoryManager.recordSyncEvent(
            context = context,
            operation = "WAKE_KEYWORD_CLOUD_SYNC",
            docPath = "users/u1/wake_words",
            outcome = RoomFirestoreSyncOutcome.OFFLINE_QUEUED,
            latencyMs = 12L,
            summary = "Queued wake-word delta while offline"
        )

        // 3. Critical battery 12%, Battery Saver ON -> FAILED
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 12
        BatterySaverMonitorWorker.isChargingOverrideForTesting = false
        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = true

        BridgeAndSyncTelemetryTracker.recordFirestoreSyncOp(
            latencyMs = 190L,
            operation = "THREAD_FIRESTORE_SYNC",
            success = false,
            queuedOffline = false,
            docPath = "users/u1/threads/multi_gemini_sync",
            context = context,
            summary = "Thread sync timed out",
            errorMessage = "Deadline exceeded"
        )

        val events = RoomFirestoreSyncHistoryManager.syncEvents.value
        assertEquals(3, events.size)

        // Newest-first order
        val latest = events[0]
        assertEquals("THREAD_FIRESTORE_SYNC", latest.operation)
        assertEquals(RoomFirestoreSyncOutcome.FAILED, latest.outcome)
        assertEquals(12, latest.batteryPercent)
        assertFalse(latest.isCharging)
        assertTrue(latest.isPowerSaveMode)
        assertEquals("DEEP_CONSERVATION_120M", latest.syncThrottleTierName)
        assertEquals("Deadline exceeded", latest.errorMessage)

        val second = events[1]
        assertEquals("WAKE_KEYWORD_CLOUD_SYNC", second.operation)
        assertEquals(RoomFirestoreSyncOutcome.OFFLINE_QUEUED, second.outcome)
        assertEquals(18, second.batteryPercent)
        assertTrue(second.isPowerSaveMode)

        val oldest = events[2]
        assertEquals("SAVE_CHAT", oldest.operation)
        assertEquals(RoomFirestoreSyncOutcome.SYNCED, oldest.outcome)
        assertEquals(82, oldest.batteryPercent)
        assertTrue(oldest.isCharging)
        assertEquals("AC", oldest.chargeSource)
        assertFalse(oldest.isPowerSaveMode)

        val rawJson = context.getSharedPreferences(
            "room_firestore_sync_history_prefs",
            Context.MODE_PRIVATE
        ).getString("sync_events_json", "").orEmpty()
        assertTrue(rawJson.contains("THREAD_FIRESTORE_SYNC"))
        assertTrue(rawJson.contains("\"batteryPercent\":12"))
        assertTrue(rawJson.contains("\"batteryPercent\":82"))
    }

    @Test
    fun homeScreen_longPressSettingsIcon_opensHiddenSyncDiagnostics_andTapOpensSettings() {
        assertFalse(
            "Hidden diagnostics must never be exposed on top-level NavigationRail",
            AppRouteRegistry.isTopLevelDestinationForRail(Screen.HiddenSyncDiagnostics)
        )
        assertEquals(
            Screen.HiddenSyncDiagnostics,
            AppRouteRegistry.resolveRouteToScreen(AppRoutes.HIDDEN_SYNC_DIAGNOSTICS)
        )

        var settingsTapCount = 0
        var hiddenDiagnosticsOpenCount = 0

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                HomeScreen(
                    chats = emptyList(),
                    isListening = false,
                    isHandsFreeActive = false,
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
                    onOpenImportDialog = {},
                    onNavigateToSettings = { settingsTapCount++ },
                    onOpenHiddenSyncDiagnostics = { hiddenDiagnosticsOpenCount++ }
                )
            }
        }
        composeTestRule.waitForIdle()

        val settingsBtn = composeTestRule.onNodeWithTag("home_settings_button")
        settingsBtn.assertIsDisplayed()
        settingsBtn.assertWidthIsAtLeast(48.dp)
        settingsBtn.assertHeightIsAtLeast(48.dp)

        // Short tap preserves normal Settings navigation
        settingsBtn.performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, settingsTapCount)
        assertEquals(0, hiddenDiagnosticsOpenCount)

        // Long-press opens the hidden Room-to-Firestore Sync Diagnostics screen
        settingsBtn.performTouchInput { longClick() }
        composeTestRule.waitForIdle()
        assertEquals(1, settingsTapCount)
        assertEquals(1, hiddenDiagnosticsOpenCount)
    }

    @Test
    fun hiddenSyncDiagnosticsScreen_displaysBatteryAtSync_filtersOutcomes_andNavigatesBack() {
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 84
        BatterySaverMonitorWorker.isChargingOverrideForTesting = true
        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = false
        RoomFirestoreSyncHistoryManager.chargeSourceOverrideForTesting = "AC"
        val syncedEntry = RoomFirestoreSyncHistoryManager.recordSyncEvent(
            context = context,
            operation = "SAVE_CHAT",
            docPath = "users/note20/chats/c_1",
            outcome = RoomFirestoreSyncOutcome.SYNCED,
            latencyMs = 28L,
            summary = "Synced workspace chat to Firestore"
        )

        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 14
        BatterySaverMonitorWorker.isChargingOverrideForTesting = false
        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = true
        RoomFirestoreSyncHistoryManager.chargeSourceOverrideForTesting = "Battery"
        val failedEntry = RoomFirestoreSyncHistoryManager.recordSyncEvent(
            context = context,
            operation = "CREATE_MESSAGE",
            docPath = "users/note20/messages/m_99",
            outcome = RoomFirestoreSyncOutcome.FAILED,
            latencyMs = 310L,
            summary = "Message push interrupted",
            errorMessage = "UNAVAILABLE: Network offline"
        )

        var backPressedCount = 0
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                HiddenSyncDiagnosticsScreen(
                    onBack = { backPressedCount++ },
                    onTriggerSyncNow = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("hidden_sync_diagnostics_screen").assertIsDisplayed()
        composeTestRule.onNodeWithTag("hidden_sync_event_card_${syncedEntry.id}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("hidden_sync_event_card_${failedEntry.id}").assertIsDisplayed()
        composeTestRule.onNodeWithText("Battery at Sync: 84% • Charging (AC) • Normal (15m)").assertIsDisplayed()
        composeTestRule.onNodeWithText("Battery at Sync: 14% • Discharging (Battery) • Battery Saver ON • Conservation (120m)")
            .assertIsDisplayed()

        // Filter to Failed only
        composeTestRule.onNodeWithTag("hidden_sync_filter_failed").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("hidden_sync_event_card_${failedEntry.id}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("hidden_sync_event_card_${syncedEntry.id}").assertDoesNotExist()

        // Back button returns cleanly
        composeTestRule.onNodeWithTag("hidden_sync_diag_back_button")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()
        assertEquals(1, backPressedCount)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-xhdpi")
    fun hiddenSyncDiagnosticsScreen_adaptiveTabletLayout_lenovoIdeaTabGen2_andClearAction() {
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 19
        BatterySaverMonitorWorker.isChargingOverrideForTesting = false
        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = false
        RoomFirestoreSyncHistoryManager.chargeSourceOverrideForTesting = "Battery"

        val queuedEntry = RoomFirestoreSyncHistoryManager.recordSyncEvent(
            context = context,
            operation = "VOICE_PACK_SYNC_MERGE",
            docPath = "users/tab_user/voice_packs/sync_state",
            outcome = RoomFirestoreSyncOutcome.OFFLINE_QUEUED,
            latencyMs = 9L,
            summary = "Voice pack delta queued for Wi-Fi reconnect"
        )

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                HiddenSyncDiagnosticsScreen(
                    onBack = {},
                    onTriggerSyncNow = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("hidden_sync_diag_summary_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("hidden_sync_diag_live_battery").assertIsDisplayed()
        composeTestRule.onNodeWithTag("hidden_sync_event_battery_${queuedEntry.id}").assertIsDisplayed()
        composeTestRule.onNodeWithText("Battery at Sync: 19% • Discharging (Battery) • Throttled (60m)")
            .assertIsDisplayed()

        // Clear log transitions cleanly to empty state
        composeTestRule.onNodeWithTag("hidden_sync_diag_clear_button")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("hidden_sync_diag_empty_state").assertIsDisplayed()
    }
}
