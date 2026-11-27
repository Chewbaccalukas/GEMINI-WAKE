package com.example.cache

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.BuildConfig
import com.example.ai.GeminiService
import com.example.data.db.AppDatabase
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.ui.AttachmentPayload
import com.example.ui.*
import com.example.ui.MainViewModel
import com.example.ui.components.MemoryBufferBridgeDialog
import com.example.ui.components.TurnBufferGaugeAndFlushBar
import com.example.ui.screens.ChatMessageBubble
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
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
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class TurnBufferWatermarkAndSanitizerSuiteTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context
    private lateinit var testDb: AppDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.cacheDir.mkdirs()
        AppSettingsManager.ensureInitialized(context)
        AppSettingsManager.setMaxBufferTurns(context, ChatMemoryBufferManager.MAX_BUFFER_TURNS)
        AppSettingsManager.clearPinnedMessages(context)

        testDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .build()
        cleanBufferCacheFiles()
    }

    @After
    fun tearDown() {
        AppSettingsManager.setMaxBufferTurns(context, ChatMemoryBufferManager.MAX_BUFFER_TURNS)
        AppSettingsManager.clearPinnedMessages(context)
        cleanBufferCacheFiles()
        runCatching { testDb.close() }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun cleanBufferCacheFiles() {
        File(context.cacheDir, "chat_disk_buffers").deleteRecursively()
        context.cacheDir.listFiles()?.forEach { file ->
            if (file.name.startsWith("chat_buffer_") ||
                file.name.startsWith("chat_cache_") ||
                file.name.startsWith("chat_in_") ||
                file.name.startsWith("chat_out_")
            ) {
                file.deleteRecursively()
            }
        }
    }

    @Test
    fun invariants_version34_package_roomSchema29_zeroProhibitedPermissions_and100TurnDefaults() = runBlocking {
        assertEquals("com.aistudio.geminiwake.vztrkq", BuildConfig.APPLICATION_ID)
        assertEquals(59, BuildConfig.VERSION_CODE)
        assertEquals("58.1", BuildConfig.VERSION_NAME)

        assertEquals(100, ChatMemoryBufferManager.MAX_BUFFER_TURNS)
        assertEquals(15, ChatMemoryBufferManager.MIN_BUFFER_TURNS)
        assertEquals(80, ChatMemoryBufferManager.HIGH_WATERMARK_TURNS)
        assertEquals(50, ChatMemoryBufferManager.LOW_WATERMARK_TURNS)
        assertEquals(48_000, ChatMemoryBufferManager.HIGH_WATERMARK_CHARS)
        assertEquals(32_000, ChatMemoryBufferManager.LOW_WATERMARK_CHARS)
        assertEquals(24_000, ChatMemoryBufferManager.MAX_DOCUMENT_PROMPT_CHARS)
        assertEquals(100, AppSettingsManager.observeMaxBufferTurns(context).first())

        assertEquals(
            "Room SQLite user_version must remain strictly v29",
            29,
            testDb.openHelper.writableDatabase.version
        )

        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        )
        val requested = pkgInfo.requestedPermissions?.toSet().orEmpty()
        val prohibited = setOf(
            "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.WRITE_EXTERNAL_STORAGE",
            "android.permission.READ_MEDIA_IMAGES",
            "android.permission.READ_MEDIA_VIDEO",
            "android.permission.READ_MEDIA_AUDIO",
            "android.permission.REQUEST_INSTALL_PACKAGES",
            "android.permission.BIND_ACCESSIBILITY_SERVICE",
            "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE",
            "android.permission.READ_SMS",
            "android.permission.SEND_SMS",
            "android.permission.READ_CALL_LOG",
            "com.google.android.gms.permission.AD_ID"
        )
        prohibited.forEach { perm ->
            assertFalse("Prohibited permission found: $perm", requested.contains(perm))
        }
    }

    @Test
    fun bufferGrowsPast15UpTo100_drainsAt80To50Floor_preservesPinned_andSyncsDiskWithoutRehydration() = runBlocking {
        val chatId = testDb.chatDao().insertChat(
            ChatSession(title = "Watermark 100-Turn Test", wakeWord = "hey gemi")
        )
        val manager = ChatMemoryBufferManager(
            context = context,
            chatDao = testDb.chatDao(),
            messageDao = testDb.messageDao()
        )
        manager.preloadAndAttachChat(chatId)

        val persistedMessages = mutableListOf<ChatMessage>()
        var pinnedFirstId = -1L
        var pinnedFifthId = -1L

        // 1. Append 79 turns: verify growth well past 15 without clamping at 15
        for (idx in 1..79) {
            val sender = if (idx % 2 == 1) "user" else "gemini"
            val raw = ChatMessage(
                chatId = chatId,
                sender = sender,
                content = "Turn #$idx content payload",
                timestamp = 1_700_000_000_000L + (idx * 1000L)
            )
            val msgId = testDb.messageDao().insertMessage(raw)
            val saved = raw.copy(id = msgId)
            persistedMessages.add(saved)
            if (idx == 2) {
                pinnedFirstId = msgId
                AppSettingsManager.setMessagePinned(context, msgId, true)
            }
            if (idx == 5) {
                pinnedFifthId = msgId
                AppSettingsManager.setMessagePinned(context, msgId, true)
            }
            manager.appendMessage(saved)

            if (idx == 25) {
                assertEquals(
                    "Buffer must grow past 15 turns without clamping",
                    25,
                    manager.bufferMetrics.value.activeTurnCount
                )
            }
            if (idx == 50) {
                assertEquals(
                    "Buffer must reach 50 turns cleanly",
                    50,
                    manager.bufferMetrics.value.activeTurnCount
                )
            }
        }

        assertEquals(
            "At 79 turns (below 80 high watermark), all 79 turns remain resident",
            79,
            manager.bufferMetrics.value.activeTurnCount
        )
        assertEquals(0, manager.bufferMetrics.value.watermarkDrainEventsCount)

        // 2. Append turn #80 -> hits HIGH_WATERMARK_TURNS (80) and drains oldest non-pinned turns down to 50 floor
        val turn80Raw = ChatMessage(
            chatId = chatId,
            sender = "gemini",
            content = "Turn #80 triggers high-watermark drainage",
            timestamp = 1_700_000_080_000L
        )
        val turn80Id = testDb.messageDao().insertMessage(turn80Raw)
        val turn80 = turn80Raw.copy(id = turn80Id)
        persistedMessages.add(turn80)
        manager.appendMessage(turn80)

        val metricsAfterDrain = manager.bufferMetrics.value
        assertEquals(
            "High watermark at 80 must stop trimming right at 50-turn Low Watermark floor",
            50,
            metricsAfterDrain.activeTurnCount
        )
        assertTrue(
            "Watermark drain event counter must increment",
            metricsAfterDrain.watermarkDrainEventsCount >= 1
        )
        assertEquals(30, metricsAfterDrain.lastDrainedTurnsCount)

        val activeWindow = manager.getActiveBufferedTurns()
        assertEquals(50, activeWindow.size)
        val activeIds = activeWindow.map { it.id }.toSet()
        assertTrue("Pinned turn #2 must survive watermark drainage", pinnedFirstId in activeIds)
        assertTrue("Pinned turn #5 must survive watermark drainage", pinnedFifthId in activeIds)
        assertTrue("Newest turn #80 must survive watermark drainage", turn80Id in activeIds)
        assertFalse("Oldest unpinned turn #1 must be drained", persistedMessages.first().id in activeIds)

        // 3. Verify synchronous disk cache write & zero re-hydration of evicted turns
        val diskCached = manager.getDiskCachedMessagesForChat(chatId)
        assertEquals(
            "Transient disk cache must immediately mirror the trimmed 50-turn buffer",
            50,
            diskCached.size
        )
        assertFalse(
            "Evicted Turn #1 must not remain in transient disk cache",
            diskCached.any { it.content == "Turn #1 content payload" }
        )
        assertTrue(
            "Pinned Turn #2 must remain in transient disk cache",
            diskCached.any { it.content == "Turn #2 content payload" }
        )

        manager.updateFullMessageList(chatId, persistedMessages)
        assertEquals(
            "Evicted turns must never re-hydrate from Room/disk sync after watermark drainage",
            50,
            manager.bufferMetrics.value.activeTurnCount
        )

        manager.preloadAndAttachChat(chatId)
        assertEquals(
            "Re-attaching chat from disk cache must keep trimmed 50-turn floor without re-hydrating evicted turns",
            50,
            manager.bufferMetrics.value.activeTurnCount
        )

        // 4. Verify full 100-turn ceiling capacity when autoWatermarkDrainEnabled is disabled
        manager.autoWatermarkDrainEnabled = false
        for (idx in 81..135) {
            val extra = ChatMessage(
                id = 10_000L + idx,
                chatId = chatId,
                sender = if (idx % 2 == 1) "user" else "gemini",
                content = "Extended ceiling turn #$idx",
                timestamp = 1_700_000_000_000L + (idx * 1000L)
            )
            manager.appendMessage(extra)
        }
        assertEquals(
            "Active turn buffer must reach full 100-turn ceiling without 15-turn clamping",
            100,
            manager.bufferMetrics.value.activeTurnCount
        )
    }

    @Test
    fun flushRamAndTransientDiskBuffer_resets35TurnsToZero_whileKeepingRoomHistoryIntact() = runBlocking {
        val chatId = testDb.chatDao().insertChat(
            ChatSession(title = "Flush Hygiene Verification", wakeWord = "ok gemi")
        )
        val manager = ChatMemoryBufferManager(
            context = context,
            chatDao = testDb.chatDao(),
            messageDao = testDb.messageDao()
        )
        manager.preloadAndAttachChat(chatId)

        for (idx in 1..35) {
            val raw = ChatMessage(
                chatId = chatId,
                sender = if (idx % 2 == 1) "user" else "gemini",
                content = "Buffered conversation turn #$idx",
                timestamp = 1_700_100_000_000L + (idx * 1000L)
            )
            val id = testDb.messageDao().insertMessage(raw)
            manager.appendMessage(raw.copy(id = id))
        }

        assertEquals(35, manager.bufferMetrics.value.activeTurnCount)
        assertTrue(manager.bufferMetrics.value.bufferedUserTurnsCount > 15)
        assertEquals(35, manager.getDiskCachedMessagesForChat(chatId).size)

        val deletedCacheFiles = manager.flushRamAndTransientDiskBuffer()
        assertTrue("Expected incoming + outgoing transient disk cache files deleted, got $deletedCacheFiles", deletedCacheFiles >= 2)

        val postFlush = manager.bufferMetrics.value
        assertEquals("Active RAM turn count must reset to 0", 0, postFlush.activeTurnCount)
        assertEquals("Rolling user turn count must reset to 0", 0, postFlush.bufferedUserTurnsCount)
        assertEquals("Hot RAM window must reset to 0", 0, postFlush.hotMemoryCount)
        assertEquals("Transient disk cache bytes must reset to 0", 0L, postFlush.diskCacheSizeBytes)
        assertTrue(
            "Transient disk cache files must contain 0 turns after Flush",
            manager.getDiskCachedMessagesForChat(chatId).isEmpty()
        )
        assertFalse(manager.getIncomingCacheFile(chatId).exists())
        assertFalse(manager.getOutgoingCacheFile(chatId).exists())

        // Room SQLite chat history must remain 100% untouched — and pre-flush turns must not re-hydrate!
        val roomSavedMessages = testDb.messageDao().getMessagesForChatSync(chatId)
        assertEquals("Flush RAM must never delete saved Room SQLite chats", 35, roomSavedMessages.size)
        manager.updateFullMessageList(chatId, roomSavedMessages)
        assertEquals("Flushed transient turns must remain at 0 after Room snapshot emission", 0, manager.bufferMetrics.value.activeTurnCount)
    }

    @Test
    fun outboundSanitizer_dropsBlanksAndErrors_coalescesRoles_andInjectsBounded24kDocumentPrompt() {
        val rawHistory = listOf(
            ChatMessage(id = 1, chatId = 1, sender = "user", content = "   ", timestamp = 100L),
            ChatMessage(id = 2, chatId = 1, sender = "user", content = "First question part A", timestamp = 200L),
            ChatMessage(id = 3, chatId = 1, sender = "user", content = "First question part B", timestamp = 300L),
            ChatMessage(id = 4, chatId = 1, sender = "gemini", content = "⚠️ Error: Gemini returned an empty response.", timestamp = 400L),
            ChatMessage(id = 5, chatId = 1, sender = "gemini", content = "Valid assistant reply", timestamp = 500L),
            ChatMessage(id = 6, chatId = 1, sender = "user", content = "Trailing user fragment", timestamp = 600L)
        )

        val oversizedCsv = "col1,col2,col3\n" + "a,b,c\n".repeat(6_000) // > 36,000 chars
        val sanitized = ChatMemoryBufferManager.prepareSanitizedGeminiRequest(
            history = rawHistory,
            rawUserPrompt = "   ",
            attachmentFileName = "telemetry_export.csv",
            attachmentMimeType = "text/csv",
            attachmentBytes = oversizedCsv.toByteArray(Charsets.UTF_8),
            attachmentUriString = "content://com.example.provider/telemetry_export.csv",
            hasAudioInput = false
        )

        assertTrue("Document attachment should be inlined into bounded text prompt", sanitized.inlinedDocumentAttachment)
        assertNull("Inlined text document must not be sent as binary image inlineData", sanitized.attachmentBytes)
        assertEquals(
            "Coalesced history should contain 1 user turn + 1 model turn after trailing user merges into prompt",
            2,
            sanitized.history.size
        )
        assertEquals("user", sanitized.history[0].sender)
        assertTrue(sanitized.history[0].content.contains("First question part A\n\nFirst question part B"))
        assertEquals("gemini", sanitized.history[1].sender)
        assertEquals("Valid assistant reply", sanitized.history[1].content)

        assertTrue(
            "Trailing user turn + document-only upload instruction must both be present",
            sanitized.userPrompt.contains("Trailing user fragment") &&
                sanitized.userPrompt.contains("Please read and summarize the attached document (telemetry_export.csv):")
        )
        val headerPrefix = "Trailing user fragment\n\nPlease read and summarize the attached document (telemetry_export.csv):\n\n"
        val inlinedDocPortionLength = sanitized.userPrompt.removePrefix(headerPrefix).length
        assertEquals(
            "Document body must be strictly bounded to 24,000 chars",
            ChatMemoryBufferManager.MAX_DOCUMENT_PROMPT_CHARS,
            inlinedDocPortionLength
        )
    }

    @Test
    fun mainViewModel_documentOnlyUploadAndSimulatedEmptyGeminiCandidate_selfHealsWithoutEmptyResponseError() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val viewModel = MainViewModel(app)
        val recordedHistories = CopyOnWriteArrayList<Int>()
        val recordedPrompts = CopyOnWriteArrayList<String>()
        val callCounter = AtomicInteger(0)

        try {
            viewModel.geminiServiceOverrideForTest = object : GeminiService() {
                override suspend fun generateConversationSummary(
                    messages: List<ChatMessage>,
                    context: Context?
                ): String = "Self-Heal Summary"

                override fun streamChatResponse(
                    context: Context?,
                    systemInstruction: String,
                    history: List<ChatMessage>,
                    userPrompt: String,
                    userAudioBytes: ByteArray?,
                    attachmentBytes: ByteArray?,
                    attachmentMimeType: String?,
                    requestAudio: Boolean,
                    onAudioChunk: ((ByteArray) -> Unit)?
                ): Flow<String> {
                    if (systemInstruction.contains("3 to 5 word", ignoreCase = true)) {
                        return flowOf("Self-Heal Summary")
                    }
                    val attempt = callCounter.incrementAndGet()
                    recordedHistories.add(history.size)
                    recordedPrompts.add(userPrompt)
                    // Attempt #1 simulates an empty Gemini candidate; Attempt #2+ succeeds cleanly!
                    return if (attempt == 1) {
                        emptyFlow()
                    } else {
                        flowOf("Self-healed Gemini summary response (#$attempt).")
                    }
                }
            }

            // Create dedicated chat in MainViewModel's Room database and seed 64 turns (> 50 floor)
            val chatId = viewModel.chatRepository.saveChat(
                ChatSession(title = "Self-Heal & Doc Upload Chat", wakeWord = "hey workbench")
            )
            viewModel.selectChat(chatId)
            delay(80)

            for (i in 1..64) {
                val seedMsg = ChatMessage(
                    chatId = chatId,
                    sender = if (i % 2 == 1) "user" else "gemini",
                    content = "Seed turn #$i for watermark retry test",
                    timestamp = 1_700_200_000_000L + (i * 1000L)
                )
                val id = viewModel.messageRepository.insertMessage(seedMsg)
                viewModel.bufferManager.appendMessage(seedMsg.copy(id = id))
            }
            assertEquals(64, viewModel.bufferManager.bufferMetrics.value.activeTurnCount)

            // 1. Trigger sendMessage where Gemini returns empty on pass #1 -> auto-trims to 50 floor and retries once
            viewModel.sendMessage(chatId = chatId, text = "Check system status after 64 turns", triggeredByWakeWord = false)
            waitUntilGenerationCompletes(viewModel)

            assertEquals("Empty candidate must trigger automatic 50-turn watermark trim + single retry", 2, callCounter.get())
            assertTrue("Initial call had >50 history turns (got ${recordedHistories[0]})", recordedHistories[0] > 50)
            assertTrue("Retry call must be trimmed to <= 50-turn Low Watermark floor (got ${recordedHistories[1]})", recordedHistories[1] <= 50)
            assertNull("Error banner must remain null after self-healing retry", viewModel.errorMessage.value)

            val savedAfterRetry = viewModel.messageRepository.getMessagesForChatSync(chatId)
            assertFalse(
                "Must never emit '⚠️ Error: Gemini returned an empty response.' on recovered candidate",
                savedAfterRetry.any { it.content.contains("Gemini returned an empty response") }
            )
            assertTrue(
                "Recovered assistant answer must be persisted to Room",
                savedAfterRetry.any { it.sender == "gemini" && it.content.contains("Self-healed Gemini summary response") }
            )

            // 2. Stage a document-only (.md) upload with blank user input and verify instruction prompt injection
            val markdownBytes = ("# Release Notes v34.0\n" + "- Verified 100-turn RAM watermark hygiene.\n".repeat(900))
                .toByteArray(Charsets.UTF_8)
            val docFile = File(context.cacheDir, "release_notes.md").apply { writeBytes(markdownBytes) }
            val stagedField = MainViewModel::class.java.getDeclaredField("_stagedAttachment").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val stagedFlow = stagedField.get(viewModel) as kotlinx.coroutines.flow.MutableStateFlow<AttachmentPayload?>
            stagedFlow.value = AttachmentPayload(
                uri = Uri.fromFile(docFile),
                fileName = "release_notes.md",
                mimeType = "text/markdown",
                bytes = markdownBytes,
                sizeBytes = markdownBytes.size.toLong()
            )

            viewModel.sendMessage(chatId = chatId, text = "", triggeredByWakeWord = false)
            waitUntilGenerationCompletes(viewModel)

            val lastPrompt = recordedPrompts.last()
            assertTrue(
                "Document-only upload must inject summary instruction header",
                lastPrompt.startsWith("Please read and summarize the attached document (release_notes.md):")
            )
            assertTrue(
                "Document-only prompt must stay bounded near 24,000 chars",
                lastPrompt.length <= ChatMemoryBufferManager.MAX_DOCUMENT_PROMPT_CHARS + 128
            )
            assertNull(viewModel.errorMessage.value)
        } finally {
            runCatching {
                androidx.lifecycle.ViewModel::class.java.declaredMethods
                    .firstOrNull { it.name.startsWith("clear") && it.parameterCount == 0 }
                    ?.apply { isAccessible = true }
                    ?.invoke(viewModel)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private suspend fun waitUntilGenerationCompletes(viewModel: MainViewModel) {
        var spins = 0
        delay(40)
        while (viewModel.isGenerating.value && spins < 120) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(25)
            spins++
        }
        delay(50)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun note20Phone_rendersGaugeFlushPresetChipsSliderAndMessagePinWith48dpTargets() {
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            var flushedClicks = 0
            val selectedCeilingState by mutableIntStateOf(100)
            var metricsState by mutableStateOf(
                BufferMetrics(
                    hotMemoryCount = 30,
                    totalDiskCount = 42,
                    bufferedUserTurnsCount = 17,
                    activeTurnCount = 34,
                    maxBufferTurns = 100,
                    lowWatermarkTurns = 50,
                    highWatermarkTurns = 80,
                    pinnedTurnsCount = 1
                )
            )
            val sampleUserMsg = ChatMessage(
                id = 101L,
                chatId = 1L,
                sender = "user",
                content = "Pin me on Samsung Galaxy Note 20 5G!",
                timestamp = 1_700_300_000_000L
            )

            activityController.get().setContent {
                GeminiWakeTheme {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        TurnBufferGaugeAndFlushBar(
                            metrics = metricsState.copy(maxBufferTurns = selectedCeilingState),
                            onFlushRamBuffer = {
                                flushedClicks++
                                metricsState = metricsState.copy(activeTurnCount = 0, bufferedUserTurnsCount = 0)
                            },
                            tagPrefix = "home"
                        )
                        TurnBufferGaugeAndFlushBar(
                            metrics = metricsState.copy(maxBufferTurns = selectedCeilingState),
                            onFlushRamBuffer = {
                                flushedClicks++
                                metricsState = metricsState.copy(activeTurnCount = 0, bufferedUserTurnsCount = 0)
                            },
                            tagPrefix = "chat"
                        )
                        ChatMessageBubble(
                            message = sampleUserMsg,
                            onCopy = {},
                            onSpeak = {}
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            // Verify live 100-turn watermark status (never "/ 15")
            composeTestRule.onNodeWithTag("home_turn_buffer_status_text", useUnmergedTree = true)
                .assertIsDisplayed()
                .assertTextContains("34 / 100 turns • Floor 50 | High 80")
            composeTestRule.onNodeWithTag("chat_turn_buffer_status_text", useUnmergedTree = true)
                .assertIsDisplayed()
                .assertTextContains("34 / 100 turns • Floor 50 | High 80")

            // Verify >= 48.dp touch target on Flush RAM button and Pin button on Note 20 5G (412x915dp)
            val flushBounds = composeTestRule.onNodeWithTag("home_flush_ram_buffer_button").getUnclippedBoundsInRoot()
            assertTrue("Flush RAM button width must be >= 48.dp (was ${flushBounds.width})", flushBounds.width >= 47.5.dp)
            assertTrue("Flush RAM button height must be >= 48.dp (was ${flushBounds.height})", flushBounds.height >= 47.5.dp)

            val pinBounds = composeTestRule.onNodeWithTag("pin_message_button_101").getUnclippedBoundsInRoot()
            assertTrue("Message Pin button width must be >= 48.dp (was ${pinBounds.width})", pinBounds.width >= 47.5.dp)
            assertTrue("Message Pin button height must be >= 48.dp (was ${pinBounds.height})", pinBounds.height >= 47.5.dp)

            // Tap Pin toggle -> persists in DataStore and displays Pinned badge
            composeTestRule.onNodeWithTag("pin_message_button_101").performClick()
            composeTestRule.waitForIdle()
            assertTrue("Message 101 must be pinned in DataStore", AppSettingsManager.isMessagePinned(context, 101L))
            composeTestRule.onNodeWithTag("pinned_message_badge_101", useUnmergedTree = true).assertIsDisplayed()

            // Tap Flush RAM -> resets live gauge count from 34 back to 0
            composeTestRule.onNodeWithTag("home_flush_ram_buffer_button").performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, flushedClicks)
            composeTestRule.onNodeWithTag("home_turn_buffer_status_text", useUnmergedTree = true)
                .assertTextContains("0 / 100 turns • Floor 50 | High 80")
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-xhdpi")
    fun lenovoIdeaTabGen2_rendersBufferDialogAndSettingsRamContextCardWithPresetChipsAndSlider() {
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            var showDialog by mutableStateOf(true)
            var currentCeiling by mutableIntStateOf(100)
            var activeTurns by mutableIntStateOf(62)

            activityController.get().setContent {
                GeminiWakeTheme {
                    val liveMetrics = BufferMetrics(
                        hotMemoryCount = 30,
                        totalDiskCount = 62,
                        bufferedUserTurnsCount = 31,
                        activeTurnCount = activeTurns,
                        maxBufferTurns = currentCeiling,
                        lowWatermarkTurns = ChatMemoryBufferManager.resolveLowWatermarkForCeiling(currentCeiling),
                        highWatermarkTurns = ChatMemoryBufferManager.resolveHighWatermarkForCeiling(currentCeiling)
                    )
                    SettingsScreen(
                        chats = listOf(ChatSession(id = 1L, title = "Tablet Workbench", wakeWord = "hey gemi")),
                        configuredWakeWords = emptyList(),
                        wakeWordSensitivity = 0.5f,
                        isListening = false,
                        isHandsFreeActive = false,
                        onBack = {},
                        onSetWakeWordSensitivity = {},
                        bufferMetrics = liveMetrics,
                        maxBufferTurns = currentCeiling,
                        onSetMaxBufferTurns = { currentCeiling = it },
                        onFlushRamAndDiskBuffer = { activeTurns = 0 }
                    )

                    if (showDialog) {
                        MemoryBufferBridgeDialog(
                            chat = ChatSession(id = 1L, title = "Tablet Workbench", wakeWord = "hey gemi"),
                            metrics = liveMetrics,
                            onSetBufferSizeLimit = {},
                            onSetMaxBufferTurns = {
                                currentCeiling = it
                                AppSettingsManager.setMaxBufferTurns(context, it)
                            },
                            onPurgeDiskCache = {},
                            onFlushRamBuffer = { activeTurns = 0 },
                            onOpenInChrome = {},
                            onCopyBridgePayload = {},
                            onImportFromChrome = {},
                            onDismiss = { showDialog = false }
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            // 1. Verify Buffer Dialog telemetry, preset chips (15, 50, 80, 100), slider & Flush button on tablet
            composeTestRule.onNodeWithTag("dialog_turn_buffer_status_text", useUnmergedTree = true)
                .assertTextContains("62 / 100 turns • Floor 50 | High 80")
            composeTestRule.onNodeWithTag("dialog_buffer_ceiling_chip_80").performClick()
            composeTestRule.waitForIdle()
            assertEquals(80, currentCeiling)
            composeTestRule.onNodeWithTag("dialog_turn_buffer_status_text", useUnmergedTree = true)
                .assertTextContains("62 / 80 turns • Floor 50 | High 80")

            // Reset back to 100 via preset chip and close dialog to inspect Settings "RAM & Context Buffer" card
            composeTestRule.onNodeWithTag("dialog_buffer_ceiling_chip_100").performClick()
            composeTestRule.waitForIdle()
            showDialog = false
            composeTestRule.waitForIdle()

            // 2. Scroll Settings LazyColumn to settings_memory_buffer_card and verify live telemetry + Flush
            composeTestRule.onNodeWithTag("settings_lazy_column")
                .performScrollToNode(hasTestTag("settings_memory_buffer_card"))
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_ram_context_buffer_telemetry_text", useUnmergedTree = true)
                .assertTextContains("62 / 100 turns • Floor 50 | High 80")
            composeTestRule.onNodeWithTag("settings_buffer_ceiling_slider").assertIsDisplayed()

            val chip50Bounds = composeTestRule.onNodeWithTag("settings_buffer_ceiling_chip_50").getUnclippedBoundsInRoot()
            assertTrue("Tablet preset chip height must be >= 48.dp", chip50Bounds.height >= 47.5.dp)

            composeTestRule.onNodeWithTag("settings_flush_ram_buffer_button").performClick()
            composeTestRule.waitForIdle()
            assertEquals(0, activeTurns)
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
