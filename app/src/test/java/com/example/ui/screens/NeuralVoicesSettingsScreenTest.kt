package com.example.ui.screens

import android.content.Context
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.AppRoutes
import com.example.AppRoutes.toAppRoute
import com.example.Screen
import com.example.data.model.ChatSession
import com.example.ui.components.SettingsDiagnosticsTabContent
import com.example.ui.diagnostics.UiRoutingDiagnosticScanner
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.voice.NeuralVoicePackManager
import com.example.voice.TextToSpeechManager
import com.example.voice.TtsEngineCatalogState
import com.example.voice.TtsEngineOptionUi
import com.example.voice.TtsVoiceOptionUi
import com.example.voice.VoicePackCloudSyncManager
import com.example.voice.VoicePackInstallPhase
import com.example.voice.VoicePackSyncMetadata
import java.io.File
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class NeuralVoicesSettingsScreenTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
        AppSettingsManager.setDownloadedTtsVoicePacks(context, emptySet())
        AppSettingsManager.setSelectedTtsEngine(context, TextToSpeechManager.GOOGLE_TTS_PACKAGE)
        AppSettingsManager.setSelectedTtsVoiceName(context, "en-us-x-iom-local")
        AppSettingsManager.setTtsSpeechRate(context, 1.02f)
        AppSettingsManager.setTtsSpeechPitch(context, 1.00f)
        NeuralVoicePackManager.resetForTesting()
        VoicePackCloudSyncManager.resetForTesting(context)
    }

    @After
    fun tearDown() {
        File(context.filesDir, "tts_voice_packs").deleteRecursively()
        NeuralVoicePackManager.resetForTesting()
        VoicePackCloudSyncManager.resetForTesting(context)
    }

    private fun seedMockTtsCatalog() {
        TextToSpeechManager.updateSharedCatalogForTesting(
            TtsEngineCatalogState(
                activeEnginePackage = TextToSpeechManager.GOOGLE_TTS_PACKAGE,
                activeEngineLabel = "Google Speech Services",
                availableEngines = listOf(
                    TtsEngineOptionUi(TextToSpeechManager.GOOGLE_TTS_PACKAGE, "Google Speech Services"),
                    TtsEngineOptionUi("com.samsung.SMT", "Samsung TTS Engine")
                ),
                isInitialized = true,
                isVoiceDataMissing = false,
                voices = listOf(
                    TtsVoiceOptionUi(
                        name = "en-us-x-iom-local",
                        displayLabel = "IOM • Neural / HQ (Local) — English (United States)",
                        localeTag = "en-US",
                        quality = Voice.QUALITY_VERY_HIGH,
                        latency = Voice.LATENCY_LOW,
                        isNetworkRequired = false,
                        isInstalled = true,
                        isNeuralOrHighQuality = true
                    ),
                    TtsVoiceOptionUi(
                        name = "en-gb-x-gba-local",
                        displayLabel = "GBA • Neural / HQ (Local) — English (United Kingdom)",
                        localeTag = "en-GB",
                        quality = Voice.QUALITY_HIGH,
                        latency = Voice.LATENCY_LOW,
                        isNetworkRequired = false,
                        isInstalled = true,
                        isNeuralOrHighQuality = true
                    ),
                    TtsVoiceOptionUi(
                        name = "en-au-x-aua-uninstalled",
                        displayLabel = "AUA • Neural / HQ (Cloud) — English (Australia)",
                        localeTag = "en-AU",
                        quality = Voice.QUALITY_VERY_HIGH,
                        latency = Voice.LATENCY_NORMAL,
                        isNetworkRequired = true,
                        isInstalled = false,
                        isNeuralOrHighQuality = true
                    )
                ),
                selectedVoiceName = "en-us-x-iom-local"
            )
        )
    }

    @Test
    fun voicePackManager_downloadsCachesWavAndManifest_activatesAndRemovesCleanly() = runBlocking {
        seedMockTtsCatalog()
        val pack = TextToSpeechManager.RECOMMENDED_CLOUD_NEURAL_VOICE_PACKS.first {
            it.voiceId == "en-gb-x-gbd-local"
        }

        val state = NeuralVoicePackManager.downloadAdditionalVoicePack(context, pack)
        assertEquals(VoicePackInstallPhase.DOWNLOADED, state.phase)
        assertTrue("Expected cached bytes on disk > 44 (WAV header + PCM + JSON)", state.cachedBytesOnDisk > 44L)
        assertTrue(File(state.localDirectoryPath, "voice_pack_manifest.json").exists())
        assertTrue(File(state.localDirectoryPath, "voice_check_reference_24khz.wav").exists())
        assertTrue(pack.voiceId in AppSettingsManager.getDownloadedTtsVoicePacks(context))

        val installIntent = TextToSpeechManager.buildInstallVoiceDataIntent(context, TextToSpeechManager.GOOGLE_TTS_PACKAGE)
        assertTrue(
            installIntent.action == TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA ||
                installIntent.action == "com.android.settings.TTS_SETTINGS"
        )

        NeuralVoicePackManager.removeDownloadedVoicePack(context, pack.voiceId)
        assertFalse(pack.voiceId in AppSettingsManager.getDownloadedTtsVoicePacks(context))
        assertEquals(
            VoicePackInstallPhase.NOT_DOWNLOADED,
            NeuralVoicePackManager.packStates.value[pack.voiceId]?.phase
        )
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun note20_listsVoices_enforcesUninstalledGuard_downloadsAdditionalPack_andPreviews() {
        seedMockTtsCatalog()
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            var installerLaunchedForPkg: String? = null
            var lastPreviewedPhrase: String? = null
            var backPressed = false

            activityController.get().setContent {
                GeminiWakeTheme {
                    NeuralVoicesSettingsScreen(
                        onBack = { backPressed = true },
                        onInstallSystemVoiceDataOverride = { pkg -> installerLaunchedForPkg = pkg },
                        onPreviewPhraseOverride = { phrase -> lastPreviewedPhrase = phrase }
                    )
                }
            }
            composeTestRule.waitForIdle()

            // Verify >= 48dp accessible touch targets on Galaxy Note 20 5G (SM-N981U)
            composeTestRule.onNodeWithTag("neural_voices_back_button")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("neural_voices_preview_active_button")
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("neural_voices_launch_system_installer_button")
                .assertHeightIsAtLeast(48.dp)

            // Trigger live preview
            composeTestRule.onNodeWithTag("neural_voices_preview_active_button").performClick()
            composeTestRule.waitForIdle()
            assertTrue(lastPreviewedPhrase?.contains("Neural voice synthesis") == true)

            // Scroll to installed UK voice and select it
            composeTestRule.onNodeWithTag("neural_voices_lazy_column")
                .performScrollToKey("sys_voice_en-gb-x-gba-local")
            composeTestRule.onNodeWithTag("neural_voice_select_en-gb-x-gba-local")
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()
            assertEquals("en-gb-x-gba-local", AppSettingsManager.getSelectedTtsVoiceName(context))

            // Scroll to uninstalled AU voice -> clicking Install TTS Data triggers installer without assigning uninstalled voice
            composeTestRule.onNodeWithTag("neural_voices_lazy_column")
                .performScrollToKey("sys_voice_en-au-x-aua-uninstalled")
            composeTestRule.onNodeWithTag("neural_voice_install_en-au-x-aua-uninstalled")
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()
            assertEquals(TextToSpeechManager.GOOGLE_TTS_PACKAGE, installerLaunchedForPkg)
            assertEquals("en-gb-x-gba-local", AppSettingsManager.getSelectedTtsVoiceName(context))

            // Filter by search query for a downloadable voice pack and download it
            composeTestRule.onNodeWithTag("neural_voices_lazy_column")
                .performScrollToKey("neural_voices_search_filter_card")
            composeTestRule.onNodeWithTag("neural_voices_search_input")
                .performTextReplacement("es-US")
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("neural_voices_lazy_column")
                .performScrollToKey("dl_pack_es-us-x-sfb-local")
            composeTestRule.onNodeWithTag("voice_pack_primary_action_es-us-x-sfb-local")
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()

            // Wait briefly for IO coroutine to finish local pack staging
            val deadline = System.currentTimeMillis() + 3_000L
            while (
                "es-us-x-sfb-local" !in AppSettingsManager.getDownloadedTtsVoicePacks(context) &&
                System.currentTimeMillis() < deadline
            ) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(25)
            }
            composeTestRule.waitForIdle()
            assertTrue("es-us-x-sfb-local" in AppSettingsManager.getDownloadedTtsVoicePacks(context))

            // Verify back button invokes onBack
            composeTestRule.onNodeWithTag("neural_voices_back_button").performClick()
            composeTestRule.waitForIdle()
            assertTrue(backPressed)
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun ideaTabGen2_rendersTwoPaneLayout_andSettingsGatewayNavigatesCleanly() {
        seedMockTtsCatalog()

        // Verify AppRoutes & UiRoutingDiagnosticScanner registration
        assertTrue(AppRoutes.isValidRoute(AppRoutes.NEURAL_VOICES_SETTINGS))
        assertTrue(AppRoutes.isValidRoute(AppRoutes.NEURAL_VOICES_SETTINGS_ALT))
        assertEquals(AppRoutes.NEURAL_VOICES_SETTINGS, Screen.NeuralVoicesSettings.toAppRoute())
        val auditReport = UiRoutingDiagnosticScanner.runFullAudit(activeScreen = Screen.NeuralVoicesSettings)
        assertTrue("Expected all UI route & 48dp touch target checks to pass", auditReport.allPassed)

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            var showingNeuralVoices by mutableStateOf(false)
            val sampleChats = listOf(ChatSession(id = 1L, title = "IdeaTab Workbench", wakeWord = "hey gemini"))

            activityController.get().setContent {
                GeminiWakeTheme {
                    if (showingNeuralVoices) {
                        NeuralVoicesSettingsScreen(
                            onBack = { showingNeuralVoices = false }
                        )
                    } else {
                        SettingsScreen(
                            chats = sampleChats,
                            configuredWakeWords = emptyList(),
                            wakeWordSensitivity = 0.78f,
                            isListening = false,
                            isHandsFreeActive = false,
                            onBack = {},
                            onSetWakeWordSensitivity = {},
                            onOpenNeuralVoicesSettings = { showingNeuralVoices = true }
                        )
                    }
                }
            }
            composeTestRule.waitForIdle()

            // Scroll to Neural Voices gateway card in SettingsScreen and open NeuralVoicesSettingsScreen
            composeTestRule.onNodeWithTag("settings_lazy_column")
                .performScrollToKey("settings_neural_voices_gateway_item")
            composeTestRule.onNodeWithTag("settings_open_neural_voices_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()

            // On Lenovo IdeaTab Gen 2 (1280x800dp), verify canonical 2-pane studio + catalog layout is active
            composeTestRule.onNodeWithTag("neural_voices_two_pane_layout").assertIsDisplayed()
            composeTestRule.onNodeWithTag("neural_voices_engine_studio_card").assertIsDisplayed()
            composeTestRule.onNodeWithTag("neural_voices_lazy_column").assertIsDisplayed()
            assertEquals(
                1,
                composeTestRule.onAllNodesWithTag("neural_voice_item_en-us-x-iom-local").fetchSemanticsNodes().size
            )

            // Back button returns to SettingsScreen
            composeTestRule.onNodeWithTag("neural_voices_back_button").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("settings_lazy_column").assertIsDisplayed()
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun syncAvailableBadge_rendersOnNeuralVoicesScreenAndDiagnosticsTab_whenRemotePackMissing() {
        seedMockTtsCatalog()
        VoicePackCloudSyncManager.applyRemoteSnapshot(
            context = context,
            remote = VoicePackSyncMetadata(
                userId = "sync_test_user",
                downloadedPackIds = listOf("en-gb-x-gbd-local"),
                activeVoicePersona = "en-gb-x-gbd-local",
                regionalLanguageTag = "en-GB",
                originatingDeviceLabel = "Lenovo IdeaTab Gen 2",
                updatedAtMs = System.currentTimeMillis() + 10_000L
            )
        )

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            var showDiagnostics by mutableStateOf(false)
            activityController.get().setContent {
                GeminiWakeTheme {
                    if (showDiagnostics) {
                        SettingsDiagnosticsTabContent()
                    } else {
                        NeuralVoicesSettingsScreen(onBack = {})
                    }
                }
            }
            composeTestRule.waitForIdle()

            // 1. NeuralVoicesSettingsScreen displays top banner Sync Available pill, pull button, and card badge
            composeTestRule.onNodeWithTag("neural_voices_cloud_sync_banner").assertIsDisplayed()
            composeTestRule.onNodeWithTag("neural_voices_sync_available_pill").assertIsDisplayed()
            composeTestRule.onNodeWithTag("neural_voices_pull_synced_packs_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)

            composeTestRule.onNodeWithTag("neural_voices_lazy_column")
                .performScrollToKey("dl_pack_en-gb-x-gbd-local")
            composeTestRule.onNodeWithTag("voice_pack_sync_available_en-gb-x-gbd-local")
                .assertIsDisplayed()

            // 2. SettingsDiagnosticsTabContent displays Sync Available badge & Pull Synced button
            showDiagnostics = true
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("settings_diagnostics_tab_content")
                .performScrollToKey("diagnostics_voice_pack_cloud_sync_card")
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("diagnostics_voice_pack_cloud_sync_card").assertIsDisplayed()
            composeTestRule.onNodeWithTag("diagnostics_voice_pack_sync_available_badge").assertIsDisplayed()
            composeTestRule.onNodeWithTag("diagnostics_voice_pack_pull_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
        } finally {
            activityController.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
