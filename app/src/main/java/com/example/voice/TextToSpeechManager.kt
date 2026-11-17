package com.example.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

/**
 * Android [TextToSpeech] engine manager for speaking completed Gemini responses aloud:
 *
 * 1. **High-Quality English Synthesis**:
 *    - Initializes [TextToSpeech] with [Locale.US] (falling back to [Locale.ENGLISH] if needed)
 *      and selects a high-quality English voice when available.
 * 2. **Automatic Post-Stream Playback**:
 *    - Speaks the completed assistant response text aloud via `QUEUE_FLUSH` (or chunked `QUEUE_ADD`
 *      for long multi-paragraph replies).
 * 3. **Explicit 300ms Acoustic Settling Delay**:
 *    - Listens for [UtteranceProgressListener.onDone] and enforces a mandatory
 *      [ACOUSTIC_SETTLING_DELAY_MS] (`300ms`) delay after playback finishes before invoking
 *      [onPlaybackSettledAndReadyToListen] (`SpeechRecognitionCoordinator.startListening()`),
 *      preventing speaker tail audio from feeding back into the microphone.
 * 4. **Instant Barge-In Support**:
 *    - If the user begins speaking while TTS is active, [bargeInAndStop] immediately calls
 *      `tts.stop()`, cancels any pending settling timer, and switches back to listening.
 */
class TextToSpeechManager(
    context: Context,
    private val scope: CoroutineScope,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val onPlaybackStarted: () -> Unit = {},
    private val onPlaybackSettledAndReadyToListen: () -> Unit = {},
    private val onBargeInStopped: () -> Unit = {}
) : TextToSpeech.OnInitListener {

    companion object {
        private const val TAG = "TextToSpeechManager"

        /**
         * Explicit 500ms debounced acoustic settling delay after TTS playback completes before
         * re-initializing `WakeWordVoiceService` and restarting `SpeechRecognitionCoordinator.startListening()`.
         */
        const val ACOUSTIC_SETTLING_DELAY_MS = 500L

        /**
         * Fallback timeout (1500ms) when `speak()` is invoked before Android 16's `TextToSpeech.onInit`
         * finishes binding, ensuring `_isSpeaking` and `PROCESSING` never hang indefinitely.
         */
        const val UNINITIALIZED_FALLBACK_TIMEOUT_MS = 1500L

        /**
         * Maximum character length per single `TextToSpeech.speak()` utterance chunk.
         */
        private const val MAX_UTTERANCE_CHARS = 3500

        /**
         * Strips markdown formatting symbols (`**`, `*`, `` ` ``, `#`) so spoken synthesis sounds natural.
         */
        fun sanitizeMarkdownForSpeech(rawText: String): String {
            if (rawText.isBlank()) return ""
            return rawText
                .replace(Regex("```[\\s\\S]*?```"), " code block ")
                .replace(Regex("`([^`]+)`"), "$1")
                .replace(Regex("\\*\\*([^*]+)\\*\\*"), "$1")
                .replace(Regex("\\*([^*]+)\\*"), "$1")
                .replace(Regex("^#{1,6}\\s*", RegexOption.MULTILINE), "")
                .replace(Regex("\\[([^\\]]+)]\\([^)]+\\)"), "$1")
                .replace(Regex("\\s+"), " ")
                .trim()
        }
    }

    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    private var settlingJob: Job? = null
    private var pendingInitFallbackJob: Job? = null
    private var pendingTextBeforeInit: String? = null
    private var currentVolume: Float = 1.0f
    private val activeUtterances: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    @Volatile
    private var activeFinalUtteranceId: String? = null

    private val _isInitialized = MutableStateFlow(false)
    val isInitialized: StateFlow<Boolean> = _isInitialized.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val _lastSpokenText = MutableStateFlow("")
    val lastSpokenText: StateFlow<String> = _lastSpokenText.asStateFlow()

    val hasPendingSettlingDelay: Boolean
        get() = settlingJob?.isActive == true

    init {
        initializeEngine()
    }

    private fun initializeEngine() {
        try {
            tts = TextToSpeech(appContext, this)
        } catch (e: Exception) {
            Log.w(TAG, "TextToSpeech initialization failed in environment: ${e.message}")
            com.example.util.VoiceCrashlyticsMonitor.recordVoiceException("TextToSpeechManager", "initializeEngine", e)
            _isInitialized.value = false
        }
    }

    override fun onInit(status: Int) {
        pendingInitFallbackJob?.cancel()
        pendingInitFallbackJob = null
        if (status == TextToSpeech.SUCCESS) {
            val engine = tts ?: return
            val localeResult = engine.setLanguage(Locale.US)
            if (localeResult == TextToSpeech.LANG_MISSING_DATA ||
                localeResult == TextToSpeech.LANG_NOT_SUPPORTED
            ) {
                engine.setLanguage(Locale.ENGLISH)
            }
            // Select a high-quality English voice when available
            try {
                val bestVoice = engine.voices
                    ?.filter { voice ->
                        voice.locale.language.equals(Locale.ENGLISH.language, ignoreCase = true) &&
                            !voice.isNetworkConnectionRequired
                    }
                    ?.maxByOrNull { it.quality }
                if (bestVoice != null) {
                    engine.voice = bestVoice
                }
            } catch (_: Exception) {
            }
            try {
                val mediaSpeechAttrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                engine.setAudioAttributes(mediaSpeechAttrs)
            } catch (_: Exception) {
            }
            engine.setSpeechRate(1.02f)
            engine.setPitch(1.0f)
            engine.setOnUtteranceProgressListener(utteranceProgressListener)
            _isInitialized.value = true

            val queued = pendingTextBeforeInit
            pendingTextBeforeInit = null
            if (!queued.isNullOrBlank()) {
                speak(queued)
            }
        } else {
            Log.w(TAG, "TextToSpeech onInit returned status=$status")
            _isInitialized.value = false
            val hadQueuedOrActiveSpeech = !pendingTextBeforeInit.isNullOrBlank() || _isSpeaking.value
            pendingTextBeforeInit = null
            if (hadQueuedOrActiveSpeech) {
                scheduleAcousticSettlingBeforeListening(ACOUSTIC_SETTLING_DELAY_MS)
            }
        }
    }

    internal val utteranceProgressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            settlingJob?.cancel()
            settlingJob = null
            if (!utteranceId.isNullOrBlank()) {
                activeUtterances.add(utteranceId)
            }
            _isSpeaking.value = true
            scope.launch(mainDispatcher) {
                onPlaybackStarted()
            }
        }

        override fun onDone(utteranceId: String?) {
            if (!utteranceId.isNullOrBlank()) {
                activeUtterances.remove(utteranceId)
            }
            if (activeUtterances.isEmpty() || utteranceId == null || utteranceId == activeFinalUtteranceId) {
                activeUtterances.clear()
                scheduleAcousticSettlingBeforeListening(ACOUSTIC_SETTLING_DELAY_MS)
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            if (!utteranceId.isNullOrBlank()) {
                activeUtterances.remove(utteranceId)
            }
            if (activeUtterances.isEmpty() || utteranceId == null || utteranceId == activeFinalUtteranceId) {
                activeUtterances.clear()
                scheduleAcousticSettlingBeforeListening(ACOUSTIC_SETTLING_DELAY_MS)
            }
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            com.example.util.VoiceCrashlyticsMonitor.recordVoiceAnomaly(
                component = "TextToSpeechManager",
                operation = "utteranceProgressListener.onError",
                reason = "TTS synthesis errorCode=$errorCode",
                metadata = mapOf("error_code" to errorCode.toString())
            )
            if (!utteranceId.isNullOrBlank()) {
                activeUtterances.remove(utteranceId)
            }
            if (activeUtterances.isEmpty() || utteranceId == null || utteranceId == activeFinalUtteranceId) {
                activeUtterances.clear()
                scheduleAcousticSettlingBeforeListening(ACOUSTIC_SETTLING_DELAY_MS)
            }
        }

        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            if (!utteranceId.isNullOrBlank()) {
                activeUtterances.remove(utteranceId)
            }
            _isSpeaking.value = false
            if (activeUtterances.isEmpty() || utteranceId == null || utteranceId == activeFinalUtteranceId) {
                activeUtterances.clear()
                scheduleAcousticSettlingBeforeListening(ACOUSTIC_SETTLING_DELAY_MS)
            }
        }
    }

    /**
     * Enforces an explicit 500ms debounced delay after `UtteranceProgressListener.onDone`
     * (as well as `onError` and `onStop`) before re-initializing [WakeWordVoiceService]
     * and invoking [onPlaybackSettledAndReadyToListen].
     */
    private fun scheduleAcousticSettlingBeforeListening(delayMs: Long = ACOUSTIC_SETTLING_DELAY_MS) {
        settlingJob?.cancel()
        settlingJob = scope.launch(mainDispatcher) {
            _isSpeaking.value = false
            delay(delayMs.coerceAtLeast(ACOUSTIC_SETTLING_DELAY_MS))
            if (!_isSpeaking.value && activeUtterances.isEmpty()) {
                WakeWordVoiceService.resumeAfterInternalDictationInMemory()
                onPlaybackSettledAndReadyToListen()
            }
        }
    }

    /**
     * Speaks [text] aloud using Android [TextToSpeech].
     * Synchronously releases [WakeWordVoiceService]'s [android.media.AudioRecord] (`"tts_speaking"`)
     * before opening the TTS audio stream, and waits [ACOUSTIC_SETTLING_DELAY_MS] (`500ms`) after
     * `onDone` / `onError` / `onStop` before re-initializing [WakeWordVoiceService].
     */
    fun speak(text: String) {
        val cleanText = sanitizeMarkdownForSpeech(text)
        if (cleanText.isBlank()) {
            scheduleAcousticSettlingBeforeListening(ACOUSTIC_SETTLING_DELAY_MS)
            return
        }
        _lastSpokenText.value = cleanText
        settlingJob?.cancel()
        settlingJob = null
        pendingInitFallbackJob?.cancel()
        pendingInitFallbackJob = null

        // 1. Yield Before Speech: Synchronously stop and release WakeWordVoiceService's AudioRecord
        //    BEFORE invoking tts.speak() so the microphone is cleanly released prior to opening the TTS stream.
        WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("tts_speaking")
        _isSpeaking.value = true
        onPlaybackStarted()

        val engine = tts
        if (engine == null || !_isInitialized.value) {
            pendingTextBeforeInit = cleanText
            // If TTS is unavailable in headless/test container or slow to bind on Android 16, ensure settling always fires
            if (engine == null) {
                scheduleAcousticSettlingBeforeListening(ACOUSTIC_SETTLING_DELAY_MS)
            } else {
                pendingInitFallbackJob = scope.launch(mainDispatcher) {
                    delay(UNINITIALIZED_FALLBACK_TIMEOUT_MS)
                    if (!_isInitialized.value && (_isSpeaking.value || !pendingTextBeforeInit.isNullOrBlank())) {
                        pendingTextBeforeInit = null
                        activeUtterances.clear()
                        scheduleAcousticSettlingBeforeListening(ACOUSTIC_SETTLING_DELAY_MS)
                    }
                }
            }
            return
        }

        try {
            val chunks = chunkTextForUtterances(cleanText)
            if (chunks.isEmpty()) {
                scheduleAcousticSettlingBeforeListening(ACOUSTIC_SETTLING_DELAY_MS)
                return
            }
            ensureMediaSpeakerRoute(engine)
            engine.setOnUtteranceProgressListener(utteranceProgressListener)
            activeUtterances.clear()

            chunks.forEachIndexed { index, chunk ->
                val utteranceId = "gemini_tts_${UUID.randomUUID()}"
                activeUtterances.add(utteranceId)
                if (index == chunks.lastIndex) {
                    activeFinalUtteranceId = utteranceId
                }
                val queueMode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                val params = Bundle().apply {
                    putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
                    putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, currentVolume.coerceIn(0f, 1f))
                }
                val result = engine.speak(chunk, queueMode, params, utteranceId)
                if (result == TextToSpeech.ERROR) {
                    activeUtterances.remove(utteranceId)
                    if (index == chunks.lastIndex && activeUtterances.isEmpty()) {
                        scheduleAcousticSettlingBeforeListening(ACOUSTIC_SETTLING_DELAY_MS)
                    }
                }
            }
            if (activeUtterances.isEmpty() && settlingJob?.isActive != true) {
                scheduleAcousticSettlingBeforeListening(ACOUSTIC_SETTLING_DELAY_MS)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error during TextToSpeech.speak: ${e.message}")
            com.example.util.VoiceCrashlyticsMonitor.recordVoiceException("TextToSpeechManager", "speak", e)
            activeUtterances.clear()
            scheduleAcousticSettlingBeforeListening(ACOUSTIC_SETTLING_DELAY_MS)
        }
    }

    /**
     * Barge-in handler: if the user begins speaking while TTS is active, immediately calls
     * `tts.stop()`, cancels any pending settling timer, and invokes [onBargeInStopped] so
     * recognition can immediately capture the user's speech.
     */
    fun bargeInAndStop() {
        val hadPendingSettling = settlingJob?.isActive == true
        settlingJob?.cancel()
        settlingJob = null
        pendingInitFallbackJob?.cancel()
        pendingInitFallbackJob = null
        pendingTextBeforeInit = null
        activeFinalUtteranceId = null
        activeUtterances.clear()
        val wasSpeaking = _isSpeaking.value
        _isSpeaking.value = false
        try {
            tts?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping TTS during barge-in: ${e.message}")
        }
        if (wasSpeaking || hadPendingSettling) {
            scope.launch(mainDispatcher) {
                onBargeInStopped()
            }
        }
    }

    /**
     * Stops active TTS synthesis immediately.
     */
    fun stop(notifyStopped: Boolean = false) {
        val wasActive = _isSpeaking.value || settlingJob?.isActive == true || pendingInitFallbackJob?.isActive == true
        settlingJob?.cancel()
        settlingJob = null
        pendingInitFallbackJob?.cancel()
        pendingInitFallbackJob = null
        pendingTextBeforeInit = null
        activeFinalUtteranceId = null
        activeUtterances.clear()
        _isSpeaking.value = false
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
        if (notifyStopped && wasActive) {
            scope.launch(mainDispatcher) {
                onBargeInStopped()
            }
        }
    }

    fun setVolume(volume: Float) {
        currentVolume = volume.coerceIn(0f, 1f)
    }

    /**
     * Ensures Samsung One UI / SoundAlive routes assistant speech through the full-volume
     * stereo media stream (STREAM_MUSIC / USAGE_MEDIA) rather than getting trapped on the
     * quiet top earpiece (MODE_IN_COMMUNICATION) when Bluetooth SCO is not connected.
     */
    private fun ensureMediaSpeakerRoute(engine: TextToSpeech) {
        try {
            val mediaSpeechAttrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            engine.setAudioAttributes(mediaSpeechAttrs)
        } catch (_: Exception) {
        }
        try {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            @Suppress("DEPRECATION")
            val isScoActive = am.isBluetoothScoOn
            if (!isScoActive && am.mode == AudioManager.MODE_IN_COMMUNICATION) {
                am.mode = AudioManager.MODE_NORMAL
            }
        } catch (_: Exception) {
        }
    }

    fun shutdown() {
        stop()
        try {
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
        _isInitialized.value = false
    }

    private fun chunkTextForUtterances(text: String): List<String> {
        if (text.length <= MAX_UTTERANCE_CHARS) return listOf(text)
        val chunks = mutableListOf<String>()
        var remaining = text
        while (remaining.isNotEmpty()) {
            if (remaining.length <= MAX_UTTERANCE_CHARS) {
                chunks.add(remaining.trim())
                break
            }
            val splitIdx = remaining.lastIndexOf(". ", MAX_UTTERANCE_CHARS)
                .takeIf { it > 200 }
                ?: remaining.lastIndexOf(' ', MAX_UTTERANCE_CHARS).takeIf { it > 200 }
                ?: MAX_UTTERANCE_CHARS
            chunks.add(remaining.substring(0, splitIdx + 1).trim())
            remaining = remaining.substring(splitIdx + 1).trim()
        }
        return chunks.filter { it.isNotBlank() }
    }
}
