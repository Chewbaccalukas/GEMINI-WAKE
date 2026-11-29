package com.example.ui

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.BuildConfig
import com.example.cache.BufferMetrics
import com.example.data.db.AppDatabase
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.ui.diagnostics.UiRoutingDiagnosticScanner
import com.example.ui.screens.ChatDetailScreen
import com.example.ui.theme.AppTheme
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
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
 * Targeted Robolectric UI, Gesture, Audio Pipeline, and Route Alignment suite for the
 * left-to-right swipeable Chat Options Drawer (`ChatOptionsDrawerOverlay` +
 * `ChatSecondaryControlsStrip`) across:
 * - Samsung Galaxy Note 20 5G (`SM-N981U`, `412x915dp`, `xxhdpi`, SDK 34)
 * - Lenovo Idea Tab Gen 2 (`800x1280dp`, `xhdpi`, SDK 34)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class ChatOptionsDrawerAndAudioRouteTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    private val sampleChat = ChatSession(
        id = 101L,
        title = "Workbench Assistant",
        wakeWord = "hey gemini",
        isDefaultWakeChat = true,
        themeMode = AppTheme.SYSTEM
    )

    private val sampleMessages = (1..12).map { index ->
        ChatMessage(
            id = index.toLong(),
            chatId = 101L,
            sender = if (index % 2 == 1) "user" else "gemini",
            content = "Turn $index message payload for scrolling and gesture verification.",
            timestamp = 1_700_000_000_000L + index * 1_000L
        )
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
    }

    @After
    fun tearDown() {
        composeTestRule.mainClock.autoAdvance = true
    }

    @Test
    fun note20Phone412x915_secondaryStripToggle_andEdgeSafeLeftToRightSwipeDrawerGestures() {
        assertEquals(68, BuildConfig.VERSION_CODE)
        assertEquals("68.0", BuildConfig.VERSION_NAME)

        var backPressedCount = 0
        var autoSpeakToggled = 0
        var powerExitTriggered = 0
        var selectedTheme: AppTheme? = null

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.setContent {
                GeminiWakeTheme {
                    ChatDetailScreen(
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
                        onBack = { backPressedCount++ },
                        onSendMessage = {},
                        onToggleAutoSpeak = { autoSpeakToggled++ },
                        onSpeakText = {},
                        onStopSpeaking = {},
                        onClearHistory = {},
                        onEditChat = {},
                        onLoadOlderMessages = {},
                        onOpenBufferBridgeDialog = {},
                        onDismissTriggerBanner = {},
                        onPowerExit = { powerExitTriggered++ },
                        onUpdateChatTheme = { selectedTheme = it }
                    )
                }
            }
            composeTestRule.waitForIdle()

            // Covered 3-dots dropdown trigger must no longer exist.
            composeTestRule.onNodeWithTag("chat_detail_menu_button").assertDoesNotExist()

            // Unobstructed toggle in secondary strip must be >= 48dp x 48dp.
            val toggleNode = composeTestRule.onNodeWithTag("chat_options_drawer_toggle_button")
            toggleNode.assertIsDisplayed()
            val toggleBounds = toggleNode.getUnclippedBoundsInRoot()
            assertTrue("Toggle button width (${toggleBounds.width}) must be >= 48.dp", toggleBounds.width.value >= 47.9f)
            assertTrue("Toggle button height (${toggleBounds.height}) must be >= 48.dp", toggleBounds.height.value >= 47.9f)

            // 1. Samsung One UI left-edge Back swipe zone (x <= 28dp -> ~5-15px) must NOT open drawer.
            composeTestRule.onRoot().performTouchInput {
                down(Offset(x = 8f, y = centerY))
                moveBy(Offset(x = 220f, y = 0f))
                up()
            }
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("chat_options_drawer_panel").assertDoesNotExist()

            // 2. Vertical drag inside message list must preserve vertical scrolling and NOT open drawer.
            composeTestRule.onRoot().performTouchInput {
                down(Offset(x = centerX, y = centerY + 120f))
                moveBy(Offset(x = 12f, y = -320f))
                up()
            }
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("chat_options_drawer_panel").assertDoesNotExist()

            // 3. Smooth left-to-right horizontal drag across the canvas (x > 28dp) opens the drawer.
            composeTestRule.onRoot().performTouchInput {
                down(Offset(x = 140f, y = centerY))
                moveBy(Offset(x = 280f, y = 4f))
                up()
            }
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("chat_options_drawer_panel").assertIsDisplayed()
            composeTestRule.onNodeWithTag("chat_options_drawer_scrim").assertIsDisplayed()

            // 4. Tapping inside the open drawer surface consumes the tap (scrim does NOT dismiss it).
            composeTestRule.onNodeWithTag("chat_options_drawer_panel").performTouchInput {
                click(Offset(x = 20f, y = 20f))
            }
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("chat_options_drawer_panel").assertIsDisplayed()

            // 5. System Back while drawer is open closes the drawer WITHOUT invoking onBack().
            activity.onBackPressedDispatcher.onBackPressed()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("chat_options_drawer_panel").assertDoesNotExist()
            assertEquals("Back press while drawer open must not leave chat", 0, backPressedCount)

            // 6. Clicking the >= 48dp toggle opens drawer; scrim tap dismisses drawer cleanly.
            toggleNode.performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("chat_options_drawer_panel").assertIsDisplayed()

            composeTestRule.onNodeWithTag("chat_options_drawer_scrim").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("chat_options_drawer_panel").assertDoesNotExist()

            // 7. Re-open drawer, execute migrated actions, verify callbacks & auto-dismiss.
            toggleNode.performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("toggle_auto_speak_button").performScrollTo().performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, autoSpeakToggled)
            composeTestRule.onNodeWithTag("chat_options_drawer_panel").assertDoesNotExist()

            toggleNode.performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("chat_drawer_theme_dark").performScrollTo().performClick()
            composeTestRule.waitForIdle()
            assertEquals(AppTheme.DARK, selectedTheme)

            toggleNode.performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("chat_power_exit_button").performScrollTo().performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, powerExitTriggered)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-xhdpi")
    fun lenovoTablet800x1280_allMigratedDrawerActions_meet48dpTouchTargetsAndRouteCorrectly() {
        var editChatCount = 0
        var clearHistoryCount = 0
        var bufferBridgeCount = 0
        var couplerCount = 0
        var importCount = 0
        var controlSheetCount = 0
        var togglePinCount = 0
        var toggleFavCount = 0
        var shareJsonCount = 0
        var shareCsvCount = 0
        var sleepEnteredCount = 0

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    ChatDetailScreen(
                        chat = sampleChat,
                        messages = sampleMessages,
                        streamingText = null,
                        isGenerating = false,
                        errorMessage = null,
                        triggerBanner = null,
                        isAutoSpeakEnabled = false,
                        isSpeaking = false,
                        bufferMetrics = BufferMetrics(),
                        hasMoreOlderMessages = false,
                        isLoadingOlder = false,
                        onBack = {},
                        onSendMessage = {},
                        onToggleAutoSpeak = {},
                        onSpeakText = {},
                        onStopSpeaking = {},
                        onClearHistory = { clearHistoryCount++ },
                        onEditChat = { editChatCount++ },
                        onLoadOlderMessages = {},
                        onOpenBufferBridgeDialog = { bufferBridgeCount++ },
                        onOpenCouplerDialog = { couplerCount++ },
                        onDismissTriggerBanner = {},
                        onOpenControlSheet = { controlSheetCount++ },
                        onOpenImportDialog = { importCount++ },
                        onEnterSleepMode = { sleepEnteredCount++ },
                        onShareLogsAsJson = { shareJsonCount++ },
                        onShareLogsAsCsv = { shareCsvCount++ },
                        onToggleFavoriteChat = { toggleFavCount++ },
                        onTogglePinChat = { togglePinCount++ }
                    )
                }
            }
            composeTestRule.waitForIdle()

            val toggleNode = composeTestRule.onNodeWithTag("chat_options_drawer_toggle_button")
            toggleNode.assertIsDisplayed()
            val toggleBounds = toggleNode.getUnclippedBoundsInRoot()
            assertTrue(toggleBounds.width.value >= 47.9f && toggleBounds.height.value >= 47.9f)

            toggleNode.performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("chat_options_drawer_panel").assertIsDisplayed()

            val migratedTags = listOf(
                "toggle_auto_speak_button",
                "chat_drawer_sleep_toggle_button",
                "chat_drawer_buffer_bridge_button",
                "chat_drawer_coupler_button",
                "chat_web_history_button",
                "chat_import_button",
                "chat_control_sheet_button",
                "chat_menu_toggle_nexus_tab",
                "chat_menu_toggle_profile_tab",
                "chat_menu_pin_profile_tab",
                "chat_drawer_edit_chat_button",
                "chat_menu_toggle_pin",
                "chat_menu_toggle_favorite",
                "chat_menu_share_json_logs",
                "chat_menu_share_csv_logs",
                "chat_menu_customize_theme",
                "chat_drawer_theme_light",
                "chat_drawer_theme_dark",
                "chat_drawer_theme_system",
                "chat_drawer_clear_history_button",
                "chat_power_exit_button"
            )

            migratedTags.forEach { tag ->
                val node = composeTestRule.onNodeWithTag(tag)
                node.performScrollTo()
                node.assertIsDisplayed()
                val bounds = node.getUnclippedBoundsInRoot()
                assertTrue("Action $tag height (${bounds.height}) must be >= 48.dp on 800x1280dp", bounds.height.value >= 47.9f)
            }

            // Exercise representative actions from every section
            composeTestRule.onNodeWithTag("chat_drawer_buffer_bridge_button").performScrollTo().performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, bufferBridgeCount)

            toggleNode.performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("chat_drawer_coupler_button").performScrollTo().performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, couplerCount)

            toggleNode.performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("chat_import_button").performScrollTo().performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, importCount)

            toggleNode.performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("chat_control_sheet_button").performScrollTo().performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, controlSheetCount)

            toggleNode.performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("chat_drawer_edit_chat_button").performScrollTo().performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, editChatCount)

            toggleNode.performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("chat_menu_toggle_pin").performScrollTo().performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, togglePinCount)

            toggleNode.performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("chat_menu_toggle_favorite").performScrollTo().performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, toggleFavCount)

            toggleNode.performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("chat_menu_share_json_logs").performScrollTo().performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, shareJsonCount)

            toggleNode.performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("chat_menu_share_csv_logs").performScrollTo().performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, shareCsvCount)

            toggleNode.performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("chat_drawer_sleep_toggle_button").performScrollTo().performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, sleepEnteredCount)

            toggleNode.performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("chat_drawer_clear_history_button").performScrollTo().performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, clearHistoryCount)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun audioPipelineAndRouteAudit_verifyDrawerIsolationAndRoomSchema29() {
        val memDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .build()
        try {
            assertEquals("Room schema must stay strictly v29", 29, memDb.openHelper.writableDatabase.version)
        } finally {
            memDb.close()
        }

        val audit = UiRoutingDiagnosticScanner.runFullAudit()
        assertTrue("UiRoutingDiagnosticScanner full audit must pass", audit.allPassed)
        assertTrue(audit.checks.any { it.checkId == "chat_options_drawer_toggle_button" })
        assertTrue(audit.checks.any { it.checkId == "chat_options_drawer_panel" })

        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = MainViewModel(app)
        assertFalse(vm.isChatOptionsDrawerOpen.value)

        vm.openChatOptionsDrawer()
        assertTrue(vm.isChatOptionsDrawerOpen.value)
        // Opening Chat Options Drawer must NOT pause passive wake-word listening for text input focus
        assertFalse(vm.speechRecognitionCoordinator.isInputFocusPaused)

        // Entering a chat session cleanly resets the Chat Options Drawer state
        vm.onEnterChatScreen(101L)
        assertFalse(vm.isChatOptionsDrawerOpen.value)

        // Incoming background wake intent auto-dismisses the Chat Options Drawer cleanly
        vm.openChatOptionsDrawer()
        assertTrue(vm.isChatOptionsDrawerOpen.value)
        vm.handleIncomingBackgroundWakeIntent(
            matchedPhrase = "Hey Gemini",
            explicitTargetChatId = null,
            initialQuery = null,
            autoStartListening = false
        )
        assertFalse(vm.isChatOptionsDrawerOpen.value)
    }
}
