package com.example.voice

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.Locale
import java.util.UUID

/**
 * Persistent voice bookmark binding a normalized spoken wake phrase to a specific
 * pinned conversation thread and entry turn.
 *
 * [isOrphaned] is marked [@Transient] so only durable binding state is written to
 * `voice_wake_triggers.json`; orphan status is reconciled dynamically against
 * pinned message IDs and Room message records.
 */
@Serializable
data class CustomWakeTriggerEntity(
    val id: String = UUID.randomUUID().toString(),
    val normalizedPhrase: String,
    val targetConversationId: String,
    val targetTurnId: String,
    val label: String,
    val isEnabled: Boolean = true,
    @Transient
    val isOrphaned: Boolean = false
)

/**
 * UI picker representation of an individually pinned message turn inside a conversation.
 */
data class PinnedTurnOption(
    val conversationId: String,
    val conversationTitle: String,
    val turnId: String,
    val turnIndexInChat: Int,
    val sender: String,
    val snippet: String,
    val timestampMs: Long
) {
    val defaultBookmarkLabel: String
        get() {
            val cleanSnippet = snippet.trim().replace(Regex("\\s+"), " ")
            val preview = if (cleanSnippet.length > 36) "${cleanSnippet.take(33)}…" else cleanSnippet
            return if (preview.isNotBlank()) {
                "$conversationTitle • $preview"
            } else {
                "$conversationTitle • Turn #${turnIndexInChat + 1}"
            }
        }
}

enum class TriggerPhraseValidationError {
    EMPTY,
    RESERVED_KEYWORD,
    SINGLE_SYLLABLE,
    DUPLICATE_TRIGGER,
    COLLIDES_WITH_WAKE_WORD,
    COLLIDES_WITH_KEYWORD_RULE
}

data class TriggerPhraseValidationResult(
    val isValid: Boolean,
    val normalizedPhrase: String,
    val syllableCount: Int,
    val errorType: TriggerPhraseValidationError? = null,
    val errorMessage: String? = null,
    val suggestion: String? = null
)

/**
 * 4-step deterministic validation pipeline for custom spoken wake bookmark phrases:
 * 1. Sanitize tokens (`.trim().lowercase().replace(Regex("[^a-z0-9\\s]"), "")` + whitespace collapse)
 * 2. Block reserved system / gate control tokens
 * 3. Enforce `countVowelClusters(phrase) >= 2` to reject single-syllable false positives
 * 4. Block collisions against existing custom triggers, active wake words, and Keyword Dictionary rules
 */
object TriggerPhraseValidator {

    val RESERVED_TOKENS: Set<String> = setOf(
        "cancel",
        "back",
        "confirm",
        "abort",
        "dictate",
        "send",
        "heartbeat",
        "stop",
        "pause"
    )

    private val VOWEL_CLUSTER_REGEX = Regex("[aeiouy]+")
    private val NON_ALNUM_SPACE_REGEX = Regex("[^a-z0-9\\s]")
    private val MULTI_SPACE_REGEX = Regex("\\s+")

    fun sanitizePhrase(raw: String): String {
        return raw.trim()
            .lowercase(Locale.US)
            .replace(NON_ALNUM_SPACE_REGEX, "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    fun countVowelClusters(phrase: String): Int {
        val sanitized = sanitizePhrase(phrase)
        if (sanitized.isBlank()) return 0
        val tokens = sanitized.split(' ').filter { it.isNotBlank() }
        var total = 0
        for (word in tokens) {
            val rawClusters = VOWEL_CLUSTER_REGEX.findAll(word).count()
            if (rawClusters == 0) {
                if (word.any { it.isDigit() }) {
                    total += 1
                }
                continue
            }
            val endsWithSilentE = rawClusters > 1 &&
                word.endsWith("e") &&
                !word.endsWith("ee") &&
                !word.endsWith("ye") &&
                !word.endsWith("oe") &&
                !word.endsWith("ae") &&
                !(word.endsWith("le") && word.length >= 3 && word[word.length - 3] !in "aeiouy")
            val endsWithSilentEs = !endsWithSilentE &&
                rawClusters > 1 &&
                word.endsWith("es") &&
                word.length >= 4 &&
                word[word.length - 3] !in "szxcgaeiouy" &&
                !word.endsWith("shes") &&
                !word.endsWith("ches") &&
                !(word.endsWith("les") && word[word.length - 4] !in "aeiouy")
            total += if (endsWithSilentE || endsWithSilentEs) (rawClusters - 1).coerceAtLeast(1) else rawClusters
        }
        return total
    }

    fun validate(
        rawPhrase: String,
        existingTriggers: List<CustomWakeTriggerEntity> = emptyList(),
        editingTriggerId: String? = null,
        activeWakeWords: Collection<String> = emptyList(),
        activeKeywordRules: Collection<KeywordDictionaryRule> = emptyList()
    ): TriggerPhraseValidationResult {
        // Step 1: Token sanitize
        val normalized = sanitizePhrase(rawPhrase)
        if (normalized.isBlank()) {
            return TriggerPhraseValidationResult(
                isValid = false,
                normalizedPhrase = "",
                syllableCount = 0,
                errorType = TriggerPhraseValidationError.EMPTY,
                errorMessage = "Enter or speak a custom wake phrase.",
                suggestion = "Try a multi-word phrase like \"open deploy notes\"."
            )
        }

        val tokens = normalized.split(' ').filter { it.isNotBlank() }

        // Step 2: Reserved system keyword check
        val reservedHit = tokens.firstOrNull { it in RESERVED_TOKENS }
            ?: normalized.takeIf { it in RESERVED_TOKENS }
        if (reservedHit != null) {
            return TriggerPhraseValidationResult(
                isValid = false,
                normalizedPhrase = normalized,
                syllableCount = countVowelClusters(normalized),
                errorType = TriggerPhraseValidationError.RESERVED_KEYWORD,
                errorMessage = "\"$reservedHit\" is a reserved system voice command.",
                suggestion = "Avoid reserved words (${RESERVED_TOKENS.sorted().joinToString(", ")}) and try \"jump to bookmark\"."
            )
        }

        // Step 3: Syllable count check (countVowelClusters >= 2)
        val syllables = countVowelClusters(normalized)
        if (syllables < 2) {
            return TriggerPhraseValidationResult(
                isValid = false,
                normalizedPhrase = normalized,
                syllableCount = syllables,
                errorType = TriggerPhraseValidationError.SINGLE_SYLLABLE,
                errorMessage = "\"$normalized\" is single-syllable and prone to false triggers.",
                suggestion = "Use at least 2 syllables, e.g., \"open $normalized\" or \"$normalized notes\"."
            )
        }

        // Step 4: Collision checks (existing triggers, active wake words, Keyword Dictionary rules)
        val duplicateTrigger = existingTriggers.firstOrNull { existing ->
            existing.id != editingTriggerId &&
                sanitizePhrase(existing.normalizedPhrase) == normalized
        }
        if (duplicateTrigger != null) {
            return TriggerPhraseValidationResult(
                isValid = false,
                normalizedPhrase = normalized,
                syllableCount = syllables,
                errorType = TriggerPhraseValidationError.DUPLICATE_TRIGGER,
                errorMessage = "Phrase already bound to \"${duplicateTrigger.label}\".",
                suggestion = "Pick a distinct phrase or edit the existing bookmark."
            )
        }

        val collidingWake = activeWakeWords.firstOrNull { wake ->
            sanitizePhrase(wake) == normalized
        }
        if (collidingWake != null) {
            return TriggerPhraseValidationResult(
                isValid = false,
                normalizedPhrase = normalized,
                syllableCount = syllables,
                errorType = TriggerPhraseValidationError.COLLIDES_WITH_WAKE_WORD,
                errorMessage = "Collides with active wake phrase \"$collidingWake\".",
                suggestion = "Add a modifier like \"bookmark $normalized\"."
            )
        }

        val collidingRule = activeKeywordRules.firstOrNull { rule ->
            rule.allTerms().any { term -> sanitizePhrase(term) == normalized }
        }
        if (collidingRule != null) {
            return TriggerPhraseValidationResult(
                isValid = false,
                normalizedPhrase = normalized,
                syllableCount = syllables,
                errorType = TriggerPhraseValidationError.COLLIDES_WITH_KEYWORD_RULE,
                errorMessage = "Collides with Keyword Dictionary rule \"${collidingRule.keyword}\".",
                suggestion = "Choose a phrase that does not match an existing keyword rule."
            )
        }

        return TriggerPhraseValidationResult(
            isValid = true,
            normalizedPhrase = normalized,
            syllableCount = syllables
        )
    }
}

/**
 * Explicit JSON codec persisting ONLY durable fields of [CustomWakeTriggerEntity]
 * (`id`, `normalizedPhrase`, `targetConversationId`, `targetTurnId`, `label`, `isEnabled`)
 * so transient `isOrphaned` state is never written to `voice_wake_triggers.json`.
 */
object CustomWakeTriggerJsonCodec {

    private val jsonFormatter = Json {
        ignoreUnknownKeys = true
        prettyPrint = false
    }

    fun encode(triggers: List<CustomWakeTriggerEntity>): String {
        val array = buildJsonArray {
            triggers.forEach { entity ->
                add(
                    buildJsonObject {
                        put("id", entity.id)
                        put("normalizedPhrase", TriggerPhraseValidator.sanitizePhrase(entity.normalizedPhrase))
                        put("targetConversationId", entity.targetConversationId)
                        put("targetTurnId", entity.targetTurnId)
                        put("label", entity.label)
                        put("isEnabled", entity.isEnabled)
                    }
                )
            }
        }
        return array.toString()
    }

    fun decode(rawJson: String): List<CustomWakeTriggerEntity> {
        val trimmed = rawJson.trim()
        if (trimmed.isBlank()) return emptyList()
        return try {
            val root = jsonFormatter.parseToJsonElement(trimmed)
            val array: JsonArray = root.jsonArray
            buildList {
                for (element in array) {
                    val obj: JsonObject = runCatching { element.jsonObject }.getOrNull() ?: continue
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        .ifBlank { UUID.randomUUID().toString() }
                    val phrase = obj["normalizedPhrase"]?.jsonPrimitive?.contentOrNull
                        ?.let { TriggerPhraseValidator.sanitizePhrase(it) }
                        .orEmpty()
                    val convId = obj["targetConversationId"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val turnId = obj["targetTurnId"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val label = obj["label"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                        .ifBlank { phrase }
                    val isEnabled = obj["isEnabled"]?.jsonPrimitive?.booleanOrNull ?: true
                    if (phrase.isNotBlank() && convId.isNotBlank() && turnId.isNotBlank()) {
                        add(
                            CustomWakeTriggerEntity(
                                id = id,
                                normalizedPhrase = phrase,
                                targetConversationId = convId,
                                targetTurnId = turnId,
                                label = label,
                                isEnabled = isEnabled,
                                isOrphaned = false
                            )
                        )
                    }
                }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }
}
