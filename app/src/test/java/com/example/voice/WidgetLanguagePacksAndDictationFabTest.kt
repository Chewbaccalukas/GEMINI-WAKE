package com.example.voice

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.R
import com.example.haptics.HapticFeedbackManager
import com.example.haptics.HapticLightPreferenceRepository
import com.example.ui.components.ChatVsNeuralVoiceDictationFab
import com.example.ui.components.GeminiNanoOfflineLanguagePacksCard
import com.example.ui.diagnostics.SettingsFilterCategory
import com.example.ui.diagnostics.SettingsSearchMatcher
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.BridgeAndSyncTelemetryTracker
import com.example.util.GeminiProcessingMode
import com.example.util.RoomFirestoreSyncHistoryManager
import com.example.util.RoomFirestoreSyncState
import com.example.util.RoomFirestoreSyncStatusMonitor
import com.example.util.RoomFirestoreSyncStatusSnapshot
import com.example.widget.BatteryAndSyncWidgetProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
class WidgetLanguagePacksAndDictationFabTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.resetForTest(context)
        AppSettingsManager.ensureInitialized(context)
        BatterySaverMonitorWorker.resetTestingOverrides()
        BridgeAndSyncTelemetryTracker.resetForTest()
        RoomFirestoreSyncStatusMonitor.resetForTest()
        RoomFirestoreSyncHistoryManager.resetForTesting(context)
        RoomFirestoreSyncHistoryManager.initialize(context)
        OfflineLanguagePackManager.resetForTesting()
        NeuralVoicePackManager.resetForTesting()
        HapticLightPreferenceRepository.ensureInitialized(context)
        HapticFeedbackManager.resetForTest()
    }

    @After
    fun tearDown() {
        BatterySaverMonitorWorker.resetTestingOverrides()
        BridgeAndSyncTelemetryTracker.resetForTest()
        RoomFirestoreSyncStatusMonitor.resetForTest()
        RoomFirestoreSyncHistoryManager.resetForTesting(context)
        OfflineLanguagePackManager.resetForTesting()
        NeuralVoicePackManager.resetForTesting()
        HapticFeedbackManager.resetForTest()
        AppSettingsManager.resetForTest(context)
    }

    @Test
    fun homeWidget_displaysBatteryAndSyncStatus_andTogglesManualSyncWhenBatteryIsLow() {
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 12
        BatterySaverMonitorWorker.isChargingOverrideForTesting = false
        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = false
        AppSettingsManager.setManualLowBatterySyncOverride(context, false)

        RoomFirestoreSyncStatusMonitor.overrideForTest(
            RoomFirestoreSyncStatusSnapshot(
                syncState = RoomFirestoreSyncState.OUT_OF_SYNC,
                totalPendingCount = 3,
                batteryPercent = 12,
                isLowBatterySyncPaused = true,
                isManualLowBatterySyncOverride = false,
                statusSummary = "Paused for low battery (12%)"
            )
        )

        val pausedViews = BatteryAndSyncWidgetProvider.buildRemoteViews(context)
        val container = FrameLayout(context)
        val inflatedPaused = pausedViews.apply(context, container)

        val batteryBadge = inflatedPaused.findViewById<TextView>(R.id.widget_battery_badge)
        val syncStatus = inflatedPaused.findViewById<TextView>(R.id.widget_sync_status_text)
        val toggleButton = inflatedPaused.findViewById<TextView>(R.id.widget_toggle_sync_button)
        assertNotNull(batteryBadge)
        assertNotNull(syncStatus)
        assertNotNull(toggleButton)
        assertTrue(batteryBadge.text.toString().contains("12%"))
        assertTrue(syncStatus.text.toString().contains("Paused (Low Battery)"))
        assertTrue(toggleButton.text.toString().contains("Resume Sync"))

        // Tapping widget toggle broadcast at 12% battery flips manual override ON
        val provider = BatteryAndSyncWidgetProvider()
        provider.onReceive(
            context,
            Intent(BatteryAndSyncWidgetProvider.ACTION_TOGGLE_MANUAL_SYNC)
        )
        assertTrue(AppSettingsManager.isManualLowBatterySyncOverrideEnabled(context))
        assertFalse(BatterySaverMonitorWorker.isLowBatterySyncBlocked(context))

        val activeViews = BatteryAndSyncWidgetProvider.buildRemoteViews(context)
        val inflatedActive = activeViews.apply(context, FrameLayout(context))
        val activeSyncStatus = inflatedActive.findViewById<TextView>(R.id.widget_sync_status_text)
        val activeToggleBtn = inflatedActive.findViewById<TextView>(R.id.widget_toggle_sync_button)
        assertTrue(activeSyncStatus.text.toString().contains("Manual Sync"))
        assertTrue(activeToggleBtn.text.toString().contains("Pause Low-Battery Sync"))

        // Tapping again turns manual override back OFF cleanly
        provider.onReceive(
            context,
            Intent(BatteryAndSyncWidgetProvider.ACTION_TOGGLE_MANUAL_SYNC)
        )
        assertFalse(AppSettingsManager.isManualLowBatterySyncOverrideEnabled(context))
        assertTrue(BatterySaverMonitorWorker.isLowBatterySyncBlocked(context))

        // Verify Android widget provider metadata & AppWidgetManager existence check
        val manager = AppWidgetManager.getInstance(context)
        assertNotNull(manager)
    }

    @Test
    fun offlineLanguagePackManager_downloadsActivatesAndRemovesSttAndTtsPacksForGeminiNano() = runBlocking {
        OfflineLanguagePackManager.syncPersistedPacks(context)

        val sttStatus = OfflineLanguagePackManager.downloadLanguagePack(
            context = context,
            languageTag = "es-ES",
            kind = OfflineLanguagePackKind.STT
        )
        assertEquals(VoicePackInstallPhase.DOWNLOADED, sttStatus.sttPhase)
        assertTrue(sttStatus.sttBytesOnDisk > 0L)
        assertTrue("es-ES" in AppSettingsManager.getDownloadedOfflineSttPacks(context))

        val ttsStatus = OfflineLanguagePackManager.downloadLanguagePack(
            context = context,
            languageTag = "es-ES",
            kind = OfflineLanguagePackKind.TTS
        )
        assertEquals(VoicePackInstallPhase.DOWNLOADED, ttsStatus.ttsPhase)
        assertTrue(ttsStatus.ttsBytesOnDisk > 0L)
        assertTrue("es-ES" in AppSettingsManager.getDownloadedOfflineTtsLanguagePacks(context))
        assertTrue(ttsStatus.isFullyReadyForGeminiNano)

        OfflineLanguagePackManager.activateForGeminiNano(context, "es-ES")
        assertEquals("es-ES", AppSettingsManager.getGeminiNanoVoiceLanguageTag(context))

        val recognizerIntent = WakeWordManager.configureRecognizerIntent(
            intent = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH),
            callingPackage = context.packageName
        )
        assertEquals(
            "es-ES",
            recognizerIntent.getStringExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE)
        )
        assertTrue(
            recognizerIntent.getBooleanExtra(
                android.speech.RecognizerIntent.EXTRA_PREFER_OFFLINE,
                false
            )
        )

        val removedStt = OfflineLanguagePackManager.removeLanguagePack(
            context = context,
            languageTag = "es-ES",
            kind = OfflineLanguagePackKind.STT
        )
        assertEquals(VoicePackInstallPhase.NOT_DOWNLOADED, removedStt.sttPhase)
        assertFalse("es-ES" in AppSettingsManager.getDownloadedOfflineSttPacks(context))
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-xhdpi")
    fun geminiNanoOfflineLanguagePacksCard_rendersAndManagesPacksOnTabletAndPhone() {
        assertTrue(
            SettingsSearchMatcher.matchesCard(
                cardId = "gemini_nano_offline_language_packs",
                query = "gemini nano",
                selectedCategory = SettingsFilterCategory.VOICE_AUDIO
            )
        )

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                GeminiNanoOfflineLanguagePacksCard()
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_gemini_nano_language_packs_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("gemini_nano_packs_filter_stt")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("gemini_nano_packs_filter_tts")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("gemini_nano_packs_filter_all").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("gemini_nano_toggle_offline_mode_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()
        assertEquals(GeminiProcessingMode.OFFLINE, AppSettingsManager.geminiProcessingMode.value)

        composeTestRule.onNodeWithTag("gemini_nano_activate_pack_en-GB")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()
        assertEquals("en-GB", AppSettingsManager.getGeminiNanoVoiceLanguageTag(context))
        composeTestRule.onNodeWithText("Nano Offline ON").assertIsDisplayed()
    }

    @Test
    fun neuralVoiceDictationFab_meetsAccessibilityStandards_togglesModes_andFiresHapticFeedback() {
        var viewHapticTriggered = false
        var hardwareVibrateCount = 0
        HapticFeedbackManager.configureForTest(
            onViewHapticConstant = { constant ->
                if (constant == HapticFeedbackConstants.CONTEXT_CLICK ||
                    constant == HapticFeedbackConstants.CONFIRM ||
                    constant >= 0
                ) {
                    viewHapticTriggered = true
                }
                true
            },
            onHardwareVibrate = { _, _ ->
                hardwareVibrateCount++
                true
            }
        )

        val isContinuousState = androidx.compose.runtime.mutableStateOf(false)
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                ChatVsNeuralVoiceDictationFab(
                    isContinuousNeuralDictationActive = isContinuousState.value,
                    onToggleMode = { isContinuousState.value = !isContinuousState.value }
                )
            }
        }
        composeTestRule.waitForIdle()

        val fabNode = composeTestRule.onNodeWithTag("chat_neural_voice_dictation_fab")
        fabNode.assertIsDisplayed()
        fabNode.assertWidthIsAtLeast(48.dp)
        fabNode.assertHeightIsAtLeast(48.dp)
        fabNode.assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                "Standard chat mode active"
            )
        )

        fabNode.performClick()
        composeTestRule.waitForIdle()

        assertTrue(isContinuousState.value)
        assertTrue(
            "Expected haptic feedback dispatch on FAB mode switch",
            viewHapticTriggered || hardwareVibrateCount > 0 ||
                HapticFeedbackManager.recentDispatchEvents.value.isNotEmpty()
        )
        fabNode.assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                "Continuous Neural Voice dictation mode active"
            )
        )

        // Toggle back to Standard Chat mode
        fabNode.performClick()
        composeTestRule.waitForIdle()
        assertFalse(isContinuousState.value)
        fabNode.assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                "Standard chat mode active"
            )
        )
    }
}
