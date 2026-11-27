package com.example

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.cache.ChatMemoryBufferManager
import com.example.coupler.ChromeBridgeSocketManager
import com.example.coupler.GeminiCouplerBridge
import com.example.data.db.AppDatabase
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.importer.FileProcessingService
import com.example.ui.AttachmentPayload
import com.example.ui.*
import com.example.ui.MainViewModel
import com.example.ui.components.GeminiCouplerDialog
import com.example.ui.components.MemoryBufferBridgeDialog
import com.example.ui.components.WakeNearMissDiagnosticsCard
import com.example.ui.screens.ChatDetailScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.voice.LocalKeywordSpotterEngine
import com.example.voice.SpeechRecognitionCoordinator
import com.example.voice.WakeEvaluationOutcome
import com.example.voice.WakeNearMissDiagnosticsRegistry
import com.example.voice.WakeWordManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class V55StabilityAndCouplerReleaseTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
        AppSettingsManager.setAmbientNoiseFloorOffsetDb(context, 0f)
        AppSettingsManager.setDictationSilenceThresholdSec(context, 5)
        WakeNearMissDiagnosticsRegistry.clear()
    }

    @After
    fun tearDown() {
        AppSettingsManager.setAmbientNoiseFloorOffsetDb(context, 0f)
        AppSettingsManager.setDictationSilenceThresholdSec(context, 5)
        WakeNearMissDiagnosticsRegistry.clear()
    }

    @Test
    fun versionBump_isV55_andRoomSchemaRemainsV29() {
        assertEquals("com.aistudio.geminiwake.vztrkq", BuildConfig.APPLICATION_ID)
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
    }

    @Test
    fun openChromeBridge_firesSynchronouslyBeforeCoroutinesWithNonceAndFallback() {
        val sampleChat = ChatSession(id = 42L, title = "Note 20 Bridge", wakeWord = "hey gemi")
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            Shadows.shadowOf(activity).clearNextStartedActivities()

            var openInChromeCallbackInvoked = false
            activity.setContent {
                GeminiWakeTheme {
                    MemoryBufferBridgeDialog(
                        chat = sampleChat,
                        metrics = com.example.cache.BufferMetrics(),
                        onSetBufferSizeLimit = {},
                        onPurgeDiskCache = {},
                        onOpenInChrome = { openInChromeCallbackInvoked = true },
                        onCopyBridgePayload = {},
                        onImportFromChrome = {},
                        onDismiss = {}
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithText("Chrome Bridge")
                .performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("open_in_chrome_button")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()

            assertTrue(openInChromeCallbackInvoked)
            val launched = Shadows.shadowOf(activity).nextStartedActivity
            assertNotNull("Open Chrome Bridge must dispatch synchronous Intent.ACTION_VIEW", launched)
            assertEquals(Intent.ACTION_VIEW, launched.action)
            val launchedData = launched.data?.toString().orEmpty()
            assertTrue("Launched URI must be loopback bridge URL ($launchedData)", launchedData.startsWith("http://127.0.0.1:"))
            assertTrue("Launched URI must include nonce parameter ($launchedData)", launchedData.contains("nonce="))
            assertTrue((launched.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-xhdpi")
    fun tellinorTwoWayCoupler_formatsOutgoingAndIngestsIncomingWithoutTruncationOnTablet() {
        val chat = ChatSession(
            id = 77L,
            title = "Gemi Wake Architecture",
            wakeWord = "hey gemi",
            systemInstruction = "Act as lead systems architect."
        )
        val turns = (1..14).map { idx ->
            ChatMessage(
                id = idx.toLong(),
                chatId = 77L,
                sender = if (idx % 2 == 1) "user" else "model",
                content = "Turn $idx verification check on IdeaTab Gen 2."
            )
        }

        val outgoing = GeminiCouplerBridge.formatTellinorCouplerPayload(
            chat = chat,
            messages = turns,
            activeTaskPrompt = "Verify zero-truncation Tellinor coupler payload.",
            isHandsFreeActive = true,
            isSleepMode = false
        )
        assertTrue(outgoing.contains(GeminiCouplerBridge.GEMI_WAKE_COUPLER_HEADER))
        assertTrue(outgoing.contains("Project Title: Gemi Wake Architecture"))
        assertTrue(outgoing.contains("RECENT CONVERSATION (12 turns):"))
        assertFalse("Must cap exported context to last 12 turns", outgoing.contains("Turn 2 verification"))
        assertTrue(outgoing.contains("Turn 14 verification"))
        assertTrue(outgoing.contains("Verify zero-truncation Tellinor coupler payload."))

        // Verify UI buttons >= 48dp in GeminiCouplerDialog Tab 0
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            Shadows.shadowOf(activity).clearNextStartedActivities()

            var handoffsRecorded = 0
            activity.setContent {
                GeminiWakeTheme {
                    GeminiCouplerDialog(
                        currentChat = chat,
                        messages = turns,
                        onDismiss = {},
                        onAppendToCurrentChat = {},
                        onCreateCoupledChat = { _, _, _ -> },
                        onRecordHandoff = { handoffsRecorded++ }
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("coupler_send_to_tellinor_button")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()

            assertEquals(1, handoffsRecorded)
            val launchedTellinor = Shadows.shadowOf(activity).nextStartedActivity
            assertNotNull("Send to Tellinor must launch chooser/Tellinor intent", launchedTellinor)

            composeTestRule.onNodeWithTag("coupler_copy_tellinor_payload_button")
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()

            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val copied = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            assertTrue(copied.contains(GeminiCouplerBridge.GEMI_WAKE_COUPLER_HEADER))
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }

        // Incoming Tellinor parsing preserves full non-truncated prompt
        val longPrompt = "A".repeat(1200) + " END_MARKER_NO_TRUNCATION"
        val incomingRaw = """
            === [PROJECT COUPLER: TELLINOR] ===
            Project Title: IdeaTab Hardware Coupler
            Associated Wake Word: hey gemi
            System Instruction: Preserve full prompt fidelity.
            RECENT CONVERSATION (2 turns):
            [USER]: Checking mic handoff latency
            [TELLINOR]: Ready to bridge prompt back to Gemi Wake
            PROMPT:
            $longPrompt
        """.trimIndent()

        assertTrue(GeminiCouplerBridge.isTellinorCouplerPayload(incomingRaw))
        val parsed = GeminiCouplerBridge.parseTellinorCouplerPayload(incomingRaw)
        assertNotNull(parsed)
        assertEquals("IdeaTab Hardware Coupler", parsed!!.chatTitle)
        assertEquals("hey gemi", parsed.wakeWord)
        assertEquals(2, parsed.historyMessages.size)
        assertTrue(parsed.promptText.contains("END_MARKER_NO_TRUNCATION"))
        assertTrue(parsed.promptText.length >= longPrompt.length)
    }

    @Test
    fun imageAndVideoAttachments_unlockSendWhenComposerEmpty_andAcceptVideoFormats() {
        // 1. Supported MIME & extension checks for + attachment picker
        val mimes = FileProcessingService.SUPPORTED_MIME_TYPES.toSet()
        assertTrue(mimes.contains("image/*"))
        assertTrue(mimes.contains("video/*"))
        assertTrue(mimes.contains("application/pdf"))
        assertTrue(mimes.contains("text/*"))
        assertTrue(FileProcessingService.isSupportedFile("clip.mp4", "video/mp4"))
        assertTrue(FileProcessingService.isSupportedFile("take.mov", "video/quicktime"))
        assertTrue(FileProcessingService.isSupportedFile("capture.webm", "video/webm"))

        // 2. ChatDetailScreen Send button is ENABLED when stagedAttachment (image or video) is present even with empty text
        val sampleChat = ChatSession(id = 9L, title = "Multimodal Studio", wakeWord = "hey gemi")
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            var dispatchedPrompt: String? = null
            val fakeVideoAttachment = AttachmentPayload(
                uri = Uri.parse("content://media/external/video/media/99"),
                fileName = "fan_noise_test.mp4",
                mimeType = "video/mp4",
                bytes = byteArrayOf(1, 2, 3, 4),
                sizeBytes = 4L
            )

            activity.setContent {
                GeminiWakeTheme {
                    ChatDetailScreen(
                        chat = sampleChat,
                        messages = emptyList(),
                        streamingText = null,
                        isGenerating = false,
                        errorMessage = null,
                        triggerBanner = null,
                        isAutoSpeakEnabled = false,
                        isSpeaking = false,
                        bufferMetrics = com.example.cache.BufferMetrics(),
                        hasMoreOlderMessages = false,
                        isLoadingOlder = false,
                        onBack = {},
                        onSendMessage = { prompt -> dispatchedPrompt = prompt },
                        onToggleAutoSpeak = {},
                        onSpeakText = {},
                        onStopSpeaking = {},
                        onClearHistory = {},
                        onEditChat = {},
                        onLoadOlderMessages = {},
                        onOpenBufferBridgeDialog = {},
                        onDismissTriggerBanner = {},
                        stagedAttachment = fakeVideoAttachment,
                        attachedImageUri = fakeVideoAttachment.uri
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("send_message_button")
                .assertIsDisplayed()
                .assertIsEnabled()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()

            assertNotNull("Send must fire even when inputText is blank if media is staged", dispatchedPrompt)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun vadSilenceCutoffAndAmbientNoiseFloorOffset_applyToBothWakeAndActiveVad() {
        val testDispatcher = StandardTestDispatcher()
        val scope = TestScope(testDispatcher)
        val coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            mainDispatcher = testDispatcher,
            dictationSilenceThresholdMsProvider = {
                AppSettingsManager.getDictationSilenceThresholdSec(context) * 1000L
            },
            ambientNoiseFloorOffsetDbProvider = {
                AppSettingsManager.ambientNoiseFloorOffsetDbState.value
            }
        )
        try {
            // Extended 10s silence timeout propagates to RecognizerIntent in dictation mode
            AppSettingsManager.setDictationSilenceThresholdSec(context, 10)
            val dictationIntent = coordinator.createRecognizerIntent(forDictation = true)
            val possiblySilence = dictationIntent.getLongExtra(
                android.speech.RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                0L
            )
            assertTrue("Expected extended dictation silence >= 10000ms, got $possiblySilence", possiblySilence >= 10_000L)

            // Ambient Noise Floor Offset elevates active VAD gate AND wake-word RMS floor
            AppSettingsManager.setAmbientNoiseFloorOffsetDb(context, 0f)
            val baselineGate = coordinator.resolveActiveVadRmsGate()
            assertTrue(coordinator.isActiveVadSpeechAboveNoiseFloor(3.0f))

            val fanHumSampleAmp = 15 // ~23.2 dB RMS: above Balanced 18 dB floor, below 34 dB (18 + 16 dB) industrial fan floor
            val pcmFrame = ByteArray(3200)
            var sIdx = 0
            while (sIdx + 1 < pcmFrame.size) {
                val sampleVal = if ((sIdx / 2) % 20 < 10) fanHumSampleAmp else -fanHumSampleAmp
                pcmFrame[sIdx] = (sampleVal and 0xFF).toByte()
                pcmFrame[sIdx + 1] = ((sampleVal shr 8) and 0xFF).toByte()
                sIdx += 2
            }

            AppSettingsManager.setAmbientNoiseFloorOffsetDb(context, 0f)
            val quietWakeTelemetry = LocalKeywordSpotterEngine.evaluatePcmAudioFrame(
                pcmBytes = pcmFrame,
                customWakePhrase = "hey gemi"
            )

            AppSettingsManager.setAmbientNoiseFloorOffsetDb(context, 16f)
            val highFanGate = coordinator.resolveActiveVadRmsGate()
            assertTrue("Fan offset must raise active VAD RMS gate ($highFanGate > $baselineGate)", highFanGate > baselineGate)
            assertFalse("Fan hum at 3.0 RMS must be suppressed when 16 dB fan offset is active", coordinator.isActiveVadSpeechAboveNoiseFloor(3.0f))

            val noisyWakeTelemetry = LocalKeywordSpotterEngine.evaluatePcmAudioFrame(
                pcmBytes = pcmFrame,
                customWakePhrase = "hey gemi"
            )
            assertTrue(
                "Fan noise offset (+16 dB) must lower wake acoustic energy score for ~23 dB fan hum (${noisyWakeTelemetry.acousticEnergyScore} < ${quietWakeTelemetry.acousticEnergyScore})",
                noisyWakeTelemetry.acousticEnergyScore < quietWakeTelemetry.acousticEnergyScore
            )
            assertEquals(16f, AppSettingsManager.ambientNoiseFloorOffsetDbState.value, 0.01f)
        } finally {
            coordinator.destroy()
        }
    }

    @Test
    fun nearMissLogCopyExport_andManualSyncNowFlushButtons_meet48dpAndDispatch() {
        WakeNearMissDiagnosticsRegistry.recordEvaluation(
            heardText = "hey jimmy",
            matchedOrClosestPhrase = "hey gemi",
            confidenceScore = 0.72f,
            threshold = 0.80f,
            peakRmsDb = 58f,
            outcome = WakeEvaluationOutcome.NEAR_MISS,
            ambientNoiseOffsetDb = 6f
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            Shadows.shadowOf(activity).clearNextStartedActivities()

            var homeFlushClicks = 0
            activity.setContent {
                GeminiWakeTheme {
                    androidx.compose.foundation.layout.Column {
                        HomeScreen(
                            chats = emptyList(),
                            isListening = false,
                            audioRmsDb = 0f,
                            statusMessage = "Standby",
                            lastHeardText = "",
                            onToggleListening = {},
                            onSelectChat = {},
                            onCreateChat = {},
                            onEditChat = {},
                            onDeleteChat = {},
                            onSetDefaultWakeChat = {},
                            onOpenWakeSettings = {},
                            onOpenImportDialog = {},
                            onFlushToCloud = { homeFlushClicks++ }
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("home_top_bar_sync_now_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()
            assertEquals(1, homeFlushClicks)

            // Verify Near-Miss Log Copy & Export card actions
            activity.setContent {
                val entries by WakeNearMissDiagnosticsRegistry.entriesFlow.collectAsState()
                GeminiWakeTheme {
                    WakeNearMissDiagnosticsCard(
                        entries = entries,
                        onClearEntries = { WakeNearMissDiagnosticsRegistry.clear() }
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("diagnostics_near_miss_copy_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()

            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipText = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
            assertTrue(clipText.contains("GEMI WAKE NEAR-MISS"))
            assertTrue(clipText.contains("hey jimmy"))

            composeTestRule.onNodeWithTag("diagnostics_near_miss_export_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()

            val exportIntent = Shadows.shadowOf(activity).nextStartedActivity
            assertNotNull("Export Near-Miss Log must launch chooser intent", exportIntent)
            assertEquals(Intent.ACTION_CHOOSER, exportIntent.action)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
