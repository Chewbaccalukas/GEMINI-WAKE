package com.example.voice

import java.util.Locale

sealed interface ModalUtteranceFilterResult {
    data class QualifiedConfirm(
        val matchedCommand: String,
        val hadWakePrefix: Boolean
    ) : ModalUtteranceFilterResult

    data class QualifiedCancel(
        val matchedCommand: String,
        val hadWakePrefix: Boolean
    ) : ModalUtteranceFilterResult

    data class BlockedDuringDictation(
        val rawTranscript: String
    ) : ModalUtteranceFilterResult

    data class RejectedConversational(
        val rawTranscript: String,
        val reason: String
    ) : ModalUtteranceFilterResult

    val isQualified: Boolean
        get() = this is QualifiedConfirm || this is QualifiedCancel
}

/**
 * Isolated Modal Input Gating filter.
 *
 * Ensures transcripts from the active speech stream NEVER trigger modal actions (e.g., Confirm/Cancel)
 * unless explicitly qualified:
 * 1. **Blocked During Dictation**: Any transcript received while [VoiceActivityState.DICTATING] is active
 *    is unconditionally rejected from modal action triggers (`BlockedDuringDictation`).
 * 2. **Wake-Prefixed or Standalone Exact Command**: Outside dictation, the utterance must either:
 *    - Start with an explicit wake-word prefix followed by an exact modal command, OR
 *    - Be an exact standalone modal command (`"confirm"`, `"confirm and save"`, `"cancel"`, `"discard"`, etc.)
 *      with zero trailing conversational text.
 */
object CommandUtteranceFilter {

    val STANDALONE_EXACT_CONFIRM_COMMANDS: Set<String> = setOf(
        "confirm",
        "confirm and save",
        "confirm save",
        "approve",
        "proceed"
    )

    val STANDALONE_EXACT_CANCEL_COMMANDS: Set<String> = setOf(
        "cancel",
        "discard",
        "abort",
        "dismiss",
        "never mind",
        "nevermind"
    )

    val WAKE_PREFIXED_CONFIRM_EXTRAS: Set<String> = setOf(
        "yes",
        "ok",
        "okay",
        "save",
        "confirm it",
        "yes confirm",
        "yes save"
    )

    val WAKE_PREFIXED_CANCEL_EXTRAS: Set<String> = setOf(
        "no",
        "stop",
        "no cancel",
        "cancel it"
    )

    private val BUILT_IN_WAKE_WORDS = listOf(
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

    fun evaluateModalCommand(
        rawTranscript: String,
        voiceActivityState: VoiceActivityState = AudioStateMediator.voiceActivityState.value,
        customWakeWords: Collection<String> = emptyList()
    ): ModalUtteranceFilterResult {
        val trimmed = rawTranscript.trim()
        if (voiceActivityState == VoiceActivityState.DICTATING) {
            return ModalUtteranceFilterResult.BlockedDuringDictation(trimmed)
        }
        if (trimmed.isEmpty()) {
            return ModalUtteranceFilterResult.RejectedConversational(trimmed, "empty_transcript")
        }

        val (hadWakePrefix, strippedRemainder) = extractWakePrefixAndRemainder(trimmed, customWakeWords)
        val normalizedRemainder = normalizeUtterance(strippedRemainder)
        if (normalizedRemainder.isEmpty()) {
            return ModalUtteranceFilterResult.RejectedConversational(trimmed, "empty_after_wake_strip")
        }

        if (hadWakePrefix) {
            if (normalizedRemainder in STANDALONE_EXACT_CONFIRM_COMMANDS ||
                normalizedRemainder in WAKE_PREFIXED_CONFIRM_EXTRAS
            ) {
                return ModalUtteranceFilterResult.QualifiedConfirm(
                    matchedCommand = normalizedRemainder,
                    hadWakePrefix = true
                )
            }
            if (normalizedRemainder in STANDALONE_EXACT_CANCEL_COMMANDS ||
                normalizedRemainder in WAKE_PREFIXED_CANCEL_EXTRAS
            ) {
                return ModalUtteranceFilterResult.QualifiedCancel(
                    matchedCommand = normalizedRemainder,
                    hadWakePrefix = true
                )
            }
            return ModalUtteranceFilterResult.RejectedConversational(
                rawTranscript = trimmed,
                reason = "wake_prefixed_non_modal_utterance"
            )
        }

        if (normalizedRemainder in STANDALONE_EXACT_CONFIRM_COMMANDS) {
            return ModalUtteranceFilterResult.QualifiedConfirm(
                matchedCommand = normalizedRemainder,
                hadWakePrefix = false
            )
        }
        if (normalizedRemainder in STANDALONE_EXACT_CANCEL_COMMANDS) {
            return ModalUtteranceFilterResult.QualifiedCancel(
                matchedCommand = normalizedRemainder,
                hadWakePrefix = false
            )
        }

        return ModalUtteranceFilterResult.RejectedConversational(
            rawTranscript = trimmed,
            reason = "unqualified_conversational_transcript"
        )
    }

    fun isQualifiedModalAction(
        rawTranscript: String,
        voiceActivityState: VoiceActivityState = AudioStateMediator.voiceActivityState.value,
        customWakeWords: Collection<String> = emptyList()
    ): Boolean = evaluateModalCommand(rawTranscript, voiceActivityState, customWakeWords).isQualified

    private fun extractWakePrefixAndRemainder(
        rawTranscript: String,
        customWakeWords: Collection<String>
    ): Pair<Boolean, String> {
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

        var working = rawTranscript.trim()
        var matchedPrefix = false
        for (prefix in allPrefixes) {
            val regex = Regex(
                pattern = "^[\\s,.:;!?\\-]*${Regex.escape(prefix)}(?:\\b|[\\s,.:;!?\\-]+)(.*)$",
                option = RegexOption.IGNORE_CASE
            )
            val match = regex.find(working)
            if (match != null) {
                val remainder = match.groupValues[1].trim()
                if (remainder.isNotEmpty()) {
                    working = remainder
                    matchedPrefix = true
                    break
                }
            }
        }
        return matchedPrefix to working
    }

    internal fun normalizeUtterance(raw: String): String {
        return raw.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
