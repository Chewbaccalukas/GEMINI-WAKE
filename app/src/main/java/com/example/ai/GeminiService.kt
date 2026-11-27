package com.example.ai

import com.example.data.model.ChatMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

open class GeminiService {

    private val apiService: GeminiApiService by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        GeminiApiService()
    }

    /**
     * Streams responses from Gemini with support for Orion neural speech, graceful text fallback, and 429 failover.
     */
    open fun streamChatResponse(
        context: android.content.Context? = null,
        systemInstruction: String,
        history: List<ChatMessage>,
        userPrompt: String,
        userAudioBytes: ByteArray? = null,
        attachmentBytes: ByteArray? = null,
        attachmentMimeType: String? = null,
        requestAudio: Boolean = false,
        onAudioChunk: ((ByteArray) -> Unit)? = null
    ): Flow<String> = streamChatResponseWithAdditionalParts(
        context = context,
        systemInstruction = systemInstruction,
        history = history,
        userPrompt = userPrompt,
        userAudioBytes = userAudioBytes,
        attachmentBytes = attachmentBytes,
        attachmentMimeType = attachmentMimeType,
        requestAudio = requestAudio,
        onAudioChunk = onAudioChunk,
        additionalAttachmentParts = emptyList()
    )

    /**
     * Streams responses from Gemini with support for additional multimodal parts (e.g. sampled
     * video keyframes + compressed clip), Orion neural speech, graceful text fallback, and 429 failover.
     */
    open fun streamChatResponseWithAdditionalParts(
        context: android.content.Context? = null,
        systemInstruction: String,
        history: List<ChatMessage>,
        userPrompt: String,
        userAudioBytes: ByteArray? = null,
        attachmentBytes: ByteArray? = null,
        attachmentMimeType: String? = null,
        requestAudio: Boolean = false,
        onAudioChunk: ((ByteArray) -> Unit)? = null,
        additionalAttachmentParts: List<Pair<ByteArray, String>> = emptyList()
    ): Flow<String> = flow {
        val hasNonAudioAttachment = attachmentBytes != null &&
            attachmentBytes.isNotEmpty() &&
            !attachmentMimeType.isNullOrBlank() &&
            !attachmentMimeType.lowercase().startsWith("audio/")
        val hasExtraAttachment = additionalAttachmentParts.any { it.first.isNotEmpty() && it.second.isNotBlank() }
        val permittedAudioBytes = if (requestAudio && userPrompt.trim().isNotBlank()) userAudioBytes else null
        if (userPrompt.trim().isBlank() && !hasNonAudioAttachment && !hasExtraAttachment) {
            android.util.Log.w("GeminiService", "Blocked stalled/empty STT turn from reaching text-only Gemini endpoint")
            return@flow
        }
        apiService.streamChatWithOrionVoice(
            context = context,
            systemInstruction = systemInstruction,
            history = history,
            userPrompt = userPrompt,
            userAudioBytes = permittedAudioBytes,
            attachmentBytes = if (hasNonAudioAttachment) attachmentBytes else null,
            attachmentMimeType = if (hasNonAudioAttachment) attachmentMimeType else null,
            requestAudio = requestAudio,
            additionalAttachmentParts = additionalAttachmentParts
        ).collect { chunk ->
            if (chunk.pcmAudioBytes != null) {
                onAudioChunk?.invoke(chunk.pcmAudioBytes)
            }
            if (!chunk.text.isNullOrEmpty()) {
                emit(chunk.text)
            }
        }
    }

    /**
     * Transcribes captured audio bytes using Gemini transcription model.
     */
    open suspend fun transcribeAudioSnippet(
        audioBytes: ByteArray,
        mimeType: String = "audio/pcm",
        context: android.content.Context? = null
    ): String {
        return apiService.transcribeAudio(audioBytes, mimeType, context)
    }

    /**
     * Generates a concise 3-5 word summary/title of a conversation on [Dispatchers.IO].
     * Falls back to a clean 3-5 word heuristic summary extracted from the conversation
     * if offline or if the network call times out.
     */
    open suspend fun generateConversationSummary(
        messages: List<ChatMessage>,
        context: android.content.Context? = null
    ): String? = withContext(Dispatchers.IO) {
        val validMessages = messages
            .filter { !it.isDeleted && it.sanitizedTextContent.isNotBlank() }
            .take(6)
        if (validMessages.size < 2) return@withContext null

        if (GeminiRepository.getInstance().isOfflineMode(context)) {
            return@withContext buildFallbackSummary(validMessages)
        }

        val transcriptSnippet = validMessages.joinToString("\n") { msg ->
            val role = if (msg.sender.equals("user", ignoreCase = true)) "User" else "Gemini"
            "$role: ${msg.sanitizedTextContent.take(160)}"
        }

        val prompt = "Summarize the following conversation in 3 to 5 words only. Do not use quotes or punctuation:\n$transcriptSnippet"
        try {
            val sb = StringBuilder()
            withTimeout(10_000L) {
                streamChatResponse(
                    context = context,
                    systemInstruction = "You generate concise 3 to 5 word topic summaries. Output only 3 to 5 words with no quotes.",
                    history = emptyList(),
                    userPrompt = prompt,
                    requestAudio = false
                ).collect { chunk ->
                    sb.append(chunk)
                }
            }
            val cleaned = sanitizeSummaryWords(sb.toString())
            if (cleaned.isNotBlank()) {
                return@withContext cleaned
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Fall back to deterministic local 3-5 word summary below
        }

        buildFallbackSummary(validMessages)
    }

    open suspend fun generateChatSummary(
        context: android.content.Context? = null,
        messages: List<ChatMessage>
    ): String? = generateConversationSummary(messages = messages, context = context)

    companion object {
        fun sanitizeSummaryWords(raw: String): String {
            val words = raw
                .replace(Regex("[\"'`*_#\\n\\r]+"), " ")
                .trim()
                .split(Regex("\\s+"))
                .filter { it.isNotBlank() }
            if (words.isEmpty()) return ""
            return words.take(5).joinToString(" ").trim('.', ',', ':', ';', '-', ' ')
        }

        fun buildFallbackSummary(messages: List<ChatMessage>): String? {
            val source = messages.firstOrNull { it.sender.equals("user", ignoreCase = true) }?.sanitizedTextContent
                ?: messages.firstOrNull()?.sanitizedTextContent
                ?: return null
            val words = source
                .replace(Regex("[^A-Za-z0-9\\s]"), " ")
                .trim()
                .split(Regex("\\s+"))
                .filter { it.length >= 2 }
            if (words.isEmpty()) return null
            return words.take(5).joinToString(" ").replaceFirstChar { it.uppercase() }
        }
    }
}
