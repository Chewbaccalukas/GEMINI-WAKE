package com.example.ui

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ChatSession
import com.example.ui.components.CustomWakeWordConversationCard
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.WakeWordSettingsScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.WakeWordDataStoreManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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

/**
 * Targeted Robolectric & Compose UI verification for custom wake word + conversation history
 * association settings on Samsung Galaxy Note 20 5G (`w412dp-h915dp-xxhdpi`) and
 * Lenovo IdeaTab Gen 2 (`w800dp-h1280dp-xhdpi`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class CustomWakeWordAssociationSettingsTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        runBlocking {
            WakeWordDataStoreManager.resetCustomWakeWord(context)
        }
        AppSettingsManager.resetCustomWakeWordPhrase(context)
    }

    @After
    fun tearDown() {
        runBlocking {
            WakeWordDataStoreManager.resetCustomWakeWord(context)
        }
        AppSettingsManager.resetCustomWakeWordPhrase(context)
    }

    private fun sampleChats(count: Int = 10): List<ChatSession> {
        val baseTime = 1_760_000_000_000L
        return (1..count).map { index ->
            ChatSession(
                id = index.toLong(),
                title = when (index) {
                    1 -> "Daily Briefing"
                    4 -> "Research Brief"
                    8 -> "Archive Vault"
                    9 -> "Hardware Workbench"
                    else -> "Project Thread #$index"
                },
                wakeWord = when (index) {
                    1 -> "hey gemini"
                    9 -> "hey aurora"
                    else -> ""
                },
                isDefaultWakeChat = index == 1,
                lastUpdatedAt = baseTime - (index * 60_000L),
                isDeleted = false
            )
        } + ChatSession(
            id = 999L,
            title = "Deleted Scratchpad",
            wakeWord = "hey ghost",
            isDeleted = true,
            lastUpdatedAt = baseTime
        )
    }

    @Test
    fun validation_rejectsShortPhrase_andSuggestionChipPopulatesInput() {
        val chats = sampleChats(4)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    CustomWakeWordConversationCard(chats = chats)
                }
            }
            composeTestRule.waitForIdle()

            // Clear button resets draft input, typing 1 char triggers inline validation error on Save
            composeTestRule.onNodeWithTag("wake_assoc_phrase_clear_button").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("wake_assoc_phrase_input").performTextInput("X")
            composeTestRule.onNodeWithTag("wake_assoc_save_button").performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("wake_assoc_validation_error").assertIsDisplayed()
            assertEquals("Hey Gemini", AppSettingsManager.getCustomWakeWordPhrase(context))

            // Quick suggestion chip clears error and fills phrase
            composeTestRule.onNodeWithTag("wake_assoc_suggestion_chip_hey_nova").performClick()
            composeTestRule.waitForIdle()

            assertEquals(
                0,
                composeTestRule.onAllNodesWithTag("wake_assoc_validation_error").fetchSemanticsNodes().size
            )
            composeTestRule.onNodeWithTag("wake_assoc_phrase_input")
                .assertTextContains("Hey Nova", substring = true)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun conversationHistoryPicker_filtersFullHistory_excludesDeleted_andSelectsBeyondSixChats() {
        val chats = sampleChats(10)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    CustomWakeWordConversationCard(chats = chats)
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("wake_assoc_chat_selector_button").performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("wake_assoc_chat_picker_dialog").assertIsDisplayed()
            assertEquals(
                "Deleted conversations must be hidden from wake association history picker",
                0,
                composeTestRule.onAllNodesWithTag("wake_assoc_chat_option_999").fetchSemanticsNodes().size
            )

            // Search by wake word / title for chat #9 (beyond the 6-chip limit)
            composeTestRule.onNodeWithTag("wake_assoc_chat_search_input").performTextInput("aurora")
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("wake_assoc_chat_option_9").assertIsDisplayed().performClick()
            composeTestRule.waitForIdle()

            assertEquals(
                0,
                composeTestRule.onAllNodesWithTag("wake_assoc_chat_picker_dialog").fetchSemanticsNodes().size
            )
            composeTestRule.onNodeWithTag("wake_assoc_selected_chat_title", useUnmergedTree = true)
                .assertTextContains("Hardware Workbench", substring = true)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun settingsScreen_savesCustomWakeWordAndChatAssociation_reloadsAcrossRestart_andResets() {
        val chats = sampleChats(6)
        var callbackPhrase: String? = null
        var callbackChatId: Long? = null

        val firstController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            firstController.get().setContent {
                GeminiWakeTheme {
                    SettingsScreen(
                        chats = chats,
                        configuredWakeWords = emptyList(),
                        wakeWordSensitivity = 0.78f,
                        isListening = false,
                        isHandsFreeActive = false,
                        onBack = {},
                        onSetWakeWordSensitivity = {},
                        onSaveCustomWakeWordAssociation = { phrase, chatId ->
                            callbackPhrase = phrase
                            callbackChatId = chatId
                        }
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_lazy_column")
                .performScrollToKey("settings_custom_wake_association_item")
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_wake_assoc_card").assertIsDisplayed()

            // Enter custom wake phrase
            composeTestRule.onNodeWithTag("wake_assoc_phrase_input").performTextClearance()
            composeTestRule.onNodeWithTag("wake_assoc_phrase_input").performTextInput("Hey Sentinel")
            composeTestRule.waitForIdle()

            // Select "Research Brief" (chat #4) from conversation history
            composeTestRule.onNodeWithTag("wake_assoc_chat_selector_button").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("wake_assoc_chat_picker_list").performScrollToKey(4L)
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("wake_assoc_chat_option_4").assertIsDisplayed().performClick()
            composeTestRule.waitForIdle()

            // Save association
            composeTestRule.onNodeWithTag("wake_assoc_save_button").performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("wake_assoc_saved_banner")
                .assertIsDisplayed()
                .assertTextContains("Hey Sentinel", substring = true)
                .assertTextContains("Research Brief", substring = true)

            assertEquals("Hey Sentinel", callbackPhrase)
            assertEquals(4L, callbackChatId)
            assertEquals("Hey Sentinel", AppSettingsManager.getCustomWakeWordPhrase(context))
            assertEquals(4L, AppSettingsManager.getCustomWakeWordTargetChatId(context))
            assertEquals("Research Brief", AppSettingsManager.getCustomWakeWordTargetChatTitle(context))

            val persistedConfig = runBlocking {
                WakeWordDataStoreManager.getCustomWakeWordConfig(context)
            }
            assertEquals("Hey Sentinel", persistedConfig.phrase)
            assertEquals(4L, persistedConfig.targetChatId)
            assertEquals("Research Brief", persistedConfig.targetChatTitle)
        } finally {
            firstController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        // Recreate fresh Activity + SettingsScreen without props to prove local storage reload
        val secondController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            secondController.get().setContent {
                GeminiWakeTheme {
                    SettingsScreen(
                        chats = chats,
                        configuredWakeWords = emptyList(),
                        wakeWordSensitivity = 0.78f,
                        isListening = false,
                        isHandsFreeActive = false,
                        onBack = {},
                        onSetWakeWordSensitivity = {}
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_lazy_column")
                .performScrollToKey("settings_custom_wake_association_item")
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("wake_assoc_active_summary")
                .assertTextContains("Hey Sentinel", substring = true)
                .assertTextContains("Research Brief", substring = true)
            composeTestRule.onNodeWithTag("wake_assoc_phrase_input")
                .assertTextContains("Hey Sentinel", substring = true)
            composeTestRule.onNodeWithTag("wake_assoc_selected_chat_title", useUnmergedTree = true)
                .assertTextContains("Research Brief", substring = true)

            // Reset reverts back to default phrase and clears persisted target chat
            composeTestRule.onNodeWithTag("wake_assoc_reset_button").performScrollTo().performClick()
            composeTestRule.waitForIdle()

            val resetConfig = runBlocking {
                WakeWordDataStoreManager.getCustomWakeWordConfig(context)
            }
            assertEquals("Hey Gemini", resetConfig.phrase)
            assertNull(resetConfig.targetChatId)
            assertNull(AppSettingsManager.getCustomWakeWordTargetChatId(context))
        } finally {
            secondController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun wakeWordSettingsScreen_hydratesPersistedTargetChat_andBrowseAllOpensFullHistoryDialog() {
        val chats = sampleChats(9)
        runBlocking {
            WakeWordDataStoreManager.saveCustomWakeWord(
                context = context,
                phrase = "Computer",
                chatId = 8L,
                sensitivity = 0.80f,
                chatTitle = "Archive Vault"
            )
        }

        var savedPhrase: String? = null
        var savedChatId: Long? = null
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    WakeWordSettingsScreen(
                        chats = chats,
                        configuredWakeWords = emptyList(),
                        wakeWordSensitivity = 0.80f,
                        isListening = false,
                        isHandsFreeActive = false,
                        onBack = {},
                        onSetWakeWordSensitivity = {},
                        onSaveCustomWakeWordAssociation = { phrase, chatId ->
                            savedPhrase = phrase
                            savedChatId = chatId
                        }
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("wake_word_settings_lazy_column")
                .performScrollToKey("wake_settings_custom_wake_prefs_card")
            composeTestRule.waitForIdle()

            // Persisted target chat #8 ("Archive Vault") is hydrated instead of falling back to chat #1
            composeTestRule.onNode(
                hasAnyAncestor(hasTestTag("settings_custom_wake_preselected_chat_selector")) and
                    hasText("Pre-Selected Chat on Wake-Word Detection: Archive Vault", substring = true)
            ).assertIsDisplayed()

            // Browse All opens ConversationHistoryPickerDialog so chat #9 is selectable even though > 6 chips
            composeTestRule.onNodeWithTag("settings_browse_all_wake_chats_button")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("wake_assoc_chat_picker_dialog").assertIsDisplayed()
            composeTestRule.onNodeWithTag("wake_assoc_chat_picker_list").performScrollToKey(9L)
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("wake_assoc_chat_option_9").assertIsDisplayed().performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNode(
                hasAnyAncestor(hasTestTag("settings_custom_wake_preselected_chat_selector")) and
                    hasText("Pre-Selected Chat on Wake-Word Detection: Hardware Workbench", substring = true)
            ).assertIsDisplayed()

            composeTestRule.onNodeWithTag("settings_save_custom_wake_word_prefs_button")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()

            assertEquals("Computer", savedPhrase)
            assertEquals(9L, savedChatId)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h1280dp-xhdpi")
    fun tabletLayout_lenovoIdeaTabGen2_maintainsMinimum48dpInteractiveTargets() {
        val chats = sampleChats(5)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    SettingsScreen(
                        chats = chats,
                        configuredWakeWords = emptyList(),
                        wakeWordSensitivity = 0.78f,
                        isListening = false,
                        isHandsFreeActive = false,
                        onBack = {},
                        onSetWakeWordSensitivity = {}
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_lazy_column")
                .performScrollToKey("settings_custom_wake_association_item")
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("wake_assoc_phrase_clear_button")
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("wake_assoc_chat_selector_button")
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("wake_assoc_save_button")
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("wake_assoc_reset_button")
                .assertHeightIsAtLeast(48.dp)

            assertTrue(chats.isNotEmpty())
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
