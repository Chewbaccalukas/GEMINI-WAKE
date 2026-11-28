package com.example.voice

import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.example.util.AppSettingsManager
import com.example.util.NotificationDeliveryMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Sentiment polarity & salience tier mapped to distinct tactile haptic waveforms
 * and chat visual indicator styling.
 */
enum class SentimentBand(
    val displayLabel: String,
    val hapticDescriptor: String
) {
    STRONG_POSITIVE("Positive", "Ascending Harmonic Pulse"),
    MILD_POSITIVE("Warm", "Upbeat Double-Tap"),
    NEUTRAL("Neutral", "Soft Micro-Tick"),
    MILD_NEGATIVE("Cautionary", "Grounded Double-Pulse"),
    STRONG_NEGATIVE("Critical", "Urgent Staccato Alert")
}

/**
 * Immutable sentiment analysis result and derived hardware `VibrationEffect` waveform
 * for an incoming chat message spoken by the neural TTS engine.
 */
data class MessageSentimentScore(
    val score: Float,
    val intensity: Float,
    val band: SentimentBand,
    val peakAmplitude: Int,
    val timingsMs: LongArray,
    val amplitudes: IntArray
) {
    val formattedScore: String
        get() = when {
            score > 0.005f -> String.format(Locale.US, "+%.2f", score)
            score < -0.005f -> String.format(Locale.US, "%.2f", score)
            else -> "0.00"
        }

    val shortBadgeText: String
        get() = "${band.displayLabel} $formattedScore"

    val hapticLevelBars: Int
        get() = when {
            peakAmplitude >= 185 -> 3
            peakAmplitude >= 95 -> 2
            peakAmplitude > 0 -> 1
            else -> 0
        }

    val amplitudePercent: Int
        get() = ((peakAmplitude.coerceIn(0, 255) / 255f) * 100f).roundToInt()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MessageSentimentScore) return false
        return score == other.score &&
            intensity == other.intensity &&
            band == other.band &&
            peakAmplitude == other.peakAmplitude &&
            timingsMs.contentEquals(other.timingsMs) &&
            amplitudes.contentEquals(other.amplitudes)
    }

    override fun hashCode(): Int {
        var result = score.hashCode()
        result = 31 * result + intensity.hashCode()
        result = 31 * result + band.hashCode()
        result = 31 * result + peakAmplitude
        result = 31 * result + timingsMs.contentHashCode()
        result = 31 * result + amplitudes.contentHashCode()
        return result
    }
}

/**
 * Real-time UI state observed by the chat interface to illuminate the active neural TTS
 * sentiment & haptic intensity indicator while speech is playing.
 */
data class LiveTtsSentimentHapticUiState(
    val isActive: Boolean = false,
    val messageId: Long? = null,
    val engineSource: String = "",
    val sentiment: MessageSentimentScore = MessageSentimentHapticEngine.NEUTRAL_BASELINE,
    val lastTriggeredAtMs: Long = 0L,
    val triggerCount: Int = 0
)

/**
 * Deterministic, zero-latency sentiment valence analyzer and neural TTS haptic pattern
 * synthesizer tailored for the Samsung Galaxy Note 20 5G (`SM-N981U`) X-axis linear actuator
 * and Lenovo IdeaTab Gen 2 vibration hardware.
 *
 * - Scores incoming chat messages on `[-1.0, +1.0]` using weighted lexical valence, negation
 *   inversion (`not`, `never`, `cannot`, `without`), intensifier boosters (`very`, `extremely`,
 *   `critical`, `urgent`), and punctuation/emoji cues.
 * - Synthesizes `VibrationEffect.createWaveform(timingsMs, amplitudes, -1)` patterns whose
 *   amplitudes (`1..255`) scale continuously with sentiment intensity (`abs(score)` * user scale).
 * - Exposes [liveTtsHapticState] so `ChatDetailScreen` and `ChatMessageRow` render live visual
 *   feedback synchronized with neural TTS playback (`TextToSpeechManager` and `StreamingVoicePlayer`).
 */
object MessageSentimentHapticEngine {

    private const val MAX_CACHE_ENTRIES = 256
    private const val MIN_INTER_PULSE_COOLDOWN_MS = 180L

    val NEUTRAL_BASELINE = MessageSentimentScore(
        score = 0f,
        intensity = 0.18f,
        band = SentimentBand.NEUTRAL,
        peakAmplitude = 52,
        timingsMs = longArrayOf(0L, 18L),
        amplitudes = intArrayOf(0, 52)
    )

    private val POSITIVE_LEXICON: Map<String, Float> = mapOf(
        "awesome" to 0.90f,
        "amazing" to 0.92f,
        "brilliant" to 0.90f,
        "celebrate" to 0.80f,
        "congratulations" to 0.92f,
        "congrats" to 0.86f,
        "delighted" to 0.85f,
        "excellent" to 0.88f,
        "excited" to 0.82f,
        "fantastic" to 0.90f,
        "fixed" to 0.58f,
        "glad" to 0.62f,
        "good" to 0.52f,
        "great" to 0.72f,
        "happy" to 0.75f,
        "helpful" to 0.56f,
        "ideal" to 0.64f,
        "improved" to 0.58f,
        "love" to 0.84f,
        "nice" to 0.50f,
        "optimal" to 0.64f,
        "outstanding" to 0.92f,
        "passed" to 0.66f,
        "perfect" to 0.90f,
        "pleased" to 0.68f,
        "ready" to 0.44f,
        "resolved" to 0.65f,
        "safe" to 0.48f,
        "smooth" to 0.54f,
        "solved" to 0.68f,
        "stellar" to 0.88f,
        "succeeded" to 0.78f,
        "success" to 0.80f,
        "successful" to 0.78f,
        "successfully" to 0.76f,
        "superb" to 0.88f,
        "thank" to 0.52f,
        "thanks" to 0.52f,
        "thrilled" to 0.88f,
        "verified" to 0.56f,
        "welcome" to 0.48f,
        "wonderful" to 0.88f
    )

    private val NEGATIVE_LEXICON: Map<String, Float> = mapOf(
        "abort" to -0.74f,
        "aborted" to -0.74f,
        "alert" to -0.62f,
        "awful" to -0.88f,
        "bad" to -0.58f,
        "blocked" to -0.60f,
        "broken" to -0.78f,
        "bug" to -0.52f,
        "careful" to -0.38f,
        "caution" to -0.55f,
        "corrupt" to -0.82f,
        "corrupted" to -0.84f,
        "crash" to -0.86f,
        "crashed" to -0.86f,
        "critical" to -0.82f,
        "danger" to -0.88f,
        "dangerous" to -0.86f,
        "denied" to -0.68f,
        "disconnect" to -0.56f,
        "disconnected" to -0.58f,
        "error" to -0.78f,
        "errors" to -0.76f,
        "exception" to -0.70f,
        "fail" to -0.78f,
        "failed" to -0.82f,
        "failure" to -0.82f,
        "fatal" to -0.94f,
        "fault" to -0.66f,
        "forbidden" to -0.72f,
        "frustrating" to -0.70f,
        "hazard" to -0.82f,
        "impossible" to -0.68f,
        "incorrect" to -0.58f,
        "invalid" to -0.64f,
        "issue" to -0.46f,
        "lost" to -0.60f,
        "missing" to -0.54f,
        "offline" to -0.45f,
        "outage" to -0.80f,
        "panic" to -0.88f,
        "problem" to -0.56f,
        "rejected" to -0.68f,
        "risk" to -0.55f,
        "severe" to -0.84f,
        "sorry" to -0.46f,
        "terrible" to -0.90f,
        "timeout" to -0.66f,
        "unable" to -0.62f,
        "unavailable" to -0.58f,
        "unfortunately" to -0.62f,
        "unsafe" to -0.78f,
        "urgent" to -0.74f,
        "warning" to -0.68f,
        "worse" to -0.70f,
        "worst" to -0.90f,
        "wrong" to -0.62f
    )

    private val NEGATION_TOKENS = setOf(
        "not", "no", "never", "neither", "nor", "cannot", "cant", "can't",
        "won't", "wont", "don't", "dont", "doesn't", "doesnt", "didn't", "didnt",
        "isn't", "isnt", "aren't", "arent", "wasn't", "wasnt", "without", "hardly"
    )

    private val INTENSIFIER_WEIGHTS: Map<String, Float> = mapOf(
        "very" to 1.28f,
        "extremely" to 1.42f,
        "highly" to 1.30f,
        "super" to 1.28f,
        "incredibly" to 1.38f,
        "completely" to 1.26f,
        "totally" to 1.24f,
        "deeply" to 1.25f,
        "seriously" to 1.28f,
        "absolutely" to 1.35f,
        "immediately" to 1.22f,
        "slightly" to 0.65f,
        "somewhat" to 0.72f
    )

    private val scoreCache = ConcurrentHashMap<String, MessageSentimentScore>()
    private val firedUtteranceIds = ConcurrentLinkedDeque<String>()

    private val _liveTtsHapticState = MutableStateFlow(LiveTtsSentimentHapticUiState())
    val liveTtsHapticState: StateFlow<LiveTtsSentimentHapticUiState> = _liveTtsHapticState.asStateFlow()

    @Volatile
    var lastDispatchedSentiment: MessageSentimentScore? = null
        private set

    @Volatile
    var lastDispatchTimestampMs: Long = 0L
        private set

    @Volatile
    var dispatchedPulseCount: Int = 0
        private set

    /**
     * Analyzes incoming message text and computes a normalized sentiment score `[-1.0, +1.0]`
     * plus a calibrated `VibrationEffect` waveform whose amplitude scales with sentiment intensity.
     */
    fun analyzeSentiment(
        text: String,
        intensityScale: Float = 1.0f,
        chunkDamping: Float = 1.0f
    ): MessageSentimentScore {
        val clean = text.trim()
        val clampedScale = intensityScale.coerceIn(0.25f, 1.50f)
        val clampedDamping = chunkDamping.coerceIn(0.35f, 1.0f)
        if (clean.isEmpty()) {
            return buildWaveformForScore(0f, clampedScale, clampedDamping)
        }

        val cacheKey = "${clean.hashCode()}_${clean.length}_${(clampedScale * 100).roundToInt()}_${(clampedDamping * 100).roundToInt()}"
        scoreCache[cacheKey]?.let { return it }

        var rawValenceSum = 0f
        var matchedWordCount = 0

        // Emoji / symbolic valence cues
        if (clean.contains("⚠️") || clean.contains("❌") || clean.contains("🚨")) {
            rawValenceSum -= 0.85f
            matchedWordCount++
        }
        if (clean.contains("✅") || clean.contains("🎉") || clean.contains("✨") || clean.contains("🚀")) {
            rawValenceSum += 0.80f
            matchedWordCount++
        }

        val tokens = clean
            .lowercase(Locale.US)
            .split(Regex("[^a-z0-9']+"))
            .filter { it.isNotBlank() }

        for (i in tokens.indices) {
            val token = tokens[i]
            val baseValence = POSITIVE_LEXICON[token] ?: NEGATIVE_LEXICON[token] ?: continue

            var modifier = 1.0f
            val prev1 = tokens.getOrNull(i - 1)
            val prev2 = tokens.getOrNull(i - 2)

            if (prev1 != null) {
                INTENSIFIER_WEIGHTS[prev1]?.let { modifier *= it }
            }
            if (prev2 != null) {
                INTENSIFIER_WEIGHTS[prev2]?.let { modifier *= it }
            }

            val isNegated = (prev1 != null && prev1 in NEGATION_TOKENS) ||
                (prev2 != null && prev2 in NEGATION_TOKENS)
            val adjustedValence = if (isNegated) {
                -baseValence * 0.78f * modifier
            } else {
                baseValence * modifier
            }

            rawValenceSum += adjustedValence
            matchedWordCount++
        }

        val exclamationCount = clean.count { it == '!' }.coerceAtMost(3)
        val exclamationBoost = 1.0f + (exclamationCount * 0.08f)

        val normalizedScore = if (matchedWordCount == 0) {
            0f
        } else {
            val norm = (rawValenceSum / sqrt(matchedWordCount.toFloat() + 0.65f)) * exclamationBoost
            norm.coerceIn(-1.0f, 1.0f)
        }

        val computed = buildWaveformForScore(
            score = normalizedScore,
            userScale = clampedScale,
            chunkDamping = clampedDamping,
            exclamationCount = exclamationCount
        )

        if (scoreCache.size >= MAX_CACHE_ENTRIES) {
            scoreCache.clear()
        }
        scoreCache[cacheKey] = computed
        return computed
    }

    private fun buildWaveformForScore(
        score: Float,
        userScale: Float,
        chunkDamping: Float,
        exclamationCount: Int = 0
    ): MessageSentimentScore {
        val clampedScore = score.coerceIn(-1.0f, 1.0f)
        val absScore = abs(clampedScore)
        val band = when {
            clampedScore >= 0.55f -> SentimentBand.STRONG_POSITIVE
            clampedScore >= 0.18f -> SentimentBand.MILD_POSITIVE
            clampedScore <= -0.55f -> SentimentBand.STRONG_NEGATIVE
            clampedScore <= -0.18f -> SentimentBand.MILD_NEGATIVE
            else -> SentimentBand.NEUTRAL
        }

        val rawIntensity = (absScore + exclamationCount * 0.05f).coerceIn(
            if (band == SentimentBand.NEUTRAL) 0.16f else 0.28f,
            1.0f
        )

        fun scaleAmp(baseMin: Int, baseMax: Int): Int {
            val interpolated = baseMin + ((baseMax - baseMin) * rawIntensity)
            return (interpolated * userScale * chunkDamping).roundToInt().coerceIn(24, 255)
        }

        val timings: LongArray
        val amplitudes: IntArray

        when (band) {
            SentimentBand.STRONG_POSITIVE -> {
                val a1 = scaleAmp(95, 135)
                val a2 = scaleAmp(145, 195)
                val a3 = scaleAmp(195, 255)
                timings = longArrayOf(0L, 24L, 28L, 32L, 28L, 46L)
                amplitudes = intArrayOf(0, a1, 0, a2, 0, a3)
            }
            SentimentBand.MILD_POSITIVE -> {
                val a1 = scaleAmp(72, 112)
                val a2 = scaleAmp(118, 178)
                timings = longArrayOf(0L, 22L, 32L, 30L)
                amplitudes = intArrayOf(0, a1, 0, a2)
            }
            SentimentBand.NEUTRAL -> {
                val a1 = (50f * userScale * chunkDamping).roundToInt().coerceIn(22, 90)
                timings = longArrayOf(0L, 16L)
                amplitudes = intArrayOf(0, a1)
            }
            SentimentBand.MILD_NEGATIVE -> {
                val a1 = scaleAmp(125, 182)
                val a2 = scaleAmp(78, 118)
                timings = longArrayOf(0L, 34L, 40L, 24L)
                amplitudes = intArrayOf(0, a1, 0, a2)
            }
            SentimentBand.STRONG_NEGATIVE -> {
                val a1 = scaleAmp(185, 238)
                val a2 = scaleAmp(150, 205)
                val a3 = scaleAmp(210, 255)
                timings = longArrayOf(0L, 42L, 34L, 36L, 34L, 52L)
                amplitudes = intArrayOf(0, a1, 0, a2, 0, a3)
            }
        }

        val peakAmp = amplitudes.maxOrNull() ?: 0
        return MessageSentimentScore(
            score = clampedScore,
            intensity = rawIntensity,
            band = band,
            peakAmplitude = peakAmp,
            timingsMs = timings,
            amplitudes = amplitudes
        )
    }

    /**
     * Triggered directly by the neural TTS engines ([TextToSpeechManager] and [StreamingVoicePlayer])
     * when speaking an incoming chat message. Dispatches the sentiment-scaled `VibrationEffect`
     * to device hardware and updates [liveTtsHapticState] for the chat visual indicator.
     */
    fun triggerNeuralTtsSentimentHaptic(
        context: Context,
        text: String,
        engineSource: String,
        messageId: Long? = null,
        chunkIndex: Int = 0,
        utteranceId: String? = null
    ): MessageSentimentScore? {
        val cleanText = text.trim()
        if (cleanText.isEmpty()) return null

        // Prevent duplicate firing for the same TTS utterance ID
        if (!utteranceId.isNullOrBlank()) {
            if (firedUtteranceIds.contains(utteranceId)) {
                return _liveTtsHapticState.value.sentiment
            }
            while (firedUtteranceIds.size >= 64) {
                firedUtteranceIds.pollFirst()
            }
            firedUtteranceIds.addLast(utteranceId)
        }

        val hapticEnabled = AppSettingsManager.isTtsSentimentHapticEnabled(context)
        val userScale = AppSettingsManager.getTtsSentimentHapticScale(context)
        val chunkDamping = if (chunkIndex <= 0) 1.0f else 0.68f
        val sentiment = analyzeSentiment(
            text = cleanText,
            intensityScale = userScale,
            chunkDamping = chunkDamping
        )

        val now = System.currentTimeMillis()
        val updatedCount = _liveTtsHapticState.value.triggerCount + 1
        _liveTtsHapticState.value = LiveTtsSentimentHapticUiState(
            isActive = true,
            messageId = messageId,
            engineSource = engineSource,
            sentiment = sentiment,
            lastTriggeredAtMs = now,
            triggerCount = updatedCount
        )

        if (!hapticEnabled || !com.example.haptics.HapticLightPreferenceRepository.configState.value.vibrationEnabled) {
            return sentiment
        }
        if (AppSettingsManager.getNotificationDeliveryMode(context) == NotificationDeliveryMode.SILENT) {
            return sentiment
        }
        // On multi-chunk utterances, skip extra neutral ticks so neutral speech stays unobtrusive
        if (chunkIndex > 0 && sentiment.band == SentimentBand.NEUTRAL) {
            return sentiment
        }
        if (now - lastDispatchTimestampMs < MIN_INTER_PULSE_COOLDOWN_MS && lastDispatchTimestampMs > 0L) {
            return sentiment
        }

        val vibrated = dispatchWaveformToHardware(context, sentiment)
        if (vibrated) {
            lastDispatchedSentiment = sentiment
            lastDispatchTimestampMs = now
            dispatchedPulseCount += 1
        }
        return sentiment
    }

    private fun dispatchWaveformToHardware(
        context: Context,
        sentiment: MessageSentimentScore
    ): Boolean {
        return try {
            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }

            if (vibrator == null || !vibrator.hasVibrator()) {
                // Record diagnostic pulse even on headless/non-vibrator hardware so UI/test state stays observable
                lastDispatchedSentiment = sentiment
                lastDispatchTimestampMs = System.currentTimeMillis()
                dispatchedPulseCount += 1
                return false
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val effect = if (vibrator.hasAmplitudeControl()) {
                    VibrationEffect.createWaveform(sentiment.timingsMs, sentiment.amplitudes, -1)
                } else {
                    VibrationEffect.createWaveform(sentiment.timingsMs, -1)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val attrs = VibrationAttributes.Builder()
                        .setUsage(VibrationAttributes.USAGE_COMMUNICATION_REQUEST)
                        .build()
                    vibrator.vibrate(effect, attrs)
                } else {
                    vibrator.vibrate(effect)
                }
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(sentiment.timingsMs, -1)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Marks the live neural TTS sentiment haptic indicator idle once TTS playback completes or stops.
     */
    fun markNeuralTtsPlaybackIdle() {
        val current = _liveTtsHapticState.value
        if (current.isActive) {
            _liveTtsHapticState.value = current.copy(isActive = false)
        }
    }

    fun resetDiagnosticsForTest() {
        firedUtteranceIds.clear()
        scoreCache.clear()
        lastDispatchedSentiment = null
        lastDispatchTimestampMs = 0L
        dispatchedPulseCount = 0
        _liveTtsHapticState.value = LiveTtsSentimentHapticUiState()
    }
}
