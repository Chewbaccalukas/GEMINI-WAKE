package com.example.ai

import android.content.Context
import com.example.data.model.ChatMessage
import com.example.util.AppSettingsManager
import com.example.util.GeminiModelTier
import com.example.voice.CustomDictationManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.util.Locale
import kotlin.math.abs

/**
 * Deterministic on-device processor invoked whenever the user switches Gemini Processing Mode
 * to [com.example.util.GeminiProcessingMode.OFFLINE]. Guarantees zero outbound network or Firebase
 * calls while delivering responsive local conversation recall, arithmetic evaluation, summaries,
 * and Smart Reply chips grounded in local chat history and trained dictation vocabulary.
 */
object OfflineLocalGeminiEngine {

    private val STOP_WORDS = setOf(
        "the", "and", "for", "with", "that", "this", "from", "what", "when", "where",
        "which", "who", "whom", "whose", "will", "would", "should", "could", "have",
        "has", "had", "are", "was", "were", "been", "being", "about", "into", "your",
        "you", "can", "please", "just", "than", "then", "also", "very", "much", "more"
    )

    fun streamLocalResponse(
        context: Context? = null,
        systemInstruction: String,
        history: List<ChatMessage>,
        userPrompt: String,
        attachmentMimeType: String? = null,
        activeModelTier: GeminiModelTier = AppSettingsManager.getGeminiModelTier(context)
    ): Flow<String> = flow {
        val reply = buildLocalResponse(
            context = context,
            systemInstruction = systemInstruction,
            history = history,
            userPrompt = userPrompt,
            attachmentMimeType = attachmentMimeType,
            activeModelTier = activeModelTier
        )
        val tokens = reply.split(Regex("(?<=\\s)"))
        val chunkBuilder = StringBuilder()
        var wordsInChunk = 0
        for (token in tokens) {
            chunkBuilder.append(token)
            wordsInChunk++
            if (wordsInChunk >= 4) {
                emit(chunkBuilder.toString())
                chunkBuilder.setLength(0)
                wordsInChunk = 0
            }
        }
        if (chunkBuilder.isNotEmpty()) {
            emit(chunkBuilder.toString())
        }
    }.flowOn(Dispatchers.IO)

    fun buildLocalResponse(
        context: Context? = null,
        systemInstruction: String,
        history: List<ChatMessage>,
        userPrompt: String,
        attachmentMimeType: String? = null,
        activeModelTier: GeminiModelTier = AppSettingsManager.getGeminiModelTier(context)
    ): String {
        val cleanPrompt = userPrompt.trim()
        val lowerPrompt = cleanPrompt.lowercase(Locale.US)
        val validHistory = history.filter { !it.isDeleted && it.sanitizedTextContent.isNotBlank() }

        val customVocabMatches = if (context != null && cleanPrompt.isNotBlank()) {
            CustomDictationManager.words.value
                .filter { w ->
                    lowerPrompt.contains(w.wordOrPhrase.lowercase(Locale.US)) ||
                        w.phoneticAliases.any { alias -> lowerPrompt.contains(alias.lowercase(Locale.US)) }
                }
                .map { it.wordOrPhrase }
        } else {
            emptyList()
        }

        val mathEvaluation = evaluateSimpleArithmeticOrPercent(cleanPrompt)
        if (mathEvaluation != null) {
            return buildString {
                appendLine("**[Offline On-Device Mode · ${activeModelTier.shortBadge}]**")
                appendLine()
                appendLine("Calculated locally: **$mathEvaluation**")
                if (validHistory.isNotEmpty()) {
                    appendLine()
                    append("Recent thread turns remain preserved locally (${validHistory.size} messages).")
                }
            }.trim()
        }

        val extractedDocResponse = buildOfflineDocumentAnalysisResponse(cleanPrompt, activeModelTier)
        if (extractedDocResponse != null) {
            return extractedDocResponse
        }

        if (!attachmentMimeType.isNullOrBlank()) {
            return buildString {
                appendLine("**[Offline On-Device Mode · ${activeModelTier.shortBadge}]**")
                appendLine()
                appendLine(
                    "Attachment (`$attachmentMimeType`) saved offline in app-private storage. Cloud multimodal inspection is paused while Offline Mode is active."
                )
                if (cleanPrompt.isNotBlank()) {
                    appendLine()
                    appendLine("Logged your note: \"${cleanPrompt.take(240)}\"")
                }
                append("Switch the quick-access toggle to **Online** whenever you want cloud Gemini to analyze binary/scanned media.")
            }.trim()
        }

        val wantsSummary = lowerPrompt.contains("summarize") ||
            lowerPrompt.contains("summary") ||
            lowerPrompt.contains("recap") ||
            lowerPrompt.contains("tl;dr") ||
            lowerPrompt.contains("overview")

        if (wantsSummary) {
            return buildLocalSummaryResponse(validHistory, activeModelTier)
        }

        val matchedHistory = findRelevantHistoryTurns(cleanPrompt, validHistory)

        return buildString {
            appendLine("**[Offline On-Device Mode · ${activeModelTier.shortBadge}]**")
            appendLine()
            if (matchedHistory.isNotEmpty()) {
                appendLine("Found ${matchedHistory.size} relevant local message(s) in this thread:")
                matchedHistory.forEach { msg ->
                    val speaker = if (msg.sender.equals("user", ignoreCase = true)) "You" else "Gemi"
                    appendLine("• **$speaker:** ${msg.sanitizedTextContent.replace('\n', ' ').take(180)}")
                }
            } else {
                appendLine("Processed your request locally with zero outbound network calls.")
                if (cleanPrompt.isNotBlank()) {
                    appendLine("• **Prompt captured:** \"${cleanPrompt.take(200)}\"")
                }
                if (validHistory.isNotEmpty()) {
                    val lastTurn = validHistory.last()
                    val speaker = if (lastTurn.sender.equals("user", ignoreCase = true)) "You" else "Gemi"
                    appendLine(
                        "• **Latest local context ($speaker):** ${lastTurn.sanitizedTextContent.replace('\n', ' ').take(160)}"
                    )
                }
            }

            if (customVocabMatches.isNotEmpty()) {
                appendLine("• **Matched custom dictation terms:** ${customVocabMatches.joinToString(", ")}")
            }

            val roleHint = systemInstruction.lineSequence()
                .firstOrNull { it.isNotBlank() }
                ?.trim()
                ?.take(100)
            if (!roleHint.isNullOrBlank()) {
                appendLine("• **Active profile context:** $roleHint")
            }

            appendLine()
            append("Tap **Online** in the Home bar or Settings at any time to resume live cloud Gemini & web tools.")
        }.trim()
    }

    fun generateSmartReplies(
        recentWindow: List<ChatMessage>,
        fingerprint: String
    ): List<SmartReplyChip> {
        val lastMessage = recentWindow.lastOrNull()?.sanitizedTextContent.orEmpty()
        val lastLower = lastMessage.lowercase(Locale.US)
        val candidates = mutableListOf<SmartReplyChip>()

        if (recentWindow.size >= 2) {
            candidates.add(
                SmartReplyChip(
                    id = "${fingerprint}_offline_0",
                    label = "Summarize thread",
                    promptText = "Summarize our local conversation so far into key takeaways.",
                    category = SmartChipCategory.SUMMARIZE
                )
            )
        }

        if (lastLower.contains("code") || lastLower.contains("kotlin") || lastLower.contains("error") || lastLower.contains("bug")) {
            candidates.add(
                SmartReplyChip(
                    id = "${fingerprint}_offline_1",
                    label = "List action steps",
                    promptText = "List the next debugging action steps from our thread.",
                    category = SmartChipCategory.CODE
                )
            )
        } else {
            candidates.add(
                SmartReplyChip(
                    id = "${fingerprint}_offline_1",
                    label = "Find earlier notes",
                    promptText = "Recap any key details mentioned earlier in this chat.",
                    category = SmartChipCategory.CLARIFY
                )
            )
        }

        candidates.add(
            SmartReplyChip(
                id = "${fingerprint}_offline_2",
                label = "Next checklist item",
                promptText = "Turn the latest note into a short action checklist.",
                category = SmartChipCategory.ACTION
            )
        )

        candidates.add(
            SmartReplyChip(
                id = "${fingerprint}_offline_3",
                label = "Draft quick note",
                promptText = "Draft a concise follow-up note based on my last message.",
                category = SmartChipCategory.CREATIVE
            )
        )

        return SmartReplyEngine.sanitizeAndDeduplicateChips(candidates, fingerprint)
    }

    private fun buildOfflineDocumentAnalysisResponse(
        cleanPrompt: String,
        tier: GeminiModelTier
    ): String? {
        val markerRegex = Regex(
            """Please read and summarize the attached document \(([^)]+)\):\s*\n\n""",
            RegexOption.IGNORE_CASE
        )
        val match = markerRegex.find(cleanPrompt) ?: return null
        val docName = match.groupValues[1].ifBlank { "attachment" }
        val userQuestion = cleanPrompt.substring(0, match.range.first).trim()
        val body = cleanPrompt.substring(match.range.last + 1).trim()
        if (body.isBlank()) return null

        val lines = body.lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toList()
        val queryTokens = tokenizeMeaningful(userQuestion)
        val matchedLines = if (queryTokens.isNotEmpty()) {
            lines.map { line ->
                val lineTokens = tokenizeMeaningful(line)
                val hits = queryTokens.count { q -> lineTokens.any { l -> l == q || (l.length >= 4 && l.contains(q)) } }
                line to hits
            }
                .filter { it.second > 0 }
                .sortedByDescending { it.second }
                .take(4)
                .map { it.first }
        } else {
            emptyList()
        }
        val previewLines = (matchedLines.ifEmpty { lines.take(5) })

        return buildString {
            appendLine("**[Offline On-Device Document Analysis · ${tier.shortBadge}]**")
            appendLine()
            appendLine("Read **$docName** locally (${body.length} chars extracted, ${lines.size} line(s)):")
            previewLines.forEach { line ->
                appendLine("• ${line.take(220)}")
            }
            if (lines.size > previewLines.size) {
                appendLine("• _(${lines.size - previewLines.size} more local lines preserved offline)_")
            }
            appendLine()
            append("When online, send again or continue asking about **$docName** for full cloud Gemini synthesis.")
        }.trim()
    }

    private fun buildLocalSummaryResponse(
        validHistory: List<ChatMessage>,
        tier: GeminiModelTier
    ): String {
        if (validHistory.isEmpty()) {
            return "**[Offline On-Device Mode · ${tier.shortBadge}]**\n\nNo prior messages exist in this thread yet to summarize locally."
        }
        val tail = validHistory.takeLast(5)
        return buildString {
            appendLine("**[Offline On-Device Summary · ${tier.shortBadge}]**")
            appendLine()
            appendLine("Locally extracted highlights from ${validHistory.size} saved turn(s):")
            tail.forEach { msg ->
                val who = if (msg.sender.equals("user", ignoreCase = true)) "You" else "Gemi"
                val snippet = msg.sanitizedTextContent.replace(Regex("\\s+"), " ").trim().take(150)
                appendLine("• **$who:** $snippet")
            }
        }.trim()
    }

    private fun findRelevantHistoryTurns(
        prompt: String,
        history: List<ChatMessage>
    ): List<ChatMessage> {
        if (history.isEmpty() || prompt.isBlank()) return emptyList()
        val queryTokens = tokenizeMeaningful(prompt)
        if (queryTokens.isEmpty()) return emptyList()

        return history
            .map { msg ->
                val msgTokens = tokenizeMeaningful(msg.sanitizedTextContent)
                val overlap = queryTokens.count { q ->
                    msgTokens.any { m -> m == q || (m.length >= 4 && m.contains(q)) }
                }
                msg to overlap
            }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<ChatMessage, Int>> { it.second }.thenByDescending { it.first.timestamp })
            .take(3)
            .map { it.first }
    }

    private fun tokenizeMeaningful(text: String): Set<String> {
        return text.lowercase(Locale.US)
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 3 && it !in STOP_WORDS }
            .toSet()
    }

    internal fun evaluateSimpleArithmeticOrPercent(prompt: String): String? {
        val percentMatch = Regex(
            "^\\s*(?:what\\s+is\\s+)?(\\d+(?:\\.\\d+)?)\\s*%\\s*of\\s*(\\d+(?:\\.\\d+)?)\\s*\\??\\s*$",
            RegexOption.IGNORE_CASE
        ).matchEntire(prompt)
        if (percentMatch != null) {
            val pct = percentMatch.groupValues[1].toDoubleOrNull() ?: return null
            val base = percentMatch.groupValues[2].toDoubleOrNull() ?: return null
            val result = (pct / 100.0) * base
            return formatNumber(result)
        }

        val exprMatch = Regex(
            "^\\s*(?:what\\s+is\\s+|calculate\\s+)?(-?\\d+(?:\\.\\d+)?)\\s*([+\\-*/x×÷])\\s*(-?\\d+(?:\\.\\d+)?)\\s*\\??\\s*$",
            RegexOption.IGNORE_CASE
        ).matchEntire(prompt) ?: return null
        val left = exprMatch.groupValues[1].toDoubleOrNull() ?: return null
        val op = exprMatch.groupValues[2]
        val right = exprMatch.groupValues[3].toDoubleOrNull() ?: return null
        val value = when (op) {
            "+" -> left + right
            "-" -> left - right
            "*", "x", "X", "×" -> left * right
            "/", "÷" -> if (abs(right) < 1e-12) return "Undefined (division by zero)" else left / right
            else -> return null
        }
        return formatNumber(value)
    }

    private fun formatNumber(value: Double): String {
        val rounded = value.toLong()
        return if (abs(value - rounded.toDouble()) < 1e-9) {
            rounded.toString()
        } else {
            String.format(Locale.US, "%.4f", value).trimEnd('0').trimEnd('.')
        }
    }
}
