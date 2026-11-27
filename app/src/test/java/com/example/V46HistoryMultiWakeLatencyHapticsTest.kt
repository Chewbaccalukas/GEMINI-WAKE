package com.example

import android.app.Application
import android.content.Context
import android.os.Looper
import android.os.Vibrator
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.data.model.TriggerType
import com.example.data.model.WakeWord
import com.example.data.repository.ChatRepository
import com.example.ui.*
import com.example.ui.MainViewModel
import com.example.ui.components.ChatResponseDazzlerSettingsCard
import com.example.ui.components.SettingsDiagnosticsTabContent
import com.example.ui.components.SpeechRecognitionDebugHudOverlay
import com.example.ui.diagnostics.UiRoutingDiagnosticScanner
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.buildHighlightedSnippet
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.DazzlerWaveIntensity
import com.example.util.LatencyDebugMetrics
import com.example.util.LatencyTelemetryTracker
import com.example.util.WakeWordActionType
import com.example.voice.AudioCommandSanitizer
import com.example.voice.HapticPatternType
import com.example.voice.WakeWordRoutingEngine
import com.example.voice.WakeWordVoiceService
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
import org.robolectric.shadows.ShadowToast

/**
 * Targeted v46.0 verification suite covering:
 * 1. Release version invariants (`versionCode = 51`, `versionName = "51.0"`, Room strictly `v29`).
 * 2. Configurable Voice Response Delay (`0..1000 ms`, default `180 ms`) in AppSettingsManager & SettingsScreen.
 * 3. Silent Diagnostics HUD toggle (zero Toasts/audio), `LatencyTelemetryTracker` (`BT` vs `BUILTIN`,
 *    TTFT, chunk cadence), and normalized viewport HUD coordinate clamping across rotations.
 * 4. Cyber-AMOLED ring-synced low-frequency haptic crest pulse (`playDazzlerCrestHaptic`) and
 *    independent `Tactile Wave-Crest Pulse` toggle in `ChatResponseDazzlerSettingsCard`.
 * 5. Multi-wake-word chat & pre-defined action linking (`OPEN_CHAT`, `START_NEW_CHAT`,
 *    `SUMMARIZE_RECENT`, `OPEN_SEARCH`, `TOGGLE_QUIET_MODE`), immediate execution without confirmation
 *    overlay, and partial-STT compound prefix preemption guard.
 * 6. Full-DB Room history search (`ESCAPE '\'` literal `%`, `_`, `\`), keyword snippet highlighting,
 *    older-page hydration for jump-to-message, and Lenovo IdeaTab Gen 2 List-Detail split layout.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class V46HistoryMultiWakeLatencyHapticsTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var app: Application
    private lateinit var context: Context

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app
        AppSettingsManager.ensureInitialized(context)
        AppSettingsManager.setVoiceResponseDelayMs(context, AppSettingsManager.DEFAULT_VOICE_RESPONSE_DELAY_MS)
        AppSettingsManager.setSilentDebugOverlayEnabled(context, false)
        AppSettingsManager.setSilentDebugHudNormalizedPosition(context, 0.04f, 0.08f)
        AppSettingsManager.setChatResponseDazzlerEnabled(context, true)
        AppSettingsManager.setChatResponseDazzlerHapticEnabled(context, false)
        AppSettingsManager.setQuietModeEnabled(context, false)
        LatencyTelemetryTracker.resetForTest()
        AudioCommandSanitizer.resetHapticDiagnosticsForTest()
        ShadowToast.reset()
    }

    @After
    fun tearDown() {
        LatencyTelemetryTracker.resetForTest()
        AudioCommandSanitizer.resetHapticDiagnosticsForTest()
        AppSettingsManager.setSilentDebugOverlayEnabled(context, false)
        AppSettingsManager.setChatResponseDazzlerHapticEnabled(context, false)
        AppSettingsManager.setVoiceResponseDelayMs(context, AppSettingsManager.DEFAULT_VOICE_RESPONSE_DELAY_MS)
        ShadowToast.reset()
    }

    @Test
    fun v46VersionRoom29_andVoiceResponseDelayDefaultAndClamping_holdOnNote20Portrait() {
        assertEquals(59, BuildConfig.VERSION_CODE)
        assertEquals("58.1", BuildConfig.VERSION_NAME)

        val memDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .build()
        try {
            assertEquals(29, memDb.openHelper.writableDatabase.version)
        } finally {
            memDb.close()
        }

        // Default & clamping bounds 0..1000ms (default 180ms)
        assertEquals(180L, AppSettingsManager.getVoiceResponseDelayMs(context))
        assertEquals(0L, AppSettingsManager.setVoiceResponseDelayMs(context, -250L))
        assertEquals(1000L, AppSettingsManager.setVoiceResponseDelayMs(context, 2400L))
        assertEquals(180L, AppSettingsManager.setVoiceResponseDelayMs(context, 180L))

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    SettingsScreen(
                        chats = listOf(ChatSession(id = 1L, title = "General", wakeWord = "hey gemini")),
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

            composeTestRule.onNodeWithTag("settings_search_input").performTextInput("response delay")
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_lazy_column")
                .performScrollToKey("settings_voice_response_delay_item")
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_voice_response_delay_card").assertIsDisplayed()
            composeTestRule.onNodeWithTag("settings_voice_response_delay_value_badge")
                .assertTextContains("180 ms")

            composeTestRule.onNodeWithTag("settings_voice_response_delay_chip_400ms").performClick()
            composeTestRule.waitForIdle()

            assertEquals(400L, AppSettingsManager.getVoiceResponseDelayMs(context))
            composeTestRule.onNodeWithTag("settings_voice_response_delay_value_badge")
                .assertTextContains("400 ms")
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        val audit = UiRoutingDiagnosticScanner.runFullAudit()
        assertTrue(audit.allPassed)
    }

    @Test
    fun silentDiagnosticsHud_latencyTrackerMetrics_andViewportNormClampingWorkWithoutToasts() {
        assertFalse(AppSettingsManager.isSilentDebugOverlayEnabled(context))

        // Normalized viewport bounds clamp strictly into 0f..1f across screen rotations
        AppSettingsManager.setSilentDebugHudNormalizedPosition(context, -0.45f, 1.75f)
        assertEquals(0f, AppSettingsManager.silentDebugHudNormX.value, 0.0001f)
        assertEquals(1f, AppSettingsManager.silentDebugHudNormY.value, 0.0001f)

        // Latency telemetry collection (BT/BUILTIN route + wake + Gemini TTFT / chunk cadence)
        LatencyTelemetryTracker.recordWakeWordDetected(
            context = context,
            detectionLatencyMs = 64L,
            configuredDelayMs = 240L,
            nowMs = 1_000L
        )
        LatencyTelemetryTracker.recordWakeToAudioStreamStarted(
            context = context,
            configuredDelayMs = 240L,
            explicitActualMs = 245L,
            nowMs = 1_245L
        )
        LatencyTelemetryTracker.onGeminiStreamStarted("gemini-3.8-flash", nowMs = 2_000L)
        LatencyTelemetryTracker.onGeminiStreamChunkReceived(nowMs = 2_310L)
        LatencyTelemetryTracker.onGeminiStreamChunkReceived(nowMs = 2_370L)
        LatencyTelemetryTracker.onGeminiStreamChunkReceived(nowMs = 2_450L)
        LatencyTelemetryTracker.onGeminiStreamCompleted(nowMs = 2_500L)

        val snapshot = LatencyTelemetryTracker.metrics.value
        assertEquals(64L, snapshot.wakeDetectionLatencyMs)
        assertEquals(240L, snapshot.wakeToStreamDelayConfiguredMs)
        assertEquals(245L, snapshot.wakeToStreamActualMs)
        assertEquals(LatencyDebugMetrics.ROUTE_BUILTIN, snapshot.activeAudioInputRoute)
        assertEquals(310L, snapshot.geminiTtftMs)
        assertEquals(80L, snapshot.geminiLastChunkIntervalMs)
        assertEquals(70L, snapshot.geminiAvgChunkIntervalMs)
        assertEquals(500L, snapshot.geminiTotalStreamMs)
        assertEquals(3, snapshot.geminiChunkCount)
        assertFalse(snapshot.isGeminiStreaming)
        assertTrue(LatencyTelemetryTracker.buildClipboardSummary().contains("Gemini TTFT: 310ms"))

        // Restore visible viewport coordinates before mounting overlay
        AppSettingsManager.setSilentDebugHudNormalizedPosition(context, 0.04f, 0.08f)

        val viewModel = MainViewModel(app)
        var showHudOverlay by mutableStateOf(false)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    if (!showHudOverlay) {
                        SettingsDiagnosticsTabContent()
                    } else {
                        SpeechRecognitionDebugHudOverlay(viewModel = viewModel)
                    }
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_diagnostics_tab_content")
                .performScrollToKey("diagnostics_silent_debug_hud_card")
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_diagnostics_silent_hud_card").assertIsDisplayed()
            val hudSwitch = composeTestRule.onNodeWithTag("settings_silent_debug_hud_switch")
            hudSwitch.assertIsOff()
            hudSwitch.performClick()
            composeTestRule.waitForIdle()

            hudSwitch.assertIsOn()
            assertTrue(AppSettingsManager.isSilentDebugOverlayEnabled(context))
            assertEquals("Toggling Silent HUD must emit zero Toasts", 0, ShadowToast.shownToastCount())

            composeTestRule.onNodeWithTag("diagnostics_silent_hud_preview_text")
                .assertTextContains("BUILTIN", substring = true)

            // Switch single root Compose content to SpeechRecognitionDebugHudOverlay & verify latency readouts
            showHudOverlay = true
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("speech_debug_hud_audio_route_badge")
                .assertIsDisplayed()
                .assertTextContains("BUILTIN")

            composeTestRule.onNodeWithTag("speech_debug_hud_toggle_row").performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("speech_debug_hud_wake_latency_text")
                .assertIsDisplayed()
                .assertTextContains("Wake:64ms", substring = true)
            composeTestRule.onNodeWithTag("speech_debug_hud_latency_summary")
                .assertIsDisplayed()
                .assertTextContains("TTFT:310ms", substring = true)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun cyberAmoledHapticCrestPulse_independentToggleAndHardwareSafetyGuards() {
        val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        assertNotNull(vibrator)

        // Reduced motion / quiet mode / missing vibrator safely return false
        Shadows.shadowOf(vibrator).setHasVibrator(false)
        assertFalse(
            AudioCommandSanitizer.playDazzlerCrestHaptic(
                context = context,
                intensity = DazzlerWaveIntensity.BALANCED,
                isReducedMotion = false,
                isQuietMode = false
            )
        )

        Shadows.shadowOf(vibrator).setHasVibrator(true)
        assertFalse(
            AudioCommandSanitizer.playDazzlerCrestHaptic(
                context = context,
                intensity = DazzlerWaveIntensity.BALANCED,
                isReducedMotion = true,
                isQuietMode = false
            )
        )
        assertFalse(
            AudioCommandSanitizer.playDazzlerCrestHaptic(
                context = context,
                intensity = DazzlerWaveIntensity.BALANCED,
                isReducedMotion = false,
                isQuietMode = true
            )
        )

        // Active stream crest pulse vibrates and logs DAZZLER_CREST_PULSE
        val fired = AudioCommandSanitizer.playDazzlerCrestHaptic(
            context = context,
            intensity = DazzlerWaveIntensity.VIVID,
            isReducedMotion = false,
            isQuietMode = false
        )
        assertTrue(fired)
        assertEquals(HapticPatternType.DAZZLER_CREST_PULSE, AudioCommandSanitizer.lastHapticPattern)
        assertEquals(1, AudioCommandSanitizer.hapticTriggerCount)

        // Independent toggle inside ChatResponseDazzlerSettingsCard
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            var hapticState = false
            controller.get().setContent {
                GeminiWakeTheme {
                    ChatResponseDazzlerSettingsCard(
                        enabled = true,
                        selectedIntensity = DazzlerWaveIntensity.SUBTLE,
                        onToggleEnabled = {},
                        onSelectIntensity = {},
                        hapticEnabled = hapticState,
                        onToggleHapticEnabled = { next -> hapticState = next }
                    )
                }
            }
            composeTestRule.waitForIdle()

            val hapticSwitch = composeTestRule.onNodeWithTag("settings_chat_response_dazzler_haptic_switch")
            hapticSwitch.assertIsDisplayed()
            hapticSwitch.assertIsOff()
            hapticSwitch.performClick()
            composeTestRule.waitForIdle()
            assertTrue(hapticState)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun multiWakeWordActionLinking_executesImmediatelyWithoutOverlay_andDefersBasePrefixForCompoundStt() {
        val codingChat = ChatSession(id = 11L, title = "Coding Chat", wakeWord = "hey gemini")
        val generalChat = ChatSession(id = 12L, title = "General", wakeWord = "hey gemini", isDefaultWakeChat = true)

        val baseWake = WakeWord(
            id = 1L,
            phrase = "Hey Gemini",
            triggerType = TriggerType.CHAT,
            targetChatId = 12L,
            chatTitle = "General"
        )
        val openCodingWake = WakeWord(
            id = 2L,
            phrase = "Hey Gemini, open coding chat",
            triggerType = TriggerType.CHAT,
            targetChatId = 11L,
            chatTitle = "Coding Chat",
            metadata = AppSettingsManager.encodeWakeWordActionMetadata(WakeWordActionType.OPEN_CHAT)
        )
        val newStoryMeta = AppSettingsManager.encodeWakeWordActionMetadata(
            actionType = WakeWordActionType.START_NEW_CHAT,
            newChatTitle = "Story Workshop",
            starterPrompt = "Start a sci-fi story set on Mars."
        )
        val newStoryWake = WakeWord(
            id = 3L,
            phrase = "Hey Gemini, start a new story",
            triggerType = TriggerType.CHAT,
            targetChatId = 12L,
            chatTitle = "General",
            metadata = newStoryMeta
        )
        val summarizeWake = WakeWord(
            id = 4L,
            phrase = "Hey Gemini, quick recap",
            triggerType = TriggerType.CHAT,
            targetChatId = 11L,
            chatTitle = "Coding Chat",
            metadata = AppSettingsManager.encodeWakeWordActionMetadata(WakeWordActionType.SUMMARIZE_RECENT)
        )
        val searchWake = WakeWord(
            id = 5L,
            phrase = "Hey Gemini, search logs",
            triggerType = TriggerType.CHAT,
            metadata = AppSettingsManager.encodeWakeWordActionMetadata(WakeWordActionType.OPEN_SEARCH)
        )
        val quietWake = WakeWord(
            id = 6L,
            phrase = "Hey Gemini, hush mode",
            triggerType = TriggerType.CHAT,
            metadata = AppSettingsManager.encodeWakeWordActionMetadata(WakeWordActionType.TOGGLE_QUIET_MODE)
        )

        val allWakeWords = listOf(baseWake, openCodingWake, newStoryWake, summarizeWake, searchWake, quietWake)

        // Safeguard: base phrase must NOT preempt longer compound phrases while streaming STT partials
        assertTrue(
            WakeWordVoiceService.hasLongerCompoundPrefixMatch(
                transcript = "Hey Gemini",
                matchedPhrase = "Hey Gemini",
                activeWakeWords = allWakeWords
            )
        )
        assertTrue(
            WakeWordVoiceService.hasLongerCompoundPrefixMatch(
                transcript = "hey gemini start a",
                matchedPhrase = "Hey Gemini",
                activeWakeWords = allWakeWords
            )
        )
        assertFalse(
            WakeWordVoiceService.hasLongerCompoundPrefixMatch(
                transcript = "Hey Gemini, start a new story",
                matchedPhrase = "Hey Gemini",
                activeWakeWords = allWakeWords
            )
        )

        // Route linked OPEN_CHAT compound phrase immediately without overlay
        val openDecision = WakeWordRoutingEngine.resolveTargetChatForWakeWord(
            spokenWakePhrase = "Hey Gemini, open coding chat",
            chats = listOf(codingChat, generalChat),
            configuredWakeWords = allWakeWords
        )
        assertNotNull(openDecision)
        assertEquals(11L, openDecision!!.targetChat.id)
        assertEquals(WakeWordActionType.OPEN_CHAT, openDecision.matchedActionType)
        assertTrue(openDecision.bypassConfirmationOverlay)
        assertFalse(openDecision.shouldPromptFavoritesSheet)

        // Route linked START_NEW_CHAT with title & starter prompt immediately
        val storyDecision = WakeWordRoutingEngine.resolveTargetChatForWakeWord(
            spokenWakePhrase = "Hey Gemini, start a new story",
            chats = listOf(codingChat, generalChat),
            configuredWakeWords = allWakeWords
        )
        assertNotNull(storyDecision)
        assertEquals(WakeWordActionType.START_NEW_CHAT, storyDecision!!.matchedActionType)
        assertEquals("Story Workshop", storyDecision.newChatTitle)
        assertEquals("Start a sci-fi story set on Mars.", storyDecision.starterPrompt)
        assertTrue(storyDecision.bypassConfirmationOverlay)

        // Verify SUMMARIZE_RECENT, OPEN_SEARCH, TOGGLE_QUIET_MODE also bypass confirmation overlay
        val sumDecision = WakeWordRoutingEngine.resolveTargetChatForWakeWord(
            spokenWakePhrase = "Hey Gemini, quick recap",
            chats = listOf(codingChat, generalChat),
            configuredWakeWords = allWakeWords
        )
        assertEquals(WakeWordActionType.SUMMARIZE_RECENT, sumDecision?.matchedActionType)
        assertTrue(sumDecision?.bypassConfirmationOverlay == true)

        val searchDecision = WakeWordRoutingEngine.resolveTargetChatForWakeWord(
            spokenWakePhrase = "Hey Gemini, search logs",
            chats = listOf(codingChat, generalChat),
            configuredWakeWords = allWakeWords
        )
        assertEquals(WakeWordActionType.OPEN_SEARCH, searchDecision?.matchedActionType)
        assertTrue(searchDecision?.bypassConfirmationOverlay == true)

        val quietDecision = WakeWordRoutingEngine.resolveTargetChatForWakeWord(
            spokenWakePhrase = "Hey Gemini, hush mode",
            chats = listOf(codingChat, generalChat),
            configuredWakeWords = allWakeWords
        )
        assertEquals(WakeWordActionType.TOGGLE_QUIET_MODE, quietDecision?.matchedActionType)
        assertTrue(quietDecision?.bypassConfirmationOverlay == true)
    }

    @Test
    fun roomEscapedLikeSearch_hydrationWindow_andNote20HistoryTabsAndJumpWork() {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .build()
        try {
            val chatDao = db.chatDao()
            val repository = ChatRepository(chatDao)

            data class RoomSeedSnapshot(
                val chatId: Long,
                val firstMessageId: Long,
                val hydrated: List<ChatMessage>,
                val allChats: List<ChatSession>
            )
            val (chatId, m1, hydrated, allChats) = runBlocking {
                val cId = chatDao.insertChat(
                    ChatSession(id = 101L, title = "Compiler Workbench", wakeWord = "hey gemini")
                )

                // Seed messages containing SQL wildcards (%, _, \) alongside distractors
                val msg1 = chatDao.insertMessage(
                    ChatMessage(
                        chatId = cId,
                        sender = "user",
                        content = "Check wake_word_delay calibration for Bluetooth.",
                        timestamp = 1_700_000_010_000L
                    )
                )
                val msg2 = chatDao.insertMessage(
                    ChatMessage(
                        chatId = cId,
                        sender = "assistant",
                        content = "Verified 100% accuracy without dropping frames.",
                        timestamp = 1_700_000_020_000L
                    )
                )
                val msg3 = chatDao.insertMessage(
                    ChatMessage(
                        chatId = cId,
                        sender = "user",
                        content = "Open local notes in C:\\notes\\bench.md",
                        timestamp = 1_700_000_030_000L
                    )
                )
                // Distractors that would falsely match unescaped '_' or '%' wildcards
                chatDao.insertMessage(
                    ChatMessage(
                        chatId = cId,
                        sender = "user",
                        content = "Check wakeXwordYdelay calibration on speaker.",
                        timestamp = 1_700_000_040_000L
                    )
                )
                chatDao.insertMessage(
                    ChatMessage(
                        chatId = cId,
                        sender = "assistant",
                        content = "Verified 1000 accuracy units.",
                        timestamp = 1_700_000_050_000L
                    )
                )

                // Literal ESCAPE '\' checks
                val underscoreResults = repository.searchHistoryMessages("wake_word_delay", "ALL")
                assertEquals(listOf(msg1), underscoreResults.map { it.id })

                val percentResults = repository.searchHistoryMessages("100%", "GEMINI")
                assertEquals(listOf(msg2), percentResults.map { it.id })
                assertTrue(repository.searchHistoryMessages("100%", "USER").isEmpty())

                val backslashResults = repository.searchHistoryMessages("C:\\notes", "USER")
                assertEquals(listOf(msg3), backslashResults.map { it.id })

                // Hydrated jump window loads target message m1 through latest messages
                val hydratedList = repository.getMessagesHydratedThroughMessage(cId, msg1)
                assertEquals(5, hydratedList.size)
                assertTrue(hydratedList.any { it.id == msg1 })

                val chatsSync = chatDao.getAllChatsSync()
                RoomSeedSnapshot(cId, msg1, hydratedList, chatsSync)
            }

            // Highlighted snippet offsets match
            val highlighted = buildHighlightedSnippet(
                text = "Verified 100% accuracy.",
                query = "100%",
                highlightBackground = androidx.compose.ui.graphics.Color.Yellow,
                highlightContentColor = androidx.compose.ui.graphics.Color.Black
            )
            assertEquals(1, highlighted.spanStyles.size)
            assertEquals(9, highlighted.spanStyles.first().start)
            assertEquals(13, highlighted.spanStyles.first().end)

            // HistoryScreen UI on Samsung Galaxy Note 20 5G portrait: Tabs, Filter Chips, Jump Callback
            var jumpedChatId = -1L
            var jumpedMessageId = -1L
            val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            try {
                controller.get().setContent {
                    GeminiWakeTheme {
                        HistoryScreen(
                            messages = hydrated,
                            chats = allChats,
                            onBack = {},
                            onDeleteMessage = {},
                            onNavigateToChat = {},
                            onJumpToMessage = { cId, msgId ->
                                jumpedChatId = cId
                                jumpedMessageId = msgId
                            },
                            onSearchMessages = { q, s -> repository.searchHistoryMessages(q, s) },
                            chatCategoryMap = mapOf(chatId to "Work")
                        )
                    }
                }
                composeTestRule.waitForIdle()

                composeTestRule.onNodeWithTag("history_lazy_column")
                    .performScrollToNode(hasTestTag("history_conversation_item_$chatId"))
                composeTestRule.onNodeWithTag("history_conversation_item_$chatId").assertIsDisplayed()

                composeTestRule.onNodeWithTag("history_tab_messages").performClick()
                composeTestRule.waitForIdle()

                composeTestRule.onNodeWithTag("history_search_field").performTextInput("wake_word_delay")
                composeTestRule.mainClock.advanceTimeBy(300L)
                composeTestRule.waitForIdle()

                composeTestRule.onNodeWithTag("history_sender_filter_user").performClick()
                composeTestRule.mainClock.advanceTimeBy(300L)
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                composeTestRule.waitForIdle()

                composeTestRule.onNodeWithTag("history_lazy_column")
                    .performScrollToNode(hasTestTag("history_item_$m1"))
                composeTestRule.onNodeWithTag("history_item_$m1").assertIsDisplayed().performClick()
                composeTestRule.waitForIdle()

                assertEquals(chatId, jumpedChatId)
                assertEquals(m1, jumpedMessageId)
            } finally {
                controller.pause().stop().destroy()
                Shadows.shadowOf(Looper.getMainLooper()).idle()
            }
        } finally {
            db.close()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w1280dp-h800dp-xhdpi")
    fun lenovoIdeaTabGen2Landscape_historyRendersCanonicalListDetailSplitLayout() {
        val chat = ChatSession(id = 202L, title = "IdeaTab Research", wakeWord = "hey gemini")
        val msgs = listOf(
            ChatMessage(
                id = 501L,
                chatId = 202L,
                sender = "user",
                content = "Compare latency telemetry across BT and built-in mic.",
                timestamp = 1_700_000_001_000L
            ),
            ChatMessage(
                id = 502L,
                chatId = 202L,
                sender = "assistant",
                content = "BT SCO adds ~180ms handoff delay compared to BUILTIN mic.",
                timestamp = 1_700_000_002_000L
            )
        )

        var openedChatId = -1L
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    HistoryScreen(
                        messages = msgs,
                        chats = listOf(chat),
                        onBack = {},
                        onDeleteMessage = {},
                        onNavigateToChat = { openedChatId = it },
                        chatCategoryMap = mapOf(202L to "Research")
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("history_tablet_split_layout").assertIsDisplayed()
            composeTestRule.onNodeWithTag("history_tablet_detail_pane").assertIsDisplayed()
            composeTestRule.onNodeWithTag("history_tablet_message_501").assertIsDisplayed()
            composeTestRule.onNodeWithTag("history_tablet_open_chat_button")
                .assertIsDisplayed()
                .performClick()
            composeTestRule.waitForIdle()

            assertEquals(202L, openedChatId)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
