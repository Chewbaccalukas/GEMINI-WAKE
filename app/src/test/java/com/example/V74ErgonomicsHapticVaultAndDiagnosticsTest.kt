package com.example

import android.content.Context
import android.media.AudioDeviceInfo
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.haptics.HapticLightPreferenceRepository
import com.example.haptics.HapticVaultRestoreResult
import com.example.profile.HardwareProfileModels
import com.example.profile.MicHardwareMutex
import com.example.ui.components.CollapsibleSPenQuickActionsDockBar
import com.example.ui.components.DeskStandAmbientRadarDock
import com.example.ui.components.DiagnosticsUnifiedLogExporter
import com.example.ui.components.WorkbenchHealthCheckCard
import com.example.ui.components.WorkbenchHealthCheckRunner
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.VoiceCrashlyticsMonitor
import com.example.voice.AudioRouteHapticKind
import com.example.voice.AudioStateMediator
import com.example.voice.WakeWordManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
class V74ErgonomicsHapticVaultAndDiagnosticsTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AudioStateMediator.resetForTest()
        HapticLightPreferenceRepository.resetForTest()
        WorkbenchHealthCheckRunner.resetForTest()
        MicHardwareMutex.releaseSafely()
        VoiceCrashlyticsMonitor.clearSessionMirror(resetTogglesForTesting = true)
    }

    @After
    fun tearDown() {
        AudioStateMediator.resetForTest()
        HapticLightPreferenceRepository.resetForTest()
        WorkbenchHealthCheckRunner.resetForTest()
        MicHardwareMutex.releaseSafely()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun guardrail1_canonicalAudioRouteLatencyTableAndClamping() {
        // Verify canonical route deltas: BUILTIN_MIC=0ms, WIRED_HEADSET=0ms, USB_AUDIO=+25ms, BLUETOOTH_AUDIO=+85ms
        assertEquals(0, AudioStateMediator.ROUTE_DELTA_BUILTIN_OR_WIRED_MS)
        assertEquals(25, AudioStateMediator.ROUTE_DELTA_USB_AUDIO_MS)
        assertEquals(85, AudioStateMediator.ROUTE_DELTA_BLUETOOTH_AUDIO_MS)

        // Built-in mic & analog wired headphones -> 0ms delta
        assertEquals(
            AudioRouteHapticKind.BUILTIN_MIC,
            AudioRouteHapticKind.fromAudioDeviceType(AudioDeviceInfo.TYPE_BUILTIN_MIC)
        )
        assertEquals(
            AudioRouteHapticKind.WIRED_HEADSET,
            AudioRouteHapticKind.fromAudioDeviceType(AudioDeviceInfo.TYPE_WIRED_HEADSET)
        )
        assertEquals(
            AudioRouteHapticKind.WIRED_HEADSET,
            AudioRouteHapticKind.fromAudioDeviceType(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
        )
        assertEquals(
            AudioRouteHapticKind.WIRED_HEADSET,
            AudioRouteHapticKind.fromAudioDeviceType(AudioDeviceInfo.TYPE_LINE_ANALOG)
        )

        // USB headset / USB device -> +25ms delta
        assertEquals(
            AudioRouteHapticKind.USB_AUDIO,
            AudioRouteHapticKind.fromAudioDeviceType(AudioDeviceInfo.TYPE_USB_HEADSET)
        )
        assertEquals(
            AudioRouteHapticKind.USB_AUDIO,
            AudioRouteHapticKind.fromAudioDeviceType(AudioDeviceInfo.TYPE_USB_DEVICE)
        )

        // Bluetooth over-ear headphones (SCO, A2DP, BLE_HEADSET, BLE_SPEAKER, HEARING_AID) -> +85ms delta
        assertEquals(
            AudioRouteHapticKind.BLUETOOTH_AUDIO,
            AudioRouteHapticKind.fromAudioDeviceType(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        )
        assertEquals(
            AudioRouteHapticKind.BLUETOOTH_AUDIO,
            AudioRouteHapticKind.fromAudioDeviceType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        )
        assertEquals(
            AudioRouteHapticKind.BLUETOOTH_AUDIO,
            AudioRouteHapticKind.fromAudioDeviceType(AudioDeviceInfo.TYPE_BLE_HEADSET)
        )
        assertEquals(
            AudioRouteHapticKind.BLUETOOTH_AUDIO,
            AudioRouteHapticKind.fromAudioDeviceType(AudioDeviceInfo.TYPE_HEARING_AID)
        )

        // Switch route to Bluetooth A2DP with +15ms Note 20 5G base offset -> 15 + 85 = +100ms
        val btState = AudioStateMediator.onAudioDeviceTypeChanged(
            audioDeviceType = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            baseDeviceOffsetMs = 15,
            source = "test_over_ear_bt"
        )
        assertEquals(AudioRouteHapticKind.BLUETOOTH_AUDIO, btState.activeRouteKind)
        assertEquals(85, btState.routeDeltaMs)
        assertEquals(100, btState.effectiveTotalOffsetMs)

        // Verify clamping to -100..300ms bounds
        assertEquals(300, AudioStateMediator.computeEffectiveHapticSyncOffsetMs(260, AudioRouteHapticKind.BLUETOOTH_AUDIO))
        assertEquals(-100, AudioStateMediator.computeEffectiveHapticSyncOffsetMs(-150, AudioRouteHapticKind.WIRED_HEADSET))

        // Verify breadcrumb logs AUDIO_ROUTE_HAPTIC_OFFSET_SWITCH
        val breadcrumbs = VoiceCrashlyticsMonitor.telemetrySnapshot.value.recentBreadcrumbs
        assertTrue(
            "Expected AUDIO_ROUTE_HAPTIC_OFFSET_SWITCH in VoiceCrashlyticsMonitor breadcrumbs",
            breadcrumbs.any { it.contains("AUDIO_ROUTE_HAPTIC_OFFSET_SWITCH") && it.contains("BLUETOOTH_AUDIO") }
        )
    }

    @Test
    fun guardrail3_idempotentHapticCloudVaultRestoreAndDefensiveClamping() {
        val intervalsArr = org.json.JSONArray()
        (1..45).forEach { idx ->
            intervalsArr.put((idx * 200L) + 1000L) // 45 taps, some > 5000ms
        }
        val secondIntervalsArr = org.json.JSONArray().apply {
            put(0L)
            put(140L)
            put(280L)
            put(7500L) // Clamp to 5000L
            put(-50L)  // Clamp to 0L
        }
        val rhythmsArr = org.json.JSONArray().apply {
            put(
                org.json.JSONObject()
                    .put("id", "rhythm_note20_pulse")
                    .put("name", "Note 20 Studio Pulse")
                    .put("tapIntervalsMs", intervalsArr)
                    .put("createdAtMs", 1000L)
            )
            // Duplicate ID inside same payload to verify payload-level deduplication
            put(
                org.json.JSONObject()
                    .put("id", "rhythm_note20_pulse")
                    .put("name", "Note 20 Studio Pulse Updated")
                    .put("tapIntervalsMs", secondIntervalsArr)
                    .put("createdAtMs", 2000L)
            )
        }
        val profilesObj = org.json.JSONObject().apply {
            put(
                "SAMSUNG_SM_N981U",
                org.json.JSONObject()
                    .put("profileKey", "SAMSUNG_SM_N981U")
                    .put("deviceDisplayName", "Galaxy Note 20 5G")
                    .put("hardwareTargetName", "SAMSUNG_SM_N981U")
                    .put("audioRouteTag", "BLUETOOTH_AUDIO")
                    .put("latencyOffsetMs", 450) // Out-of-range (> 300ms) -> clamp to 300
            )
            put(
                "LENOVO_TB336FU",
                org.json.JSONObject()
                    .put("profileKey", "LENOVO_TB336FU")
                    .put("deviceDisplayName", "Lenovo IdeaTab Gen 2")
                    .put("hardwareTargetName", "LENOVO_TB336FU")
                    .put("audioRouteTag", "USB_AUDIO")
                    .put("latencyOffsetMs", -250) // Out-of-range (< -100ms) -> clamp to -100
            )
        }
        val rawJson = org.json.JSONObject()
            .put("schemaVersion", 74)
            .put("exportedAtEpochMs", 1700000000000L)
            .put("sourceHardwareKey", "SAMSUNG_SM_N981U")
            .put("selectedCustomRhythmId", "rhythm_note20_pulse")
            .put("customRhythms", rhythmsArr)
            .put("deviceOffsetProfiles", profilesObj)
            .toString()

        // First restore
        val firstResult = HapticLightPreferenceRepository.restoreHapticVaultBackupJson(
            context = context,
            rawJson = rawJson,
            persistToDataStore = false
        )
        assertTrue(firstResult is HapticVaultRestoreResult.Success)
        val firstSuccess = firstResult as HapticVaultRestoreResult.Success
        assertEquals(1, firstSuccess.restoredNewRhythmCount)
        assertEquals(0, firstSuccess.updatedExistingRhythmCount)
        assertEquals(1, firstSuccess.totalRhythmCount)

        // Repeated restore with identical ID -> must upsert in place with zero duplicates
        val secondResult = HapticLightPreferenceRepository.restoreHapticVaultBackupJson(
            context = context,
            rawJson = rawJson,
            persistToDataStore = false
        )
        assertTrue(secondResult is HapticVaultRestoreResult.Success)
        val secondSuccess = secondResult as HapticVaultRestoreResult.Success
        assertEquals(0, secondSuccess.restoredNewRhythmCount)
        assertEquals(1, secondSuccess.updatedExistingRhythmCount)
        assertEquals(1, secondSuccess.totalRhythmCount)

        val stateAfterRepeatedRestore = HapticLightPreferenceRepository.configState.value
        val matchingRhythms = stateAfterRepeatedRestore.customRhythmLibrary.filter { it.id == "rhythm_note20_pulse" }
        assertEquals("Repeated restore must not duplicate CustomHapticRhythm IDs", 1, matchingRhythms.size)
        val restoredRhythm = matchingRhythms.single()
        assertEquals("Note 20 Studio Pulse Updated", restoredRhythm.name)
        assertTrue(restoredRhythm.tapIntervalsMs.size <= 32)
        assertTrue(restoredRhythm.tapIntervalsMs.all { it in 0L..5000L })

        // Verify device offset profiles clamped to -100..300ms
        assertEquals(300, stateAfterRepeatedRestore.deviceHapticOffsetProfiles["SAMSUNG_SM_N981U"]?.latencyOffsetMs)
        assertEquals(-100, stateAfterRepeatedRestore.deviceHapticOffsetProfiles["LENOVO_TB336FU"]?.latencyOffsetMs)

        // Verify malformed JSON never crashes and returns InvalidPayload via runCatching
        val malformedResult = HapticLightPreferenceRepository.restoreHapticVaultBackupJson(
            context = context,
            rawJson = "{corrupt_json_v74: [unclosed",
            persistToDataStore = false
        )
        assertTrue(malformedResult is HapticVaultRestoreResult.InvalidPayload)
    }

    @Test
    fun guardrail2And4And5AndRec6_docksHealthCheckAndVersion74Locks() {
        // Guardrail #4 & #5: Version 75 & Tier-1 architectural locks
        assertEquals(78, BuildConfig.VERSION_CODE)
        assertEquals("78.0", BuildConfig.VERSION_NAME)
        assertEquals(300L, WakeWordManager.POST_TTS_SETTLE_BUFFER_MS)
        assertEquals(26, HardwareProfileModels.FIRESTORE_ALLOWED_KEYS.size)

        // Recommendation #6: 1-tap Workbench Health Check in-memory audit
        val report = WorkbenchHealthCheckRunner.runHealthCheck(context)
        assertEquals(5, report.totalCount)
        assertTrue("Expected all 5 subsystems to pass on clean workbench state", report.allPassed)

        var spenExpanded by mutableStateOf(false)
        var dictateClicks = 0
        var clipClicks = 0
        var bargeInClicks = 0
        var stampClicks = 0
        var radarToggled = 0
        var instantBargeIn = 0

        AudioStateMediator.onAudioDeviceTypeChanged(
            audioDeviceType = AudioDeviceInfo.TYPE_USB_HEADSET,
            baseDeviceOffsetMs = 0,
            source = "lenovo_usb_dock_test"
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setContent {
                GeminiWakeTheme {
                    Column {
                        // 1. Clean Mode hidden dock check
                        CollapsibleSPenQuickActionsDockBar(
                            enabled = true,
                            expanded = true,
                            onExpandedChange = {},
                            onStylusDictate = {},
                            onClipToNexus = {},
                            onStylusBargeIn = {},
                            onInsertQuickStamp = {},
                            cleanMainScreenModeEnabled = true,
                            tagPrefix = "clean_hidden"
                        )
                        // 2. Active Note 20 5G S-Pen dock bar
                        CollapsibleSPenQuickActionsDockBar(
                            enabled = true,
                            expanded = spenExpanded,
                            onExpandedChange = { spenExpanded = it },
                            onStylusDictate = { dictateClicks++ },
                            onClipToNexus = { clipClicks++ },
                            onStylusBargeIn = { bargeInClicks++ },
                            onInsertQuickStamp = { stampClicks++ },
                            cleanMainScreenModeEnabled = false,
                            isFloatingComposerActive = true,
                            clearEdgeRailAndFloatingInput = true,
                            applyImePadding = true,
                            tagPrefix = "chat"
                        )
                        // 3. Lenovo IdeaTab Gen 2 Desk-Stand Ambient Radar dock
                        DeskStandAmbientRadarDock(
                            visible = true,
                            isHandsFreeRadarActive = true,
                            isEngineListening = true,
                            audioRmsDb = -34.5f,
                            activeAcousticSlot = "QUIET",
                            activeWakePhrase = "Hey Gemi",
                            onToggleRadar = { radarToggled++ },
                            onInstantBargeIn = { instantBargeIn++ }
                        )
                        // 4. 1-Tap Workbench Health Check card
                        WorkbenchHealthCheckCard()
                    }
                }
            }
            composeTestRule.waitForIdle()

            // Verify Clean Mode dock is hidden
            composeTestRule.onNodeWithTag("clean_hidden_spen_quick_actions_dock_container").assertDoesNotExist()

            // Collapsed S-Pen pill renders with >= 48.dp touch target and expands on click
            composeTestRule.onNodeWithTag("spen_quick_actions_collapsed_pill")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()
            assertTrue("Clicking collapsed pill should expand S-Pen dock bar", spenExpanded)

            // Expanded S-Pen bar scrolls horizontally on 412dp Note 20 5G with >= 48.dp touch targets
            composeTestRule.onNodeWithTag("spen_quick_actions_expanded_bar").assertIsDisplayed()
            listOf(
                "spen_action_stylus_dictate_button",
                "spen_action_clip_to_nexus_button",
                "spen_action_stylus_barge_in_button",
                "spen_action_quick_stamp_button",
                "spen_quick_actions_collapse_button"
            ).forEach { tag ->
                composeTestRule.onNodeWithTag(tag)
                    .performScrollTo()
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                    .performClick()
            }
            composeTestRule.waitForIdle()
            assertEquals(1, dictateClicks)
            assertEquals(1, clipClicks)
            assertEquals(1, bargeInClicks)
            assertEquals(1, stampClicks)
            assertTrue(!spenExpanded)

            // Verify ultra-slim 38dp Lenovo IdeaTab Gen 2 Desk-Stand Ambient Radar status strip
            composeTestRule.onNodeWithTag("desk_stand_ambient_radar_dock")
                .assertIsDisplayed()
                .assertHeightIsEqualTo(38.dp)
            composeTestRule.onNodeWithTag("desk_stand_radar_pulse_dot").assertIsDisplayed()
            composeTestRule.onNodeWithTag("desk_stand_wake_and_route_text")
                .assertIsDisplayed()
                .assertTextContains("USB • QUIET", substring = true)
            composeTestRule.onNodeWithTag("desk_stand_rms_db_badge").assertIsDisplayed()
            composeTestRule.onNodeWithTag("desk_stand_toggle_radar_button")
                .assertIsDisplayed()
                .performClick()
            composeTestRule.onNodeWithTag("desk_stand_instant_barge_in_button")
                .assertIsDisplayed()
                .performClick()
            assertEquals(1, radarToggled)
            assertEquals(1, instantBargeIn)

            // Verify 1-Tap Workbench Health Check card & Unified Diagnostic Log Report
            composeTestRule.onNodeWithTag("diagnostics_workbench_health_check_card").assertIsDisplayed()
            composeTestRule.onNodeWithTag("diagnostics_run_workbench_health_check_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("diagnostics_workbench_health_check_report").assertIsDisplayed()
            composeTestRule.onNodeWithTag("diagnostics_workbench_health_check_summary").assertIsDisplayed()

            val unifiedLog = DiagnosticsUnifiedLogExporter.buildUnifiedDiagnosticLog(context)
            assertNotNull(unifiedLog)
            assertTrue(unifiedLog.contains("WORKBENCH 5-SUBSYSTEM HEALTH CHECK MATRIX"))
            assertTrue(unifiedLog.contains("MicHardwareMutex Contention Guard"))
            assertTrue(unifiedLog.contains("Haptic & Audio-Route Latency Sync"))
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
