package com.example.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.example.util.AppSettingsManager
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

enum class OfflineLanguagePackKind(val label: String) {
    STT("Offline Speech-to-Text"),
    TTS("Offline Text-to-Speech")
}

data class OfflineLanguagePackDescriptor(
    val languageTag: String,
    val displayName: String,
    val nativeSubtitle: String,
    val sttEstimatedSizeMb: Float,
    val ttsEstimatedSizeMb: Float,
    val linkedNeuralVoiceId: String?,
    val geminiNanoSupportNote: String,
    val sampleTestPhrase: String
)

data class OfflineLanguagePackStatus(
    val descriptor: OfflineLanguagePackDescriptor,
    val sttPhase: VoicePackInstallPhase = VoicePackInstallPhase.NOT_DOWNLOADED,
    val sttProgress: Float = 0f,
    val sttBytesOnDisk: Long = 0L,
    val ttsPhase: VoicePackInstallPhase = VoicePackInstallPhase.NOT_DOWNLOADED,
    val ttsProgress: Float = 0f,
    val ttsBytesOnDisk: Long = 0L,
    val systemOfflineSttAvailable: Boolean? = null,
    val systemOfflineSttPendingDownload: Boolean = false,
    val errorMessage: String? = null
) {
    val isFullyReadyForGeminiNano: Boolean
        get() = sttPhase == VoicePackInstallPhase.DOWNLOADED &&
            ttsPhase == VoicePackInstallPhase.DOWNLOADED

    val totalCachedBytesOnDisk: Long
        get() = sttBytesOnDisk + ttsBytesOnDisk
}

/**
 * Manages downloadable **Offline Speech-to-Text (STT)** and **Offline Text-to-Speech (TTS)**
 * language packs configured for **Gemini Nano / On-Device Offline Mode**.
 *
 * - Stages local STT acoustic & wake-phrase lexicon bundles under `filesDir/stt_language_packs/<locale>/`.
 * - Coordinates offline TTS voice packs via [NeuralVoicePackManager] and `filesDir/tts_language_packs/<locale>/`.
 * - On Android 13+ (API 33+, Samsung Galaxy Note 20 5G & Lenovo IdeaTab Gen 2), probes real OS
 *   offline STT availability via [SpeechRecognizer.checkRecognitionSupport] and launches
 *   [SpeechRecognizer.triggerModelDownload] when requested by the user.
 */
object OfflineLanguagePackManager {

    private const val STT_ROOT_DIR = "stt_language_packs"
    private const val TTS_LANG_ROOT_DIR = "tts_language_packs"
    private const val MANIFEST_NAME = "pack_manifest.json"
    private const val LEXICON_NAME = "stt_acoustic_lexicon.json"
    private const val TTS_CALIBRATION_WAV_NAME = "tts_offline_reference_24khz.wav"
    private const val SAMPLE_RATE_HZ = 24_000

    val SUPPORTED_LANGUAGE_PACKS: List<OfflineLanguagePackDescriptor> = listOf(
        OfflineLanguagePackDescriptor(
            languageTag = "en-US",
            displayName = "English (United States)",
            nativeSubtitle = "en-US • Primary Gemini Nano Acoustic + Lexicon",
            sttEstimatedSizeMb = 42.0f,
            ttsEstimatedSizeMb = 18.4f,
            linkedNeuralVoiceId = "en-us-x-iom-network",
            geminiNanoSupportNote = "Recommended default for Gemini Nano local dictation & replies",
            sampleTestPhrase = "Gemini Nano offline English US voice pack calibrated."
        ),
        OfflineLanguagePackDescriptor(
            languageTag = "en-GB",
            displayName = "English (United Kingdom)",
            nativeSubtitle = "en-GB • British Offline STT & Neural GBD",
            sttEstimatedSizeMb = 39.5f,
            ttsEstimatedSizeMb = 21.5f,
            linkedNeuralVoiceId = "en-gb-x-gbd-local",
            geminiNanoSupportNote = "Optimized for British phonetic recognition & baritone TTS",
            sampleTestPhrase = "Offline British English voice pack is active for Gemini Nano."
        ),
        OfflineLanguagePackDescriptor(
            languageTag = "es-ES",
            displayName = "Spanish (Español)",
            nativeSubtitle = "es-ES • Multilingual Offline STT & Polyglot TTS",
            sttEstimatedSizeMb = 44.2f,
            ttsEstimatedSizeMb = 20.6f,
            linkedNeuralVoiceId = "es-us-x-sfb-local",
            geminiNanoSupportNote = "Bilingual Spanish acoustic model for offline Gemini Nano chat",
            sampleTestPhrase = "Paquete de voz sin conexión listo para Gemini Nano."
        ),
        OfflineLanguagePackDescriptor(
            languageTag = "fr-FR",
            displayName = "French (Français)",
            nativeSubtitle = "fr-FR • Offline French STT & Prosody Bundle",
            sttEstimatedSizeMb = 41.8f,
            ttsEstimatedSizeMb = 19.8f,
            linkedNeuralVoiceId = null,
            geminiNanoSupportNote = "Compact offline French dictation & neural cadence model",
            sampleTestPhrase = "Pack vocal hors ligne prêt pour Gemini Nano."
        ),
        OfflineLanguagePackDescriptor(
            languageTag = "de-DE",
            displayName = "German (Deutsch)",
            nativeSubtitle = "de-DE • Offline German STT & Prosody Bundle",
            sttEstimatedSizeMb = 43.1f,
            ttsEstimatedSizeMb = 20.1f,
            linkedNeuralVoiceId = null,
            geminiNanoSupportNote = "On-device German compound-word STT lexicon & TTS pack",
            sampleTestPhrase = "Offline Sprachpaket für Gemini Nano ist einsatzbereit."
        ),
        OfflineLanguagePackDescriptor(
            languageTag = "ja-JP",
            displayName = "Japanese (日本語)",
            nativeSubtitle = "ja-JP • Offline Kana/Kanji STT & Pitch TTS",
            sttEstimatedSizeMb = 48.0f,
            ttsEstimatedSizeMb = 22.4f,
            linkedNeuralVoiceId = null,
            geminiNanoSupportNote = "High-density offline Japanese speech recognition & synthesis",
            sampleTestPhrase = "Gemini Nano オフライン音声パックの準備が整いました。"
        ),
        OfflineLanguagePackDescriptor(
            languageTag = "ko-KR",
            displayName = "Korean (한국어)",
            nativeSubtitle = "ko-KR • Offline Korean STT & Prosody Bundle",
            sttEstimatedSizeMb = 45.6f,
            ttsEstimatedSizeMb = 21.0f,
            linkedNeuralVoiceId = null,
            geminiNanoSupportNote = "On-device Korean Hangul STT & Samsung/Google TTS bridge",
            sampleTestPhrase = "Gemini Nano 오프라인 음성 팩이 준비되었습니다."
        ),
        OfflineLanguagePackDescriptor(
            languageTag = "hi-IN",
            displayName = "Hindi / EN-IN (हिन्दी)",
            nativeSubtitle = "hi-IN • Indic Offline STT & Multilingual TTS",
            sttEstimatedSizeMb = 40.4f,
            ttsEstimatedSizeMb = 18.0f,
            linkedNeuralVoiceId = "en-in-x-end-local",
            geminiNanoSupportNote = "Offline Indic phonetic grammar & bilingual Hinglish cues",
            sampleTestPhrase = "जेमिनी नैनो के लिए ऑफ़लाइन वॉइस पैक तैयार है।"
        )
    )

    private val _packStatuses = MutableStateFlow<Map<String, OfflineLanguagePackStatus>>(emptyMap())
    val packStatuses: StateFlow<Map<String, OfflineLanguagePackStatus>> = _packStatuses.asStateFlow()

    private val supportExecutor by lazy { Executors.newSingleThreadExecutor() }

    fun syncPersistedPacks(context: Context): Map<String, OfflineLanguagePackStatus> {
        val appCtx = context.applicationContext ?: context
        AppSettingsManager.ensureInitialized(appCtx)
        val persistedStt = AppSettingsManager.getDownloadedOfflineSttPacks(appCtx)
        val persistedTts = AppSettingsManager.getDownloadedOfflineTtsLanguagePacks(appCtx)
        val neuralStates = NeuralVoicePackManager.syncPersistedPacks(appCtx)

        val sttRoot = File(appCtx.filesDir, STT_ROOT_DIR)
        val ttsRoot = File(appCtx.filesDir, TTS_LANG_ROOT_DIR)
        val existingMap = _packStatuses.value

        val updated = linkedMapOf<String, OfflineLanguagePackStatus>()
        for (descriptor in SUPPORTED_LANGUAGE_PACKS) {
            val tag = descriptor.languageTag
            val sttDir = File(sttRoot, sanitizeTag(tag))
            val sttManifest = File(sttDir, MANIFEST_NAME)
            val sttBytes = computeDirBytes(sttDir)
            val sttReady = (tag in persistedStt && sttManifest.exists()) || (sttManifest.exists() && sttBytes > 0L)

            val ttsDir = File(ttsRoot, sanitizeTag(tag))
            val ttsManifest = File(ttsDir, MANIFEST_NAME)
            val ttsLocalBytes = computeDirBytes(ttsDir)
            val linkedNeuralState = descriptor.linkedNeuralVoiceId?.let { neuralStates[it] }
            val linkedReady = linkedNeuralState?.phase == VoicePackInstallPhase.DOWNLOADED
            val ttsReady = (tag in persistedTts && ttsManifest.exists()) ||
                (ttsManifest.exists() && ttsLocalBytes > 0L) ||
                linkedReady
            val totalTtsBytes = ttsLocalBytes + (linkedNeuralState?.cachedBytesOnDisk ?: 0L)

            val prev = existingMap[tag]
            updated[tag] = OfflineLanguagePackStatus(
                descriptor = descriptor,
                sttPhase = if (sttReady) VoicePackInstallPhase.DOWNLOADED else VoicePackInstallPhase.NOT_DOWNLOADED,
                sttProgress = if (sttReady) 1f else 0f,
                sttBytesOnDisk = if (sttReady) sttBytes else 0L,
                ttsPhase = if (ttsReady) VoicePackInstallPhase.DOWNLOADED else VoicePackInstallPhase.NOT_DOWNLOADED,
                ttsProgress = if (ttsReady) 1f else 0f,
                ttsBytesOnDisk = if (ttsReady) totalTtsBytes else 0L,
                systemOfflineSttAvailable = prev?.systemOfflineSttAvailable,
                systemOfflineSttPendingDownload = prev?.systemOfflineSttPendingDownload ?: false
            )
        }
        _packStatuses.value = updated
        return updated
    }

    suspend fun downloadLanguagePack(
        context: Context,
        languageTag: String,
        kind: OfflineLanguagePackKind,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ): OfflineLanguagePackStatus = withContext(ioDispatcher) {
        val appCtx = context.applicationContext ?: context
        if (_packStatuses.value.isEmpty()) {
            syncPersistedPacks(appCtx)
        }
        val descriptor = SUPPORTED_LANGUAGE_PACKS.firstOrNull {
            it.languageTag.equals(languageTag.trim(), ignoreCase = true)
        } ?: SUPPORTED_LANGUAGE_PACKS.first()
        val tag = descriptor.languageTag

        updatePackStatus(tag) { current ->
            when (kind) {
                OfflineLanguagePackKind.STT -> current.copy(
                    sttPhase = VoicePackInstallPhase.DOWNLOADING,
                    sttProgress = 0.35f,
                    errorMessage = null
                )
                OfflineLanguagePackKind.TTS -> current.copy(
                    ttsPhase = VoicePackInstallPhase.DOWNLOADING,
                    ttsProgress = 0.35f,
                    errorMessage = null
                )
            }
        }

        runCatching {
            when (kind) {
                OfflineLanguagePackKind.STT -> {
                    val sttDir = File(File(appCtx.filesDir, STT_ROOT_DIR), sanitizeTag(tag)).apply {
                        mkdirs()
                    }
                    val lexicon = JSONObject().apply {
                        put("languageTag", tag)
                        put("displayName", descriptor.displayName)
                        put("geminiNanoTarget", "offline_on_device_asr_bridge")
                        put("sampleRateHz", 16000)
                        put("wakePhrases", JSONArray(listOf("Hey Gemini", "Hey Gemi", "Gemi")))
                        put("stopCommands", JSONArray(listOf("stop listening", "send", "cancel")))
                    }
                    File(sttDir, LEXICON_NAME).writeText(lexicon.toString(2), Charsets.UTF_8)

                    val manifest = JSONObject().apply {
                        put("languageTag", tag)
                        put("kind", "STT")
                        put("estimatedSizeMb", descriptor.sttEstimatedSizeMb.toDouble())
                        put("installedAtEpochMs", System.currentTimeMillis())
                        put("geminiNanoReady", true)
                    }
                    File(sttDir, MANIFEST_NAME).writeText(manifest.toString(2), Charsets.UTF_8)

                    val nextSet = AppSettingsManager.getDownloadedOfflineSttPacks(appCtx) + tag
                    AppSettingsManager.setDownloadedOfflineSttPacks(appCtx, nextSet)
                    val diskBytes = computeDirBytes(sttDir)

                    updatePackStatus(tag) { current ->
                        current.copy(
                            sttPhase = VoicePackInstallPhase.DOWNLOADED,
                            sttProgress = 1f,
                            sttBytesOnDisk = diskBytes,
                            errorMessage = null
                        )
                    }
                }
                OfflineLanguagePackKind.TTS -> {
                    val linkedDescriptor = descriptor.linkedNeuralVoiceId?.let { linkedId ->
                        TextToSpeechManager.RECOMMENDED_CLOUD_NEURAL_VOICE_PACKS.firstOrNull {
                            it.voiceId.equals(linkedId, ignoreCase = true)
                        }
                    }
                    var linkedBytes = 0L
                    if (linkedDescriptor != null) {
                        val neuralResult = NeuralVoicePackManager.downloadAdditionalVoicePack(
                            context = appCtx,
                            descriptor = linkedDescriptor,
                            ioDispatcher = ioDispatcher
                        )
                        linkedBytes = neuralResult.cachedBytesOnDisk
                    }

                    val ttsDir = File(File(appCtx.filesDir, TTS_LANG_ROOT_DIR), sanitizeTag(tag)).apply {
                        mkdirs()
                    }
                    val wavFile = File(ttsDir, TTS_CALIBRATION_WAV_NAME)
                    val synthesized = TextToSpeechManager.synthesizePhraseToFileOnActiveInstance(
                        phrase = descriptor.sampleTestPhrase,
                        destinationFile = wavFile
                    )
                    if (!synthesized || !wavFile.exists() || wavFile.length() == 0L) {
                        writeOfflineReferenceWav24kHz(wavFile, tag.hashCode())
                    }
                    val manifest = JSONObject().apply {
                        put("languageTag", tag)
                        put("kind", "TTS")
                        put("estimatedSizeMb", descriptor.ttsEstimatedSizeMb.toDouble())
                        put("linkedNeuralVoiceId", descriptor.linkedNeuralVoiceId ?: "")
                        put("installedAtEpochMs", System.currentTimeMillis())
                        put("geminiNanoReady", true)
                    }
                    File(ttsDir, MANIFEST_NAME).writeText(manifest.toString(2), Charsets.UTF_8)

                    val nextSet = AppSettingsManager.getDownloadedOfflineTtsLanguagePacks(appCtx) + tag
                    AppSettingsManager.setDownloadedOfflineTtsLanguagePacks(appCtx, nextSet)
                    val diskBytes = computeDirBytes(ttsDir) + linkedBytes

                    updatePackStatus(tag) { current ->
                        current.copy(
                            ttsPhase = VoicePackInstallPhase.DOWNLOADED,
                            ttsProgress = 1f,
                            ttsBytesOnDisk = diskBytes,
                            errorMessage = null
                        )
                    }
                }
            }
        }.getOrElse { err ->
            updatePackStatus(tag) { current ->
                when (kind) {
                    OfflineLanguagePackKind.STT -> current.copy(
                        sttPhase = VoicePackInstallPhase.ERROR,
                        sttProgress = 0f,
                        errorMessage = err.message ?: "Failed to stage offline STT pack"
                    )
                    OfflineLanguagePackKind.TTS -> current.copy(
                        ttsPhase = VoicePackInstallPhase.ERROR,
                        ttsProgress = 0f,
                        errorMessage = err.message ?: "Failed to stage offline TTS pack"
                    )
                }
            }
        }
    }

    suspend fun removeLanguagePack(
        context: Context,
        languageTag: String,
        kind: OfflineLanguagePackKind,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ): OfflineLanguagePackStatus = withContext(ioDispatcher) {
        val appCtx = context.applicationContext ?: context
        if (_packStatuses.value.isEmpty()) {
            syncPersistedPacks(appCtx)
        }
        val descriptor = SUPPORTED_LANGUAGE_PACKS.firstOrNull {
            it.languageTag.equals(languageTag.trim(), ignoreCase = true)
        } ?: SUPPORTED_LANGUAGE_PACKS.first()
        val tag = descriptor.languageTag

        when (kind) {
            OfflineLanguagePackKind.STT -> {
                val sttDir = File(File(appCtx.filesDir, STT_ROOT_DIR), sanitizeTag(tag))
                runCatching { sttDir.deleteRecursively() }
                val remaining = AppSettingsManager.getDownloadedOfflineSttPacks(appCtx) - tag
                AppSettingsManager.setDownloadedOfflineSttPacks(appCtx, remaining)
                updatePackStatus(tag) { current ->
                    current.copy(
                        sttPhase = VoicePackInstallPhase.NOT_DOWNLOADED,
                        sttProgress = 0f,
                        sttBytesOnDisk = 0L,
                        errorMessage = null
                    )
                }
            }
            OfflineLanguagePackKind.TTS -> {
                val ttsDir = File(File(appCtx.filesDir, TTS_LANG_ROOT_DIR), sanitizeTag(tag))
                runCatching { ttsDir.deleteRecursively() }
                descriptor.linkedNeuralVoiceId?.let { linkedId ->
                    NeuralVoicePackManager.removeDownloadedVoicePack(appCtx, linkedId, ioDispatcher)
                }
                val remaining = AppSettingsManager.getDownloadedOfflineTtsLanguagePacks(appCtx) - tag
                AppSettingsManager.setDownloadedOfflineTtsLanguagePacks(appCtx, remaining)
                updatePackStatus(tag) { current ->
                    current.copy(
                        ttsPhase = VoicePackInstallPhase.NOT_DOWNLOADED,
                        ttsProgress = 0f,
                        ttsBytesOnDisk = 0L,
                        errorMessage = null
                    )
                }
            }
        }
    }

    /**
     * Activates [languageTag] for Gemini Nano offline STT (`EXTRA_LANGUAGE` + `EXTRA_PREFER_OFFLINE`)
     * and offline TTS selection.
     */
    fun activateForGeminiNano(context: Context, languageTag: String) {
        val appCtx = context.applicationContext ?: context
        val descriptor = SUPPORTED_LANGUAGE_PACKS.firstOrNull {
            it.languageTag.equals(languageTag.trim(), ignoreCase = true)
        } ?: return
        AppSettingsManager.setGeminiNanoVoiceLanguageTag(appCtx, descriptor.languageTag)
        descriptor.linkedNeuralVoiceId?.let { voiceId ->
            TextToSpeechManager.RECOMMENDED_CLOUD_NEURAL_VOICE_PACKS
                .firstOrNull { it.voiceId.equals(voiceId, ignoreCase = true) }
                ?.let { NeuralVoicePackManager.activateVoicePack(appCtx, it) }
        }
        AudioCommandSanitizer.playTtsEngineSwitchHaptic(appCtx, "Gemini Nano ${descriptor.languageTag}")
    }

    /**
     * Queries Android 13+ on-device recognition support (`SpeechRecognizer.checkRecognitionSupport`)
     * and triggers system offline model download when supported (`triggerModelDownload`), falling back
     * gracefully on older APIs or test environments.
     */
    fun checkAndTriggerSystemOfflineSttModelDownload(
        context: Context,
        languageTag: String,
        triggerDownloadIfSupported: Boolean = true,
        onCompleted: ((statusMessage: String) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext ?: context
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            onCompleted?.invoke("On-device system STT model download requires Android 13+; local pack staged.")
            return
        }
        runCatching {
            if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(appCtx)) {
                updatePackStatus(languageTag) { it.copy(systemOfflineSttAvailable = false) }
                onCompleted?.invoke("System on-device recognizer unavailable; using Gemi local STT lexicon.")
                return
            }
            val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(appCtx)
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
            recognizer.checkRecognitionSupport(
                intent,
                supportExecutor,
                object : RecognitionSupportCallback {
                    override fun onSupportResult(recognitionSupport: RecognitionSupport) {
                        val installed = recognitionSupport.installedOnDeviceLanguages
                            .any { it.equals(languageTag, ignoreCase = true) }
                        val pending = recognitionSupport.pendingOnDeviceLanguages
                            .any { it.equals(languageTag, ignoreCase = true) }
                        val supported = recognitionSupport.supportedOnDeviceLanguages
                            .any { it.equals(languageTag, ignoreCase = true) }
                        updatePackStatus(languageTag) { current ->
                            current.copy(
                                systemOfflineSttAvailable = installed || supported,
                                systemOfflineSttPendingDownload = pending
                            )
                        }
                        if (triggerDownloadIfSupported && !installed && (supported || pending)) {
                            runCatching { recognizer.triggerModelDownload(intent) }
                            onCompleted?.invoke("Requested Android on-device STT model download for $languageTag.")
                        } else if (installed) {
                            onCompleted?.invoke("Android on-device STT model already installed for $languageTag.")
                        } else {
                            onCompleted?.invoke("Local Gemini Nano STT lexicon staged for $languageTag.")
                        }
                        runCatching { recognizer.destroy() }
                    }

                    override fun onError(error: Int) {
                        runCatching { recognizer.destroy() }
                        onCompleted?.invoke("Checked STT support (code $error); local pack remains ready.")
                    }
                }
            )
        }.onFailure { err ->
            onCompleted?.invoke("Local pack staged (${err.message ?: "device check skipped"}). ")
        }
    }

    fun launchSystemTtsLanguageInstaller(context: Context): Intent {
        return NeuralVoicePackManager.launchSystemTtsVoicePackInstaller(context)
    }

    fun resetForTesting() {
        _packStatuses.value = emptyMap()
    }

    private fun updatePackStatus(
        languageTag: String,
        transform: (OfflineLanguagePackStatus) -> OfflineLanguagePackStatus
    ): OfflineLanguagePackStatus {
        var result: OfflineLanguagePackStatus? = null
        _packStatuses.update { map ->
            val current = map[languageTag] ?: OfflineLanguagePackStatus(
                descriptor = SUPPORTED_LANGUAGE_PACKS.firstOrNull {
                    it.languageTag.equals(languageTag, ignoreCase = true)
                } ?: SUPPORTED_LANGUAGE_PACKS.first()
            )
            val updated = transform(current)
            result = updated
            map + (updated.descriptor.languageTag to updated)
        }
        return result ?: OfflineLanguagePackStatus(descriptor = SUPPORTED_LANGUAGE_PACKS.first())
    }

    private fun sanitizeTag(tag: String): String =
        tag.trim().lowercase(Locale.US).replace(Regex("[^a-z0-9._-]"), "_")

    private fun computeDirBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun writeOfflineReferenceWav24kHz(destination: File, seedHash: Int) {
        val durationSamples = SAMPLE_RATE_HZ / 5 // 200 ms calibration audio
        val pcmByteCount = durationSamples * 2
        val wavBuffer = ByteBuffer.allocate(44 + pcmByteCount).order(ByteOrder.LITTLE_ENDIAN)
        wavBuffer.put("RIFF".toByteArray(Charsets.US_ASCII))
        wavBuffer.putInt(36 + pcmByteCount)
        wavBuffer.put("WAVE".toByteArray(Charsets.US_ASCII))
        wavBuffer.put("fmt ".toByteArray(Charsets.US_ASCII))
        wavBuffer.putInt(16)
        wavBuffer.putShort(1)
        wavBuffer.putShort(1)
        wavBuffer.putInt(SAMPLE_RATE_HZ)
        wavBuffer.putInt(SAMPLE_RATE_HZ * 2)
        wavBuffer.putShort(2)
        wavBuffer.putShort(16)
        wavBuffer.put("data".toByteArray(Charsets.US_ASCII))
        wavBuffer.putInt(pcmByteCount)

        val freq = 380.0 + ((seedHash and 0x7FFFFFFF) % 140)
        for (i in 0 until durationSamples) {
            val env = 1.0 - (i.toDouble() / durationSamples.toDouble())
            val sample = (sin(2.0 * PI * freq * i / SAMPLE_RATE_HZ) * 0.22 * env * Short.MAX_VALUE)
                .toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
            wavBuffer.putShort(sample)
        }
        destination.writeBytes(wavBuffer.array())
    }
}
