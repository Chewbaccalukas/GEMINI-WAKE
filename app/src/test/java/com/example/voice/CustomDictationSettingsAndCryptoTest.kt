package com.example.voice

import android.app.Application
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.AppRoutes
import com.example.Screen
import com.example.ui.components.SettingsSectionTab
import com.example.ui.diagnostics.SettingsFilterCategory
import com.example.ui.diagnostics.SettingsSearchMatcher
import com.example.ui.diagnostics.UiRoutingDiagnosticScanner
import com.example.ui.screens.CustomDictationSettingsScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CustomDictationSettingsAndCryptoTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(app)
        CustomDictationManager.wipeAllEncryptedPatterns(app)
    }

    @After
    fun tearDown() {
        CustomDictationManager.wipeAllEncryptedPatterns(app)
    }

    private fun synthesizeSpeechLikePcm(
        durationMs: Int = 900,
        carrierHz: Double = 240.0,
        burstEnvelope: Boolean = true
    ): ByteArray {
        val sampleRate = CustomDictationManager.SAMPLE_RATE_HZ
        val totalSamples = (sampleRate * durationMs) / 1000
        val pcm = ByteArray(totalSamples * 2)
        for (i in 0 until totalSamples) {
            val t = i.toDouble() / sampleRate.toDouble()
            val env = if (burstEnvelope) {
                // Two-syllable cadence modulation
                val p = t / (durationMs / 1000.0)
                when {
                    p in 0.10..0.38 -> 0.85
                    p in 0.48..0.82 -> 0.65
                    else -> 0.04
                }
            } else {
                0.75
            }
            val sampleVal = (sin(2.0 * PI * carrierHz * t) * 18000.0 * env).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
            pcm[i * 2] = (sampleVal.toInt() and 0xFF).toByte()
            pcm[i * 2 + 1] = ((sampleVal.toInt() shr 8) and 0xFF).toByte()
        }
        return pcm
    }

    @Test
    fun encryptedPatternStorage_encryptsAtRest_andRoundTripsInMemory() {
        val added = CustomDictationManager.addOrUpdateWord(
            context = app,
            wordOrPhrase = "Tellinor",
            aliasesCsvOrList = "tell in or, telinor"
        ).getOrThrow()

        val rawPcm = synthesizeSpeechLikePcm(durationMs = 850, carrierHz = 260.0)
        val pattern = CustomDictationManager.recordEncryptedPattern(
            context = app,
            wordId = added.id,
            rawAudioBytes = rawPcm
        ).getOrThrow()

        val vaultDir = File(app.filesDir, "custom_dictation_vault")
        val encPatternFile = File(File(vaultDir, "patterns"), pattern.encryptedFileName)
        val manifestEncFile = File(vaultDir, "custom_dictation_manifest.enc")

        assertTrue("Encrypted pattern file must exist", encPatternFile.exists())
        assertTrue("Encrypted manifest file must exist", manifestEncFile.exists())

        val onDiskCiphertext = encPatternFile.readBytes()
        assertFalse(
            "Stored pattern bytes must be AES-256-GCM encrypted and differ from plaintext PCM",
            onDiskCiphertext.contentEquals(rawPcm)
        )
        val manifestText = manifestEncFile.readBytes().toString(Charsets.UTF_8)
        assertFalse(
            "Manifest on disk must be encrypted and must not leak plaintext word 'Tellinor'",
            manifestText.contains("Tellinor")
        )

        val decryptedPcm = CustomDictationManager.decryptPatternPcmInMemory(app, pattern).getOrThrow()
        assertArrayEquals("In-memory decrypted PCM must match original recording", rawPcm, decryptedPcm)

        val trained = CustomDictationManager.trainWordModel(app, added.id).getOrThrow()
        assertTrue("Word must be marked trained after model calibration", trained.isTrained)
        assertEquals(1, trained.patterns.size)
        assertTrue("Centroid vector must be populated", trained.centroidVector.isNotEmpty())
    }

    @Test
    fun trainedPatternRecognition_andTranscriptAdaptation_matchesAcousticAndAliases() {
        val word = CustomDictationManager.addOrUpdateWord(
            context = app,
            wordOrPhrase = "S-Pen Telemetry",
            aliasesCsvOrList = "espen telemetry, s pen telemetry",
            confidenceThreshold = 0.70f
        ).getOrThrow()

        val take1 = synthesizeSpeechLikePcm(durationMs = 900, carrierHz = 240.0, burstEnvelope = true)
        val take2 = synthesizeSpeechLikePcm(durationMs = 920, carrierHz = 245.0, burstEnvelope = true)
        CustomDictationManager.recordEncryptedPattern(app, word.id, take1).getOrThrow()
        CustomDictationManager.recordEncryptedPattern(app, word.id, take2).getOrThrow()
        CustomDictationManager.trainWordModel(app, word.id).getOrThrow()

        // Acoustic pattern recognition on fresh similar spoken utterance
        val probe = synthesizeSpeechLikePcm(durationMs = 910, carrierHz = 242.0, burstEnvelope = true)
        val match = CustomDictationManager.recognizeAudioPcm(app, probe)
        assertNotNull("Probe matching trained cadence must be recognized", match)
        assertEquals("S-Pen Telemetry", match!!.wordOrPhrase)
        assertTrue("Match score ${match.score} must exceed threshold", match.score >= 0.70f)

        // Alias & fuzzy dictation transcript adaptation
        val adapted = CustomDictationManager.adaptDictationTranscript(
            context = app,
            rawTranscript = "please open espen telemetry dashboard",
            audioPcmOpt = probe
        )
        assertEquals("please open S-Pen Telemetry dashboard", adapted.adaptedTranscript)
        assertTrue(adapted.matchedWords.contains("S-Pen Telemetry"))

        val updated = CustomDictationManager.ensureLoaded(app).first { it.id == word.id }
        assertEquals(1, updated.recognitionHitCount)
    }

    @Test
    fun settingsScreen_replacesOldDictationSection_andRoutesToCustomDictation() {
        assertTrue(AppRoutes.isValidRoute(AppRoutes.CUSTOM_DICTATION_SETTINGS))
        assertTrue(AppRoutes.isValidRoute(AppRoutes.CUSTOM_DICTATION_SETTINGS_ALT))
        assertTrue(
            SettingsSearchMatcher.matchesCard(
                cardId = "custom_dictation_gateway",
                query = "custom dictation encrypted",
                selectedCategory = SettingsFilterCategory.VOICE_AUDIO
            )
        )
        val audit = UiRoutingDiagnosticScanner.runFullAudit(Screen.CustomDictationSettings)
        assertTrue("UI routing diagnostic audit must pass all checks", audit.allPassed)

        var openedCustomDictation = false
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent {
                GeminiWakeTheme {
                    SettingsScreen(
                        chats = emptyList(),
                        configuredWakeWords = emptyList(),
                        wakeWordSensitivity = 0.78f,
                        isListening = false,
                        isHandsFreeActive = false,
                        isSleepMode = false,
                        sleepModeReason = "",
                        audioRmsDb = 0f,
                        statusMessage = "Idle",
                        lastHeardText = "",
                        dictateTrigger = "Dictate",
                        sendTrigger = "Send",
                        heartbeatTrigger = "Heartbeat",
                        initialTab = SettingsSectionTab.GENERAL_SETTINGS,
                        onBack = {},
                        onSetWakeWordSensitivity = {},
                        onOpenCustomDictationSettings = { openedCustomDictation = true }
                    )
                }
            }
            composeTestRule.waitForIdle()

            // Verify old inline dictation settings are no longer rendered inside SettingsScreen
            assertEquals(
                0,
                composeTestRule.onAllNodesWithTag("settings_dictation_silence_section").fetchSemanticsNodes().size
            )
            assertEquals(
                0,
                composeTestRule.onAllNodesWithTag("settings_auto_send_manual_mic_row").fetchSemanticsNodes().size
            )

            composeTestRule.onNode(hasScrollToNodeAction())
                .performScrollToNode(hasTestTag("settings_open_custom_dictation_button"))
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("settings_open_custom_dictation_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeTestRule.waitForIdle()
            assertTrue(openedCustomDictation)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun customDictationSettingsScreen_tabletTwoPaneAndTrainingFlow_worksCleanly() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val resConfig: Configuration = controller.get().resources.configuration
            assertTrue(resConfig.screenWidthDp >= 840)

            controller.get().setContent {
                GeminiWakeTheme {
                    CustomDictationSettingsScreen(
                        onBack = {}
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("custom_dictation_back_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("custom_dictation_vault_card")
                .assertIsDisplayed()
            composeTestRule.onNodeWithTag("custom_dictation_add_word_button")
                .assertHeightIsAtLeast(48.dp)

            composeTestRule.onNodeWithTag("custom_dictation_word_input")
                .performTextInput("KuberBench")
            composeTestRule.onNodeWithTag("custom_dictation_aliases_input")
                .performTextInput("cooper bench")
            composeTestRule.onNodeWithTag("custom_dictation_add_word_button")
                .performClick()
            composeTestRule.waitForIdle()

            val words = CustomDictationManager.ensureLoaded(app)
            assertEquals(1, words.size)
            assertEquals("KuberBench", words.first().wordOrPhrase)

            composeTestRule.onNodeWithTag("custom_dictation_record_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("custom_dictation_train_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)

            // Record sample via storage manager & trigger transcript verification UI
            val samplePcm = synthesizeSpeechLikePcm(durationMs = 800, carrierHz = 250.0)
            CustomDictationManager.recordEncryptedPattern(app, words.first().id, samplePcm).getOrThrow()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("custom_dictation_train_button")
                .performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNode(hasTestTag("custom_dictation_right_pane_list"))
                .performScrollToNode(hasTestTag("custom_dictation_test_input"))
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("custom_dictation_test_input")
                .performTextInput("launch cooper bench diagnostics")
            composeTestRule.onNodeWithTag("custom_dictation_test_text_button")
                .performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("custom_dictation_test_result_banner")
                .assertIsDisplayed()
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
