package com.example.nexus

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.test.core.app.ApplicationProvider
import com.example.cache.BufferMetrics
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.nexus.engine.ChatExportFormat
import com.example.nexus.ui.NexusOverlayPosture
import com.example.nexus.ui.NexusWorkspaceOverlay
import com.example.nexus.ui.NexusWorkspaceViewModel
import com.example.nexus.ui.SafExportRetryTarget
import com.example.ui.screens.ChatDetailScreen
import com.example.ui.theme.AppTheme
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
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
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class NexusHeaderExportAndChatShareTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var app: Application
    private lateinit var context: Context

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app
        AppSettingsManager.ensureInitialized(context)
    }

    @After
    fun tearDown() {
        composeTestRule.mainClock.autoAdvance = true
        context.getSharedPreferences("nexus_chat_export_prefs", Context.MODE_PRIVATE)
            .edit()
            .remove("nexus_recent_chat_exports_v1")
            .commit()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun sampleChat(): ChatSession = ChatSession(
        id = 77L,
        title = "Field Workbench Sync",
        wakeWord = "Hey Gemi",
        createdAt = 1_764_250_000_000L
    )

    private fun sampleMessages(): List<ChatMessage> = listOf(
        ChatMessage(
            id = 1L,
            chatId = 77L,
            sender = "user",
            content = "Summarize the voice safety gate requirements and A4 PDF export plan.",
            timestamp = 1_764_250_060_000L
        ),
        ChatMessage(
            id = 2L,
            chatId = 77L,
            sender = "assistant",
            content = "UtteranceShapeFilter rejects conversational bleed and NonAuditoryNavigationGate stays silent.",
            timestamp = 1_764_250_120_000L
        )
    )

    @Test
    fun nexusHeaderFormatToggle_switchesPdfAndTxt_andEnforces48dpTargetsOnNote20() {
        val viewModel = NexusWorkspaceViewModel(app)
        viewModel.setPosture(NexusOverlayPosture.SWIPE_SHEET_HALF)

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme(appTheme = AppTheme.DARK) {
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

            val toggle = composeTestRule.onNodeWithTag("nexus_header_format_toggle")
            toggle.assertIsDisplayed()
            toggle.assertWidthIsAtLeast(48.dp)
            toggle.assertHeightIsAtLeast(48.dp)
            assertEquals(ChatExportFormat.PDF, viewModel.selectedChatExportFormat.value)

            val directExportBtn = composeTestRule.onNodeWithTag("nexus_header_direct_saf_export_button")
            directExportBtn.assertIsDisplayed()
            directExportBtn.assertWidthIsAtLeast(48.dp)
            directExportBtn.assertHeightIsAtLeast(48.dp)

            toggle.performClick()
            composeTestRule.waitForIdle()
            assertEquals(ChatExportFormat.PLAIN_TEXT, viewModel.selectedChatExportFormat.value)
            composeTestRule.onNodeWithTag("nexus_header_format_badge_txt", useUnmergedTree = true)
                .assertTextContains(".txt")

            toggle.performClick()
            composeTestRule.waitForIdle()
            assertEquals(ChatExportFormat.PDF, viewModel.selectedChatExportFormat.value)
            composeTestRule.onNodeWithTag("nexus_header_format_badge_pdf", useUnmergedTree = true)
                .assertTextContains("PDF")
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
    fun nexusHeaderDirectSafExport_showsProgressAndSuccessAnimationOnGalaxyA17() {
        val viewModel = NexusWorkspaceViewModel(app)
        viewModel.setPosture(NexusOverlayPosture.SWIPE_SHEET_HALF)

        composeTestRule.mainClock.autoAdvance = false
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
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
            composeTestRule.mainClock.advanceTimeBy(150L)

            // Idle icon shown initially
            composeTestRule.onNodeWithTag("nexus_header_direct_saf_export_icon", useUnmergedTree = true)
                .assertIsDisplayed()

            // In-progress spinner shown when generation starts
            viewModel.setPdfGenerationInProgressForTest(active = true, label = "Generating A4 PDF…", progress = 0.45f)
            composeTestRule.mainClock.advanceTimeBy(250L)
            composeTestRule.onNodeWithTag("nexus_header_export_progress_indicator", useUnmergedTree = true)
                .assertIsDisplayed()

            // Success checkmark animation shown when complete
            viewModel.setPdfGenerationInProgressForTest(active = false, label = null, progress = null)
            viewModel.setHeaderExportSuccessForTest(true)
            composeTestRule.mainClock.advanceTimeBy(250L)
            composeTestRule.onNodeWithTag("nexus_header_export_success_icon", useUnmergedTree = true)
                .assertIsDisplayed()
        } finally {
            composeTestRule.mainClock.autoAdvance = true
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun nexusViewModel_exportCurrentChatDirectToSaf_generatesA4PdfAndPlainText() {
        val viewModel = NexusWorkspaceViewModel(app)
        viewModel.safBytesWriterForTest = { _, uri, bytes ->
            val target = File(uri.path!!)
            target.writeBytes(bytes)
            true
        }
        var capturedMime: String? = null
        var capturedFileName: String? = null

        viewModel.selectChatExportFormat(ChatExportFormat.PDF)
        viewModel.exportCurrentChatDirectToSaf(
            chat = sampleChat(),
            messages = sampleMessages(),
            onReady = { mime, fileName ->
                capturedMime = mime
                capturedFileName = fileName
            }
        )

        val pdfDeadline = System.currentTimeMillis() + 5_000L
        while (capturedMime == null && System.currentTimeMillis() < pdfDeadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertEquals("application/pdf", capturedMime)
        assertTrue(capturedFileName.orEmpty().endsWith(".pdf"))
        // Checkmark must NOT activate until SAF file write actually succeeds
        assertFalse(viewModel.headerExportSuccessActive.value)

        val outPdf = File(context.cacheDir, "saf_test_out.pdf")
        outPdf.delete()
        viewModel.completePendingSafExport(Uri.fromFile(outPdf))
        val writeDeadline = System.currentTimeMillis() + 5_000L
        while (!viewModel.headerExportSuccessActive.value && System.currentTimeMillis() < writeDeadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertTrue(viewModel.headerExportSuccessActive.value)
        assertTrue(outPdf.exists() && outPdf.length() > 100L)
        outPdf.delete()

        // Toggle to .txt and export again directly
        capturedMime = null
        capturedFileName = null
        viewModel.toggleChatExportFormat()
        assertEquals(ChatExportFormat.PLAIN_TEXT, viewModel.selectedChatExportFormat.value)

        viewModel.exportCurrentChatDirectToSaf(
            chat = sampleChat(),
            messages = sampleMessages(),
            onReady = { mime, fileName ->
                capturedMime = mime
                capturedFileName = fileName
            }
        )

        val txtDeadline = System.currentTimeMillis() + 5_000L
        while (capturedMime == null && System.currentTimeMillis() < txtDeadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertEquals("text/plain", capturedMime)
        assertTrue(capturedFileName.orEmpty().endsWith(".txt"))
        val txtEntry = viewModel.recentExports.value.firstOrNull { it.fileName == capturedFileName }
        assertNotNull(txtEntry)
        val txtContent = String(java.io.File(txtEntry!!.filePath).readBytes(), StandardCharsets.UTF_8)
        assertTrue(txtContent.contains("Summarize the voice safety gate requirements"))
    }

    @Test
    @Config(sdk = [34], qualifiers = "w1280dp-h800dp-xhdpi")
    fun chatDetailScreen_topBarAndDrawerShareTxt_dispatchActionSendPlainTextIntentOnLenovoLandscape() {
        var headerShareDispatched = false
        var drawerShareDispatched = false
        var useDrawerPath = false

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    ChatDetailScreen(
                        chat = sampleChat(),
                        messages = sampleMessages(),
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
                        onSendMessage = {},
                        onToggleAutoSpeak = {},
                        onSpeakText = {},
                        onStopSpeaking = {},
                        onClearHistory = {},
                        onEditChat = {},
                        onLoadOlderMessages = {},
                        onOpenBufferBridgeDialog = {},
                        onDismissTriggerBanner = {},
                        onShareChatAsText = null
                    )
                }
            }
            composeTestRule.waitForIdle()

            // 1. Verify TopAppBar Share button meets >= 48dp and dispatches ACTION_SEND .txt Share Sheet
            val headerShareBtn = composeTestRule.onNodeWithTag("chat_header_share_txt_button")
            headerShareBtn.assertIsDisplayed()
            headerShareBtn.assertWidthIsAtLeast(48.dp)
            headerShareBtn.assertHeightIsAtLeast(48.dp)
            headerShareBtn.performClick()

            val deadline1 = System.currentTimeMillis() + 5_000L
            var launchedIntent1: Intent? = null
            while (launchedIntent1 == null && System.currentTimeMillis() < deadline1) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                launchedIntent1 = Shadows.shadowOf(controller.get()).nextStartedActivity
                if (launchedIntent1 == null) Thread.sleep(20)
            }
            assertNotNull("Expected Share Sheet chooser intent from TopAppBar Share button", launchedIntent1)
            assertEquals(Intent.ACTION_CHOOSER, launchedIntent1!!.action)
            val inner1 = IntentCompat.getParcelableExtra(launchedIntent1, Intent.EXTRA_INTENT, Intent::class.java)
            assertNotNull(inner1)
            assertEquals(Intent.ACTION_SEND, inner1!!.action)
            assertEquals("text/plain", inner1.type)
            headerShareDispatched = true

            // 2. Open Chat Options Drawer and verify "Share Conversation (.txt)" dispatches ACTION_SEND .txt
            composeTestRule.onNodeWithTag("chat_options_drawer_toggle_button").performClick()
            composeTestRule.waitForIdle()

            val drawerShareRow = composeTestRule.onNodeWithTag("chat_drawer_share_txt_button")
            drawerShareRow.performScrollTo()
            drawerShareRow.assertIsDisplayed()
            drawerShareRow.performClick()

            val deadline2 = System.currentTimeMillis() + 5_000L
            var launchedIntent2: Intent? = null
            while (launchedIntent2 == null && System.currentTimeMillis() < deadline2) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                launchedIntent2 = Shadows.shadowOf(controller.get()).nextStartedActivity
                if (launchedIntent2 == null) Thread.sleep(20)
            }
            assertNotNull("Expected Share Sheet chooser intent from Chat Options Drawer", launchedIntent2)
            assertEquals(Intent.ACTION_CHOOSER, launchedIntent2!!.action)
            val inner2 = IntentCompat.getParcelableExtra(launchedIntent2, Intent.EXTRA_INTENT, Intent::class.java)
            assertNotNull(inner2)
            assertEquals("text/plain", inner2!!.type)
            drawerShareDispatched = true
            useDrawerPath = headerShareDispatched && drawerShareDispatched
            assertTrue(useDrawerPath)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun nexusSafExportFailure_resetsProgressAndHeaderCheckmark_showsRetrySnackbarAndRetriesOnTap() {
        val viewModel = NexusWorkspaceViewModel(app)
        viewModel.setPosture(NexusOverlayPosture.SWIPE_SHEET_HALF)
        viewModel.safBytesWriterForTest = { _, _, _ -> false }

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme(appTheme = AppTheme.DARK) {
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

            // Stage export from header and simulate SAF write failure
            var staged = false
            viewModel.exportCurrentChatDirectToSaf(
                chat = sampleChat(),
                messages = sampleMessages(),
                onReady = { _, _ -> staged = true }
            )
            val stageDeadline = System.currentTimeMillis() + 5_000L
            while (!staged && System.currentTimeMillis() < stageDeadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }
            assertTrue(staged)

            // Hold progress artificially active to confirm failure resets it cleanly
            viewModel.setPdfGenerationInProgressForTest(active = true, label = "Saving…", progress = 0.8f)
            viewModel.completePendingSafExport(Uri.parse("content://test/fail.pdf"))

            val failDeadline = System.currentTimeMillis() + 5_000L
            while (viewModel.safExportFailureEvent.value == null && System.currentTimeMillis() < failDeadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }

            assertNotNull(viewModel.safExportFailureEvent.value)
            assertFalse(viewModel.isChatExportInProgress.value)
            assertFalse(viewModel.isPdfGenerationInProgress.value)
            assertNull(viewModel.exportProgressFraction.value)
            assertNull(viewModel.pdfExportProgressLabel.value)
            assertFalse(viewModel.headerExportSuccessActive.value)

            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("nexus_saf_export_error_snackbar").assertIsDisplayed()
            composeTestRule.onNodeWithTag("nexus_saf_export_snackbar_message", useUnmergedTree = true)
                .assertTextContains("Failed to save", substring = true)

            val retryBtn = composeTestRule.onNodeWithTag("nexus_saf_export_retry_button")
            retryBtn.assertIsDisplayed()
            retryBtn.assertWidthIsAtLeast(48.dp)
            retryBtn.assertHeightIsAtLeast(48.dp)

            // Switch writer to succeed and tap Retry -> clears failure & launches CreateDocument picker
            viewModel.safBytesWriterForTest = { _, _, _ -> true }
            retryBtn.performClick()

            val retryDeadline = System.currentTimeMillis() + 5_000L
            var pickerIntent: Intent? = null
            while (pickerIntent == null && System.currentTimeMillis() < retryDeadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                composeTestRule.waitForIdle()
                pickerIntent = Shadows.shadowOf(controller.get()).nextStartedActivityForResult?.intent
                if (pickerIntent == null) Thread.sleep(20)
            }
            assertNotNull("Expected Retry action to relaunch SAF CreateDocument picker", pickerIntent)
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, pickerIntent!!.action)
            assertNull(viewModel.safExportFailureEvent.value)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun nexusSafPickerCancelled_resetsPendingStateAndProgressSilentlyWithoutSnackbar() {
        val viewModel = NexusWorkspaceViewModel(app)
        viewModel.setPosture(NexusOverlayPosture.SWIPE_SHEET_HALF)

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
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

            var staged = false
            viewModel.exportCurrentChatDirectToSaf(
                chat = sampleChat(),
                messages = sampleMessages(),
                onReady = { _, _ -> staged = true }
            )
            val stageDeadline = System.currentTimeMillis() + 5_000L
            while (!staged && System.currentTimeMillis() < stageDeadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }
            assertTrue(staged)

            viewModel.setPdfGenerationInProgressForTest(active = true, label = "Waiting…", progress = 0.5f)
            viewModel.cancelPendingSafExport()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeTestRule.waitForIdle()

            assertFalse(viewModel.isChatExportInProgress.value)
            assertFalse(viewModel.isPdfGenerationInProgress.value)
            assertNull(viewModel.exportProgressFraction.value)
            assertFalse(viewModel.headerExportSuccessActive.value)
            assertNull(viewModel.safExportFailureEvent.value)
            assertEquals(
                0,
                composeTestRule.onAllNodesWithTag("nexus_saf_export_error_snackbar").fetchSemanticsNodes().size
            )
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
    fun nexusHeaderDirectSafExport_emptyChatShowsFailureSnackbarAndResetsProgress() {
        val viewModel = NexusWorkspaceViewModel(app)
        viewModel.setPosture(NexusOverlayPosture.FLOATING_WINDOW)

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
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

            composeTestRule.onNodeWithTag("nexus_header_direct_saf_export_button").performClick()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeTestRule.waitForIdle()

            val failure = viewModel.safExportFailureEvent.value
            assertNotNull(failure)
            assertFalse(failure!!.canRetry)
            assertEquals(SafExportRetryTarget.DIRECT_CHAT_SAF, failure.retryTarget)
            assertFalse(viewModel.isChatExportInProgress.value)
            assertFalse(viewModel.isPdfGenerationInProgress.value)
            assertFalse(viewModel.headerExportSuccessActive.value)

            composeTestRule.onNodeWithTag("nexus_saf_export_error_snackbar").assertIsDisplayed()
            composeTestRule.onNodeWithTag("nexus_saf_export_snackbar_message", useUnmergedTree = true)
                .assertTextContains("No messages in current chat to export", substring = true)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
