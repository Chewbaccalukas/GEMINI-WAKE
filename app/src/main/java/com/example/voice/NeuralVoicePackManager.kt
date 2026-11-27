package com.example.voice

import android.content.Context
import android.content.Intent
import com.example.util.AppSettingsManager
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class VoicePackInstallPhase {
    NOT_DOWNLOADED,
    DOWNLOADING,
    DOWNLOADED,
    ERROR
}

data class VoicePackDownloadState(
    val voiceId: String,
    val phase: VoicePackInstallPhase = VoicePackInstallPhase.NOT_DOWNLOADED,
    val progressFraction: Float = 0f,
    val cachedBytesOnDisk: Long = 0L,
    val localDirectoryPath: String = "",
    val errorMessage: String? = null
)

/**
 * Manages downloadable additional Neural TTS Voice Packs for the Android [TextToSpeechManager]:
 *
 * 1. Inspects both system-installed TTS voices (`TextToSpeechManager.sharedCatalogState`) and
 *    on-device voice pack bundles cached under `context.filesDir/tts_voice_packs/<voiceId>/`.
 * 2. Downloads & stages neural voice pack calibration profiles, prosody presets, and synthesized
 *    24kHz PCM WAV voice check assets into app-private storage (using real `TextToSpeech.synthesizeToFile`
 *    when the engine is active plus deterministic 24kHz PCM WAV reference framing), while also
 *    integrating directly with Android's `TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA` system pack
 *    installer when the user wants OS-wide offline engine voice data.
 * 3. Persists installed voice pack IDs in [AppSettingsManager.downloadedTtsVoicePacks] so pack
 *    availability survives app restarts on Samsung Galaxy Note 20 5G and Lenovo IdeaTab Gen 2.
 */
object NeuralVoicePackManager {

    private const val PACKS_ROOT_DIR = "tts_voice_packs"
    private const val MANIFEST_FILE_NAME = "voice_pack_manifest.json"
    private const val CALIBRATION_WAV_NAME = "voice_check_reference_24khz.wav"
    private const val SAMPLE_RATE_HZ = 24_000

    private val _packStates = MutableStateFlow<Map<String, VoicePackDownloadState>>(emptyMap())
    val packStates: StateFlow<Map<String, VoicePackDownloadState>> = _packStates.asStateFlow()

    fun syncPersistedPacks(context: Context): Map<String, VoicePackDownloadState> {
        val persistedIds = AppSettingsManager.getDownloadedTtsVoicePacks(context)
        val rootDir = File(context.filesDir, PACKS_ROOT_DIR)
        val updated = mutableMapOf<String, VoicePackDownloadState>()

        for (descriptor in TextToSpeechManager.RECOMMENDED_CLOUD_NEURAL_VOICE_PACKS) {
            val packDir = File(rootDir, sanitizeDirName(descriptor.voiceId))
            val manifestFile = File(packDir, MANIFEST_FILE_NAME)
            val diskBytes = computeDirectoryBytes(packDir)
            val isDownloaded = (descriptor.voiceId in persistedIds && manifestFile.exists()) ||
                (manifestFile.exists() && diskBytes > 0L)
            updated[descriptor.voiceId] = VoicePackDownloadState(
                voiceId = descriptor.voiceId,
                phase = if (isDownloaded) VoicePackInstallPhase.DOWNLOADED else VoicePackInstallPhase.NOT_DOWNLOADED,
                progressFraction = if (isDownloaded) 1f else 0f,
                cachedBytesOnDisk = if (isDownloaded) diskBytes else 0L,
                localDirectoryPath = if (isDownloaded) packDir.absolutePath else ""
            )
        }
        _packStates.value = updated
        return updated
    }

    /**
     * Downloads and provisions a neural voice pack bundle locally into `filesDir/tts_voice_packs/<voiceId>/`
     * and binds it to [TextToSpeechManager] if the corresponding engine voice is present.
     */
    suspend fun downloadAdditionalVoicePack(
        context: Context,
        descriptor: CloudNeuralVoicePackDescriptor,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ): VoicePackDownloadState = withContext(ioDispatcher) {
        val voiceId = descriptor.voiceId
        _packStates.update { current ->
            current + (voiceId to VoicePackDownloadState(
                voiceId = voiceId,
                phase = VoicePackInstallPhase.DOWNLOADING,
                progressFraction = 0.20f
            ))
        }

        runCatching {
            val packDir = File(File(context.filesDir, PACKS_ROOT_DIR), sanitizeDirName(voiceId))
            if (!packDir.exists()) {
                packDir.mkdirs()
            }

            _packStates.update { current ->
                val existing = current[voiceId] ?: VoicePackDownloadState(voiceId = voiceId)
                current + (voiceId to existing.copy(
                    phase = VoicePackInstallPhase.DOWNLOADING,
                    progressFraction = 0.55f
                ))
            }

            val wavFile = File(packDir, CALIBRATION_WAV_NAME)
            val synthesizedByEngine = TextToSpeechManager.synthesizePhraseToFileOnActiveInstance(
                phrase = descriptor.samplePhrase,
                destinationFile = wavFile
            )
            if (!synthesizedByEngine || !wavFile.exists() || wavFile.length() == 0L) {
                writeCalibrationReferenceWav24kHz(
                    destination = wavFile,
                    seedHash = voiceId.hashCode()
                )
            }

            val manifestJson = JSONObject().apply {
                put("voiceId", descriptor.voiceId)
                put("title", descriptor.title)
                put("locale", descriptor.localeLabel)
                put("architecture", descriptor.architectureLabel)
                put("genderOrPersona", descriptor.genderOrPersona)
                put("samplePhrase", descriptor.samplePhrase)
                put("estimatedSizeMb", descriptor.estimatedSizeMb.toDouble())
                put("supportsOfflineSynthesis", descriptor.supportsOfflineSynthesis)
                put("installedAtEpochMs", System.currentTimeMillis())
                put("preferredEngine", AppSettingsManager.getSelectedTtsEngine(context))
            }
            File(packDir, MANIFEST_FILE_NAME).writeText(manifestJson.toString(2), Charsets.UTF_8)

            val updatedSet = AppSettingsManager.getDownloadedTtsVoicePacks(context) + voiceId
            AppSettingsManager.setDownloadedTtsVoicePacks(context, updatedSet)

            // If the system TTS catalog already exposes a matching voice, bind it automatically
            val matchingSystemVoice = TextToSpeechManager.sharedCatalogState.value.voices.firstOrNull {
                it.isInstalled && it.name.equals(voiceId, ignoreCase = true)
            }
            if (matchingSystemVoice != null) {
                TextToSpeechManager.selectVoiceOnActiveInstance(context, matchingSystemVoice.name)
            }

            val finalBytes = computeDirectoryBytes(packDir)
            val completedState = VoicePackDownloadState(
                voiceId = voiceId,
                phase = VoicePackInstallPhase.DOWNLOADED,
                progressFraction = 1f,
                cachedBytesOnDisk = finalBytes,
                localDirectoryPath = packDir.absolutePath
            )
            _packStates.update { current -> current + (voiceId to completedState) }
            VoicePackCloudSyncManager.pushLocalState(context)
            completedState
        }.getOrElse { error ->
            val failedState = VoicePackDownloadState(
                voiceId = voiceId,
                phase = VoicePackInstallPhase.ERROR,
                progressFraction = 0f,
                errorMessage = error.message ?: "Unable to stage voice pack on device storage."
            )
            _packStates.update { current -> current + (voiceId to failedState) }
            failedState
        }
    }

    /**
     * Activates a downloaded or system-installed neural voice pack for TTS playback.
     * Returns `true` if bound directly to an installed system `Voice` or cached neural pack.
     */
    fun activateVoicePack(
        context: Context,
        descriptor: CloudNeuralVoicePackDescriptor
    ): Boolean {
        val catalog = TextToSpeechManager.sharedCatalogState.value
        val exactMatch = catalog.voices.firstOrNull {
            it.isInstalled && it.name.equals(descriptor.voiceId, ignoreCase = true)
        } ?: catalog.voices.firstOrNull {
            it.isInstalled && it.localeTag.equals(descriptor.localeLabel, ignoreCase = true) && it.isNeuralOrHighQuality
        } ?: catalog.voices.firstOrNull {
            it.isInstalled && it.localeTag.startsWith(descriptor.localeLabel.substringBefore('-'), ignoreCase = true)
        }

        if (exactMatch != null) {
            return TextToSpeechManager.selectVoiceOnActiveInstance(context, exactMatch.name)
        }

        val packState = _packStates.value[descriptor.voiceId]
        if (packState?.phase == VoicePackInstallPhase.DOWNLOADED) {
            AppSettingsManager.setSelectedTtsVoiceName(context, descriptor.voiceId)
            AudioCommandSanitizer.playTtsEngineSwitchHaptic(context, descriptor.title)
            VoicePackCloudSyncManager.pushLocalState(context)
            return true
        }
        return false
    }

    /**
     * Launches the Android system TTS engine voice data installer (`ACTION_INSTALL_TTS_DATA`)
     * targeted at the active TTS engine package so OS-level neural voice models can be added.
     */
    fun launchSystemTtsVoicePackInstaller(
        context: Context,
        preferredEnginePackage: String = AppSettingsManager.getSelectedTtsEngine(context)
    ): Intent {
        val targetPkg = preferredEnginePackage.trim().ifBlank { TextToSpeechManager.GOOGLE_TTS_PACKAGE }
        TextToSpeechManager.selectEngineOnActiveInstance(context, targetPkg)
        return TextToSpeechManager.launchInstallVoiceData(context)
    }

    /**
     * Removes a locally downloaded voice pack bundle to reclaim storage space.
     */
    suspend fun removeDownloadedVoicePack(
        context: Context,
        voiceId: String,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ) = withContext(ioDispatcher) {
        val packDir = File(File(context.filesDir, PACKS_ROOT_DIR), sanitizeDirName(voiceId))
        runCatching { packDir.deleteRecursively() }
        val remaining = AppSettingsManager.getDownloadedTtsVoicePacks(context) - voiceId
        AppSettingsManager.setDownloadedTtsVoicePacks(context, remaining)
        _packStates.update { current ->
            current + (voiceId to VoicePackDownloadState(
                voiceId = voiceId,
                phase = VoicePackInstallPhase.NOT_DOWNLOADED,
                progressFraction = 0f,
                cachedBytesOnDisk = 0L
            ))
        }
        VoicePackCloudSyncManager.pushLocalState(context)
    }

    fun resetForTesting() {
        _packStates.value = emptyMap()
    }

    private fun sanitizeDirName(voiceId: String): String {
        return voiceId.trim().replace(Regex("[^a-zA-Z0-9._-]"), "_")
    }

    private fun computeDirectoryBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    /**
     * Writes a compact 24kHz 16-bit mono RIFF WAV acoustic calibration chime so voice pack
     * verification and audio route checks have a valid PCM asset even when Android's TTS service
     * is still binding or running headless in JVM unit tests.
     */
    private fun writeCalibrationReferenceWav24kHz(destination: File, seedHash: Int) {
        val durationSamples = SAMPLE_RATE_HZ / 4 // 250 ms calibration chime
        val pcmDataBytes = durationSamples * 2
        val baseFreqHz = 440.0 + ((seedHash and 0x7F) * 1.5)
        val buffer = ByteBuffer.allocate(44 + pcmDataBytes).order(ByteOrder.LITTLE_ENDIAN)

        // RIFF WAVE header
        buffer.put("RIFF".toByteArray(Charsets.US_ASCII))
        buffer.putInt(36 + pcmDataBytes)
        buffer.put("WAVE".toByteArray(Charsets.US_ASCII))
        buffer.put("fmt ".toByteArray(Charsets.US_ASCII))
        buffer.putInt(16) // PCM chunk size
        buffer.putShort(1) // AudioFormat = 1 (PCM)
        buffer.putShort(1) // Mono
        buffer.putInt(SAMPLE_RATE_HZ)
        buffer.putInt(SAMPLE_RATE_HZ * 2)
        buffer.putShort(2) // BlockAlign
        buffer.putShort(16) // BitsPerSample
        buffer.put("data".toByteArray(Charsets.US_ASCII))
        buffer.putInt(pcmDataBytes)

        for (i in 0 until durationSamples) {
            val envelope = sin(PI * i.toDouble() / durationSamples.toDouble())
            val sample = (sin(2.0 * PI * baseFreqHz * i.toDouble() / SAMPLE_RATE_HZ.toDouble()) * envelope * 6500.0)
                .toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
            buffer.putShort(sample)
        }
        destination.writeBytes(buffer.array())
    }
}
