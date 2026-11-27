package com.example.voice

import android.content.Context
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.ai.GeminiRepository
import com.example.ui.components.InlineAudioPlayer
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class NeuralVoiceAudioConversionTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
        NeuralVoiceAudioConverter.cloudSynthesizerOverrideForTest = null
        NeuralVoiceAudioConverter.localFileSynthesizerOverrideForTest = null
        NeuralVoiceAudioConverter.clearStagedToolAudio()
    }

    @After
    fun tearDown() {
        NeuralVoiceAudioConverter.cloudSynthesizerOverrideForTest = null
        NeuralVoiceAudioConverter.localFileSynthesizerOverrideForTest = null
        NeuralVoiceAudioConverter.clearStagedToolAudio()
    }

    @Test
    fun riffWavNormalization_wrapsHeaderless24kHzPcm_andPreservesExistingWav() {
        assertEquals("gemini-3.1-flash-tts-preview", GeminiRepository.MODEL_TTS)

        val sampleCount = 480
        val rawPcm = ByteArray(sampleCount * 2) { idx -> ((idx * 17) and 0x7F).toByte() }
        val (wavBytes, resolvedRate) = NeuralVoiceAudioConverter.normalizeToPlayableWavBytes(
            rawBytes = rawPcm,
            mimeType = "audio/L16;codec=pcm;rate=24000"
        )

        assertTrue(NeuralVoiceAudioConverter.isRiffWavHeader(wavBytes))
        assertEquals(24_000, resolvedRate)
        assertEquals(44 + rawPcm.size, wavBytes.size)
        assertEquals(24_000, NeuralVoiceAudioConverter.readWavSampleRateHz(wavBytes))

        // Extracting raw PCM for StreamingVoicePlayer round-trips without header noise
        val extractedPcm = NeuralVoiceAudioConverter.extractRawPcmBytes(wavBytes)
        assertArrayEquals(rawPcm, extractedPcm)

        // Passing already-wrapped RIFF WAV must not double-wrap
        val (reNormalized, rateAgain) = NeuralVoiceAudioConverter.normalizeToPlayableWavBytes(wavBytes)
        assertEquals(wavBytes.size, reNormalized.size)
        assertEquals(24_000, rateAgain)
    }

    @Test
    fun convertTextToWav_usesCloudGeminiTts_fallsBackOfflineOnFailure_andExportsValidWav() = runBlocking {
        // 1. Cloud Orion synthesis path
        val simulatedCloudPcm = ByteArray(1_200) { idx -> ((idx * 13) % 90).toByte() }
        NeuralVoiceAudioConverter.cloudSynthesizerOverrideForTest = { _, voice, _ ->
            assertEquals("Puck", voice)
            simulatedCloudPcm to "audio/L16;rate=24000"
        }

        val cloudResult = NeuralVoiceAudioConverter.convertTextToWav(
            context = context,
            rawText = "**Hello teammate!** Neural voice audio conversion is live.",
            requestedVoicePersona = "puck",
            preferCloud = true
        )
        assertNotNull(cloudResult)
        assertEquals(NeuralAudioSource.GEMINI_CLOUD_ORION, cloudResult!!.source)
        assertEquals("Puck", cloudResult.voiceProfile)
        assertTrue(cloudResult.wavFile.exists())
        assertTrue(NeuralVoiceAudioConverter.isRiffWavHeader(cloudResult.wavFile.readBytes()))

        // Verify zero-permission WAV export copies valid RIFF WAV bytes to destination file URI
        val exportTarget = File(context.cacheDir, "exported_test_voice.wav")
        if (exportTarget.exists()) exportTarget.delete()
        exportTarget.createNewFile()
        val exportBytesResult = NeuralVoiceAudioConverter.exportWavToDestinationUri(
            context = context,
            sourceAudioUriString = cloudResult.uriString,
            destinationUri = Uri.fromFile(exportTarget)
        )
        assertTrue(exportBytesResult.isSuccess)
        assertEquals(cloudResult.wavFile.length(), exportBytesResult.getOrThrow())
        assertTrue(NeuralVoiceAudioConverter.isRiffWavHeader(exportTarget.readBytes()))

        // 2. Automatic Offline Android Neural TTS fallback when cloud fails
        NeuralVoiceAudioConverter.cloudSynthesizerOverrideForTest = { _, _, _ ->
            throw IllegalStateException("Simulated offline network disconnect")
        }
        NeuralVoiceAudioConverter.localFileSynthesizerOverrideForTest = { _, text, destFile ->
            assertTrue(text.contains("Offline neural fallback check"))
            val localWav = WakeWordManager.buildWavFromPcmBytes(ByteArray(960) { 24 }, 22_050)
            destFile.writeBytes(localWav)
            true
        }

        val offlineResult = NeuralVoiceAudioConverter.convertTextToWav(
            context = context,
            rawText = "Offline neural fallback check.",
            requestedVoicePersona = "Fenrir",
            preferCloud = true
        )
        assertNotNull(offlineResult)
        assertEquals(NeuralAudioSource.ANDROID_OFFLINE_NEURAL, offlineResult!!.source)
        assertEquals(22_050, offlineResult.sampleRateHz)
        assertTrue(NeuralVoiceAudioConverter.isRiffWavHeader(offlineResult.wavFile.readBytes()))
    }

    @Test
    fun executeWorkspaceFunctionCall_generateTtsAudio_synthesizesAndStagesTrackForChat() = runBlocking {
        NeuralVoiceAudioConverter.cloudSynthesizerOverrideForTest = { _, _, _ ->
            ByteArray(1_600) { idx -> (idx % 64).toByte() } to "audio/pcm;rate=24000"
        }

        val repo = GeminiRepository()
        val toolResponse = repo.executeWorkspaceFunctionCall(
            functionName = GeminiRepository.TOOL_GENERATE_TTS_AUDIO,
            args = mapOf(
                "text" to "Summary converted into Aoede neural voice track.",
                "voice_profile" to "Aoede"
            ),
            context = context
        )

        assertEquals("success", toolResponse.optString("status"))
        assertEquals("Aoede", toolResponse.optString("voice_profile"))
        assertEquals(NeuralAudioSource.GEMINI_CLOUD_ORION.name, toolResponse.optString("engine"))
        assertTrue(toolResponse.optString("audio_uri").isNotBlank())

        val staged = NeuralVoiceAudioConverter.consumeLatestStagedToolAudio()
        assertNotNull(staged)
        assertEquals("Aoede", staged!!.result.voiceProfile)
        assertTrue(staged.result.wavFile.exists())
        assertTrue(NeuralVoiceAudioConverter.isRiffWavHeader(staged.result.wavFile.readBytes()))
    }

    @Test
    fun inlineAudioPlayer_note20_5g_rendersVoiceBadge_saveWav_andShareControlsWith48dpTargets() {
        var savedUri: String? = null
        var sharedUri: String? = null
        val sampleUri = "content://com.aistudio.geminiwake.vztrkq.fileprovider/files/neural_audio/sample.wav"

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent {
            GeminiWakeTheme {
                InlineAudioPlayer(
                    isPlaying = false,
                    progress = 0.25f,
                    playbackSpeed = 1.0f,
                    currentPositionMs = 4_000L,
                    durationMs = 16_000L,
                    trackTitle = "Neural Summary Track",
                    trackArtist = "Gemini Assistant",
                    audioUri = sampleUri,
                    voiceBadgeLabel = "Orion Neural · Fenrir · 24kHz WAV",
                    onSaveWav = { savedUri = it },
                    onShareAudio = { sharedUri = it },
                    onTogglePlay = {},
                    onSeek = {},
                    onSpeedChange = {},
                    onToggleMute = {},
                    accentColor = Color(0xFF38BDF8)
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("inline_audio_track_title")
            .assertIsDisplayed()
            .assertTextContains("Neural Summary Track")
        composeTestRule.onNodeWithTag("inline_audio_track_artist")
            .assertIsDisplayed()
            .assertTextContains("Orion Neural · Fenrir · 24kHz WAV", substring = true)

        composeTestRule.onNodeWithTag("inline_audio_save_wav_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(sampleUri, savedUri)

        composeTestRule.onNodeWithTag("inline_audio_share_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(sampleUri, sharedUri)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w1280dp-h800dp-mdpi")
    fun inlineAudioPlayer_lenovoIdeaTabGen2_rendersExportAndShareControlsCleanly() {
        var savedCount = 0
        var sharedCount = 0
        val sampleUri = "content://com.aistudio.geminiwake.vztrkq.fileprovider/files/neural_audio/tablet.wav"

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent {
            GeminiWakeTheme {
                InlineAudioPlayer(
                    isPlaying = true,
                    progress = 0.5f,
                    playbackSpeed = 1.25f,
                    currentPositionMs = 8_000L,
                    durationMs = 16_000L,
                    trackTitle = "IdeaTab Briefing",
                    trackArtist = "Gemini Assistant",
                    audioUri = sampleUri,
                    voiceBadgeLabel = "Device Neural · Offline WAV",
                    onSaveWav = { savedCount++ },
                    onShareAudio = { sharedCount++ },
                    onTogglePlay = {},
                    onSeek = {},
                    onSpeedChange = {},
                    onToggleMute = {},
                    accentColor = Color(0xFF38BDF8)
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("inline_audio_track_artist")
            .assertIsDisplayed()
            .assertTextContains("Device Neural · Offline WAV", substring = true)
        composeTestRule.onNodeWithTag("inline_audio_save_wav_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.onNodeWithTag("inline_audio_share_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(1, savedCount)
        assertEquals(1, sharedCount)
    }
}
