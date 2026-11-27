package com.example.ui

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.coupler.ChromeBridgeSocketManager
import com.example.ui.components.AnimatedBridgeFirestorePacketFlowCard
import com.example.ui.components.DraggableChromeBridgeHealthPill
import com.example.ui.components.DraggableSyncStatusBarPill
import com.example.ui.components.SettingsDiagnosticsTabContent
import com.example.ui.components.SixtyMinuteBridgeAndFirestoreDiagnosticsCard
import com.example.ui.components.WakeNearMissDiagnosticsCard
import com.example.ui.components.WakeSensitivityAndAliasesCard
import com.example.ui.components.computeClampedOverlayPillOffset
import com.example.ui.components.computeNormalizedOverlayPillOffset
import com.example.ui.theme.AppTheme
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.BridgeAndSyncTelemetryTracker
import com.example.util.PacketFlowDirection
import com.example.util.PacketVerificationState
import com.example.util.WebSocketHealthStatus
import com.example.voice.WakeEvaluationOutcome
import com.example.voice.WakeNearMissDiagnosticsRegistry
import org.json.JSONObject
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.net.Socket

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class BridgeStatusPillsAndDiagnosticsDashboardTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
        AppSettingsManager.resetSyncStatusPillNormalizedOffset(context)
        AppSettingsManager.resetWsBridgePillNormalizedOffset(context)
        AppSettingsManager.setOfflineQuestQueueingEnabled(context, false)
        ChromeBridgeSocketManager.shutdown()
        BridgeAndSyncTelemetryTracker.resetForTest()
    }

    @After
    fun tearDown() {
        composeTestRule.mainClock.autoAdvance = true
        ChromeBridgeSocketManager.shutdown()
        BridgeAndSyncTelemetryTracker.resetForTest()
        AppSettingsManager.setOfflineQuestQueueingEnabled(context, false)
    }

    @Test
    fun testDraggableSyncStatusBarPillTogglesOnlineOfflineAndClampsForPhoneAndTablet() {
        var offlineMode by mutableStateOf(false)
        val queuedCount by mutableIntStateOf(3)

        composeTestRule.mainClock.autoAdvance = false
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme(appTheme = AppTheme.DARK) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        DraggableSyncStatusBarPill(
                            isOfflineLocalOnlyMode = offlineMode,
                            pendingQueuedCount = queuedCount,
                            onToggleSyncMode = { offlineMode = !offlineMode }
                        )
                    }
                }
            }
            composeTestRule.mainClock.advanceTimeBy(200L)

            composeTestRule.onNodeWithTag("persistent_draggable_sync_status_pill").assertIsDisplayed()
            composeTestRule.onNodeWithTag("sync_status_pill_mode_label", useUnmergedTree = true)
                .assertTextContains("Online")

            composeTestRule.onNodeWithTag("sync_status_pill_toggle_button").performClick()
            composeTestRule.mainClock.advanceTimeBy(300L)

            assertTrue("Expected offline local-only mode after click", offlineMode)
            composeTestRule.onNodeWithTag("sync_status_pill_mode_label", useUnmergedTree = true)
                .assertTextContains("Offline")
        } finally {
            composeTestRule.mainClock.autoAdvance = true
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        // Verify safe bounds clamping on Samsung Galaxy Note 20 5G (SM-N981U: 412x915dp @ ~3x -> 1236x2745px)
        val phoneClamped = computeClampedOverlayPillOffset(
            normX = 1.5f,
            normY = -0.3f,
            defaultNormX = AppSettingsManager.DEFAULT_SYNC_STATUS_PILL_NORM_X,
            defaultNormY = AppSettingsManager.DEFAULT_SYNC_STATUS_PILL_NORM_Y,
            containerWidthPx = 1236,
            containerHeightPx = 2745,
            pillWidthPx = 320,
            pillHeightPx = 144,
            safeLeftPx = 24,
            safeTopPx = 96,
            safeRightPx = 24,
            safeBottomPx = 72
        )
        assertEquals(1236 - 24 - 320, phoneClamped.x)
        assertEquals(96, phoneClamped.y)

        // Verify safe bounds clamping on Lenovo IdeaTab Gen 2 (800x1280dp @ ~1.5x -> 1200x1920px)
        val (tabletNormX, tabletNormY) = computeNormalizedOverlayPillOffset(
            pixelX = 5000f,
            pixelY = 5000f,
            defaultNormX = AppSettingsManager.DEFAULT_WS_BRIDGE_PILL_NORM_X,
            defaultNormY = AppSettingsManager.DEFAULT_WS_BRIDGE_PILL_NORM_Y,
            containerWidthPx = 1200,
            containerHeightPx = 1920,
            pillWidthPx = 280,
            pillHeightPx = 144,
            safeLeftPx = 16,
            safeTopPx = 48,
            safeRightPx = 16,
            safeBottomPx = 72
        )
        assertEquals(1f, tabletNormX, 0.001f)
        assertEquals(1f, tabletNormY, 0.001f)
    }

    @Test
    fun testDraggableChromeBridgeHealthPillTracksRealWebSocketConnectAndDisconnect() {
        val port = ChromeBridgeSocketManager.start(context)
        assertTrue(port > 0)
        val nonce = ChromeBridgeSocketManager.bridgeState.value.sessionNonce

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme(appTheme = AppTheme.DARK) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        DraggableChromeBridgeHealthPill()
                    }
                }
            }

            composeTestRule.onNodeWithTag("draggable_chrome_ws_bridge_pill").assertIsDisplayed()
            composeTestRule.onNodeWithTag("ws_bridge_pill_status_text", useUnmergedTree = true)
                .assertTextContains("WS Listening")

            // Connect a real loopback RFC-6455 WebSocket client
            val wsClient = Socket("127.0.0.1", port)
            wsClient.soTimeout = 3000
            val out = wsClient.getOutputStream()
            val handshake = (
                "GET /ws?nonce=$nonce HTTP/1.1\r\n" +
                    "Host: 127.0.0.1:$port\r\n" +
                    "Upgrade: websocket\r\n" +
                    "Connection: Upgrade\r\n" +
                    "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n" +
                    "Sec-WebSocket-Version: 13\r\n\r\n"
                ).toByteArray(Charsets.US_ASCII)
            out.write(handshake)
            out.flush()

            val input = wsClient.getInputStream()
            val headerBuf = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b == -1) break
                headerBuf.write(b)
                if (headerBuf.toString("US-ASCII").endsWith("\r\n\r\n")) break
            }
            val responseStr = headerBuf.toString("US-ASCII")
            assertTrue("Expected 101 Switching Protocols, got: $responseStr", responseStr.contains("101 Switching Protocols"))
            assertTrue(
                "Expected RFC-6455 Sec-WebSocket-Accept",
                responseStr.contains("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=")
            )

            // Wait briefly for IO thread to publish CONNECTED state
            waitUntil(timeoutMs = 2500L) {
                ChromeBridgeSocketManager.bridgeState.value.wsHealthStatus == WebSocketHealthStatus.CONNECTED
            }
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("ws_bridge_pill_status_text", useUnmergedTree = true)
                .assertTextContains("WS Connected (1)")

            // Disconnect browser WebSocket client and verify pill switches to Disconnected
            wsClient.close()
            waitUntil(timeoutMs = 2500L) {
                BridgeAndSyncTelemetryTracker.telemetryState.value.wsHealthStatus == WebSocketHealthStatus.CLIENT_DISCONNECTED
            }
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("ws_bridge_pill_status_text", useUnmergedTree = true)
                .assertTextContains("WS Disconnected")
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun testAnimatedPacketFlowCardAndSixtyMinuteDiagnosticsDashboard() {
        val nowMs = System.currentTimeMillis()
        BridgeAndSyncTelemetryTracker.recordChromeBridgeLatency(12L, "/ws", true, nowMs - 30 * 60_000L)
        BridgeAndSyncTelemetryTracker.recordChromeBridgeLatency(24L, "/sync", true, nowMs - 5 * 60_000L)
        BridgeAndSyncTelemetryTracker.recordWebSocketHealth(WebSocketHealthStatus.CONNECTED, 1, "Browser joined", nowMs - 20 * 60_000L)
        BridgeAndSyncTelemetryTracker.recordWebSocketHealth(WebSocketHealthStatus.CLIENT_DISCONNECTED, 0, "Tab closed", nowMs - 10 * 60_000L)
        BridgeAndSyncTelemetryTracker.recordFirestoreSyncOp(42L, "SAVE_CHAT", true, false, "users/u1/chats/1", nowMs - 15 * 60_000L)
        BridgeAndSyncTelemetryTracker.recordFirestoreSyncOp(68L, "CREATE_MESSAGE", true, true, "users/u1/messages/2", nowMs - 2 * 60_000L)
        BridgeAndSyncTelemetryTracker.recordPacketVerification(
            packetType = "WS_TEXT_FRAME",
            sizeBytes = 256,
            direction = PacketFlowDirection.BRIDGE_TO_FIRESTORE,
            verificationState = PacketVerificationState.VERIFIED,
            summary = "Verified bridge packet",
            timestampMs = nowMs - 1000L
        )

        val summary = BridgeAndSyncTelemetryTracker.buildSixtyMinuteSummary(nowMs)
        assertEquals(60, summary.buckets.size)
        assertEquals(18L, summary.avgChromeBridgeLatencyMs)
        assertEquals(1, summary.wsDisconnectCount)
        assertEquals(1, summary.wsConnectCount)
        assertEquals(2, summary.totalFirestoreOps)
        assertEquals(1, summary.offlineQueuedOps)
        assertEquals(55L, summary.avgFirestoreSyncLatencyMs)

        composeTestRule.mainClock.autoAdvance = false
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme(appTheme = AppTheme.DARK) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        SettingsDiagnosticsTabContent(
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
            composeTestRule.mainClock.advanceTimeBy(200L)

            composeTestRule.onNodeWithTag("diagnostics_60m_bridge_dashboard_card").assertIsDisplayed()
            composeTestRule.onNodeWithTag("diagnostics_60m_bridge_latency_kpi").assertIsDisplayed()
            composeTestRule.onNodeWithTag("diagnostics_60m_ws_stability_kpi").assertIsDisplayed()
            composeTestRule.onNodeWithTag("diagnostics_60m_firestore_perf_kpi").assertIsDisplayed()
            composeTestRule.onNodeWithTag("diagnostics_60m_latency_chart_canvas").performScrollTo().assertIsDisplayed()
            composeTestRule.onNodeWithTag("diagnostics_60m_ws_stability_chart_canvas").performScrollTo().assertIsDisplayed()
            composeTestRule.onNodeWithTag("diagnostics_60m_firestore_chart_canvas").performScrollTo().assertIsDisplayed()

            // Switch focus filter to WS Stability and verify chart stays displayed
            composeTestRule.onNodeWithTag("diagnostics_60m_filter_stability").performScrollTo().performClick()
            composeTestRule.mainClock.advanceTimeBy(200L)
            composeTestRule.onNodeWithTag("diagnostics_60m_ws_stability_chart_canvas").performScrollTo().assertIsDisplayed()

            // Test live packet flow card directly as well
            controller.get().setContent {
                GeminiWakeTheme(appTheme = AppTheme.DARK) {
                    AnimatedBridgeFirestorePacketFlowCard(isOfflineLocalOnlyMode = false)
                }
            }
            composeTestRule.mainClock.advanceTimeBy(300L)
            composeTestRule.onNodeWithTag("settings_animated_packet_flow_card").assertIsDisplayed()
            composeTestRule.onNodeWithTag("settings_packet_flow_canvas").assertIsDisplayed()
            composeTestRule.onNodeWithTag("settings_packet_flow_status_text")
                .assertTextContains("Verified: 1 pkts", substring = true)
        } finally {
            composeTestRule.mainClock.autoAdvance = true
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-mdpi")
    fun testTabletLayoutRendersDashboardAndPacketFlowCleanly() {
        val summary = BridgeAndSyncTelemetryTracker.buildSixtyMinuteSummary(System.currentTimeMillis())
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme(appTheme = AppTheme.LIGHT) {
                    SixtyMinuteBridgeAndFirestoreDiagnosticsCard(summaryOverride = summary)
                }
            }
            composeTestRule.onNodeWithTag("diagnostics_60m_bridge_dashboard_card").assertIsDisplayed()
            composeTestRule.onNodeWithTag("diagnostics_60m_copy_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("diagnostics_60m_run_probe_button").assertIsDisplayed()
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun testCopyDiagnosticsHeaderButtonExportsFull60MinuteJsonAndMeets48dp() {
        val nowMs = System.currentTimeMillis()
        // Stale sample (> 60m ago) must be pruned from 60-minute export
        BridgeAndSyncTelemetryTracker.recordChromeBridgeLatency(999L, "/stale", false, nowMs - 75 * 60_000L)
        BridgeAndSyncTelemetryTracker.recordChromeBridgeLatency(14L, "/ws", true, nowMs - 25 * 60_000L)
        BridgeAndSyncTelemetryTracker.recordChromeBridgeLatency(26L, "/sync", true, nowMs - 4 * 60_000L)
        BridgeAndSyncTelemetryTracker.recordWebSocketHealth(WebSocketHealthStatus.CONNECTED, 1, "Browser connected", nowMs - 18 * 60_000L)
        BridgeAndSyncTelemetryTracker.recordWebSocketHealth(WebSocketHealthStatus.CLIENT_DISCONNECTED, 0, "Socket closed", nowMs - 6 * 60_000L)
        BridgeAndSyncTelemetryTracker.recordFirestoreSyncOp(35L, "SAVE_CHAT", true, false, "users/u1/chats/42", nowMs - 12 * 60_000L)
        BridgeAndSyncTelemetryTracker.recordFirestoreSyncOp(70L, "CREATE_MESSAGE", true, true, "users/u1/messages/9", nowMs - 2 * 60_000L)
        BridgeAndSyncTelemetryTracker.recordPacketVerification(
            packetType = "WS_TEXT_FRAME",
            sizeBytes = 512,
            direction = PacketFlowDirection.BRIDGE_TO_FIRESTORE,
            verificationState = PacketVerificationState.VERIFIED,
            summary = "Sync frame checksum verified",
            timestampMs = nowMs - 30_000L
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme(appTheme = AppTheme.DARK) {
                    SixtyMinuteBridgeAndFirestoreDiagnosticsCard()
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("diagnostics_60m_copy_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()

            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val copiedText = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            assertTrue("Clipboard must contain JSON diagnostics", copiedText.startsWith("{"))

            val root = JSONObject(copiedText)
            assertEquals("1.0", root.getString("schemaVersion"))
            assertTrue(root.has("generatedAtIso"))
            assertEquals(60, root.getJSONObject("window").getInt("windowMinutes"))
            assertEquals(60, root.getJSONArray("minuteBuckets").length())

            val summaryObj = root.getJSONObject("summary")
            assertEquals(2, summaryObj.getInt("bridgeSampleCount"))
            assertEquals(20L, summaryObj.getLong("avgChromeBridgeLatencyMs"))
            assertEquals(1, summaryObj.getInt("wsDisconnectCount"))
            assertEquals(2, summaryObj.getInt("totalFirestoreOps"))
            assertEquals(1, summaryObj.getInt("offlineQueuedOps"))

            val bridgeSamples = root.getJSONArray("bridgeLatencySamples")
            assertEquals(2, bridgeSamples.length())
            assertEquals("/ws", bridgeSamples.getJSONObject(0).getString("endpoint"))
            assertEquals("/sync", bridgeSamples.getJSONObject(1).getString("endpoint"))

            val wsTransitions = root.getJSONArray("websocketTransitions")
            assertEquals(2, wsTransitions.length())
            assertEquals("CONNECTED", wsTransitions.getJSONObject(0).getString("status"))
            assertEquals("CLIENT_DISCONNECTED", wsTransitions.getJSONObject(1).getString("status"))

            val firestoreSamples = root.getJSONArray("firestoreSyncSamples")
            assertEquals(2, firestoreSamples.length())
            assertEquals("SAVE_CHAT", firestoreSamples.getJSONObject(0).getString("operation"))
            assertEquals("CREATE_MESSAGE", firestoreSamples.getJSONObject(1).getString("operation"))

            val packetEvents = root.getJSONArray("recentPacketEvents")
            assertEquals(1, packetEvents.length())
            assertEquals("WS_TEXT_FRAME", packetEvents.getJSONObject(0).getString("packetType"))

            composeTestRule.onNodeWithTag("diagnostics_60m_copy_status_text")
                .assertIsDisplayed()
                .assertTextContains("Copied 60m JSON", substring = true)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun testManualVadOffsetToggleAndNearMissCopyExportInlineFeedback() {
        AppSettingsManager.setAmbientNoiseFloorOffsetDb(context, 0f)
        AppSettingsManager.setManualVadOffsetEnabled(context, false)
        WakeNearMissDiagnosticsRegistry.clear()
        WakeNearMissDiagnosticsRegistry.recordEvaluation(
            heardText = "hey jenny",
            matchedOrClosestPhrase = "hey gemi",
            confidenceScore = 0.74f,
            threshold = 0.80f,
            peakRmsDb = 49.5f,
            outcome = WakeEvaluationOutcome.NEAR_MISS,
            ambientNoiseOffsetDb = 6f
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            Shadows.shadowOf(activity).clearNextStartedActivities()

            activity.setContent {
                val entries by WakeNearMissDiagnosticsRegistry.entriesFlow.collectAsState()
                GeminiWakeTheme(appTheme = AppTheme.DARK) {
                    androidx.compose.foundation.layout.Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                    ) {
                        WakeSensitivityAndAliasesCard(tagPrefix = "diagnostics")
                        WakeNearMissDiagnosticsCard(
                            entries = entries,
                            onClearEntries = { WakeNearMissDiagnosticsRegistry.clear() }
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            // 1. Manual VAD offset starts OFF (AUTO) -> manual slider section collapsed, active offset == 0f
            assertFalse(AppSettingsManager.isManualVadOffsetEnabled(context))
            assertEquals(0f, AppSettingsManager.ambientNoiseFloorOffsetDbState.value, 0.01f)
            composeTestRule.onNodeWithTag("diagnostics_wake_manual_vad_offset_badge", useUnmergedTree = true)
                .assertTextContains("AUTO")
            assertEquals(
                0,
                composeTestRule.onAllNodesWithTag("diagnostics_wake_noise_floor_offset_slider").fetchSemanticsNodes().size
            )

            // 2. Toggle ON -> unlocks manual VAD dB offset slider and presets, restores default target (+6 dB)
            composeTestRule.onNodeWithTag("diagnostics_wake_manual_vad_offset_switch")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()

            assertTrue(AppSettingsManager.isManualVadOffsetEnabled(context))
            assertEquals(
                AppSettingsManager.DEFAULT_MANUAL_VAD_OFFSET_TARGET_DB,
                AppSettingsManager.ambientNoiseFloorOffsetDbState.value,
                0.01f
            )
            composeTestRule.onNodeWithTag("diagnostics_wake_manual_vad_offset_badge", useUnmergedTree = true)
                .assertTextContains("+6 dB")
            composeTestRule.onNodeWithTag("diagnostics_wake_noise_floor_offset_slider").assertIsDisplayed()

            // Select +12 dB preset chip -> updates active & remembered offset to 12 dB
            composeTestRule.onNodeWithTag("diagnostics_wake_noise_floor_chip_12")
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()
            assertEquals(12f, AppSettingsManager.ambientNoiseFloorOffsetDbState.value, 0.01f)
            assertEquals(12f, AppSettingsManager.getManualVadOffsetTargetDb(context), 0.01f)
            composeTestRule.onNodeWithTag("diagnostics_wake_manual_vad_offset_badge", useUnmergedTree = true)
                .assertTextContains("+12 dB")

            // 3. Toggle OFF -> reverts active offset to 0 dB while remembering 12 dB target
            composeTestRule.onNodeWithTag("diagnostics_wake_manual_vad_offset_switch").performClick()
            composeTestRule.waitForIdle()
            assertFalse(AppSettingsManager.isManualVadOffsetEnabled(context))
            assertEquals(0f, AppSettingsManager.ambientNoiseFloorOffsetDbState.value, 0.01f)
            assertEquals(12f, AppSettingsManager.getManualVadOffsetTargetDb(context), 0.01f)

            // 4. Toggle ON again -> restores 12 dB
            composeTestRule.onNodeWithTag("diagnostics_wake_manual_vad_offset_switch").performClick()
            composeTestRule.waitForIdle()
            assertTrue(AppSettingsManager.isManualVadOffsetEnabled(context))
            assertEquals(12f, AppSettingsManager.ambientNoiseFloorOffsetDbState.value, 0.01f)

            // 5. Near-Miss Copy & Export >= 48dp buttons with ISO timestamps, JSON summary & inline feedback
            composeTestRule.onNodeWithTag("diagnostics_near_miss_copy_button")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()

            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val nearMissClip = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            assertTrue(nearMissClip.contains("GEMI WAKE NEAR-MISS"))
            assertTrue(nearMissClip.contains("hey jenny"))
            assertTrue(nearMissClip.contains("ISO-8601"))
            assertTrue(nearMissClip.contains("--- STRUCTURED JSON SUMMARY ---"))
            assertTrue(nearMissClip.contains("\"activeNoiseFloorOffsetDb\""))
            composeTestRule.onNodeWithTag("diagnostics_near_miss_action_status_text")
                .assertIsDisplayed()
                .assertTextContains("Copied 1 near-miss entries", substring = true)

            composeTestRule.onNodeWithTag("diagnostics_near_miss_export_button")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()

            val chooserIntent = Shadows.shadowOf(activity).nextStartedActivity
            assertNotNull("Export button must launch chooser intent", chooserIntent)
            assertEquals(Intent.ACTION_CHOOSER, chooserIntent.action)
            composeTestRule.onNodeWithTag("diagnostics_near_miss_action_status_text")
                .assertIsDisplayed()
                .assertTextContains("Exported 1 near-miss entries", substring = true)
        } finally {
            WakeNearMissDiagnosticsRegistry.clear()
            AppSettingsManager.setAmbientNoiseFloorOffsetDb(context, 0f)
            AppSettingsManager.setManualVadOffsetEnabled(context, false)
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun waitUntil(timeoutMs: Long = 2000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(30L)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }
}
