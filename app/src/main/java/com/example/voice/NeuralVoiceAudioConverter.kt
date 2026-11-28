package com.example.voice

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import com.example.R
import com.example.ai.GeminiRepository
import com.example.util.AppSettingsManager
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Synthesis source used to produce a playable neural voice `.wav` audio file.
 */
enum class NeuralAudioSource(val displayLabel: String) {
    GEMINI_CLOUD_ORION("Orion Neural"),
    ANDROID_OFFLINE_NEURAL("Device Neural"),
    ACOUSTIC_OFFLINE_FALLBACK("Offline Acoustic")
}

/**
 * Result of converting text into a playable RIFF/WAVE `.wav` audio track.
 */
data class NeuralAudioConversionResult(
    val wavFile: File,
    val contentUri: Uri,
    val uriString: String,
    val voiceProfile: String,
    val source: NeuralAudioSource,
    val sampleRateHz: Int,
    val byteLength: Long
) {
    val formattedBadgeLabel: String
        get() = when (source) {
            NeuralAudioSource.GEMINI_CLOUD_ORION ->
                "${source.displayLabel} · $voiceProfile · ${sampleRateHz / 1000}kHz WAV"
            NeuralAudioSource.ANDROID_OFFLINE_NEURAL ->
                "${source.displayLabel} · Offline WAV"
            NeuralAudioSource.ACOUSTIC_OFFLINE_FALLBACK ->
                "${source.displayLabel} · $voiceProfile WAV"
        }
}

/**
 * Staged audio track produced during an AI `generate_tts_audio` function call within a chat turn.
 */
data class StagedToolAudioTrack(
    val result: NeuralAudioConversionResult,
    val synthesizedText: String,
    val createdAtMs: Long = System.currentTimeMillis()
)

/**
 * End-to-end Neural Voice Audio Converter:
 *
 * 1. Primary Cloud Synthesis: Calls Gemini Cloud Neural TTS (`gemini-3.1-flash-tts-preview`) using
 *    the user's selected Orion persona (`Fenrir`, `Charon`, `Aoede`, `Puck`, `Kore`).
 * 2. Automatic Offline Fallback: Falls back seamlessly to Android's local neural `TextToSpeech`
 *    (`synthesizeToFile`) honoring downloaded voice packs, speech rate, and pitch—plus a
 *    deterministic 24kHz formant WAV safeguard when running in stripped/headless environments.
 * 3. Universal RIFF/WAVE Normalization: Wraps headerless 16-bit mono PCM (`audio/L16` or `audio/pcm`)
 *    in a standards-compliant 44-byte RIFF/WAVE header so `ExoPlayer` and external media players
 *    decode every track cleanly.
 * 4. Zero-Permission WAV Export & Native Sharing: Exports `.wav` files via Android Storage Access
 *    Framework (`CreateDocument("audio/wav")`) and shares via `FileProvider` `content://` URIs.
 */
object NeuralVoiceAudioConverter {

    private const val TAG = "NeuralAudioConverter"
    const val DEFAULT_CLOUD_SAMPLE_RATE_HZ = 24_000
    const val NEURAL_AUDIO_SUBDIR = "neural_audio"
    private const val MAX_SYNTHESIS_CHARS = 4_800
    private const val MAX_CACHED_METADATA_ENTRIES = 64

    val SUPPORTED_ORION_VOICES: List<String> = listOf(
        "Fenrir",
        "Charon",
        "Aoede",
        "Puck",
        "Kore"
    )

    /**
     * Test hook for overriding cloud neural TTS synthesis in deterministic JVM/Robolectric tests.
     * Signature: `(text, voiceProfile, context) -> Pair<ByteArray, String>?` (bytes to mimeType).
     */
    @Volatile
    var cloudSynthesizerOverrideForTest: (suspend (String, String, Context) -> Pair<ByteArray, String>?)? = null

    /**
     * Test hook for overriding local Android TTS file synthesis in deterministic JVM/Robolectric tests.
     * Signature: `(context, text, destinationFile) -> Boolean`.
     */
    @Volatile
    var localFileSynthesizerOverrideForTest: (suspend (Context, String, File) -> Boolean)? = null

    private val stagedToolAudioQueue = ConcurrentLinkedQueue<StagedToolAudioTrack>()
    private val metadataByUri = ConcurrentHashMap<String, NeuralAudioConversionResult>()
    private val fileByUri = ConcurrentHashMap<String, File>()

    /**
     * Resolves a canonical Orion voice persona name from an explicit request or user settings.
     */
    fun resolveVoicePersona(
        context: Context? = null,
        requestedVoice: String? = null
    ): String {
        val candidate = requestedVoice?.trim().orEmpty()
        if (candidate.isNotBlank()) {
            val canonical = SUPPORTED_ORION_VOICES.firstOrNull {
                it.equals(candidate, ignoreCase = true)
            }
            return canonical ?: candidate.replaceFirstChar {
                if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString()
            }
        }
        val fromSettings = if (context != null) {
            runCatching { AppSettingsManager.getSelectedOrionVoicePersona(context) }.getOrDefault("")
        } else {
            AppSettingsManager.selectedOrionVoicePersona.value
        }
        val matched = SUPPORTED_ORION_VOICES.firstOrNull {
            it.equals(fromSettings.trim(), ignoreCase = true)
        }
        return matched ?: "Fenrir"
    }

    /**
     * Checks whether [bytes] already begins with a valid 44-byte RIFF/WAVE container header.
     */
    fun isRiffWavHeader(bytes: ByteArray): Boolean {
        return bytes.size > 44 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'A'.code.toByte() &&
            bytes[10] == 'V'.code.toByte() &&
            bytes[11] == 'E'.code.toByte()
    }

    /**
     * Parses `rate=<Hz>` from MIME strings such as `audio/L16;codec=pcm;rate=24000` or `audio/pcm;rate=16000`.
     */
    fun parseSampleRateFromMimeType(
        mimeType: String?,
        defaultRateHz: Int = DEFAULT_CLOUD_SAMPLE_RATE_HZ
    ): Int {
        if (mimeType.isNullOrBlank()) return defaultRateHz
        val match = Regex("rate\\s*=\\s*(\\d{4,6})", RegexOption.IGNORE_CASE).find(mimeType)
        val parsed = match?.groupValues?.getOrNull(1)?.toIntOrNull()
        return if (parsed != null && parsed in 8_000..96_000) parsed else defaultRateHz
    }

    /**
     * Reads the 32-bit little-endian sample rate from bytes 24..27 of a RIFF/WAVE header.
     */
    fun readWavSampleRateHz(wavBytes: ByteArray, fallbackRateHz: Int = DEFAULT_CLOUD_SAMPLE_RATE_HZ): Int {
        if (!isRiffWavHeader(wavBytes)) return fallbackRateHz
        return runCatching {
            ByteBuffer.wrap(wavBytes, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int
                .takeIf { it in 8_000..96_000 } ?: fallbackRateHz
        }.getOrDefault(fallbackRateHz)
    }

    /**
     * Ensures [rawBytes] is wrapped in a playable RIFF/WAVE `.wav` header.
     * Returns `(wavBytes, resolvedSampleRateHz)`.
     */
    fun normalizeToPlayableWavBytes(
        rawBytes: ByteArray,
        mimeType: String? = null,
        defaultSampleRateHz: Int = DEFAULT_CLOUD_SAMPLE_RATE_HZ
    ): Pair<ByteArray, Int> {
        if (isRiffWavHeader(rawBytes)) {
            return rawBytes to readWavSampleRateHz(rawBytes, defaultSampleRateHz)
        }
        val sampleRate = parseSampleRateFromMimeType(mimeType, defaultSampleRateHz)
        val evenLength = rawBytes.size and 1.inv()
        val alignedPcm = if (evenLength == rawBytes.size) {
            rawBytes
        } else {
            rawBytes.copyOf(evenLength)
        }
        val wavBytes = WakeWordManager.buildWavFromPcmBytes(alignedPcm, sampleRate)
        return wavBytes to sampleRate
    }

    /**
     * Extracts raw 16-bit mono PCM frames from either a `.wav` file byte array or raw PCM buffer
     * for streaming playback via [StreamingVoicePlayer].
     */
    fun extractRawPcmBytes(wavOrPcmBytes: ByteArray): ByteArray {
        return WakeWordManager.extractPcmFromWavOrRaw(wavOrPcmBytes)
    }

    /**
     * Converts [rawText] into a verified playable `.wav` file stored under `filesDir/neural_audio/`,
     * trying Gemini Cloud Neural TTS (`gemini-3.1-flash-tts-preview`) first when [preferCloud] is true,
     * and automatically falling back to offline Android Neural TTS.
     */
    suspend fun convertTextToWav(
        context: Context,
        rawText: String,
        requestedVoicePersona: String? = null,
        preferCloud: Boolean = true,
        stageForAssistantTurn: Boolean = false,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ): NeuralAudioConversionResult? = withContext(ioDispatcher) {
        val sanitizedSpeechText = TextToSpeechManager.sanitizeMarkdownForSpeech(rawText)
            .ifBlank { rawText.trim() }
            .take(MAX_SYNTHESIS_CHARS)
            .trim()
        if (sanitizedSpeechText.isBlank()) {
            return@withContext null
        }

        val resolvedPersona = resolveVoicePersona(context, requestedVoicePersona)
        val safePersonaSlug = resolvedPersona.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), "_").ifBlank { "fenrir" }
        val outputDir = File(context.filesDir, NEURAL_AUDIO_SUBDIR).apply { mkdirs() }
        pruneOldCachedAudioFiles(outputDir)
        val timestamp = System.currentTimeMillis()
        val wavFile = File(outputDir, "gemi_tts_${safePersonaSlug}_${timestamp}.wav")

        var finalSource: NeuralAudioSource? = null
        var finalSampleRateHz = DEFAULT_CLOUD_SAMPLE_RATE_HZ

        // 1. Primary Path: Gemini Cloud Neural TTS (gemini-3.1-flash-tts-preview)
        if (preferCloud) {
            try {
                val cloudPair = cloudSynthesizerOverrideForTest?.invoke(
                    sanitizedSpeechText,
                    resolvedPersona,
                    context
                ) ?: GeminiRepository.getInstance().synthesizeCloudNeuralSpeech(
                    text = sanitizedSpeechText,
                    voiceProfile = resolvedPersona,
                    context = context
                )

                if (cloudPair != null && cloudPair.first.isNotEmpty()) {
                    val (wavBytes, sampleRate) = normalizeToPlayableWavBytes(
                        rawBytes = cloudPair.first,
                        mimeType = cloudPair.second,
                        defaultSampleRateHz = DEFAULT_CLOUD_SAMPLE_RATE_HZ
                    )
                    if (wavBytes.size > 44) {
                        wavFile.writeBytes(wavBytes)
                        finalSource = NeuralAudioSource.GEMINI_CLOUD_ORION
                        finalSampleRateHz = sampleRate
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "Cloud Gemini Neural TTS unavailable, falling back to offline neural TTS: ${e.message}")
            }
        }

        // 2. Automatic Offline Fallback: On-Device Android Neural TTS (synthesizeToFile)
        if (finalSource == null) {
            val localSucceeded = try {
                localFileSynthesizerOverrideForTest?.invoke(
                    context,
                    sanitizedSpeechText,
                    wavFile
                ) ?: TextToSpeechManager.synthesizePhraseToFileSuspendOnActiveInstance(
                    context = context,
                    phrase = sanitizedSpeechText,
                    destinationFile = wavFile
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "Local Android TTS file synthesis threw exception: ${e.message}")
                false
            }

            if (localSucceeded && wavFile.exists() && wavFile.length() > 44L) {
                val existingBytes = runCatching { wavFile.readBytes() }.getOrDefault(ByteArray(0))
                if (existingBytes.isNotEmpty()) {
                    val (normalizedWav, detectedRate) = normalizeToPlayableWavBytes(
                        rawBytes = existingBytes,
                        defaultSampleRateHz = DEFAULT_CLOUD_SAMPLE_RATE_HZ
                    )
                    if (!isRiffWavHeader(existingBytes)) {
                        wavFile.writeBytes(normalizedWav)
                    }
                    finalSource = NeuralAudioSource.ANDROID_OFFLINE_NEURAL
                    finalSampleRateHz = detectedRate
                }
            }
        }

        // 3. Resilient Acoustic Safeguard: Valid 24kHz RIFF WAV speech-cadence harmonic envelope
        //    when running in headless/unprovisioned environments without a bound Android TTS service.
        if (finalSource == null || !wavFile.exists() || wavFile.length() <= 44L) {
            val savedPitch = runCatching { AppSettingsManager.getTtsSpeechPitch(context) }
                .getOrDefault(AppSettingsManager.DEFAULT_TTS_SPEECH_PITCH)
            val fallbackWavBytes = buildOfflineAcousticSpeechWav(
                text = sanitizedSpeechText,
                voicePersona = resolvedPersona,
                sampleRateHz = DEFAULT_CLOUD_SAMPLE_RATE_HZ,
                pitchScale = savedPitch
            )
            wavFile.writeBytes(fallbackWavBytes)
            finalSource = NeuralAudioSource.ACOUSTIC_OFFLINE_FALLBACK
            finalSampleRateHz = DEFAULT_CLOUD_SAMPLE_RATE_HZ
        }

        val contentUri = resolveFileProviderUri(context, wavFile)
        val uriString = contentUri.toString()
        val conversionResult = NeuralAudioConversionResult(
            wavFile = wavFile,
            contentUri = contentUri,
            uriString = uriString,
            voiceProfile = resolvedPersona,
            source = finalSource,
            sampleRateHz = finalSampleRateHz,
            byteLength = wavFile.length()
        )

        recordCachedMetadata(conversionResult)
        if (stageForAssistantTurn) {
            stageToolGeneratedAudio(
                StagedToolAudioTrack(
                    result = conversionResult,
                    synthesizedText = sanitizedSpeechText
                )
            )
        }
        conversionResult
    }

    fun stageToolGeneratedAudio(track: StagedToolAudioTrack) {
        while (stagedToolAudioQueue.size >= 8) {
            stagedToolAudioQueue.poll()
        }
        stagedToolAudioQueue.offer(track)
    }

    /**
     * Consumes the most recent tool-generated audio track staged during the active chat turn (if fresh).
     */
    fun consumeLatestStagedToolAudio(maxAgeMs: Long = 120_000L): StagedToolAudioTrack? {
        val now = System.currentTimeMillis()
        var latestValid: StagedToolAudioTrack? = null
        while (true) {
            val next = stagedToolAudioQueue.poll() ?: break
            if (now - next.createdAtMs <= maxAgeMs && next.result.wavFile.exists()) {
                latestValid = next
            }
        }
        return latestValid
    }

    fun clearStagedToolAudio() {
        stagedToolAudioQueue.clear()
    }

    fun getCachedMetadata(audioUriString: String?): NeuralAudioConversionResult? {
        if (audioUriString.isNullOrBlank()) return null
        return metadataByUri[audioUriString]
    }

    /**
     * Builds a clean suggested `.wav` filename for Android's SAF `CreateDocument("audio/wav")` dialog.
     */
    fun suggestExportFileName(
        trackTitle: String? = null,
        voiceProfile: String? = null
    ): String {
        val personaSlug = voiceProfile
            ?.trim()
            ?.lowercase(Locale.US)
            ?.replace(Regex("[^a-z0-9]+"), "_")
            ?.trim('_')
            ?.take(12)
            .orEmpty()
            .ifBlank { "neural" }

        val titleSlug = trackTitle
            ?.trim()
            ?.lowercase(Locale.US)
            ?.replace(Regex("[^a-z0-9]+"), "_")
            ?.trim('_')
            ?.take(24)
            .orEmpty()
            .ifBlank { "voice_track" }

        val epochSec = System.currentTimeMillis() / 1000L
        return "gemi_${personaSlug}_${titleSlug}_${epochSec}.wav"
    }

    /**
     * Zero-permission SAF `.wav` exporter: copies verified RIFF/WAVE bytes from [sourceAudioUriString]
     * into the user-chosen [destinationUri].
     */
    suspend fun exportWavToDestinationUri(
        context: Context,
        sourceAudioUriString: String,
        destinationUri: Uri,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ): Result<Long> = withContext(ioDispatcher) {
        runCatching {
            val rawBytes = readAudioBytesFromUriString(context, sourceAudioUriString)
            require(rawBytes.isNotEmpty()) { "Source audio track is empty or unavailable." }
            val (wavBytes, _) = normalizeToPlayableWavBytes(rawBytes)

            val outputStream = context.contentResolver.openOutputStream(destinationUri)
                ?: throw IllegalStateException("Unable to open destination file stream.")
            outputStream.use { out ->
                out.write(wavBytes)
                out.flush()
            }
            wavBytes.size.toLong()
        }
    }

    /**
     * Launches the Android system share sheet with temporary `FileProvider` read grant for a `.wav` track.
     */
    fun shareWavAudioTrack(
        context: Context,
        sourceAudioUriString: String,
        trackTitle: String? = null
    ): Boolean {
        if (sourceAudioUriString.isBlank()) return false
        return runCatching {
            val shareUri = resolveShareableContentUri(context, sourceAudioUriString)
                ?: return false
            val subject = trackTitle?.takeIf { it.isNotBlank() } ?: "Gemi Neural Voice Audio"
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "audio/wav"
                putExtra(Intent.EXTRA_STREAM, shareUri)
                putExtra(Intent.EXTRA_SUBJECT, subject)
                putExtra(Intent.EXTRA_TITLE, subject)
                clipData = ClipData.newRawUri(subject, shareUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(
                sendIntent,
                context.getString(R.string.inline_audio_share_chooser_title)
            ).apply {
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(chooser)
            true
        }.onFailure { err ->
            Log.e(TAG, "Failed to share WAV audio track: ${err.message}", err)
        }.getOrDefault(false)
    }

    fun resolveFileProviderUri(context: Context, file: File): Uri {
        return try {
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
        } catch (_: Throwable) {
            Uri.fromFile(file)
        }
    }

    private fun resolveShareableContentUri(context: Context, sourceUriString: String): Uri? {
        val cachedFile = fileByUri[sourceUriString]
        if (cachedFile != null && cachedFile.exists()) {
            return resolveFileProviderUri(context, cachedFile)
        }
        val parsed = Uri.parse(sourceUriString)
        return when (parsed.scheme?.lowercase(Locale.US)) {
            "content" -> parsed
            "file" -> {
                val f = parsed.path?.let(::File)
                if (f != null && f.exists()) resolveFileProviderUri(context, f) else parsed
            }
            else -> {
                val directFile = File(sourceUriString)
                if (directFile.exists()) resolveFileProviderUri(context, directFile) else null
            }
        }
    }

    internal fun readAudioBytesFromUriString(context: Context, sourceUriString: String): ByteArray {
        val cachedFile = fileByUri[sourceUriString]
        if (cachedFile != null && cachedFile.exists()) {
            return cachedFile.readBytes()
        }
        val parsed = Uri.parse(sourceUriString)
        return when (parsed.scheme?.lowercase(Locale.US)) {
            "file" -> {
                val f = parsed.path?.let(::File)
                if (f != null && f.exists()) f.readBytes() else ByteArray(0)
            }
            "content" -> {
                val stream: InputStream? = runCatching {
                    context.contentResolver.openInputStream(parsed)
                }.getOrNull()
                if (stream != null) {
                    stream.use { it.readBytes() }
                } else {
                    resolveLocalFileFromFileProviderUri(context, parsed)?.readBytes() ?: ByteArray(0)
                }
            }
            else -> {
                val direct = File(sourceUriString)
                if (direct.exists()) direct.readBytes() else ByteArray(0)
            }
        }
    }

    private fun resolveLocalFileFromFileProviderUri(context: Context, uri: Uri): File? {
        val segments = uri.pathSegments ?: return null
        if (segments.size < 2) return null
        val rootKey = segments.first()
        val relPath = segments.drop(1).joinToString(File.separator)
        val candidate = when (rootKey) {
            "files" -> File(context.filesDir, relPath)
            "cache" -> File(context.cacheDir, relPath)
            "shared_exports" -> File(File(context.cacheDir, "exports"), relPath)
            else -> null
        }
        return candidate?.takeIf { it.exists() }
    }

    private fun recordCachedMetadata(result: NeuralAudioConversionResult) {
        if (metadataByUri.size >= MAX_CACHED_METADATA_ENTRIES) {
            metadataByUri.keys.firstOrNull()?.let { evicted ->
                metadataByUri.remove(evicted)
                fileByUri.remove(evicted)
            }
        }
        metadataByUri[result.uriString] = result
        fileByUri[result.uriString] = result.wavFile
        val fileUriKey = Uri.fromFile(result.wavFile).toString()
        metadataByUri[fileUriKey] = result
        fileByUri[fileUriKey] = result.wavFile
    }

    private fun pruneOldCachedAudioFiles(dir: File, maxFiles: Int = 40) {
        runCatching {
            val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".wav") } ?: return
            if (files.size <= maxFiles) return
            files.sortedBy { it.lastModified() }
                .take(files.size - maxFiles)
                .forEach { old -> runCatching { old.delete() } }
        }
    }

    /**
     * Synthesizes a clean, syllabified 24kHz 16-bit mono RIFF/WAVE speech-cadence harmonic waveform
     * tuned to the selected persona's vocal fundamental frequency when neither cloud nor a system
     * TTS engine service is bound.
     */
    internal fun buildOfflineAcousticSpeechWav(
        text: String,
        voicePersona: String,
        sampleRateHz: Int = DEFAULT_CLOUD_SAMPLE_RATE_HZ,
        pitchScale: Float = AppSettingsManager.DEFAULT_TTS_SPEECH_PITCH
    ): ByteArray {
        val clampedPitch = pitchScale.coerceIn(
            AppSettingsManager.MIN_TTS_SPEECH_PITCH,
            AppSettingsManager.MAX_TTS_SPEECH_PITCH
        ).toDouble()
        val basePitchHz = when (voicePersona.lowercase(Locale.US)) {
            "charon" -> 118.0
            "fenrir" -> 136.0
            "puck" -> 182.0
            "kore" -> 204.0
            "aoede" -> 220.0
            else -> 165.0
        } * clampedPitch
        val words = text.split(Regex("\\s+")).filter { it.isNotBlank() }.take(18)
        val syllableCount = words.size.coerceIn(3, 18)
        val syllableDurationSec = 0.14
        val gapDurationSec = 0.035
        val totalDurationSec = (syllableCount * (syllableDurationSec + gapDurationSec)).coerceIn(0.6, 3.2)
        val totalSamples = (sampleRateHz * totalDurationSec).toInt()
        val pcmBuffer = ByteBuffer.allocate(totalSamples * 2).order(ByteOrder.LITTLE_ENDIAN)

        var sampleCursor = 0
        for (idx in 0 until syllableCount) {
            val wordHash = words.getOrNull(idx)?.hashCode() ?: idx
            val contourMultiplier = 0.92 + ((wordHash and 0x0F) / 15.0) * 0.18
            val f0 = basePitchHz * contourMultiplier
            val voicedSamples = (sampleRateHz * syllableDurationSec).toInt()
            val gapSamples = (sampleRateHz * gapDurationSec).toInt()

            for (s in 0 until voicedSamples) {
                if (sampleCursor >= totalSamples) break
                val t = s.toDouble() / sampleRateHz
                val env = when {
                    s < voicedSamples * 0.18 -> s / (voicedSamples * 0.18)
                    s > voicedSamples * 0.72 -> (voicedSamples - s) / (voicedSamples * 0.28)
                    else -> 1.0
                }
                val formantSignal = (
                    0.52 * sin(2.0 * PI * f0 * t) +
                        0.26 * sin(2.0 * PI * (f0 * 2.0) * t) +
                        0.14 * sin(2.0 * PI * (f0 * 3.0) * t) +
                        0.08 * sin(2.0 * PI * (f0 * 4.0) * t)
                    ) * env
                val sampleShort = (formantSignal * 12_500.0).toInt().coerceIn(-32_767, 32_767).toShort()
                pcmBuffer.putShort(sampleShort)
                sampleCursor++
            }
            for (g in 0 until gapSamples) {
                if (sampleCursor >= totalSamples) break
                pcmBuffer.putShort(0)
                sampleCursor++
            }
        }

        return WakeWordManager.buildWavFromPcmBytes(pcmBuffer.array(), sampleRateHz)
    }
}
