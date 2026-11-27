package com.example

import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Looper
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.input.TextFieldValue
import androidx.test.core.app.ApplicationProvider
import com.example.ai.GeminiService
import com.example.cache.BufferMetrics
import com.example.cache.ChatMemoryBufferManager
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.media.DocumentTextExtractor
import com.example.media.DocumentValidationResult
import com.example.ui.AttachmentPayload
import com.example.ui.MainViewModel
import com.example.ui.checkAndStageClipboardImage
import com.example.ui.clearAttachedImage
import com.example.ui.clearStagedAttachment
import com.example.ui.components.FloatingMovableChatInput
import com.example.ui.components.applyForcedSendImeAction
import com.example.ui.onWindowFocusChanged
import com.example.ui.screens.ChatDetailScreen
import com.example.ui.selectChat
import com.example.ui.sendMessage
import com.example.ui.stageFile
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.ClipboardHelper
import com.example.util.NetworkConnectionState
import com.example.util.SystemClipboardMonitor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class V63DocUploadClipboardAndEnterKeyTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var app: Application
    private lateinit var tempFiles: MutableList<File>

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.cacheDir.mkdirs()
        AppSettingsManager.ensureInitialized(app)
        tempFiles = mutableListOf()
        val clipboard = ClipboardHelper.resolveClipboardManager(app)
        clipboard?.clearPrimaryClip()
    }

    @After
    fun tearDown() {
        tempFiles.forEach { runCatching { it.delete() } }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun buildSampleDocxBytes(paragraphs: List<String>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("[Content_Types].xml"))
            zos.write(
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                    <Default Extension="xml" ContentType="application/xml"/>
                </Types>""".trimIndent().toByteArray(StandardCharsets.UTF_8)
            )
            zos.closeEntry()

            val bodyXml = paragraphs.joinToString("\n") { p ->
                "<w:p><w:r><w:t>${p.replace("&", "&amp;").replace("<", "&lt;")}</w:t></w:r></w:p>"
            }
            val docXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                    <w:body>$bodyXml</w:body>
                </w:document>""".trimIndent()
            zos.putNextEntry(ZipEntry("word/document.xml"))
            zos.write(docXml.toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()
        }
        return baos.toByteArray()
    }

    @Test
    fun documentExtractor_and_sanitizer_supportNonPdfFormats_withoutImageFallback() {
        val docxBytes = buildSampleDocxBytes(
            listOf("Project Atlas Spec", "Supports Galaxy Note 20 and Lenovo IdeaTab.")
        )
        val docxText = DocumentTextExtractor.extractReadableText(
            bytes = docxBytes,
            fileName = "spec.docx",
            mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        )
        assertTrue(docxText.contains("Project Atlas Spec"))
        assertTrue(docxText.contains("Lenovo IdeaTab"))

        val rtfText = DocumentTextExtractor.extractReadableText(
            bytes = "{\\rtf1\\ansi{\\fonttbl\\f0 Arial;}Hello \\b RTF\\b0  Workbench\\par Second line!}"
                .toByteArray(StandardCharsets.US_ASCII),
            fileName = "notes.rtf",
            mimeType = "application/rtf"
        )
        assertTrue(rtfText.contains("Hello RTF Workbench"))
        assertTrue(rtfText.contains("Second line!"))

        // UTF-16LE BOM decoding
        val utf16Text = "Unicode BOM test".toByteArray(StandardCharsets.UTF_16LE)
        val utf16WithBom = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + utf16Text
        val decodedBom = DocumentTextExtractor.extractReadableText(
            bytes = utf16WithBom,
            fileName = "utf16.txt",
            mimeType = "text/plain"
        )
        assertEquals("Unicode BOM test", decodedBom.trim())

        // MIME resolution must never misclassify unknown docs as image/jpeg
        val resolvedConfMime = ChatMemoryBufferManager.resolveAttachmentMimeType(
            rawMimeType = null,
            fileName = "device.conf",
            uriString = "content://docs/device.conf"
        )
        assertNotEquals("image/jpeg", resolvedConfMime)
        assertEquals("text/plain", resolvedConfMime)

        // End-to-end sanitization for .docx attachment + blank prompt
        val sanitizedDocx = ChatMemoryBufferManager.prepareSanitizedGeminiRequest(
            history = emptyList(),
            rawUserPrompt = "",
            attachmentFileName = "spec.docx",
            attachmentMimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            attachmentBytes = docxBytes
        )
        assertTrue(sanitizedDocx.inlinedDocumentAttachment)
        assertNull(sanitizedDocx.attachmentBytes)
        assertNull(sanitizedDocx.attachmentMimeType)
        assertTrue(sanitizedDocx.userPrompt.startsWith("Please read and summarize the attached document (spec.docx):\n\n"))
        assertTrue(sanitizedDocx.userPrompt.contains("Project Atlas Spec"))
    }

    @Test
    fun mainViewModel_stageFileAndImmediateSend_deliversDocxAndTxtToGeminiWithoutStalling() = runBlocking {
        val viewModel = MainViewModel(app)
        val recordedPrompts = CopyOnWriteArrayList<String>()

        viewModel.geminiServiceOverrideForTest = object : GeminiService() {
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
                if (!systemInstruction.contains("3 to 5 word", ignoreCase = true)) {
                    recordedPrompts.add(userPrompt)
                }
                return flowOf("Document received and analyzed.")
            }
        }

        val chatId = viewModel.chatRepository.saveChat(
            ChatSession(title = "Non-PDF Upload Workbench", wakeWord = "hey gemi")
        )
        viewModel.selectChat(chatId)
        delay(60)

        // 1. Stage .docx file and call sendMessage immediately without sleeping first
        val docxFile = File(app.cacheDir, "v63_test_brief.docx").also { tempFiles.add(it) }
        docxFile.writeBytes(buildSampleDocxBytes(listOf("Quarterly Diagnostic", "All 3 fixes verified.")))
        viewModel.stageFile(Uri.fromFile(docxFile), app)
        viewModel.sendMessage(chatId = chatId, text = "Summarize this docx", triggeredByWakeWord = false)

        val deadline1 = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline1 && (recordedPrompts.isEmpty() || viewModel.isGenerating.value)) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(25)
        }

        assertEquals(1, recordedPrompts.size)
        assertTrue("Expected docx text delivered to Gemini, got: ${recordedPrompts[0]}", recordedPrompts[0].contains("Quarterly Diagnostic"))
        assertTrue("Expected docx file name preserved", recordedPrompts[0].contains("v63_test_brief.docx"))
        assertNull(viewModel.errorMessage.value)

        // 2. Stage UTF-8 .csv file with empty user text and send immediately
        val csvFile = File(app.cacheDir, "metrics.csv").also { tempFiles.add(it) }
        csvFile.writeText("device,status\nSM-N981U,ok\nLenovoIdeaTabGen2,ok\n", StandardCharsets.UTF_8)
        viewModel.stageFile(Uri.fromFile(csvFile), app)
        viewModel.sendMessage(chatId = chatId, text = "", triggeredByWakeWord = false)

        val deadline2 = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline2 && (recordedPrompts.size < 2 || viewModel.isGenerating.value)) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(25)
        }

        assertEquals(2, recordedPrompts.size)
        assertTrue(recordedPrompts[1].contains("LenovoIdeaTabGen2,ok"))
        assertNull(viewModel.stagedAttachment.value)
        assertNull(viewModel.errorMessage.value)
    }

    @Test
    fun clipboardHelper_boundsOversizedText_coercesMultiItemClip_andFindsImageUri() {
        val longPayload = "A".repeat(ClipboardHelper.MAX_CLIPBOARD_CHARS + 5_000)
        assertTrue(ClipboardHelper.copyPlainText(app, "Oversized Log", longPayload))
        val readBack = ClipboardHelper.readPlainText(app)
        assertNotNull(readBack)
        assertTrue("Clipboard text should be bounded", readBack!!.length <= ClipboardHelper.MAX_CLIPBOARD_CHARS)
        assertTrue(readBack.endsWith("[truncated for clipboard]"))

        // Multi-item ClipData where item 0 is empty and item 1 holds text
        val cm = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val multiClip = ClipData(
            ClipDescription("Multi", arrayOf(ClipDescription.MIMETYPE_TEXT_PLAIN)),
            ClipData.Item("")
        )
        multiClip.addItem(ClipData.Item("Second clip item text"))
        cm.setPrimaryClip(multiClip)
        assertEquals("Second clip item text", ClipboardHelper.readPlainText(app))

        // Image URI detection
        val imageUri = Uri.parse("content://com.example.test/images/sample_screenshot.png")
        cm.setPrimaryClip(
            ClipData(
                ClipDescription("Img", arrayOf("image/png")),
                ClipData.Item(imageUri)
            )
        )
        assertEquals(imageUri, ClipboardHelper.findReadableImageUri(app))

        // Empty text returns false without wiping existing clipboard
        assertFalse(ClipboardHelper.copyPlainText(app, "Empty", ""))
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun enterKey_activatesUnfocusedChatComposer_andSendsWithoutNewlineWhenFocused() {
        val sentMessages = mutableListOf<String>()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        var activateTrigger by mutableIntStateOf(0)

        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    ChatDetailScreen(
                        chat = ChatSession(id = 99L, title = "Keyboard Test", wakeWord = "hey gemi"),
                        messages = emptyList(),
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
                        onSendMessage = { msg -> sentMessages.add(msg) },
                        onToggleAutoSpeak = {},
                        onSpeakText = {},
                        onStopSpeaking = {},
                        onClearHistory = {},
                        onEditChat = {},
                        onLoadOlderMessages = {},
                        onOpenBufferBridgeDialog = {},
                        onDismissTriggerBanner = {},
                        activateTextInputEvent = activateTrigger.toLong()
                    )
                }
            }
            composeTestRule.waitForIdle()

            val inputNode = composeTestRule.onNodeWithTag("chat_input_textfield")
            inputNode.assertIsNotFocused()

            // Simulate Enter activation signal (as dispatched by MainActivity.onKeyDown / screen key handler)
            activateTrigger += 1
            composeTestRule.waitForIdle()
            inputNode.assertIsFocused()
            assertTrue("Activating empty box with Enter must not send", sentMessages.isEmpty())

            // Shift+Enter inserts newline or does not submit
            inputNode.performTextInput("Hello workbench")
            inputNode.performKeyInput {
                withKeyDown(Key.ShiftLeft) {
                    pressKey(Key.Enter)
                }
            }
            composeTestRule.waitForIdle()
            assertTrue("Shift+Enter must not submit message", sentMessages.isEmpty())

            // Plain Enter submits cleanly
            inputNode.performKeyInput {
                pressKey(Key.Enter)
            }
            composeTestRule.waitForIdle()
            assertEquals(listOf("Hello workbench"), sentMessages.map { it.trimEnd('\n') })
            assertEquals("Expected exact trimmed payload without duplicate send", 1, sentMessages.size)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun softKeyboardImeActionSend_and_editorInfoNormalization_submitWithoutManualButtonClick() {
        // 1. Verify EditorInfo normalization clears IME_FLAG_NO_ENTER_ACTION and enforces IME_ACTION_SEND
        val editorInfo = EditorInfo().apply {
            imeOptions = EditorInfo.IME_FLAG_NO_ENTER_ACTION or EditorInfo.IME_ACTION_NONE
        }
        applyForcedSendImeAction(editorInfo)
        assertEquals(0, editorInfo.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION)
        assertEquals(EditorInfo.IME_ACTION_SEND, editorInfo.imeOptions and EditorInfo.IME_MASK_ACTION)

        // 2. Verify soft keyboard performImeAction() submits directly on docked ChatDetailScreen composer
        val sentMessages = mutableListOf<String>()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    ChatDetailScreen(
                        chat = ChatSession(id = 101L, title = "IME Send Test", wakeWord = "hey gemi"),
                        messages = emptyList(),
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
                        onSendMessage = { msg -> sentMessages.add(msg) },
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

            val inputNode = composeTestRule.onNodeWithTag("chat_input_textfield")
            inputNode.performClick()
            composeTestRule.waitForIdle()
            inputNode.performTextInput("Send via soft IME")
            inputNode.performImeAction()
            composeTestRule.waitForIdle()

            assertEquals(listOf("Send via soft IME"), sentMessages)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun floatingMovableChatInput_imeSend_and_shiftEnterVsEnter_behaveCorrectly() {
        val sentMessages = mutableListOf<String>()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                var inputValue by androidx.compose.runtime.remember { mutableStateOf(TextFieldValue("")) }
                GeminiWakeTheme {
                    FloatingMovableChatInput(
                        inputText = inputValue,
                        onInputChange = { inputValue = it },
                        onSend = {
                            if (inputValue.text.isNotBlank()) {
                                sentMessages.add(inputValue.text)
                                inputValue = TextFieldValue("")
                            }
                        },
                        isGenerating = false,
                        isSending = false,
                        isCollapsedToDot = false,
                        onToggleCollapseToDot = {},
                        onDockToBottomBar = {},
                        offsetX = 0f,
                        offsetY = 0f,
                        onDragDelta = { _, _ -> },
                        accentColor = Color(0xFF4285F4),
                        networkState = NetworkConnectionState.ONLINE_WIFI
                    )
                }
            }
            composeTestRule.waitForIdle()

            val floatingInput = composeTestRule.onNodeWithTag("floating_chat_input_textfield")
            floatingInput.performClick()
            composeTestRule.waitForIdle()
            floatingInput.performTextInput("Floating line 1")
            floatingInput.performKeyInput {
                withKeyDown(Key.ShiftLeft) {
                    pressKey(Key.Enter)
                }
            }
            composeTestRule.waitForIdle()
            assertTrue("Shift+Enter in floating composer must not send", sentMessages.isEmpty())

            floatingInput.performImeAction()
            composeTestRule.waitForIdle()
            assertEquals(1, sentMessages.size)
            assertTrue(sentMessages[0].contains("Floating line 1"))

            floatingInput.performTextInput("Floating enter send")
            floatingInput.performKeyInput {
                pressKey(Key.Enter)
            }
            composeTestRule.waitForIdle()
            assertEquals(2, sentMessages.size)
            assertEquals("Floating enter send", sentMessages[1].trimEnd('\n'))
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun systemClipboardMonitor_tracksListenerEvents_focusResumeSync_and_respectsImageDismissal() {
        val cm = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val monitor = SystemClipboardMonitor(app)
        try {
            monitor.startListening()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertTrue(monitor.isListening.value)

            // 1. PrimaryClipChangedListener fires immediately when system clipboard changes
            cm.setPrimaryClip(ClipData.newPlainText("Work", "Galaxy Note 20 clipboard payload"))
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val textSnap = monitor.snapshot.value
            assertNotNull(textSnap)
            assertEquals("Galaxy Note 20 clipboard payload", textSnap?.plainText)

            // 2. Focus / resume sync updates sourceReason & latest snapshot reliably
            cm.setPrimaryClip(ClipData.newPlainText("IdeaTab", "Lenovo split-screen sync"))
            val synced = monitor.syncNow("window_focus_gained")
            assertEquals("Lenovo split-screen sync", synced?.plainText)
            assertEquals("window_focus_gained", monitor.lastSyncReason.value)
        } finally {
            monitor.stopListening()
        }

        // 3. ViewModel image auto-staging respects dismiss tracking across focus/resume,
        //    while manual button press overrides suppression and new clipboard images re-arm.
        val viewModel = MainViewModel(app)
        val imgFile1 = File(app.cacheDir, "clip_img_1.png").also { tempFiles.add(it) }
        imgFile1.writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        val uri1 = Uri.fromFile(imgFile1)
        cm.setPrimaryClip(ClipData(ClipDescription("Clip1", arrayOf("image/png")), ClipData.Item(uri1)))
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        viewModel.onAppResumed()
        viewModel.onWindowFocusChanged(true)
        assertTrue(viewModel.checkAndStageClipboardImage(app, forceFromUserAction = false))
        assertEquals(uri1, viewModel.attachedImageUri.value)

        // Dismiss the auto-staged image -> auto focus-resume must NOT endlessly re-stage it
        viewModel.clearAttachedImage()
        assertNull(viewModel.attachedImageUri.value)
        assertFalse(viewModel.checkAndStageClipboardImage(app, forceFromUserAction = false))
        assertNull(viewModel.attachedImageUri.value)

        // Manual "Paste image" tap overrides dismiss tracking
        assertTrue(viewModel.checkAndStageClipboardImage(app, forceFromUserAction = true))
        assertEquals(uri1, viewModel.attachedImageUri.value)

        // New image clip re-arms auto-staging automatically
        viewModel.clearAttachedImage()
        val imgFile2 = File(app.cacheDir, "clip_img_2.png").also { tempFiles.add(it) }
        imgFile2.writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        val uri2 = Uri.fromFile(imgFile2)
        cm.setPrimaryClip(ClipData(ClipDescription("Clip2", arrayOf("image/png")), ClipData.Item(uri2)))
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertTrue(viewModel.checkAndStageClipboardImage(app, forceFromUserAction = false))
        assertEquals(uri2, viewModel.attachedImageUri.value)
    }

    @Test
    fun nonPdfValidation_rejectsUnsupportedOrDisguisedFilesEarly_andPreventsGhostMessages() = runBlocking {
        // 1. Early metadata checks reject disallowed binaries and oversized non-PDF documents
        val zipMetaCheck = DocumentTextExtractor.validateMetadataEarly(
            fileName = "archive.zip",
            mimeType = "application/zip",
            reportedSizeBytes = 1024L
        )
        assertTrue(zipMetaCheck is DocumentValidationResult.Rejected)

        val xlsxMetaCheck = DocumentTextExtractor.validateMetadataEarly(
            fileName = "budget.xlsx",
            mimeType = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            reportedSizeBytes = 2048L
        )
        assertTrue(xlsxMetaCheck is DocumentValidationResult.Rejected)

        val oversizedTxtCheck = DocumentTextExtractor.validateMetadataEarly(
            fileName = "huge_log.txt",
            mimeType = "text/plain",
            reportedSizeBytes = DocumentTextExtractor.MAX_NON_PDF_DOCUMENT_BYTES + 1L
        )
        assertTrue(oversizedTxtCheck is DocumentValidationResult.Rejected)

        // 2. Header magic validation blocks disguised ZIP/ELF bytes while permitting real PDF and DOCX
        val disguisedZipHeader = byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 0x03, 0x04, 0x14, 0x00)
        assertTrue(
            DocumentTextExtractor.validateHeaderBytes(
                headerBytes = disguisedZipHeader,
                fileName = "notes.txt",
                mimeType = "text/plain"
            ) is DocumentValidationResult.Rejected
        )
        assertTrue(
            DocumentTextExtractor.validateHeaderBytes(
                headerBytes = disguisedZipHeader,
                fileName = "spec.docx",
                mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            ) is DocumentValidationResult.Valid
        )

        // 3. Disguised .xlsx renamed to .docx (contains xl/workbook.xml, no word/document.xml) returns blank safely
        val fakeDocxBaos = ByteArrayOutputStream()
        ZipOutputStream(fakeDocxBaos).use { zos ->
            zos.putNextEntry(ZipEntry("xl/workbook.xml"))
            zos.write("<workbook/>".toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()
        }
        val disguisedDocxText = DocumentTextExtractor.extractReadableText(
            bytes = fakeDocxBaos.toByteArray(),
            fileName = "renamed_sheet.docx",
            mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        )
        assertTrue(disguisedDocxText.isBlank())

        // 4. End-to-end MainViewModel.stageFile rejects disguised binary without stalling, surfaces
        //    attachmentStagingError, and sendMessage aborts cleanly without creating a ghost chat turn.
        val viewModel = MainViewModel(app)
        val geminiCalls = mutableListOf<String>()
        viewModel.geminiServiceOverrideForTest = object : GeminiService() {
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
                geminiCalls.add(userPrompt)
                return flowOf("Should not be called")
            }
        }

        val chatId = viewModel.chatRepository.saveChat(
            ChatSession(title = "Invalid Doc Guard", wakeWord = "hey gemi")
        )
        viewModel.selectChat(chatId)
        delay(60)

        val disguisedFile = File(app.cacheDir, "corrupted_renamed.txt").also { tempFiles.add(it) }
        disguisedFile.writeBytes(fakeDocxBaos.toByteArray())

        viewModel.stageFile(Uri.fromFile(disguisedFile), app)
        viewModel.sendMessage(chatId = chatId, text = "Draft preserved", triggeredByWakeWord = false)

        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline && viewModel.isStagingAttachment.value) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(25)
        }
        delay(80)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertFalse("Staging spinner must not stall after rejection", viewModel.isStagingAttachment.value)
        assertNotNull("Expected clear attachmentStagingError", viewModel.attachmentStagingError.value)
        assertNull("Staged attachment must remain null", viewModel.stagedAttachment.value)
        assertTrue("Gemini must not be invoked for rejected attachment", geminiCalls.isEmpty())
        assertTrue("No ghost user message should be persisted", viewModel.rawCurrentMessages.value.isEmpty())
        assertTrue(viewModel.chatRepository.getMessagesForChatSync(chatId).isEmpty())
        assertEquals("Draft preserved", viewModel.pendingComposerPrefillText.value)
    }

    @Test
    fun chatDetailScreen_rendersAndDismissesAttachmentStagingErrorBanner() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        var currentError by mutableStateOf<String?>("Unsupported file format (budget.xlsx).")
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    ChatDetailScreen(
                        chat = ChatSession(id = 102L, title = "Error Banner Test", wakeWord = "hey gemi"),
                        messages = emptyList(),
                        streamingText = null,
                        isGenerating = false,
                        errorMessage = null,
                        triggerBanner = null,
                        isAutoSpeakEnabled = false,
                        isSpeaking = false,
                        bufferMetrics = BufferMetrics(),
                        hasMoreOlderMessages = false,
                        isLoadingOlder = false,
                        attachmentStagingError = currentError,
                        onDismissAttachmentStagingError = { currentError = null },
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
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("attachment_staging_error_banner").assertIsDisplayed()
            composeTestRule.onNodeWithText("Unsupported file format (budget.xlsx).").assertIsDisplayed()
            composeTestRule.onNodeWithTag("dismiss_attachment_error_button").performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("attachment_staging_error_banner").assertDoesNotExist()
            assertNull(currentError)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
