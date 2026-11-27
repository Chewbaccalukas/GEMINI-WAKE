package com.example.ai

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.Screen
import com.example.data.model.ChatMessage
import com.example.ui.components.SettingsSectionTab
import com.example.ui.diagnostics.SettingsFilterCategory
import com.example.ui.diagnostics.SettingsSearchMatcher
import com.example.ui.diagnostics.UiRoutingDiagnosticScanner
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.GeminiModelTier
import com.example.util.GeminiProcessingMode
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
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
@Config(sdk = [36])
class GeminiProcessingModeToggleTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(app)
        AppSettingsManager.setGeminiProcessingMode(app, GeminiProcessingMode.ONLINE)
        AppSettingsManager.setGeminiModelTier(app, GeminiModelTier.STANDARD)
    }

    @After
    fun tearDown() {
        AppSettingsManager.setGeminiProcessingMode(app, GeminiProcessingMode.ONLINE)
        AppSettingsManager.setGeminiModelTier(app, GeminiModelTier.STANDARD)
    }

    @Test
    fun offlineProcessingMode_persistsAndExecutesLocallyWithoutNetwork() = runBlocking {
        assertEquals(GeminiProcessingMode.ONLINE, AppSettingsManager.getGeminiProcessingMode(app))
        assertFalse(GeminiRepository.getInstance().isOfflineMode(app))

        val toggled = AppSettingsManager.toggleGeminiProcessingMode(app)
        assertEquals(GeminiProcessingMode.OFFLINE, toggled)
        assertEquals(GeminiProcessingMode.OFFLINE, GeminiRepository.activeProcessingMode.value)
        assertTrue(GeminiRepository.getInstance().isOfflineMode(app))

        val persistedRaw = app.getSharedPreferences(AppSettingsManager.PREFS_NAME, Application.MODE_PRIVATE)
            .getString(AppSettingsManager.KEY_GEMINI_PROCESSING_MODE, null)
        assertEquals(GeminiProcessingMode.OFFLINE.name, persistedRaw)

        val history = listOf(
            ChatMessage(id = 1L, chatId = 10L, sender = "user", content = "Let's finalize the Lenovo tablet release checklist", timestamp = 1000L),
            ChatMessage(id = 2L, chatId = 10L, sender = "gemini", content = "Sure! Track stylus latency and 48dp touch targets.", timestamp = 2000L)
        )

        val service = GeminiService()
        val streamedChunks = service.streamChatResponse(
            context = app,
            systemInstruction = "Workbench engineering teammate",
            history = history,
            userPrompt = "25% of 240",
            requestAudio = false
        ).toList()
        val mathReply = streamedChunks.joinToString("")
        assertTrue("Expected offline mode badge in reply: $mathReply", mathReply.contains("Offline On-Device Mode"))
        assertTrue("Expected local calculation 60 in reply: $mathReply", mathReply.contains("60"))

        val recallReply = service.streamChatResponse(
            context = app,
            systemInstruction = "Workbench engineering teammate",
            history = history,
            userPrompt = "What did we note about stylus latency on the Lenovo tablet checklist?",
            requestAudio = false
        ).toList().joinToString("")
        assertTrue("Expected history recall locally: $recallReply", recallReply.contains("stylus latency"))
        assertTrue("Expected history recall of user turn too: $recallReply", recallReply.contains("Lenovo tablet release checklist"))

        val summary = service.generateConversationSummary(history, context = app)
        assertTrue("Expected local summary in offline mode", !summary.isNullOrBlank())

        val smartReplyState = SmartReplyEngine().generateSmartReplies(chatId = 10L, messages = history)
        assertTrue("Expected local SmartReplyUiState.Success in offline mode", smartReplyState is SmartReplyUiState.Success)
        assertTrue((smartReplyState as SmartReplyUiState.Success).chips.isNotEmpty())
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun homeScreen_galaxyNote20CompactWidth_displays48dpToggleAndSwitchesMode() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                val mode by AppSettingsManager.geminiProcessingMode.collectAsState()
                val tier by AppSettingsManager.geminiModelTier.collectAsState()
                GeminiWakeTheme {
                    HomeScreen(
                        chats = emptyList(),
                        isListening = false,
                        audioRmsDb = -60f,
                        statusMessage = "Idle",
                        lastHeardText = "",
                        onToggleListening = {},
                        onSelectChat = {},
                        onCreateChat = {},
                        onEditChat = {},
                        onDeleteChat = {},
                        onSetDefaultWakeChat = {},
                        onOpenWakeSettings = {},
                        onOpenImportDialog = {},
                        geminiModelTier = tier,
                        onSetGeminiModelTier = { selected -> AppSettingsManager.setGeminiModelTier(app, selected) },
                        geminiProcessingMode = mode,
                        onSetGeminiProcessingMode = { next -> AppSettingsManager.setGeminiProcessingMode(app, next) }
                    )
                }
            }

            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("home_processing_mode_toggle").assertIsDisplayed()
            composeTestRule.onNodeWithTag("home_processing_mode_online_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("home_processing_mode_offline_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("home_model_tier_dropdown_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)

            composeTestRule.onNodeWithTag("home_processing_mode_offline_button").performClick()
            composeTestRule.waitForIdle()
            assertEquals(GeminiProcessingMode.OFFLINE, AppSettingsManager.getGeminiProcessingMode(app))

            composeTestRule.onNodeWithTag("home_processing_mode_online_button").performClick()
            composeTestRule.waitForIdle()
            assertEquals(GeminiProcessingMode.ONLINE, AppSettingsManager.getGeminiProcessingMode(app))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun settingsScreen_lenovoTabletWidth_togglesOfflineAndOnlineBidirectionally() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                val mode by AppSettingsManager.geminiProcessingMode.collectAsState()
                val tier by AppSettingsManager.geminiModelTier.collectAsState()
                GeminiWakeTheme {
                    SettingsScreen(
                        chats = emptyList(),
                        configuredWakeWords = emptyList(),
                        wakeWordSensitivity = 0.78f,
                        isListening = false,
                        isHandsFreeActive = false,
                        isSleepMode = false,
                        sleepModeReason = "",
                        audioRmsDb = 0f,
                        statusMessage = "Idle",
                        lastHeardText = "",
                        dictateTrigger = "Dictate",
                        sendTrigger = "Send",
                        heartbeatTrigger = "Heartbeat",
                        geminiModelTier = tier,
                        onSetGeminiModelTier = { selected -> AppSettingsManager.setGeminiModelTier(app, selected) },
                        geminiProcessingMode = mode,
                        onSetGeminiProcessingMode = { next -> AppSettingsManager.setGeminiProcessingMode(app, next) },
                        initialTab = SettingsSectionTab.GENERAL_SETTINGS,
                        onSetWakeWordSensitivity = {},
                        onBack = {}
                    )
                }
            }

            composeTestRule.waitForIdle()
            composeTestRule.onNode(hasScrollToNodeAction())
                .performScrollToNode(hasTestTag("settings_gemini_model_tier_card"))
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_processing_mode_toggle").assertIsDisplayed()
            composeTestRule.onNodeWithTag("settings_processing_mode_online_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("settings_processing_mode_offline_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)

            composeTestRule.onNodeWithTag("settings_processing_mode_offline_button").performClick()
            composeTestRule.waitForIdle()
            assertEquals(GeminiProcessingMode.OFFLINE, AppSettingsManager.getGeminiProcessingMode(app))
            composeTestRule.onNodeWithTag("settings_processing_mode_status_label", useUnmergedTree = true)
                .assertTextContains("Offline", substring = true)

            assertTrue(
                SettingsSearchMatcher.matchesCard(
                    cardId = "gemini_model_tier",
                    query = "offline online processing",
                    selectedCategory = SettingsFilterCategory.ALL
                )
            )

            val report = UiRoutingDiagnosticScanner.runFullAudit(
                activeScreen = Screen.Settings
            )
            assertTrue(
                "Expected all diagnostic checks including processing mode toggles to pass",
                report.allPassed
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
