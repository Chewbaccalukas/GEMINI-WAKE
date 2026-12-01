package com.example.voice

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ChatMessage
import com.example.ui.components.GlobalTopBarSyncStatusIndicator
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.GeminiModelTier
import com.example.util.RoomFirestoreSyncState
import com.example.util.RoomFirestoreSyncStatusMonitor
import com.example.util.RoomFirestoreSyncStatusSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class PredictiveTtsAndSyncStatusTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
        PredictiveNeuralTtsPreloader.resetForTest(context)
        RoomFirestoreSyncStatusMonitor.resetForTest()
        BatterySaverMonitorWorker.resetTestingOverrides()
        AppSettingsManager.setOfflineQuestQueueingEnabled(context, false)
    }

    @After
    fun tearDown() {
        composeTestRule.mainClock.autoAdvance = true
        PredictiveNeuralTtsPreloader.resetForTest(context)
        RoomFirestoreSyncStatusMonitor.resetForTest()
        BatterySaverMonitorWorker.resetTestingOverrides()
        AppSettingsManager.setOfflineQuestQueueingEnabled(context, false)
        AppSettingsManager.setSelectedTtsEngine(context, AppSettingsManager.DEFAULT_SELECTED_TTS_ENGINE)
        AppSettingsManager.setSelectedTtsVoiceName(context, AppSettingsManager.DEFAULT_SELECTED_TTS_VOICE_NAME)
        AppSettingsManager.setTtsSpeechRate(context, AppSettingsManager.DEFAULT_TTS_SPEECH_RATE)
        AppSettingsManager.setTtsSpeechPitch(context, AppSettingsManager.DEFAULT_TTS_SPEECH_PITCH)
    }

    @Test
    fun predictiveTtsPreloader_predictsFromOfflineGemini_prewarmsUnder300ms_andPreservesSettleLocks() = runBlocking {
        // Tier-1 locked 300ms post-TTS settle buffer invariants must remain untouched
        assertEquals(300L, WakeWordManager.POST_TTS_SETTLE_BUFFER_MS)
        assertEquals(300L, TextToSpeechManager.ACOUSTIC_SETTLING_DELAY_MS)
        assertEquals(300L, AudioStateMediator.POST_TTS_SETTLE_BUFFER_MS)

        val history = listOf(
            ChatMessage(id = 1L, chatId = 1L, sender = "user", content = "Summarize my battery saver voice config"),
            ChatMessage(
                id = 2L,
                chatId = 1L,
                sender = "gemini",
                content = "Offline battery saver keeps microphone standby clean and fast."
            )
        )

        val warmed = PredictiveNeuralTtsPreloader.prewarmAfterTurnSuspend(
            context = context,
            systemInstruction = "You are Gemi, an expert workbench assistant.",
            history = history,
            latestAssistantReply = history.last().content,
            activeModelTier = GeminiModelTier.STANDARD,
            isTtsCurrentlySpeaking = { false },
            synthesizer = { _, _, outFile ->
                outFile.writeBytes(buildValidDummyWavBytes())
                true
            }
        )

        assertTrue("Expected at least 1 predicted candidate pre-warmed", warmed >= 1)
        val cacheDir = File(context.cacheDir, PredictiveNeuralTtsPreloader.CACHE_DIR_NAME)
        val wavFiles = cacheDir.listFiles()?.filter { it.extension == "wav" }.orEmpty()
        assertTrue("WAV files must exist in cacheDir/tts_prewarm_cache", wavFiles.isNotEmpty())

        val candidates = PredictiveNeuralTtsPreloader.buildPredictedOfflineResponses(
            context = context,
            systemInstruction = "You are Gemi, an expert workbench assistant.",
            history = history,
            latestAssistantReply = history.last().content,
            activeModelTier = GeminiModelTier.STANDARD
        )
        assertTrue(candidates.isNotEmpty())

        val t0 = System.nanoTime()
        val hit = PredictiveNeuralTtsPreloader.lookupReadyWav(context, candidates.first())
        val lookupMs = (System.nanoTime() - t0) / 1_000_000L
        assertNotNull("Expected cache hit for predicted offline Gemini reply", hit)
        assertTrue("Cache lookup onset must be << 300ms (was ${lookupMs}ms)", lookupMs < 300L)
    }

    @Test
    fun predictiveTtsPreloader_immediatelyInvalidatesCacheOnEngineVoiceRateOrPitchChanges() = runBlocking {
        val sampleHistory = listOf(
            ChatMessage(id = 10L, chatId = 1L, sender = "user", content = "Check quick status"),
            ChatMessage(id = 11L, chatId = 1L, sender = "gemini", content = "All subsystems online.")
        )
        val predicted = PredictiveNeuralTtsPreloader.buildPredictedOfflineResponses(
            context = context,
            systemInstruction = "Helpful assistant",
            history = sampleHistory,
            latestAssistantReply = "All subsystems online."
        ).first()

        suspend fun seedCache() {
            PredictiveNeuralTtsPreloader.prewarmAfterTurnSuspend(
                context = context,
                systemInstruction = "Helpful assistant",
                history = sampleHistory,
                latestAssistantReply = "All subsystems online.",
                synthesizer = { _, _, outFile ->
                    outFile.writeBytes(buildValidDummyWavBytes())
                    true
                }
            )
            assertNotNull(PredictiveNeuralTtsPreloader.lookupReadyWav(context, predicted))
        }

        // 1. TTS Engine change invalidates immediately
        seedCache()
        AppSettingsManager.setSelectedTtsEngine(context, "com.samsung.SMT")
        assertNull(PredictiveNeuralTtsPreloader.lookupReadyWav(context, predicted))

        // 2. TTS Voice change invalidates immediately
        seedCache()
        AppSettingsManager.setSelectedTtsVoiceName(context, "en-us-x-tpc-network")
        assertNull(PredictiveNeuralTtsPreloader.lookupReadyWav(context, predicted))

        // 3. Speech rate change invalidates immediately
        seedCache()
        AppSettingsManager.setTtsSpeechRate(context, 1.25f)
        assertNull(PredictiveNeuralTtsPreloader.lookupReadyWav(context, predicted))

        // 4. Speech pitch change invalidates immediately
        seedCache()
        AppSettingsManager.setTtsSpeechPitch(context, 0.90f)
        assertNull(PredictiveNeuralTtsPreloader.lookupReadyWav(context, predicted))

        assertTrue(PredictiveNeuralTtsPreloader.telemetry.value.invalidationCount >= 4)
    }

    @Test
    fun textToSpeechManager_prewarmedWavPlayback_requestsAndAbandonsAudioFocusOnBargeInAndStop() = runBlocking {
        val sampleHistory = listOf(
            ChatMessage(id = 20L, chatId = 2L, sender = "user", content = "Tell me the next step"),
            ChatMessage(id = 21L, chatId = 2L, sender = "gemini", content = "Ready for your command.")
        )
        val candidates = PredictiveNeuralTtsPreloader.buildPredictedOfflineResponses(
            context = context,
            systemInstruction = "Helpful workbench companion",
            history = sampleHistory,
            latestAssistantReply = "Ready for your command."
        )
        assertTrue(candidates.isNotEmpty())
        val targetPhrase = candidates.first()

        PredictiveNeuralTtsPreloader.prewarmAfterTurnSuspend(
            context = context,
            systemInstruction = "Helpful workbench companion",
            history = sampleHistory,
            latestAssistantReply = "Ready for your command.",
            synthesizer = { _, _, outFile ->
                outFile.writeBytes(buildValidDummyWavBytes())
                true
            }
        )
        val wavFile = PredictiveNeuralTtsPreloader.lookupReadyWav(context, targetPhrase)
        assertNotNull(wavFile)
        ShadowMediaPlayer.addMediaInfo(
            DataSource.toDataSource(wavFile!!.absolutePath),
            ShadowMediaPlayer.MediaInfo(450, 0)
        )

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val ttsManager = TextToSpeechManager(
            context = context,
            scope = scope,
            mainDispatcher = Dispatchers.Main.immediate
        )

        ttsManager.speak(targetPhrase, messageId = 21L)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(
            "Prewarmed cached WAV onset must be < 300ms",
            PredictiveNeuralTtsPreloader.telemetry.value.lastMeasuredOnsetLatencyMs in 0L..299L
        )

        // Barge-in & stop must unconditionally release cached playback audio focus
        ttsManager.bargeInAndStop()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(false, ttsManager.hasCachedPlaybackAudioFocus)

        ttsManager.shutdown()
        scope.cancel()
    }

    @Test
    fun roomFirestoreSyncIndicator_displaysGreenSyncedAndRedOutOfSync_andOpensQuickDialog() {
        val syncedSnapshot = RoomFirestoreSyncStatusSnapshot(
            syncState = RoomFirestoreSyncState.SYNCED,
            totalPendingCount = 0,
            isOfflineCacheMode = false,
            isNetworkConnected = true,
            statusSummary = "Room & Cloud Firestore synchronized"
        )
        RoomFirestoreSyncStatusMonitor.overrideForTest(syncedSnapshot)

        composeTestRule.mainClock.autoAdvance = false
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    GlobalTopBarSyncStatusIndicator(
                        testTag = "global_test_sync_indicator",
                        compactLabel = true
                    )
                }
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeTestRule.mainClock.advanceTimeBy(150L)

            composeTestRule.onNodeWithTag("global_test_sync_indicator")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertTextContains("Synced", substring = true)
            composeTestRule.onNodeWithTag("global_test_sync_indicator_adaptive_pill")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)

            // Mutate state to OUT_OF_SYNC (3 pending Room changes) -> red badge with count
            RoomFirestoreSyncStatusMonitor.overrideForTest(
                RoomFirestoreSyncStatusSnapshot(
                    syncState = RoomFirestoreSyncState.OUT_OF_SYNC,
                    pendingRoomChatsCount = 1,
                    pendingRoomMessagesCount = 2,
                    totalPendingCount = 3,
                    isOfflineCacheMode = false,
                    isNetworkConnected = true,
                    statusSummary = "3 local Room record(s) awaiting Cloud Firestore sync"
                )
            )
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeTestRule.mainClock.advanceTimeBy(150L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            composeTestRule.onNodeWithTag("global_test_sync_indicator")
                .assertTextContains("Sync (3)", substring = true)
                .performClick()

            Shadows.shadowOf(Looper.getMainLooper()).idle()
            composeTestRule.mainClock.advanceTimeBy(150L)
            composeTestRule.onNodeWithText("Room ↔ Cloud Firestore Sync").assertIsDisplayed()
            composeTestRule.onNodeWithTag("sync_dialog_sync_now_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("sync_dialog_offline_switch")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
        } finally {
            composeTestRule.mainClock.autoAdvance = true
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun buildValidDummyWavBytes(): ByteArray {
        val header = ByteArray(44)
        // Standard minimal 44-byte RIFF/WAVE header + 64 bytes PCM payload
        "RIFF".toByteArray().copyInto(header, 0)
        "WAVE".toByteArray().copyInto(header, 8)
        "fmt ".toByteArray().copyInto(header, 12)
        "data".toByteArray().copyInto(header, 36)
        return header + ByteArray(64) { 1 }
    }
}
