package com.example.ui

import android.Manifest
import android.app.Application
import android.net.Uri
import android.os.Looper
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasParent
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.BuildConfig
import com.example.ai.GeminiApiService
import com.example.ai.GeminiService
import com.example.cache.BufferMetrics
import com.example.cache.ChatMemoryBufferManager
import com.example.data.db.AppDatabase
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.importer.ChatImportWorker
import com.example.tracker.MultimodalAssetAndDocumentEngine
import com.example.ui.components.WakeWordAmbientGlowActiveKey
import com.example.ui.screens.ChatDetailScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * Targeted v44.0 verification suite on Samsung Galaxy Note 20 5G (`SM-N981U`,
 * `w412dp-h915dp-xxhdpi`, SDK 34) validating:
 * 1. `versionCode = 44` / `versionName = "44.0"` and Room Schema `v29` invariants.
 * 2. Native binary multimodal PDF handling (`application/pdf` via `inlineData` / Base64 `inline_data`
 *    with zero UTF-8 string decoding) and clean `[Attached PDF: Voxbridge.pdf • 122 KB]` Room & UI badge.
 * 3. `Clear Channel History` in both the Home channel card overflow menu (with confirmation dialog)
 *    and the in-chat options drawer, cleanly wiping polluted messages without reinstalling.
 * 4. Subtle pulsing `wakeWordListeningAmbientGlow` ring on the composer mic button when actively
 *    listening for the wake word, with zero layout bounds shift.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class V44PdfMultimodalClearChannelAndWakeGlowTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.POST_NOTIFICATIONS
        )
        AppSettingsManager.ensureInitialized(app)
    }

    @Test
    fun v44Invariants_andBinaryPdfMultimodalAttachmentAndBadgeFlow() {
        assertEquals(73, BuildConfig.VERSION_CODE)
        assertEquals("73.0", BuildConfig.VERSION_NAME)
        assertEquals("com.aistudio.geminiwake.vztrkq", BuildConfig.APPLICATION_ID)

        val memDb = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .build()
        try {
            assertEquals("Room schema must remain strictly v29", 29, memDb.openHelper.writableDatabase.version)

            // Craft realistic binary PDF payload (122 KB = 124,928 bytes) containing non-UTF8 bytes
            val pdfHeader = "%PDF-1.4\n%\u00E2\u00E3\u00CF\u00D3\n1 0 obj\n<< /Type /Catalog >>\nendobj\n".toByteArray(Charsets.ISO_8859_1)
            val rawPdfBytes = ByteArray(122 * 1024).also { buf ->
                System.arraycopy(pdfHeader, 0, buf, 0, pdfHeader.size)
                for (i in pdfHeader.size until buf.size) {
                    buf[i] = ((i * 37 + 0x80) and 0xFF).toByte()
                }
            }
            val pdfFile = File(app.cacheDir, "Voxbridge.pdf").apply { writeBytes(rawPdfBytes) }
            val pdfUri = Uri.fromFile(pdfFile)

            // 1. Verify ChatMemoryBufferManager classifies PDF strictly as binary multimodal (NOT text doc)
            assertTrue(ChatMemoryBufferManager.isPdfAttachment("Voxbridge.pdf", "application/pdf", pdfUri.toString()))
            assertFalse(ChatMemoryBufferManager.isTextDocumentAttachment("Voxbridge.pdf", "application/pdf", pdfUri.toString()))
            assertEquals("[Attached PDF: Voxbridge.pdf • 122 KB]", ChatMemoryBufferManager.formatAttachedPdfBadge("Voxbridge.pdf", rawPdfBytes.size.toLong()))

            val sanitizedReq = ChatMemoryBufferManager.prepareSanitizedGeminiRequest(
                history = emptyList(),
                rawUserPrompt = "[Attached PDF: Voxbridge.pdf • 122 KB]",
                attachmentFileName = "Voxbridge.pdf",
                attachmentMimeType = "application/pdf",
                attachmentBytes = rawPdfBytes,
                attachmentUriString = pdfUri.toString(),
                hasAudioInput = false
            )
            assertFalse("PDF must NEVER be inlined as UTF-8 text", sanitizedReq.inlinedDocumentAttachment)
            assertEquals("application/pdf", sanitizedReq.attachmentMimeType)
            assertArrayEquals(rawPdfBytes, sanitizedReq.attachmentBytes)
            assertEquals("Please analyze this attached PDF (Voxbridge.pdf).", sanitizedReq.userPrompt)
            assertFalse("Prompt must never contain raw PDF header bytes", sanitizedReq.userPrompt.contains("%PDF-"))

            // 2. Verify GeminiApiService builds native Base64 inline_data with mime_type = application/pdf
            val restJson = GeminiApiService().buildDirectRestPayload(
                systemInstruction = "Helpful assistant",
                history = sanitizedReq.history,
                userPrompt = sanitizedReq.userPrompt,
                userAudioBytes = null,
                attachmentBytes = sanitizedReq.attachmentBytes,
                attachmentMimeType = sanitizedReq.attachmentMimeType
            )
            val contents = restJson.getJSONArray("contents")
            val userParts = contents.getJSONObject(contents.length() - 1).getJSONArray("parts")
            val inlineDataObj = userParts.getJSONObject(0).getJSONObject("inline_data")
            assertEquals("application/pdf", inlineDataObj.getString("mime_type"))
            assertArrayEquals(rawPdfBytes, Base64.decode(inlineDataObj.getString("data"), Base64.NO_WRAP))

            // 3. Verify MultimodalAssetAndDocumentEngine & ChatImportWorker refuse to UTF-8 decode binary PDFs
            val (readBytes, decodedText) = MultimodalAssetAndDocumentEngine.readBytesAndTextFromUri(app, pdfUri)
            assertArrayEquals(rawPdfBytes, readBytes)
            assertEquals("Binary PDF must not be decoded as UTF-8 string", "", decodedText)

            val importWorker = ChatImportWorker(app, memDb.chatDao())
            val importResult = runBlocking { importWorker.importChatArchive(pdfUri, targetChatId = null) }
            assertNull("ChatImportWorker must block binary PDF archive import", importResult)

            // 4. End-to-end MainViewModel.sendMessage with staged PDF: verify Room stores clean badge & Gemini receives raw bytes
            val viewModel = MainViewModel(app)
            var capturedGeminiAttachmentBytes: ByteArray? = null
            var capturedGeminiMime: String? = null
            var capturedGeminiPrompt: String? = null
            viewModel.geminiServiceOverrideForTest = object : GeminiService() {
                override suspend fun generateConversationSummary(
                    messages: List<ChatMessage>,
                    context: android.content.Context?
                ): String = "PDF Summary"

                override fun streamChatResponse(
                    context: android.content.Context?,
                    systemInstruction: String,
                    history: List<ChatMessage>,
                    userPrompt: String,
                    userAudioBytes: ByteArray?,
                    attachmentBytes: ByteArray?,
                    attachmentMimeType: String?,
                    requestAudio: Boolean,
                    onAudioChunk: ((ByteArray) -> Unit)?
                ): Flow<String> = flow {
                    if (!systemInstruction.contains("3 to 5 word", ignoreCase = true)) {
                        capturedGeminiAttachmentBytes = attachmentBytes
                        capturedGeminiMime = attachmentMimeType
                        capturedGeminiPrompt = userPrompt
                    }
                    emit("Voxbridge PDF summary complete.")
                }
            }

            val chatId = runBlocking {
                viewModel.repository.saveChat(
                    ChatSession(
                        title = "PDF Research Channel",
                        wakeWord = "Hey Voxbridge",
                        systemInstruction = "PDF analyst"
                    )
                )
            }
            viewModel.selectChat(chatId)
            composeTestRule.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()

            viewModel.stageAttachment(
                AttachmentPayload(
                    uri = pdfUri,
                    fileName = "Voxbridge.pdf",
                    mimeType = "application/pdf",
                    bytes = rawPdfBytes,
                    sizeBytes = rawPdfBytes.size.toLong()
                )
            )
            viewModel.sendMessage(chatId = chatId, text = "", triggeredByWakeWord = false)
            composeTestRule.waitForIdle()

            val deadline = System.currentTimeMillis() + 5000L
            while ((capturedGeminiMime == null || viewModel.isGenerating.value) && System.currentTimeMillis() < deadline) {
                composeTestRule.waitForIdle()
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }
            composeTestRule.waitForIdle()
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals("application/pdf", capturedGeminiMime)
            assertNotNull("Gemini must receive binary PDF bytes", capturedGeminiAttachmentBytes)
            assertArrayEquals(rawPdfBytes, capturedGeminiAttachmentBytes)
            assertEquals("Please analyze this attached PDF (Voxbridge.pdf).", capturedGeminiPrompt)

            var savedMessages = runBlocking { viewModel.messageRepository.getMessagesForChatSync(chatId) }
            val dbPersistDeadline = System.currentTimeMillis() + 2000L
            while (savedMessages.none { it.sender == "user" } && System.currentTimeMillis() < dbPersistDeadline) {
                composeTestRule.waitForIdle()
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20)
                savedMessages = runBlocking { viewModel.messageRepository.getMessagesForChatSync(chatId) }
            }
            val userTurn = savedMessages.firstOrNull { it.sender == "user" }
            assertNotNull("User PDF turn must be persisted in Room", userTurn)
            assertEquals("[Attached PDF: Voxbridge.pdf • 122 KB]", userTurn?.content)
            assertFalse("Persisted Room text must NEVER contain raw PDF bytes", userTurn!!.content.contains("%PDF-"))

            // 5. Verify clearChatHistory wipes polluted/existing Room messages cleanly
            viewModel.clearChatHistory(chatId)
            val wipeDeadline = System.currentTimeMillis() + 3000L
            while (runBlocking { viewModel.messageRepository.getMessagesForChatSync(chatId) }.isNotEmpty() &&
                System.currentTimeMillis() < wipeDeadline
            ) {
                composeTestRule.waitForIdle()
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }
            assertTrue(
                "clearChatHistory must wipe all persisted messages in the channel",
                runBlocking { viewModel.messageRepository.getMessagesForChatSync(chatId) }.isEmpty()
            )

            pdfFile.delete()
            viewModel.cleanShutdown(null)
        } finally {
            memDb.close()
        }
    }

    @Test
    fun homeScreen_clearChannelHistoryOverflowMenu_requiresConfirmationBeforeWiping() {
        val sampleChat = ChatSession(
            id = 77L,
            title = "Polluted Channel",
            wakeWord = "Hey Gemi",
            systemInstruction = "Helpful assistant"
        )
        var clearedChannelIdFromHome: Long? = null

        val homeController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            homeController.get().setContent {
                GeminiWakeTheme {
                    HomeScreen(
                        chats = listOf(sampleChat),
                        isListening = false,
                        isHandsFreeActive = false,
                        audioRmsDb = -30f,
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
                        onClearChatThread = { id -> clearedChannelIdFromHome = id }
                    )
                }
            }
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("chat_card_menu_77")
                .performScrollTo()
                .assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("chat_menu_clear_channel_history_77")
                .assertExists()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeTestRule.waitForIdle()

            // Confirmation dialog must guard before clearing
            assertNull("Must wait for user confirmation before wiping channel history", clearedChannelIdFromHome)
            composeTestRule.onNodeWithTag("home_confirm_clear_channel_history_dialog").assertIsDisplayed()
            composeTestRule.onNodeWithTag("home_confirm_clear_channel_history_button").performClick()
            composeTestRule.waitForIdle()
            assertEquals(77L, clearedChannelIdFromHome)
        } finally {
            homeController.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun chatDetailScreen_pdfBubbleBadge_clearChannelDrawer_andZeroShiftWakeWordMicGlow() {
        val sampleChat = ChatSession(
            id = 77L,
            title = "Polluted Channel",
            wakeWord = "Hey Gemi",
            systemInstruction = "Helpful assistant"
        )
        val pdfUserMessage = ChatMessage(
            id = 501L,
            chatId = 77L,
            sender = "user",
            content = "[Attached PDF: Voxbridge.pdf • 122 KB]\nSummarize section 2",
            timestamp = 1_731_000_000_000L,
            attachmentUri = "content://com.example.provider/Voxbridge.pdf",
            attachmentName = "Voxbridge.pdf",
            attachmentMimeType = "application/pdf",
            attachmentSizeBytes = 122L * 1024L
        )
        var clearedFromInChatDrawer = 0

        val chatController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            var wakeListeningActive by mutableStateOf(true)
            var sleepModeActive by mutableStateOf(false)

            chatController.get().setContent {
                GeminiWakeTheme {
                    ChatDetailScreen(
                        chat = sampleChat,
                        messages = listOf(pdfUserMessage),
                        streamingText = null,
                        isGenerating = false,
                        errorMessage = null,
                        triggerBanner = null,
                        isAutoSpeakEnabled = false,
                        isSpeaking = false,
                        bufferMetrics = BufferMetrics(),
                        hasMoreOlderMessages = false,
                        isLoadingOlder = false,
                        isHandsFreeActive = wakeListeningActive,
                        isWakeWordListening = wakeListeningActive,
                        isSleepMode = sleepModeActive,
                        onBack = {},
                        onSendMessage = {},
                        onToggleAutoSpeak = {},
                        onSpeakText = {},
                        onStopSpeaking = {},
                        onClearHistory = { clearedFromInChatDrawer++ },
                        onEditChat = {},
                        onLoadOlderMessages = {},
                        onOpenBufferBridgeDialog = {},
                        onDismissTriggerBanner = {}
                    )
                }
            }
            composeTestRule.waitForIdle()

            // Verify clean PDF badge is displayed in the user's persisted chat bubble
            composeTestRule.onNodeWithTag("message_attachment_pdf_badge", useUnmergedTree = true).assertIsDisplayed()
            composeTestRule.onNodeWithText("[Attached PDF: Voxbridge.pdf • 122 KB]", useUnmergedTree = true).assertIsDisplayed()
            composeTestRule.onNodeWithText("Summarize section 2", useUnmergedTree = true).assertIsDisplayed()

            // Verify composer mic ambient glow ring is ACTIVE when listening for wake word, and measure bounds
            val micBoundsWhenGlowing = composeTestRule.onNodeWithTag("start_voice_button").getUnclippedBoundsInRoot()
            composeTestRule.onNode(
                hasParent(hasTestTag("start_voice_button")).and(
                    SemanticsMatcher.expectValue(WakeWordAmbientGlowActiveKey, true)
                ),
                useUnmergedTree = true
            ).assertIsDisplayed()

            // Enter Sleep Mode -> ambient glow deactivates with ZERO layout bounds shift on composer mic button
            sleepModeActive = true
            composeTestRule.waitForIdle()
            val micBoundsWhenOff = composeTestRule.onNodeWithTag("start_voice_button").getUnclippedBoundsInRoot()
            composeTestRule.onNode(
                hasParent(hasTestTag("start_voice_button")).and(
                    SemanticsMatcher.expectValue(WakeWordAmbientGlowActiveKey, false)
                ),
                useUnmergedTree = true
            ).assertIsDisplayed()
            assertEquals("Mic button width must not shift", micBoundsWhenGlowing.width, micBoundsWhenOff.width)
            assertEquals("Mic button height must not shift", micBoundsWhenGlowing.height, micBoundsWhenOff.height)
            assertEquals("Mic button left bound must not shift", micBoundsWhenGlowing.left, micBoundsWhenOff.left)
            assertEquals("Mic button top bound must not shift", micBoundsWhenGlowing.top, micBoundsWhenOff.top)

            // Verify in-chat options drawer exposes "Clear Channel History"
            wakeListeningActive = false
            composeTestRule.onNodeWithTag("chat_options_drawer_toggle_button").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("chat_drawer_clear_history_button").performScrollTo()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithText("Clear Channel History", useUnmergedTree = true).assertIsDisplayed()
            composeTestRule.onNodeWithTag("chat_drawer_clear_history_button").performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, clearedFromInChatDrawer)
        } finally {
            chatController.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
