package com.example.voice

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Immutable
import com.example.ai.OfflineLocalGeminiEngine
import com.example.data.model.ChatMessage
import com.example.util.AppSettingsManager
import com.example.util.GeminiModelTier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.security.MessageDigest
import java.util.Locale

private const val TAG = "PredictiveTtsPreloader"

@Immutable
data class PredictiveTtsPreloadTelemetry(
    val prewarmedCount: Int = 0,
    val cacheHits: Int = 0,
    val cacheMisses: Int = 0,
    val invalidationCount: Int = 0,
    val lastMeasuredOnsetLatencyMs: Long = 0L,
    val lastPrewarmDurationMs: Long = 0L,
    val activeCachedEntries: Int = 0,
    val lastInvalidationReason: String = "",
    val lastPrewarmedPreview: String = ""
)

internal data class PredictiveTtsCacheEntry(
    val cacheKey: String,
    val voiceSignature: String,
    val normalizedText: String,
    val wavFile: File,
    val createdAtEpochMs: Long,
    var lastAccessedEpochMs: Long
)

/**
 * Post-turn predictive pre-loading engine for Neural/System TTS.
 *
 * Strictly preserves the locked `300L` ms post-TTS microphone settle delay (`POST_TTS_SETTLE_BUFFER_MS` /
 * `ACOUSTIC_SETTLING_DELAY_MS`). Instead of reducing echo safety after speech, it predicts top likely
 * follow-up responses from [OfflineLocalGeminiEngine] after each turn completes and pre-synthesizes
 * ready-to-play WAV files inside `cacheDir/tts_prewarm_cache` so spoken onset latency drops well below 300ms.
 *
 * Any change to TTS voice, engine, speech rate, or pitch invalidates `cacheDir/tts_prewarm_cache` immediately.
 */
object PredictiveNeuralTtsPreloader {

    const val CACHE_DIR_NAME = "tts_prewarm_cache"
    const val MAX_CACHE_ENTRIES = 8
    const val MIN_VALID_WAV_BYTES = 44L
    const val MAX_PREDICTED_CANDIDATES = 3

    private val lock = Any()
    private val lruCache = LinkedHashMap<String, PredictiveTtsCacheEntry>(16, 0.75f, true)
    private var ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    private var prewarmScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private var activePrewarmJob: Job? = null

    private val _telemetry = MutableStateFlow(PredictiveTtsPreloadTelemetry())
    val telemetry: StateFlow<PredictiveTtsPreloadTelemetry> = _telemetry.asStateFlow()

    @Volatile
    private var synthesizerOverrideForTest: (suspend (Context, String, File) -> Boolean)? = null

    fun configureForTest(
        dispatcher: CoroutineDispatcher? = null,
        synthesizerOverride: (suspend (Context, String, File) -> Boolean)? = null
    ) {
        if (dispatcher != null) {
            ioDispatcher = dispatcher
            prewarmScope = CoroutineScope(SupervisorJob() + dispatcher)
        }
        synthesizerOverrideForTest = synthesizerOverride
    }

    fun resetForTest(context: Context? = null) {
        activePrewarmJob?.cancel()
        activePrewarmJob = null
        synthesizerOverrideForTest = null
        ioDispatcher = Dispatchers.IO
        prewarmScope = CoroutineScope(SupervisorJob() + ioDispatcher)
        synchronized(lock) {
            lruCache.values.forEach { entry -> runCatching { entry.wavFile.delete() } }
            lruCache.clear()
        }
        if (context != null) {
            val dir = resolveCacheDir(context)
            runCatching {
                dir.listFiles()?.forEach { it.delete() }
            }
        }
        _telemetry.value = PredictiveTtsPreloadTelemetry()
    }

    fun resolveCacheDir(context: Context): File {
        val appCtx = context.applicationContext ?: context
        return File(appCtx.cacheDir, CACHE_DIR_NAME).apply {
            if (!exists()) {
                mkdirs()
            }
        }
    }

    fun buildVoiceSignature(
        context: Context,
        enginePackageOverride: String? = null,
        voiceNameOverride: String? = null,
        rateOverride: Float? = null,
        pitchOverride: Float? = null
    ): String {
        val appCtx = context.applicationContext ?: context
        val engine = (enginePackageOverride ?: AppSettingsManager.getSelectedTtsEngine(appCtx)).trim()
        val voice = (voiceNameOverride ?: AppSettingsManager.getSelectedTtsVoiceName(appCtx)).trim()
        val rate = (rateOverride ?: AppSettingsManager.getTtsSpeechRate(appCtx))
            .coerceIn(AppSettingsManager.MIN_TTS_SPEECH_RATE, AppSettingsManager.MAX_TTS_SPEECH_RATE)
        val pitch = (pitchOverride ?: AppSettingsManager.getTtsSpeechPitch(appCtx))
            .coerceIn(AppSettingsManager.MIN_TTS_SPEECH_PITCH, AppSettingsManager.MAX_TTS_SPEECH_PITCH)
        return String.format(Locale.US, "%s|%s|%.2f|%.2f", engine, voice, rate, pitch)
    }

    /**
     * Immediately invalidates `cacheDir/tts_prewarm_cache` and cancels any active pre-warm pass.
     * Invoked synchronously whenever TTS voice, engine, speech rate, or pitch changes.
     */
    fun invalidateCache(context: Context?, reason: String) {
        activePrewarmJob?.cancel()
        activePrewarmJob = null
        val appCtx = context?.applicationContext ?: context
        synchronized(lock) {
            lruCache.values.forEach { entry ->
                runCatching { entry.wavFile.delete() }
            }
            lruCache.clear()
        }
        if (appCtx != null) {
            val dir = resolveCacheDir(appCtx)
            runCatching {
                dir.listFiles()?.forEach { file ->
                    file.delete()
                }
            }
        }
        val prev = _telemetry.value
        _telemetry.value = prev.copy(
            invalidationCount = prev.invalidationCount + 1,
            activeCachedEntries = 0,
            lastInvalidationReason = reason
        )
        Log.d(TAG, "Invalidated tts_prewarm_cache ($reason)")
    }

    /**
     * Predicts candidate follow-up responses from [OfflineLocalGeminiEngine] grounded in recent thread history.
     */
    fun buildPredictedOfflineResponses(
        context: Context?,
        systemInstruction: String,
        history: List<ChatMessage>,
        latestAssistantReply: String,
        activeModelTier: GeminiModelTier = AppSettingsManager.getGeminiModelTier(context)
    ): List<String> {
        val validHistory = history.filter { !it.isDeleted && it.sanitizedTextContent.isNotBlank() }
        val smartReplies = OfflineLocalGeminiEngine.generateSmartReplies(
            recentWindow = validHistory.takeLast(8),
            fingerprint = "prewarm_${validHistory.size}_${latestAssistantReply.hashCode()}"
        )
        val candidates = LinkedHashSet<String>()
        smartReplies.take(MAX_PREDICTED_CANDIDATES).forEach { chip ->
            val predictedReply = OfflineLocalGeminiEngine.buildLocalResponse(
                context = context,
                systemInstruction = systemInstruction,
                history = validHistory,
                userPrompt = chip.promptText,
                activeModelTier = activeModelTier
            )
            val speakable = TextToSpeechManager.sanitizeMarkdownForSpeech(predictedReply)
            if (speakable.isNotBlank()) {
                candidates.add(speakable)
            }
        }
        return candidates.toList()
    }

    /**
     * Launches asynchronous post-turn prediction & WAV pre-synthesis into `cacheDir/tts_prewarm_cache`.
     */
    fun schedulePostTurnPrewarm(
        context: Context,
        systemInstruction: String,
        history: List<ChatMessage>,
        latestAssistantReply: String,
        activeModelTier: GeminiModelTier = AppSettingsManager.getGeminiModelTier(context),
        voiceSignature: String = buildVoiceSignature(context),
        isTtsCurrentlySpeaking: () -> Boolean = { false },
        synthesizer: suspend (Context, String, File) -> Boolean = { ctx, phrase, outFile ->
            synthesizerOverrideForTest?.invoke(ctx, phrase, outFile)
                ?: TextToSpeechManager.synthesizePhraseToFileSuspendOnActiveInstance(ctx, phrase, outFile)
        }
    ): Job {
        val appCtx = context.applicationContext ?: context
        activePrewarmJob?.cancel()
        val job = prewarmScope.launch {
            prewarmAfterTurnSuspend(
                context = appCtx,
                systemInstruction = systemInstruction,
                history = history,
                latestAssistantReply = latestAssistantReply,
                activeModelTier = activeModelTier,
                voiceSignature = voiceSignature,
                isTtsCurrentlySpeaking = isTtsCurrentlySpeaking,
                synthesizer = synthesizer
            )
        }
        activePrewarmJob = job
        return job
    }

    suspend fun prewarmAfterTurnSuspend(
        context: Context,
        systemInstruction: String,
        history: List<ChatMessage>,
        latestAssistantReply: String,
        activeModelTier: GeminiModelTier = AppSettingsManager.getGeminiModelTier(context),
        voiceSignature: String = buildVoiceSignature(context),
        isTtsCurrentlySpeaking: () -> Boolean = { false },
        synthesizer: suspend (Context, String, File) -> Boolean = { ctx, phrase, outFile ->
            synthesizerOverrideForTest?.invoke(ctx, phrase, outFile)
                ?: TextToSpeechManager.synthesizePhraseToFileSuspendOnActiveInstance(ctx, phrase, outFile)
        }
    ): Int {
        val appCtx = context.applicationContext ?: context
        val startMs = System.currentTimeMillis()
        val candidates = buildPredictedOfflineResponses(
            context = appCtx,
            systemInstruction = systemInstruction,
            history = history,
            latestAssistantReply = latestAssistantReply,
            activeModelTier = activeModelTier
        )
        if (candidates.isEmpty()) return 0

        val cacheDir = resolveCacheDir(appCtx)
        var waitedMs = 0L
        while (isTtsCurrentlySpeaking() && waitedMs < 10_000L) {
            kotlinx.coroutines.delay(200L)
            waitedMs += 200L
        }
        if (isTtsCurrentlySpeaking()) return 0

        var newlyWarmed = 0
        var lastPreview = ""
        for (candidate in candidates) {
            if (isTtsCurrentlySpeaking()) break
            val cleanText = normalizeSpeakableKeyText(candidate)
            if (cleanText.isBlank()) continue
            val key = computeCacheKey(voiceSignature, cleanText)
            val alreadyCached = synchronized(lock) {
                val existing = lruCache[key]
                existing != null &&
                    existing.voiceSignature == voiceSignature &&
                    existing.wavFile.exists() &&
                    existing.wavFile.length() > MIN_VALID_WAV_BYTES
            }
            if (alreadyCached) continue

            val tempOut = File(cacheDir, "$key.wav.tmp")
            val finalOut = File(cacheDir, "$key.wav")
            val ok = try {
                synthesizer(appCtx, cleanText, tempOut)
            } catch (c: CancellationException) {
                runCatching { tempOut.delete() }
                throw c
            } catch (_: Throwable) {
                false
            }
            if (ok && tempOut.exists() && tempOut.length() > MIN_VALID_WAV_BYTES) {
                if (finalOut.exists()) {
                    runCatching { finalOut.delete() }
                }
                val renamed = tempOut.renameTo(finalOut) || runCatching {
                    tempOut.copyTo(finalOut, overwrite = true)
                    tempOut.delete()
                    true
                }.getOrDefault(false)
                if (renamed && finalOut.exists() && finalOut.length() > MIN_VALID_WAV_BYTES) {
                    val now = System.currentTimeMillis()
                    synchronized(lock) {
                        lruCache[key] = PredictiveTtsCacheEntry(
                            cacheKey = key,
                            voiceSignature = voiceSignature,
                            normalizedText = cleanText,
                            wavFile = finalOut,
                            createdAtEpochMs = now,
                            lastAccessedEpochMs = now
                        )
                        evictOverflowLocked()
                    }
                    newlyWarmed++
                    lastPreview = cleanText.take(80)
                } else {
                    runCatching { tempOut.delete() }
                }
            } else {
                runCatching { tempOut.delete() }
            }
        }

        val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
        val prev = _telemetry.value
        _telemetry.value = prev.copy(
            prewarmedCount = prev.prewarmedCount + newlyWarmed,
            lastPrewarmDurationMs = if (newlyWarmed > 0) elapsed else prev.lastPrewarmDurationMs,
            activeCachedEntries = synchronized(lock) { lruCache.size },
            lastPrewarmedPreview = lastPreview.ifBlank { prev.lastPrewarmedPreview }
        )
        return newlyWarmed
    }

    /**
     * Looks up a pre-synthesized WAV file matching [rawOrSanitizedText] and [voiceSignature].
     * Updates hit/miss counters; returns `null` when cache is cold or invalidated.
     */
    fun lookupReadyWav(
        context: Context,
        rawOrSanitizedText: String,
        voiceSignature: String = buildVoiceSignature(context)
    ): File? {
        val cleanText = normalizeSpeakableKeyText(rawOrSanitizedText)
        if (cleanText.isBlank()) return null
        val key = computeCacheKey(voiceSignature, cleanText)
        val now = System.currentTimeMillis()
        val hitFile = synchronized(lock) {
            val entry = lruCache[key]
            if (entry != null &&
                entry.voiceSignature == voiceSignature &&
                entry.wavFile.exists() &&
                entry.wavFile.length() > MIN_VALID_WAV_BYTES
            ) {
                entry.lastAccessedEpochMs = now
                entry.wavFile
            } else {
                if (entry != null) {
                    lruCache.remove(key)
                    runCatching { entry.wavFile.delete() }
                }
                null
            }
        }
        val prev = _telemetry.value
        if (hitFile != null) {
            _telemetry.value = prev.copy(
                cacheHits = prev.cacheHits + 1,
                activeCachedEntries = synchronized(lock) { lruCache.size }
            )
        } else {
            _telemetry.value = prev.copy(
                cacheMisses = prev.cacheMisses + 1,
                activeCachedEntries = synchronized(lock) { lruCache.size }
            )
        }
        return hitFile
    }

    fun recordOnsetLatencyMs(latencyMs: Long) {
        val prev = _telemetry.value
        _telemetry.value = prev.copy(
            lastMeasuredOnsetLatencyMs = latencyMs.coerceAtLeast(0L)
        )
    }

    internal fun normalizeSpeakableKeyText(text: String): String {
        val sanitized = TextToSpeechManager.sanitizeMarkdownForSpeech(text)
        return sanitized.replace(Regex("\\s+"), " ").trim()
    }

    internal fun computeCacheKey(voiceSignature: String, normalizedText: String): String {
        val payload = "${voiceSignature.trim()}|${normalizedText.lowercase(Locale.US)}"
        return runCatching {
            val bytes = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.UTF_8))
            bytes.take(12).joinToString("") { "%02x".format(it) }
        }.getOrElse {
            "pre_${payload.hashCode().toUInt().toString(16)}"
        }
    }

    private fun evictOverflowLocked() {
        while (lruCache.size > MAX_CACHE_ENTRIES) {
            val oldestKey = lruCache.entries.firstOrNull()?.key ?: break
            val removed = lruCache.remove(oldestKey)
            if (removed != null) {
                runCatching { removed.wavFile.delete() }
            }
        }
    }
}
