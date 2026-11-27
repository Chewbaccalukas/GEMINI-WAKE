package com.example.studio.reddit

import android.content.Context
import android.net.Uri
import com.example.ai.GeminiRepository
import com.example.ai.GeminiService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

object RedditPostStudioManager {

    const val DRAFTS_FILE_NAME = "reddit_studio_drafts.json"
    const val MAX_DRAFTS = 40
    private val storageLock = Any()

    private val _drafts = MutableStateFlow<List<RedditPostDraft>>(emptyList())
    val drafts: StateFlow<List<RedditPostDraft>> = _drafts.asStateFlow()

    fun draftsFile(context: Context): File = File(context.filesDir, DRAFTS_FILE_NAME)

    fun loadDrafts(context: Context): List<RedditPostDraft> {
        synchronized(storageLock) {
            val file = draftsFile(context)
            val parsed = if (!file.exists()) {
                emptyList()
            } else {
                runCatching {
                    val text = file.readText(Charsets.UTF_8)
                    if (text.isBlank()) {
                        emptyList()
                    } else {
                        parseDraftsJson(text)
                    }
                }.getOrDefault(emptyList())
            }
            _drafts.value = parsed
            return parsed
        }
    }

    fun saveDraft(context: Context, draft: RedditPostDraft): List<RedditPostDraft> {
        val cleanDraft = draft.copy(
            id = draft.id.ifBlank { UUID.randomUUID().toString() },
            subreddit = normalizeSubreddit(draft.subreddit),
            title = draft.title.trim(),
            bodyMarkdown = draft.bodyMarkdown.trimEnd(),
            flair = draft.flair.trim(),
            updatedAtMs = System.currentTimeMillis()
        )
        synchronized(storageLock) {
            val current = if (_drafts.value.isNotEmpty() || !draftsFile(context).exists()) {
                _drafts.value
            } else {
                loadDrafts(context)
            }
            val merged = (listOf(cleanDraft) + current.filterNot { it.id == cleanDraft.id })
                .sortedByDescending { it.updatedAtMs }
                .take(MAX_DRAFTS)
            writeDraftsLocked(context, merged)
            _drafts.value = merged
            return merged
        }
    }

    fun deleteDraft(context: Context, draftId: String): List<RedditPostDraft> {
        synchronized(storageLock) {
            val current = if (_drafts.value.isNotEmpty() || !draftsFile(context).exists()) {
                _drafts.value
            } else {
                loadDrafts(context)
            }
            val updated = current.filterNot { it.id == draftId }
            writeDraftsLocked(context, updated)
            _drafts.value = updated
            return updated
        }
    }

    fun clearAllDrafts(context: Context) {
        synchronized(storageLock) {
            val file = draftsFile(context)
            if (file.exists()) {
                runCatching { file.delete() }
            }
            _drafts.value = emptyList()
        }
    }

    internal fun resetInMemoryCacheForTests() {
        synchronized(storageLock) {
            _drafts.value = emptyList()
        }
    }

    private fun writeDraftsLocked(context: Context, items: List<RedditPostDraft>) {
        val array = JSONArray()
        items.take(MAX_DRAFTS).forEach { draft ->
            array.put(
                JSONObject().apply {
                    put("id", draft.id)
                    put("subreddit", draft.subreddit)
                    put("title", draft.title)
                    put("bodyMarkdown", draft.bodyMarkdown)
                    put("flair", draft.flair)
                    put("updatedAtMs", draft.updatedAtMs)
                    put("createdAtMs", draft.createdAtMs)
                }
            )
        }
        val root = JSONObject().apply {
            put("version", 1)
            put("drafts", array)
        }
        val file = draftsFile(context)
        file.parentFile?.mkdirs()
        file.writeText(root.toString(2), Charsets.UTF_8)
    }

    internal fun parseDraftsJson(rawJson: String): List<RedditPostDraft> {
        val root = JSONObject(rawJson)
        val array = root.optJSONArray("drafts") ?: return emptyList()
        val list = ArrayList<RedditPostDraft>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optString("id").ifBlank { UUID.randomUUID().toString() }
            val updatedAt = obj.optLong("updatedAtMs", System.currentTimeMillis())
            val createdAt = obj.optLong("createdAtMs", updatedAt)
            list.add(
                RedditPostDraft(
                    id = id,
                    subreddit = normalizeSubreddit(obj.optString("subreddit")),
                    title = obj.optString("title"),
                    bodyMarkdown = obj.optString("bodyMarkdown"),
                    flair = obj.optString("flair"),
                    updatedAtMs = updatedAt,
                    createdAtMs = createdAt
                )
            )
        }
        return list.sortedByDescending { it.updatedAtMs }.take(MAX_DRAFTS)
    }

    fun normalizeSubreddit(raw: String): String {
        val cleaned = raw.trim()
            .removePrefix("https://www.reddit.com/")
            .removePrefix("https://reddit.com/")
            .removePrefix("/")
            .let { path ->
                if (path.startsWith("r/", ignoreCase = true)) path.substring(2) else path
            }
            .substringBefore('/')
            .substringBefore('?')
            .trim()
            .replace(Regex("[^A-Za-z0-9_]+"), "")
        return cleaned.take(32)
    }

    fun buildRedditSubmitUrl(
        subreddit: String,
        title: String,
        bodyMarkdown: String
    ): String {
        val cleanSub = normalizeSubreddit(subreddit)
        val encodedTitle = Uri.encode(title.trim())
        val encodedBody = Uri.encode(bodyMarkdown.trim())
        val base = if (cleanSub.isNotEmpty()) {
            "https://www.reddit.com/r/$cleanSub/submit"
        } else {
            "https://www.reddit.com/submit"
        }
        return "$base?title=$encodedTitle&text=$encodedBody"
    }

    fun buildSharePlainText(draft: RedditPostDraft): String {
        val sub = normalizeSubreddit(draft.subreddit)
        val header = buildString {
            if (sub.isNotEmpty()) append("r/$sub • ")
            append(draft.title.trim().ifBlank { "Untitled Reddit Draft" })
        }
        val body = draft.bodyMarkdown.trim()
        return if (body.isNotEmpty()) "$header\n\n$body" else header
    }

    fun refineDraft(
        title: String,
        bodyMarkdown: String,
        style: RedditRefinementStyle
    ): Pair<String, String> {
        return when (style) {
            RedditRefinementStyle.TIGHTEN -> tightenText(title, bodyMarkdown)
            RedditRefinementStyle.BULLETIZE -> bulletizeText(title, bodyMarkdown)
            RedditRefinementStyle.CASUAL_TONE -> casualizeText(title, bodyMarkdown)
        }
    }

    private fun tightenText(title: String, body: String): Pair<String, String> {
        val fillerRegex = Regex(
            pattern = "\\b(just|really|very|basically|actually|honestly|literally|kind of|sort of|in order to|I think that)\\b\\s*",
            option = RegexOption.IGNORE_CASE
        )
        val cleanTitle = title.trim()
            .replace(fillerRegex, "")
            .replace(Regex("\\s{2,}"), " ")
            .trim()
            .let { if (it.length > 140) it.take(137).trimEnd() + "…" else it }

        val tightenedLines = body.replace("\r\n", "\n")
            .split("\n")
            .map { line ->
                val trimmed = line.trimEnd()
                if (trimmed.startsWith("```") || trimmed.startsWith("#")) {
                    trimmed
                } else {
                    trimmed.replace(fillerRegex, "")
                        .replace(Regex("\\s{2,}"), " ")
                        .trimEnd()
                }
            }
            .joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()

        return cleanTitle to tightenedLines
    }

    private fun bulletizeText(title: String, body: String): Pair<String, String> {
        val cleanTitle = title.trim()
        val normalizedBody = body.replace("\r\n", "\n").trim()
        if (normalizedBody.isEmpty()) return cleanTitle to ""

        val outLines = mutableListOf<String>()
        val blocks = normalizedBody.split(Regex("\n{2,}"))
        for (block in blocks) {
            val trimmed = block.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.startsWith("#") || trimmed.startsWith("```") || trimmed.startsWith(">")) {
                outLines.add(trimmed)
                continue
            }
            val lines = trimmed.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val alreadyBulleted = lines.all { it.startsWith("- ") || it.startsWith("* ") }
            if (alreadyBulleted) {
                outLines.addAll(lines)
                continue
            }
            for (line in lines) {
                if (line.startsWith("- ") || line.startsWith("* ") || line.matches(Regex("^\\d+\\.\\s+.*"))) {
                    outLines.add(line)
                } else {
                    val sentences = line.split(Regex("(?<=[.!?])\\s+"))
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                    if (sentences.isEmpty()) {
                        outLines.add("- $line")
                    } else {
                        sentences.forEach { sentence -> outLines.add("- $sentence") }
                    }
                }
            }
        }
        return cleanTitle to outLines.joinToString("\n")
    }

    private fun casualizeText(title: String, body: String): Pair<String, String> {
        val replacements = listOf(
            Regex("\\bIn conclusion,?\\b", RegexOption.IGNORE_CASE) to "TL;DR:",
            Regex("\\bFurthermore,?\\b", RegexOption.IGNORE_CASE) to "Also,",
            Regex("\\bHowever,?\\b", RegexOption.IGNORE_CASE) to "Though",
            Regex("\\bTherefore,?\\b", RegexOption.IGNORE_CASE) to "So",
            Regex("\\butilize\\b", RegexOption.IGNORE_CASE) to "use",
            Regex("\\bassist\\b", RegexOption.IGNORE_CASE) to "help",
            Regex("\\bregarding\\b", RegexOption.IGNORE_CASE) to "about",
            Regex("\\bI would appreciate your feedback\\b", RegexOption.IGNORE_CASE) to "Curious what you all think"
        )

        var newTitle = title.trim()
        var newBody = body.replace("\r\n", "\n").trim()
        for ((pattern, replacement) in replacements) {
            newTitle = newTitle.replace(pattern, replacement)
            newBody = newBody.replace(pattern, replacement)
        }
        if (newBody.isNotEmpty() && !newBody.contains("?") && !newBody.contains("Curious what you", ignoreCase = true)) {
            newBody = "$newBody\n\nCurious how everyone else is handling this?"
        }
        return newTitle.trim() to newBody.trim()
    }

    fun brainstormDraftLocally(
        idea: String,
        preferredSubreddit: String = "",
        preferredFlair: String = ""
    ): RedditPostDraft {
        val trimmedIdea = idea.trim()
        val inlineSubMatch = Regex("(?:^|\\s)/?r/([A-Za-z0-9_]{2,32})").find(trimmedIdea)
        val resolvedSub = normalizeSubreddit(
            preferredSubreddit.ifBlank { inlineSubMatch?.groupValues?.getOrNull(1).orEmpty() }
        ).ifBlank { "Android" }

        val ideaWithoutSub = trimmedIdea
            .replace(Regex("(?:^|\\s)/?r/[A-Za-z0-9_]{2,32}"), " ")
            .replace(Regex("\\s{2,}"), " ")
            .trim()

        val firstClause = ideaWithoutSub
            .split(Regex("[.!?\\n]+"))
            .firstOrNull { it.isNotBlank() }
            ?.trim()
            .orEmpty()

        val title = when {
            firstClause.isBlank() -> "Quick question for r/$resolvedSub"
            firstClause.length <= 96 -> firstClause.replaceFirstChar {
                if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString()
            }
            else -> firstClause.take(93).trimEnd() + "…"
        }

        val body = if (ideaWithoutSub.isBlank()) {
            """
            Hey r/$resolvedSub,

            - **Context:** Sharing a quick update/question from my notes.
            - **Details:** Add your device, steps, or setup here.

            What has worked best for you so far?
            """.trimIndent()
        } else {
            """
            Hey r/$resolvedSub,

            $ideaWithoutSub

            **Key points:**
            - What I've tried so far: 
            - What I'm hoping to improve: 

            Curious to hear your thoughts or tips!
            """.trimIndent()
        }

        return RedditPostDraft(
            subreddit = resolvedSub,
            title = title,
            bodyMarkdown = body,
            flair = preferredFlair.trim()
        )
    }

    suspend fun brainstormDraftWithGemini(
        context: Context,
        geminiService: GeminiService,
        idea: String,
        preferredSubreddit: String = "",
        preferredFlair: String = ""
    ): RedditPostDraft = withContext(Dispatchers.IO) {
        val fallback = brainstormDraftLocally(idea, preferredSubreddit, preferredFlair)
        if (idea.isBlank() || GeminiRepository.getInstance().isOfflineMode(context)) {
            return@withContext fallback
        }

        val subHint = normalizeSubreddit(preferredSubreddit)
        val systemInstruction = """
            You are a concise Reddit post drafting assistant.
            Return plain text using EXACTLY these 4 labeled sections:
            SUBREDDIT: <subreddit name without r/>
            FLAIR: <short optional flair or empty>
            TITLE: <clear, authentic Reddit post title>
            BODY:
            <clean Reddit Markdown body>
        """.trimIndent()
        val prompt = buildString {
            append("Turn this idea into a ready-to-post Reddit draft:\n")
            append(idea.trim())
            if (subHint.isNotEmpty()) {
                append("\nPreferred subreddit: r/$subHint")
            }
            if (preferredFlair.isNotBlank()) {
                append("\nPreferred flair: ${preferredFlair.trim()}")
            }
        }

        try {
            val sb = StringBuilder()
            withTimeout(12_000L) {
                geminiService.streamChatResponse(
                    context = context,
                    systemInstruction = systemInstruction,
                    history = emptyList(),
                    userPrompt = prompt,
                    requestAudio = false
                ).collect { chunk ->
                    sb.append(chunk)
                }
            }
            val parsed = parseStructuredGeminiDraft(sb.toString(), fallback)
            if (parsed.title.isNotBlank() && parsed.bodyMarkdown.isNotBlank()) {
                return@withContext parsed
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Fall back to deterministic local draft below
        }

        fallback
    }

    internal fun parseStructuredGeminiDraft(
        rawResponse: String,
        fallback: RedditPostDraft
    ): RedditPostDraft {
        val text = rawResponse.replace("\r\n", "\n").trim()
        if (text.isBlank()) return fallback

        val subLine = Regex("(?im)^SUBREDDIT:\\s*(.+)$").find(text)?.groupValues?.getOrNull(1)?.trim()
        val flairLine = Regex("(?im)^FLAIR:\\s*(.*)$").find(text)?.groupValues?.getOrNull(1)?.trim()
        val titleLine = Regex("(?im)^TITLE:\\s*(.+)$").find(text)?.groupValues?.getOrNull(1)?.trim()
        val bodySection = Regex("(?is)BODY:\\s*\\n?(.*)$").find(text)?.groupValues?.getOrNull(1)?.trim()

        val resolvedSub = normalizeSubreddit(subLine.orEmpty()).ifBlank { fallback.subreddit }
        val resolvedTitle = titleLine?.takeIf { it.isNotBlank() } ?: fallback.title
        val resolvedBody = bodySection?.takeIf { it.isNotBlank() } ?: text
        val resolvedFlair = flairLine ?: fallback.flair

        return fallback.copy(
            subreddit = resolvedSub,
            title = resolvedTitle,
            bodyMarkdown = resolvedBody,
            flair = resolvedFlair
        )
    }
}
