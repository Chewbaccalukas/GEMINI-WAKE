package com.example.nexus.engine

import com.example.data.model.ChatMessage
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Intelligent export file naming service that prefixes exported files with an ISO-like
 * filesystem-safe timestamp (`yyyy-MM-dd_HH-mm-ss`) followed by a concise topic summary
 * derived from the opening messages of the chat session.
 *
 * Designed to run deterministically and offline-first in sub-millisecond time so SAF document
 * pickers, share sheets, and format toggles remain instantaneous on both compact handhelds
 * (`SM-N981U`) and expanded tablets (`Lenovo IdeaTab Gen 2`).
 */
object IntelligentExportFileNamer {

    private const val MAX_SOURCE_MESSAGES = 4
    private const val MAX_TOPIC_WORDS = 5
    private const val MAX_TOPIC_SLUG_LENGTH = 44
    private const val DEFAULT_TOPIC_LABEL = "Gemi Chat Session"
    private const val DEFAULT_TOPIC_SLUG = "Gemi_Chat"

    data class ExportNamingResult(
        val fileName: String,
        val timestampPrefix: String,
        val topicSummary: String,
        val topicSlug: String,
        val sourceMessageCount: Int,
        val usedMessageTopic: Boolean
    )

    private val urlRegex = Regex("""https?://\S+|www\.\S+""", RegexOption.IGNORE_CASE)
    private val attachmentTagRegex = Regex("""\[Attachment:\s*([^\]]+)]""", RegexOption.IGNORE_CASE)
    private val markdownNoiseRegex = Regex("""[`*_~>#\[\](){}|]+""")
    private val wordTokenRegex = Regex("""[A-Za-z0-9][A-Za-z0-9'-]*""")

    private val leadingFillerPhrases = listOf(
        "hey gemi",
        "hi gemi",
        "hello gemi",
        "hey gemini",
        "hi gemini",
        "hello gemini",
        "ok gemi",
        "okay gemi",
        "ok gemini",
        "okay gemini",
        "can you please",
        "could you please",
        "would you please",
        "will you please",
        "please help me",
        "can you help me",
        "could you help me",
        "would you help me",
        "can you",
        "could you",
        "would you",
        "will you",
        "i need help with",
        "i want to",
        "i would like to",
        "i'd like to",
        "help me with",
        "help me",
        "tell me about",
        "explain how to",
        "how do i",
        "what is the",
        "what are the",
        "sure thing",
        "of course",
        "here is a",
        "here is the",
        "here is",
        "here are"
    )

    private val stopWords = setOf(
        "a", "an", "the", "and", "or", "but", "if", "then", "else", "when", "where", "why", "how",
        "what", "which", "who", "whom", "whose", "in", "on", "at", "to", "for", "of", "with", "by",
        "from", "into", "onto", "about", "around", "through", "over", "under", "between", "after",
        "before", "is", "are", "was", "were", "be", "been", "being", "am", "do", "does", "did",
        "doing", "done", "have", "has", "had", "having", "can", "could", "would", "should", "will",
        "shall", "may", "might", "must", "i", "me", "my", "mine", "we", "us", "our", "ours",
        "you", "your", "yours", "he", "him", "his", "she", "her", "hers", "it", "its", "they",
        "them", "their", "theirs", "this", "that", "these", "those", "here", "there", "now", "just",
        "really", "very", "quite", "some", "any", "all", "more", "most", "much", "many", "few",
        "please", "thanks", "thank", "okay", "ok", "yes", "no", "hi", "hello", "hey", "sure",
        "certainly", "gemi", "gemini", "need", "want", "like", "give", "show", "tell", "let",
        "make", "get", "see", "use", "using", "audio", "placeholder"
    )

    private val genericTitleSet = setOf(
        "current chat session",
        "new chat",
        "chat session",
        "untitled",
        "gemi chat"
    )

    fun formatTimestampPrefix(
        timestampMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val safeTimestamp = timestampMs.coerceAtLeast(0L)
        return runCatching {
            SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).apply {
                this.timeZone = timeZone
            }.format(Date(safeTimestamp))
        }.getOrDefault("1970-01-01_00-00-00")
    }

    fun buildChatExportNamingResult(
        chatTitle: String? = null,
        messages: List<ChatMessage> = emptyList(),
        format: ChatExportFormat = ChatExportFormat.PDF,
        timestampMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): ExportNamingResult {
        val timestampPrefix = formatTimestampPrefix(timestampMs, timeZone)
        val normalizedTurns = ChatSessionTranscriptExporter
            .filterAndNormalizeMessages(messages, timeZone)
            .take(MAX_SOURCE_MESSAGES)

        val messageTopicWords = extractTopicWordsFromTurns(normalizedTurns)
        if (messageTopicWords.isNotEmpty()) {
            val summary = messageTopicWords.joinToString(" ")
            val slug = buildBoundedSlug(messageTopicWords)
            if (slug.isNotBlank()) {
                return ExportNamingResult(
                    fileName = "${timestampPrefix}_${slug}.${format.extension}",
                    timestampPrefix = timestampPrefix,
                    topicSummary = summary,
                    topicSlug = slug,
                    sourceMessageCount = normalizedTurns.size,
                    usedMessageTopic = true
                )
            }
        }

        val attachmentWords = extractAttachmentFallbackWords(normalizedTurns)
        if (attachmentWords.isNotEmpty()) {
            val summary = attachmentWords.joinToString(" ")
            val slug = buildBoundedSlug(attachmentWords)
            if (slug.isNotBlank()) {
                return ExportNamingResult(
                    fileName = "${timestampPrefix}_${slug}.${format.extension}",
                    timestampPrefix = timestampPrefix,
                    topicSummary = summary,
                    topicSlug = slug,
                    sourceMessageCount = normalizedTurns.size,
                    usedMessageTopic = true
                )
            }
        }

        val cleanedTitle = chatTitle?.trim().orEmpty()
        if (cleanedTitle.isNotBlank() && cleanedTitle.lowercase(Locale.US) !in genericTitleSet) {
            val titleWords = extractTopicWordsFromText(cleanedTitle)
            if (titleWords.isNotEmpty()) {
                val summary = titleWords.joinToString(" ")
                val slug = buildBoundedSlug(titleWords)
                if (slug.isNotBlank()) {
                    return ExportNamingResult(
                        fileName = "${timestampPrefix}_${slug}.${format.extension}",
                        timestampPrefix = timestampPrefix,
                        topicSummary = summary,
                        topicSlug = slug,
                        sourceMessageCount = normalizedTurns.size,
                        usedMessageTopic = false
                    )
                }
            }
        }

        return ExportNamingResult(
            fileName = "${timestampPrefix}_${DEFAULT_TOPIC_SLUG}.${format.extension}",
            timestampPrefix = timestampPrefix,
            topicSummary = DEFAULT_TOPIC_LABEL,
            topicSlug = DEFAULT_TOPIC_SLUG,
            sourceMessageCount = normalizedTurns.size,
            usedMessageTopic = false
        )
    }

    fun buildChatExportFileName(
        chatTitle: String? = null,
        messages: List<ChatMessage> = emptyList(),
        format: ChatExportFormat,
        timestampMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String = buildChatExportNamingResult(
        chatTitle = chatTitle,
        messages = messages,
        format = format,
        timestampMs = timestampMs,
        timeZone = timeZone
    ).fileName

    fun buildWorkspaceExportFileName(
        title: String?,
        bodyContent: String,
        extension: String,
        timestampMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val timestampPrefix = formatTimestampPrefix(timestampMs, timeZone)
        val cleanExt = extension.trim().trimStart('.').ifBlank { "txt" }.lowercase(Locale.US)
        val baseTitle = title?.trim()?.substringBeforeLast('.')?.trim().orEmpty()
        val titleWords = if (baseTitle.isNotBlank()) extractTopicWordsFromText(baseTitle) else emptyList()
        val resolvedWords = if (titleWords.isNotEmpty()) {
            titleWords
        } else {
            extractTopicWordsFromText(bodyContent)
        }
        val slug = if (resolvedWords.isNotEmpty()) {
            buildBoundedSlug(resolvedWords).ifBlank { "Gemi_Document" }
        } else {
            "Gemi_Document"
        }
        return "${timestampPrefix}_${slug}.$cleanExt"
    }

    fun buildBulkZipFileName(
        selectedCount: Int,
        timestampMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val timestampPrefix = formatTimestampPrefix(timestampMs, timeZone)
        val safeCount = selectedCount.coerceAtLeast(1)
        val suffix = if (safeCount == 1) "1_Chat" else "${safeCount}_Chats"
        return "${timestampPrefix}_Gemi_Bulk_Export_${suffix}.zip"
    }

    private fun extractTopicWordsFromTurns(
        turns: List<ChatSessionTranscriptExporter.ExportableChatTurn>
    ): List<String> {
        if (turns.isEmpty()) return emptyList()
        val prioritizedTurns = turns.filter { it.isUser } + turns.filter { !it.isUser }
        val collected = mutableListOf<String>()
        val seenLower = HashSet<String>()

        for (turn in prioritizedTurns) {
            val words = extractTopicWordsFromText(turn.bodyText)
            for (word in words) {
                val lower = word.lowercase(Locale.US)
                if (seenLower.add(lower)) {
                    collected.add(word)
                    if (collected.size >= MAX_TOPIC_WORDS) {
                        return collected
                    }
                }
            }
            // Once the opening user message gives a strong topic (>= 3 keywords), stop pulling later turns.
            if (turn.isUser && collected.size >= 3) {
                return collected
            }
        }
        return collected
    }

    private fun extractAttachmentFallbackWords(
        turns: List<ChatSessionTranscriptExporter.ExportableChatTurn>
    ): List<String> {
        val seen = HashSet<String>()
        val result = mutableListOf<String>()
        for (turn in turns) {
            for (match in attachmentTagRegex.findAll(turn.bodyText)) {
                val rawName = match.groupValues.getOrNull(1)?.substringBeforeLast('.') ?: continue
                for (word in extractTopicWordsFromText(rawName)) {
                    if (seen.add(word.lowercase(Locale.US))) {
                        result.add(word)
                        if (result.size >= MAX_TOPIC_WORDS) return result
                    }
                }
            }
        }
        return result
    }

    internal fun extractTopicWordsFromText(rawText: String): List<String> {
        if (rawText.isBlank()) return emptyList()

        var cleaned = normalizeToAscii(rawText)
        cleaned = urlRegex.replace(cleaned, " ")
        cleaned = attachmentTagRegex.replace(cleaned, " ")
        cleaned = markdownNoiseRegex.replace(cleaned, " ")
        cleaned = stripLeadingFillerPhrases(cleaned)

        val result = mutableListOf<String>()
        val seen = HashSet<String>()
        for (match in wordTokenRegex.findAll(cleaned)) {
            var token = match.value
                .trim('\'', '-')
                .removeSuffix("'s")
                .removeSuffix("'S")
            if (token.isBlank()) continue
            val lower = token.lowercase(Locale.US)
            if (lower in stopWords) continue
            if (token.length == 1 && !token[0].isDigit()) continue
            val formatted = formatTopicWord(token)
            if (formatted.isNotBlank() && seen.add(formatted.lowercase(Locale.US))) {
                result.add(formatted)
                if (result.size >= MAX_TOPIC_WORDS) break
            }
        }
        return result
    }

    private fun stripLeadingFillerPhrases(text: String): String {
        var current = text.trimStart()
        var changed = true
        while (changed) {
            changed = false
            val lower = current.lowercase(Locale.US)
            for (phrase in leadingFillerPhrases) {
                if (lower.startsWith(phrase)) {
                    val boundaryIdx = phrase.length
                    if (boundaryIdx == current.length || !current[boundaryIdx].isLetterOrDigit()) {
                        current = current.substring(boundaryIdx).trimStart(' ', ',', ':', ';', '-', '!', '?', '.')
                        changed = true
                        break
                    }
                }
            }
        }
        return current
    }

    private fun formatTopicWord(token: String): String {
        val safe = token.replace(Regex("[^A-Za-z0-9-]"), "")
        if (safe.isBlank()) return ""
        val letters = safe.filter { it.isLetter() }
        // Preserve acronyms (PDF, BLE, 5G) and explicit CamelCase identifiers (MainViewModel, IdeaTab)
        val hasUppercase = letters.any { it.isUpperCase() }
        val isAllUpperOrDigits = letters.isNotEmpty() && letters.all { it.isUpperCase() }
        val hasMixedCamelCase = letters.any { it.isUpperCase() } && letters.any { it.isLowerCase() } &&
            safe.drop(1).any { it.isUpperCase() }

        return when {
            isAllUpperOrDigits && safe.length <= 6 -> safe
            hasMixedCamelCase -> safe.replaceFirstChar { it.uppercaseChar() }
            hasUppercase && safe.all { !it.isLetter() || it.isUpperCase() } -> safe
            else -> safe.lowercase(Locale.US).replaceFirstChar { it.uppercaseChar() }
        }
    }

    private fun buildBoundedSlug(words: List<String>): String {
        if (words.isEmpty()) return ""
        val sb = StringBuilder()
        for (word in words) {
            val sanitized = word.replace(Regex("[^A-Za-z0-9-]"), "_").trim('_')
            if (sanitized.isBlank()) continue
            if (sb.isEmpty()) {
                sb.append(sanitized.take(MAX_TOPIC_SLUG_LENGTH))
            } else if (sb.length + 1 + sanitized.length <= MAX_TOPIC_SLUG_LENGTH) {
                sb.append('_').append(sanitized)
            } else {
                break
            }
        }
        return sb.toString()
            .replace(Regex("_+"), "_")
            .trim('_')
    }

    private fun normalizeToAscii(input: String): String {
        val decomposed = Normalizer.normalize(input, Normalizer.Form.NFKD)
        val sb = StringBuilder(decomposed.length)
        for (ch in decomposed) {
            if (ch.code < 128) {
                sb.append(ch)
            }
        }
        return sb.toString()
    }
}
