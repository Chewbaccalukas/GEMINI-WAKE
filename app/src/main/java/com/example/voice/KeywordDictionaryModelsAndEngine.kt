package com.example.voice

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import kotlin.math.max

enum class KeywordMatchMode(
    val displayLabel: String,
    val description: String
) {
    EXACT("Exact Utterance", "Matches when the entire spoken command equals the keyword/alias"),
    WHOLE_WORD("Whole Word / Phrase", "Matches clean word boundaries (prevents substring false hits)"),
    CONTAINS("Phrase Contains", "Matches when the phrase appears within eligible utterance bounds"),
    FUZZY("Fuzzy Phonetic", "Allows minor transcription typos (>= 80% token similarity)");

    companion object {
        fun fromName(raw: String?): KeywordMatchMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: WHOLE_WORD
    }
}

enum class KeywordTargetType(val displayLabel: String) {
    CHAT_ID("Specific Gemini Chat"),
    APP_FUNCTION("App Function");

    companion object {
        fun fromName(raw: String?): KeywordTargetType =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: APP_FUNCTION
    }
}

enum class KeywordAppFunction(
    val displayLabel: String,
    val routeHint: String,
    val isNavigationalOrDestructive: Boolean,
    val isDestructive: Boolean = false
) {
    OPEN_CHAT("Open Linked Gemini Chat", "chat", true, false),
    START_NEW_CHAT("Start New Gemini Chat", "new_chat", true, false),
    SUMMARIZE_RECENT("Summarize Recent Messages", "summarize", false, false),
    OPEN_SEARCH("Open Cross-Chat Search", "history", true, false),
    TOGGLE_QUIET_MODE("Toggle Quiet Mode", "quiet_mode", false, false),
    OPEN_SETTINGS("Open App Settings", "settings", true, false),
    OPEN_WAKE_SETTINGS("Open Wake Word Settings", "wake_word_settings", true, false),
    OPEN_VOICE_DIAGNOSTICS("Open Voice Diagnostics", "settings/diagnostics", true, false),
    OPEN_HISTORY("Open Chat History", "history", true, false),
    OPEN_TASKS("Open Tasks Window", "tasks", true, false),
    OPEN_ANALYTICS("Open Voice Analytics", "analytics_dashboard", true, false),
    OPEN_WORKSPACE("Open Nexus Workspace", "workspace", true, false),
    CLEAR_CHAT_CONTEXT("Clear Active Chat History", "clear_chat", true, true),
    PAUSE_LISTENING("Pause Voice Listening", "pause_listening", false, false);

    companion object {
        fun fromName(raw: String?): KeywordAppFunction =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: OPEN_CHAT
    }
}

enum class TranscriptStabilizationSource {
    FINAL_PACKET,
    SILENCE_BOUNDARY_250MS,
    SPECULATIVE_PARTIAL
}

enum class NavigationGateTimeoutPolicy {
    AUTO_EXECUTE_ON_TIMEOUT,
    REQUIRE_CONFIRMATION_OR_CANCEL_ON_TIMEOUT
}

enum class GateControlIntentType {
    NONE,
    CANCEL,
    CONFIRM
}

data class GateControlEvaluation(
    val intent: GateControlIntentType,
    val matchedToken: String? = null,
    val normalizedTranscript: String = "",
    val wordCount: Int = 0,
    val ignoredSpeculativePartial: Boolean = false
)

data class KeywordDictionaryRule(
    val id: String = UUID.randomUUID().toString(),
    val keyword: String,
    val aliases: List<String> = emptyList(),
    val matchMode: KeywordMatchMode = KeywordMatchMode.WHOLE_WORD,
    val targetType: KeywordTargetType = KeywordTargetType.CHAT_ID,
    val targetChatId: Long? = null,
    val targetChatTitle: String? = null,
    val targetTurnId: Long? = null,
    val functionType: KeywordAppFunction = KeywordAppFunction.OPEN_CHAT,
    val starterPrompt: String? = null,
    val requiresConfirmation: Boolean = false,
    val isEnabled: Boolean = true,
    val hitCount: Int = 0,
    val lastTriggeredAtMs: Long = 0L,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = createdAtMs,
    val isDeleted: Boolean = false
) {
    fun targetSummary(): String {
        return when (targetType) {
            KeywordTargetType.CHAT_ID -> {
                val idLabel = targetChatId?.let { "#$it" } ?: "#unassigned"
                val titleLabel = targetChatTitle?.takeIf { it.isNotBlank() } ?: "Gemini Chat"
                val turnSuffix = targetTurnId?.takeIf { it > 0L }?.let { " • Turn #$it" }.orEmpty()
                "$titleLabel ($idLabel$turnSuffix)"
            }
            KeywordTargetType.APP_FUNCTION -> functionType.displayLabel
        }
    }

    fun allTerms(): List<String> = (listOf(keyword) + aliases)
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .distinctBy { it.lowercase(Locale.US) }
}

enum class KeywordEvaluationOutcome(
    val displayLabel: String,
    val isPositiveTrigger: Boolean
) {
    MATCHED_CHAT("Matched Chat", true),
    MATCHED_FUNCTION("Matched Function", true),
    IGNORED_CONVERSATIONAL_CONTEXT("Ignored (Conversational Guard)", false),
    NO_MATCH("No Match", false),
    DISABLED_RULE("Matched Disabled Rule", false),
    TARGET_UNAVAILABLE("Target Unavailable", false),
    CANCELLED_BY_USER("Cancelled by User", false)
}

data class KeywordDictionaryLogEntry(
    val id: String = UUID.randomUUID().toString(),
    val timestampMs: Long = System.currentTimeMillis(),
    val spokenTranscript: String,
    val normalizedInput: String,
    val wordCount: Int,
    val matchPositionTokenIndex: Int = -1,
    val outcome: KeywordEvaluationOutcome,
    val matchedRuleId: String? = null,
    val matchedKeyword: String? = null,
    val confidenceScore: Float = 0f,
    val parseDurationMs: Double = 0.0,
    val resolvedTargetSummary: String = "",
    val utteranceShapePassed: Boolean = false,
    val confirmationCancelled: Boolean = false,
    val debugTrace: String = ""
)

data class KeywordDictionaryEvaluationResult(
    val outcome: KeywordEvaluationOutcome,
    val matchedRule: KeywordDictionaryRule? = null,
    val matchedTerm: String? = null,
    val trailingPrompt: String? = null,
    val requiresCancellableConfirmation: Boolean = false,
    val timeoutPolicy: NavigationGateTimeoutPolicy = NavigationGateTimeoutPolicy.AUTO_EXECUTE_ON_TIMEOUT,
    val stabilizationSource: TranscriptStabilizationSource = TranscriptStabilizationSource.FINAL_PACKET,
    val ignoredSpeculativePartial: Boolean = false,
    val triggerFingerprint: String = "",
    val confidenceScore: Float = 0f,
    val wordCount: Int = 0,
    val matchPositionTokenIndex: Int = -1,
    val utteranceShapePassed: Boolean = true,
    val logEntry: KeywordDictionaryLogEntry
)

// UtteranceShapeFilter moved to com.example.voice.UtteranceShapeFilter.kt

/**
 * Pure parsing, Utterance Shape Filter (Guard 1), search, and JSON serialization engine
 * for the Settings Keyword Dictionary.
 */
object KeywordDictionaryEngine {

    /** Guard 1: Utterances with <= 6 words are eligible regardless of keyword position. */
    const val MAX_SHORT_COMMAND_WORDS = UtteranceShapeFilter.MAX_SHORT_COMMAND_WORDS

    /** Guard 1: Longer utterances must match within tokens 1..3 (0-indexed 0..2). */
    const val INITIAL_BOUNDARY_MAX_TOKEN_INDEX = UtteranceShapeFilter.INITIAL_BOUNDARY_MAX_TOKEN_INDEX

    private data class CandidateMatch(
        val rule: KeywordDictionaryRule,
        val term: String,
        val normalizedTerm: String,
        val startTokenIndex: Int,
        val matchedTokenCount: Int,
        val confidence: Float,
        val trailingPrompt: String?
    )

    fun normalizeText(raw: String): String {
        return raw.trim()
            .lowercase(Locale.US)
            .replace(Regex("""[^\p{L}\p{N}\s#_-]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    fun tokenize(normalized: String): List<String> {
        if (normalized.isBlank()) return emptyList()
        return normalized.split(' ').filter { it.isNotBlank() }
    }

    /**
     * Evaluates [spokenTranscript] against [rules], enforcing [UtteranceShapeFilter]:
     * - Ignores speculative partial transcripts ([TranscriptStabilizationSource.SPECULATIVE_PARTIAL]).
     * - Evaluates only upon speech boundary detection (`250ms` silence pause or final speech packet).
     * - Actionable command only triggers if `wordCount <= 6` OR `matchPositionTokenIndex in 0..2`.
     * - Longer mid-sentence matches produce `IGNORED_CONVERSATIONAL_CONTEXT` so dictation continues uninterrupted.
     */
    fun evaluateSpokenInput(
        spokenTranscript: String,
        rules: List<KeywordDictionaryRule>,
        activeChatId: Long? = null,
        availableChatIds: Set<Long>? = null,
        nowMs: Long = System.currentTimeMillis(),
        stabilizationSource: TranscriptStabilizationSource = TranscriptStabilizationSource.FINAL_PACKET
    ): KeywordDictionaryEvaluationResult {
        val startNano = System.nanoTime()
        val normalizedInput = normalizeText(spokenTranscript)
        val inputTokens = tokenize(normalizedInput)
        val wordCount = inputTokens.size
        val fingerprint = inputTokens.joinToString(" ")

        if (!UtteranceShapeFilter.isStabilizedSource(stabilizationSource)) {
            val elapsedMs = (System.nanoTime() - startNano) / 1_000_000.0
            val entry = KeywordDictionaryLogEntry(
                timestampMs = nowMs,
                spokenTranscript = spokenTranscript,
                normalizedInput = normalizedInput,
                wordCount = wordCount,
                matchPositionTokenIndex = -1,
                outcome = KeywordEvaluationOutcome.NO_MATCH,
                confidenceScore = 0f,
                parseDurationMs = elapsedMs,
                resolvedTargetSummary = "Ignored speculative partial",
                utteranceShapePassed = false,
                debugTrace = "Ignored SPECULATIVE_PARTIAL (awaiting 250ms silence boundary or final packet)"
            )
            return KeywordDictionaryEvaluationResult(
                outcome = KeywordEvaluationOutcome.NO_MATCH,
                stabilizationSource = stabilizationSource,
                ignoredSpeculativePartial = true,
                triggerFingerprint = fingerprint,
                wordCount = wordCount,
                matchPositionTokenIndex = -1,
                utteranceShapePassed = false,
                logEntry = entry
            )
        }

        if (normalizedInput.isBlank() || inputTokens.isEmpty()) {
            val elapsedMs = (System.nanoTime() - startNano) / 1_000_000.0
            val logEntry = KeywordDictionaryLogEntry(
                timestampMs = nowMs,
                spokenTranscript = spokenTranscript,
                normalizedInput = normalizedInput,
                wordCount = 0,
                matchPositionTokenIndex = -1,
                outcome = KeywordEvaluationOutcome.NO_MATCH,
                confidenceScore = 0f,
                parseDurationMs = elapsedMs,
                resolvedTargetSummary = "Empty input",
                utteranceShapePassed = false,
                debugTrace = "words=0 -> NO_MATCH"
            )
            return KeywordDictionaryEvaluationResult(
                outcome = KeywordEvaluationOutcome.NO_MATCH,
                stabilizationSource = stabilizationSource,
                triggerFingerprint = fingerprint,
                wordCount = 0,
                matchPositionTokenIndex = -1,
                utteranceShapePassed = false,
                logEntry = logEntry
            )
        }

        val activeRules = rules.filter { !it.isDeleted }
        val enabledRules = activeRules.filter { it.isEnabled }
        val disabledRules = activeRules.filter { !it.isEnabled }

        val bestEnabledMatch = findBestCandidate(inputTokens, normalizedInput, enabledRules)
        if (bestEnabledMatch == null) {
            val disabledMatch = findBestCandidate(inputTokens, normalizedInput, disabledRules)
            val elapsedMs = (System.nanoTime() - startNano) / 1_000_000.0
            if (disabledMatch != null) {
                val entry = KeywordDictionaryLogEntry(
                    timestampMs = nowMs,
                    spokenTranscript = spokenTranscript,
                    normalizedInput = normalizedInput,
                    wordCount = wordCount,
                    matchPositionTokenIndex = disabledMatch.startTokenIndex,
                    outcome = KeywordEvaluationOutcome.DISABLED_RULE,
                    matchedRuleId = disabledMatch.rule.id,
                    matchedKeyword = disabledMatch.term,
                    confidenceScore = disabledMatch.confidence,
                    parseDurationMs = elapsedMs,
                    resolvedTargetSummary = disabledMatch.rule.targetSummary(),
                    utteranceShapePassed = passesUtteranceShapeFilter(wordCount, disabledMatch.startTokenIndex),
                    debugTrace = "Matched disabled rule '${disabledMatch.term}' at token=${disabledMatch.startTokenIndex + 1}/$wordCount"
                )
                return KeywordDictionaryEvaluationResult(
                    outcome = KeywordEvaluationOutcome.DISABLED_RULE,
                    matchedRule = disabledMatch.rule,
                    matchedTerm = disabledMatch.term,
                    wordCount = wordCount,
                    matchPositionTokenIndex = disabledMatch.startTokenIndex,
                    utteranceShapePassed = entry.utteranceShapePassed,
                    confidenceScore = disabledMatch.confidence,
                    logEntry = entry
                )
            }

            val noMatchEntry = KeywordDictionaryLogEntry(
                timestampMs = nowMs,
                spokenTranscript = spokenTranscript,
                normalizedInput = normalizedInput,
                wordCount = wordCount,
                matchPositionTokenIndex = -1,
                outcome = KeywordEvaluationOutcome.NO_MATCH,
                confidenceScore = 0f,
                parseDurationMs = elapsedMs,
                resolvedTargetSummary = "No dictionary rule matched",
                utteranceShapePassed = wordCount <= MAX_SHORT_COMMAND_WORDS,
                debugTrace = "words=$wordCount rules=${enabledRules.size} -> NO_MATCH"
            )
            return KeywordDictionaryEvaluationResult(
                outcome = KeywordEvaluationOutcome.NO_MATCH,
                wordCount = wordCount,
                matchPositionTokenIndex = -1,
                utteranceShapePassed = wordCount <= MAX_SHORT_COMMAND_WORDS,
                logEntry = noMatchEntry
            )
        }

        // Guard 1: Utterance Shape Filter
        val shapePassed = passesUtteranceShapeFilter(wordCount, bestEnabledMatch.startTokenIndex)
        if (!shapePassed) {
            val elapsedMs = (System.nanoTime() - startNano) / 1_000_000.0
            val ignoredEntry = KeywordDictionaryLogEntry(
                timestampMs = nowMs,
                spokenTranscript = spokenTranscript,
                normalizedInput = normalizedInput,
                wordCount = wordCount,
                matchPositionTokenIndex = bestEnabledMatch.startTokenIndex,
                outcome = KeywordEvaluationOutcome.IGNORED_CONVERSATIONAL_CONTEXT,
                matchedRuleId = bestEnabledMatch.rule.id,
                matchedKeyword = bestEnabledMatch.term,
                confidenceScore = bestEnabledMatch.confidence,
                parseDurationMs = elapsedMs,
                resolvedTargetSummary = "${bestEnabledMatch.rule.targetSummary()} (ignored: mid-sentence dictation)",
                utteranceShapePassed = false,
                debugTrace = "Guard1 BLOCKED: words=$wordCount (> $MAX_SHORT_COMMAND_WORDS) & tokenIndex=${bestEnabledMatch.startTokenIndex + 1} (> 3) for '${bestEnabledMatch.term}'"
            )
            return KeywordDictionaryEvaluationResult(
                outcome = KeywordEvaluationOutcome.IGNORED_CONVERSATIONAL_CONTEXT,
                matchedRule = null,
                matchedTerm = bestEnabledMatch.term,
                wordCount = wordCount,
                matchPositionTokenIndex = bestEnabledMatch.startTokenIndex,
                utteranceShapePassed = false,
                confidenceScore = bestEnabledMatch.confidence,
                logEntry = ignoredEntry
            )
        }

        val rule = bestEnabledMatch.rule
        if (rule.targetType == KeywordTargetType.CHAT_ID) {
            val targetId = rule.targetChatId
            val targetExists = targetId != null && targetId > 0L && (availableChatIds == null || availableChatIds.contains(targetId))
            if (!targetExists) {
                val elapsedMs = (System.nanoTime() - startNano) / 1_000_000.0
                val unavailableEntry = KeywordDictionaryLogEntry(
                    timestampMs = nowMs,
                    spokenTranscript = spokenTranscript,
                    normalizedInput = normalizedInput,
                    wordCount = wordCount,
                    matchPositionTokenIndex = bestEnabledMatch.startTokenIndex,
                    outcome = KeywordEvaluationOutcome.TARGET_UNAVAILABLE,
                    matchedRuleId = rule.id,
                    matchedKeyword = bestEnabledMatch.term,
                    confidenceScore = bestEnabledMatch.confidence,
                    parseDurationMs = elapsedMs,
                    resolvedTargetSummary = rule.targetSummary(),
                    utteranceShapePassed = true,
                    debugTrace = "Target chatId=${rule.targetChatId} unavailable"
                )
                return KeywordDictionaryEvaluationResult(
                    outcome = KeywordEvaluationOutcome.TARGET_UNAVAILABLE,
                    matchedRule = rule,
                    matchedTerm = bestEnabledMatch.term,
                    wordCount = wordCount,
                    matchPositionTokenIndex = bestEnabledMatch.startTokenIndex,
                    utteranceShapePassed = true,
                    confidenceScore = bestEnabledMatch.confidence,
                    logEntry = unavailableEntry
                )
            }
        }

        val outcome = if (rule.targetType == KeywordTargetType.CHAT_ID) {
            KeywordEvaluationOutcome.MATCHED_CHAT
        } else {
            KeywordEvaluationOutcome.MATCHED_FUNCTION
        }

        val requiresCancelWindow = rule.requiresConfirmation ||
            (rule.targetType == KeywordTargetType.CHAT_ID && (rule.targetChatId != activeChatId || rule.targetTurnId != null)) ||
            (rule.targetType == KeywordTargetType.APP_FUNCTION && rule.functionType.isNavigationalOrDestructive)

        val timeoutPolicy = if (
            rule.targetType == KeywordTargetType.APP_FUNCTION && rule.functionType.isDestructive
        ) {
            NavigationGateTimeoutPolicy.REQUIRE_CONFIRMATION_OR_CANCEL_ON_TIMEOUT
        } else {
            NavigationGateTimeoutPolicy.AUTO_EXECUTE_ON_TIMEOUT
        }

        val elapsedMs = (System.nanoTime() - startNano) / 1_000_000.0
        val matchedEntry = KeywordDictionaryLogEntry(
            timestampMs = nowMs,
            spokenTranscript = spokenTranscript,
            normalizedInput = normalizedInput,
            wordCount = wordCount,
            matchPositionTokenIndex = bestEnabledMatch.startTokenIndex,
            outcome = outcome,
            matchedRuleId = rule.id,
            matchedKeyword = bestEnabledMatch.term,
            confidenceScore = bestEnabledMatch.confidence,
            parseDurationMs = elapsedMs,
            resolvedTargetSummary = rule.targetSummary(),
            utteranceShapePassed = true,
            debugTrace = "Matched '${bestEnabledMatch.term}' [${rule.matchMode.name}] via ${stabilizationSource.name} at token=${bestEnabledMatch.startTokenIndex + 1}/$wordCount -> ${rule.targetSummary()} (confirmWindow=$requiresCancelWindow, policy=${timeoutPolicy.name})"
        )
        return KeywordDictionaryEvaluationResult(
            outcome = outcome,
            matchedRule = rule,
            matchedTerm = bestEnabledMatch.term,
            trailingPrompt = bestEnabledMatch.trailingPrompt,
            requiresCancellableConfirmation = requiresCancelWindow,
            timeoutPolicy = timeoutPolicy,
            stabilizationSource = stabilizationSource,
            triggerFingerprint = fingerprint,
            confidenceScore = bestEnabledMatch.confidence,
            wordCount = wordCount,
            matchPositionTokenIndex = bestEnabledMatch.startTokenIndex,
            utteranceShapePassed = true,
            logEntry = matchedEntry
        )
    }

    fun passesUtteranceShapeFilter(wordCount: Int, startTokenIndex: Int): Boolean =
        UtteranceShapeFilter.passesShape(wordCount, startTokenIndex)

    private fun findBestCandidate(
        inputTokens: List<String>,
        normalizedInput: String,
        rules: List<KeywordDictionaryRule>
    ): CandidateMatch? {
        var best: CandidateMatch? = null
        for (rule in rules) {
            for (term in rule.allTerms()) {
                val normTerm = normalizeText(term)
                val termTokens = tokenize(normTerm)
                if (normTerm.isBlank() || termTokens.isEmpty()) continue
                val candidate = matchTermAgainstInput(rule, term, normTerm, termTokens, inputTokens, normalizedInput)
                if (candidate != null) {
                    if (best == null ||
                        candidate.confidence > best.confidence ||
                        (candidate.confidence == best.confidence && candidate.normalizedTerm.length > best.normalizedTerm.length) ||
                        (candidate.confidence == best.confidence &&
                            candidate.normalizedTerm.length == best.normalizedTerm.length &&
                            candidate.startTokenIndex < best.startTokenIndex)
                    ) {
                        best = candidate
                    }
                }
            }
        }
        return best
    }

    private fun matchTermAgainstInput(
        rule: KeywordDictionaryRule,
        rawTerm: String,
        normTerm: String,
        termTokens: List<String>,
        inputTokens: List<String>,
        normalizedInput: String
    ): CandidateMatch? {
        return when (rule.matchMode) {
            KeywordMatchMode.EXACT -> {
                if (normalizedInput == normTerm) {
                    CandidateMatch(rule, rawTerm, normTerm, 0, termTokens.size, 1.0f, null)
                } else null
            }

            KeywordMatchMode.WHOLE_WORD -> {
                val idx = findSublistIndex(inputTokens, termTokens)
                if (idx >= 0) {
                    val trailing = extractTrailingTokens(inputTokens, idx + termTokens.size)
                    CandidateMatch(
                        rule = rule,
                        term = rawTerm,
                        normalizedTerm = normTerm,
                        startTokenIndex = idx,
                        matchedTokenCount = termTokens.size,
                        confidence = if (normalizedInput == normTerm) 1.0f else 0.96f,
                        trailingPrompt = trailing
                    )
                } else null
            }

            KeywordMatchMode.CONTAINS -> {
                val wholeIdx = findSublistIndex(inputTokens, termTokens)
                if (wholeIdx >= 0) {
                    val trailing = extractTrailingTokens(inputTokens, wholeIdx + termTokens.size)
                    CandidateMatch(rule, rawTerm, normTerm, wholeIdx, termTokens.size, 0.94f, trailing)
                } else {
                    val charIdx = normalizedInput.indexOf(normTerm)
                    if (charIdx >= 0) {
                        val tokenIdx = computeTokenIndexForCharOffset(normalizedInput, charIdx)
                        val trailing = normalizedInput.substring(charIdx + normTerm.length).trim().ifBlank { null }
                        CandidateMatch(rule, rawTerm, normTerm, tokenIdx, termTokens.size, 0.88f, trailing)
                    } else null
                }
            }

            KeywordMatchMode.FUZZY -> {
                val wholeIdx = findSublistIndex(inputTokens, termTokens)
                if (wholeIdx >= 0) {
                    val trailing = extractTrailingTokens(inputTokens, wholeIdx + termTokens.size)
                    CandidateMatch(rule, rawTerm, normTerm, wholeIdx, termTokens.size, 0.97f, trailing)
                } else {
                    if (inputTokens.size < termTokens.size) return null
                    var bestScore = 0f
                    var bestIdx = -1
                    for (start in 0..(inputTokens.size - termTokens.size)) {
                        val window = inputTokens.subList(start, start + termTokens.size).joinToString(" ")
                        val score = similarityScore(window, normTerm)
                        if (score >= 0.80f && score > bestScore) {
                            bestScore = score
                            bestIdx = start
                        }
                    }
                    if (bestIdx >= 0) {
                        val trailing = extractTrailingTokens(inputTokens, bestIdx + termTokens.size)
                        CandidateMatch(rule, rawTerm, normTerm, bestIdx, termTokens.size, bestScore, trailing)
                    } else null
                }
            }
        }
    }

    private fun extractTrailingTokens(inputTokens: List<String>, afterIndex: Int): String? {
        if (afterIndex >= inputTokens.size) return null
        return inputTokens.subList(afterIndex, inputTokens.size).joinToString(" ").trim().ifBlank { null }
    }

    private fun findSublistIndex(haystack: List<String>, needle: List<String>): Int {
        if (needle.isEmpty() || haystack.size < needle.size) return -1
        for (i in 0..(haystack.size - needle.size)) {
            var allMatch = true
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) {
                    allMatch = false
                    break
                }
            }
            if (allMatch) return i
        }
        return -1
    }

    private fun computeTokenIndexForCharOffset(normalized: String, charOffset: Int): Int {
        if (charOffset <= 0) return 0
        val prefix = normalized.substring(0, charOffset.coerceAtMost(normalized.length)).trim()
        return if (prefix.isBlank()) 0 else prefix.split(' ').count { it.isNotBlank() }
    }

    fun similarityScore(a: String, b: String): Float {
        if (a == b) return 1.0f
        val maxLen = max(a.length, b.length)
        if (maxLen == 0) return 1.0f
        val dist = levenshteinDistance(a, b)
        return (1f - dist.toFloat() / maxLen.toFloat()).coerceIn(0f, 1f)
    }

    private fun levenshteinDistance(lhs: String, rhs: String): Int {
        val len0 = lhs.length + 1
        val len1 = rhs.length + 1
        var cost = IntArray(len0) { it }
        var newCost = IntArray(len0)
        for (i in 1 until len1) {
            newCost[0] = i
            for (j in 1 until len0) {
                val match = if (lhs[j - 1] == rhs[i - 1]) 0 else 1
                newCost[j] = minOf(
                    cost[j] + 1,
                    newCost[j - 1] + 1,
                    cost[j - 1] + match
                )
            }
            val swap = cost
            cost = newCost
            newCost = swap
        }
        return cost[len0 - 1]
    }

    fun filterRules(
        rules: List<KeywordDictionaryRule>,
        searchQuery: String,
        targetFilter: KeywordTargetType? = null,
        onlyEnabled: Boolean = false
    ): List<KeywordDictionaryRule> {
        val cleanQuery = searchQuery.trim().lowercase(Locale.US)
        val tokens = cleanQuery.split(Regex("\\s+")).filter { it.isNotBlank() }
        return rules.filter { rule ->
            if (rule.isDeleted) return@filter false
            if (onlyEnabled && !rule.isEnabled) return@filter false
            if (targetFilter != null && rule.targetType != targetFilter) return@filter false
            if (tokens.isEmpty()) return@filter true
            val haystack = buildString {
                append(rule.keyword).append(' ')
                rule.aliases.forEach { append(it).append(' ') }
                append(rule.targetSummary()).append(' ')
                append(rule.targetChatId?.toString().orEmpty()).append(' ')
                append(rule.targetChatTitle.orEmpty()).append(' ')
                append(rule.functionType.displayLabel).append(' ')
                append(rule.matchMode.displayLabel).append(' ')
                append(rule.starterPrompt.orEmpty())
            }.lowercase(Locale.US)
            tokens.all { haystack.contains(it) }
        }
    }

    fun buildDefaultPresetRules(): List<KeywordDictionaryRule> = listOf(
        KeywordDictionaryRule(
            id = "preset_open_settings",
            keyword = "open settings",
            aliases = listOf("app settings", "preferences"),
            matchMode = KeywordMatchMode.WHOLE_WORD,
            targetType = KeywordTargetType.APP_FUNCTION,
            functionType = KeywordAppFunction.OPEN_SETTINGS,
            requiresConfirmation = true
        ),
        KeywordDictionaryRule(
            id = "preset_voice_diagnostics",
            keyword = "voice diagnostics",
            aliases = listOf("open diagnostics", "debug voice"),
            matchMode = KeywordMatchMode.WHOLE_WORD,
            targetType = KeywordTargetType.APP_FUNCTION,
            functionType = KeywordAppFunction.OPEN_VOICE_DIAGNOSTICS,
            requiresConfirmation = true
        ),
        KeywordDictionaryRule(
            id = "preset_open_history",
            keyword = "search history",
            aliases = listOf("open history", "find chats"),
            matchMode = KeywordMatchMode.WHOLE_WORD,
            targetType = KeywordTargetType.APP_FUNCTION,
            functionType = KeywordAppFunction.OPEN_HISTORY,
            requiresConfirmation = true
        ),
        KeywordDictionaryRule(
            id = "preset_new_chat",
            keyword = "start new chat",
            aliases = listOf("new gemini chat", "fresh conversation"),
            matchMode = KeywordMatchMode.WHOLE_WORD,
            targetType = KeywordTargetType.APP_FUNCTION,
            functionType = KeywordAppFunction.START_NEW_CHAT,
            requiresConfirmation = true
        )
    )

    fun rulesToJson(rules: List<KeywordDictionaryRule>): String {
        val array = JSONArray()
        rules.forEach { rule ->
            val obj = JSONObject()
            obj.put("id", rule.id)
            obj.put("keyword", rule.keyword)
            obj.put("aliases", JSONArray(rule.aliases))
            obj.put("matchMode", rule.matchMode.name)
            obj.put("targetType", rule.targetType.name)
            if (rule.targetChatId != null) {
                obj.put("targetChatId", rule.targetChatId)
            }
            if (!rule.targetChatTitle.isNullOrBlank()) {
                obj.put("targetChatTitle", rule.targetChatTitle)
            }
            if (rule.targetTurnId != null && rule.targetTurnId > 0L) {
                obj.put("targetTurnId", rule.targetTurnId)
            }
            obj.put("functionType", rule.functionType.name)
            if (!rule.starterPrompt.isNullOrBlank()) {
                obj.put("starterPrompt", rule.starterPrompt)
            }
            obj.put("requiresConfirmation", rule.requiresConfirmation)
            obj.put("isEnabled", rule.isEnabled)
            obj.put("hitCount", rule.hitCount)
            obj.put("lastTriggeredAtMs", rule.lastTriggeredAtMs)
            obj.put("createdAtMs", rule.createdAtMs)
            obj.put("updatedAtMs", rule.updatedAtMs)
            obj.put("isDeleted", rule.isDeleted)
            array.put(obj)
        }
        return array.toString()
    }

    fun rulesFromJson(rawJson: String?): List<KeywordDictionaryRule> {
        if (rawJson.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(rawJson)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val keyword = obj.optString("keyword", "").trim()
                    if (keyword.isBlank()) continue
                    val aliasesArr = obj.optJSONArray("aliases")
                    val aliases = buildList {
                        if (aliasesArr != null) {
                            for (j in 0 until aliasesArr.length()) {
                                val a = aliasesArr.optString(j, "").trim()
                                if (a.isNotBlank()) add(a)
                            }
                        }
                    }
                    val targetChatId = if (obj.has("targetChatId") && !obj.isNull("targetChatId")) {
                        obj.optLong("targetChatId", -1L).takeIf { it > 0L }
                    } else null
                    val targetTurnId = if (obj.has("targetTurnId") && !obj.isNull("targetTurnId")) {
                        obj.optLong("targetTurnId", -1L).takeIf { it > 0L }
                    } else null
                    val createdAtMs = obj.optLong("createdAtMs", System.currentTimeMillis()).coerceAtLeast(0L)
                    val updatedAtMs = obj.optLong("updatedAtMs", createdAtMs).coerceAtLeast(0L)
                    add(
                        KeywordDictionaryRule(
                            id = obj.optString("id", UUID.randomUUID().toString()).ifBlank { UUID.randomUUID().toString() },
                            keyword = keyword,
                            aliases = aliases,
                            matchMode = KeywordMatchMode.fromName(obj.optString("matchMode")),
                            targetType = KeywordTargetType.fromName(obj.optString("targetType")),
                            targetChatId = targetChatId,
                            targetChatTitle = obj.optString("targetChatTitle", "").takeIf { it.isNotBlank() },
                            targetTurnId = targetTurnId,
                            functionType = KeywordAppFunction.fromName(obj.optString("functionType")),
                            starterPrompt = obj.optString("starterPrompt", "").takeIf { it.isNotBlank() },
                            requiresConfirmation = obj.optBoolean("requiresConfirmation", false),
                            isEnabled = obj.optBoolean("isEnabled", true),
                            hitCount = obj.optInt("hitCount", 0).coerceAtLeast(0),
                            lastTriggeredAtMs = obj.optLong("lastTriggeredAtMs", 0L).coerceAtLeast(0L),
                            createdAtMs = createdAtMs,
                            updatedAtMs = updatedAtMs,
                            isDeleted = obj.optBoolean("isDeleted", false)
                        )
                    )
                }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }
}
