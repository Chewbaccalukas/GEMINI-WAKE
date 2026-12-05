package com.example.voice

import com.example.util.WakeWordEnvironmentPreset
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Classification of the measured ambient room noise floor.
 */
enum class AmbientNoiseClassification(
    val displayLabel: String,
    val summary: String
) {
    QUIET(
        displayLabel = "Quiet Room",
        summary = "Clean acoustic floor with minimal background noise."
    ),
    MODERATE(
        displayLabel = "Moderate Ambient Noise",
        summary = "Noticeable room hum or HVAC airflow; elevated VAD offset helps prevent false wakes."
    ),
    INTERFERING(
        displayLabel = "Noisy / Interfering",
        summary = "High background noise floor is likely interfering with clean wake-word separation."
    )
}

/**
 * Overall interference severity computed after comparing recorded wake-word clips
 * against the ambient baseline.
 */
enum class InterferenceLevel(
    val displayLabel: String
) {
    NONE("No Interference"),
    MODERATE("Moderate Interference"),
    SEVERE("High Interference")
}

/**
 * Acoustic baseline captured during Step 1 (quiet ambient room check).
 */
data class AmbientNoiseProfile(
    val meanNoiseDb: Float,
    val peakNoiseDb: Float,
    val noiseZcr: Float,
    val sampleDurationMs: Long,
    val classification: AmbientNoiseClassification,
    val isInterfering: Boolean,
    val diagnosticHint: String
)

/**
 * Per-clip acoustic and cadence analysis result captured during Step 2.
 */
data class ClipCalibrationResult(
    val slotIndex: Int,
    val phrase: String,
    val wavFilePath: String = "",
    val durationMs: Long,
    val speechPeakDb: Float,
    val speechMeanDb: Float,
    val snrDb: Float,
    val zcrScore: Float,
    val cadenceScore: Float,
    val templateConsistencyScore: Float = 1f,
    val clipConfidence: Float,
    val clippingDetected: Boolean,
    val isNoiseInterfering: Boolean,
    val statusLabel: String,
    val hasQualityFailure: Boolean = false,
    val qualityFailureReason: String? = null,
    val isOutlier: Boolean = false,
    val outlierReason: String? = null
)

enum class WakePhraseValidationStatus {
    ALLOW_WITH_TRAINER,
    COSMETIC_ONLY_NO_TRAINER,
    DUPLICATE_BLOCKED,
    INVALID_NON_SPEECH
}

data class WakePhraseValidationResult(
    val status: WakePhraseValidationStatus,
    val sanitizedPhrase: String,
    val normalizedPhrase: String,
    val userMessage: String? = null
) {
    val isAccepted: Boolean
        get() = status == WakePhraseValidationStatus.ALLOW_WITH_TRAINER ||
            status == WakePhraseValidationStatus.COSMETIC_ONLY_NO_TRAINER

    val shouldLaunchTrainer: Boolean
        get() = status == WakePhraseValidationStatus.ALLOW_WITH_TRAINER
}

data class ClipQualityEvaluation(
    val hasFailure: Boolean,
    val reason: String? = null
)

data class OutlierDetectionResult(
    val outlierSlotIndex: Int? = null,
    val reason: String? = null
)

/**
 * Normalizes and validates custom wake phrases before committing or auto-launching the
 * 3-Take Wake-Word Trainer wizard.
 */
object WakePhraseValidationEngine {

    private val MULTI_SPACE_REGEX = Regex("\\s+")

    /**
     * Normalizes casing and internal whitespace so case-only or whitespace-only edits
     * do not trigger redundant 3-take retraining.
     */
    fun normalizePhrase(raw: String): String {
        return raw.trim()
            .replace(MULTI_SPACE_REGEX, " ")
            .lowercase(Locale.US)
    }

    /**
     * Sanitizes user-entered phrase display formatting while collapsing redundant spaces.
     */
    fun cleanDisplayPhrase(raw: String): String {
        return raw.trim().replace(MULTI_SPACE_REGEX, " ")
    }

    /**
     * Rejects empty, too-short (< 2 alphanumeric characters), or pure-punctuation/symbol phrases.
     */
    fun isValidSpeechPhrase(raw: String): Boolean {
        val cleaned = cleanDisplayPhrase(raw)
        if (cleaned.isEmpty()) return false
        val spokenCharCount = cleaned.count { it.isLetterOrDigit() }
        return spokenCharCount >= 2
    }

    /**
     * Validates [candidatePhrase] against [previousPhrase] (for edit flows) and [existingPhrases]
     * (excluding [excludeExistingNormalized] so saving the unchanged edited record isn't flagged
     * as its own duplicate).
     */
    fun validatePhraseChange(
        previousPhrase: String?,
        candidatePhrase: String,
        existingPhrases: Collection<String>,
        excludeExistingNormalized: String? = previousPhrase?.let { normalizePhrase(it) }
    ): WakePhraseValidationResult {
        val cleanedCandidate = cleanDisplayPhrase(candidatePhrase)
        val normalizedCandidate = normalizePhrase(cleanedCandidate)

        if (!isValidSpeechPhrase(cleanedCandidate)) {
            return WakePhraseValidationResult(
                status = WakePhraseValidationStatus.INVALID_NON_SPEECH,
                sanitizedPhrase = cleanedCandidate,
                normalizedPhrase = normalizedCandidate,
                userMessage = "Enter a spoken wake phrase with at least 2 letters or numbers (punctuation-only phrases cannot be trained)."
            )
        }

        val normalizedPrev = previousPhrase?.let { normalizePhrase(it) }?.takeIf { it.isNotEmpty() }
        if (normalizedPrev != null && normalizedPrev == normalizedCandidate) {
            return WakePhraseValidationResult(
                status = WakePhraseValidationStatus.COSMETIC_ONLY_NO_TRAINER,
                sanitizedPhrase = cleanedCandidate,
                normalizedPhrase = normalizedCandidate,
                userMessage = null
            )
        }

        val duplicateMatch = existingPhrases.firstOrNull { existing ->
            val normExisting = normalizePhrase(existing)
            normExisting.isNotEmpty() &&
                normExisting != excludeExistingNormalized &&
                normExisting == normalizedCandidate
        }
        if (duplicateMatch != null) {
            return WakePhraseValidationResult(
                status = WakePhraseValidationStatus.DUPLICATE_BLOCKED,
                sanitizedPhrase = cleanedCandidate,
                normalizedPhrase = normalizedCandidate,
                userMessage = "\"$cleanedCandidate\" already exists. Choose a distinct wake phrase or edit the existing entry."
            )
        }

        return WakePhraseValidationResult(
            status = WakePhraseValidationStatus.ALLOW_WITH_TRAINER,
            sanitizedPhrase = cleanedCandidate,
            normalizedPhrase = normalizedCandidate,
            userMessage = null
        )
    }
}

/**
 * Synthesized calibration recommendation across the ambient baseline and 1..3 wake-word clips.
 */
data class CalibrationRecommendation(
    val phrase: String,
    val overallConfidence: Float,
    val averageSnrDb: Float,
    val isNoiseInterfering: Boolean,
    val interferenceLevel: InterferenceLevel,
    val interferenceSummary: String,
    val recommendedSensitivity: Float,
    val recommendedAmbientOffsetDb: Float,
    val recommendedEnvironmentPreset: WakeWordEnvironmentPreset,
    val bestTemplateBytes: ByteArray = ByteArray(0),
    val applied: Boolean = false
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as CalibrationRecommendation
        return phrase == other.phrase &&
            overallConfidence == other.overallConfidence &&
            averageSnrDb == other.averageSnrDb &&
            isNoiseInterfering == other.isNoiseInterfering &&
            interferenceLevel == other.interferenceLevel &&
            interferenceSummary == other.interferenceSummary &&
            recommendedSensitivity == other.recommendedSensitivity &&
            recommendedAmbientOffsetDb == other.recommendedAmbientOffsetDb &&
            recommendedEnvironmentPreset == other.recommendedEnvironmentPreset &&
            bestTemplateBytes.contentEquals(other.bestTemplateBytes) &&
            applied == other.applied
    }

    override fun hashCode(): Int {
        var result = phrase.hashCode()
        result = 31 * result + overallConfidence.hashCode()
        result = 31 * result + averageSnrDb.hashCode()
        result = 31 * result + isNoiseInterfering.hashCode()
        result = 31 * result + interferenceLevel.hashCode()
        result = 31 * result + interferenceSummary.hashCode()
        result = 31 * result + recommendedSensitivity.hashCode()
        result = 31 * result + recommendedAmbientOffsetDb.hashCode()
        result = 31 * result + recommendedEnvironmentPreset.hashCode()
        result = 31 * result + bestTemplateBytes.contentHashCode()
        result = 31 * result + applied.hashCode()
        return result
    }
}

/**
 * Pure on-device DSP engine for the Wake Word Calibration tool.
 * Evaluates 16 kHz 16-bit Little-Endian mono PCM buffers to measure:
 * 1. Ambient room noise floor (RMS dB, peak dB, spectral ZCR, and interference status).
 * 2. Individual wake-word clip confidence (SNR above baseline, voiced ZCR, syllable cadence,
 *    clipping detection, and hard quality failure guards).
 * 3. Cross-clip envelope consistency, 1-of-3 outlier detection, and optimal sensitivity/ambient-offset recommendations.
 */
object WakeWordCalibrationEngine {

    const val DEFAULT_SAMPLE_RATE_HZ = 16_000
    const val BASELINE_TARGET_DURATION_MS = 3_000L
    const val QUIET_CHECK_DURATION_MS = 2_000L
    const val CLIP_MAX_DURATION_MS = 3_000L
    const val MIN_VALID_TAKE_DURATION_MS = 250L
    const val MIN_VALID_TAKE_SNR_DB = 5f
    const val REQUIRED_CLIP_COUNT = 3
    private const val FRAME_SAMPLES = 320 // 20 ms at 16 kHz
    private const val CLIPPING_SAMPLE_THRESHOLD = 32_000

    /**
     * Extracts frame-by-frame RMS (in dB 0..90), zero-crossing rate, and clipping ratio
     * from a 16 kHz 16-bit Little-Endian mono PCM buffer (automatically stripping any WAV header).
     */
    private data class PcmFrameStats(
        val frameRmsDbList: List<Float>,
        val overallRmsDb: Float,
        val peakRmsDb: Float,
        val activeSpeechMeanDb: Float,
        val zeroCrossingRate: Float,
        val clippingRatio: Float,
        val durationMs: Long,
        val syllablePeaks: Int
    )

    private fun computePcmStats(pcmOrWavBytes: ByteArray, sampleRateHz: Int): PcmFrameStats {
        val rawPcm = WakeWordManager.extractPcmFromWavOrRaw(pcmOrWavBytes)
        val totalSamples = rawPcm.size / 2
        if (totalSamples <= 0) {
            return PcmFrameStats(
                frameRmsDbList = emptyList(),
                overallRmsDb = 0f,
                peakRmsDb = 0f,
                activeSpeechMeanDb = 0f,
                zeroCrossingRate = 0f,
                clippingRatio = 0f,
                durationMs = 0L,
                syllablePeaks = 0
            )
        }

        val frameDbList = ArrayList<Float>((totalSamples / FRAME_SAMPLES) + 1)
        val frameRmsList = ArrayList<Double>((totalSamples / FRAME_SAMPLES) + 1)
        var totalSumSq = 0.0
        var zeroCrossings = 0
        var clippedSamples = 0
        var prevSample = 0

        var frameSumSq = 0.0
        var frameSampleCount = 0

        for (s in 0 until totalSamples) {
            val byteIdx = s * 2
            val low = rawPcm[byteIdx].toInt() and 0xFF
            val high = rawPcm[byteIdx + 1].toInt()
            val sample = ((high shl 8) or low).toShort().toInt()
            val absSample = abs(sample)
            if (absSample >= CLIPPING_SAMPLE_THRESHOLD) {
                clippedSamples++
            }
            if (s > 0 && ((sample >= 0 && prevSample < 0) || (sample < 0 && prevSample >= 0))) {
                zeroCrossings++
            }
            prevSample = sample

            val sampleD = sample.toDouble()
            totalSumSq += sampleD * sampleD
            frameSumSq += sampleD * sampleD
            frameSampleCount++

            if (frameSampleCount >= FRAME_SAMPLES) {
                val frameRms = sqrt(frameSumSq / frameSampleCount)
                frameRmsList.add(frameRms)
                frameDbList.add(rmsToDb(frameRms))
                frameSumSq = 0.0
                frameSampleCount = 0
            }
        }
        if (frameSampleCount > 0) {
            val frameRms = sqrt(frameSumSq / frameSampleCount)
            frameRmsList.add(frameRms)
            frameDbList.add(rmsToDb(frameRms))
        }

        val overallRms = sqrt(totalSumSq / totalSamples)
        val overallDb = rmsToDb(overallRms)
        val peakDb = frameDbList.maxOrNull() ?: overallDb

        // Top 35% loudest frames represent active vocalization rather than leading/trailing silence
        val sortedDesc = frameDbList.sortedDescending()
        val topCount = (sortedDesc.size * 0.35f).roundToInt().coerceAtLeast(1).coerceAtMost(sortedDesc.size)
        val activeSpeechMeanDb = if (sortedDesc.isNotEmpty()) {
            sortedDesc.take(topCount).average().toFloat()
        } else {
            overallDb
        }

        // Syllable burst counting across frames
        val meanFrameRms = if (frameRmsList.isNotEmpty()) frameRmsList.average() else overallRms
        val peakGate = (meanFrameRms * 1.15).coerceAtLeast(220.0)
        var syllablePeaks = 0
        var inPeak = false
        for (rms in frameRmsList) {
            if (rms >= peakGate && !inPeak) {
                syllablePeaks++
                inPeak = true
            } else if (rms < peakGate * 0.72) {
                inPeak = false
            }
        }

        val zcr = (zeroCrossings.toFloat() / totalSamples.toFloat()).coerceIn(0f, 1f)
        val clippingRatio = (clippedSamples.toFloat() / totalSamples.toFloat()).coerceIn(0f, 1f)
        val durationMs = ((totalSamples.toLong() * 1000L) / sampleRateHz.coerceAtLeast(8000)).coerceAtLeast(0L)

        return PcmFrameStats(
            frameRmsDbList = frameDbList,
            overallRmsDb = overallDb,
            peakRmsDb = peakDb,
            activeSpeechMeanDb = activeSpeechMeanDb,
            zeroCrossingRate = zcr,
            clippingRatio = clippingRatio,
            durationMs = durationMs,
            syllablePeaks = syllablePeaks
        )
    }

    private fun rmsToDb(rms: Double): Float {
        return if (rms > 1.0) {
            (20.0 * log10(rms / 32768.0) + 90.0).toFloat().coerceIn(0f, 90f)
        } else {
            0f
        }
    }

    /**
     * Step 1: Analyzes a silent ambient baseline recording (typically ~3s) to classify the
     * room's noise floor and detect broadband/transient interference.
     */
    fun analyzeAmbientBaseline(
        pcmBytes: ByteArray,
        sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ
    ): AmbientNoiseProfile {
        val stats = computePcmStats(pcmBytes, sampleRateHz)
        val meanDb = stats.overallRmsDb
        val peakDb = stats.peakRmsDb
        val zcr = stats.zeroCrossingRate

        val classification = when {
            meanDb < 26f && peakDb < 36f -> AmbientNoiseClassification.QUIET
            meanDb <= 42f && peakDb < 52f -> AmbientNoiseClassification.MODERATE
            else -> AmbientNoiseClassification.INTERFERING
        }

        // High-ZCR hissing/fan noise above 0.28 combined with >= 30 dB floor also counts as interfering
        val highFreqNoiseInterfering = zcr >= 0.28f && meanDb >= 30f
        val isInterfering = classification == AmbientNoiseClassification.INTERFERING ||
            (classification == AmbientNoiseClassification.MODERATE && (peakDb >= 48f || highFreqNoiseInterfering))

        val hint = when {
            classification == AmbientNoiseClassification.QUIET ->
                "Quiet room (${meanDb.roundToInt()} dB). Ideal conditions for high wake accuracy."
            !isInterfering ->
                "Moderate room noise (${meanDb.roundToInt()} dB avg, ${peakDb.roundToInt()} dB peak). Mild VAD offset recommended."
            highFreqNoiseInterfering ->
                "High-frequency fan/HVAC hiss detected (${meanDb.roundToInt()} dB, ZCR ${(zcr * 100).roundToInt()}%). Raise ambient offset."
            else ->
                "Loud background noise (${meanDb.roundToInt()} dB avg, ${peakDb.roundToInt()} dB peak) may interfere with wake triggers."
        }

        return AmbientNoiseProfile(
            meanNoiseDb = meanDb,
            peakNoiseDb = peakDb,
            noiseZcr = zcr,
            sampleDurationMs = stats.durationMs,
            classification = classification,
            isInterfering = isInterfering,
            diagnosticHint = hint
        )
    }

    /**
     * Step 2: Analyzes a single spoken wake-word clip against [baseline] and expected cadence
     * for [phrase].
     */
    fun analyzeWakeWordClip(
        slotIndex: Int,
        phrase: String,
        pcmBytes: ByteArray,
        baseline: AmbientNoiseProfile,
        wavFilePath: String = "",
        sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ
    ): ClipCalibrationResult {
        val cleanPhrase = phrase.trim().ifBlank { "Hey Gemini" }
        val stats = computePcmStats(pcmBytes, sampleRateHz)
        val speechMeanDb = stats.activeSpeechMeanDb
        val speechPeakDb = stats.peakRmsDb
        val snrDb = (speechMeanDb - baseline.meanNoiseDb).coerceAtLeast(0f)

        // SNR quality score: >= 22 dB is clean separation (1.0), < 8 dB is heavily masked
        val snrScore = when {
            snrDb >= 22f -> 1.0f
            snrDb >= 14f -> 0.72f + ((snrDb - 14f) / 8f) * 0.28f
            snrDb >= 8f -> 0.42f + ((snrDb - 8f) / 6f) * 0.30f
            else -> (snrDb / 8f) * 0.42f
        }.coerceIn(0f, 1f)

        // Voiced speech ZCR typically falls in 0.02..0.32
        val zcrScore = when {
            stats.zeroCrossingRate in 0.02f..0.32f -> 1.0f
            stats.zeroCrossingRate < 0.02f -> (stats.zeroCrossingRate / 0.02f).coerceIn(0.25f, 1f)
            else -> (1.0f - ((stats.zeroCrossingRate - 0.32f) / 0.45f)).coerceIn(0.25f, 1f)
        }

        // Syllable cadence comparison against expected syllable count of the wake phrase
        val expectedSyllables = LocalKeywordSpotterEngine.estimateExpectedSyllables(cleanPhrase)
        val detectedSyllables = stats.syllablePeaks.coerceAtLeast(if (speechPeakDb > baseline.meanNoiseDb + 6f) 1 else 0)
        val syllableDelta = abs(detectedSyllables - expectedSyllables)
        val cadenceScore = (1.0f - (syllableDelta * 0.14f)).coerceIn(0.42f, 1f)

        val clippingDetected = stats.clippingRatio >= 0.015f
        val clippingPenalty = if (clippingDetected) 0.14f else 0f

        val durationQuality = when {
            stats.durationMs in 350L..3200L -> 1.0f
            stats.durationMs in 180L..349L -> 0.65f
            else -> 0.35f
        }

        val rawConfidence = (
            (snrScore * 0.50f) +
                (cadenceScore * 0.24f) +
                (zcrScore * 0.16f) +
                (durationQuality * 0.10f) -
                clippingPenalty
            ).coerceIn(0f, 1f)

        val isNoiseInterfering = snrDb < 10f || (baseline.isInterfering && snrDb < 14f)
        val qualityEval = evaluateClipQuality(
            durationMs = stats.durationMs,
            speechPeakDb = speechPeakDb,
            baselineMeanNoiseDb = baseline.meanNoiseDb,
            snrDb = snrDb,
            clippingDetected = clippingDetected
        )
        val statusLabel = when {
            stats.durationMs < MIN_VALID_TAKE_DURATION_MS -> "Too Short (<250ms)"
            speechPeakDb <= baseline.meanNoiseDb + 3f -> "Too Quiet / Silent"
            clippingDetected -> "Audio Clipping"
            qualityEval.hasFailure -> "Low Signal"
            isNoiseInterfering -> "Noise Interfering"
            rawConfidence >= 0.78f -> "Clear Signal"
            else -> "Marginal"
        }

        return ClipCalibrationResult(
            slotIndex = slotIndex,
            phrase = cleanPhrase,
            wavFilePath = wavFilePath,
            durationMs = stats.durationMs,
            speechPeakDb = speechPeakDb,
            speechMeanDb = speechMeanDb,
            snrDb = snrDb,
            zcrScore = zcrScore,
            cadenceScore = cadenceScore,
            templateConsistencyScore = 1f,
            clipConfidence = rawConfidence,
            clippingDetected = clippingDetected,
            isNoiseInterfering = isNoiseInterfering,
            statusLabel = statusLabel,
            hasQualityFailure = qualityEval.hasFailure,
            qualityFailureReason = qualityEval.reason
        )
    }

    /**
     * Evaluates whether a recorded wake-word take is unusable for safe sensitivity calibration:
     * - Severe clipping
     * - Zero / negligible voice energy above room floor
     * - Unusable SNR (< 5 dB)
     * - Truncated capture (< 250 ms)
     */
    fun evaluateClipQuality(
        durationMs: Long,
        speechPeakDb: Float,
        baselineMeanNoiseDb: Float,
        snrDb: Float,
        clippingDetected: Boolean
    ): ClipQualityEvaluation {
        return when {
            durationMs < MIN_VALID_TAKE_DURATION_MS -> ClipQualityEvaluation(
                hasFailure = true,
                reason = "Recording under 250 ms — speak the full wake phrase."
            )
            speechPeakDb <= baselineMeanNoiseDb + 3f -> ClipQualityEvaluation(
                hasFailure = true,
                reason = "No clear voice energy detected above room noise."
            )
            clippingDetected -> ClipQualityEvaluation(
                hasFailure = true,
                reason = "Severe audio clipping — hold device slightly farther away."
            )
            snrDb < MIN_VALID_TAKE_SNR_DB -> ClipQualityEvaluation(
                hasFailure = true,
                reason = "Voice too close to room noise (< 5 dB SNR) — speak louder."
            )
            else -> ClipQualityEvaluation(hasFailure = false, reason = null)
        }
    }

    /**
     * Detects if exactly 1 of 3 takes diverges sharply from the other 2 (e.g. a cough,
     * truncated stumble, or wrong word) while the other 2 takes agree cleanly.
     */
    fun detectAcousticOutlierSlot(
        clips: List<ClipCalibrationResult>,
        clipPcmBuffers: List<ByteArray>
    ): OutlierDetectionResult {
        if (clips.size != REQUIRED_CLIP_COUNT || clipPcmBuffers.size != REQUIRED_CLIP_COUNT) {
            return OutlierDetectionResult()
        }
        val rawPcmList = clipPcmBuffers.map { WakeWordManager.extractPcmFromWavOrRaw(it) }
        if (rawPcmList.any { it.size < 64 }) {
            return OutlierDetectionResult()
        }
        val templates = rawPcmList.map { LocalKeywordSpotterEngine.extractNormalizedEnvelopeTemplate(it) }
        val sim = Array(3) { DoubleArray(3) { 1.0 } }
        for (i in 0 until 3) {
            for (j in i + 1 until 3) {
                val s = cosineSimilarity(templates[i], templates[j])
                sim[i][j] = s
                sim[j][i] = s
            }
        }

        var bestOutlierIdx: Int? = null
        var bestDivergenceScore = 0.0
        var bestReason: String? = null

        for (k in 0 until 3) {
            val others = listOf(0, 1, 2).filter { it != k }
            val a = others[0]
            val b = others[1]
            val peerSim = sim[a][b]
            val simKA = sim[k][a]
            val simKB = sim[k][b]
            val avgSimK = (simKA + simKB) / 2.0

            val durK = clips[k].durationMs.coerceAtLeast(1L).toDouble()
            val durA = clips[a].durationMs.coerceAtLeast(1L).toDouble()
            val durB = clips[b].durationMs.coerceAtLeast(1L).toDouble()
            val peerMeanDur = (durA + durB) / 2.0
            val peerDurSpread = maxOf(durA, durB) / minOf(durA, durB).coerceAtLeast(1.0)
            val ratioK = maxOf(durK / peerMeanDur, peerMeanDur / durK)

            val envelopeOutlier = peerSim >= 0.72 && maxOf(simKA, simKB) < 0.58 && (peerSim - avgSimK) >= 0.16
            val durationOutlier = ratioK >= 1.90 && peerDurSpread < 1.50

            if (envelopeOutlier || durationOutlier) {
                val divergence = (if (envelopeOutlier) (peerSim - avgSimK) * 2.0 else 0.0) +
                    (if (durationOutlier) (ratioK - 1.0) * 0.5 else 0.0)
                if (divergence > bestDivergenceScore) {
                    bestDivergenceScore = divergence
                    bestOutlierIdx = k
                    bestReason = if (durationOutlier && !envelopeOutlier) {
                        "Take #${k + 1} duration differs sharply from takes #${a + 1} & #${b + 1} — quick retake recommended."
                    } else {
                        "Take #${k + 1} cadence differs from takes #${a + 1} & #${b + 1} — retake to avoid skewing sensitivity."
                    }
                }
            }
        }
        return OutlierDetectionResult(outlierSlotIndex = bestOutlierIdx, reason = bestReason)
    }

    /**
     * Computes pairwise cosine similarity across 16-bin normalized RMS envelopes of recorded clips.
     */
    fun computeInterClipConsistency(clipPcmBuffers: List<ByteArray>): Float {
        val validBuffers = clipPcmBuffers.filter { WakeWordManager.extractPcmFromWavOrRaw(it).size >= 64 }
        if (validBuffers.size <= 1) return 1.0f
        val templates = validBuffers.map {
            LocalKeywordSpotterEngine.extractNormalizedEnvelopeTemplate(
                WakeWordManager.extractPcmFromWavOrRaw(it)
            )
        }
        var sumSim = 0.0
        var pairs = 0
        for (i in templates.indices) {
            for (j in i + 1 until templates.size) {
                sumSim += cosineSimilarity(templates[i], templates[j])
                pairs++
            }
        }
        return if (pairs > 0) (sumSim / pairs).toFloat().coerceIn(0f, 1f) else 1.0f
    }

    private fun cosineSimilarity(a: FloatArray, b: FloatArray): Double {
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in 0 until minOf(a.size, b.size)) {
            val va = a[i].toDouble()
            val vb = b[i].toDouble()
            dot += va * vb
            normA += va * va
            normB += vb * vb
        }
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom > 1e-6) (dot / denom).coerceIn(0.0, 1.0) else 0.0
    }

    /**
     * Synthesizes all recorded clips and the ambient baseline into an overall confidence score,
     * interference diagnosis, and recommended sensitivity threshold + ambient dB offset + preset.
     */
    fun computeRecommendation(
        phrase: String,
        baseline: AmbientNoiseProfile,
        clips: List<ClipCalibrationResult>,
        clipPcmBuffers: List<ByteArray>,
        applied: Boolean = false
    ): CalibrationRecommendation {
        val cleanPhrase = phrase.trim().ifBlank { "Hey Gemini" }
        if (clips.isEmpty()) {
            return CalibrationRecommendation(
                phrase = cleanPhrase,
                overallConfidence = 0f,
                averageSnrDb = 0f,
                isNoiseInterfering = baseline.isInterfering,
                interferenceLevel = if (baseline.isInterfering) InterferenceLevel.MODERATE else InterferenceLevel.NONE,
                interferenceSummary = baseline.diagnosticHint,
                recommendedSensitivity = 0.78f,
                recommendedAmbientOffsetDb = computeRecommendedOffsetDb(baseline),
                recommendedEnvironmentPreset = computeRecommendedPreset(baseline, 18f),
                bestTemplateBytes = ByteArray(0),
                applied = applied
            )
        }

        val avgClipConfidence = clips.map { it.clipConfidence }.average().toFloat()
        val avgSnr = clips.map { it.snrDb }.average().toFloat()
        val consistency = computeInterClipConsistency(clipPcmBuffers)

        // Blend per-clip acoustic score (78%) with multi-clip consistency (22%)
        val overallConfidence = ((avgClipConfidence * 0.78f) + (consistency * 0.22f))
            .coerceIn(0f, 1f)

        val interferingClipCount = clips.count { it.isNoiseInterfering }
        val interferenceLevel = when {
            baseline.classification == AmbientNoiseClassification.INTERFERING && avgSnr < 12f -> InterferenceLevel.SEVERE
            interferingClipCount >= (clips.size + 1) / 2 || avgSnr < 10f -> InterferenceLevel.SEVERE
            baseline.isInterfering || interferingClipCount > 0 || avgSnr < 15f -> InterferenceLevel.MODERATE
            else -> InterferenceLevel.NONE
        }
        val isNoiseInterfering = interferenceLevel != InterferenceLevel.NONE

        val recommendedOffsetDb = computeRecommendedOffsetDb(baseline)
        val recommendedPreset = computeRecommendedPreset(baseline, avgSnr)

        // Sensitivity tuning:
        // - In noisy rooms or low SNR, raise threshold slightly to avoid false triggers while still matching clean speech.
        // - In quiet rooms with high SNR (>= 22 dB) & high confidence, use balanced/permissive threshold (0.70..0.76).
        val baseSensitivity = when (interferenceLevel) {
            InterferenceLevel.NONE -> if (avgSnr >= 22f && overallConfidence >= 0.82f) 0.72f else 0.78f
            InterferenceLevel.MODERATE -> 0.82f
            InterferenceLevel.SEVERE -> 0.88f
        }
        val consistencyAdjustment = if (consistency < 0.70f) 0.04f else 0f
        val recommendedSensitivity = (baseSensitivity + consistencyAdjustment)
            .let { (it * 100f).roundToInt() / 100f }
            .coerceIn(0.50f, 0.98f)

        val interferenceSummary = when (interferenceLevel) {
            InterferenceLevel.NONE ->
                String.format(
                    Locale.US,
                    "No interference detected. Voice rises +%.1f dB above the %.0f dB room floor with %d%% consistency.",
                    avgSnr,
                    baseline.meanNoiseDb,
                    (consistency * 100f).roundToInt()
                )
            InterferenceLevel.MODERATE ->
                String.format(
                    Locale.US,
                    "Moderate room noise detected (%.0f dB floor, +%.1f dB voice margin). Applying a +%.0f dB ambient offset stabilizes wake detection.",
                    baseline.meanNoiseDb,
                    avgSnr,
                    recommendedOffsetDb
                )
            InterferenceLevel.SEVERE ->
                String.format(
                    Locale.US,
                    "Current noise environment is interfering (%.0f dB room floor, only +%.1f dB voice margin). Move closer to the mic or apply Strict noise filtering (+%.0f dB offset).",
                    baseline.meanNoiseDb,
                    avgSnr,
                    recommendedOffsetDb
                )
        }

        // Select the highest-confidence PCM buffer to register as the wake-word acoustic template
        val bestClipIndex = clips.indices.maxByOrNull { clips[it].clipConfidence } ?: 0
        val bestRawPcm = clipPcmBuffers.getOrNull(bestClipIndex)
            ?.let { WakeWordManager.extractPcmFromWavOrRaw(it) }
            ?: ByteArray(0)

        return CalibrationRecommendation(
            phrase = cleanPhrase,
            overallConfidence = overallConfidence,
            averageSnrDb = avgSnr,
            isNoiseInterfering = isNoiseInterfering,
            interferenceLevel = interferenceLevel,
            interferenceSummary = interferenceSummary,
            recommendedSensitivity = recommendedSensitivity,
            recommendedAmbientOffsetDb = recommendedOffsetDb,
            recommendedEnvironmentPreset = recommendedPreset,
            bestTemplateBytes = bestRawPcm,
            applied = applied
        )
    }

    private fun computeRecommendedOffsetDb(baseline: AmbientNoiseProfile): Float {
        if (baseline.meanNoiseDb <= 26f && !baseline.isInterfering) return 0f
        val excessDb = (baseline.meanNoiseDb - 24f).coerceAtLeast(0f)
        val rawOffset = (excessDb * 0.75f) + if (baseline.noiseZcr >= 0.28f) 3f else 0f
        // Snap to 0.5 dB steps within AppSettingsManager bounds (0..24 dB)
        return (((rawOffset * 2f).roundToInt()) / 2f)
            .coerceIn(0f, 24f)
    }

    private fun computeRecommendedPreset(
        baseline: AmbientNoiseProfile,
        avgSnrDb: Float
    ): WakeWordEnvironmentPreset {
        return when {
            baseline.meanNoiseDb >= 40f || avgSnrDb < 11f -> WakeWordEnvironmentPreset.STRICT
            baseline.meanNoiseDb >= 26f || baseline.isInterfering -> WakeWordEnvironmentPreset.BALANCED
            else -> WakeWordEnvironmentPreset.RELAXED_FAR_FIELD
        }
    }
}
