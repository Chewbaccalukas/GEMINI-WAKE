package com.example.ui

import android.animation.ValueAnimator
import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.BuildConfig
import com.example.cache.BufferMetrics
import com.example.data.db.AppDatabase
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.ui.components.ChatResponseDazzlerCornerRadiusPxKey
import com.example.ui.components.ChatResponseDazzlerIntensityKey
import com.example.ui.components.ChatResponseDazzlerPhase
import com.example.ui.components.ChatResponseDazzlerPhaseKey
import com.example.ui.components.ChatResponseDazzlerReducedMotionKey
import com.example.ui.components.CyberAmoledBlack
import com.example.ui.components.CyberElectricCyan
import com.example.ui.components.CyberNeonViolet
import com.example.ui.components.CyberSpecularWhiteGold
import com.example.ui.diagnostics.UiRoutingDiagnosticScanner
import com.example.ui.screens.ChatDetailScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.DazzlerWaveIntensity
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

/**
 * Targeted v45.0 verification suite validating the Cyber-AMOLED Specular Chat Response Dazzler
 * Pulse Ring across both Samsung Galaxy Note 20 5G (`SM-N981U`, `w412dp-h915dp-xxhdpi`) and
 * Lenovo IdeaTab Gen 2 (`w1280dp-h800dp-xhdpi` landscape / split-screen):
 * 1. `versionCode = 45` / `versionName = "45.0"` and Room Schema `v29` invariants.
 * 2. Cyber-AMOLED Specular color constants (`#00E5FF`, `#B388FF`, `#FFF8E1`, `#000000`) and
 *    `IDLE -> STREAMING -> COMPLETION_WAVE -> IDLE` lifecycle with zero false triggers on chat load.
 * 3. Viewport-matched corner geometry and strict zero overlap with TopAppBar or Bottom Composer
 *    plus zero layout bounds shift on both Note 20 5G portrait and IdeaTab Gen 2 landscape.
 * 4. Android reduced-motion (`ValueAnimator.setDurationScale(0f)`) static perimeter glow support.
 * 5. Settings toggle (enabled by default), Subtle/Balanced/Vivid intensity presets, search filter,
 *    and live `Preview Wave` interaction.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class V45CyberAmoledChatResponseDazzlerTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    private val sampleChat = ChatSession(
        id = 77L,
        title = "Workbench Architecture",
        wakeWord = "hey gemini"
    )

    private val initialMessages = listOf(
        ChatMessage(
            id = 1L,
            chatId = 77L,
            sender = "user",
            content = "Check Note 20 5G and IdeaTab Gen 2 viewport alignment.",
            timestamp = 1_700_000_000_000L
        ),
        ChatMessage(
            id = 2L,
            chatId = 77L,
            sender = "assistant",
            content = "Standing by at the workbench.",
            timestamp = 1_700_000_001_000L
        )
    )

    private fun setAnimatorDurationScale(scale: Float) {
        val method = ValueAnimator::class.java.getDeclaredMethod(
            "setDurationScale",
            Float::class.javaPrimitiveType
        )
        method.isAccessible = true
        method.invoke(null, scale)
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        setAnimatorDurationScale(1f)
        AppSettingsManager.ensureInitialized(context)
        AppSettingsManager.setChatResponseDazzlerEnabled(context, true)
        AppSettingsManager.setChatResponseDazzlerIntensity(context, DazzlerWaveIntensity.SUBTLE)
    }

    @After
    fun tearDown() {
        composeTestRule.mainClock.autoAdvance = true
        setAnimatorDurationScale(1f)
        AppSettingsManager.setChatResponseDazzlerEnabled(context, true)
        AppSettingsManager.setChatResponseDazzlerIntensity(context, DazzlerWaveIntensity.SUBTLE)
    }

    @Test
    fun v45ReleaseInvariants_cyberAmoledPalette_roomSchema29_andDiagnosticScannerPass() {
        assertEquals("com.aistudio.geminiwake.vztrkq", BuildConfig.APPLICATION_ID)
        assertEquals(46, BuildConfig.VERSION_CODE)
        assertEquals("46.0", BuildConfig.VERSION_NAME)

        // Exact Cyber-AMOLED Specular color stops
        assertEquals(Color(0xFF000000), CyberAmoledBlack)
        assertEquals(Color(0xFF00E5FF), CyberElectricCyan)
        assertEquals(Color(0xFFB388FF), CyberNeonViolet)
        assertEquals(Color(0xFFFFF8E1), CyberSpecularWhiteGold)

        // Default persistence state
        assertTrue(AppSettingsManager.isChatResponseDazzlerEnabled(context))
        assertEquals(DazzlerWaveIntensity.SUBTLE, AppSettingsManager.getChatResponseDazzlerIntensity(context))

        val memDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .build()
        try {
            assertEquals("Room schema must remain strictly v29", 29, memDb.openHelper.writableDatabase.version)
        } finally {
            memDb.close()
        }

        val auditReport = UiRoutingDiagnosticScanner.runFullAudit()
        assertTrue("All UI routes and >=48dp touch targets must pass", auditReport.allPassed)
        assertTrue(auditReport.checks.any { it.checkId == "settings_chat_response_dazzler_switch" && it.passed })
        assertTrue(auditReport.checks.any { it.checkId == "settings_preview_chat_dazzler_button" && it.passed })
    }

    @Test
    fun note20Portrait412x915_streamingAndCompletionWave_matchViewportWithZeroTopOrBottomOverlap() {
        var isGeneratingState by mutableStateOf(false)
        var streamingTextState by mutableStateOf<String?>(null)
        var isLoadingOlderState by mutableStateOf(false)
        var messagesState by mutableStateOf(initialMessages)

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            composeTestRule.mainClock.autoAdvance = false
            controller.get().setContent {
                GeminiWakeTheme {
                    ChatDetailScreen(
                        chat = sampleChat,
                        messages = messagesState,
                        streamingText = streamingTextState,
                        isGenerating = isGeneratingState,
                        errorMessage = null,
                        triggerBanner = null,
                        isAutoSpeakEnabled = false,
                        isSpeaking = false,
                        bufferMetrics = BufferMetrics(),
                        hasMoreOlderMessages = false,
                        isLoadingOlder = isLoadingOlderState,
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
                }
            }
            composeTestRule.mainClock.advanceTimeBy(150L)
            composeTestRule.waitForIdle()

            // 1. IDLE on initial load with historical messages — pulse ring canvas is NOT composed
            assertEquals(
                "Pulse ring must remain IDLE on initial chat load",
                0,
                composeTestRule.onAllNodesWithTag("chat_response_dazzler_pulse_ring").fetchSemanticsNodes().size
            )

            // 1b. Older-history pagination must never falsely trigger a dazzler wave
            isLoadingOlderState = true
            messagesState = listOf(
                ChatMessage(
                    id = 0L,
                    chatId = 77L,
                    sender = "assistant",
                    content = "Older historical reply from disk cache.",
                    timestamp = 1_699_999_990_000L
                )
            ) + messagesState
            composeTestRule.mainClock.advanceTimeBy(150L)
            composeTestRule.waitForIdle()
            isLoadingOlderState = false
            composeTestRule.mainClock.advanceTimeBy(150L)
            composeTestRule.waitForIdle()
            assertEquals(
                "Pulse ring must remain IDLE across older-history pagination",
                0,
                composeTestRule.onAllNodesWithTag("chat_response_dazzler_pulse_ring").fetchSemanticsNodes().size
            )

            // 2. Compare settled streaming layout with dazzler disabled vs enabled -> 0.0px layout shift
            AppSettingsManager.setChatResponseDazzlerEnabled(context, false)
            isGeneratingState = true
            streamingTextState = "Streaming Cyber-AMOLED response tokens..."
            composeTestRule.mainClock.advanceTimeBy(400L)
            composeTestRule.waitForIdle()

            val disabledStreamingListBounds = composeTestRule.onNodeWithTag("chat_messages_lazy_column")
                .fetchSemanticsNode().boundsInRoot

            AppSettingsManager.setChatResponseDazzlerEnabled(context, true)
            composeTestRule.mainClock.advanceTimeBy(250L)
            composeTestRule.waitForIdle()

            val ringNode = composeTestRule.onNodeWithTag("chat_response_dazzler_pulse_ring")
            ringNode.assertIsDisplayed()
            ringNode.assert(
                SemanticsMatcher.expectValue(ChatResponseDazzlerPhaseKey, ChatResponseDazzlerPhase.STREAMING.name)
            )
            ringNode.assert(
                SemanticsMatcher.expectValue(ChatResponseDazzlerReducedMotionKey, false)
            )
            ringNode.assert(
                SemanticsMatcher.expectValue(ChatResponseDazzlerIntensityKey, DazzlerWaveIntensity.SUBTLE.name)
            )

            val ringSemantics = ringNode.fetchSemanticsNode()
            val ringBounds = ringSemantics.boundsInRoot
            val viewportBoxBounds = composeTestRule.onNodeWithTag("chat_message_window_dazzler_box")
                .fetchSemanticsNode().boundsInRoot
            val streamingListBounds = composeTestRule.onNodeWithTag("chat_messages_lazy_column")
                .fetchSemanticsNode().boundsInRoot
            val backButtonBounds = composeTestRule.onNodeWithTag("chat_back_button")
                .fetchSemanticsNode().boundsInRoot
            val bottomComposerBounds = composeTestRule.onNodeWithTag("chat_bottom_composer_surface")
                .fetchSemanticsNode().boundsInRoot

            // Verify zero layout shift of LazyColumn and exact 1:1 viewport alignment with zero header/composer overlap
            assertEquals(disabledStreamingListBounds.left, streamingListBounds.left, 0.5f)
            assertEquals(disabledStreamingListBounds.right, streamingListBounds.right, 0.5f)
            assertEquals(disabledStreamingListBounds.top, streamingListBounds.top, 0.5f)
            assertEquals(disabledStreamingListBounds.bottom, streamingListBounds.bottom, 0.5f)
            assertEquals(viewportBoxBounds.left, ringBounds.left, 0.5f)
            assertEquals(viewportBoxBounds.right, ringBounds.right, 0.5f)
            assertEquals(streamingListBounds.top, ringBounds.top, 0.5f)
            assertEquals(streamingListBounds.bottom, ringBounds.bottom, 0.5f)
            assertTrue(
                "Pulse ring top (${ringBounds.top}) must never overlap TopBar (${backButtonBounds.bottom})",
                ringBounds.top >= backButtonBounds.bottom
            )
            assertTrue(
                "Pulse ring bottom (${ringBounds.bottom}) must never overlap Bottom Composer (${bottomComposerBounds.top})",
                ringBounds.bottom <= bottomComposerBounds.top + 0.5f
            )
            val cornerPx = ringSemantics.config[ChatResponseDazzlerCornerRadiusPxKey]
            assertTrue("Viewport-matched corner radius must be positive ($cornerPx)", cornerPx > 0f)

            // 3. Complete model reply -> transitions smoothly into COMPLETION_WAVE phase
            messagesState = messagesState + ChatMessage(
                id = 3L,
                chatId = 77L,
                sender = "assistant",
                content = "Streaming Cyber-AMOLED response tokens complete.",
                timestamp = 1_700_000_005_000L
            )
            isGeneratingState = false
            streamingTextState = null
            composeTestRule.mainClock.advanceTimeBy(200L)
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("chat_response_dazzler_pulse_ring")
                .assertIsDisplayed()
                .assert(
                    SemanticsMatcher.expectValue(
                        ChatResponseDazzlerPhaseKey,
                        ChatResponseDazzlerPhase.COMPLETION_WAVE.name
                    )
                )

            // 4. Advance past 1,400ms completion wave -> settles cleanly back to IDLE (0 active nodes)
            composeTestRule.mainClock.advanceTimeBy(1500L)
            composeTestRule.waitForIdle()
            assertEquals(
                "Pulse ring must settle cleanly to IDLE after completion wave finishes",
                0,
                composeTestRule.onAllNodesWithTag("chat_response_dazzler_pulse_ring").fetchSemanticsNodes().size
            )
        } finally {
            composeTestRule.mainClock.autoAdvance = true
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w1280dp-h800dp-xhdpi")
    fun lenovoIdeaTabGen2Landscape_fullMotionAndSplitScreen_matchViewportGeometryWithZeroOverlap() {
        var isGeneratingState by mutableStateOf(true)
        var streamingTextState by mutableStateOf<String?>("Lenovo IdeaTab Gen 2 wide Cyber-AMOLED stream...")
        var isSplitScreenPane by mutableStateOf(false)

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            composeTestRule.mainClock.autoAdvance = false
            controller.get().setContent {
                GeminiWakeTheme {
                    androidx.compose.foundation.layout.Row {
                        if (isSplitScreenPane) {
                            androidx.compose.foundation.layout.Spacer(
                                modifier = androidx.compose.ui.Modifier.weight(1f)
                            )
                        }
                        androidx.compose.foundation.layout.Box(
                            modifier = androidx.compose.ui.Modifier.weight(1f)
                        ) {
                            ChatDetailScreen(
                                chat = sampleChat,
                                messages = initialMessages,
                                streamingText = streamingTextState,
                                isGenerating = isGeneratingState,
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
                        }
                    }
                }
            }
            composeTestRule.mainClock.advanceTimeBy(250L)
            composeTestRule.waitForIdle()

            val fullWideRing = composeTestRule.onNodeWithTag("chat_response_dazzler_pulse_ring")
            fullWideRing.assertIsDisplayed()
            fullWideRing.assert(
                SemanticsMatcher.expectValue(ChatResponseDazzlerPhaseKey, ChatResponseDazzlerPhase.STREAMING.name)
            )
            fullWideRing.assert(
                SemanticsMatcher.expectValue(ChatResponseDazzlerReducedMotionKey, false)
            )

            val wideRingSemantics = fullWideRing.fetchSemanticsNode()
            val wideRingBounds = wideRingSemantics.boundsInRoot
            val wideListBounds = composeTestRule.onNodeWithTag("chat_messages_lazy_column")
                .fetchSemanticsNode().boundsInRoot
            val wideBackBounds = composeTestRule.onNodeWithTag("chat_back_button")
                .fetchSemanticsNode().boundsInRoot
            val wideComposerBounds = composeTestRule.onNodeWithTag("chat_bottom_composer_surface")
                .fetchSemanticsNode().boundsInRoot

            assertTrue("Lenovo IdeaTab wide viewport width > 2000px @ xhdpi", wideRingBounds.width > 2000f)
            assertEquals(wideListBounds.left, wideRingBounds.left, 0.5f)
            assertEquals(wideListBounds.right, wideRingBounds.right, 0.5f)
            assertEquals(wideListBounds.top, wideRingBounds.top, 0.5f)
            assertEquals(wideListBounds.bottom, wideRingBounds.bottom, 0.5f)
            assertTrue(wideRingBounds.top >= wideBackBounds.bottom)
            assertTrue(wideRingBounds.bottom <= wideComposerBounds.top + 0.5f)
            assertTrue(wideRingSemantics.config[ChatResponseDazzlerCornerRadiusPxKey] > 0f)

            // Switch live into 50% split-screen pane on Lenovo IdeaTab Gen 2 -> ring dynamically matches split pane bounds
            isSplitScreenPane = true
            composeTestRule.mainClock.advanceTimeBy(250L)
            composeTestRule.waitForIdle()

            val splitRingBounds = composeTestRule.onNodeWithTag("chat_response_dazzler_pulse_ring")
                .fetchSemanticsNode().boundsInRoot
            val splitListBounds = composeTestRule.onNodeWithTag("chat_messages_lazy_column")
                .fetchSemanticsNode().boundsInRoot
            val splitBackBounds = composeTestRule.onNodeWithTag("chat_back_button")
                .fetchSemanticsNode().boundsInRoot
            val splitComposerBounds = composeTestRule.onNodeWithTag("chat_bottom_composer_surface")
                .fetchSemanticsNode().boundsInRoot

            assertEquals(wideRingBounds.width * 0.5f, splitRingBounds.width, 2f)
            assertEquals(splitListBounds.left, splitRingBounds.left, 0.5f)
            assertEquals(splitListBounds.right, splitRingBounds.right, 0.5f)
            assertEquals(splitListBounds.top, splitRingBounds.top, 0.5f)
            assertEquals(splitListBounds.bottom, splitRingBounds.bottom, 0.5f)
            assertTrue(splitRingBounds.top >= splitBackBounds.bottom)
            assertTrue(splitRingBounds.bottom <= splitComposerBounds.top + 0.5f)
        } finally {
            isGeneratingState = false
            streamingTextState = null
            composeTestRule.mainClock.autoAdvance = true
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w1280dp-h800dp-xhdpi")
    fun lenovoIdeaTabLandscape_andReducedMotionScaleZero_renderStaticGlowWithZeroOverlap() {
        setAnimatorDurationScale(0f)
        assertEquals(0f, ValueAnimator.getDurationScale(), 0.001f)

        var isGeneratingState by mutableStateOf(true)
        var streamingTextState by mutableStateOf<String?>("IdeaTab Gen 2 landscape reduced-motion stream...")

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            composeTestRule.mainClock.autoAdvance = false
            controller.get().setContent {
                GeminiWakeTheme {
                    ChatDetailScreen(
                        chat = sampleChat,
                        messages = initialMessages,
                        streamingText = streamingTextState,
                        isGenerating = isGeneratingState,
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
                }
            }
            composeTestRule.mainClock.advanceTimeBy(150L)
            composeTestRule.waitForIdle()

            val ringNode = composeTestRule.onNodeWithTag("chat_response_dazzler_pulse_ring")
            ringNode.assertIsDisplayed()
            ringNode.assert(
                SemanticsMatcher.expectValue(ChatResponseDazzlerPhaseKey, ChatResponseDazzlerPhase.STREAMING.name)
            )
            ringNode.assert(
                SemanticsMatcher.expectValue(ChatResponseDazzlerReducedMotionKey, true)
            )

            val ringBounds = ringNode.fetchSemanticsNode().boundsInRoot
            val backButtonBounds = composeTestRule.onNodeWithTag("chat_back_button")
                .fetchSemanticsNode().boundsInRoot
            val bottomComposerBounds = composeTestRule.onNodeWithTag("chat_bottom_composer_surface")
                .fetchSemanticsNode().boundsInRoot

            assertTrue("Lenovo IdeaTab wide viewport width > 1000px", ringBounds.width > 1000f)
            assertTrue(ringBounds.top >= backButtonBounds.bottom)
            assertTrue(ringBounds.bottom <= bottomComposerBounds.top + 0.5f)

            // Under reduced motion (scale == 0f), finishing streaming clears immediately to IDLE without completion wave
            isGeneratingState = false
            streamingTextState = null
            composeTestRule.mainClock.advanceTimeBy(100L)
            composeTestRule.waitForIdle()

            assertEquals(
                "Reduced motion must skip post-reply wave motion and clear immediately to IDLE",
                0,
                composeTestRule.onAllNodesWithTag("chat_response_dazzler_pulse_ring").fetchSemanticsNodes().size
            )
        } finally {
            setAnimatorDurationScale(1f)
            composeTestRule.mainClock.autoAdvance = true
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun settingsScreen_uiDisplaySearch_persistsDazzlerToggleIntensityAndTriggersLivePreview() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    SettingsScreen(
                        chats = listOf(sampleChat),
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

            // Filter Settings via UI & Display category chip and search query "dazzler"
            composeTestRule.onNodeWithTag("settings_category_chip_ui_display").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("settings_search_input").performTextInput("dazzler")
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_lazy_column")
                .performScrollToKey("settings_chat_response_dazzler_item")
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_chat_response_dazzler_card").assertIsDisplayed()
            val dazzlerSwitch = composeTestRule.onNodeWithTag("settings_chat_response_dazzler_switch")
            dazzlerSwitch.assertIsOn()

            // Select Vivid intensity preset and verify persistence
            composeTestRule.onNodeWithTag("settings_dazzler_intensity_vivid").performClick()
            composeTestRule.waitForIdle()
            assertEquals(DazzlerWaveIntensity.VIVID, AppSettingsManager.getChatResponseDazzlerIntensity(context))

            // Toggle off and verify persistence
            dazzlerSwitch.performClick()
            composeTestRule.waitForIdle()
            dazzlerSwitch.assertIsOff()
            assertEquals(false, AppSettingsManager.isChatResponseDazzlerEnabled(context))

            // Tapping Preview Wave re-enables and activates preview streaming ring inside the card
            composeTestRule.mainClock.autoAdvance = false
            composeTestRule.onNodeWithTag("settings_preview_chat_dazzler_button").performClick()
            composeTestRule.mainClock.advanceTimeBy(200L)
            composeTestRule.waitForIdle()

            assertTrue(AppSettingsManager.isChatResponseDazzlerEnabled(context))
            composeTestRule.onNodeWithTag("chat_response_dazzler_pulse_ring")
                .assertIsDisplayed()
                .assert(
                    SemanticsMatcher.expectValue(
                        ChatResponseDazzlerIntensityKey,
                        DazzlerWaveIntensity.VIVID.name
                    )
                )
        } finally {
            composeTestRule.mainClock.autoAdvance = true
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
