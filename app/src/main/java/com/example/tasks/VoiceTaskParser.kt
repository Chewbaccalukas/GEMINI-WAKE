package com.example.tasks

import android.content.Context
import android.util.Log
import com.example.util.ChatPriorityLevel
import com.example.util.NetworkStatusTracker
import com.example.voice.BatterySaverMonitorWorker
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

data class ParsedTaskResult(
    val title: String,
    val due: String? = null,
    val priority: String = "NORMAL",
    val usedGeminiRefinement: Boolean = false
)

object VoiceTaskParser {

    private const val TAG = "VoiceTaskParser"
    private const val MODEL_NAME = "gemini-3.8-flash"
    private const val GEMINI_REFINEMENT_TIMEOUT_MS = 30_000L
    private const val MAX_ACTIONABLE_TITLE_LENGTH = 110

    private val URGENT_OR_ACTION_CUE_REGEX = Regex(
        pattern = """(?i)(\[(urgent|high|critical|task|action)\b\]|\b(urgent|high priority|critical|asap|action item|action required|follow up|todo|to-do|deadline)\b|\b(remember to|don't forget to|make sure to|need to|must)\b\s+\w+)"""
    )

    private val PREFIX_CLEANUP_REGEX = Regex(
        pattern = """(?i)^\s*(\[(urgent|high|critical|task|action)\]\s*|((urgent|high priority|critical|important|action item|action required|todo|to-do)\s*[:\-–]\s*))"""
    )

    private val ISO_DATE_REGEX = Regex("""\b(\d{4}-\d{2}-\d{2})\b""")
    private val IN_DAYS_REGEX = Regex("""(?i)\bin\s+(\d{1,2})\s+days?\b""")

    private val TRIVIAL_ACKNOWLEDGMENTS = setOf(
        "ok", "okay", "k", "kk", "thanks", "thank you", "thx", "got it",
        "sounds good", "yes", "no", "yep", "nope", "sure", "hi", "hello", "hey", "cool"
    )

    private val taskRefinementSchema by lazy {
        Schema.obj(
            properties = mapOf(
                "title" to Schema.string(description = "Concise actionable task title under 80 characters starting with a verb when possible"),
                "priority" to Schema.enumeration(
                    values = listOf("URGENT", "HIGH", "NORMAL"),
                    description = "Task urgency classification"
                ),
                "dueDateIso" to Schema.string(
                    description = "Optional YYYY-MM-DD due date if explicitly or implicitly scheduled, otherwise empty string",
                    nullable = true
                )
            ),
            optionalProperties = listOf("dueDateIso")
        )
    }

    private val geminiRefinementModel by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_NAME,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = taskRefinementSchema
            }
        )
    }

    @Volatile
    private var geminiRefinerOverrideForTest: (suspend (String, ParsedTaskResult) -> ParsedTaskResult?)? = null

    fun configureGeminiRefinerForTest(
        override: (suspend (String, ParsedTaskResult) -> ParsedTaskResult?)? = null
    ) {
        geminiRefinerOverrideForTest = override
    }

    fun resetForTest() {
        geminiRefinerOverrideForTest = null
    }

    fun isTrivialNonActionableMessage(rawText: String): Boolean {
        val normalized = rawText.trim().lowercase(Locale.ROOT)
            .replace(Regex("""[.!?,:;]+$"""), "")
            .trim()
        if (normalized.length < 4) return true
        return normalized in TRIVIAL_ACKNOWLEDGMENTS
    }

    fun detectUrgentOrActionCue(rawText: String): Boolean {
        val clean = rawText.trim()
        if (clean.isEmpty() || isTrivialNonActionableMessage(clean)) return false
        return URGENT_OR_ACTION_CUE_REGEX.containsMatchIn(clean)
    }

    fun parseSpokenInput(spokenText: String): ParsedTaskResult {
        val clean = spokenText.trim()
        if (clean.isEmpty()) {
            return ParsedTaskResult(title = "New Task")
        }

        val lower = clean.lowercase(Locale.ROOT)
        val priority = when {
            lower.contains("urgent") || lower.contains("critical") || lower.contains("asap") -> "HIGH"
            lower.contains("high priority") || lower.contains("important") -> "HIGH"
            else -> "NORMAL"
        }

        val dueDate = extractDueDateIso(clean)

        var title = clean
            .replace(Regex("(?i)\\b(high priority|urgent|important|tomorrow|today|next week)\\b"), "")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (title.isEmpty()) {
            title = clean
        }

        return ParsedTaskResult(
            title = title,
            due = dueDate,
            priority = priority
        )
    }

    fun parsePrioritizedChatMessage(
        messageText: String,
        chatPriority: ChatPriorityLevel = ChatPriorityLevel.NORMAL,
        isPinned: Boolean = false
    ): ParsedTaskResult {
        val clean = messageText.trim()
        if (clean.isEmpty()) {
            return ParsedTaskResult(title = "Follow up on prioritized chat")
        }

        val lower = clean.lowercase(Locale.ROOT)
        val priority = when {
            chatPriority == ChatPriorityLevel.CRITICAL ||
                lower.contains("urgent") ||
                lower.contains("[urgent]") ||
                lower.contains("critical") ||
                lower.contains("asap") -> "URGENT"
            chatPriority == ChatPriorityLevel.HIGH ||
                isPinned ||
                lower.contains("high priority") ||
                lower.contains("important") ||
                lower.contains("[high]") -> "HIGH"
            else -> "NORMAL"
        }

        val dueDate = extractDueDateIso(clean)
        val extractedTitle = extractCleanActionableTitle(clean)

        return ParsedTaskResult(
            title = extractedTitle,
            due = dueDate,
            priority = priority,
            usedGeminiRefinement = false
        )
    }

    fun shouldAttemptGeminiRefinement(
        rawText: String,
        localParsed: ParsedTaskResult
    ): Boolean {
        val trimmed = rawText.trim()
        if (trimmed.isBlank()) return false
        val lineCount = trimmed.count { it == '\n' } + 1
        val sentenceBreaks = Regex("""[.!?]\s+""").findAll(trimmed).count()
        return trimmed.length >= 90 ||
            lineCount >= 2 ||
            sentenceBreaks >= 2 ||
            localParsed.title.length >= 75
    }

    suspend fun refineWithGeminiIfEligible(
        context: Context?,
        rawText: String,
        fallback: ParsedTaskResult,
        geminiRefinementEnabled: Boolean = true,
        isOnlineOverride: Boolean? = null,
        isLowPowerBlockedOverride: Boolean? = null
    ): ParsedTaskResult {
        if (!geminiRefinementEnabled || !shouldAttemptGeminiRefinement(rawText, fallback)) {
            return fallback
        }

        val testHook = geminiRefinerOverrideForTest
        if (testHook != null) {
            return try {
                withTimeout(GEMINI_REFINEMENT_TIMEOUT_MS) {
                    testHook(rawText, fallback)?.let { refined ->
                        refined.copy(
                            title = refined.title.trim().ifBlank { fallback.title }.take(MAX_ACTIONABLE_TITLE_LENGTH),
                            priority = normalizePriority(refined.priority, fallback.priority),
                            due = refined.due?.takeIf { ISO_DATE_REGEX.matches(it) } ?: fallback.due,
                            usedGeminiRefinement = true
                        )
                    } ?: fallback
                }
            } catch (e: CancellationException) {
                if (e !is TimeoutCancellationException) throw e
                fallback
            } catch (e: Exception) {
                Log.w(TAG, "Gemini task refiner test hook failed, using deterministic parse", e)
                fallback
            }
        }

        val isOnline = isOnlineOverride ?: runCatching {
            context?.let { NetworkStatusTracker.resolveCurrentState(it).isConnected } ?: false
        }.getOrDefault(false)
        if (!isOnline) return fallback

        val lowPowerBlocked = isLowPowerBlockedOverride ?: runCatching {
            context?.let { BatterySaverMonitorWorker.isLowBatterySyncBlocked(it) } ?: false
        }.getOrDefault(false)
        if (lowPowerBlocked) return fallback

        return try {
            val prompt = buildString {
                appendLine("Distill this prioritized chat message into one concise, actionable Google Task.")
                appendLine("Preserve concrete nouns, targets, and deadlines. Return valid JSON matching the schema.")
                appendLine("Detected fallback priority: ${fallback.priority}")
                appendLine("Message:")
                append(rawText.trim().take(1200))
            }
            val response = withTimeout(GEMINI_REFINEMENT_TIMEOUT_MS) {
                geminiRefinementModel.generateContent(prompt)
            }
            val rawJson = response.text ?: return fallback
            parseRefinedGeminiJson(rawJson, fallback)
        } catch (e: TimeoutCancellationException) {
            Log.w(TAG, "Gemini task refinement timed out; falling back to local VoiceTaskParser", e)
            fallback
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Gemini task refinement failed; falling back to local VoiceTaskParser", e)
            fallback
        }
    }

    internal fun parseRefinedGeminiJson(jsonString: String, fallback: ParsedTaskResult): ParsedTaskResult {
        val json = JSONObject(jsonString)
        val rawTitle = json.optString("title", "").trim()
        val rawPriority = json.optString("priority", fallback.priority)
        val rawDue = json.optString("dueDateIso", "").trim()
        val resolvedDue = ISO_DATE_REGEX.find(rawDue)?.groupValues?.getOrNull(1) ?: fallback.due
        return ParsedTaskResult(
            title = rawTitle.ifBlank { fallback.title }.take(MAX_ACTIONABLE_TITLE_LENGTH),
            due = resolvedDue,
            priority = normalizePriority(rawPriority, fallback.priority),
            usedGeminiRefinement = rawTitle.isNotBlank()
        )
    }

    private fun normalizePriority(raw: String?, fallback: String): String {
        return when (raw?.trim()?.uppercase(Locale.ROOT)) {
            "URGENT" -> "URGENT"
            "HIGH" -> "HIGH"
            "NORMAL" -> "NORMAL"
            else -> fallback
        }
    }

    private fun extractDueDateIso(clean: String): String? {
        val explicitIso = ISO_DATE_REGEX.find(clean)?.groupValues?.getOrNull(1)
        if (!explicitIso.isNullOrBlank()) return explicitIso

        val lower = clean.lowercase(Locale.ROOT)
        val calendar = Calendar.getInstance()
        val daysMatch = IN_DAYS_REGEX.find(lower)
        when {
            lower.contains("tomorrow") -> {
                calendar.add(Calendar.DAY_OF_YEAR, 1)
                return formatCalendarIso(calendar)
            }
            lower.contains("today") -> {
                return formatCalendarIso(calendar)
            }
            lower.contains("next week") -> {
                calendar.add(Calendar.WEEK_OF_YEAR, 1)
                return formatCalendarIso(calendar)
            }
            daysMatch != null -> {
                val offsetDays = daysMatch.groupValues[1].toIntOrNull()?.coerceIn(1, 30) ?: return null
                calendar.add(Calendar.DAY_OF_YEAR, offsetDays)
                return formatCalendarIso(calendar)
            }
        }
        return null
    }

    private fun formatCalendarIso(calendar: Calendar): String {
        return String.format(
            Locale.ROOT,
            "%04d-%02d-%02d",
            calendar.get(Calendar.YEAR),
            calendar.get(Calendar.MONTH) + 1,
            calendar.get(Calendar.DAY_OF_MONTH)
        )
    }

    private fun extractCleanActionableTitle(clean: String): String {
        val firstNonBlankLine = clean.lineSequence()
            .map { it.trim().removePrefix("- ").removePrefix("* ").removePrefix("• ").trim() }
            .firstOrNull { it.isNotBlank() }
            ?: clean

        var stripped = firstNonBlankLine
            .replace(PREFIX_CLEANUP_REGEX, "")
            .replace(Regex("""\*\*(.*?)\*\*"""), "$1")
            .replace(Regex("""`([^`]*)`"""), "$1")
            .replace(Regex("""(?i)\b(high priority|urgent|critical|asap)\b\s*[:\-–]?\s*"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .trimStart(':', '-', '–', ' ')

        // Take first sentence/clause if excessively long
        val sentenceSplit = stripped.split(Regex("""(?<=[.!?])\s+"""))
        if (sentenceSplit.isNotEmpty() && sentenceSplit.first().length >= 12) {
            stripped = sentenceSplit.first().trimEnd('.')
        }

        if (stripped.isBlank()) {
            stripped = firstNonBlankLine
        }

        if (stripped.length > MAX_ACTIONABLE_TITLE_LENGTH) {
            stripped = stripped.take(MAX_ACTIONABLE_TITLE_LENGTH - 1).trimEnd() + "…"
        }

        return stripped.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
        }
    }
}
