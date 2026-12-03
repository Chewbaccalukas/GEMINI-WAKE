package com.example.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.audiofx.LoudnessEnhancer
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin

private const val TAG = "StreamingVoicePlayer"

enum class VoiceEngineMode(val displayName: String, val description: String) {
    GEMINI_ORION(
        "Gemini Neural Voice (Orion)",
        "Low-latency 24kHz neural speech streaming directly from Gemini"
    ),
    SYSTEM_TTS(
        "System Android TTS",
        "On-device Android text-to-speech engine"
    ),
    MUTED(
        "Muted",
        "Silence audio playback; display text responses only"
    )
}

/**
 * Low-latency streaming AudioTrack player for Gemini Neural Voice (Orion).
 * Decodes incoming 24kHz / 16-bit mono PCM chunks on the fly and streams
 * Orion's voice directly to the speaker without waiting for full response generation.
 */
class StreamingVoicePlayer(
    val sampleRate: Int = SAMPLE_RATE_HZ,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default),
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate
) {

    companion object {
        const val SAMPLE_RATE_HZ = 24000
        const val CHANNEL_OUT_CONFIG = AudioFormat.CHANNEL_OUT_MONO
        const val AUDIO_ENCODING = AudioFormat.ENCODING_PCM_16BIT
        const val TRANSFER_MODE = AudioTrack.MODE_STREAM

        @Volatile
        private var activeInstanceRef: java.lang.ref.WeakReference<StreamingVoicePlayer>? = null

        fun getActiveInstance(): StreamingVoicePlayer? = activeInstanceRef?.get()
    }

    val channelConfig: Int = CHANNEL_OUT_CONFIG
    val audioEncoding: Int = AUDIO_ENCODING
    val transferMode: Int = TRANSFER_MODE

    private var audioTrack: AudioTrack? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private val audioQueue = Channel<ByteArray>(Channel.UNLIMITED)
    private var playbackJob: Job? = null
    private var pitchCollectorJob: Job? = null
    private var volumeBoostCollectorJob: Job? = null
    @Volatile
    private var isVolumeBoost3DbEnabled: Boolean = AudioStateMediator.ttsVolumeBoostEnabled.value ||
        com.example.util.AppSettingsManager.ttsVolumeBoostEnabled.value
    private val playbackGeneration = java.util.concurrent.atomic.AtomicLong(0L)

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _lastVoiceSamplePlayedTime = MutableStateFlow<Long?>(null)
    val lastVoiceSamplePlayedTime: StateFlow<Long?> = _lastVoiceSamplePlayedTime.asStateFlow()

    private val _lastChunkPresentationTimestampMs = MutableStateFlow(System.currentTimeMillis())
    val lastChunkPresentationTimestampMs: StateFlow<Long> = _lastChunkPresentationTimestampMs.asStateFlow()

    var onPlaybackCompleted: (() -> Unit)? = null

    init {
        activeInstanceRef = java.lang.ref.WeakReference(this)
        initAudioTrack()
        startPlaybackLoop()
        pitchCollectorJob = scope.launch(Dispatchers.Default) {
            com.example.util.AppSettingsManager.ttsSpeechPitch.collect { updatedPitch ->
                setPlaybackPitch(updatedPitch)
            }
        }
        volumeBoostCollectorJob = scope.launch(Dispatchers.Default) {
            kotlinx.coroutines.flow.combine(
                AudioStateMediator.ttsVolumeBoostEnabled,
                AudioStateMediator.effectiveTtsOutputVolume,
                com.example.util.AppSettingsManager.ttsVolumeBoostEnabled
            ) { mediatorBoosted, _, settingsBoosted ->
                mediatorBoosted || settingsBoosted
            }.collect { boosted ->
                setVolumeBoost3DbEnabled(boosted)
                runCatching {
                    audioTrack?.setVolume(AudioStateMediator.resolveTrackOutputVolume())
                }
            }
        }
    }

    private fun initAudioTrack() {
        try {
            val minBufferSize = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(sampleRate * 2 / 10) // At least 100ms buffer at 24000 Hz mono 16-bit

            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()

            val format = AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build()

            val track = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBufferSize * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            if (track.state == AudioTrack.STATE_INITIALIZED) {
                runCatching { track.setVolume(currentVolume.coerceIn(0f, 1f)) }
                val preferredOut = AudioRouteMonitor.resolvePreferredOutputDevice(boundAppContext)
                if (preferredOut != null) {
                    runCatching { track.setPreferredDevice(preferredOut) }
                }
                applyPitchToTrack(track, currentPitch)
                audioTrack = track
                applyVolumeBoostToTrack(track, isVolumeBoost3DbEnabled)
            } else {
                Log.w(TAG, "AudioTrack failed to initialize in MODE_STREAM")
                track.release()
                audioTrack = null
            }
        } catch (e: Exception) {
            Log.w(TAG, "AudioTrack initialization error: ${e.message}")
            com.example.util.VoiceCrashlyticsMonitor.recordVoiceException("StreamingVoicePlayer", "initAudioTrack", e)
        }
    }

    private fun notifyPlaybackCompletedOnMain() {
        MessageSentimentHapticEngine.markNeuralTtsPlaybackIdle()
        val cb = onPlaybackCompleted ?: return
        scope.launch(mainDispatcher) {
            cb.invoke()
        }
    }

    private fun startPlaybackLoop() {
        playbackJob?.cancel()
        playbackJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val chunk = audioQueue.receiveCatching().getOrNull() ?: break
                if (chunk.isEmpty() || WakeWordManager.isPcmByteBufferSilent(chunk, chunk.size)) {
                    if (audioQueue.isEmpty) {
                        val wasPlaying = _isPlaying.value
                        _isPlaying.value = false
                        if (wasPlaying) {
                            notifyPlaybackCompletedOnMain()
                        }
                    }
                    continue
                }

                _isPlaying.value = true
                _lastChunkPresentationTimestampMs.value = WakeWordManager.resolvePresentationTimestamp(System.currentTimeMillis())
                if (audioTrack == null || audioTrack?.state != AudioTrack.STATE_INITIALIZED) {
                    initAudioTrack()
                }
                val track = audioTrack
                if (track != null && track.state == AudioTrack.STATE_INITIALIZED) {
                    try {
                        applyPitchToTrack(track, currentPitch)
                        if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                            track.play()
                        }
                        emitBoundedSpeakingHapticIfEnabled()
                        track.write(chunk, 0, chunk.size, AudioTrack.WRITE_BLOCKING)
                    } catch (e: Exception) {
                        Log.w(TAG, "AudioTrack write error: ${e.message}")
                        com.example.util.VoiceCrashlyticsMonitor.recordVoiceException("StreamingVoicePlayer", "audioTrack.write", e)
                        runCatching { track.release() }
                        audioTrack = null
                    }
                }

                if (audioQueue.isEmpty) {
                    _isPlaying.value = false
                    notifyPlaybackCompletedOnMain()
                }
            }
        }
    }

    /**
     * Feeds raw 24kHz 16-bit PCM byte chunk from Gemini model responses for immediate streaming playback.
     */
    fun feedPcmChunk(pcmData: ByteArray, presentationTimestampMs: Long = System.currentTimeMillis()) {
        if (AudioStateMediator.isNonAuditoryNavigationGateLocked()) return
        if (pcmData.isEmpty() || WakeWordManager.isPcmByteBufferSilent(pcmData, pcmData.size)) return
        _lastChunkPresentationTimestampMs.value = WakeWordManager.resolvePresentationTimestamp(presentationTimestampMs)
        _isPlaying.value = true
        try {
            audioQueue.trySend(pcmData)
        } catch (_: Exception) {
            // Ignored if channel is stopped or closed
        }
    }

    /**
     * Decodes Base64-encoded PCM chunk from Gemini model responses and feeds into streaming playback queue.
     * Rejects plain-text internal status or command strings.
     */
    fun feedBase64Chunk(base64Data: String) {
        val trimmed = base64Data.trim()
        if (trimmed.isEmpty() || AudioCommandSanitizer.isSystemOrCommandStatusString(trimmed)) return
        try {
            val decoded = Base64.decode(trimmed, Base64.DEFAULT)
            feedPcmChunk(decoded, System.currentTimeMillis())
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decode base64 audio chunk: ${e.message}")
            com.example.util.VoiceCrashlyticsMonitor.recordVoiceException("StreamingVoicePlayer", "feedBase64Chunk", e)
        }
    }

    private var currentVolume: Float = 1.0f
    val volume: Float
        get() = currentVolume

    @Volatile
    private var currentPitch: Float = com.example.util.AppSettingsManager.ttsSpeechPitch.value
        .coerceIn(
            com.example.util.AppSettingsManager.MIN_TTS_SPEECH_PITCH,
            com.example.util.AppSettingsManager.MAX_TTS_SPEECH_PITCH
        )
    val playbackPitch: Float
        get() = currentPitch

    @Volatile
    private var boundAppContext: Context? = null

    @Volatile
    private var lastSpeakingHapticAtMs: Long = 0L

    fun attachContext(context: Context) {
        boundAppContext = context.applicationContext ?: context
        AudioRouteMonitor.registerAudioDeviceCallback(boundAppContext!!)
        refreshAudioOutputRoute()
    }

    fun refreshAudioOutputRoute() {
        val ctx = boundAppContext ?: return
        AudioRouteMonitor.applyPreferredOutputRouting(ctx)
        val track = audioTrack ?: return
        if (track.state == AudioTrack.STATE_INITIALIZED) {
            val preferredOut = AudioRouteMonitor.resolvePreferredOutputDevice(ctx)
            runCatching { track.setPreferredDevice(preferredOut) }
        }
    }

    /**
     * Updates the playback volume (0.0 to 1.0) via [AudioStateMediator].
     */
    fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        currentVolume = clamped
        AudioStateMediator.setBaseTtsOutputVolume(clamped, source = "streaming_voice_player")
        try {
            audioTrack?.setVolume(AudioStateMediator.resolveTrackOutputVolume())
        } catch (e: Exception) {
            Log.w(TAG, "Error setting volume: ${e.message}")
        }
    }

    /**
     * Updates the neural voice AudioTrack pitch multiplier (`0.50f`..`2.00f`).
     */
    fun setPlaybackPitch(pitch: Float) {
        val clamped = if (pitch.isNaN()) {
            com.example.util.AppSettingsManager.DEFAULT_TTS_SPEECH_PITCH
        } else {
            pitch.coerceIn(
                com.example.util.AppSettingsManager.MIN_TTS_SPEECH_PITCH,
                com.example.util.AppSettingsManager.MAX_TTS_SPEECH_PITCH
            )
        }
        currentPitch = clamped
        audioTrack?.let { applyPitchToTrack(it, clamped) }
    }

    fun setVolumeBoost3DbEnabled(enabled: Boolean) {
        isVolumeBoost3DbEnabled = enabled
        audioTrack?.let { applyVolumeBoostToTrack(it, enabled) }
    }

    private fun applyVolumeBoostToTrack(track: AudioTrack, boostEnabled: Boolean) {
        runCatching {
            if (track.state != AudioTrack.STATE_INITIALIZED) return
            track.setVolume(AudioStateMediator.resolveTrackOutputVolume())
            val existing = loudnessEnhancer
            if (boostEnabled) {
                val enhancer = existing ?: runCatching {
                    LoudnessEnhancer(track.audioSessionId)
                }.getOrNull()?.also { loudnessEnhancer = it }
                val gainMb = AudioStateMediator.ttsOutputGainMillibels.value
                    .takeIf { it > 0 } ?: com.example.util.AppSettingsManager.TTS_VOLUME_BOOST_MILLIBELS
                enhancer?.apply {
                    setTargetGain(gainMb)
                    enabled = true
                }
            } else if (existing != null) {
                existing.setTargetGain(0)
                existing.enabled = false
            }
        }
    }

    private fun applyPitchToTrack(track: AudioTrack, pitch: Float) {
        runCatching {
            if (track.state == AudioTrack.STATE_INITIALIZED) {
                val params = track.playbackParams
                if (kotlin.math.abs(params.pitch - pitch) > 0.005f) {
                    params.pitch = pitch
                    track.playbackParams = params
                }
            }
        }
    }

    private fun emitBoundedSpeakingHapticIfEnabled() {
        val ctx = boundAppContext ?: return
        if (!com.example.util.AppSettingsManager.isAssistantSpeakingHapticEnabled(ctx)) return
        val now = System.currentTimeMillis()
        if (now - lastSpeakingHapticAtMs < 650L) return
        lastSpeakingHapticAtMs = now
        runCatching {
            com.example.haptics.HapticFeedbackManager.dispatchDualLayer(
                context = ctx,
                pattern = com.example.haptics.HapticPatternPreset.SOFT_BREATH,
                lightColor = com.example.haptics.LightColorChoice.EMERALD_GLOW,
                constantKind = com.example.haptics.HapticConstantKind.SEGMENT_TICK,
                triggerLabel = "Assistant Speaking (Orion)",
                isPreview = false
            )
        }
    }

    /**
     * Triggers sentiment-scaled haptic feedback for an incoming chat message spoken by Orion Neural Voice.
     */
    fun triggerOrionSentimentHaptic(
        context: Context,
        text: String,
        messageId: Long? = null
    ): MessageSentimentScore? {
        return MessageSentimentHapticEngine.triggerNeuralTtsSentimentHaptic(
            context = context,
            text = text,
            engineSource = "Orion Neural TTS",
            messageId = messageId,
            chunkIndex = 0
        )
    }

    /**
     * Forcefully stops and purges any currently active speech stream.
     * Used for barge-in interruptions when the user begins speaking.
     */
    fun stop() {
        playbackGeneration.incrementAndGet()
        // Drain pending queue
        while (!audioQueue.isEmpty) {
            audioQueue.tryReceive()
        }
        _isPlaying.value = false
        MessageSentimentHapticEngine.markNeuralTtsPlaybackIdle()

        try {
            audioTrack?.apply {
                if (playState == AudioTrack.PLAYSTATE_PLAYING) {
                    pause()
                    flush()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping audio track: ${e.message}")
        }
    }

    /**
     * Plays a short cached sample of the Orion voice acknowledging a test ping.
     * Uses a multi-harmonic formant synthesized waveform matching Orion's 24kHz profile,
     * scaled by [pitch] (`0.50f`..`2.00f`).
     */
    fun playOrionTestSample(
        context: Context? = null,
        pitch: Float = com.example.util.AppSettingsManager.ttsSpeechPitch.value
    ) {
        stop()
        val activeGen = playbackGeneration.get()
        if (context != null) {
            attachContext(context)
            runCatching {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                @Suppress("DEPRECATION")
                if (am != null && !am.isBluetoothScoOn && am.mode == AudioManager.MODE_IN_COMMUNICATION) {
                    am.mode = AudioManager.MODE_NORMAL
                }
            }
        }
        val clampedPitch = pitch.coerceIn(
            com.example.util.AppSettingsManager.MIN_TTS_SPEECH_PITCH,
            com.example.util.AppSettingsManager.MAX_TTS_SPEECH_PITCH
        )
        _lastVoiceSamplePlayedTime.value = System.currentTimeMillis()
        _isPlaying.value = true

        scope.launch(Dispatchers.Default) {
            val samplePcm = generateOrionSamplePcm(sampleRate, clampedPitch)
            if (playbackGeneration.get() == activeGen) {
                feedPcmChunk(samplePcm)
            }
        }
    }

    /**
     * Generates a 24kHz / 16-bit PCM multi-frequency formant acoustic burst
     * representing Orion's signature voice acknowledgment scaled by [pitch].
     */
    private fun generateOrionSamplePcm(rate: Int, pitch: Float = 1.0f): ByteArray {
        val durationSeconds = 1.2
        val totalSamples = (rate * durationSeconds).toInt()
        val byteBuffer = ByteBuffer.allocate(totalSamples * 2).order(ByteOrder.LITTLE_ENDIAN)

        // Musical and formant frequencies simulating a rich neural voice chime (F3, C4, G4, A4)
        val noteDurations = listOf(0.25, 0.25, 0.35, 0.35)
        val noteFreqs = listOf(174.61, 261.63, 392.00, 440.00).map { it * pitch.toDouble() }
        var currentSample = 0

        for (i in noteFreqs.indices) {
            val freq = noteFreqs[i]
            val duration = noteDurations[i]
            val samplesForNote = (rate * duration).toInt()

            for (s in 0 until samplesForNote) {
                if (currentSample >= totalSamples) break
                val t = s.toDouble() / rate

                // Envelope: smooth Attack, Sustain, Decay
                val env = when {
                    s < samplesForNote * 0.15 -> s / (samplesForNote * 0.15)
                    s > samplesForNote * 0.7 -> (samplesForNote - s) / (samplesForNote * 0.3)
                    else -> 1.0
                }

                // Fundamental + rich harmonics for warm human vocal timbre
                val signal = (
                    0.55 * sin(2.0 * Math.PI * freq * t) +
                    0.25 * sin(2.0 * Math.PI * (freq * 2) * t) +
                    0.12 * sin(2.0 * Math.PI * (freq * 3) * t) +
                    0.08 * sin(2.0 * Math.PI * (freq * 4) * t)
                ) * env

                val shortVal = (signal * 14000.0).toInt().coerceIn(-32767, 32767).toShort()
                byteBuffer.putShort(shortVal)
                currentSample++
            }
        }

        return byteBuffer.array()
    }

    fun release() {
        stop()
        pitchCollectorJob?.cancel()
        pitchCollectorJob = null
        volumeBoostCollectorJob?.cancel()
        volumeBoostCollectorJob = null
        playbackJob?.cancel()
        playbackJob = null
        audioQueue.close()
        runCatching {
            loudnessEnhancer?.enabled = false
            loudnessEnhancer?.release()
            loudnessEnhancer = null
        }
        try {
            audioTrack?.release()
            audioTrack = null
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing audio track: ${e.message}")
        }
    }
}
