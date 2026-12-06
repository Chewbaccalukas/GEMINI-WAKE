package com.example

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.cache.BufferMetrics
import com.example.data.db.AppDatabase
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.haptics.HapticConstantKind
import com.example.haptics.HapticFeedbackManager
import com.example.haptics.HapticLightPreferenceRepository
import com.example.nexus.data.SyncQueueOperationEntity
import com.example.ui.components.AdaptiveSyncPillRestoreChip
import com.example.ui.components.AdaptiveSyncSettingsCard
import com.example.ui.components.DraggableAdaptiveSyncResetPill
import com.example.ui.components.computeClampedOverlayPillOffset
import com.example.ui.components.computeNormalizedOverlayPillOffset
import com.example.ui.screens.ChatDetailScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.BridgeAndSyncTelemetryTracker
import com.example.util.SyncErrorAndFlushCoordinator
import com.example.voice.BatterySaverMonitorWorker
import com.example.voice.WakeWordManager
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class V78ReleaseHapticToggleAndSyncPillTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(app)
        HapticLightPreferenceRepository.resetForTest()
        HapticLightPreferenceRepository.ensureInitialized(app)
        HapticFeedbackManager.resetForTest()
        BatterySaverMonitorWorker.resetTestingOverrides()
        BridgeAndSyncTelemetryTracker.resetForTest()
        SyncErrorAndFlushCoordinator.onClearUiErrorsCallback = null
        SyncErrorAndFlushCoordinator.onFlushActiveCloudCallback = null
        AppSettingsManager.setAdaptiveSyncResetPillEnabled(app, true)
        AppSettingsManager.resetAdaptiveSyncResetPillNormalizedOffset(app)
    }

    @After
    fun tearDown() {
        HapticFeedbackManager.resetForTest()
        HapticLightPreferenceRepository.resetForTest()
        BatterySaverMonitorWorker.resetTestingOverrides()
        BridgeAndSyncTelemetryTracker.resetForTest()
        SyncErrorAndFlushCoordinator.onClearUiErrorsCallback = null
        SyncErrorAndFlushCoordinator.onFlushActiveCloudCallback = null
        AppSettingsManager.setAdaptiveSyncResetPillEnabled(app, true)
        AppSettingsManager.resetAdaptiveSyncResetPillNormalizedOffset(app)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun version78Constants_andArchitecturalLocksHold() {
        assertEquals(78, BuildConfig.VERSION_CODE)
        assertEquals("78.0", BuildConfig.VERSION_NAME)
        assertEquals("com.aistudio.geminiwake.vztrkq", BuildConfig.APPLICATION_ID)
        assertEquals(300L, WakeWordManager.POST_TTS_SETTLE_BUFFER_MS)

        val memDb = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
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
    fun settingsHapticVibrationToggle_controlsRepositoryAndDispatchesVibration() {
        HapticLightPreferenceRepository.setVibrationEnabled(app, true)
        var hardwareVibrateCount = 0
        HapticFeedbackManager.configureForTest(
            onViewHapticConstant = { true },
            onHardwareVibrate = { _, _ ->
                hardwareVibrateCount++
                true
            }
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    SettingsScreen(
                        chats = emptyList(),
                        configuredWakeWords = emptyList(),
                        wakeWordSensitivity = 0.6f,
                        isListening = false,
                        isHandsFreeActive = false,
                        onBack = {},
                        onSetWakeWordSensitivity = {},
                        onAddCustomWakeWord = { _, _, _ -> }
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_lazy_column")
                .performScrollToKey("settings_haptic_manager_gateway_item")
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_haptic_vibration_switch")
                .assertIsDisplayed()
                .assertIsOn()
                .performClick()
            composeTestRule.waitForIdle()

            assertFalse(
                "Haptic vibration should be OFF after tapping Settings toggle",
                HapticLightPreferenceRepository.configState.value.vibrationEnabled
            )
            composeTestRule.onNodeWithTag("settings_haptic_vibration_switch").assertIsOff()

            // Verify vibration dispatch is suppressed while OFF
            val beforeMutedCount = hardwareVibrateCount
            val mutedRecord = HapticFeedbackManager.triggerUiGestureTick(
                context = app,
                constantKind = HapticConstantKind.CONFIRM,
                triggerLabel = "Muted Check"
            )
            assertNotNull(mutedRecord)
            assertFalse(mutedRecord!!.hardwareVibrated)
            assertFalse(mutedRecord.viewHapticPerformed)
            assertEquals(beforeMutedCount, hardwareVibrateCount)

            // Toggle back ON
            composeTestRule.onNodeWithTag("settings_haptic_vibration_switch")
                .performClick()
            composeTestRule.waitForIdle()

            assertTrue(
                "Haptic vibration should be ON after second tap",
                HapticLightPreferenceRepository.configState.value.vibrationEnabled
            )
            composeTestRule.onNodeWithTag("settings_haptic_vibration_switch").assertIsOn()
            assertTrue(
                "Toggling ON should fire tactile confirmation",
                hardwareVibrateCount > beforeMutedCount
            )
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun draggableAdaptiveSyncResetPill_forceSyncClearDismissRestoreAndBounds() {
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 68
        BatterySaverMonitorWorker.isChargingOverrideForTesting = false
        BatterySaverMonitorWorker.evaluateAndApplyBatteryState(app)

        // Simulate failed Firestore sync telemetry and a failed Room sync queue operation
        BridgeAndSyncTelemetryTracker.recordFirestoreSyncOp(
            latencyMs = 45L,
            operation = "TEST_FAILED_SYNC",
            success = false,
            docPath = "users/test/op",
            context = app,
            errorMessage = "Simulated network timeout"
        )
        runBlocking {
            val db = AppDatabase.getDatabase(app, this)
            val now = System.currentTimeMillis()
            db.nexusWorkspaceDao().enqueueSyncOperation(
                SyncQueueOperationEntity(
                    opId = 0L,
                    operationType = SyncQueueOperationEntity.OP_FIRESTORE_THREAD_SYNC,
                    targetEntityId = "v78_failed_op_1",
                    payloadJson = "{}",
                    attemptCount = 3,
                    status = SyncQueueOperationEntity.STATUS_FAILED,
                    lastError = "Simulated timeout",
                    createdAt = now,
                    updatedAt = now
                )
            )
        }

        var clearUiErrorsCalls = 0
        var flushCloudCalls = 0
        SyncErrorAndFlushCoordinator.onClearUiErrorsCallback = { clearUiErrorsCalls++ }
        SyncErrorAndFlushCoordinator.onFlushActiveCloudCallback = { flushCloudCalls++ }

        var openSettingsCalls = 0
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    val pillEnabled by AppSettingsManager.adaptiveSyncResetPillEnabled.collectAsStateWithLifecycle()
                    Box(modifier = Modifier.fillMaxSize()) {
                        DraggableAdaptiveSyncResetPill(
                            visible = pillEnabled,
                            onOpenAdaptiveSyncSettings = { openSettingsCalls++ }
                        )
                        AdaptiveSyncPillRestoreChip(
                            visible = !pillEnabled,
                            onClick = { AppSettingsManager.setAdaptiveSyncResetPillEnabled(app, true) },
                            testTag = "test_restore_sync_pill_chip"
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            // Pill renders with Force Sync, Clear, Status Badge, Drag Handle, and Dismiss controls
            composeTestRule.onNodeWithTag("draggable_adaptive_sync_reset_pill").assertIsDisplayed()
            composeTestRule.onNodeWithTag("adaptive_sync_pill_drag_handle").assertIsDisplayed()
            composeTestRule.onNodeWithTag("adaptive_sync_pill_status_badge").assertIsDisplayed()
            composeTestRule.onNodeWithTag("adaptive_sync_pill_force_sync_button").assertIsDisplayed()
            composeTestRule.onNodeWithTag("adaptive_sync_pill_clear_errors_button").assertIsDisplayed()
            composeTestRule.onNodeWithTag("adaptive_sync_pill_dismiss_button").assertIsDisplayed()

            // 1. Tap Clear Errors -> clears telemetry/auth errors and re-queues failed Room op
            composeTestRule.onNodeWithTag("adaptive_sync_pill_clear_errors_button").performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, clearUiErrorsCalls)
            assertTrue(BridgeAndSyncTelemetryTracker.telemetryState.value.lastFirestoreSyncSuccess)

            // Wait briefly for IO coroutine that resets STATUS_FAILED -> STATUS_QUEUED
            val deadlineMs = System.currentTimeMillis() + 3_000L
            var resetStatus = SyncQueueOperationEntity.STATUS_FAILED
            runBlocking {
                val dao = AppDatabase.getDatabase(app, this).nexusWorkspaceDao()
                while (System.currentTimeMillis() < deadlineMs) {
                    val op = dao.getAllSyncOperationsSync(limit = 50)
                        .firstOrNull { it.targetEntityId == "v78_failed_op_1" }
                    if (op != null && op.status == SyncQueueOperationEntity.STATUS_QUEUED) {
                        resetStatus = op.status
                        break
                    }
                    kotlinx.coroutines.delay(25L)
                }
            }
            assertEquals(SyncQueueOperationEntity.STATUS_QUEUED, resetStatus)

            // 2. Tap Force Sync -> clears + invokes manual flush callback
            composeTestRule.onNodeWithTag("adaptive_sync_pill_force_sync_button").performClick()
            composeTestRule.waitForIdle()
            assertEquals(2, clearUiErrorsCalls)
            assertEquals(1, flushCloudCalls)

            // 3. Tap status badge -> invokes onOpenAdaptiveSyncSettings
            composeTestRule.onNodeWithTag("adaptive_sync_pill_status_badge").performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, openSettingsCalls)

            // 4. Dismiss pill via Close (X) -> pill hides and Restore Chip becomes visible
            composeTestRule.onNodeWithTag("adaptive_sync_pill_dismiss_button").performClick()
            composeTestRule.waitForIdle()
            assertFalse(AppSettingsManager.isAdaptiveSyncResetPillEnabled(app))
            composeTestRule.onNodeWithTag("test_restore_sync_pill_chip").assertIsDisplayed()

            // 5. Re-enable via Restore Chip -> pill returns
            composeTestRule.onNodeWithTag("test_restore_sync_pill_chip").performClick()
            composeTestRule.waitForIdle()
            assertTrue(AppSettingsManager.isAdaptiveSyncResetPillEnabled(app))
            composeTestRule.onNodeWithTag("draggable_adaptive_sync_reset_pill").assertIsDisplayed()
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        // Verify normalized clamping and persistence helpers
        val (nx, ny) = computeNormalizedOverlayPillOffset(
            pixelX = 5000f,
            pixelY = -200f,
            defaultNormX = AppSettingsManager.DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_X,
            defaultNormY = AppSettingsManager.DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_Y,
            containerWidthPx = 1080,
            containerHeightPx = 2200,
            pillWidthPx = 280,
            pillHeightPx = 100,
            safeLeftPx = 16,
            safeTopPx = 48,
            safeRightPx = 16,
            safeBottomPx = 48
        )
        assertEquals(1f, nx, 0.001f)
        assertEquals(0f, ny, 0.001f)
        val clamped = computeClampedOverlayPillOffset(
            normX = nx,
            normY = ny,
            defaultNormX = AppSettingsManager.DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_X,
            defaultNormY = AppSettingsManager.DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_Y,
            containerWidthPx = 1080,
            containerHeightPx = 2200,
            pillWidthPx = 280,
            pillHeightPx = 100,
            safeLeftPx = 16,
            safeTopPx = 48,
            safeRightPx = 16,
            safeBottomPx = 48
        )
        assertEquals(1080 - 16 - 280, clamped.x)
        assertEquals(48, clamped.y)

        AppSettingsManager.setAdaptiveSyncResetPillNormalizedOffset(app, 0.22f, 0.74f)
        val (savedX, savedY) = AppSettingsManager.getAdaptiveSyncResetPillNormalizedOffset(app)
        assertEquals(0.22f, savedX, 0.001f)
        assertEquals(0.74f, savedY, 0.001f)
        AppSettingsManager.resetAdaptiveSyncResetPillNormalizedOffset(app)
        val (resetX, resetY) = AppSettingsManager.getAdaptiveSyncResetPillNormalizedOffset(app)
        assertEquals(AppSettingsManager.DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_X, resetX, 0.001f)
        assertEquals(AppSettingsManager.DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_Y, resetY, 0.001f)
    }

    @Test
    fun homeAndChatRestoreChips_andAdaptiveSyncSettingsSwitch_reEnableDismissedPill() {
        AppSettingsManager.setAdaptiveSyncResetPillEnabled(app, false)

        val sampleChat = ChatSession(
            id = 78L,
            title = "Gemi Sync Chat",
            wakeWord = "Hey Gemini",
            systemInstruction = "",
            themeColorHex = "#38BDF8",
            iconName = "Sparkles"
        )
        val sampleMessages = listOf(
            ChatMessage(id = 1L, chatId = 78L, sender = "user", content = "Status check")
        )

        var screenMode by mutableStateOf("HOME")
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    when (screenMode) {
                        "HOME" -> HomeScreen(
                            chats = listOf(sampleChat),
                            isListening = false,
                            audioRmsDb = -40f,
                            statusMessage = "",
                            lastHeardText = "",
                            onToggleListening = {},
                            onSelectChat = {},
                            onCreateChat = {},
                            onEditChat = {},
                            onDeleteChat = {},
                            onSetDefaultWakeChat = {},
                            onOpenWakeSettings = {},
                            onOpenImportDialog = {}
                        )
                        "CHAT" -> ChatDetailScreen(
                            chat = sampleChat,
                            messages = sampleMessages,
                            streamingText = null,
                            isGenerating = false,
                            errorMessage = null,
                            triggerBanner = null,
                            isAutoSpeakEnabled = true,
                            isSpeaking = false,
                            bufferMetrics = BufferMetrics(),
                            hasMoreOlderMessages = false,
                            isLoadingOlder = false,
                            onBack = {},
                            onSendMessage = {},
                            onToggleAutoSpeak = {},
                            onSpeakText = {},
                            onStopSpeaking = {},
                            onClearHistory = {},
                            onEditChat = {},
                            onLoadOlderMessages = {},
                            onOpenBufferBridgeDialog = {},
                            onDismissTriggerBanner = {},
                            onOpenImportDialog = {}
                        )
                        else -> AdaptiveSyncSettingsCard()
                    }
                }
            }
            composeTestRule.waitForIdle()

            // HomeScreen top-bar restore chip shows when dismissed and re-enables pill on tap
            composeTestRule.onNodeWithTag("home_restore_sync_pill_chip").assertIsDisplayed().performClick()
            composeTestRule.waitForIdle()
            assertTrue(AppSettingsManager.isAdaptiveSyncResetPillEnabled(app))

            // Dismiss again and verify ChatDetailScreen top-bar restore chip re-enables pill on tap
            AppSettingsManager.setAdaptiveSyncResetPillEnabled(app, false)
            screenMode = "CHAT"
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("chat_restore_sync_pill_chip").assertIsDisplayed().performClick()
            composeTestRule.waitForIdle()
            assertTrue(AppSettingsManager.isAdaptiveSyncResetPillEnabled(app))

            // Switch to AdaptiveSyncSettingsCard and verify settings_adaptive_sync_pill_switch toggles state
            screenMode = "SETTINGS_CARD"
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("settings_adaptive_sync_pill_switch")
                .assertIsDisplayed()
                .assertIsOn()
                .performClick()
            composeTestRule.waitForIdle()
            assertFalse(AppSettingsManager.isAdaptiveSyncResetPillEnabled(app))
            composeTestRule.onNodeWithTag("settings_adaptive_sync_pill_switch").assertIsOff()
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
