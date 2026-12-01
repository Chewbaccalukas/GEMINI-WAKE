package com.example

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cache.BufferMetrics
import com.example.data.db.AppDatabase
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.haptics.HapticFeedbackManager
import com.example.haptics.LightColorChoice
import com.example.importer.ImportProgressState
import com.example.importer.ZipChatImportPipeline
import com.example.Screen
import com.example.ui.components.ChatImportProgressBanner
import com.example.ui.components.CollapsibleSideCategoryFilterBar
import com.example.ui.components.CompactBottomStatusDock
import com.example.ui.components.GlobalDrawerController
import com.example.ui.components.MainLeftNavigationSidePanel
import com.example.ui.components.RightEdgeDraggableTabsResolver
import com.example.ui.components.RightEdgeTabId
import com.example.ui.components.isCompactPhoneLandscape
import com.example.ui.components.isTrueTabletViewport
import com.example.ui.screens.AnalyticsDashboardScreen
import com.example.ui.screens.ChatDetailScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.AppTheme
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.NetworkConnectionState
import com.example.voice.AudioStateMediator
import com.example.voice.VoiceSessionState
import kotlinx.coroutines.flow.first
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Targeted Robolectric & Compose UI verification suite for the 5-part UI, Navigation,
 * Compact Phone Landscape, Archive Importer, Draggable Edge Tabs, and Voice-Gesture/Haptic pass
 * calibrated for Samsung Galaxy Note 20 5G (`SM-N981U`, `412x915dp` & `915x412dp`) and
 * Lenovo IdeaTab Gen 2 (`TB336FU`, `800x1280dp`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class UiNavigationLandscapeAndGestureWiringTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
        AppSettingsManager.resetNexusEdgeTabNormY(context)
        AppSettingsManager.resetCategoriesEdgeTabNormY(context)
        ZipChatImportPipeline.resetForTest()
        HapticFeedbackManager.initContext(context)
        HapticFeedbackManager.resetForTest()
        GlobalDrawerController.resetForTesting()
        AudioStateMediator.resetForTest()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        ZipChatImportPipeline.resetForTest()
        HapticFeedbackManager.resetForTest()
        GlobalDrawerController.resetForTesting()
        AudioStateMediator.resetForTest()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    // =========================================================================
    // Part 1: Top App Bar Unblocking, Settings Back Button & Bottom Status Dock
    // =========================================================================

    @Test
    @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun part1_settingsScreen_hasUnobstructed48dpBackButton_noTopOverlays_andCleanNoBottomDock() {
        var backClicked = false
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme(appTheme = AppTheme.DARK) {
                SettingsScreen(
                    chats = listOf(ChatSession(id = 1L, title = "General", wakeWord = "Hey Gemi")),
                    configuredWakeWords = emptyList(),
                    wakeWordSensitivity = 0.55f,
                    isListening = true,
                    isHandsFreeActive = true,
                    onBack = { backClicked = true },
                    onSetWakeWordSensitivity = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        // Top-left back arrow must be visible, >= 48.dp, unobstructed, and trigger onBack + haptic tick
        composeTestRule.onNodeWithTag("settings_back_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()
        assertTrue("Settings back button must invoke onBack", backClicked)
        assertTrue(
            "Settings back button should emit crisp UI haptic tick",
            HapticFeedbackManager.recentDispatchEvents.value.isNotEmpty()
        )

        // Obstructing top-bar floating pills and bottom status dock must be absent on Settings
        assertEquals(0, composeTestRule.onAllNodesWithTag("settings_top_bar_voice_activity_badge").fetchSemanticsNodes().size)
        assertEquals(0, composeTestRule.onAllNodesWithTag("global_top_bar_sync_status_indicator").fetchSemanticsNodes().size)
        assertEquals(0, composeTestRule.onAllNodesWithTag("settings_compact_bottom_status_dock").fetchSemanticsNodes().size)
        assertEquals(0, composeTestRule.onAllNodesWithTag("home_compact_bottom_status_dock").fetchSemanticsNodes().size)

        // Settings cards beneath TopAppBar must scroll freely
        composeTestRule.onNodeWithTag("settings_lazy_column")
            .assertIsDisplayed()
            .performTouchInput { swipeUp() }
        composeTestRule.waitForIdle()
    }

    // =========================================================================
    // Part 2: Primary `+` FAB Two-Option Menu & Immediate Imported `.zip` Chat Surfacing
    // =========================================================================

    @Test
    @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun part2_homeFabOpensImportFirstMenu_andZipImportSurfacesImmediatelyAtTopWithOpenAction() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context as Application, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val chatDao = db.chatDao()
            val olderChatId = chatDao.insertChat(
                ChatSession(
                    title = "Older Existing Session",
                    wakeWord = "Hey Gemi",
                    category = "Work",
                    createdAt = 1_000L,
                    lastUpdatedAt = 1_000L
                )
            )
            assertTrue(olderChatId > 0L)

            // Build a valid in-memory .zip archive containing a JSON chat export
            val zipBytes = ByteArrayOutputStream().use { baos ->
                ZipOutputStream(baos).use { zos ->
                    zos.putNextEntry(ZipEntry("workbench_notes.json"))
                    val jsonPayload = """
                        {
                          "title": "Imported Note20 Zip Thread",
                          "messages": [
                            {"role": "user", "content": "Check Note 20 landscape calibration"},
                            {"role": "model", "content": "Viewport >= 60% verified cleanly."}
                          ]
                        }
                    """.trimIndent()
                    zos.write(jsonPayload.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
                baos.toByteArray()
            }

            val importedChatId = ZipChatImportPipeline.importZipInputStreamOfflineFirst(
                context = context,
                inputStream = ByteArrayInputStream(zipBytes),
                archiveFileName = "workbench_notes.zip",
                chatDao = chatDao,
                targetChatId = null,
                enableBackgroundFirestoreUpload = false,
                launchCloudAsync = false
            )
            assertNotNull("Expected non-null importedChatId from .zip archive", importedChatId)

            val allChatsInRoom = chatDao.getAllChats().first()
            assertEquals(
                "Newly imported .zip chat must sort at index 0 via updated lastUpdatedAt",
                importedChatId,
                allChatsInRoom.first().id
            )
            assertEquals("Imported Note20 Zip Thread", allChatsInRoom.first().title)

            val notice = ZipChatImportPipeline.lastCompletedImportNotice.value
            assertNotNull("CompletedArchiveImportNotice must be published", notice)
            assertEquals(importedChatId, notice!!.chatId)

            var archivePickerLaunched = false
            var blankChatCreated = false
            var openedChatId: Long? = null

            val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
            activity.setContent {
                GeminiWakeTheme(appTheme = AppTheme.DARK) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        HomeScreen(
                            chats = allChatsInRoom,
                            isListening = false,
                            audioRmsDb = 0f,
                            statusMessage = "Idle",
                            lastHeardText = "",
                            externalSelectedCategoryFilter = "Work", // Active filter that should reset to "All" on import notice
                            importProgressState = ImportProgressState(
                                isImporting = false,
                                fileName = "workbench_notes.zip",
                                importedCount = 2,
                                completedChatId = importedChatId
                            ),
                            onToggleListening = {},
                            onSelectChat = { openedChatId = it },
                            onCreateChat = { blankChatCreated = true },
                            onEditChat = {},
                            onDeleteChat = {},
                            onSetDefaultWakeChat = {},
                            onOpenWakeSettings = {},
                            onOpenImportDialog = {},
                            onLaunchArchiveImportPicker = { archivePickerLaunched = true }
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            // Verify Home top bar has no obstructing voice badge and bottom dock IS present on Home
            assertEquals(0, composeTestRule.onAllNodesWithTag("home_top_bar_voice_activity_badge").fetchSemanticsNodes().size)
            composeTestRule.onNodeWithTag("home_compact_bottom_status_dock").assertIsDisplayed()

            // Verify imported chat card is immediately visible in HomeScreen list (filter auto-reset to All)
            composeTestRule.onNodeWithTag("chat_card_$importedChatId").assertIsDisplayed()

            // Verify one-tap "Open Imported Chat" button on confirmation banner (>= 48.dp)
            composeTestRule.onNodeWithTag("open_imported_chat_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()
            assertEquals(importedChatId, openedChatId)

            // Verify tapping primary `+` FAB opens two-option menu with Import first and Blank Chat second
            composeTestRule.onNodeWithTag("create_chat_fab")
                .assertIsDisplayed()
                .performClick()
            composeTestRule.waitForIdle()

            val importNode = composeTestRule.onNodeWithTag("fab_menu_import_chat_zip")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            val blankNode = composeTestRule.onNodeWithTag("fab_menu_blank_new_chat")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)

            val importTopY = importNode.fetchSemanticsNode().boundsInRoot.top
            val blankTopY = blankNode.fetchSemanticsNode().boundsInRoot.top
            assertTrue(
                "Import Chat (.zip / JSON) must be positioned above Blank New Chat (got $importTopY vs $blankTopY)",
                importTopY < blankTopY
            )

            importNode.performClick()
            composeTestRule.waitForIdle()
            assertTrue("Tapping Import Chat (.zip / JSON) must launch archive picker", archivePickerLaunched)
            assertFalse("Blank chat should not have been created when tapping Import", blankChatCreated)
        } finally {
            db.close()
        }
    }

    // =========================================================================
    // Part 3: Vertically Draggable, Non-Overlapping Right-Edge Tabs & Double-Tap Reset
    // =========================================================================

    @Test
    fun part3_rightEdgeTabsResolver_clampsSafeBounds_preventsOverlap_persistsAndDoubleTapResets() {
        // 1. Safe clamping + collision avoidance when both tabs request identical Y (0.50f)
        val layoutCollision = RightEdgeDraggableTabsResolver.resolveVerticalOffsetsPx(
            containerHeightPx = 915,
            nexusTabHeightPx = 50,
            categoriesTabHeightPx = 50,
            nexusNormY = 0.50f,
            categoriesNormY = 0.50f,
            topSafeMarginPx = 64,
            bottomSafeMarginPx = 64,
            minSeparationGapPx = 12,
            isNexusVisible = true,
            isCategoriesVisible = true,
            activeDraggedTab = RightEdgeTabId.CATEGORIES
        )
        assertTrue("Nexus tab must stay below top bar margin", layoutCollision.nexusOffsetYPx >= 64)
        assertTrue("Categories tab must stay above bottom dock margin", layoutCollision.categoriesOffsetYPx <= 915 - 64 - 50)
        val verticalSeparation = kotlin.math.abs(layoutCollision.categoriesOffsetYPx - layoutCollision.nexusOffsetYPx)
        assertTrue(
            "Nexus and Categories right-edge tabs must maintain >= 62px center-to-top separation (50px height + 12px gap), got $verticalSeparation",
            verticalSeparation >= 62
        )

        // 2. Compact landscape (412px height) still keeps both tabs non-overlapping within safe margins
        val landscapeLayout = RightEdgeDraggableTabsResolver.resolveVerticalOffsetsPx(
            containerHeightPx = 412,
            nexusTabHeightPx = 50,
            categoriesTabHeightPx = 50,
            nexusNormY = 0.98f,
            categoriesNormY = 0.99f,
            topSafeMarginPx = 64,
            bottomSafeMarginPx = 64,
            minSeparationGapPx = 12,
            isNexusVisible = true,
            isCategoriesVisible = true,
            activeDraggedTab = RightEdgeTabId.NEXUS
        )
        assertTrue(landscapeLayout.nexusOffsetYPx >= 64)
        assertTrue(landscapeLayout.categoriesOffsetYPx >= 64)
        assertTrue(landscapeLayout.nexusOffsetYPx <= 412 - 64 - 50)
        assertTrue(landscapeLayout.categoriesOffsetYPx <= 412 - 64 - 50)
        assertTrue(kotlin.math.abs(landscapeLayout.nexusOffsetYPx - landscapeLayout.categoriesOffsetYPx) >= 62)

        // 3. Persistence & double-tap reset on CollapsibleSideCategoryFilterBar
        AppSettingsManager.setCategoriesEdgeTabNormY(context, 0.78f)
        assertEquals(0.78f, AppSettingsManager.getCategoriesEdgeTabNormY(context), 0.01f)

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme(appTheme = AppTheme.DARK) {
                Box(modifier = Modifier.fillMaxSize()) {
                    CollapsibleSideCategoryFilterBar(
                        selectedCategory = null,
                        isCollapsed = true,
                        onToggleCollapsed = {},
                        onSelectCategory = {},
                        chats = listOf(ChatSession(id = 1L, title = "General", wakeWord = "Hey Gemi")),
                        chatCategoryMap = mapOf(1L to "Work"),
                        testTagPrefix = "home"
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("home_side_category_filter_pill")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performTouchInput { doubleClick() }
        composeTestRule.waitForIdle()

        assertEquals(
            RightEdgeDraggableTabsResolver.DEFAULT_CATEGORIES_NORM_Y,
            AppSettingsManager.getCategoriesEdgeTabNormY(context),
            0.01f
        )
    }

    // =========================================================================
    // Part 4: Analytics Drawer Navigation & Compact Phone Landscape Calibration
    // =========================================================================

    @Test
    @Config(sdk = [34], qualifiers = "w915dp-h412dp-xxhdpi")
    fun part4_analyticsDrawerNavigatesCleanly_andNote20CompactLandscapePreservesViewport() {
        // Explicit viewport predicates: Note 20 landscape (915x412dp) vs Lenovo IdeaTab Gen 2 (800x1280dp)
        assertTrue(isCompactPhoneLandscape(915.dp, 412.dp))
        assertFalse(isTrueTabletViewport(915.dp, 412.dp))
        assertFalse(isCompactPhoneLandscape(800.dp, 1280.dp))
        assertTrue(isTrueTabletViewport(800.dp, 1280.dp))

        var navigatedScreen: Screen? = null
        var drawerDismissed = false
        var analyticsBackTapped = false
        val sampleChat = ChatSession(id = 7L, title = "Note 20 Landscape Chat", wakeWord = "Hey Gemi")
        val sampleMessages = (1..8).map { idx ->
            ChatMessage(
                id = idx.toLong(),
                chatId = 7L,
                sender = if (idx % 2 == 1) "user" else "gemini",
                content = "Landscape turn #$idx verifying unobstructed message list height.",
                timestamp = idx * 1_000L
            )
        }

        GlobalDrawerController.openLeftNavDrawer()
        assertTrue(GlobalDrawerController.isLeftNavDrawerOpen.value)

        val hostStage = androidx.compose.runtime.mutableIntStateOf(0)
        val navActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        navActivity.setContent {
            GeminiWakeTheme(appTheme = AppTheme.DARK) {
                when (hostStage.intValue) {
                    0 -> MainLeftNavigationSidePanel(
                        isOpen = true,
                        currentScreen = Screen.Home,
                        activeChatId = null,
                        onNavigate = { navigatedScreen = it },
                        onQuitExit = {},
                        onDismiss = {
                            drawerDismissed = true
                            GlobalDrawerController.closeLeftNavDrawer()
                        },
                        signedInEmailOverride = "workbench@example.com"
                    )
                    1 -> AnalyticsDashboardScreen(
                        onBack = { analyticsBackTapped = true }
                    )
                    2 -> ChatDetailScreen(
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
                        onClearHistory = {},
                        onEditChat = {},
                        onLoadOlderMessages = {},
                        onOpenBufferBridgeDialog = {},
                        onDismissTriggerBanner = {}
                    )
                    else -> HomeScreen(
                        chats = listOf(sampleChat),
                        isListening = false,
                        audioRmsDb = 0f,
                        statusMessage = "Idle",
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
                }
            }
        }
        composeTestRule.waitForIdle()

        // 1. Verify Analytics destination in left navigation drawer closes drawer and routes to Screen.AnalyticsDashboard
        composeTestRule.onNodeWithTag("side_nav_analytics")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()

        assertTrue("Tapping Analytics in drawer must close drawer", drawerDismissed)
        assertFalse(GlobalDrawerController.isLeftNavDrawerOpen.value)
        assertEquals(Screen.AnalyticsDashboard, navigatedScreen)

        // 2. Verify AnalyticsDashboardScreen scrolls cleanly in Note 20 compact landscape (915x412dp)
        navActivity.runOnUiThread { hostStage.intValue = 1 }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("analytics_dashboard_back_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("analytics_dashboard_list")
            .assertIsDisplayed()
            .performTouchInput { swipeUp() }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("analytics_dashboard_back_button").performClick()
        composeTestRule.waitForIdle()
        assertTrue(analyticsBackTapped)

        // 3. Verify ChatDetailScreen in Note 20 compact landscape (915x412dp) keeps >= 60% vertical message viewport unobstructed
        navActivity.runOnUiThread { hostStage.intValue = 2 }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("chat_back_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("chat_compact_bottom_status_dock").assertIsDisplayed()

        val messageListBounds = composeTestRule.onNodeWithTag("chat_messages_lazy_column")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        val screenHeightPx = navActivity.resources.displayMetrics.heightPixels.toFloat().coerceAtLeast(1f)
        val viewportRatio = messageListBounds.height / screenHeightPx
        assertTrue(
            "Expected ChatDetailScreen message list in Note 20 915x412dp landscape to occupy >= 60% of viewport, got ${(viewportRatio * 100).toInt()}% (${messageListBounds.height}px / ${screenHeightPx}px)",
            viewportRatio >= 0.60f
        )

        // 4. Verify HomeScreen in Note 20 compact landscape (915x412dp) also keeps >= 60% vertical chat list viewport unobstructed
        navActivity.runOnUiThread { hostStage.intValue = 3 }
        composeTestRule.waitForIdle()
        val homeListBounds = composeTestRule.onNodeWithTag("home_chats_lazy_column")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        val homeViewportRatio = homeListBounds.height / screenHeightPx
        assertTrue(
            "Expected HomeScreen chat list in Note 20 915x412dp landscape to occupy >= 60% of viewport, got ${(homeViewportRatio * 100).toInt()}% (${homeListBounds.height}px / ${screenHeightPx}px)",
            homeViewportRatio >= 0.60f
        )
    }

    // =========================================================================
    // Part 5: Voice Gestures & Dual-Layer Haptic / Electric Cyan Halo Feedback
    // =========================================================================

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-xhdpi")
    fun part5_bottomDockVoiceGesturesAndHaptics_dispatchCleanlyOnIdeaTabWithoutCancelingActiveListening() {
        var startOrToggleCount = 0
        var explicitStopCount = 0
        var diagnosticsOpenedCount = 0

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme(appTheme = AppTheme.DARK) {
                CompactBottomStatusDock(
                    networkState = NetworkConnectionState.ONLINE_WIFI,
                    onRefreshNetwork = {},
                    isListening = false,
                    isHandsFreeActive = false,
                    isSleepMode = false,
                    onStartOrToggleVoice = { startOrToggleCount++ },
                    onExplicitStopVoice = { explicitStopCount++ },
                    onOpenVoiceDiagnostics = { diagnosticsOpenedCount++ },
                    testTagPrefix = "home"
                )
            }
        }
        composeTestRule.waitForIdle()

        val voiceBtn = composeTestRule.onNodeWithTag("home_bottom_dock_voice_fsm_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        // 1. Tap -> starts listening + emits synchronized Electric Cyan halo + haptic record
        voiceBtn.performTouchInput { click() }
        composeTestRule.waitForIdle()
        assertEquals(1, startOrToggleCount)
        assertEquals(LightColorChoice.ELECTRIC_CYAN, HapticFeedbackManager.activeLightPulse.value.colorChoice)
        assertTrue(HapticFeedbackManager.recentDispatchEvents.value.isNotEmpty())

        // 2. Long-press -> opens voice diagnostics without spurious stop
        voiceBtn.performTouchInput { longClick() }
        composeTestRule.waitForIdle()
        assertEquals(1, diagnosticsOpenedCount)
        assertEquals(0, explicitStopCount)

        // 3. Horizontal swipe (>= 36px) -> dispatches explicit stop to IDLE
        voiceBtn.performTouchInput {
            swipeLeft(startX = right - 2f, endX = left - 60f, durationMillis = 120L)
        }
        composeTestRule.waitForIdle()
        assertEquals(1, explicitStopCount)

        // 4. Active LISTENING session in AudioStateMediator is NEVER canceled by unrelated UI haptic ticks
        AudioStateMediator.updateVoiceSessionState(VoiceSessionState.LISTENING, source = "test_active_listening")
        assertEquals(VoiceSessionState.LISTENING, AudioStateMediator.voiceSessionState.value)
        HapticFeedbackManager.triggerUiGestureTick(
            context = context,
            triggerLabel = "Unrelated Navigation Tick"
        )
        assertEquals(
            "UI haptic tick must never cancel an active SpeechRecognitionCoordinator / AudioStateMediator LISTENING state",
            VoiceSessionState.LISTENING,
            AudioStateMediator.voiceSessionState.value
        )
    }
}
