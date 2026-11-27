package com.example.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

private const val TAG = "SnippetAudioPlayer"

/**
 * AudioTrack + MediaPlayer player for auditioning and previewing wake word snippets
 * (.wav, .pcm, and .m4a files or in-memory transition ring buffers) in the training screen,
 * providing playback progress, duration tracking, pause/resume, and sequential playback ("Audition All").
 *
 * Coordinates user-initiated playback with [AudioStateMediator] so active Hands-Free mic capture
 * pauses BEFORE playback starts and is guaranteed to resume via `releaseUserPlaybackSession(...)`
 * inside `try/finally`, `MediaPlayer.OnCompletionListener`, `MediaPlayer.OnErrorListener`,
 * `stop()`, and `release()`.
 */
class SnippetAudioPlayer(
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Main + SupervisorJob()),
    private val playbackLeaseCoordinator: UserPlaybackLeaseCoordinator = AudioStateMediator
) {

    private var audioTrack: AudioTrack? = null
    private var audioTrackJob: Job? = null
    private var mediaPlayer: MediaPlayer? = null
    private var progressJob: Job? = null
    private var sequenceJob: Job? = null
    private var sequenceIndex: Int = 0
    private var currentPlaylist: List<File> = emptyList()

    @Volatile
    private var activePlaybackLeaseToken: Long = 0L

    @Volatile
    private var isSequenceLeaseActive: Boolean = false

    @Volatile
    internal var mediaPlayerFactoryForTest: (() -> MediaPlayer)? = null

    @Volatile
    var lastPlayedPcmBytes: ByteArray = ByteArray(0)
        private set

    private val _currentPlayingPath = MutableStateFlow<String?>(null)
    val currentPlayingPath: StateFlow<String?> = _currentPlayingPath.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    private val _playbackProgress = MutableStateFlow(0f)
    val playbackProgress: StateFlow<Float> = _playbackProgress.asStateFlow()

    private val _playbackPositionMs = MutableStateFlow(0)
    val playbackPositionMs: StateFlow<Int> = _playbackPositionMs.asStateFlow()

    private val _playbackDurationMs = MutableStateFlow(0)
    val playbackDurationMs: StateFlow<Int> = _playbackDurationMs.asStateFlow()

    private var currentVolume: Float = 1.0f
    val volume: Float
        get() = currentVolume

    val isPlaying: Boolean
        get() = _currentPlayingPath.value != null && !_isPaused.value

    private fun acquireLease(source: String): Long {
        releaseLease("superseded_by:$source")
        val token = playbackLeaseCoordinator.acquireUserPlaybackSession(source)
        activePlaybackLeaseToken = token
        return token
    }

    private fun releaseLease(reason: String) {
        val token = activePlaybackLeaseToken
        if (token > 0L) {
            activePlaybackLeaseToken = 0L
            isSequenceLeaseActive = false
            playbackLeaseCoordinator.releaseUserPlaybackSession(token, reason)
        }
    }

    private fun releaseLeaseIfMatches(token: Long, reason: String) {
        if (token > 0L && activePlaybackLeaseToken == token) {
            releaseLease(reason)
        }
    }

    /**
     * Plays raw 16-bit Little-Endian mono PCM or RIFF/WAVE bytes directly through AudioTrack
     * at [sampleRate] Hz so recorded wake snippets and transition buffers are clearly audible.
     */
    @Synchronized
    fun playPcmOrWavBytes(
        bytes: ByteArray,
        sampleRate: Int = WakeWordManager.SAMPLE_RATE_HZ,
        label: String = "snippet_buffer",
        onComplete: () -> Unit = {}
    ) {
        playPcmOrWavBytesInternal(
            bytes = bytes,
            sampleRate = sampleRate,
            label = label,
            manageLease = true,
            onComplete = onComplete
        )
    }

    @Synchronized
    private fun playPcmOrWavBytesInternal(
        bytes: ByteArray,
        sampleRate: Int = WakeWordManager.SAMPLE_RATE_HZ,
        label: String = "snippet_buffer",
        manageLease: Boolean = true,
        onComplete: () -> Unit = {}
    ) {
        stopInternal(releaseLease = manageLease)

        val rawPcm = WakeWordManager.extractPcmFromWavOrRaw(bytes)
        if (rawPcm.isEmpty()) {
            Log.w(TAG, "Cannot play PCM/WAV snippet; buffer is empty")
            if (manageLease) {
                releaseLease("pcm_empty:$label")
            }
            return
        }

        val leaseToken = if (manageLease) acquireLease("snippet_pcm:$label") else activePlaybackLeaseToken
        var handedOffToCoroutine = false
        try {
            lastPlayedPcmBytes = rawPcm
            val bytesPerMs = ((sampleRate * 2) / 1000).coerceAtLeast(1)
            val totalDurationMs = (rawPcm.size / bytesPerMs).coerceAtLeast(1)

            _currentPlayingPath.value = label
            _isPaused.value = false
            _playbackDurationMs.value = totalDurationMs
            _playbackPositionMs.value = 0
            _playbackProgress.value = 0f

            try {
                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                val bufferSize = maxOf(minBuf, rawPcm.size.coerceAtMost(sampleRate * 2), 4096)
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(sampleRate)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(bufferSize)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()

                track.setVolume(currentVolume)
                track.play()
                audioTrack = track
            } catch (e: Exception) {
                Log.w(TAG, "AudioTrack hardware init fallback during snippet playback: ${e.message}")
            }

            audioTrackJob = scope.launch {
                try {
                    val chunkBytes = (sampleRate * 2 / 25).coerceAtLeast(640) // ~40ms chunks
                    var offset = 0
                    while (isActive && offset < rawPcm.size && _currentPlayingPath.value == label) {
                        if (_isPaused.value) {
                            delay(40)
                            continue
                        }
                        val toWrite = (rawPcm.size - offset).coerceAtMost(chunkBytes)
                        try {
                            audioTrack?.write(rawPcm, offset, toWrite)
                        } catch (e: Exception) {
                            Log.w(TAG, "AudioTrack write warning: ${e.message}")
                        }
                        offset += toWrite
                        val currentMs = (offset / bytesPerMs).coerceAtMost(totalDurationMs)
                        _playbackPositionMs.value = currentMs
                        _playbackProgress.value = (offset.toFloat() / rawPcm.size.toFloat()).coerceIn(0f, 1f)
                        delay(35)
                    }
                    if (isActive && _currentPlayingPath.value == label) {
                        _playbackPositionMs.value = totalDurationMs
                        _playbackProgress.value = 1f
                        stopInternal(releaseLease = manageLease)
                        onComplete()
                    }
                } finally {
                    if (manageLease) {
                        releaseLeaseIfMatches(leaseToken, "pcm_coroutine_finally:$label")
                    }
                }
            }
            handedOffToCoroutine = true
        } finally {
            if (!handedOffToCoroutine && manageLease) {
                releaseLeaseIfMatches(leaseToken, "pcm_setup_failed:$label")
            }
        }
    }

    /**
     * Plays the audio snippet from [file]. Uses AudioTrack for .wav / .pcm / RIFF files
     * and falls back to MediaPlayer for compressed .m4a files.
     */
    @Synchronized
    fun play(file: File, onComplete: () -> Unit = {}) {
        playInternal(file = file, manageLease = true, onComplete = onComplete)
    }

    @Synchronized
    private fun playInternal(
        file: File,
        manageLease: Boolean = true,
        onComplete: () -> Unit = {}
    ) {
        stopInternal(releaseLease = manageLease)

        if (!file.exists() || file.length() == 0L) {
            Log.w(TAG, "Cannot play snippet; file missing or empty: ${file.absolutePath}")
            if (manageLease) {
                releaseLease("file_missing:${file.name}")
            }
            return
        }

        val lowerName = file.name.lowercase(Locale.US)
        val rawBytes = try {
            file.readBytes()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read snippet file: ${file.absolutePath}", e)
            ByteArray(0)
        }
        val isWavHeader = rawBytes.size >= 12 &&
            rawBytes[0] == 'R'.code.toByte() &&
            rawBytes[1] == 'I'.code.toByte() &&
            rawBytes[2] == 'F'.code.toByte() &&
            rawBytes[3] == 'F'.code.toByte()

        if (lowerName.endsWith(".wav") || lowerName.endsWith(".pcm") || isWavHeader) {
            playPcmOrWavBytesInternal(
                bytes = rawBytes,
                sampleRate = WakeWordManager.SAMPLE_RATE_HZ,
                label = file.absolutePath,
                manageLease = manageLease,
                onComplete = onComplete
            )
            return
        }

        val leaseToken = if (manageLease) acquireLease("snippet_media_player:${file.name}") else activePlaybackLeaseToken
        var startedMediaPlayer = false
        var handedOffToPcmFallback = false
        var playerInstance: MediaPlayer? = null
        try {
            val createdPlayer = mediaPlayerFactoryForTest?.invoke() ?: MediaPlayer()
            playerInstance = createdPlayer
            createdPlayer.apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .build()
                )
                setDataSource(file.absolutePath)
                setOnCompletionListener {
                    try {
                        stopInternal(releaseLease = manageLease)
                        onComplete()
                    } finally {
                        if (manageLease) {
                            releaseLeaseIfMatches(leaseToken, "media_player_completed:${file.name}")
                        }
                    }
                }
                setOnErrorListener { _, what, extra ->
                    Log.e(TAG, "MediaPlayer error: what=$what, extra=$extra")
                    try {
                        stopInternal(releaseLease = manageLease)
                    } finally {
                        if (manageLease) {
                            releaseLeaseIfMatches(leaseToken, "media_player_error_${what}_${extra}:${file.name}")
                        }
                    }
                    true
                }
                prepare()
                setVolume(currentVolume, currentVolume)
                start()
            }
            mediaPlayer = createdPlayer
            _currentPlayingPath.value = file.absolutePath
            _isPaused.value = false
            _playbackDurationMs.value = createdPlayer.duration.coerceAtLeast(0)
            _playbackPositionMs.value = 0
            _playbackProgress.value = 0f
            startedMediaPlayer = true

            startProgressTracker()
            Log.d(TAG, "Started playback preview: ${file.name} (duration=${createdPlayer.duration}ms)")
        } catch (e: Exception) {
            Log.w(TAG, "MediaPlayer failed on ${file.name}, falling back to AudioTrack PCM playback: ${e.message}")
            runCatching {
                playerInstance?.reset()
                playerInstance?.release()
            }
            if (rawBytes.isNotEmpty() && !lowerName.endsWith(".m4a")) {
                handedOffToPcmFallback = true
                playPcmOrWavBytesInternal(
                    bytes = rawBytes,
                    sampleRate = WakeWordManager.SAMPLE_RATE_HZ,
                    label = file.absolutePath,
                    manageLease = manageLease,
                    onComplete = onComplete
                )
            } else {
                stopInternal(releaseLease = manageLease)
            }
        } finally {
            if (!startedMediaPlayer && !handedOffToPcmFallback && manageLease) {
                releaseLeaseIfMatches(leaseToken, "media_player_setup_failed:${file.name}")
            }
        }
    }

    /**
     * Plays a sequence of audio snippet files sequentially with a short pause between them.
     */
    @Synchronized
    fun playSequence(files: List<File>, onComplete: () -> Unit = {}) {
        stop()
        val validFiles = files.filter { it.exists() && it.length() > 0 }
        if (validFiles.isEmpty()) {
            return
        }

        val seqToken = acquireLease("snippet_sequence:${validFiles.size}")
        isSequenceLeaseActive = true
        currentPlaylist = validFiles
        sequenceIndex = 0

        fun playNext() {
            if (!isSequenceLeaseActive || activePlaybackLeaseToken != seqToken) {
                return
            }
            if (sequenceIndex < currentPlaylist.size) {
                val nextFile = currentPlaylist[sequenceIndex]
                sequenceIndex++
                playInternal(nextFile, manageLease = false) {
                    sequenceJob?.cancel()
                    sequenceJob = scope.launch {
                        try {
                            delay(200) // Brief natural pause between wake word samples
                            playNext()
                        } catch (t: Throwable) {
                            releaseLeaseIfMatches(seqToken, "sequence_delay_cancelled")
                            throw t
                        }
                    }
                }
            } else {
                try {
                    stopInternal(releaseLease = true)
                    onComplete()
                } finally {
                    releaseLeaseIfMatches(seqToken, "sequence_completed")
                }
            }
        }

        try {
            playNext()
        } catch (t: Throwable) {
            stopInternal(releaseLease = true)
            releaseLeaseIfMatches(seqToken, "sequence_start_failed")
            throw t
        }
    }

    /**
     * Pauses current playback.
     */
    @Synchronized
    fun pause() {
        try {
            if (audioTrack != null || audioTrackJob != null) {
                _isPaused.value = true
                try {
                    audioTrack?.pause()
                } catch (_: Exception) {}
                return
            }
            mediaPlayer?.let { player ->
                if (player.isPlaying) {
                    player.pause()
                    _isPaused.value = true
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error pausing playback", e)
        }
    }

    /**
     * Resumes paused playback.
     */
    @Synchronized
    fun resume() {
        try {
            if (audioTrack != null || audioTrackJob != null) {
                if (_isPaused.value) {
                    _isPaused.value = false
                    try {
                        audioTrack?.play()
                    } catch (_: Exception) {}
                }
                return
            }
            mediaPlayer?.let { player ->
                if (_isPaused.value) {
                    player.start()
                    _isPaused.value = false
                    startProgressTracker()
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error resuming playback", e)
        }
    }

    /**
     * Updates the playback volume (0.0 to 1.0).
     */
    fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        currentVolume = clamped
        try {
            audioTrack?.setVolume(clamped)
            mediaPlayer?.setVolume(clamped, clamped)
        } catch (e: Exception) {
            Log.e(TAG, "Error setting volume", e)
        }
    }

    /**
     * Stops any in-progress snippet playback and guarantees the active playback lease is released.
     */
    @Synchronized
    fun stop() {
        stopInternal(releaseLease = true)
    }

    @Synchronized
    private fun stopInternal(releaseLease: Boolean) {
        progressJob?.cancel()
        progressJob = null
        audioTrackJob?.cancel()
        audioTrackJob = null
        if (releaseLease) {
            sequenceJob?.cancel()
            sequenceJob = null
            isSequenceLeaseActive = false
        }
        try {
            audioTrack?.let { track ->
                try {
                    if (track.playState == AudioTrack.PLAYSTATE_PLAYING ||
                        track.playState == AudioTrack.PLAYSTATE_PAUSED
                    ) {
                        track.stop()
                    }
                } catch (_: Exception) {}
                try {
                    track.release()
                } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping AudioTrack", e)
        } finally {
            audioTrack = null
        }

        try {
            mediaPlayer?.let { player ->
                try {
                    if (player.isPlaying) {
                        player.stop()
                    }
                } catch (_: Exception) {}
                try {
                    player.reset()
                } catch (_: Exception) {}
                try {
                    player.release()
                } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping MediaPlayer", e)
        } finally {
            mediaPlayer = null
            _currentPlayingPath.value = null
            _isPaused.value = false
            _playbackProgress.value = 0f
            _playbackPositionMs.value = 0
            _playbackDurationMs.value = 0
            if (releaseLease) {
                currentPlaylist = emptyList()
                sequenceIndex = 0
                releaseLease("snippet_stop")
            }
        }
    }

    /**
     * Releases AudioTrack and MediaPlayer resources and releases any active playback lease.
     */
    @Synchronized
    fun release() {
        stopInternal(releaseLease = true)
    }

    private fun startProgressTracker() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (isActive && mediaPlayer != null && _currentPlayingPath.value != null && !_isPaused.value) {
                val player = mediaPlayer ?: break
                try {
                    if (player.isPlaying) {
                        val current = player.currentPosition
                        val total = player.duration.coerceAtLeast(1)
                        _playbackPositionMs.value = current
                        _playbackDurationMs.value = total
                        _playbackProgress.value = (current.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                    }
                } catch (_: Exception) {
                    break
                }
                delay(40)
            }
        }
    }
}
