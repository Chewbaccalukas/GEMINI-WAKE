package com.example.voice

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
        val reason: String,
        val shapeResult: UtteranceShapeResult? = null
    ) : ModalUtteranceFilterResult

    val isQualified: Boolean
        get() = this is QualifiedConfirm || this is QualifiedCancel
}

/**
 * Isolated Modal Input Gating filter backed by [UtteranceShapeFilter].
 *
 * Ensures transcripts from the active speech stream NEVER trigger modal actions (e.g., Confirm/Cancel)
 * unless explicitly qualified:
 * 1. **Blocked During Dictation**: Any transcript received while [VoiceActivityState.DICTATING] is active
 *    is unconditionally rejected from modal action triggers (`BlockedDuringDictation`).
 * 2. **Index-0 Token Qualification via [UtteranceShapeFilter]**: Strips an optional wake-word prefix
 *    (e.g., `"Hey Gemini"`) and requires an explicit affirmative (`confirm`, `yes`, `proceed`, `approve`)
 *    or negative (`cancel`, `abort`, `back`, `discard`, `dismiss`, `nevermind`) token at **token index 0**
 *    within short command bounds, rejecting mid-sentence occurrences (`index >= 1`) as `ConversationalBleed`.
 */
object CommandUtteranceFilter {

    val STANDALONE_EXACT_CONFIRM_COMMANDS: Set<String> = setOf(
        "confirm",
        "confirm and save",
        "confirm save",
        "yes",
        "yes confirm",
        "yes save",
        "approve",
        "proceed"
    )

    val STANDALONE_EXACT_CANCEL_COMMANDS: Set<String> = setOf(
        "cancel",
        "cancel it",
        "discard",
        "abort",
        "dismiss",
        "back",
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

        val shapeEval = UtteranceShapeFilter.evaluateModalUtterance(
            rawTranscript = trimmed,
            isFinal = true,
            voiceActivityState = voiceActivityState,
            customWakeWords = customWakeWords
        )

        if (shapeEval.isQualified) {
            return when (shapeEval.intent) {
                GateControlIntentType.CONFIRM -> ModalUtteranceFilterResult.QualifiedConfirm(
                    matchedCommand = shapeEval.normalizedCommand,
                    hadWakePrefix = shapeEval.hadWakePrefix
                )
                GateControlIntentType.CANCEL -> ModalUtteranceFilterResult.QualifiedCancel(
                    matchedCommand = shapeEval.normalizedCommand,
                    hadWakePrefix = shapeEval.hadWakePrefix
                )
                GateControlIntentType.NONE -> ModalUtteranceFilterResult.RejectedConversational(
                    rawTranscript = trimmed,
                    reason = "unqualified_conversational_transcript",
                    shapeResult = shapeEval.shapeResult
                )
            }
        }

        // Preserve wake-prefixed short confirmations like "Hey Gemini, ok" / "Hey Gemini, stop"
        if (shapeEval.hadWakePrefix) {
            val normalizedRemainder = shapeEval.normalizedCommand
            if (normalizedRemainder in WAKE_PREFIXED_CONFIRM_EXTRAS) {
                return ModalUtteranceFilterResult.QualifiedConfirm(
                    matchedCommand = normalizedRemainder,
                    hadWakePrefix = true
                )
            }
            if (normalizedRemainder in WAKE_PREFIXED_CANCEL_EXTRAS) {
                return ModalUtteranceFilterResult.QualifiedCancel(
                    matchedCommand = normalizedRemainder,
                    hadWakePrefix = true
                )
            }
        }

        val reason = when (shapeEval.shapeResult) {
            is UtteranceShapeResult.ConversationalBleed -> "conversational_bleed_rejected"
            is UtteranceShapeResult.KeywordNotFound -> "unqualified_conversational_transcript"
            else -> "unqualified_modal_utterance"
        }
        return ModalUtteranceFilterResult.RejectedConversational(
            rawTranscript = trimmed,
            reason = reason,
            shapeResult = shapeEval.shapeResult
        )
    }

    fun isQualifiedModalAction(
        rawTranscript: String,
        voiceActivityState: VoiceActivityState = AudioStateMediator.voiceActivityState.value,
        customWakeWords: Collection<String> = emptyList()
    ): Boolean = evaluateModalCommand(rawTranscript, voiceActivityState, customWakeWords).isQualified
}
