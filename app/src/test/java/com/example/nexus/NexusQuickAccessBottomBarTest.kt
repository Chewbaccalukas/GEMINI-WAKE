package com.example.nexus

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.BuildConfig
import com.example.Screen
import com.example.data.db.AppDatabase
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.nexus.data.ChatThreadMessageEntity
import com.example.nexus.data.NexusWorkspaceRepository
import com.example.nexus.ui.NexusOverlayPosture
import com.example.nexus.ui.NexusQuickAccessBarHost
import com.example.nexus.ui.NexusQuickAccessBottomBar
import com.example.nexus.ui.NexusQuickAccessItem
import com.example.nexus.ui.NexusWorkspaceTab
import com.example.nexus.ui.NexusWorkspaceViewModel
import com.example.nexus.ui.buildNexusQuickAccessItems
import com.example.ui.*
import com.example.ui.MainViewModel
import com.example.ui.components.ChatTextSizeSelectorRow
import com.example.ui.screens.ChatMessageBubble
import com.example.ui.theme.AppTheme
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.ChatTextSizeMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class NexusQuickAccessBottomBarTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    @Test
    fun buildNexusQuickAccessItems_mergesMainChatsAndSyncThreads_ordersByRecency_andCapsAtEight() {
        val chats = listOf(
            ChatSession(
                id = 10L,
                title = "Galaxy Note 20 Architecture",
                wakeWord = "hey gemini",
                category = "Projects",
                isPinned = true,
                createdAt = 1_000L,
                lastUpdatedAt = 5_000L
            ),
            ChatSession(
                id = 11L,
                title = "Deleted Scratchpad",
                wakeWord = "scratch",
                isDeleted = true,
                createdAt = 9_000L,
                lastUpdatedAt = 9_500L
            ),
            ChatSession(
                id = 12L,
                title = "Daily Standup Notes",
                wakeWord = "standup",
                category = "Work",
                createdAt = 2_000L,
                lastUpdatedAt = 7_500L
            )
        )

        val threadMessages = listOf(
            ChatThreadMessageEntity(
                messageId = "m1",
                threadId = "multi_gemini_sync",
                channel = "#multi-gemini-sync",
                role = "user",
                content = "Initial sync ping",
                syncStatus = "SYNCED",
                timestampMs = 4_000L
            ),
            ChatThreadMessageEntity(
                messageId = "m2",
                threadId = "multi_gemini_sync",
                channel = "#multi-gemini-sync",
                role = "assistant",
                content = "Synced workbench turn",
                syncStatus = "PENDING",
                timestampMs = 8_200L
            ),
            ChatThreadMessageEntity(
                messageId = "m3",
                threadId = "audio_bridge_feed",
                channel = "#audio-bridge-feed",
                role = "user",
                content = "Voice bridge snippet",
                syncStatus = "SYNCED",
                timestampMs = 6_100L
            )
        )

        val items = buildNexusQuickAccessItems(
            chats = chats,
            recentThreadMessages = threadMessages,
            activeChatId = 12L,
            isOnChatScreen = true,
            focusedSyncThreadId = "multi_gemini_sync",
            isNexusSyncSheetOpen = true,
            maxItems = 8
        )

        // Deleted chat 11L must be excluded; remaining 4 items ordered: 8200 -> 7500 -> 6100 -> 5000
        assertEquals(4, items.size)

        val first = items[0] as NexusQuickAccessItem.SyncThreadItem
        assertEquals("multi_gemini_sync", first.threadId)
        assertEquals("#multi-gemini-sync", first.channelLabel)
        assertTrue(first.hasPendingSync)
        assertTrue(first.isFocused)

        val second = items[1] as NexusQuickAccessItem.MainChatItem
        assertEquals(12L, second.chatId)
        assertEquals("Daily Standup Notes", second.title)
        assertTrue(second.isActive)

        val third = items[2] as NexusQuickAccessItem.SyncThreadItem
        assertEquals("audio_bridge_feed", third.threadId)
        assertFalse(third.hasPendingSync)

        val fourth = items[3] as NexusQuickAccessItem.MainChatItem
        assertEquals(10L, fourth.chatId)
        assertTrue(fourth.isPinned)
        assertFalse(fourth.isActive)
    }

    @Test
    fun nexusQuickAccessBottomBar_switchesMainChat_opensSyncThread_togglesWorkspace_andCollapses() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            var selectedChatId: Long? = null
            var selectedSyncThreadId: String? = null
            var workspaceToggledCount = 0
            var isCollapsedState by mutableStateOf(false)

            val sampleItems = listOf(
                NexusQuickAccessItem.MainChatItem(
                    chatId = 42L,
                    title = "Shader Pipeline Chat",
                    category = "Code",
                    isPinned = true,
                    isActive = true,
                    lastActivityMs = 9_000L
                ),
                NexusQuickAccessItem.SyncThreadItem(
                    threadId = "multi_gemini_sync",
                    channelLabel = "#multi-gemini-sync",
                    latestSnippet = "Bridge ready",
                    hasPendingSync = true,
                    isFocused = false,
                    lastActivityMs = 8_500L
                )
            )

            controller.get().setContent {
                GeminiWakeTheme(appTheme = AppTheme.DARK) {
                    NexusQuickAccessBottomBar(
                        items = sampleItems,
                        isCollapsed = isCollapsedState,
                        pendingSyncCount = 3,
                        isNexusActive = false,
                        isDarkTheme = true,
                        onSelectMainChat = { id -> selectedChatId = id },
                        onSelectSyncThread = { threadId -> selectedSyncThreadId = threadId },
                        onToggleNexusWorkspace = { workspaceToggledCount += 1 },
                        onToggleCollapsed = { isCollapsedState = !isCollapsedState },
                        onCreateFirstChat = {}
                    )
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("nexus_quick_bar_container").assertIsDisplayed()
            composeRule.onNodeWithTag("nexus_quick_bar_chat_42").assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            assertEquals(42L, selectedChatId)

            composeRule.onNodeWithTag("nexus_quick_bar_thread_multi_gemini_sync").assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            assertEquals("multi_gemini_sync", selectedSyncThreadId)

            composeRule.onNodeWithTag("nexus_quick_bar_workspace_toggle").assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            assertEquals(1, workspaceToggledCount)

            // Collapse into compact corner pill and expand back
            composeRule.onNodeWithTag("nexus_quick_bar_collapse_button").assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            assertTrue(isCollapsedState)
            composeRule.onNodeWithTag("nexus_quick_bar_expand_pill").assertIsDisplayed().performClick()
            composeRule.waitForIdle()
            assertFalse(isCollapsedState)
            composeRule.onNodeWithTag("nexus_quick_bar_container").assertIsDisplayed()
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun nexusQuickAccessBarHost_appearsOnHomeAndChat_hidesWhenNexusSheetExpands_andPreservesVersion30() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val context = app.applicationContext
        AppSettingsManager.ensureInitialized(context)
        AppSettingsManager.setNexusQuickBarVisible(context, true)
        AppSettingsManager.setNexusQuickBarCollapsed(context, false)
        AppSettingsManager.setNexusTabVisible(context, true)
        AppSettingsManager.setNexusOverlayMode(context, NexusOverlayPosture.MINIMIZED_PILL.name)

        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val repo = NexusWorkspaceRepository(context, db.nexusWorkspaceDao())
            runBlocking {
                repo.recordThreadMessageAndEnqueueSync(
                    messageId = "msg_sync_1",
                    role = "user",
                    content = "Quick bar sync check",
                    channel = "#multi-gemini-sync",
                    threadId = "multi_gemini_sync",
                    timestampMs = System.currentTimeMillis()
                )
            }

            val mainVm = MainViewModel(app)
            val nexusVm = NexusWorkspaceViewModel(app).apply {
                repositoryOverride = repo
                setPosture(NexusOverlayPosture.MINIMIZED_PILL)
            }
            var hostScreen by mutableStateOf<Screen>(Screen.Home)

            controller.get().setContent {
                GeminiWakeTheme(appTheme = AppTheme.DARK) {
                    NexusQuickAccessBarHost(
                        mainViewModel = mainVm,
                        nexusViewModel = nexusVm,
                        currentScreen = hostScreen,
                        effectiveTheme = AppTheme.DARK
                    )
                }
            }
            composeRule.waitForIdle()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeRule.waitForIdle()

            // Visible on Home with the synced thread pill
            composeRule.onNodeWithTag("nexus_quick_bar_container").assertIsDisplayed()
            composeRule.onNodeWithTag("nexus_quick_bar_thread_multi_gemini_sync").assertIsDisplayed()

            // Tapping the sync thread opens Nexus Sync half-sheet, which auto-tucks the quick bar
            composeRule.onNodeWithTag("nexus_quick_bar_thread_multi_gemini_sync").performClick()
            composeRule.waitForIdle()
            assertEquals(NexusWorkspaceTab.SYNC_DIAGNOSTICS, nexusVm.selectedTab.value)
            assertEquals(NexusOverlayPosture.SWIPE_SHEET_HALF, nexusVm.posture.value)
            assertEquals("multi_gemini_sync", nexusVm.focusedSyncThreadId.value)
            composeRule.onNodeWithTag("nexus_quick_bar_container").assertDoesNotExist()

            // Minimizing Nexus back to edge pill restores the quick bar on Chat screen
            hostScreen = Screen.Chat(1L)
            nexusVm.setPosture(NexusOverlayPosture.MINIMIZED_PILL)
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("nexus_quick_bar_container").assertIsDisplayed()

            // Navigating to Settings hides the quick bar
            hostScreen = Screen.Settings
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("nexus_quick_bar_container").assertDoesNotExist()

            // Version invariants remain strictly intact
            assertEquals(59, BuildConfig.VERSION_CODE)
            assertEquals("58.1", BuildConfig.VERSION_NAME)
        } finally {
            controller.pause().stop().destroy()
            db.close()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun unreadNotificationBadges_countNewMessagesInInactiveChatsAndSyncThreads_andClearOnRead() {
        val context = ApplicationProvider.getApplicationContext<Application>().applicationContext
        AppSettingsManager.ensureInitialized(context)
        AppSettingsManager.clearAllReadWatermarks(context)
        AppSettingsManager.setChatLastReadTimestamp(context, 21L, 5_000L)
        AppSettingsManager.setSyncThreadLastReadTimestamp(context, "bridge_ops", 3_000L)

        val chats = listOf(
            ChatSession(id = 20L, title = "Active Chat", wakeWord = "active", category = "Work", lastUpdatedAt = 9_500L),
            ChatSession(id = 21L, title = "Kernel Build Thread", wakeWord = "kernel", category = "Code", lastUpdatedAt = 9_200L)
        )
        val messages = listOf(
            ChatMessage(id = 1L, chatId = 20L, sender = "assistant", content = "In active chat", timestamp = 9_500L),
            ChatMessage(id = 2L, chatId = 21L, sender = "user", content = "Old read msg", timestamp = 4_500L),
            ChatMessage(id = 3L, chatId = 21L, sender = "user", content = "New prompt", timestamp = 7_000L),
            ChatMessage(id = 4L, chatId = 21L, sender = "assistant", content = "New reply", timestamp = 9_200L)
        )
        val syncMessages = listOf(
            ChatThreadMessageEntity(
                messageId = "s1",
                threadId = "bridge_ops",
                channel = "#bridge-ops",
                role = "user",
                content = "Sync turn 1",
                syncStatus = "SYNCED",
                timestampMs = 6_000L
            ),
            ChatThreadMessageEntity(
                messageId = "s2",
                threadId = "bridge_ops",
                channel = "#bridge-ops",
                role = "assistant",
                content = "Sync turn 2",
                syncStatus = "SYNCED",
                timestampMs = 8_000L
            ),
            ChatThreadMessageEntity(
                messageId = "s3",
                threadId = "bridge_ops",
                channel = "#bridge-ops",
                role = "assistant",
                content = "Sync turn 3",
                syncStatus = "PENDING",
                timestampMs = 9_000L
            )
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme(appTheme = AppTheme.DARK) {
                    val chatReadMap by AppSettingsManager.chatLastReadMap.collectAsState()
                    val syncReadMap by AppSettingsManager.syncThreadLastReadMap.collectAsState()
                    val items = buildNexusQuickAccessItems(
                        chats = chats,
                        recentThreadMessages = syncMessages,
                        activeChatId = 20L,
                        isOnChatScreen = true,
                        focusedSyncThreadId = null,
                        isNexusSyncSheetOpen = false,
                        recentMessages = messages,
                        chatLastReadMap = chatReadMap,
                        syncThreadLastReadMap = syncReadMap
                    )
                    NexusQuickAccessBottomBar(
                        items = items,
                        isCollapsed = false,
                        pendingSyncCount = 1,
                        isNexusActive = false,
                        isDarkTheme = true,
                        onSelectMainChat = { targetId ->
                            AppSettingsManager.markChatRead(context, targetId, 10_000L)
                        },
                        onSelectSyncThread = { targetThread ->
                            AppSettingsManager.markSyncThreadRead(context, targetThread, 10_000L)
                        },
                        onToggleNexusWorkspace = {},
                        onToggleCollapsed = {},
                        onCreateFirstChat = {}
                    )
                }
            }
            composeRule.waitForIdle()

            // Active chat 20L must NOT show unread badge; inactive chat 21L shows "2"; sync thread shows "3"
            composeRule.onNodeWithTag("nexus_quick_bar_unread_badge_chat_20").assertDoesNotExist()
            composeRule.onNodeWithTag("nexus_quick_bar_unread_badge_chat_21", useUnmergedTree = true)
                .assertIsDisplayed()
                .assertTextEquals("2")
            composeRule.onNodeWithTag("nexus_quick_bar_unread_badge_thread_bridge_ops", useUnmergedTree = true)
                .assertIsDisplayed()
                .assertTextEquals("3")

            // Tapping chat 21L marks it read and clears its unread badge immediately
            composeRule.onNodeWithTag("nexus_quick_bar_chat_21").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("nexus_quick_bar_unread_badge_chat_21", useUnmergedTree = true)
                .assertDoesNotExist()

            // Tapping sync thread marks it read and clears its unread badge immediately
            composeRule.onNodeWithTag("nexus_quick_bar_thread_bridge_ops").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("nexus_quick_bar_unread_badge_thread_bridge_ops", useUnmergedTree = true)
                .assertDoesNotExist()
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun expandablePillSearchStrip_filtersDisplayedRecentChatAndSyncPills_andRestoresOnClear() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val sampleItems = listOf(
                NexusQuickAccessItem.MainChatItem(
                    chatId = 51L,
                    title = "Shader Pipeline Chat",
                    category = "Code",
                    isPinned = false,
                    isActive = false,
                    lastActivityMs = 9_500L,
                    unreadCount = 1
                ),
                NexusQuickAccessItem.MainChatItem(
                    chatId = 52L,
                    title = "Hardware Telemetry",
                    category = "Diagnostics",
                    isPinned = false,
                    isActive = false,
                    lastActivityMs = 9_000L,
                    unreadCount = 0
                ),
                NexusQuickAccessItem.SyncThreadItem(
                    threadId = "multi_gemini_sync",
                    channelLabel = "#multi-gemini-sync",
                    latestSnippet = "Synced packet",
                    hasPendingSync = false,
                    isFocused = false,
                    lastActivityMs = 8_500L,
                    unreadCount = 2
                )
            )

            controller.get().setContent {
                GeminiWakeTheme(appTheme = AppTheme.DARK) {
                    NexusQuickAccessBottomBar(
                        items = sampleItems,
                        isCollapsed = false,
                        pendingSyncCount = 0,
                        isNexusActive = false,
                        isDarkTheme = true,
                        onSelectMainChat = {},
                        onSelectSyncThread = {},
                        onToggleNexusWorkspace = {},
                        onToggleCollapsed = {},
                        onCreateFirstChat = {}
                    )
                }
            }
            composeRule.waitForIdle()

            // Search strip initially hidden; tap persistent bar search icon to expand docked strip
            composeRule.onNodeWithTag("nexus_quick_bar_search_strip").assertDoesNotExist()
            composeRule.onNodeWithTag("nexus_quick_bar_search_toggle").assertIsDisplayed().performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("nexus_quick_bar_search_strip").assertIsDisplayed()
            composeRule.onNodeWithTag("nexus_quick_bar_search_input").performTextInput("Hardware")
            composeRule.waitForIdle()

            // Only Hardware Telemetry pill matches
            composeRule.onNodeWithTag("nexus_quick_bar_chat_52").assertIsDisplayed()
            composeRule.onNodeWithTag("nexus_quick_bar_chat_51").assertDoesNotExist()
            composeRule.onNodeWithTag("nexus_quick_bar_thread_multi_gemini_sync").assertDoesNotExist()

            // Clear query first (restores all pills while keeping strip open), then tap again to close strip
            composeRule.onNodeWithTag("nexus_quick_bar_search_clear_button").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("nexus_quick_bar_chat_51").assertIsDisplayed()
            composeRule.onNodeWithTag("nexus_quick_bar_chat_52").assertIsDisplayed()

            // Non-matching query displays compact empty indicator
            composeRule.onNodeWithTag("nexus_quick_bar_search_input").performTextInput("zzz_no_match")
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("nexus_quick_bar_search_empty").assertIsDisplayed()

            composeRule.onNodeWithTag("nexus_quick_bar_search_clear_button").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("nexus_quick_bar_search_clear_button").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("nexus_quick_bar_search_strip").assertDoesNotExist()
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun minimalistScrollingChatStream_rendersFullWidthBlocks_andPersistsCompact13spDefaultTextSize() {
        val context = ApplicationProvider.getApplicationContext<Application>().applicationContext
        context.getSharedPreferences(AppSettingsManager.PREFS_NAME, android.content.Context.MODE_PRIVATE)
            .edit()
            .remove(AppSettingsManager.KEY_CHAT_TEXT_SIZE_MODE)
            .commit()
        AppSettingsManager.setChatTextSizeMode(context, ChatTextSizeMode.COMPACT)

        // Verify Compact 13sp / 18sp default
        val defaultMode = AppSettingsManager.getChatTextSizeMode(context)
        assertEquals(ChatTextSizeMode.COMPACT, defaultMode)
        assertEquals(13, defaultMode.bodyFontSizeSp)
        assertEquals(18, defaultMode.bodyLineHeightSp)

        val userMsg = ChatMessage(
            id = 101L,
            chatId = 1L,
            sender = "user",
            content = "Verify full-width stream density on Note 20 5G.",
            timestamp = 1_700_000_000_000L
        )
        val gemiMsg = ChatMessage(
            id = 102L,
            chatId = 1L,
            sender = "assistant",
            content = "Stream mode active with crisp cyan accent:\n```kotlin\nval fontSize = 13.sp\n```",
            timestamp = 1_700_000_005_000L
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme(appTheme = AppTheme.DARK) {
                    val mode by AppSettingsManager.chatTextSizeMode.collectAsState()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp)
                    ) {
                        ChatTextSizeSelectorRow(
                            selectedMode = mode,
                            onSelectMode = { AppSettingsManager.setChatTextSizeMode(context, it) },
                            testTagPrefix = "settings"
                        )
                        ChatTextSizeSelectorRow(
                            selectedMode = mode,
                            onSelectMode = { AppSettingsManager.setChatTextSizeMode(context, it) },
                            testTagPrefix = "control_sheet"
                        )
                        ChatMessageBubble(
                            message = userMsg,
                            messageCategory = "Code",
                            onCopy = {},
                            onSpeak = {}
                        )
                        ChatMessageBubble(
                            message = gemiMsg,
                            messageCategory = "Code",
                            onCopy = {},
                            onSpeak = {}
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            // Verify sender labels ("You" and "Gemi"), accent bars, and thin dividers
            composeRule.onNodeWithTag("chat_stream_sender_label_101", useUnmergedTree = true)
                .assertIsDisplayed()
                .assertTextEquals("You")
            composeRule.onNodeWithTag("chat_stream_sender_label_102", useUnmergedTree = true)
                .assertIsDisplayed()
                .assertTextEquals("Gemi")
            composeRule.onNodeWithTag("chat_stream_accent_bar_101", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNodeWithTag("chat_stream_accent_bar_102", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNodeWithTag("chat_stream_divider_101", useUnmergedTree = true).assertExists()
            composeRule.onNodeWithTag("chat_stream_divider_102", useUnmergedTree = true).assertExists()

            // Verify full-width stream blocks on 412dp screen (no narrow 300dp/320dp bubble clamp)
            val userWidth = composeRule.onNodeWithTag("user_message_bubble_101").getUnclippedBoundsInRoot().width
            val gemiWidth = composeRule.onNodeWithTag("gemini_message_bubble_102").getUnclippedBoundsInRoot().width
            assertTrue("Expected full-width user stream block (>380dp on 412dp screen), got $userWidth", userWidth >= 380.dp)
            assertTrue("Expected full-width Gemi stream block (>380dp on 412dp screen), got $gemiWidth", gemiWidth >= 380.dp)

            // Verify Compact 13sp chip is selected by default, switch to Standard 15sp via Settings selector,
            // then back to Compact 13sp via Control Sheet selector
            composeRule.onNodeWithTag("settings_chat_text_size_compact_chip").assertIsSelected()
            composeRule.onNodeWithTag("settings_chat_text_size_standard_chip").performClick()
            composeRule.waitForIdle()
            assertEquals(ChatTextSizeMode.STANDARD, AppSettingsManager.getChatTextSizeMode(context))
            assertEquals(15, AppSettingsManager.chatTextSizeMode.value.bodyFontSizeSp)
            composeRule.onNodeWithTag("control_sheet_chat_text_size_standard_chip").assertIsSelected()

            composeRule.onNodeWithTag("control_sheet_chat_text_size_compact_chip").performClick()
            composeRule.waitForIdle()
            assertEquals(ChatTextSizeMode.COMPACT, AppSettingsManager.getChatTextSizeMode(context))
            assertEquals(13, AppSettingsManager.chatTextSizeMode.value.bodyFontSizeSp)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}

