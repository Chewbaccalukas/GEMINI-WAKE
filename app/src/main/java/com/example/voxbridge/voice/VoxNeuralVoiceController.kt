package com.example.voxbridge.voice

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.security.MessageDigest
import java.util.Locale

data class VoxLocaleOption(
    val languageTag: String,
    val displayName: String,
    val regionBadge: String
) {
    fun toLocale(): Locale = Locale.forLanguageTag(languageTag)
}

data class VoxHandsFreeComposerState(
    val isContinuousAutoSendEnabled: Boolean = false,
    val isComposerDictating: Boolean = false,
    val isPassiveWakePausedByComposer: Boolean = false,
    val isAwaitingPostTtsSettle: Boolean = false,
    val settleBufferMs: Long = VoxNeuralVoiceController.POST_TTS_SETTLE_BUFFER_MS,
    val autoPausedReason: String? = null,
    val lastRearmEpochMs: Long = 0L
)

/**
 * Manages VoxBridge per-channel BCP-47 neural TTS synthesis (`0.5x–2.0x` pitch/rate, WAV cache)
 * and the continuous hands-free chat composer state machine (`300ms` post-TTS settle buffer,
 * passive wake-word pause, and immediate auto-pause on text focus or screen/tab switch).
 */
object VoxNeuralVoiceController {
    const val POST_TTS_SETTLE_BUFFER_MS = 300L
    const val MIN_SPEECH_PARAM = 0.5f
    const val MAX_SPEECH_PARAM = 2.0f
    private const val MAX_CACHE_BYTES = 50L * 1024L * 1024L

    val SUPPORTED_LOCALES: List<VoxLocaleOption> = listOf(
        VoxLocaleOption("en-US", "English (United States)", "US"),
        VoxLocaleOption("en-GB", "English (United Kingdom)", "UK"),
        VoxLocaleOption("es-ES", "Español (España)", "ES"),
        VoxLocaleOption("fr-FR", "Français (France)", "FR"),
        VoxLocaleOption("de-DE", "Deutsch (Deutschland)", "DE"),
        VoxLocaleOption("ja-JP", "日本語 (日本)", "JP"),
        VoxLocaleOption("ko-KR", "한국어 (대한민국)", "KR"),
        VoxLocaleOption("pt-BR", "Português (Brasil)", "BR"),
        VoxLocaleOption("it-IT", "Italiano (Italia)", "IT"),
        VoxLocaleOption("hi-IN", "हिन्दी (भारत)", "IN")
    )

    private val _composerState = MutableStateFlow(VoxHandsFreeComposerState())
    val composerState: StateFlow<VoxHandsFreeComposerState> = _composerState.asStateFlow()

    private val _isChannelSpeaking = MutableStateFlow(false)
    val isChannelSpeaking: StateFlow<Boolean> = _isChannelSpeaking.asStateFlow()

    private var ttsEngine: TextToSpeech? = null
    @Volatile
    private var isTtsReady = false
    private var settleJob: Job? = null

    fun clampVoiceParam(value: Float): Float = value.coerceIn(MIN_SPEECH_PARAM, MAX_SPEECH_PARAM)

    fun resolveLocale(languageTag: String): Locale {
        val clean = languageTag.trim().ifBlank { "en-US" }
        return Locale.forLanguageTag(clean)
    }

    fun speakChannelPreview(
        context: Context,
        text: String,
        languageTag: String,
        pitch: Float,
        speechRate: Float,
        onComplete: () -> Unit = {}
    ) {
        val cleanText = text.trim().ifBlank { return }
        val safePitch = clampVoiceParam(pitch)
        val safeRate = clampVoiceParam(speechRate)
        val targetLocale = resolveLocale(languageTag)

        ensureTtsEngine(context) { engine ->
            runCatching {
                engine.language = targetLocale
                engine.setPitch(safePitch)
                engine.setSpeechRate(safeRate)
                val utteranceId = "vox_preview_${System.currentTimeMillis()}"
                _isChannelSpeaking.value = true
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {
                        _isChannelSpeaking.value = true
                    }

                    override fun onDone(id: String?) {
                        _isChannelSpeaking.value = false
                        onComplete()
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) {
                        _isChannelSpeaking.value = false
                        onComplete()
                    }
                })
                engine.speak(cleanText, TextToSpeech.QUEUE_FLUSH, Bundle(), utteranceId)
            }.onFailure {
                _isChannelSpeaking.value = false
                onComplete()
            }
        }
    }

    fun stopChannelPreview() {
        runCatching { ttsEngine?.stop() }
        _isChannelSpeaking.value = false
    }

    fun synthesizeToWavCacheFile(
        context: Context,
        channelId: String,
        text: String,
        languageTag: String,
        pitch: Float,
        speechRate: Float
    ): File {
        val cacheDir = File(context.filesDir, "voxbridge_cache").apply { mkdirs() }
        pruneCacheDirIfNeeded(cacheDir)
        val hash = MessageDigest.getInstance("SHA-256")
            .digest("$channelId|$languageTag|$pitch|$speechRate|$text".toByteArray())
            .take(8)
            .joinToString("") { "%02x".format(it) }
        val targetFile = File(cacheDir, "vox_${channelId}_$hash.wav")
        ensureTtsEngine(context) { engine ->
            runCatching {
                engine.language = resolveLocale(languageTag)
                engine.setPitch(clampVoiceParam(pitch))
                engine.setSpeechRate(clampVoiceParam(speechRate))
                engine.synthesizeToFile(text, Bundle(), targetFile, "synth_$hash")
            }
        }
        return targetFile
    }

    private fun pruneCacheDirIfNeeded(dir: File) {
        val files = dir.listFiles()?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= MAX_CACHE_BYTES) break
            val len = f.length()
            if (f.delete()) {
                total -= len
            }
        }
    }

    private fun ensureTtsEngine(context: Context, onReady: (TextToSpeech) -> Unit) {
        val existing = ttsEngine
        if (existing != null && isTtsReady) {
            onReady(existing)
            return
        }
        var created: TextToSpeech? = null
        created = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                isTtsReady = true
                created?.let(onReady)
            }
        }
        ttsEngine = created
    }

    // =========================================================================
    // Continuous Hands-Free Composer Mode (300ms Post-TTS Settle + Focus Guard)
    // =========================================================================

    fun setContinuousAutoSendEnabled(
        enabled: Boolean,
        onPausePassiveWakeListener: () -> Unit = {},
        onStartComposerMic: () -> Unit = {},
        onStopComposerMicAndResumeWake: () -> Unit = {}
    ) {
        settleJob?.cancel()
        if (enabled) {
            onPausePassiveWakeListener()
            _composerState.value = VoxHandsFreeComposerState(
                isContinuousAutoSendEnabled = true,
                isComposerDictating = true,
                isPassiveWakePausedByComposer = true,
                isAwaitingPostTtsSettle = false,
                autoPausedReason = null,
                lastRearmEpochMs = System.currentTimeMillis()
            )
            onStartComposerMic()
        } else {
            _composerState.value = VoxHandsFreeComposerState(
                isContinuousAutoSendEnabled = false,
                isComposerDictating = false,
                isPassiveWakePausedByComposer = false,
                isAwaitingPostTtsSettle = false,
                autoPausedReason = null
            )
            onStopComposerMicAndResumeWake()
        }
    }

    /**
     * Enforces a mandatory `>= 300ms` post-TTS acoustic settle buffer before re-arming
     * continuous hands-free composer dictation so assistant playback never feeds back into STT.
     */
    fun schedulePostTtsRearmIfContinuousActive(
        scope: CoroutineScope,
        settleDelayMs: Long = POST_TTS_SETTLE_BUFFER_MS,
        onRearmComposerMic: () -> Unit
    ) {
        if (!_composerState.value.isContinuousAutoSendEnabled) return
        val enforcedDelay = settleDelayMs.coerceAtLeast(POST_TTS_SETTLE_BUFFER_MS)
        settleJob?.cancel()
        _composerState.update {
            it.copy(
                isComposerDictating = false,
                isAwaitingPostTtsSettle = true
            )
        }
        settleJob = scope.launch {
            delay(enforcedDelay)
            if (_composerState.value.isContinuousAutoSendEnabled &&
                _composerState.value.autoPausedReason == null
            ) {
                _composerState.update {
                    it.copy(
                        isComposerDictating = true,
                        isPassiveWakePausedByComposer = true,
                        isAwaitingPostTtsSettle = false,
                        lastRearmEpochMs = System.currentTimeMillis()
                    )
                }
                onRearmComposerMic()
            } else {
                _composerState.update { it.copy(isAwaitingPostTtsSettle = false) }
            }
        }
    }

    /**
     * Auto-pauses continuous hands-free composer dictation immediately when the user focuses
     * the text field to type manually.
     */
    fun onComposerTextFocusChanged(
        focused: Boolean,
        onStopComposerMic: () -> Unit = {}
    ) {
        if (focused && _composerState.value.isContinuousAutoSendEnabled) {
            settleJob?.cancel()
            _composerState.update {
                it.copy(
                    isContinuousAutoSendEnabled = false,
                    isComposerDictating = false,
                    isPassiveWakePausedByComposer = false,
                    isAwaitingPostTtsSettle = false,
                    autoPausedReason = "Paused on text input focus"
                )
            }
            onStopComposerMic()
        }
    }

    /**
     * Auto-pauses continuous hands-free composer dictation immediately on screen or tab switch.
     */
    fun onScreenOrTabSwitched(
        reason: String = "Paused on screen switch",
        onStopComposerMic: () -> Unit = {}
    ) {
        if (_composerState.value.isContinuousAutoSendEnabled || _composerState.value.isComposerDictating) {
            settleJob?.cancel()
            _composerState.update {
                it.copy(
                    isContinuousAutoSendEnabled = false,
                    isComposerDictating = false,
                    isPassiveWakePausedByComposer = false,
                    isAwaitingPostTtsSettle = false,
                    autoPausedReason = reason
                )
            }
            onStopComposerMic()
        }
    }

    internal fun resetForTesting() {
        settleJob?.cancel()
        settleJob = null
        _composerState.value = VoxHandsFreeComposerState()
        _isChannelSpeaking.value = false
    }
}
