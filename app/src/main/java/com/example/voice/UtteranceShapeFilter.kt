package com.example.voice

import java.util.Locale

/**
 * Classification of an utterance evaluated by [UtteranceShapeFilter].
 */
sealed class UtteranceShapeResult {
    abstract val isAccepted: Boolean
    abstract val totalTokens: Int
    abstract val keywordIndex: Int

    /**
     * Utterance stabilized (`isFinal == true` or `silenceDurationMs >= 250ms`) AND satisfied
     * S1 (`totalTokens <= 6`) or S2 (`keywordIndex in [0, 1, 2]`).
     */
    data class Accepted(
        override val totalTokens: Int,
        override val keywordIndex: Int,
        val matchedKeyword: String,
        val satisfiedRule: String
    ) : UtteranceShapeResult() {
        override val isAccepted: Boolean = true
    }

    /**
     * Ignored because the packet is a speculative partial transcript without >= 250ms silence.
     */
    data class IgnoredSpeculativePartial(
        override val totalTokens: Int,
        val silenceDurationMs: Long
    ) : UtteranceShapeResult() {
        override val isAccepted: Boolean = false
        override val keywordIndex: Int = -1
    }

    /**
     * Long conversational monologue (`totalTokens > 6`) OR modal keyword at `tokenIndex >= 1`
     * (e.g., `"I think we should confirm later"`). Rejected so natural dictation continues uninterrupted.
     */
    data class ConversationalBleed(
        override val totalTokens: Int,
        override val keywordIndex: Int,
        val matchedKeyword: String
    ) : UtteranceShapeResult() {
        override val isAccepted: Boolean = false
    }

    /**
     * Transcript was empty or did not contain the target keyword on clean word boundaries.
     */
    data class KeywordNotFound(
        override val totalTokens: Int
    ) : UtteranceShapeResult() {
        override val isAccepted: Boolean = false
        override val keywordIndex: Int = -1
    }
}

/**
 * Result of evaluating a modal voice command via [UtteranceShapeFilter.evaluateModalUtterance].
 */
data class ModalUtteranceShapeEvaluation(
    val intent: GateControlIntentType,
    val shapeResult: UtteranceShapeResult,
    val matchedToken: String? = null,
    val hadWakePrefix: Boolean = false,
    val normalizedCommand: String = "",
    val blockedDuringDictation: Boolean = false
) {
    val isQualified: Boolean
        get() = !blockedDuringDictation &&
            intent != GateControlIntentType.NONE &&
            shapeResult.isAccepted
}

/**
 * Zero-Collision Utterance Shape Filter & Speech-Boundary Gate Control Parser:
 * 1. Stability Check: Ignores speculative partial transcripts; evaluates only when `isFinal == true`
 *    OR speech boundary silence duration `>= 250ms`.
 * 2. Mathematical Shape Rule (S1 or S2):
 *    - S1: `TotalTokens(T) <= 6`
 *    - S2: `KeywordIndex in [0, 1, 2]`
 *    Long utterances exceeding 6 tokens whose keyword appears after index 2 (e.g., 14 words with
 *    keyword at index 8) are explicitly classified as [UtteranceShapeResult.ConversationalBleed]
 *    and rejected.
 * 3. Modal Decoupling Index-0 Rule (Upgrade #2):
 *    - Blocks raw [VoiceActivityState.DICTATING] speech from triggering modal actions.
 *    - Strips any optional wake-word prefix (e.g., `"Hey Gemini"`), then requires an explicit
 *      affirmative (`confirm`, `yes`, `proceed`, `approve`) or negative (`cancel`, `abort`, `back`,
 *      `discard`, `dismiss`, `nevermind`) token strictly at **token index 0** within short modal
 *      command length (`<= MAX_GATE_CONTROL_WORDS`).
 *    - Any modal keyword occurring at `tokenIndex >= 1` (e.g., `"I think we should confirm later"`)
 *      is explicitly classified as [UtteranceShapeResult.ConversationalBleed] and rejected.
 */
object UtteranceShapeFilter {
    const val MAX_SHORT_COMMAND_WORDS = 6
    const val INITIAL_BOUNDARY_MAX_TOKEN_INDEX = 2
    const val SPEECH_BOUNDARY_PAUSE_MS = 250L
    const val MAX_GATE_CONTROL_WORDS = 3

    val CONFIRM_LEADING_TOKENS: Set<String> = setOf(
        "confirm",
        "yes",
        "proceed",
        "approve"
    )

    val CANCEL_LEADING_TOKENS: Set<String> = setOf(
        "cancel",
        "abort",
        "back",
        "discard",
        "dismiss",
        "nevermind"
    )

    private val ALL_MODAL_TOKENS: Set<String> = CONFIRM_LEADING_TOKENS + CANCEL_LEADING_TOKENS

    internal val BUILT_IN_WAKE_WORDS = listOf(
        "hey gemini",
        "ok gemini",
        "okay gemini",
        "hi gemini",
        "gemini",
        "hey gemi",
        "ok gemi",
        "okay gemi",
        "hi gemi",
        "gemi",
        "hey google",
        "ok google",
        "okay google",
        "computer",
        "assistant",
        "jarvis"
    )

    fun isStabilizedSource(source: TranscriptStabilizationSource): Boolean =
        source != TranscriptStabilizationSource.SPECULATIVE_PARTIAL

    fun isStableSpeechPacket(isFinal: Boolean, silenceDurationMs: Long): Boolean =
        isFinal || silenceDurationMs >= SPEECH_BOUNDARY_PAUSE_MS

    fun passesShape(wordCount: Int, startTokenIndex: Int): Boolean {
        if (wordCount <= 0 || startTokenIndex < 0) return false
        return wordCount <= MAX_SHORT_COMMAND_WORDS || startTokenIndex <= INITIAL_BOUNDARY_MAX_TOKEN_INDEX
    }

    /**
     * Strips an optional leading wake-word prefix (built-in or custom) and returns
     * `hadWakePrefix to remainder`.
     */
    fun stripOptionalWakePrefix(
        rawTranscript: String,
        customWakeWords: Collection<String> = emptyList()
    ): Pair<Boolean, String> {
        val trimmed = rawTranscript.trim()
        if (trimmed.isEmpty()) return false to ""

        val expandedCustom = customWakeWords
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .flatMap { phrase ->
                listOf(
                    phrase,
                    "hey $phrase",
                    "ok $phrase",
                    "okay $phrase",
                    "hi $phrase"
                )
            }
        val allPrefixes = (expandedCustom + BUILT_IN_WAKE_WORDS)
            .distinctBy { it.lowercase(Locale.US) }
            .sortedByDescending { it.length }

        for (prefix in allPrefixes) {
            val regex = Regex(
                pattern = "^[\\s,.:;!?\\-]*${Regex.escape(prefix)}(?:\\b|[\\s,.:;!?\\-]+)(.*)$",
                option = RegexOption.IGNORE_CASE
            )
            val match = regex.find(trimmed)
            if (match != null) {
                val remainder = match.groupValues[1].trim()
                if (remainder.isNotEmpty()) {
                    return true to remainder
                }
            }
        }
        return false to trimmed
    }

    /**
     * Evaluates a modal confirmation/cancellation utterance under Upgrade #2 Modal Decoupling rules:
     * 1. Rejects immediately when [voiceActivityState] == [VoiceActivityState.DICTATING].
     * 2. Ignores speculative partial transcripts unless [isFinal] or [silenceDurationMs] >= 250ms.
     * 3. Strips optional wake-word prefix, then enforces explicit affirmative/negative token at
     *    **token index 0** within [MAX_GATE_CONTROL_WORDS].
     * 4. Classifies modal keywords at `tokenIndex >= 1` or overly long conversational sentences
     *    as [UtteranceShapeResult.ConversationalBleed].
     */
    fun evaluateModalUtterance(
        rawTranscript: String,
        isFinal: Boolean = true,
        silenceDurationMs: Long = 0L,
        voiceActivityState: VoiceActivityState = VoiceActivityState.IDLE,
        customWakeWords: Collection<String> = emptyList()
    ): ModalUtteranceShapeEvaluation {
        if (voiceActivityState == VoiceActivityState.DICTATING) {
            val norm = KeywordDictionaryEngine.normalizeText(rawTranscript)
            val tokens = KeywordDictionaryEngine.tokenize(norm)
            return ModalUtteranceShapeEvaluation(
                intent = GateControlIntentType.NONE,
                shapeResult = UtteranceShapeResult.ConversationalBleed(
                    totalTokens = tokens.size,
                    keywordIndex = -1,
                    matchedKeyword = ""
                ),
                normalizedCommand = norm,
                blockedDuringDictation = true
            )
        }

        val (hadWakePrefix, stripped) = stripOptionalWakePrefix(rawTranscript, customWakeWords)
        val norm = KeywordDictionaryEngine.normalizeText(stripped)
        val tokens = KeywordDictionaryEngine.tokenize(norm)

        if (!isStableSpeechPacket(isFinal = isFinal, silenceDurationMs = silenceDurationMs)) {
            return ModalUtteranceShapeEvaluation(
                intent = GateControlIntentType.NONE,
                shapeResult = UtteranceShapeResult.IgnoredSpeculativePartial(
                    totalTokens = tokens.size,
                    silenceDurationMs = silenceDurationMs
                ),
                hadWakePrefix = hadWakePrefix,
                normalizedCommand = norm
            )
        }

        if (tokens.isEmpty()) {
            return ModalUtteranceShapeEvaluation(
                intent = GateControlIntentType.NONE,
                shapeResult = UtteranceShapeResult.KeywordNotFound(totalTokens = 0),
                hadWakePrefix = hadWakePrefix,
                normalizedCommand = norm
            )
        }

        val first = tokens[0]
        val isCancelAtIndex0 = first in CANCEL_LEADING_TOKENS || norm == "never mind"
        val isConfirmAtIndex0 = first in CONFIRM_LEADING_TOKENS

        if (isCancelAtIndex0 || isConfirmAtIndex0) {
            val matchedToken = if (norm == "never mind") "never mind" else first
            if (tokens.size <= MAX_GATE_CONTROL_WORDS) {
                val intent = if (isConfirmAtIndex0) {
                    GateControlIntentType.CONFIRM
                } else {
                    GateControlIntentType.CANCEL
                }
                return ModalUtteranceShapeEvaluation(
                    intent = intent,
                    shapeResult = UtteranceShapeResult.Accepted(
                        totalTokens = tokens.size,
                        keywordIndex = 0,
                        matchedKeyword = matchedToken,
                        satisfiedRule = "ModalIndex0(T<=$MAX_GATE_CONTROL_WORDS)"
                    ),
                    matchedToken = matchedToken,
                    hadWakePrefix = hadWakePrefix,
                    normalizedCommand = norm
                )
            }
            // Long conversational sentence starting with "yes ..." / "confirm ..." (> 3 words)
            return ModalUtteranceShapeEvaluation(
                intent = GateControlIntentType.NONE,
                shapeResult = UtteranceShapeResult.ConversationalBleed(
                    totalTokens = tokens.size,
                    keywordIndex = 0,
                    matchedKeyword = matchedToken
                ),
                hadWakePrefix = hadWakePrefix,
                normalizedCommand = norm
            )
        }

        // Check if any modal token appeared at token index >= 1 -> classify explicitly as ConversationalBleed
        val lateIndex = tokens.indexOfFirst { it in ALL_MODAL_TOKENS }
        if (lateIndex >= 1) {
            return ModalUtteranceShapeEvaluation(
                intent = GateControlIntentType.NONE,
                shapeResult = UtteranceShapeResult.ConversationalBleed(
                    totalTokens = tokens.size,
                    keywordIndex = lateIndex,
                    matchedKeyword = tokens[lateIndex]
                ),
                hadWakePrefix = hadWakePrefix,
                normalizedCommand = norm
            )
        }

        return ModalUtteranceShapeEvaluation(
            intent = GateControlIntentType.NONE,
            shapeResult = UtteranceShapeResult.KeywordNotFound(totalTokens = tokens.size),
            hadWakePrefix = hadWakePrefix,
            normalizedCommand = norm
        )
    }

    /**
     * Finds the 0-based starting token index of [keyword] within [tokens] on whole-token boundaries.
     */
    fun findKeywordTokenIndex(tokens: List<String>, keyword: String): Int {
        if (tokens.isEmpty()) return -1
        val kwTokens = KeywordDictionaryEngine.tokenize(KeywordDictionaryEngine.normalizeText(keyword))
        if (kwTokens.isEmpty() || kwTokens.size > tokens.size) return -1
        val lastStart = tokens.size - kwTokens.size
        for (start in 0..lastStart) {
            var matched = true
            for (offset in kwTokens.indices) {
                if (tokens[start + offset] != kwTokens[offset]) {
                    matched = false
                    break
                }
            }
            if (matched) return start
        }
        return -1
    }

    /**
     * Evaluates whether [transcript] containing [keyword] passes stability and shape checks.
     * Long mid-sentence hits (`totalTokens > 6` and `keywordIndex !in 0..2`) are classified
     * as [UtteranceShapeResult.ConversationalBleed] and rejected.
     */
    fun evaluate(
        transcript: String,
        keyword: String,
        isFinal: Boolean,
        silenceDurationMs: Long = 0L
    ): UtteranceShapeResult {
        val normalized = KeywordDictionaryEngine.normalizeText(transcript)
        val tokens = KeywordDictionaryEngine.tokenize(normalized)
        if (!isStableSpeechPacket(isFinal = isFinal, silenceDurationMs = silenceDurationMs)) {
            return UtteranceShapeResult.IgnoredSpeculativePartial(
                totalTokens = tokens.size,
                silenceDurationMs = silenceDurationMs
            )
        }
        if (tokens.isEmpty()) {
            return UtteranceShapeResult.KeywordNotFound(totalTokens = 0)
        }
        val keywordIndex = findKeywordTokenIndex(tokens, keyword)
        if (keywordIndex < 0) {
            return UtteranceShapeResult.KeywordNotFound(totalTokens = tokens.size)
        }
        return classifyCandidate(
            totalTokens = tokens.size,
            keywordIndex = keywordIndex,
            matchedKeyword = keyword.trim()
        )
    }

    /**
     * Evaluates an already-stabilized transcript candidate against Shape Rules S1 and S2.
     */
    fun classifyCandidate(
        totalTokens: Int,
        keywordIndex: Int,
        matchedKeyword: String = ""
    ): UtteranceShapeResult {
        if (totalTokens <= 0 || keywordIndex < 0 || keywordIndex >= totalTokens) {
            return UtteranceShapeResult.KeywordNotFound(totalTokens = totalTokens.coerceAtLeast(0))
        }
        val s1Satisfied = totalTokens <= MAX_SHORT_COMMAND_WORDS
        val s2Satisfied = keywordIndex in 0..INITIAL_BOUNDARY_MAX_TOKEN_INDEX
        if (s1Satisfied || s2Satisfied) {
            val ruleLabel = when {
                s1Satisfied && s2Satisfied -> "S1+S2"
                s1Satisfied -> "S1(T<=6)"
                else -> "S2(KeywordIndex<=2)"
            }
            return UtteranceShapeResult.Accepted(
                totalTokens = totalTokens,
                keywordIndex = keywordIndex,
                matchedKeyword = matchedKeyword,
                satisfiedRule = ruleLabel
            )
        }
        return UtteranceShapeResult.ConversationalBleed(
            totalTokens = totalTokens,
            keywordIndex = keywordIndex,
            matchedKeyword = matchedKeyword
        )
    }

    fun buildFingerprint(rawTranscript: String): String {
        val norm = KeywordDictionaryEngine.normalizeText(rawTranscript)
        return KeywordDictionaryEngine.tokenize(norm).joinToString(" ")
    }

    fun evaluateGateControlIntent(
        rawTranscript: String,
        isFinal: Boolean
    ): GateControlEvaluation {
        val norm = KeywordDictionaryEngine.normalizeText(rawTranscript)
        val tokens = KeywordDictionaryEngine.tokenize(norm)
        if (!isFinal) {
            return GateControlEvaluation(
                intent = GateControlIntentType.NONE,
                normalizedTranscript = norm,
                wordCount = tokens.size,
                ignoredSpeculativePartial = true
            )
        }
        if (tokens.isEmpty() || tokens.size > MAX_GATE_CONTROL_WORDS) {
            return GateControlEvaluation(
                intent = GateControlIntentType.NONE,
                normalizedTranscript = norm,
                wordCount = tokens.size
            )
        }
        val first = tokens[0]
        if (first in CANCEL_LEADING_TOKENS || norm == "never mind") {
            return GateControlEvaluation(
                intent = GateControlIntentType.CANCEL,
                matchedToken = if (norm == "never mind") "never mind" else first,
                normalizedTranscript = norm,
                wordCount = tokens.size
            )
        }
        if (first in CONFIRM_LEADING_TOKENS) {
            return GateControlEvaluation(
                intent = GateControlIntentType.CONFIRM,
                matchedToken = first,
                normalizedTranscript = norm,
                wordCount = tokens.size
            )
        }
        return GateControlEvaluation(
            intent = GateControlIntentType.NONE,
            normalizedTranscript = norm,
            wordCount = tokens.size
        )
    }
}
