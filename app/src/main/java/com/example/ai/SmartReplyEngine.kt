package com.example.ai

import android.util.Log
import com.example.data.model.ChatMessage
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.util.Collections

/**
 * Semantic category for a context-aware Smart Chip quick reply, used to pair each
 * suggestion with an intuitive Material 3 icon.
 */
enum class SmartChipCategory {
    FOLLOW_UP,
    CLARIFY,
    SUMMARIZE,
    ACTION,
    CODE,
    CREATIVE;

    companion object {
        fun fromWireValue(raw: String?): SmartChipCategory {
            val normalized = raw?.trim()?.uppercase().orEmpty()
            return entries.firstOrNull { it.name == normalized } ?: FOLLOW_UP
        }
    }
}

/**
 * Represents a single context-aware quick reply suggestion rendered in [com.example.ui.components.SmartChipsRow].
 *
 * @property id Stable identifier within the current suggestion batch.
 * @property label Concise 2-5 word chip label shown in the horizontal scrollable strip.
 * @property promptText Full conversational prompt dispatched when the user taps the chip.
 * @property category Semantic category driving leading iconography.
 */
data class SmartReplyChip(
    val id: String,
    val label: String,
    val promptText: String,
    val category: SmartChipCategory = SmartChipCategory.FOLLOW_UP
)

/**
 * Sealed UI state representing the lifecycle of context-aware Smart Chips above the ChatInputBar.
 */
sealed interface SmartReplyUiState {
    data object Idle : SmartReplyUiState
    data class Loading(val contextFingerprint: String) : SmartReplyUiState
    data class Success(
        val chips: List<SmartReplyChip>,
        val contextFingerprint: String
    ) : SmartReplyUiState
    data class Error(
        val message: String,
        val contextFingerprint: String
    ) : SmartReplyUiState
}

/**
 * Generates context-aware quick reply suggestions ('Smart Chips') based on the last few messages
 * in the active conversation using Firebase AI Logic (`gemini-3.5-flash-lite`) with structured JSON output.
 */
class SmartReplyEngine(
    private val inferenceOverride: (suspend (List<ChatMessage>) -> List<SmartReplyChip>)? = null
) {

    private val cacheLock = Any()
    private val suggestionCache: MutableMap<String, List<SmartReplyChip>> =
        Collections.synchronizedMap(
            object : LinkedHashMap<String, List<SmartReplyChip>>(24, 0.75f, true) {
                override fun removeEldestEntry(
                    eldest: MutableMap.MutableEntry<String, List<SmartReplyChip>>?
                ): Boolean = size > MAX_CACHE_ENTRIES
            }
        )

    private val structuredModel by lazy {
        val chipItemSchema = Schema.obj(
            properties = mapOf(
                "label" to Schema.string(
                    description = "Short 2 to 5 word button label (max 34 characters) without quotes."
                ),
                "promptText" to Schema.string(
                    description = "Natural, specific quick-reply message from the user's perspective ready to send."
                ),
                "category" to Schema.enumeration(
                    values = SmartChipCategory.entries.map { it.name },
                    description = "Best matching category for the quick reply."
                )
            )
        )
        val rootSchema = Schema.obj(
            properties = mapOf(
                "suggestions" to Schema.array(
                    items = chipItemSchema,
                    description = "4 distinct, context-aware quick reply chips grounded in the last few messages."
                )
            )
        )
        val config = generationConfig {
            responseMimeType = "application/json"
            responseSchema = rootSchema
            temperature = 0.4f
        }
        Firebase.ai.generativeModel(
            modelName = GeminiRepository.MODEL_LOW_LATENCY,
            generationConfig = config,
            systemInstruction = content {
                text(SYSTEM_INSTRUCTION)
            }
        )
    }

    fun getCachedChips(fingerprint: String): List<SmartReplyChip>? {
        if (fingerprint.isBlank()) return null
        return synchronized(cacheLock) {
            suggestionCache[fingerprint]
        }
    }

    fun clearCache() {
        synchronized(cacheLock) {
            suggestionCache.clear()
        }
    }

    /**
     * Generates 3–5 context-aware quick reply chips from the recent messages of [chatId].
     */
    suspend fun generateSmartReplies(
        chatId: Long,
        messages: List<ChatMessage>,
        maxRecentMessages: Int = DEFAULT_CONTEXT_WINDOW_SIZE,
        forceRefresh: Boolean = false
    ): SmartReplyUiState = withContext(Dispatchers.IO) {
        val window = extractRecentConversationWindow(
            messages = messages,
            chatId = chatId,
            maxMessages = maxRecentMessages
        )
        if (window.isEmpty()) {
            return@withContext SmartReplyUiState.Idle
        }

        val fingerprint = computeContextFingerprint(chatId, window)
        if (!forceRefresh) {
            val cached = getCachedChips(fingerprint)
            if (!cached.isNullOrEmpty()) {
                return@withContext SmartReplyUiState.Success(
                    chips = cached,
                    contextFingerprint = fingerprint
                )
            }
        }

        try {
            val overrideFn = inferenceOverride ?: testInferenceOverride
            val chips = if (overrideFn != null) {
                withTimeout(INFERENCE_TIMEOUT_MS) {
                    sanitizeAndDeduplicateChips(overrideFn(window), fingerprint)
                }
            } else if (com.example.util.AppSettingsManager.isOfflineProcessingMode()) {
                OfflineLocalGeminiEngine.generateSmartReplies(
                    recentWindow = window,
                    fingerprint = fingerprint
                )
            } else {
                val prompt = buildConversationContextPrompt(window)
                val response = withTimeout(INFERENCE_TIMEOUT_MS) {
                    structuredModel.generateContent(prompt)
                }
                val rawJson = response.text?.trim()
                if (rawJson.isNullOrBlank()) {
                    return@withContext SmartReplyUiState.Error(
                        message = "Model returned empty smart reply suggestions.",
                        contextFingerprint = fingerprint
                    )
                }
                parseStructuredSmartRepliesJson(rawJson, fingerprint)
            }

            if (chips.isEmpty()) {
                SmartReplyUiState.Error(
                    message = "No valid quick replies were generated.",
                    contextFingerprint = fingerprint
                )
            } else {
                synchronized(cacheLock) {
                    suggestionCache[fingerprint] = chips
                }
                SmartReplyUiState.Success(
                    chips = chips,
                    contextFingerprint = fingerprint
                )
            }
        } catch (ce: TimeoutCancellationException) {
            Log.e(TAG, "Smart reply generation timed out for chatId=$chatId", ce)
            SmartReplyUiState.Error(
                message = "Smart reply generation timed out. Tap Retry to refresh.",
                contextFingerprint = fingerprint
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "Smart reply generation failed for chatId=$chatId", e)
            SmartReplyUiState.Error(
                message = e.localizedMessage?.takeIf { it.isNotBlank() }
                    ?: "Unable to load smart replies.",
                contextFingerprint = fingerprint
            )
        }
    }

    companion object {
        private const val TAG = "SmartReplyEngine"
        const val DEFAULT_CONTEXT_WINDOW_SIZE = 6
        private const val MAX_CACHE_ENTRIES = 24
        private const val MAX_CHIPS = 5
        private const val MAX_LABEL_CHARS = 36
        private const val MAX_TURN_SNIPPET_CHARS = 420
        private const val INFERENCE_TIMEOUT_MS = 60_000L

        private const val SYSTEM_INSTRUCTION =
            "You generate 4 concise, context-aware quick reply suggestions ('Smart Chips') for the user " +
                "in a mobile chat conversation with Gemi. Every suggestion must be written from the user's " +
                "first-person perspective as their next reply or follow-up question based directly on the " +
                "last few messages. Keep each 'label' scannable (2 to 5 words, max 34 characters, no quotes " +
                "or emojis) and make 'promptText' a clear, actionable sentence ready to send."

        @Volatile
        var testInferenceOverride: (suspend (List<ChatMessage>) -> List<SmartReplyChip>)? = null

        /**
         * Filters to valid, non-deleted messages belonging to [chatId] (when `chatId > 0`) that
         * carry sanitized text content, returning the last [maxMessages] turns in chronological order.
         */
        fun extractRecentConversationWindow(
            messages: List<ChatMessage>,
            chatId: Long = 0L,
            maxMessages: Int = DEFAULT_CONTEXT_WINDOW_SIZE
        ): List<ChatMessage> {
            if (messages.isEmpty() || maxMessages <= 0) return emptyList()
            val valid = messages.filter { msg ->
                !msg.isDeleted &&
                    (chatId <= 0L || msg.chatId == chatId) &&
                    msg.sanitizedTextContent.isNotBlank()
            }
            if (valid.isEmpty()) return emptyList()
            return valid.takeLast(maxMessages)
        }

        /**
         * Builds a deterministic fingerprint for the active conversation tail so identical
         * message states reuse cached Smart Chips immediately without redundant network calls.
         */
        fun computeContextFingerprint(
            chatId: Long,
            recentWindow: List<ChatMessage>
        ): String {
            if (recentWindow.isEmpty()) return ""
            val last = recentWindow.last()
            val contentHash = recentWindow.fold(17) { acc, msg ->
                31 * acc + msg.sender.lowercase().hashCode() + msg.sanitizedTextContent.hashCode()
            }
            return "$chatId:${recentWindow.size}:${last.id}:${last.updatedAt}:$contentHash"
        }

        /**
         * Formats the last few turns into a compact multi-turn transcript prompt for Gemini.
         */
        fun buildConversationContextPrompt(recentWindow: List<ChatMessage>): String {
            val transcript = recentWindow.joinToString("\n") { msg ->
                val speaker = if (msg.sender.equals("user", ignoreCase = true)) "User" else "Assistant"
                val snippet = msg.sanitizedTextContent
                    .replace(Regex("\\s+"), " ")
                    .trim()
                    .take(MAX_TURN_SNIPPET_CHARS)
                "$speaker: $snippet"
            }
            return buildString {
                appendLine("Based on the last ${recentWindow.size} message(s) in this conversation, suggest 4 distinct, helpful quick replies the User might send next:")
                appendLine()
                append(transcript)
            }
        }

        /**
         * Parses the guaranteed raw JSON string from Firebase AI Logic (`responseSchema`) directly
         * via [JSONObject] and normalizes the resulting chips.
         */
        fun parseStructuredSmartRepliesJson(
            jsonString: String,
            fingerprint: String
        ): List<SmartReplyChip> {
            val root = JSONObject(jsonString)
            val array = root.optJSONArray("suggestions") ?: return emptyList()
            val rawList = ArrayList<SmartReplyChip>(array.length())
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val label = item.optString("label", "").trim()
                val promptText = item.optString("promptText", "").trim()
                val category = SmartChipCategory.fromWireValue(item.optString("category"))
                rawList.add(
                    SmartReplyChip(
                        id = "${fingerprint}_$i",
                        label = label,
                        promptText = promptText,
                        category = category
                    )
                )
            }
            return sanitizeAndDeduplicateChips(rawList, fingerprint)
        }

        fun sanitizeAndDeduplicateChips(
            candidates: List<SmartReplyChip>,
            fingerprint: String
        ): List<SmartReplyChip> {
            val seenLabels = HashSet<String>()
            val result = ArrayList<SmartReplyChip>(MAX_CHIPS)
            for ((index, candidate) in candidates.withIndex()) {
                val cleanPrompt = candidate.promptText
                    .replace(Regex("[\\r\\n]+"), " ")
                    .trim()
                    .trim('"', '\'')
                val rawLabel = candidate.label
                    .replace(Regex("[\\r\\n\"'`]+"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                val effectivePrompt = cleanPrompt.ifBlank { rawLabel }
                if (effectivePrompt.isBlank()) continue

                val effectiveLabel = rawLabel.ifBlank {
                    effectivePrompt.split(Regex("\\s+")).take(4).joinToString(" ")
                }.let { lbl ->
                    if (lbl.length > MAX_LABEL_CHARS) {
                        lbl.take(MAX_LABEL_CHARS - 1).trimEnd() + "…"
                    } else {
                        lbl
                    }
                }

                val dedupeKey = effectiveLabel.lowercase()
                if (seenLabels.add(dedupeKey)) {
                    result.add(
                        SmartReplyChip(
                            id = candidate.id.ifBlank { "${fingerprint}_$index" },
                            label = effectiveLabel,
                            promptText = effectivePrompt,
                            category = candidate.category
                        )
                    )
                }
                if (result.size >= MAX_CHIPS) break
            }
            return result
        }
    }
}
