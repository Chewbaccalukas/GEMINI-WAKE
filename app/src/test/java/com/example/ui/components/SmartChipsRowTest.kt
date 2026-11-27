package com.example.ui.components

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.ai.SmartChipCategory
import com.example.ai.SmartReplyChip
import com.example.ai.SmartReplyEngine
import com.example.ai.SmartReplyUiState
import com.example.cache.BufferMetrics
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.ui.screens.ChatDetailScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
class SmartChipsRowTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
        SmartReplyEngine.testInferenceOverride = null
    }

    @After
    fun tearDown() {
        SmartReplyEngine.testInferenceOverride = null
    }

    @Test
    fun smartReplyEngine_extractsLastFewMessages_cachesByFingerprint_andSurfacesErrorRetry() = runBlocking {
        val conversation = (1..8).map { idx ->
            ChatMessage(
                id = idx.toLong(),
                chatId = 42L,
                sender = if (idx % 2 == 1) "user" else "gemini",
                content = "Turn $idx discussing Kotlin Coroutines and Jetpack Compose layout performance.",
                timestamp = 1_700_000_000_000L + idx * 1_000L
            )
        } + listOf(
            // Deleted & audio-placeholder messages must be excluded from context window
            ChatMessage(
                id = 9L,
                chatId = 42L,
                sender = "user",
                content = "[voice input audio turn]",
                timestamp = 1_700_000_009_000L
            ),
            ChatMessage(
                id = 10L,
                chatId = 42L,
                sender = "gemini",
                content = "Deleted turn",
                timestamp = 1_700_000_010_000L,
                isDeleted = true
            )
        )

        val window = SmartReplyEngine.extractRecentConversationWindow(
            messages = conversation,
            chatId = 42L,
            maxMessages = 4
        )
        assertEquals(4, window.size)
        assertEquals(listOf(5L, 6L, 7L, 8L), window.map { it.id })

        val jsonSample = """
            {
              "suggestions": [
                {"label": "Show Compose example", "promptText": "Can you show a Jetpack Compose code example for this?", "category": "CODE"},
                {"label": "show compose example", "promptText": "Duplicate label should be filtered", "category": "CODE"},
                {"label": "Summarize key points", "promptText": "Please summarize the key performance takeaways in bullet points.", "category": "SUMMARIZE"},
                {"label": "Benchmark on Galaxy Note 20", "promptText": "How can I benchmark recomposition counts on my Galaxy Note 20 5G?", "category": "ACTION"}
              ]
            }
        """.trimIndent()
        val parsed = SmartReplyEngine.parseStructuredSmartRepliesJson(jsonSample, "fp_42")
        assertEquals(3, parsed.size)
        assertEquals(SmartChipCategory.CODE, parsed[0].category)
        assertEquals(SmartChipCategory.SUMMARIZE, parsed[1].category)
        assertEquals(SmartChipCategory.ACTION, parsed[2].category)

        var invocationCount = 0
        var shouldFail = true
        val engine = SmartReplyEngine { recentTurns ->
            invocationCount++
            assertEquals(6, recentTurns.size)
            if (shouldFail) {
                throw IllegalStateException("Transient network timeout")
            }
            parsed
        }

        // 1. Transparent error surfacing when generation fails
        val errorState = engine.generateSmartReplies(chatId = 42L, messages = conversation)
        assertTrue(errorState is SmartReplyUiState.Error)
        assertEquals(1, invocationCount)

        // 2. Retry succeeds and populates cache
        shouldFail = false
        val successState = engine.generateSmartReplies(
            chatId = 42L,
            messages = conversation,
            forceRefresh = true
        )
        assertTrue(successState is SmartReplyUiState.Success)
        assertEquals(2, invocationCount)

        // 3. Subsequent request with identical conversation tail hits cache without extra inference call
        val cachedState = engine.generateSmartReplies(chatId = 42L, messages = conversation)
        assertTrue(cachedState is SmartReplyUiState.Success)
        assertEquals(2, invocationCount)
        assertEquals(3, (cachedState as SmartReplyUiState.Success).chips.size)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
    fun galaxyNote20_chatInputBar_rendersScrollableSmartChipsAboveSurface_with48dpTouchTargets() {
        val recentTurns = listOf(
            ChatMessage(id = 1L, chatId = 10L, sender = "user", content = "Help me plan a weekend hiking trip."),
            ChatMessage(id = 2L, chatId = 10L, sender = "gemini", content = "Sure! Tell me your preferred trail difficulty and distance.")
        )
        val generatedChips = listOf(
            SmartReplyChip("c0", "Moderate 5-mile trail", "I prefer a moderate 5-mile trail with scenic views.", SmartChipCategory.FOLLOW_UP),
            SmartReplyChip("c1", "Packing checklist", "Create a lightweight day-hike packing checklist.", SmartChipCategory.ACTION),
            SmartReplyChip("c2", "Weather precautions", "What weather precautions should I check beforehand?", SmartChipCategory.CLARIFY),
            SmartReplyChip("c3", "Early morning itinerary", "Draft an early morning trailhead itinerary.", SmartChipCategory.SUMMARIZE),
            SmartReplyChip("c4", "Offline GPS tips", "Share tips for offline GPS maps on Android.", SmartChipCategory.CODE)
        )
        val engine = SmartReplyEngine { generatedChips }

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            var composerValue by mutableStateOf(TextFieldValue(""))
            val sentPayloads = mutableListOf<String>()

            controller.get().setContent {
                GeminiWakeTheme {
                    ChatInputBar(
                        inputText = composerValue,
                        onInputChange = { composerValue = it },
                        onSend = {
                            sentPayloads.add(composerValue.text)
                            composerValue = TextFieldValue("")
                        },
                        attachedMediaUris = emptyList(),
                        onAddMedia = {},
                        onRemoveMedia = {},
                        isGenerating = false,
                        isSending = false,
                        recentMessages = recentTurns,
                        smartReplyEngine = engine
                    )
                }
            }
            composeTestRule.waitForIdle()

            val chipsRowNode = composeTestRule.onNodeWithTag("smart_chips_lazy_row")
                .assertIsDisplayed()
            val surfaceNode = composeTestRule.onNodeWithTag("chat_input_bar_surface")
                .assertIsDisplayed()

            val chipsBounds = chipsRowNode.fetchSemanticsNode().boundsInRoot
            val surfaceBounds = surfaceNode.fetchSemanticsNode().boundsInRoot
            assertTrue(
                "SmartChipsRow (${chipsBounds.bottom}) must render strictly above ChatInputBar surface (${surfaceBounds.top})",
                chipsBounds.bottom <= surfaceBounds.top + 0.5f
            )

            // Verify 48dp accessibility touch target on visible chip
            composeTestRule.onNodeWithTag("smart_chip_item_0")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .assertTextContains("Moderate 5-mile trail")

            // Scroll horizontally on 412dp Galaxy Note 20 5G to the 5th chip and tap it
            chipsRowNode.performScrollToIndex(4)
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("smart_chip_item_4")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()

            assertEquals(listOf("Share tips for offline GPS maps on Android."), sentPayloads)

            // Dismiss button hides SmartChipsRow cleanly
            chipsRowNode.performScrollToIndex(5)
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("smart_chips_dismiss_button")
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()

            assertEquals(
                0,
                composeTestRule.onAllNodesWithTag("smart_chips_lazy_row").fetchSemanticsNodes().size
            )
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w1280dp-h800dp-mdpi")
    fun lenovoIdeaTabGen2Landscape_chatDetailScreen_rendersSmartChipsAboveBottomComposer_andHidesDuringGeneration() {
        val sampleChat = ChatSession(id = 99L, title = "IdeaTab Architecture Review", wakeWord = "hey gemi")
        val sampleMessages = listOf(
            ChatMessage(id = 1L, chatId = 99L, sender = "user", content = "Review our multi-pane tablet layout."),
            ChatMessage(id = 2L, chatId = 99L, sender = "gemini", content = "The list-detail split looks clean; we can refine window insets next.")
        )
        val chips = listOf(
            SmartReplyChip("t0", "Audit WindowInsets", "Please audit our WindowInsets handling across split-screen mode.", SmartChipCategory.CODE),
            SmartReplyChip("t1", "Summarize next steps", "Give me a 3-step checklist for tablet polish.", SmartChipCategory.SUMMARIZE),
            SmartReplyChip("t2", "Test S-Pen hover", "How should we test stylus and trackpad hover states?", SmartChipCategory.FOLLOW_UP)
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            var isGeneratingState by mutableStateOf(false)
            var smartState by mutableStateOf<SmartReplyUiState>(
                SmartReplyUiState.Success(chips = chips, contextFingerprint = "fp_99")
            )
            var retryClicks = 0
            val dispatchedMessages = mutableListOf<String>()

            controller.get().setContent {
                GeminiWakeTheme {
                    ChatDetailScreen(
                        chat = sampleChat,
                        messages = sampleMessages,
                        streamingText = null,
                        isGenerating = isGeneratingState,
                        smartReplyState = smartState,
                        onRetrySmartChips = { retryClicks++ },
                        onDismissSmartChips = { smartState = SmartReplyUiState.Idle },
                        errorMessage = null,
                        triggerBanner = null,
                        isAutoSpeakEnabled = false,
                        isSpeaking = false,
                        bufferMetrics = BufferMetrics(),
                        hasMoreOlderMessages = false,
                        isLoadingOlder = false,
                        onBack = {},
                        onSendMessage = { text -> dispatchedMessages.add(text) },
                        onToggleAutoSpeak = {},
                        onSpeakText = {},
                        onStopSpeaking = {},
                        onClearHistory = {},
                        onEditChat = {},
                        onLoadOlderMessages = {},
                        onOpenBufferBridgeDialog = {},
                        onDismissTriggerBanner = {}
                    )
                }
            }
            composeTestRule.waitForIdle()

            val chipsRowBounds = composeTestRule.onNodeWithTag("smart_chips_lazy_row")
                .assertIsDisplayed()
                .fetchSemanticsNode().boundsInRoot
            val bottomComposerBounds = composeTestRule.onNodeWithTag("chat_bottom_composer_surface")
                .assertIsDisplayed()
                .fetchSemanticsNode().boundsInRoot

            assertTrue(
                "SmartChipsRow (${chipsRowBounds.bottom}) must sit strictly above ChatBottomInputBar (${bottomComposerBounds.top}) on Lenovo IdeaTab Gen 2",
                chipsRowBounds.bottom <= bottomComposerBounds.top + 0.5f
            )

            // Tapping chip sends quick reply immediately when composer is blank
            composeTestRule.onNodeWithTag("smart_chip_item_0")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()
            assertEquals(
                listOf("Please audit our WindowInsets handling across split-screen mode."),
                dispatchedMessages
            )

            // Hides while model generation is active
            isGeneratingState = true
            composeTestRule.waitForIdle()
            assertEquals(
                0,
                composeTestRule.onAllNodesWithTag("smart_chips_lazy_row").fetchSemanticsNodes().size
            )

            // Surfaces error state & 48dp retry pill when generation finishes with error
            isGeneratingState = false
            smartState = SmartReplyUiState.Error(
                message = "Smart replies timed out — tap to retry",
                contextFingerprint = "fp_99"
            )
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("smart_chips_retry_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, retryClicks)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
