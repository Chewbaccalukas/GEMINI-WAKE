package com.example.voice

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.ui.components.OfflineVoiceSynthesisModeCard
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class OfflineVoicePreCacheAndModeSwitchTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
        AppSettingsManager.setOfflineVoiceSynthesisModeEnabled(context, false)
        OfflineVoicePreCacheWorker.resetForTesting()
        File(context.filesDir, "tts_voice_packs").deleteRecursively()
        AppSettingsManager.setDownloadedTtsVoicePacks(context, emptySet())
    }

    @After
    fun tearDown() {
        AppSettingsManager.setOfflineVoiceSynthesisModeEnabled(context, false)
        OfflineVoicePreCacheWorker.resetForTesting()
        File(context.filesDir, "tts_voice_packs").deleteRecursively()
        AppSettingsManager.setDownloadedTtsVoicePacks(context, emptySet())
    }

    @Test
    fun bootReceiver_andPreCacheWorker_cacheAllOfflineVoiceModels_withIncrementalProgress() = runBlocking {
        // 1. Boot receiver dispatches enqueuePreCacheOnBootOrStart cleanly
        val receiver = OfflineVoiceBootReceiver()
        receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))

        val afterBootEnqueue = OfflineVoicePreCacheWorker.preCacheState.value
        assertTrue(
            "Boot receiver should transition pre-cache state out of default 0-progress state",
            afterBootEnqueue.status == OfflineVoicePreCacheStatus.CACHING ||
                afterBootEnqueue.status == OfflineVoicePreCacheStatus.COMPLETED
        )

        // 2. Worker suspension execution caches all offline voice packs on disk and reports progress -> 100%
        val observedFractions = mutableListOf<Float>()
        val finalState = OfflineVoicePreCacheWorker.preCacheAllOfflineVoiceModels(context) { progress ->
            observedFractions.add(progress.progressFraction)
        }

        val expectedOfflineCount = TextToSpeechManager.RECOMMENDED_CLOUD_NEURAL_VOICE_PACKS.count {
            it.supportsOfflineSynthesis
        }
        assertTrue(expectedOfflineCount > 0)
        assertEquals(OfflineVoicePreCacheStatus.COMPLETED, finalState.status)
        assertEquals(expectedOfflineCount, finalState.cachedCount)
        assertEquals(expectedOfflineCount, finalState.totalCount)
        assertEquals(1f, finalState.progressFraction, 0.001f)
        assertEquals(100, finalState.progressPercent)
        assertTrue(observedFractions.last() == 1f)
    }

    @Test
    fun settingsScreen_material3Switch_togglesOnlineNeuralAndOffline_withProgressBarOnNote20() {
        var selectedEngineMode by mutableStateOf(VoiceEngineMode.GEMINI_ORION)
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            activityController.get().setContent {
                GeminiWakeTheme {
                    SettingsScreen(
                        chats = emptyList(),
                        configuredWakeWords = emptyList(),
                        wakeWordSensitivity = 0.78f,
                        isListening = false,
                        isHandsFreeActive = false,
                        voiceEngineMode = selectedEngineMode,
                        onSetVoiceEngineMode = { selectedEngineMode = it },
                        onBack = {},
                        onSetWakeWordSensitivity = {}
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_lazy_column")
                .performScrollToKey("settings_voice_output_item")
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_voice_synthesis_mode_card")
                .performScrollTo()
                .assertIsDisplayed()
            composeTestRule.onNodeWithTag("settings_voice_synthesis_mode_status_badge")
                .assertTextContains("Online Neural")
            composeTestRule.onNodeWithTag("settings_voice_synthesis_mode_switch")
                .assertIsOff()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()

            // Verify switching to Pre-Cached Offline updates mode, state, and renders progress bar
            assertEquals(VoiceEngineMode.SYSTEM_TTS, selectedEngineMode)
            assertTrue(AppSettingsManager.isOfflineVoiceSynthesisModeEnabled(context))
            composeTestRule.onNodeWithTag("settings_voice_synthesis_mode_switch")
                .assertIsOn()
            composeTestRule.onNodeWithTag("settings_voice_synthesis_mode_status_badge")
                .assertTextContains("Pre-Cached Offline")
            composeTestRule.onNodeWithTag("settings_offline_voice_precache_progress_container")
                .performScrollTo()
                .assertIsDisplayed()
            composeTestRule.onNodeWithTag("settings_offline_voice_precache_progress_bar")
                .assertIsDisplayed()

            // Toggle back to Online Neural
            composeTestRule.onNodeWithTag("settings_voice_synthesis_mode_switch")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()

            assertEquals(VoiceEngineMode.GEMINI_ORION, selectedEngineMode)
            assertFalse(AppSettingsManager.isOfflineVoiceSynthesisModeEnabled(context))
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-xhdpi")
    fun offlineVoiceCard_displaysGranularProgressPercentage_onIdeaTabGen2() {
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            activityController.get().setContent {
                GeminiWakeTheme {
                    OfflineVoiceSynthesisModeCard(
                        isOfflineModeSelected = true,
                        onToggleOfflineMode = {},
                        preCacheStateOverride = OfflineVoicePreCacheState(
                            status = OfflineVoicePreCacheStatus.CACHING,
                            progressFraction = 0.65f,
                            cachedCount = 2,
                            totalCount = 3,
                            activeModelTitle = "Caching Offline Neural US…"
                        )
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("settings_voice_synthesis_mode_switch")
                .assertIsOn()
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("settings_offline_voice_precache_progress_bar")
                .assertIsDisplayed()
            composeTestRule.onNodeWithTag("settings_offline_voice_precache_percent_text")
                .assertTextContains("65% (2/3)")
            composeTestRule.onNodeWithTag("settings_offline_voice_precache_trigger_button")
                .assertHeightIsAtLeast(48.dp)
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
