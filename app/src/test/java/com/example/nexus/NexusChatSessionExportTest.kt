package com.example.nexus

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.runtime.snapshots.Snapshot
import androidx.core.content.IntentCompat
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.nexus.engine.BatchRenameConvention
import com.example.nexus.engine.BatchRenamePreviewItem
import com.example.nexus.engine.BulkChatZipExporter
import com.example.nexus.engine.ChatExportFormat
import com.example.nexus.engine.ChatSessionTranscriptExporter
import com.example.nexus.engine.IntelligentExportFileNamer
import com.example.nexus.engine.MultiFormatAndCryptoEngine
import com.example.nexus.engine.PdfDocumentMetadata
import com.example.nexus.engine.PdfFontStyle
import com.example.nexus.engine.PdfMetadataEngine
import com.example.nexus.engine.PdfPreviewRenderer
import com.example.nexus.engine.RecentExportsBatchRenamer
import com.example.nexus.ui.ChatExportSuccessEvent
import com.example.nexus.ui.LightweightPdfPreviewModal
import com.example.nexus.ui.NexusChatExportDialog
import com.example.nexus.ui.NexusOverlayPosture
import com.example.nexus.ui.NexusWorkspaceOverlay
import com.example.nexus.ui.NexusWorkspaceTab
import com.example.nexus.ui.NexusWorkspaceViewModel
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.workspace.GoogleWorkspaceClient
import org.json.JSONObject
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
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.TimeZone
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class NexusChatSessionExportTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context
    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app
        GoogleWorkspaceClient.testOverrideClient = null
        AppSettingsManager.ensureInitialized(context)
        AppSettingsManager.setNexusTabVisible(context, true)
        context.getSharedPreferences(AppSettingsManager.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove("nexus_recent_chat_exports_v1")
            .remove("nexus_export_pdf_font_style_v1")
            .remove("nexus_export_auto_upload_drive_v1")
            .remove("nexus_export_gemi_drive_folder_id_v1")
            .commit()
    }

    @After
    fun tearDown() {
        GoogleWorkspaceClient.testOverrideClient = null
    }

    private fun sampleChat(): ChatSession = ChatSession(
        id = 42L,
        title = "Note 20 Architecture Review",
        wakeWord = "hey gemini",
        createdAt = 1_764_260_000_000L,
        lastUpdatedAt = 1_764_261_000_000L
    )

    private fun sampleMessages(): List<ChatMessage> = listOf(
        ChatMessage(
            id = 2L,
            chatId = 42L,
            sender = "gemini",
            content = "Sure! Here is a concise breakdown of the export pipeline.",
            timestamp = 1_764_260_120_000L
        ),
        ChatMessage(
            id = 1L,
            chatId = 42L,
            sender = "user",
            content = "Can you summarize the Nexus export requirements?",
            timestamp = 1_764_260_060_000L
        ),
        ChatMessage(
            id = 3L,
            chatId = 42L,
            sender = "user",
            content = "[audio placeholder]",
            timestamp = 1_764_260_150_000L
        ),
        ChatMessage(
            id = 4L,
            chatId = 42L,
            sender = "gemini",
            content = "This deleted turn should never appear.",
            timestamp = 1_764_260_180_000L,
            isDeleted = true
        )
    )

    @Test
    fun intelligentExportFileNamer_prefixesTimestampAndTopicDerivedFromFirstFewMessages() {
        val fixedUtcMs = 1_764_261_500_000L // 2025-11-27 16:38:20 UTC
        val utc = TimeZone.getTimeZone("UTC")

        val sampleResult = IntelligentExportFileNamer.buildChatExportNamingResult(
            chatTitle = "Arbitrary Title",
            messages = sampleMessages(),
            format = ChatExportFormat.PDF,
            timestampMs = fixedUtcMs,
            timeZone = utc
        )
        assertEquals("2025-11-27_16-38-20", sampleResult.timestampPrefix)
        assertTrue(sampleResult.usedMessageTopic)
        assertEquals("Summarize Nexus Export Requirements", sampleResult.topicSummary)
        assertEquals("2025-11-27_16-38-20_Summarize_Nexus_Export_Requirements.pdf", sampleResult.fileName)

        val txtName = ChatSessionTranscriptExporter.buildSuggestedExportFileName(
            chatTitle = "Arbitrary Title",
            format = ChatExportFormat.PLAIN_TEXT,
            timestampMs = fixedUtcMs,
            timeZone = utc,
            messages = sampleMessages()
        )
        assertEquals("2025-11-27_16-38-20_Summarize_Nexus_Export_Requirements.txt", txtName)

        // Multi-turn early messages: skips opening greeting and derives topic from first few turns
        val multiTurnMessages = listOf(
            ChatMessage(id = 10L, chatId = 1L, sender = "user", content = "Hey Gemi!", timestamp = 1_000L),
            ChatMessage(id = 11L, chatId = 1L, sender = "gemini", content = "Hello! How can I help today?", timestamp = 2_000L),
            ChatMessage(id = 12L, chatId = 1L, sender = "user", content = "Could you please debug the Bluetooth GATT calibration timeout?", timestamp = 3_000L),
            ChatMessage(id = 13L, chatId = 1L, sender = "gemini", content = "Let's inspect the GATT callback queue.", timestamp = 4_000L)
        )
        val multiTurnResult = IntelligentExportFileNamer.buildChatExportNamingResult(
            chatTitle = "New Chat",
            messages = multiTurnMessages,
            format = ChatExportFormat.PDF,
            timestampMs = fixedUtcMs,
            timeZone = utc
        )
        assertTrue(multiTurnResult.fileName.startsWith("2025-11-27_16-38-20_"))
        assertTrue(multiTurnResult.fileName.contains("Bluetooth_GATT", ignoreCase = false))
        assertTrue(multiTurnResult.fileName.endsWith(".pdf"))

        // Empty / non-topic fallback uses sanitized title or Gemi_Chat with timestamp prefix
        val fallbackWithTitle = ChatSessionTranscriptExporter.buildSuggestedExportFileName(
            chatTitle = "Quarterly Budget Audit!",
            format = ChatExportFormat.PDF,
            timestampMs = fixedUtcMs,
            timeZone = utc,
            messages = emptyList()
        )
        assertEquals("2025-11-27_16-38-20_Quarterly_Budget_Audit.pdf", fallbackWithTitle)

        val fallbackEmpty = ChatSessionTranscriptExporter.buildSuggestedExportFileName(
            chatTitle = null,
            format = ChatExportFormat.PLAIN_TEXT,
            timestampMs = fixedUtcMs,
            timeZone = utc,
            messages = emptyList()
        )
        assertEquals("2025-11-27_16-38-20_Gemi_Chat.txt", fallbackEmpty)

        val workspaceFileName = IntelligentExportFileNamer.buildWorkspaceExportFileName(
            title = "architecture_notes.md",
            bodyContent = "Offline workspace notes",
            extension = "pdf",
            timestampMs = fixedUtcMs,
            timeZone = utc
        )
        assertEquals("2025-11-27_16-38-20_Architecture_Notes.pdf", workspaceFileName)
    }

    @Test
    fun buildPreviewModel_exposesMetadataTimestampsAndFilteredTurns() {
        val preview = ChatSessionTranscriptExporter.buildPreviewModel(
            chat = sampleChat(),
            messages = sampleMessages(),
            exportedAtMs = 1_764_261_500_000L,
            timeZone = TimeZone.getTimeZone("UTC")
        )

        assertEquals("Note 20 Architecture Review", preview.title)
        assertEquals(2, preview.messageCount)
        assertEquals("hey gemini", preview.wakeWord)
        assertNotNull(preview.createdLabel)
        assertTrue(preview.exportedLabel.contains("2025-11-27"))
        assertEquals("You", preview.turns[0].senderLabel)
        assertEquals("Gemini", preview.turns[1].senderLabel)
        assertTrue(preview.plainTextPreview.contains(preview.turns[0].formattedTimestamp))
    }

    @Test
    fun formatChatToPlainText_includesHeaderMetadataChronologicalTurnsAndFiltersDeletedOrPlaceholders() {
        val txt = ChatSessionTranscriptExporter.formatChatToPlainText(
            chat = sampleChat(),
            messages = sampleMessages(),
            exportedAtMs = 1_764_261_500_000L,
            timeZone = TimeZone.getTimeZone("UTC")
        )

        assertTrue(txt.contains("Note 20 Architecture Review"))
        assertTrue(txt.contains("Messages: 2"))
        assertTrue(txt.contains("Wake Phrase: hey gemini"))
        assertTrue(txt.contains("You:"))
        assertTrue(txt.contains("Gemini:"))
        assertTrue(txt.contains("Can you summarize the Nexus export requirements?"))
        assertTrue(txt.contains("Sure! Here is a concise breakdown of the export pipeline."))
        assertFalse(txt.contains("[audio placeholder]"))
        assertFalse(txt.contains("This deleted turn should never appear."))

        val userIdx = txt.indexOf("You:")
        val geminiIdx = txt.indexOf("Gemini:")
        assertTrue("Chronological ordering must place earlier user turn first", userIdx in 0 until geminiIdx)
    }

    @Test
    fun formatChatToPaginatedA4PdfBytes_generatesValidMultiPagePdfWithWordBoundaryWrapping() {
        val longTurns = (1..45).map { idx ->
            ChatMessage(
                id = idx.toLong(),
                chatId = 42L,
                sender = if (idx % 2 == 1) "user" else "gemini",
                content = "Turn $idx discusses synchronized offline-first storage and readable typography across mobile and tablet layouts.",
                timestamp = 1_764_260_000_000L + (idx * 60_000L)
            )
        }

        val pdfBytes = ChatSessionTranscriptExporter.formatChatToPaginatedA4PdfBytes(
            chat = sampleChat(),
            messages = longTurns,
            exportedAtMs = 1_764_263_000_000L,
            timeZone = TimeZone.getTimeZone("UTC")
        )

        assertTrue(pdfBytes.isNotEmpty())
        val raw = String(pdfBytes, StandardCharsets.ISO_8859_1)
        assertTrue("Must start with %PDF- header", raw.startsWith("%PDF-"))
        assertTrue("Must include chat title", raw.contains("Note 20 Architecture Review"))
        assertTrue("Must paginate long chat into multiple pages", raw.contains("Page 2 of"))
        assertTrue("Must include speaker headers", raw.contains("You") && raw.contains("Gemini"))
    }

    @Test
    fun writeTempChatExportFile_andCreateShareIntent_buildsMatchingMimeAndPermissions() {
        val tempDir = File(context.cacheDir, "test_chat_exports_${System.nanoTime()}")
        try {
            val txtFile = ChatSessionTranscriptExporter.writeTempChatExportFile(
                context = context,
                chat = sampleChat(),
                messages = sampleMessages(),
                format = ChatExportFormat.PLAIN_TEXT,
                outputDir = tempDir,
                exportedAtMs = 1_764_261_500_000L
            )
            assertTrue(txtFile.exists())
            assertTrue(txtFile.name.endsWith(".txt"))
            assertTrue(txtFile.readText().contains("Note 20 Architecture Review"))

            val shareIntent = ChatSessionTranscriptExporter.createShareChatExportIntent(
                context = context,
                exportedFile = txtFile,
                format = ChatExportFormat.PLAIN_TEXT,
                chatTitle = sampleChat().title
            )
            assertEquals(Intent.ACTION_CHOOSER, shareIntent.action)
            val inner = IntentCompat.getParcelableExtra(shareIntent, Intent.EXTRA_INTENT, Intent::class.java)
            assertNotNull(inner)
            assertEquals(Intent.ACTION_SEND, inner!!.action)
            assertEquals("text/plain", inner.type)
            assertTrue((inner.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
            val sharedText = inner.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            assertTrue(
                "Plain text share intent must include generated transcript text",
                sharedText.contains("Can you summarize the Nexus export requirements?")
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun recordRecentExport_retainsLast5FilesAndPrunesOlderExports() {
        val recentDir = File(context.filesDir, "recent_chat_exports_test_${System.nanoTime()}")
        try {
            val prefs = context.getSharedPreferences(AppSettingsManager.PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().remove("nexus_recent_chat_exports_v1").commit()

            var latestList: List<ChatSessionTranscriptExporter.RecentChatExportEntry> = emptyList()
            for (i in 1..7) {
                val format = if (i % 2 == 0) ChatExportFormat.PDF else ChatExportFormat.PLAIN_TEXT
                val name = "Gemi_Chat_2026-11-27_13-00-0$i.${format.extension}"
                latestList = ChatSessionTranscriptExporter.recordRecentExport(
                    context = context,
                    chatTitle = "Session #$i",
                    format = format,
                    fileName = name,
                    messageCount = i * 2,
                    bytes = "Payload $i".toByteArray(StandardCharsets.UTF_8),
                    exportedAtMs = 1_764_261_500_000L + (i * 1000L),
                    storageDir = recentDir
                )
            }

            assertEquals(5, latestList.size)
            assertEquals("Session #7", latestList.first().chatTitle)
            assertEquals("Session #3", latestList.last().chatTitle)

            val loaded = ChatSessionTranscriptExporter.loadRecentExports(context)
            assertEquals(5, loaded.size)
            assertEquals(latestList.map { it.fileName }, loaded.map { it.fileName })

            val readBack = ChatSessionTranscriptExporter.readRecentExportBytes(loaded.first())
            assertNotNull(readBack)
            assertEquals("Payload 7", String(readBack!!, StandardCharsets.UTF_8))

            val viewIntent = ChatSessionTranscriptExporter.createViewRecentExportIntent(context, loaded.first())
            assertNotNull(viewIntent)
            assertEquals(Intent.ACTION_VIEW, viewIntent!!.action)
        } finally {
            context.getSharedPreferences(AppSettingsManager.PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove("nexus_recent_chat_exports_v1")
                .commit()
            recentDir.deleteRecursively()
        }
    }

    @Test
    fun nexusWorkspaceOverlay_headerAndFilesButtonsOpenDialogAndTriggerTxtShareOnCompactNote20() {
        val viewModel = NexusWorkspaceViewModel(app)
        viewModel.setPosture(NexusOverlayPosture.SWIPE_SHEET_HALF)
        viewModel.selectTab(NexusWorkspaceTab.FILES)

        var capturedShareIntent: Intent? = null

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            activityController.get().setContent {
                GeminiWakeTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        NexusWorkspaceOverlay(
                            nexusViewModel = viewModel,
                            speechCoordinator = null,
                            activeChatSessionOverride = sampleChat(),
                            activeChatMessagesOverride = sampleMessages(),
                            onShareIntentOverride = { intent -> capturedShareIntent = intent }
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            // 1. Open from Nexus Header Bar
            composeTestRule.onNodeWithTag("nexus_header_export_chat_button").assertIsDisplayed().performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("nexus_chat_export_dialog").assertIsDisplayed()
            composeTestRule.onAllNodesWithText("Note 20 Architecture Review")[0].assertIsDisplayed()
            composeTestRule.onNodeWithTag("nexus_chat_export_save_button").assertIsEnabled()
            composeTestRule.onNodeWithTag("nexus_chat_export_share_button").assertIsEnabled()

            // Switch format to Plain Text (.txt) and trigger Share
            composeTestRule.onNodeWithTag("nexus_chat_export_format_txt").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("nexus_chat_export_share_button").performClick()

            val deadline = System.currentTimeMillis() + 5_000L
            while (capturedShareIntent == null && System.currentTimeMillis() < deadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }
            composeTestRule.waitForIdle()

            assertNotNull("Share intent should have been dispatched", capturedShareIntent)
            val innerIntent = IntentCompat.getParcelableExtra(
                capturedShareIntent!!,
                Intent.EXTRA_INTENT,
                Intent::class.java
            )
            assertNotNull(innerIntent)
            assertEquals("text/plain", innerIntent!!.type)

            // 2. Also verify opening from Files tab button
            composeTestRule.onNodeWithTag("nexus_files_export_chat_button").assertIsDisplayed().performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("nexus_chat_export_dialog").assertIsDisplayed()
        } finally {
            runCatching { activityController.pause().stop().destroy() }
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w1280dp-h800dp-xhdpi")
    fun nexusWorkspaceOverlay_emptyChatDisablesActionsOnExpandedLenovoTabletFloatingDeck() {
        val viewModel = NexusWorkspaceViewModel(app)
        viewModel.setPosture(NexusOverlayPosture.FLOATING_WINDOW)

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            activityController.get().setContent {
                GeminiWakeTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        NexusWorkspaceOverlay(
                            nexusViewModel = viewModel,
                            speechCoordinator = null,
                            activeChatSessionOverride = sampleChat(),
                            activeChatMessagesOverride = emptyList()
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("nexus_header_export_chat_button").assertIsDisplayed().performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("nexus_chat_export_empty_notice").assertIsDisplayed()
            composeTestRule.onNodeWithTag("nexus_chat_export_save_button").assertIsNotEnabled()
            composeTestRule.onNodeWithTag("nexus_chat_export_share_button").assertIsNotEnabled()
        } finally {
            runCatching { activityController.pause().stop().destroy() }
        }
    }

    @Test
    fun nexusChatExportDialog_displaysFormatToggleScrollablePreviewAndPdfProgressSpinnerOnNote20() {
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        var currentFormat by mutableStateOf(ChatExportFormat.PDF)
        var exportingState by mutableStateOf(false)
        try {
            activityController.get().setContent {
                GeminiWakeTheme {
                    NexusChatExportDialog(
                        chat = sampleChat(),
                        messages = sampleMessages(),
                        isUsingFallbackChat = false,
                        selectedFormat = currentFormat,
                        isExporting = exportingState,
                        onSelectFormat = { currentFormat = it },
                        onSaveToDevice = {},
                        onShareFile = {},
                        onDismiss = {}
                    )
                }
            }
            composeTestRule.waitForIdle()

            // Verify radio-button options ('Formatted PDF' and 'Plain Text (.txt)')
            composeTestRule.onNodeWithTag("nexus_chat_export_format_toggle").assertIsDisplayed()
            composeTestRule.onNodeWithText("Formatted PDF").assertIsDisplayed()
            composeTestRule.onNodeWithText("Plain Text (.txt)").assertIsDisplayed()
            composeTestRule.onNodeWithTag("nexus_chat_export_format_pdf").assertIsSelected()

            // Verify intelligent topic summary and timestamp-prefixed filename preview
            composeTestRule.onNodeWithTag("nexus_chat_export_topic_summary")
                .assertIsDisplayed()
                .assertTextContains("Topic: Summarize Nexus Export Requirements", substring = true)
            composeTestRule.onNodeWithTag("nexus_chat_export_filename_preview")
                .assertIsDisplayed()
                .assertTextContains("_Summarize_Nexus_Export_Requirements.pdf", substring = true)

            // Verify scrollable preview window renders metadata, timestamps, and messages
            composeTestRule.onNodeWithTag("nexus_chat_export_preview_window").assertIsDisplayed()
            composeTestRule.onNodeWithText("Can you summarize the Nexus export requirements?", substring = true)
                .performScrollTo()
                .assertIsDisplayed()

            // Verify Preview PDF button is displayed when Formatted PDF is selected
            composeTestRule.onNodeWithTag("nexus_chat_export_preview_pdf_button")
                .performScrollTo()
                .assertIsDisplayed()
                .assertIsEnabled()

            // Toggle to Plain Text (.txt) via RadioButton row
            composeTestRule.onNodeWithTag("nexus_chat_export_format_txt")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("nexus_chat_export_format_txt").assertIsSelected()
            composeTestRule.onNodeWithTag("nexus_chat_export_filename_preview")
                .assertTextContains("_Summarize_Nexus_Export_Requirements.txt", substring = true)

            // Switch back to PDF and verify progress bar + percentage status indicator
            composeTestRule.onNodeWithTag("nexus_chat_export_format_pdf")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()

            // Pause autoAdvance before activating infinite progress indicator animations
            composeTestRule.mainClock.autoAdvance = false
            Snapshot.withMutableSnapshot {
                exportingState = true
            }
            repeat(5) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                composeTestRule.mainClock.advanceTimeBy(48L)
                Shadows.shadowOf(Looper.getMainLooper()).idle()
            }

            composeTestRule.onNodeWithTag("nexus_chat_export_progress_indicator")
                .assertIsDisplayed()
            composeTestRule.onNodeWithTag("nexus_chat_export_progress_bar")
                .assertIsDisplayed()
            composeTestRule.onNodeWithTag("nexus_chat_export_save_button").assertIsNotEnabled()
            composeTestRule.onNodeWithTag("nexus_chat_export_share_button").assertIsNotEnabled()
            composeTestRule.onNodeWithTag("nexus_chat_export_preview_pdf_button").assertIsNotEnabled()
        } finally {
            composeTestRule.mainClock.autoAdvance = true
            runCatching { activityController.pause().stop().destroy() }
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w1280dp-h800dp-xhdpi")
    fun nexusWorkspaceOverlay_headerAndFilesTabFormatTogglePreviewAndPdfExportSucceedOnLenovoTablet() {
        val viewModel = NexusWorkspaceViewModel(app)
        viewModel.setPosture(NexusOverlayPosture.FLOATING_WINDOW)
        viewModel.selectTab(NexusWorkspaceTab.FILES)

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            activityController.get().setContent {
                GeminiWakeTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        NexusWorkspaceOverlay(
                            nexusViewModel = viewModel,
                            speechCoordinator = null,
                            activeChatSessionOverride = sampleChat(),
                            activeChatMessagesOverride = sampleMessages()
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            // Verify Nexus Workspace PDF progress bar appears when PDF generation is active
            composeTestRule.mainClock.autoAdvance = false
            viewModel.setPdfGenerationInProgressForTest(true, "Generating Formatted PDF (note.pdf)…")
            composeTestRule.mainClock.advanceTimeBy(300L)
            composeTestRule.onNodeWithTag("nexus_workspace_pdf_progress_banner").assertIsDisplayed()
            composeTestRule.onNodeWithTag("nexus_workspace_pdf_progress_bar").assertIsDisplayed()
            composeTestRule.onNodeWithTag("nexus_export_pdf_button").assertIsNotEnabled()

            viewModel.setPdfGenerationInProgressForTest(false, null)
            composeTestRule.mainClock.advanceTimeBy(300L)
            composeTestRule.mainClock.autoAdvance = true
            composeTestRule.waitForIdle()

            // Open from Files tab
            composeTestRule.onNodeWithTag("nexus_files_export_chat_button").assertIsDisplayed().performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("nexus_chat_export_dialog").assertIsDisplayed()
            composeTestRule.onNodeWithTag("nexus_chat_export_format_toggle").assertIsDisplayed()
            composeTestRule.onNodeWithTag("nexus_chat_export_preview_window").assertIsDisplayed()
            composeTestRule.onNodeWithText("Wake Phrase: hey gemini", substring = true).assertIsDisplayed()

            // Toggle to Plain Text (.txt) then back to Formatted PDF
            composeTestRule.onNodeWithTag("nexus_chat_export_format_txt").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("nexus_chat_export_format_txt").assertIsSelected()
            composeTestRule.onNodeWithTag("nexus_chat_export_format_pdf").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("nexus_chat_export_format_pdf").assertIsSelected()
        } finally {
            composeTestRule.mainClock.autoAdvance = true
            runCatching { activityController.pause().stop().destroy() }
        }
    }

    @Test
    fun nexusChatExportDialog_recentExportsListShowsUpTo5ItemsAndTriggersRedownloadShareAndOpen() {
        val recentDir = File(context.cacheDir, "recent_ui_test_${System.nanoTime()}")
        recentDir.mkdirs()
        try {
            val entries = (1..5).map { idx ->
                val format = if (idx % 2 == 1) ChatExportFormat.PDF else ChatExportFormat.PLAIN_TEXT
                val f = File(recentDir, "Gemi_Chat_2026-11-27_13-05-0$idx.${format.extension}")
                f.writeText("Sample export #$idx")
                ChatSessionTranscriptExporter.RecentChatExportEntry(
                    id = "rec_$idx",
                    fileName = f.name,
                    chatTitle = "Workspace Chat $idx",
                    format = format,
                    messageCount = idx + 3,
                    byteSize = f.length(),
                    exportedAtMs = 1_764_261_500_000L + (idx * 60_000L),
                    filePath = f.absolutePath
                )
            }

            var redownloadedId: String? = null
            var sharedId: String? = null
            var openedId: String? = null

            val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            try {
                activityController.get().setContent {
                    GeminiWakeTheme {
                        NexusChatExportDialog(
                            chat = sampleChat(),
                            messages = sampleMessages(),
                            isUsingFallbackChat = false,
                            selectedFormat = ChatExportFormat.PDF,
                            isExporting = false,
                            onSelectFormat = {},
                            onSaveToDevice = {},
                            onShareFile = {},
                            onDismiss = {},
                            recentExports = entries,
                            onRedownloadRecentExport = { redownloadedId = it.id },
                            onShareRecentExport = { sharedId = it.id },
                            onOpenRecentExport = { openedId = it.id }
                        )
                    }
                }
                composeTestRule.waitForIdle()

                composeTestRule.onNodeWithTag("nexus_chat_export_recent_section")
                    .performScrollTo()
                    .assertIsDisplayed()
                composeTestRule.onNodeWithText("5 / 5").assertIsDisplayed()
                composeTestRule.onNodeWithTag("nexus_recent_export_item_0")
                    .performScrollTo()
                    .assertIsDisplayed()
                composeTestRule.onNodeWithText("Gemi_Chat_2026-11-27_13-05-01.pdf", substring = true)
                    .assertIsDisplayed()

                composeTestRule.onNodeWithTag("nexus_recent_export_download_0")
                    .performScrollTo()
                    .performClick()
                composeTestRule.onNodeWithTag("nexus_recent_export_share_0")
                    .performScrollTo()
                    .performClick()
                composeTestRule.onNodeWithTag("nexus_recent_export_item_0")
                    .performScrollTo()
                    .performClick()
                composeTestRule.waitForIdle()

                assertEquals("rec_1", redownloadedId)
                assertEquals("rec_1", sharedId)
                assertEquals("rec_1", openedId)
            } finally {
                runCatching { activityController.pause().stop().destroy() }
            }
        } finally {
            recentDir.deleteRecursively()
        }
    }

    @Test
    fun nexusWorkspaceOverlay_sharePdfUpdatesRecentExportsAndDispatchesPdfShareIntent() {
        val prefs = context.getSharedPreferences(AppSettingsManager.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove("nexus_recent_chat_exports_v1").commit()

        val viewModel = NexusWorkspaceViewModel(app)
        viewModel.setPosture(NexusOverlayPosture.SWIPE_SHEET_HALF)
        viewModel.selectTab(NexusWorkspaceTab.FILES)

        var capturedShareIntent: Intent? = null
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            activityController.get().setContent {
                GeminiWakeTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        NexusWorkspaceOverlay(
                            nexusViewModel = viewModel,
                            speechCoordinator = null,
                            activeChatSessionOverride = sampleChat(),
                            activeChatMessagesOverride = sampleMessages(),
                            onShareIntentOverride = { intent -> capturedShareIntent = intent }
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("nexus_header_export_chat_button").assertIsDisplayed().performClick()
            composeTestRule.waitForIdle()

            // Default format is Formatted PDF; verify Share PDF button and tap it
            composeTestRule.onNodeWithText("Share PDF").assertIsDisplayed()
            composeTestRule.onNodeWithTag("nexus_chat_export_share_button").performClick()

            val deadline = System.currentTimeMillis() + 5_000L
            while (capturedShareIntent == null && System.currentTimeMillis() < deadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }
            composeTestRule.waitForIdle()

            assertNotNull("PDF Share intent should be dispatched", capturedShareIntent)
            val innerIntent = IntentCompat.getParcelableExtra(
                capturedShareIntent!!,
                Intent.EXTRA_INTENT,
                Intent::class.java
            )
            assertNotNull(innerIntent)
            assertEquals(Intent.ACTION_SEND, innerIntent!!.action)
            assertEquals("application/pdf", innerIntent.type)
            assertEquals(1, viewModel.recentExports.value.size)
            assertEquals(ChatExportFormat.PDF, viewModel.recentExports.value.first().format)
        } finally {
            prefs.edit().remove("nexus_recent_chat_exports_v1").commit()
            runCatching { activityController.pause().stop().destroy() }
        }
    }

    @Test
    fun formatChatToPaginatedA4PdfBytes_reportsMonotonicProgressForLongHistories() {
        val longTurns = (1..48).map { idx ->
            ChatMessage(
                id = idx.toLong(),
                chatId = 99L,
                sender = if (idx % 2 == 1) "user" else "gemini",
                content = "Long history message #$idx validating multi-page PDF progress tracking.",
                timestamp = 1_764_260_000_000L + (idx * 30_000L)
            )
        }
        val progressEvents = mutableListOf<Pair<Float, String>>()

        val bytes = ChatSessionTranscriptExporter.formatChatToPaginatedA4PdfBytes(
            chat = sampleChat(),
            messages = longTurns,
            exportedAtMs = 1_764_265_000_000L,
            timeZone = TimeZone.getTimeZone("UTC"),
            onProgress = { fraction, label ->
                progressEvents.add(fraction to label)
            }
        )

        assertTrue(bytes.isNotEmpty())
        assertTrue("Expected multiple progress stages for long chat", progressEvents.size >= 5)
        assertEquals(1.0f, progressEvents.last().first, 0.001f)
        for (i in 1 until progressEvents.size) {
            assertTrue(
                "Progress must be monotonic",
                progressEvents[i].first >= progressEvents[i - 1].first
            )
        }
    }

    @Test
    fun bulkChatZipExporter_packagesSelectedConversationsIntoSingleZipWithManifest() {
        val dir = File(context.cacheDir, "bulk_zip_test_${System.nanoTime()}")
        dir.mkdirs()
        try {
            val f1 = File(dir, "2026-11-27_13-00-01_Bluetooth_Calibration.pdf").apply {
                writeText("%PDF-1.4\nSample PDF 1")
            }
            val f2 = File(dir, "2026-11-27_13-02-00_Workout_Planner.txt").apply {
                writeText("Plain text conversation 2")
            }
            // Duplicate filename to ensure zip entry deduplication works cleanly
            val f3 = File(dir, "dup_dir/2026-11-27_13-02-00_Workout_Planner.txt").apply {
                parentFile?.mkdirs()
                writeText("Plain text conversation 3")
            }
            val entries = listOf(
                ChatSessionTranscriptExporter.RecentChatExportEntry(
                    id = "b1",
                    fileName = f1.name,
                    chatTitle = "Bluetooth Calibration",
                    format = ChatExportFormat.PDF,
                    messageCount = 6,
                    byteSize = f1.length(),
                    exportedAtMs = 1_764_261_500_000L,
                    filePath = f1.absolutePath
                ),
                ChatSessionTranscriptExporter.RecentChatExportEntry(
                    id = "b2",
                    fileName = f2.name,
                    chatTitle = "Workout Planner",
                    format = ChatExportFormat.PLAIN_TEXT,
                    messageCount = 4,
                    byteSize = f2.length(),
                    exportedAtMs = 1_764_261_600_000L,
                    filePath = f2.absolutePath
                ),
                ChatSessionTranscriptExporter.RecentChatExportEntry(
                    id = "b3",
                    fileName = f3.name,
                    chatTitle = "Workout Planner Follow-up",
                    format = ChatExportFormat.PLAIN_TEXT,
                    messageCount = 2,
                    byteSize = f3.length(),
                    exportedAtMs = 1_764_261_700_000L,
                    filePath = f3.absolutePath
                )
            )

            val result = BulkChatZipExporter.buildBulkZipArchive(
                entries = entries,
                timestampMs = 1_764_262_000_000L,
                timeZone = TimeZone.getTimeZone("UTC")
            )

            assertEquals(3, result.includedCount)
            assertTrue(result.zipFileName.endsWith("_Gemi_Bulk_Export_3_Chats.zip"))
            assertTrue(result.zipBytes.isNotEmpty())

            val extractedEntries = linkedMapOf<String, String>()
            ZipInputStream(ByteArrayInputStream(result.zipBytes)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    extractedEntries[entry.name] = zis.readBytes().toString(StandardCharsets.UTF_8)
                    zis.closeEntry()
                }
            }

            assertTrue(extractedEntries.containsKey("2026-11-27_13-00-01_Bluetooth_Calibration.pdf"))
            assertTrue(extractedEntries.containsKey("2026-11-27_13-02-00_Workout_Planner.txt"))
            assertTrue(extractedEntries.containsKey("2026-11-27_13-02-00_Workout_Planner_2.txt"))
            assertTrue(extractedEntries.containsKey("EXPORT_MANIFEST.txt"))
            assertTrue(extractedEntries["EXPORT_MANIFEST.txt"]!!.contains("Included Conversations: 3"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun nexusChatExportDialog_multiSelectRecentExportsShowsBulkZipBarAndTriggersBulkActions() {
        val recentDir = File(context.cacheDir, "recent_bulk_ui_${System.nanoTime()}")
        recentDir.mkdirs()
        try {
            val entries = (1..3).map { idx ->
                val f = File(recentDir, "2026-11-27_13-10-0${idx}_Topic_${idx}.txt")
                f.writeText("Sample bulk payload #$idx")
                ChatSessionTranscriptExporter.RecentChatExportEntry(
                    id = "bulk_$idx",
                    fileName = f.name,
                    chatTitle = "Bulk Chat $idx",
                    format = ChatExportFormat.PLAIN_TEXT,
                    messageCount = idx + 1,
                    byteSize = f.length(),
                    exportedAtMs = 1_764_261_500_000L + (idx * 60_000L),
                    filePath = f.absolutePath
                )
            }

            var selectedIds by mutableStateOf(emptySet<String>())
            var bulkSavedCount = 0
            var bulkSharedCount = 0

            val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            try {
                activityController.get().setContent {
                    GeminiWakeTheme {
                        NexusChatExportDialog(
                            chat = sampleChat(),
                            messages = sampleMessages(),
                            isUsingFallbackChat = false,
                            selectedFormat = ChatExportFormat.PDF,
                            isExporting = false,
                            onSelectFormat = {},
                            onSaveToDevice = {},
                            onShareFile = {},
                            onDismiss = {},
                            recentExports = entries,
                            selectedRecentExportIds = selectedIds,
                            onToggleRecentSelection = { id ->
                                selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
                            },
                            onToggleSelectAllRecent = {
                                selectedIds = if (selectedIds.size == entries.size) emptySet() else entries.map { it.id }.toSet()
                            },
                            onBulkZipSave = { bulkSavedCount = selectedIds.size },
                            onBulkZipShare = { bulkSharedCount = selectedIds.size }
                        )
                    }
                }
                composeTestRule.waitForIdle()

                composeTestRule.onNodeWithTag("nexus_recent_export_checkbox_0")
                    .performScrollTo()
                    .performClick()
                composeTestRule.onNodeWithTag("nexus_recent_export_checkbox_1")
                    .performScrollTo()
                    .performClick()
                composeTestRule.waitForIdle()

                composeTestRule.onNodeWithTag("nexus_chat_export_bulk_bar")
                    .performScrollTo()
                    .assertIsDisplayed()
                composeTestRule.onNodeWithText("2 selected").assertIsDisplayed()

                composeTestRule.onNodeWithTag("nexus_bulk_zip_save_button")
                    .performScrollTo()
                    .performClick()
                composeTestRule.onNodeWithTag("nexus_bulk_zip_share_button")
                    .performScrollTo()
                    .performClick()
                composeTestRule.waitForIdle()

                assertEquals(2, bulkSavedCount)
                assertEquals(2, bulkSharedCount)
            } finally {
                runCatching { activityController.pause().stop().destroy() }
            }
        } finally {
            recentDir.deleteRecursively()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w1280dp-h800dp-xhdpi")
    fun lightweightPdfPreviewModal_rendersMultiPageChatAndConfirmsSaveAndShareOnIdeaTab() {
        val longTurns = (1..42).map { idx ->
            ChatMessage(
                id = idx.toLong(),
                chatId = 77L,
                sender = if (idx % 2 == 1) "user" else "gemini",
                content = "Preview modal turn $idx validating multi-page A4 document rendering and page navigation.",
                timestamp = 1_764_260_000_000L + (idx * 45_000L)
            )
        }
        val session = PdfPreviewRenderer.openPreviewSession(
            context = context,
            chat = sampleChat(),
            messages = longTurns,
            exportedAtMs = 1_764_262_500_000L,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertTrue("Long chat should span multiple PDF pages", session.pageCount >= 2)
        assertNotNull(session.initialPageBitmap)

        var confirmedSave = false
        var confirmedShare = false
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            activityController.get().setContent {
                GeminiWakeTheme {
                    LightweightPdfPreviewModal(
                        previewSession = session,
                        onConfirmSave = { confirmedSave = true },
                        onConfirmShare = { confirmedShare = true },
                        onDismiss = {}
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("nexus_pdf_preview_modal").assertIsDisplayed()
            composeTestRule.onNodeWithTag("nexus_pdf_preview_page_image").assertIsDisplayed()
            composeTestRule.onNodeWithTag("nexus_pdf_preview_page_indicator")
                .assertTextContains("Page 1 of ${session.pageCount}", substring = false)
            composeTestRule.onNodeWithTag("nexus_pdf_preview_prev_page").assertIsNotEnabled()
            composeTestRule.onNodeWithTag("nexus_pdf_preview_next_page").assertIsEnabled().performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("nexus_pdf_preview_page_indicator")
                .assertTextContains("Page 2 of ${session.pageCount}", substring = false)
            composeTestRule.onNodeWithTag("nexus_pdf_preview_zoom_button").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithText("1.5x").assertIsDisplayed()

            composeTestRule.onNodeWithTag("nexus_pdf_preview_confirm_save_button").performClick()
            composeTestRule.onNodeWithTag("nexus_pdf_preview_confirm_share_button").performClick()
            composeTestRule.waitForIdle()

            assertTrue(confirmedSave)
            assertTrue(confirmedShare)
        } finally {
            session.closeCleanup()
            runCatching { activityController.pause().stop().destroy() }
        }
    }

    @Test
    fun nexusWorkspaceOverlay_previewPdfButtonOpensPdfModalAndConfirmShareDispatchesPdfOnNote20() {
        val prefs = context.getSharedPreferences(AppSettingsManager.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove("nexus_recent_chat_exports_v1").commit()

        val viewModel = NexusWorkspaceViewModel(app)
        viewModel.setPosture(NexusOverlayPosture.SWIPE_SHEET_HALF)
        viewModel.selectTab(NexusWorkspaceTab.FILES)

        var capturedShareIntent: Intent? = null
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            activityController.get().setContent {
                GeminiWakeTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        NexusWorkspaceOverlay(
                            nexusViewModel = viewModel,
                            speechCoordinator = null,
                            activeChatSessionOverride = sampleChat(),
                            activeChatMessagesOverride = sampleMessages(),
                            onShareIntentOverride = { intent -> capturedShareIntent = intent }
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("nexus_header_export_chat_button").assertIsDisplayed().performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("nexus_chat_export_preview_pdf_button")
                .performScrollTo()
                .performClick()

            val previewDeadline = System.currentTimeMillis() + 5_000L
            while (viewModel.pdfPreviewSession.value == null && System.currentTimeMillis() < previewDeadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("nexus_pdf_preview_modal").assertIsDisplayed()
            composeTestRule.onNodeWithTag("nexus_pdf_preview_page_image").assertIsDisplayed()

            composeTestRule.onNodeWithTag("nexus_pdf_preview_confirm_share_button").performClick()

            val shareDeadline = System.currentTimeMillis() + 5_000L
            while (capturedShareIntent == null && System.currentTimeMillis() < shareDeadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }
            composeTestRule.waitForIdle()

            assertNotNull("PDF Share intent should dispatch from PDF Preview Modal", capturedShareIntent)
            val innerIntent = IntentCompat.getParcelableExtra(
                capturedShareIntent!!,
                Intent.EXTRA_INTENT,
                Intent::class.java
            )
            assertNotNull(innerIntent)
            assertEquals("application/pdf", innerIntent!!.type)
            assertEquals(1, viewModel.recentExports.value.size)
        } finally {
            prefs.edit().remove("nexus_recent_chat_exports_v1").commit()
            runCatching { activityController.pause().stop().destroy() }
        }
    }

    @Test
    fun pdfFontStyleSelection_updatesPdfBaseFontsPersistsPreferenceAndSwitchesInExportSettings() {
        val utc = TimeZone.getTimeZone("UTC")
        val sansPdf = String(
            ChatSessionTranscriptExporter.formatChatToPaginatedA4PdfBytes(
                chat = sampleChat(),
                messages = sampleMessages(),
                exportedAtMs = 1_764_261_500_000L,
                timeZone = utc,
                fontStyle = PdfFontStyle.SANS_SERIF
            ),
            StandardCharsets.ISO_8859_1
        )
        assertTrue(sansPdf.contains("/BaseFont /Helvetica"))
        assertTrue(sansPdf.contains("/BaseFont /Helvetica-Bold"))

        val serifPdf = String(
            ChatSessionTranscriptExporter.formatChatToPaginatedA4PdfBytes(
                chat = sampleChat(),
                messages = sampleMessages(),
                exportedAtMs = 1_764_261_500_000L,
                timeZone = utc,
                fontStyle = PdfFontStyle.SERIF
            ),
            StandardCharsets.ISO_8859_1
        )
        assertTrue(serifPdf.contains("/BaseFont /Times-Roman"))
        assertTrue(serifPdf.contains("/BaseFont /Times-Bold"))

        val monoPdf = String(
            MultiFormatAndCryptoEngine.renderTextToPaginatedA4PdfBytes(
                title = "Workspace Spec",
                bodyText = "Monospace export body line",
                fontStyle = PdfFontStyle.MONOSPACE,
                author = "Austin",
                exportedAtMs = 1_764_261_500_000L,
                timeZone = utc
            ),
            StandardCharsets.ISO_8859_1
        )
        assertTrue(monoPdf.contains("/BaseFont /Courier"))
        assertTrue(monoPdf.contains("/BaseFont /Courier-Bold"))

        // Verify ViewModel persistence
        val vm1 = NexusWorkspaceViewModel(app)
        vm1.selectPdfFontStyle(PdfFontStyle.SERIF)
        assertEquals(PdfFontStyle.SERIF, ChatSessionTranscriptExporter.loadPdfFontStyle(context))
        val vm2 = NexusWorkspaceViewModel(app)
        assertEquals(PdfFontStyle.SERIF, vm2.selectedPdfFontStyle.value)

        // Verify UI Export Settings font selection pills
        var currentFont by mutableStateOf(PdfFontStyle.SANS_SERIF)
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            activityController.get().setContent {
                GeminiWakeTheme {
                    NexusChatExportDialog(
                        chat = sampleChat(),
                        messages = sampleMessages(),
                        isUsingFallbackChat = false,
                        selectedFormat = ChatExportFormat.PDF,
                        isExporting = false,
                        onSelectFormat = {},
                        onSaveToDevice = {},
                        onShareFile = {},
                        onDismiss = {},
                        selectedPdfFontStyle = currentFont,
                        onSelectPdfFontStyle = { currentFont = it }
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("nexus_export_settings_section")
                .performScrollTo()
                .assertIsDisplayed()
            composeTestRule.onNodeWithTag("nexus_export_font_style_sans_serif").assertIsSelected()

            composeTestRule.onNodeWithTag("nexus_export_font_style_serif")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()
            assertEquals(PdfFontStyle.SERIF, currentFont)
            composeTestRule.onNodeWithTag("nexus_export_font_style_serif").assertIsSelected()

            composeTestRule.onNodeWithTag("nexus_export_font_style_mono")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()
            assertEquals(PdfFontStyle.MONOSPACE, currentFont)
            composeTestRule.onNodeWithTag("nexus_export_font_style_mono").assertIsSelected()
        } finally {
            runCatching { activityController.pause().stop().destroy() }
        }
    }

    @Test
    fun pdfMetadataEngine_injectsAndExtractsAuthorCreationDateAndGeneratedSubject() {
        val fixedTs = 1_764_261_500_000L // 2025-11-27 16:38:20 UTC
        val utc = TimeZone.getTimeZone("UTC")
        val pdfBytes = ChatSessionTranscriptExporter.formatChatToPaginatedA4PdfBytes(
            chat = sampleChat(),
            messages = sampleMessages(),
            exportedAtMs = fixedTs,
            timeZone = utc,
            fontStyle = PdfFontStyle.SERIF,
            authorName = "Kara (Gemi Lead)"
        )

        val extracted = PdfMetadataEngine.extractPdfInfoMetadata(pdfBytes)
        assertEquals("Note 20 Architecture Review", extracted["Title"])
        assertEquals("Kara (Gemi Lead)", extracted["Author"])
        assertEquals("D:20251127163820+00'00'", extracted["CreationDate"])
        val subject = extracted["Subject"].orEmpty()
        assertTrue("Subject should describe topic", subject.contains("Summarize Nexus Export Requirements"))
        assertTrue("Subject should note selected font style", subject.contains("Serif"))

        // Also validate incremental /Info metadata injection on classic Android PdfDocument-style bytes
        var expectedXrefPos = 0
        val syntheticClassicPdf = buildString {
            append("%PDF-1.4\n")
            append("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
            append("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n")
            append("3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] >>\nendobj\n")
            expectedXrefPos = length
            append("xref\n0 4\n0000000000 65535 f \n0000000009 00000 n \n0000000058 00000 n \n0000000115 00000 n \n")
            append("trailer\n<< /Size 4 /Root 1 0 R >>\nstartxref\n$expectedXrefPos\n%%EOF\n")
        }.toByteArray(StandardCharsets.US_ASCII)

        val injected = PdfMetadataEngine.injectInfoMetadataIfClassicPdf(
            pdfBytes = syntheticClassicPdf,
            metadata = PdfDocumentMetadata(
                title = "Synthetic Doc",
                author = "Dustin",
                subject = "Generated subject for architecture sync",
                creationDatePdf = "D:20251127163820+00'00'",
                creationTimestampMs = fixedTs
            )
        )
        val injectedLatin = String(injected, StandardCharsets.ISO_8859_1)
        assertTrue(injectedLatin.contains("/Info 4 0 R"))
        assertTrue(injectedLatin.contains("/Prev $expectedXrefPos"))
        val extractedInjected = PdfMetadataEngine.extractPdfInfoMetadata(injected)
        assertEquals("Dustin", extractedInjected["Author"])
        assertEquals("Generated subject for architecture sync", extractedInjected["Subject"])
        assertEquals("D:20251127163820+00'00'", extractedInjected["CreationDate"])
    }

    @Test
    fun nexusChatExportDialog_triggersAnimatedExportCompleteBannerOnSaveAndDismissesCleanly() {
        val viewModel = NexusWorkspaceViewModel(app)
        viewModel.setPosture(NexusOverlayPosture.SWIPE_SHEET_HALF)

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            activityController.get().setContent {
                GeminiWakeTheme {
                    Box(modifier = Modifier.fillMaxSize()) {
                        NexusWorkspaceOverlay(
                            nexusViewModel = viewModel,
                            speechCoordinator = null,
                            activeChatSessionOverride = sampleChat(),
                            activeChatMessagesOverride = sampleMessages()
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("nexus_header_export_chat_button").assertIsDisplayed().performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("nexus_chat_export_save_button")
                .performScrollTo()
                .performClick()

            val deadline = System.currentTimeMillis() + 5_000L
            while (viewModel.exportSuccessEvent.value == null && System.currentTimeMillis() < deadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("nexus_chat_export_success_banner")
                .performScrollTo()
                .assertIsDisplayed()
            composeTestRule.onNodeWithTag("nexus_chat_export_success_icon").assertIsDisplayed()
            composeTestRule.onNodeWithText("Export Complete").assertIsDisplayed()

            // Dismiss banner
            composeTestRule.onNodeWithTag("nexus_chat_export_success_dismiss_button").performClick()
            composeTestRule.waitForIdle()
            assertEquals(null, viewModel.exportSuccessEvent.value)
        } finally {
            runCatching { activityController.pause().stop().destroy() }
        }
    }

    @Test
    fun recentExportsBatchRenamer_appliesTemplatedConventionsCollisionSafelyOnDisk() {
        val dir = File(context.filesDir, "batch_rename_disk_${System.nanoTime()}")
        dir.mkdirs()
        try {
            val f1 = File(dir, "2025-11-27_10-00-00_Design_Sync.pdf").apply { writeText("PDF-1") }
            val f2 = File(dir, "2025-11-27_10-05-00_Design_Sync_Followup.pdf").apply { writeText("PDF-2") }
            val f3 = File(dir, "2025-11-27_10-10-00_Sprint_Notes.txt").apply { writeText("TXT-3") }

            val entries = listOf(
                ChatSessionTranscriptExporter.RecentChatExportEntry(
                    id = "r1",
                    fileName = f1.name,
                    chatTitle = "Design Sync",
                    format = ChatExportFormat.PDF,
                    messageCount = 5,
                    byteSize = f1.length(),
                    exportedAtMs = 1_764_261_500_000L,
                    filePath = f1.absolutePath
                ),
                ChatSessionTranscriptExporter.RecentChatExportEntry(
                    id = "r2",
                    fileName = f2.name,
                    chatTitle = "Design Sync",
                    format = ChatExportFormat.PDF,
                    messageCount = 7,
                    byteSize = f2.length(),
                    exportedAtMs = 1_764_261_560_000L,
                    filePath = f2.absolutePath
                ),
                ChatSessionTranscriptExporter.RecentChatExportEntry(
                    id = "r3",
                    fileName = f3.name,
                    chatTitle = "Sprint Notes",
                    format = ChatExportFormat.PLAIN_TEXT,
                    messageCount = 3,
                    byteSize = f3.length(),
                    exportedAtMs = 1_764_261_620_000L,
                    filePath = f3.absolutePath
                )
            )
            ChatSessionTranscriptExporter.persistUpdatedRecentExports(context, entries)

            // Pattern convention with custom prefix & suffix on first two items (same chatTitle -> collision-safe)
            val patternPreviews = RecentExportsBatchRenamer.buildPreviewList(
                targetEntries = listOf(entries[0], entries[1]),
                allRecentEntries = entries,
                convention = BatchRenameConvention.CUSTOM_PATTERN,
                customPrefix = "Team",
                customSuffix = "Final",
                customPattern = "{date}_{title}_{index}{suffix}",
                timeZone = TimeZone.getTimeZone("UTC")
            )
            assertEquals(2, patternPreviews.size)
            assertEquals("Team_2025-11-27_Design_Sync_01_Final.pdf", patternPreviews[0].newFileName)
            assertEquals("Team_2025-11-27_Design_Sync_02_Final.pdf", patternPreviews[1].newFileName)

            val applyResult = RecentExportsBatchRenamer.applyBatchRename(
                context = context,
                allRecentEntries = entries,
                previews = patternPreviews
            )
            assertEquals(2, applyResult.renamedCount)
            assertFalse(f1.exists())
            assertFalse(f2.exists())
            assertTrue(File(dir, "Team_2025-11-27_Design_Sync_01_Final.pdf").exists())
            assertTrue(File(dir, "Team_2025-11-27_Design_Sync_02_Final.pdf").exists())
            assertTrue("Unselected third file remains intact", f3.exists())

            val reloaded = ChatSessionTranscriptExporter.loadRecentExports(context)
            assertEquals(3, reloaded.size)
            assertEquals("Team_2025-11-27_Design_Sync_01_Final.pdf", reloaded[0].fileName)
            assertEquals("Team_2025-11-27_Design_Sync_02_Final.pdf", reloaded[1].fileName)
            assertEquals(f3.name, reloaded[2].fileName)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w1280dp-h800dp-xhdpi")
    fun nexusChatExportDialog_batchRenameModalPreviewsAndRenamesSelectedExportsOnIdeaTab() {
        val recentDir = File(context.cacheDir, "recent_rename_ui_${System.nanoTime()}")
        recentDir.mkdirs()
        try {
            val entries = (1..2).map { idx ->
                val f = File(recentDir, "2025-11-27_14-00-0${idx}_Note_${idx}.pdf")
                f.writeText("%PDF-1.4\nMock $idx")
                ChatSessionTranscriptExporter.RecentChatExportEntry(
                    id = "ren_$idx",
                    fileName = f.name,
                    chatTitle = "Note $idx",
                    format = ChatExportFormat.PDF,
                    messageCount = 4,
                    byteSize = f.length(),
                    exportedAtMs = 1_764_261_500_000L + (idx * 60_000L),
                    filePath = f.absolutePath
                )
            }

            var selectedIds by mutableStateOf(emptySet<String>())
            var appliedPreviews by mutableStateOf<List<BatchRenamePreviewItem>>(emptyList())

            val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            try {
                activityController.get().setContent {
                    GeminiWakeTheme {
                        NexusChatExportDialog(
                            chat = sampleChat(),
                            messages = sampleMessages(),
                            isUsingFallbackChat = false,
                            selectedFormat = ChatExportFormat.PDF,
                            isExporting = false,
                            onSelectFormat = {},
                            onSaveToDevice = {},
                            onShareFile = {},
                            onDismiss = {},
                            recentExports = entries,
                            selectedRecentExportIds = selectedIds,
                            onToggleRecentSelection = { id ->
                                selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
                            },
                            onToggleSelectAllRecent = {
                                selectedIds = entries.map { it.id }.toSet()
                            },
                            onBatchRenameRecentExports = { previews ->
                                appliedPreviews = previews
                            }
                        )
                    }
                }
                composeTestRule.waitForIdle()

                composeTestRule.onNodeWithTag("nexus_recent_export_checkbox_0")
                    .performScrollTo()
                    .performClick()
                composeTestRule.onNodeWithTag("nexus_recent_export_checkbox_1")
                    .performScrollTo()
                    .performClick()
                composeTestRule.waitForIdle()

                composeTestRule.onNodeWithTag("nexus_bulk_rename_button")
                    .performScrollTo()
                    .performClick()
                composeTestRule.waitForIdle()

                composeTestRule.onNodeWithTag("nexus_batch_rename_dialog").assertIsDisplayed()
                composeTestRule.onNodeWithTag("nexus_batch_rename_convention_custom_suffix").performClick()
                composeTestRule.onNodeWithTag("nexus_batch_rename_suffix_input")
                    .performTextReplacement("Archive")
                composeTestRule.waitForIdle()

                composeTestRule.onNodeWithTag("nexus_batch_rename_preview_new_0")
                    .assertTextContains("Archive.pdf", substring = true)

                composeTestRule.onNodeWithTag("nexus_batch_rename_apply_button")
                    .performScrollTo()
                    .performClick()
                composeTestRule.waitForIdle()

                assertEquals(2, appliedPreviews.size)
                assertTrue(appliedPreviews.all { it.newFileName.endsWith("_Archive.pdf") })
            } finally {
                runCatching { activityController.pause().stop().destroy() }
            }
        } finally {
            recentDir.deleteRecursively()
        }
    }

    @Test
    fun nexusWorkspaceViewModel_autoUploadToDriveUploadsPdfAndTxtToDedicatedGemiFolder() {
        val uploadedRecords = mutableListOf<Triple<String, String, String>>()
        GoogleWorkspaceClient.testOverrideClient = object : GoogleWorkspaceClient({ "fake_oauth_token" }) {
            override suspend fun uploadChatExportToGemiFolder(
                fileName: String,
                mimeType: String,
                contentBytes: ByteArray,
                folderName: String,
                cachedFolderId: String?,
                description: String?,
                context: Context?
            ): JSONObject {
                uploadedRecords.add(Triple(fileName, mimeType, folderName))
                return JSONObject()
                    .put("status", "ok")
                    .put("driveFileId", "drive_file_${uploadedRecords.size}")
                    .put("name", fileName)
                    .put("folderId", "gemi_folder_id_777")
                    .put("folderName", folderName)
            }
        }

        val viewModel = NexusWorkspaceViewModel(app)
        viewModel.setAutoUploadToDriveEnabled(true)
        assertTrue(ChatSessionTranscriptExporter.isAutoUploadToDriveEnabled(context))

        var stagedPdf = false
        viewModel.stageChatSessionExportForSaf(
            chat = sampleChat(),
            messages = sampleMessages(),
            format = ChatExportFormat.PDF,
            exportTimestampMs = 1_764_261_500_000L,
            onReady = { mime, _ ->
                if (mime == "application/pdf") stagedPdf = true
            }
        )

        val pdfDeadline = System.currentTimeMillis() + 5_000L
        while ((!stagedPdf || uploadedRecords.isEmpty()) && System.currentTimeMillis() < pdfDeadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertTrue(stagedPdf)
        assertEquals(1, uploadedRecords.size)
        assertEquals("application/pdf", uploadedRecords[0].second)
        assertEquals("Gemi", uploadedRecords[0].third)
        assertEquals("gemi_folder_id_777", ChatSessionTranscriptExporter.loadGemiDriveFolderId(context))
        assertTrue(viewModel.lastDriveBackupStatus.value.orEmpty().contains("Drive/Gemi"))

        var stagedTxt = false
        viewModel.stageChatSessionExportForSaf(
            chat = sampleChat(),
            messages = sampleMessages(),
            format = ChatExportFormat.PLAIN_TEXT,
            exportTimestampMs = 1_764_261_560_000L,
            onReady = { mime, _ ->
                if (mime == "text/plain") stagedTxt = true
            }
        )

        val txtDeadline = System.currentTimeMillis() + 5_000L
        while ((!stagedTxt || uploadedRecords.size < 2) && System.currentTimeMillis() < txtDeadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertTrue(stagedTxt)
        assertEquals(2, uploadedRecords.size)
        assertEquals("text/plain", uploadedRecords[1].second)
        assertEquals("Gemi", uploadedRecords[1].third)

        // Verify Auto-upload to Drive toggle & Connect Drive button in UI
        var autoDrive by mutableStateOf(false)
        var connectClicked = false
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            activityController.get().setContent {
                GeminiWakeTheme {
                    NexusChatExportDialog(
                        chat = sampleChat(),
                        messages = sampleMessages(),
                        isUsingFallbackChat = false,
                        selectedFormat = ChatExportFormat.PDF,
                        isExporting = false,
                        onSelectFormat = {},
                        onSaveToDevice = {},
                        onShareFile = {},
                        onDismiss = {},
                        autoUploadToDriveEnabled = autoDrive,
                        isDriveAuthorized = false,
                        onToggleAutoUploadToDrive = { autoDrive = it },
                        onRequestDriveAuthorization = { connectClicked = true }
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("nexus_export_auto_upload_drive_switch")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()
            assertTrue(autoDrive)

            composeTestRule.onNodeWithTag("nexus_export_connect_drive_button")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()
            assertTrue(connectClicked)
        } finally {
            runCatching { activityController.pause().stop().destroy() }
        }
    }
}
