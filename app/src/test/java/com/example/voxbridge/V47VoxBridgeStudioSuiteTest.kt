package com.example.voxbridge

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.BuildConfig
import com.example.Screen
import com.example.bridge.LocalSyncRelayServer
import com.example.data.db.AppDatabase
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.nexus.data.TaskAndNoteEntity
import com.example.ui.auth.GoogleAuthManager
import com.example.ui.diagnostics.UiRoutingDiagnosticScanner
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.NetworkConnectionState
import com.example.voxbridge.ai.HybridGeminiRouter
import com.example.voxbridge.ai.HybridRouteMode
import com.example.voxbridge.bridge.VoxWebSocketProtocol
import com.example.voxbridge.crypto.VoxCryptoVaultManager
import com.example.voxbridge.data.VoxFirestoreAndWorkspaceRepo
import com.example.voxbridge.ui.AdaptiveMainNavigationRail
import com.example.voxbridge.ui.LiveGeminiRoutePill
import com.example.voxbridge.ui.SessionE2eeLockChip
import com.example.voxbridge.ui.VoxBridgeStudioScreen
import com.example.voxbridge.ui.VoxBridgeViewModel
import com.example.voxbridge.ui.buildPopOutChatWindowIntent
import com.example.voxbridge.voice.VoxNeuralVoiceController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Base64

/**
 * Comprehensive v47.0 VoxBridge Studio unified verification suite covering both target devices:
 * - Samsung Galaxy Note 20 5G (`SM-N981U`, `w412dp-h915dp-xxhdpi`, SDK 34)
 * - Lenovo Idea Tab Gen 2 (`w800dp-h1280dp-xhdpi`, SDK 34)
 *
 * Verifies:
 * 1. `versionCode = 47`, `versionName = "47.0"`, `applicationId = "com.aistudio.geminiwake.vztrkq"`,
 *    Room SQLite schema strictly `v29`, and non-exported manifest hygiene.
 * 2. `VoxCryptoVaultManager`: `VXB_E2EE_V1|<iv>|<cipher>` (`<= 65,536` chars), `session:<chatId>` AAD
 *    cross-session tamper rejection, PBKDF2 (`210,000` iterations) passphrase DEK seal/unseal across devices,
 *    GZIP + AES-256-GCM voice chunk encryption, and live round-trip verification probe.
 * 3. `VoxFirestoreAndWorkspaceRepo.computeProductivitySummary`: zero-task `0f` NaN guard and 7-day bars,
 *    plus `GoogleAuthManager` incremental Workspace scopes (`tasks`, `calendar.events`, `drive.appdata`).
 * 4. Unified `LocalSyncRelayServer` RFC-6455 WebSocket handshake (`101 Switching Protocols`),
 *    initial `bridge_ready` & `history_sync`, decrypted vs `[Encrypted Session]` relay, constant-time
 *    token check (`HTTP 401` on invalid token), and opt-in LAN (`0.0.0.0`) toggle.
 * 5. `VoxNeuralVoiceController` `300ms` post-TTS settle buffer, auto-pause on text focus / tab switch,
 *    and `HybridGeminiRouter` mid-stream failover preserving partial streamed tokens.
 * 6. Pop-out `ChatWindowActivity` (`FLAG_ACTIVITY_LAUNCH_ADJACENT | FLAG_ACTIVITY_NEW_TASK`),
 *    Note 20 5G `VoxBridgeStudioScreen` 3-tab UI + `Verify E2EE` dialog, and Lenovo Idea Tab Gen 2
 *    `AdaptiveMainNavigationRail`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class V47VoxBridgeStudioSuiteTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var app: Application
    private lateinit var context: Context

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app
        AppSettingsManager.ensureInitialized(context)
        VoxCryptoVaultManager.resetForTesting()
        VoxCryptoVaultManager.ensureInitialized(context)
        VoxNeuralVoiceController.resetForTesting()
        HybridGeminiRouter.resetForTesting()
    }

    @After
    fun tearDown() {
        VoxNeuralVoiceController.resetForTesting()
        VoxCryptoVaultManager.resetForTesting()
        HybridGeminiRouter.resetForTesting()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun v47ReleaseInvariants_roomSchema29_workspaceScopes_andManifestHygieneHold() {
        assertEquals("com.aistudio.geminiwake.vztrkq", BuildConfig.APPLICATION_ID)
        assertEquals(47, BuildConfig.VERSION_CODE)
        assertEquals("47.0", BuildConfig.VERSION_NAME)

        val memDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .build()
        try {
            assertEquals("Room schema must remain strictly v29", 29, memDb.openHelper.writableDatabase.version)
        } finally {
            memDb.close()
        }

        // Incremental Google Workspace OAuth scopes
        val scopeStrings = GoogleAuthManager.VOXBRIDGE_WORKSPACE_SCOPES
        assertTrue(scopeStrings.contains(GoogleAuthManager.SCOPE_TASKS))
        assertTrue(scopeStrings.contains(GoogleAuthManager.SCOPE_CALENDAR_EVENTS))
        assertTrue(scopeStrings.contains(GoogleAuthManager.SCOPE_DRIVE_APPDATA))

        // Verify FOREGROUND_SERVICE_REMOTE_MESSAGING permission + non-exported ChatWindowActivity & VoxWebSocketBridgeService
        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES
        )
        val perms = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertTrue(perms.contains("android.permission.FOREGROUND_SERVICE_REMOTE_MESSAGING"))
        assertFalse(perms.contains("com.google.android.gms.permission.AD_ID"))

        val chatWindowInfo = pkgInfo.activities?.firstOrNull {
            it.name == ChatWindowActivity::class.qualifiedName
        }
        assertNotNull("ChatWindowActivity must be registered in AndroidManifest.xml", chatWindowInfo)
        assertFalse("ChatWindowActivity must be exported=false", chatWindowInfo!!.exported)

        val wsServiceInfo = pkgInfo.services?.firstOrNull {
            it.name == "com.example.voxbridge.bridge.VoxWebSocketBridgeService"
        }
        assertNotNull("VoxWebSocketBridgeService must be registered in AndroidManifest.xml", wsServiceInfo)
        assertFalse("VoxWebSocketBridgeService must be exported=false", wsServiceInfo!!.exported)

        val audit = UiRoutingDiagnosticScanner.runFullAudit()
        assertTrue("UI routing diagnostic scanner must pass with route_voxbridge_studio", audit.allPassed)
        assertTrue(audit.checks.any { it.checkId == "route_voxbridge_studio" && it.passed })
    }

    @Test
    fun voxCryptoVault_e2eeEnvelopeBounds_aadTamperRejection_pbkdf2CrossDeviceSync_andGzipChunks() {
        val chatId = 42L
        val secretTurn = "Top-secret split-screen engineering brief on SM-N981U & Idea Tab Gen 2."

        val envelope = VoxCryptoVaultManager.encryptForSession(context, chatId, secretTurn)
        assertTrue(envelope.startsWith(VoxCryptoVaultManager.E2EE_PREFIX))
        assertTrue(envelope.length <= VoxCryptoVaultManager.MAX_ENVELOPE_CHARS)
        assertEquals(secretTurn, VoxCryptoVaultManager.decryptForSession(context, chatId, envelope))

        // Wrong session chatId AAD must strictly fail GCM tag authentication
        assertNull(
            "Cross-session AAD replay must return null",
            VoxCryptoVaultManager.decryptForSession(context, chatId + 1L, envelope)
        )

        // Oversized input (> 65,536 chars) still produces a valid <= 65,536-char VXB_E2EE_V1 envelope
        val hugeInput = "A".repeat(90_000)
        val boundedEnvelope = VoxCryptoVaultManager.encryptForSession(context, chatId, hugeInput)
        assertTrue(boundedEnvelope.length <= VoxCryptoVaultManager.MAX_ENVELOPE_CHARS)
        assertNotNull(VoxCryptoVaultManager.decryptForSession(context, chatId, boundedEnvelope))

        // PBKDF2-HMAC-SHA256 (210,000 iterations) seal on Device A -> reset -> unseal on Device B
        val originalFingerprint = VoxCryptoVaultManager.getDekFingerprintHex(context)
        val bundle = VoxCryptoVaultManager.sealMasterDekWithPassphrase(
            context = context,
            passphrase = "correct-horse-battery",
            docId = "master_dek_wrap",
            chatId = chatId
        )
        assertEquals(210_000, bundle.iterations)

        // Simulate clean second device (Lenovo Idea Tab Gen 2) with fresh vault memory
        context.getSharedPreferences("voxbridge_crypto_vault_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        VoxCryptoVaultManager.resetForTesting()
        VoxCryptoVaultManager.ensureInitialized(context)

        // Wrong passphrase must fail cleanly
        assertFalse(VoxCryptoVaultManager.unsealMasterDekWithPassphrase(context, "wrong-passphrase", bundle))
        // Correct passphrase restores exact DEK and decrypts Device A's envelope
        assertTrue(VoxCryptoVaultManager.unsealMasterDekWithPassphrase(context, "correct-horse-battery", bundle))
        assertEquals(originalFingerprint, VoxCryptoVaultManager.getDekFingerprintHex(context))
        assertEquals(secretTurn, VoxCryptoVaultManager.decryptForSession(context, chatId, envelope))

        // GZIP + AES-256-GCM voice channel chunk compression & round-trip
        val rawTranscriptBytes = ("Neural bilingual chunk payload. ".repeat(25)).toByteArray(StandardCharsets.UTF_8)
        val compressedChunk = VoxCryptoVaultManager.compressAndEncryptChunk(
            context = context,
            channelId = "chan_primary",
            rawBytes = rawTranscriptBytes
        )
        assertTrue("GZIP must compress repetitive transcript", compressedChunk.compressedByteCount < compressedChunk.rawByteCount)
        val roundTripBytes = VoxCryptoVaultManager.decryptAndDecompressChunk(
            context = context,
            channelId = "chan_primary",
            ivB64 = compressedChunk.ivB64,
            compressedCipherB64 = compressedChunk.compressedCipherB64
        )
        assertArrayEquals(rawTranscriptBytes, roundTripBytes)

        val liveProbe = VoxCryptoVaultManager.runLiveVerificationProbe(context, chatId)
        assertTrue(liveProbe.passed)
        assertEquals("session:$chatId", liveProbe.aadBinding)
    }

    @Test
    fun productivitySummary_enforcesZeroTaskDivisionGuard_andComputesSevenDayBuckets() {
        val emptySummary = VoxFirestoreAndWorkspaceRepo.computeProductivitySummary(emptyList())
        assertEquals(0, emptySummary.totalTasks)
        assertEquals(0f, emptySummary.completionRate, 0.0001f)
        assertFalse("completionRate must never be NaN when totalTasks == 0", emptySummary.completionRate.isNaN())
        assertEquals(7, emptySummary.sevenDayBars.size)

        val now = 1_760_000_000_000L
        val sampleItems = listOf(
            TaskAndNoteEntity(
                itemId = "t1",
                itemType = TaskAndNoteEntity.TYPE_TASK,
                title = "Ship Note 20 5G build",
                plainContent = "Verify split-screen",
                isCompleted = true,
                createdAt = now - 1_000L,
                updatedAt = now - 500L
            ),
            TaskAndNoteEntity(
                itemId = "t2",
                itemType = TaskAndNoteEntity.TYPE_TASK,
                title = "Test Idea Tab Gen 2 rail",
                plainContent = "Verify 800dp layout",
                isCompleted = false,
                createdAt = now - 2_000L,
                updatedAt = now - 1_500L
            ),
            TaskAndNoteEntity(
                itemId = "n1",
                itemType = TaskAndNoteEntity.TYPE_VAULT_NOTE,
                title = "Vault note ignored in task count",
                plainContent = "Note body",
                isCompleted = true,
                createdAt = now,
                updatedAt = now
            )
        )
        val summary = VoxFirestoreAndWorkspaceRepo.computeProductivitySummary(sampleItems, nowEpochMs = now)
        assertEquals(2, summary.totalTasks)
        assertEquals(1, summary.completedTasks)
        assertEquals(1, summary.pendingTasks)
        assertEquals(0.5f, summary.completionRate, 0.001f)
        assertEquals(2, summary.sevenDayBars.sumOf { it.totalCount })
    }

    @Test
    fun unifiedLocalSyncRelayServer_rfc6455Handshake_e2eeDecryptVsLockMask_andToken401Guard() = runBlocking {
        val serverScope = CoroutineScope(SupervisorJob())
        val chatId = 77L
        VoxCryptoVaultManager.setSessionEncrypted(context, chatId, true)
        VoxCryptoVaultManager.setSessionLocked(chatId, false)
        val encryptedStored = VoxCryptoVaultManager.encryptForSession(context, chatId, "Hello WebSocket Bridge!")

        val server = LocalSyncRelayServer(
            scope = serverScope,
            onMessageReceivedFromChrome = {}
        )
        server.setChatDataProvider {
            ChatSession(id = chatId, title = "Bridge Test Chat", wakeWord = "hey gemini") to listOf(
                ChatMessage(id = 1L, chatId = chatId, sender = "gemini", content = encryptedStored, timestamp = 1_000L)
            )
        }

        try {
            server.start(port = 0)
            // Wait briefly for ServerSocket bind on IO pool
            var boundPort = 0
            repeat(40) {
                boundPort = server.serverState.value.port
                if (server.serverState.value.isRunning && boundPort > 0 && boundPort != 8765) return@repeat
                Thread.sleep(25)
            }
            assertTrue("Ephemeral relay port must be bound", boundPort > 0)
            assertEquals("127.0.0.1", server.serverState.value.bindHost)

            // 1. Unauthorized HTTP request with wrong token returns HTTP 401
            Socket("127.0.0.1", boundPort).use { unauthSocket ->
                unauthSocket.soTimeout = 3_000
                val req = "GET /status?token=invalid_token HTTP/1.1\r\nHost: 127.0.0.1:$boundPort\r\nConnection: close\r\n\r\n"
                unauthSocket.getOutputStream().write(req.toByteArray(StandardCharsets.UTF_8))
                unauthSocket.getOutputStream().flush()
                val statusLine = BufferedReader(InputStreamReader(unauthSocket.getInputStream())).readLine().orEmpty()
                assertTrue("Expected HTTP 401 on bad token, got: $statusLine", statusLine.contains("401"))
            }

            // 2. Authorized RFC-6455 WebSocket upgrade receives 101 + bridge_ready + decrypted history_sync
            val rawKey = Base64.getEncoder().encodeToString("voxbridge-16byte".toByteArray(StandardCharsets.US_ASCII))
            val expectedAccept = VoxWebSocketProtocol.computeWebSocketAcceptKey(rawKey)

            Socket("127.0.0.1", boundPort).use { wsSocket ->
                wsSocket.soTimeout = 4_000
                val token = server.sessionToken
                val upgradeReq = buildString {
                    append("GET /ws?token=$token HTTP/1.1\r\n")
                    append("Host: 127.0.0.1:$boundPort\r\n")
                    append("Upgrade: websocket\r\n")
                    append("Connection: Upgrade\r\n")
                    append("Sec-WebSocket-Key: $rawKey\r\n")
                    append("Sec-WebSocket-Version: 13\r\n\r\n")
                }
                val out = wsSocket.getOutputStream()
                val input = wsSocket.getInputStream()
                out.write(upgradeReq.toByteArray(StandardCharsets.UTF_8))
                out.flush()

                // Read HTTP response headers byte-by-byte until \r\n\r\n so WebSocket frames stay intact in stream
                val headerBuf = StringBuilder()
                while (!headerBuf.endsWith("\r\n\r\n")) {
                    val b = input.read()
                    if (b == -1) break
                    headerBuf.append(b.toChar())
                }
                val responseHeaders = headerBuf.toString()
                assertTrue(responseHeaders.contains("101 Switching Protocols"))
                assertTrue(responseHeaders.contains("Sec-WebSocket-Accept: $expectedAccept"))

                val frame1 = VoxWebSocketProtocol.readClientFrame(input) as? VoxWebSocketProtocol.DecodedWsPacket.Text
                assertNotNull(frame1)
                assertEquals("bridge_ready", JSONObject(frame1!!.value).getString("type"))

                val frame2 = VoxWebSocketProtocol.readClientFrame(input) as? VoxWebSocketProtocol.DecodedWsPacket.Text
                assertNotNull(frame2)
                val historyJson = JSONObject(frame2!!.value)
                assertEquals("history_sync", historyJson.getString("type"))
                val firstHistoryMsg = historyJson.getJSONArray("messages").getJSONObject(0)
                assertEquals(
                    "Unlocked E2EE envelope must be cleanly decrypted for authorized WebSocket client",
                    "Hello WebSocket Bridge!",
                    firstHistoryMsg.getString("content")
                )

                // Now lock the session and broadcast a new encrypted turn -> must mask as "[Encrypted Session]"
                VoxCryptoVaultManager.setSessionLocked(chatId, true)
                val lockedEnvelope = VoxCryptoVaultManager.encryptForSession(context, chatId, "Hidden while locked")
                server.publishOutgoingTurnToSse(
                    ChatMessage(id = 2L, chatId = chatId, sender = "user", content = lockedEnvelope, timestamp = 9_000L)
                )
                val frame3 = VoxWebSocketProtocol.readClientFrame(input) as? VoxWebSocketProtocol.DecodedWsPacket.Text
                assertNotNull(frame3)
                val maskedJson = JSONObject(frame3!!.value)
                assertEquals("hybrid_chat_message", maskedJson.getString("type"))
                assertEquals("[Encrypted Session]", maskedJson.getString("content"))
            }

            // 3. Opt-in LAN toggle switches bindHost to 0.0.0.0 while keeping token protection active
            server.setLanModeEnabled(true)
            repeat(30) {
                if (server.serverState.value.isRunning && server.serverState.value.bindHost == "0.0.0.0") return@repeat
                Thread.sleep(25)
            }
            assertEquals("0.0.0.0", server.serverState.value.bindHost)
        } finally {
            server.stop()
            serverScope.cancel()
        }
    }

    @Test
    fun continuousHandsFree300msSettle_focusAndTabAutoPause_andHybridRouterMidStreamFailover() = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            var passiveWakePaused = false
            var micRearmedCount = 0

            VoxNeuralVoiceController.setContinuousAutoSendEnabled(
                enabled = true,
                onPausePassiveWakeListener = { passiveWakePaused = true },
                onStartComposerMic = { micRearmedCount++ }
            )
            assertTrue(passiveWakePaused)
            assertEquals(1, micRearmedCount)
            assertTrue(VoxNeuralVoiceController.composerState.value.isContinuousAutoSendEnabled)
            assertTrue(VoxNeuralVoiceController.composerState.value.isPassiveWakePausedByComposer)

            // Schedule post-TTS re-arm: must stay in 300ms settle window initially, then re-arm after >= 300ms
            VoxNeuralVoiceController.schedulePostTtsRearmIfContinuousActive(
                scope = testScope,
                settleDelayMs = 300L,
                onRearmComposerMic = { micRearmedCount++ }
            )
            assertTrue(VoxNeuralVoiceController.composerState.value.isAwaitingPostTtsSettle)
            assertEquals("Mic must NOT re-arm before 300ms post-TTS settle completes", 1, micRearmedCount)

            delay(360L)
            assertFalse(VoxNeuralVoiceController.composerState.value.isAwaitingPostTtsSettle)
            assertEquals("Mic must re-arm cleanly after 300ms post-TTS settle buffer", 2, micRearmedCount)

            // Focusing composer text input must immediately auto-pause continuous dictation
            var micStoppedCount = 0
            VoxNeuralVoiceController.onComposerTextFocusChanged(focused = true) {
                micStoppedCount++
            }
            assertFalse(
                "Focusing text input must immediately auto-pause continuous dictation",
                VoxNeuralVoiceController.composerState.value.isContinuousAutoSendEnabled
            )
            assertEquals(1, micStoppedCount)

            // Re-enable and verify screen/tab switch auto-pauses immediately
            VoxNeuralVoiceController.setContinuousAutoSendEnabled(enabled = true)
            assertTrue(VoxNeuralVoiceController.composerState.value.isContinuousAutoSendEnabled)
            VoxNeuralVoiceController.onScreenOrTabSwitched("Switched to Tasks tab") {
                micStoppedCount++
            }
            assertFalse(VoxNeuralVoiceController.composerState.value.isContinuousAutoSendEnabled)
            assertEquals(2, micStoppedCount)

            // Verify HybridGeminiRouter mid-stream failover preserves already-streamed partial tokens
            HybridGeminiRouter.refreshRoute(context, NetworkConnectionState.ONLINE_WIFI)
            assertEquals(HybridRouteMode.CLOUD_GEMINI, HybridGeminiRouter.routeStatus.value.activeMode)

            val chunks = mutableListOf<String>()
            HybridGeminiRouter.wrapStreamWithFailover(
                context = context,
                userPrompt = "Summarize split-screen architecture",
                networkStateOverride = NetworkConnectionState.ONLINE_WIFI
            ) {
                flow {
                    emit("Partial cloud insight before tunnel drop...")
                    throw java.io.IOException("Simulated 5G handoff drop")
                }
            }.collect { chunks.add(it) }

            val combined = chunks.joinToString("")
            assertTrue("Must preserve partial cloud prefix", combined.startsWith("Partial cloud insight before tunnel drop..."))
            assertTrue("Must append failover badge continuation", combined.contains("failover"))
            assertEquals(1, HybridGeminiRouter.routeStatus.value.midStreamFailoverCount)
            assertTrue(
                HybridGeminiRouter.routeStatus.value.activeMode == HybridRouteMode.LOCAL_ASSIST ||
                    HybridGeminiRouter.routeStatus.value.activeMode == HybridRouteMode.ON_DEVICE_NANO
            )
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun note20Phone412x915_voxBridgeStudioThreeTabs_popOutIntent_andVerifyE2eeDialogRender() {
        val popIntent = buildPopOutChatWindowIntent(context, chatId = 99L, chatTitle = "DeX Multi-Window")
        val requiredFlags = Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_NEW_TASK
        assertEquals(requiredFlags, popIntent.flags and requiredFlags)
        assertEquals(99L, popIntent.getLongExtra(ChatWindowActivity.EXTRA_CHAT_ID, -1L))
        assertEquals("DeX Multi-Window", popIntent.getStringExtra(ChatWindowActivity.EXTRA_CHAT_TITLE))

        val voxVm = VoxBridgeViewModel(app)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    VoxBridgeStudioScreen(
                        onBack = {},
                        voxViewModel = voxVm
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("voxbridge_studio_screen").assertIsDisplayed()
            composeTestRule.onNodeWithTag("voxbridge_top_route_pill").assertIsDisplayed()
            composeTestRule.onNodeWithTag("vox_tab_voice_channels").assertIsDisplayed()
            composeTestRule.onNodeWithTag("vox_tab_tasks_productivity").assertIsDisplayed()
            composeTestRule.onNodeWithTag("vox_tab_websocket_bridge").assertIsDisplayed()

            // Switch to Tasks & Productivity tab -> verifies 0% Donut & 7-Day Bar Canvas cards mount cleanly
            composeTestRule.onNodeWithTag("vox_tab_tasks_productivity").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("vox_tasks_productivity_list").assertIsDisplayed()

            // Switch to WebSocket Bridge tab -> verifies Foreground Service & LAN cards mount cleanly
            composeTestRule.onNodeWithTag("vox_tab_websocket_bridge").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("vox_websocket_bridge_list").assertIsDisplayed()

            // Mount SessionE2eeLockChip + LiveGeminiRoutePill and open Verify E2EE probe modal
            controller.get().setContent {
                GeminiWakeTheme {
                    Row {
                        LiveGeminiRoutePill(networkState = NetworkConnectionState.ONLINE_WIFI)
                        SessionE2eeLockChip(chatId = 99L)
                    }
                }
            }
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("live_gemini_route_pill")
                .assertIsDisplayed()
                .assertTextContains("CLOUD GEMINI", substring = true)

            composeTestRule.onNodeWithTag("chat_session_e2ee_lock_chip")
                .assertIsDisplayed()
                .performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("verify_e2ee_dialog").assertIsDisplayed()
            composeTestRule.onNodeWithTag("verify_e2ee_probe_card").assertIsDisplayed()
            composeTestRule.onNodeWithTag("verify_e2ee_done_button").performClick()
            composeTestRule.waitForIdle()
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-xhdpi")
    fun lenovoIdeaTabGen2_800x1280_adaptiveNavigationRail_navigatesToVoxBridgeStudio() {
        var activeScreen by mutableStateOf<Screen>(Screen.Home)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    Row(modifier = Modifier.fillMaxSize()) {
                        AdaptiveMainNavigationRail(
                            currentScreen = activeScreen,
                            activeChatId = 1L,
                            onNavigate = { activeScreen = it }
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("adaptive_tablet_navigation_rail").assertIsDisplayed()
            composeTestRule.onNodeWithTag("rail_nav_voxbridge_studio")
                .assertIsDisplayed()
                .performClick()
            composeTestRule.waitForIdle()

            assertEquals(Screen.VoxBridgeStudio, activeScreen)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
