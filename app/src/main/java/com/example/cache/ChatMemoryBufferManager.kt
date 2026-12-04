package com.example.cache

import android.content.Context
import android.util.Log
import com.example.bridge.ChromeSyncWorker
import com.example.data.dao.ChatDao
import com.example.data.dao.MessageDao
import com.example.data.db.GemiLocalDatabase
import com.example.data.model.ChatCacheEntity
import com.example.data.model.ChatMessage
import com.example.util.AppSettingsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "ChatMemoryBufferManager"

data class BufferMetrics(
    val hotMemoryCount: Int = 0,
    val totalDiskCount: Int = 0,
    val diskCacheSizeBytes: Long = 0L,
    val incomingDiskCount: Int = 0,
    val outgoingDiskCount: Int = 0,
    val incomingDiskSizeBytes: Long = 0L,
    val outgoingDiskSizeBytes: Long = 0L,
    val hotBufferSizeLimit: Int = ChatMemoryBufferManager.DEFAULT_HOT_WINDOW_LIMIT,
    val userTurnBufferLimit: Int = ChatMemoryBufferManager.DEFAULT_USER_TURN_BUFFER_LIMIT,
    val bufferedUserTurnsCount: Int = 0,
    val bufferedUserCharsCount: Int = 0,
    val maxUserBufferChars: Int = ChatMemoryBufferManager.MAX_USER_BUFFER_CHARS,
    val isPreloaded: Boolean = false,
    val preloadStatus: String = "Ready",
    val fifoEvictedCount: Int = 0,
    val maxBufferTurns: Int = ChatMemoryBufferManager.MAX_BUFFER_TURNS,
    val activeTurnCount: Int = 0,
    val activeBufferCharsCount: Int = 0,
    val lowWatermarkTurns: Int = ChatMemoryBufferManager.LOW_WATERMARK_TURNS,
    val highWatermarkTurns: Int = ChatMemoryBufferManager.HIGH_WATERMARK_TURNS,
    val lowWatermarkChars: Int = ChatMemoryBufferManager.LOW_WATERMARK_CHARS,
    val highWatermarkChars: Int = ChatMemoryBufferManager.HIGH_WATERMARK_CHARS,
    val pinnedTurnsCount: Int = 0,
    val watermarkDrainEventsCount: Int = 0,
    val lastDrainedTurnsCount: Int = 0
) {
    val formattedWatermarkStatus: String
        get() = "$activeTurnCount / $maxBufferTurns turns • Floor $lowWatermarkTurns | High $highWatermarkTurns"
}

data class SanitizedGeminiRequest(
    val history: List<ChatMessage>,
    val userPrompt: String,
    val attachmentBytes: ByteArray?,
    val attachmentMimeType: String?,
    val inlinedDocumentAttachment: Boolean
)

/**
 * Module 2 — Anti-Freeze Two-Tier Memory Buffer, 100-Turn Active Context Buffer & Watermark Hygiene:
 * 1. **Hot In-Memory Viewport Window (Tier 1 — 30-Message UI Window)**:
 *    - Capped at [DEFAULT_HOT_WINDOW_LIMIT] (30 items) for `LazyColumn` 60fps rendering, with FIFO
 *      eviction to [GemiLocalDatabase] & [ChatDao] cold SQLite cache for older pagination.
 * 2. **100-Turn Active RAM Context Buffer with High-to-Low Watermark Drainage (`80 -> 50`)**:
 *    - Holds up to [MAX_BUFFER_TURNS] (100 turns, configurable `15..100` in Jetpack DataStore).
 *    - When buffered turns reach or exceed [HIGH_WATERMARK_TURNS] (80 turns) or [HIGH_WATERMARK_CHARS]
 *      (48,000 chars), drains ONLY the oldest non-pinned turns down to [LOW_WATERMARK_TURNS] (50 turns)
 *      / [LOW_WATERMARK_CHARS] (32,000 chars), preserving all DataStore-pinned messages and the active
 *      prompt, and immediately writes the trimmed buffer synchronously to transient disk cache so
 *      evicted turns never re-hydrate.
 * 3. **One-Tap Flush Hygiene & Outbound Turn Sanitization**:
 *    - [flushRamAndTransientDiskBuffer] resets both in-memory rolling/active buffers and transient
 *      disk cache files back to 0 turns without deleting saved Room SQLite chats.
 *    - [prepareSanitizedGeminiRequest] drops blank/whitespace fragments, coalesces consecutive
 *      same-role (`"user" -> "user"`, `"model" -> "model"`) turns, and injects a bounded `24,000`-char
 *      instruction prompt for document-only uploads (`.txt`, `.md`, `.csv`, `.json`, `.log`).
 */
class ChatMemoryBufferManager(
    private val context: Context,
    chatDaoProvider: () -> ChatDao,
    messageDaoProvider: () -> MessageDao? = { null }
) {
    constructor(
        context: Context,
        chatDao: ChatDao,
        messageDao: MessageDao? = null
    ) : this(
        context = context,
        chatDaoProvider = { chatDao },
        messageDaoProvider = { messageDao }
    )

    companion object {
        const val DEFAULT_HOT_WINDOW_LIMIT = 30
        const val MIN_BUFFER_TURNS = 15
        const val MAX_BUFFER_TURNS = 100
        const val DEFAULT_USER_TURN_BUFFER_LIMIT = MAX_BUFFER_TURNS
        const val HIGH_WATERMARK_TURNS = 80
        const val LOW_WATERMARK_TURNS = 50
        const val HIGH_WATERMARK_CHARS = 48_000
        const val LOW_WATERMARK_CHARS = 32_000
        const val MAX_USER_BUFFER_CHARS = HIGH_WATERMARK_CHARS
        const val MAX_DOCUMENT_PROMPT_CHARS = 24_000
        const val MAX_INLINE_MULTIMODAL_BYTES = 20 * 1024 * 1024
        private const val MAX_DISK_CACHE_MESSAGES_PER_STREAM = MAX_BUFFER_TURNS

        val SUPPORTED_TEXT_DOCUMENT_EXTENSIONS = setOf(
            "zip", "txt", "md", "markdown", "csv", "tsv", "json", "xml", "yaml", "yml",
            "kt", "kts", "java", "py", "js", "jsx", "ts", "tsx", "css", "toml",
            "sh", "log", "html", "htm", "doc", "docx", "rtf", "sql", "ini",
            "cfg", "conf", "properties", "gradle", "c", "cpp", "h", "hpp",
            "rs", "go", "swift", "rb", "php", "bat", "ps1"
        )
        private val SUPPORTED_TEXT_DOCUMENT_MIMES = setOf(
            "application/zip",
            "application/x-zip-compressed",
            "text/plain",
            "text/markdown",
            "text/x-markdown",
            "text/csv",
            "text/comma-separated-values",
            "text/tab-separated-values",
            "application/csv",
            "application/json",
            "text/json",
            "application/xml",
            "text/xml",
            "text/yaml",
            "text/x-yaml",
            "application/x-yaml",
            "text/html",
            "text/css",
            "text/javascript",
            "application/javascript",
            "text/x-kotlin",
            "text/x-python",
            "text/x-java",
            "text/x-java-source",
            "application/x-sh",
            "application/toml",
            "text/x-log",
            "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/rtf",
            "text/rtf"
        )

        fun resolveLowWatermarkForCeiling(ceiling: Int): Int {
            val safeCeiling = ceiling.coerceIn(MIN_BUFFER_TURNS, MAX_BUFFER_TURNS)
            return if (safeCeiling >= LOW_WATERMARK_TURNS) {
                LOW_WATERMARK_TURNS
            } else {
                ((safeCeiling * LOW_WATERMARK_TURNS) / HIGH_WATERMARK_TURNS).coerceIn(10, safeCeiling)
            }
        }

        fun resolveHighWatermarkForCeiling(ceiling: Int): Int {
            val safeCeiling = ceiling.coerceIn(MIN_BUFFER_TURNS, MAX_BUFFER_TURNS)
            return if (safeCeiling >= HIGH_WATERMARK_TURNS) {
                HIGH_WATERMARK_TURNS
            } else {
                safeCeiling
            }
        }

        fun extractCleanExtension(candidate: String?): String {
            if (candidate.isNullOrBlank()) return ""
            val stripped = candidate.substringBefore('?').substringBefore('#').trim()
            val leaf = stripped.substringAfterLast('/').substringAfterLast('\\')
            if (!leaf.contains('.')) return ""
            return leaf.substringAfterLast('.').lowercase(Locale.US).trim()
        }

        fun isPdfAttachment(
            fileName: String?,
            mimeType: String?,
            uriString: String? = null
        ): Boolean {
            val cleanMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
            if (cleanMime == "application/pdf" || cleanMime == "application/x-pdf") return true
            if (extractCleanExtension(fileName) == "pdf") return true
            if (extractCleanExtension(uriString) == "pdf") return true
            return false
        }

        fun hasPdfMagicHeader(bytes: ByteArray?): Boolean {
            return bytes != null &&
                bytes.size >= 4 &&
                bytes[0] == '%'.code.toByte() &&
                bytes[1] == 'P'.code.toByte() &&
                bytes[2] == 'D'.code.toByte() &&
                bytes[3] == 'F'.code.toByte()
        }

        fun formatAttachmentSizeLabel(sizeBytes: Long?): String {
            val safeBytes = sizeBytes ?: return ""
            if (safeBytes <= 0L) return ""
            val kb = safeBytes / 1024.0
            val mb = kb / 1024.0
            return when {
                mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
                kb >= 1.0 -> {
                    val roundedKb = kotlin.math.round(kb).toLong().coerceAtLeast(1L)
                    "$roundedKb KB"
                }
                else -> "$safeBytes B"
            }
        }

        fun formatAttachedPdfBadge(
            fileName: String?,
            sizeBytes: Long?
        ): String {
            val cleanName = fileName?.trim()?.takeIf { it.isNotBlank() } ?: "document.pdf"
            val sizeLabel = formatAttachmentSizeLabel(sizeBytes)
            return if (sizeLabel.isNotEmpty()) {
                "[Attached PDF: $cleanName • $sizeLabel]"
            } else {
                "[Attached PDF: $cleanName]"
            }
        }

        fun stripAutoPdfBadgePrefix(rawText: String): String {
            val trimmed = rawText.trim()
            if (!trimmed.startsWith("[Attached PDF:", ignoreCase = true)) return trimmed
            val newlineIdx = trimmed.indexOf('\n')
            if (newlineIdx == -1) {
                return if (trimmed.endsWith("]")) "" else trimmed
            }
            val firstLine = trimmed.substring(0, newlineIdx).trim()
            return if (firstLine.endsWith("]")) {
                trimmed.substring(newlineIdx + 1).trim()
            } else {
                trimmed
            }
        }

        fun isTextDocumentAttachment(
            fileName: String?,
            mimeType: String?,
            uriString: String? = null
        ): Boolean {
            if (isPdfAttachment(fileName = fileName, mimeType = mimeType, uriString = uriString)) {
                return false
            }
            val cleanMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
            if (cleanMime.startsWith("image/") || cleanMime.startsWith("video/") || cleanMime.startsWith("audio/")) {
                return false
            }
            val extFromName = extractCleanExtension(fileName)
            if (extFromName in SUPPORTED_TEXT_DOCUMENT_EXTENSIONS) return true
            val extFromUri = extractCleanExtension(uriString)
            if (extFromUri in SUPPORTED_TEXT_DOCUMENT_EXTENSIONS) return true
            if (cleanMime.startsWith("text/") || cleanMime in SUPPORTED_TEXT_DOCUMENT_MIMES) {
                return true
            }
            return false
        }

        fun resolveAttachmentMimeType(
            rawMimeType: String?,
            fileName: String?,
            uriString: String?
        ): String {
            if (isPdfAttachment(fileName = fileName, mimeType = rawMimeType, uriString = uriString)) {
                return "application/pdf"
            }
            val ext = extractCleanExtension(fileName).ifBlank { extractCleanExtension(uriString) }
            when (ext) {
                "txt", "log", "toml", "ini", "cfg", "conf", "properties", "sql" -> return "text/plain"
                "md", "markdown" -> return "text/markdown"
                "csv" -> return "text/csv"
                "tsv" -> return "text/tab-separated-values"
                "json" -> return "application/json"
                "xml" -> return "application/xml"
                "yaml", "yml" -> return "text/yaml"
                "kt", "kts", "java", "py", "js", "jsx", "ts", "tsx", "gradle",
                "c", "cpp", "h", "hpp", "rs", "go", "swift", "rb", "php", "sh", "bat", "ps1" -> return "text/plain"
                "css" -> return "text/css"
                "html", "htm" -> return "text/html"
                "doc" -> return "application/msword"
                "docx" -> return "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                "rtf" -> return "application/rtf"
                "png" -> return "image/png"
                "webp" -> return "image/webp"
                "gif" -> return "image/gif"
                "jpg", "jpeg" -> return "image/jpeg"
                "heic" -> return "image/heic"
                "heif" -> return "image/heif"
                "pdf" -> return "application/pdf"
                "zip" -> return "application/zip"
                "mp4", "m4v" -> return "video/mp4"
                "mov" -> return "video/quicktime"
                "webm" -> return "video/webm"
                "mkv" -> return "video/x-matroska"
                "3gp" -> return "video/3gpp"
            }
            val cleanedRaw = rawMimeType?.substringBefore(';')?.trim().orEmpty()
            if (cleanedRaw.isNotBlank() && !cleanedRaw.equals("application/octet-stream", ignoreCase = true)) {
                return cleanedRaw
            }
            return "text/plain"
        }

        fun buildDocumentPrompt(
            userText: String,
            fileName: String?,
            documentBytes: ByteArray?,
            maxDocumentChars: Int = MAX_DOCUMENT_PROMPT_CHARS,
            isPreExtractedUtf8Text: Boolean = false
        ): String {
            val resolvedName = fileName?.trim()?.takeIf { it.isNotBlank() } ?: "document.txt"
            val isPdfDoc = isPdfAttachment(fileName = resolvedName, mimeType = null) || hasPdfMagicHeader(documentBytes)
            val cleanUserText = if (isPdfDoc) {
                stripAutoPdfBadgePrefix(userText)
            } else {
                userText.trim()
            }
            val safeCap = maxDocumentChars.coerceIn(1, MAX_DOCUMENT_PROMPT_CHARS)
            val decodedBody = if (isPreExtractedUtf8Text && documentBytes != null && documentBytes.isNotEmpty() && !hasPdfMagicHeader(documentBytes)) {
                String(documentBytes, Charsets.UTF_8)
                    .replace("\r\n", "\n")
                    .replace("\r", "\n")
                    .trim()
                    .take(safeCap)
            } else {
                runCatching {
                    com.example.media.DocumentTextExtractor.extractReadableText(
                        bytes = documentBytes,
                        fileName = resolvedName,
                        mimeType = null,
                        maxChars = safeCap
                    )
                }.getOrDefault("")
            }
            if (isPdfDoc && decodedBody.isBlank()) {
                return cleanUserText.ifBlank { "Please analyze this attached PDF ($resolvedName)." }
            }
            val boundedBody = decodedBody.take(safeCap)
            val formattedDocPart = if (boundedBody.isNotBlank()) {
                "Please read and summarize the attached document ($resolvedName):\n\n$boundedBody"
            } else {
                "Please acknowledge the attached document ($resolvedName), noting that no readable text could be extracted."
            }
            return if (cleanUserText.isBlank()) {
                formattedDocPart
            } else {
                "$cleanUserText\n\n$formattedDocPart"
            }
        }

        /**
         * Sanitizes outbound history and outgoing prompt before calling Gemini:
         * 1. Drops deleted rows, blank/whitespace-only fragments, legacy audio placeholders, and
         *    `"⚠️ Error:"` diagnostic messages.
         * 2. Coalesces consecutive same-role turns (`"user" -> "user"`, `"model" -> "model"`) so
         *    Gemini never receives invalid adjacent same-role turns.
         * 3. If [outgoingUserPrompt] is supplied and the final turn in [history] is also a `"user"`
         *    turn, merges that trailing `"user"` turn into the returned prompt so the boundary
         *    between `history` and `sendMessage` is guaranteed role-alternating.
         */
        fun sanitizeAndCoalesceOutboundTurns(
            history: List<ChatMessage>,
            outgoingUserPrompt: String? = null
        ): Pair<List<ChatMessage>, String> {
            val cleanSorted = history
                .filter { msg ->
                    !msg.isDeleted &&
                        msg.sanitizedTextContent.trim().isNotBlank() &&
                        !msg.sanitizedTextContent.trim().startsWith("⚠️ Error:")
                }
                .sortedWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })

            val coalesced = ArrayList<ChatMessage>(cleanSorted.size)
            for (msg in cleanSorted) {
                val normalizedRole = if (msg.sender.equals("user", ignoreCase = true)) "user" else "gemini"
                val cleanText = msg.sanitizedTextContent.trim()
                if (cleanText.isBlank()) continue
                val normalizedMsg = msg.copy(sender = normalizedRole, content = cleanText)
                val prev = coalesced.lastOrNull()
                if (prev != null && prev.sender.equals(normalizedRole, ignoreCase = true)) {
                    val mergedText = if (prev.content.trim() == cleanText) {
                        prev.content.trim()
                    } else {
                        "${prev.content.trim()}\n\n$cleanText"
                    }
                    coalesced[coalesced.lastIndex] = normalizedMsg.copy(content = mergedText)
                } else {
                    coalesced.add(normalizedMsg)
                }
            }

            // Ensure Gemini startChat history begins with a "user" turn if any leading orphan model turn exists
            while (coalesced.isNotEmpty() && !coalesced.first().sender.equals("user", ignoreCase = true)) {
                coalesced.removeAt(0)
            }

            if (outgoingUserPrompt == null) {
                return coalesced to ""
            }

            var finalPrompt = outgoingUserPrompt.trim()
            if (coalesced.isNotEmpty() && coalesced.last().sender.equals("user", ignoreCase = true)) {
                val trailingUser = coalesced.removeAt(coalesced.lastIndex)
                val trailingText = trailingUser.content.trim()
                finalPrompt = when {
                    finalPrompt.isBlank() -> trailingText
                    trailingText.isBlank() || trailingText == finalPrompt -> finalPrompt
                    else -> "$trailingText\n\n$finalPrompt"
                }
            }

            return coalesced to finalPrompt
        }

        fun prepareSanitizedGeminiRequest(
            history: List<ChatMessage>,
            rawUserPrompt: String,
            attachmentFileName: String? = null,
            attachmentMimeType: String? = null,
            attachmentBytes: ByteArray? = null,
            attachmentUriString: String? = null,
            hasAudioInput: Boolean = false,
            isAttachmentPreExtractedUtf8: Boolean = false,
            pinnedContextBlock: String = ""
        ): SanitizedGeminiRequest {
            val isPdf = isPdfAttachment(
                fileName = attachmentFileName,
                mimeType = attachmentMimeType,
                uriString = attachmentUriString
            ) || hasPdfMagicHeader(attachmentBytes)
            val resolvedMime = when {
                isPdf -> "application/pdf"
                attachmentMimeType != null || attachmentFileName != null || attachmentUriString != null -> {
                    resolveAttachmentMimeType(attachmentMimeType, attachmentFileName, attachmentUriString)
                }
                else -> null
            }
            val cleanResolvedMime = resolvedMime?.lowercase(Locale.US).orEmpty()
            val isMediaInline = cleanResolvedMime.startsWith("image/") ||
                cleanResolvedMime.startsWith("video/") ||
                cleanResolvedMime.startsWith("audio/")
            val hasAttachmentDescriptor = attachmentBytes != null ||
                !attachmentFileName.isNullOrBlank() ||
                !attachmentMimeType.isNullOrBlank() ||
                !attachmentUriString.isNullOrBlank()

            // For PDFs: prefer locally extracted UTF-8 text (<= 24_000 chars) inlined cleanly into
            // the standard generateContent prompt; keep raw PDF inline_data only if no text layer exists.
            val extractedPdfText = if (isPdf && !isMediaInline && attachmentBytes != null && attachmentBytes.isNotEmpty()) {
                if (isAttachmentPreExtractedUtf8 && !hasPdfMagicHeader(attachmentBytes)) {
                    String(attachmentBytes, Charsets.UTF_8).trim().take(MAX_DOCUMENT_PROMPT_CHARS)
                } else {
                    runCatching {
                        com.example.media.DocumentTextExtractor.extractPdfReadableText(
                            file = null,
                            bytes = attachmentBytes,
                            maxChars = MAX_DOCUMENT_PROMPT_CHARS
                        )
                    }.getOrDefault("")
                }
            } else {
                ""
            }
            val isTextExtractedPdf = isPdf && extractedPdfText.isNotBlank()
            val effectiveDocBytes = if (isTextExtractedPdf) {
                extractedPdfText.toByteArray(Charsets.UTF_8)
            } else {
                attachmentBytes
            }
            val effectivePreExtractedUtf8 = isAttachmentPreExtractedUtf8 || isTextExtractedPdf

            val isTextDoc = !isMediaInline && (
                isTextExtractedPdf ||
                    (!isPdf && (
                        isTextDocumentAttachment(
                            fileName = attachmentFileName,
                            mimeType = resolvedMime ?: attachmentMimeType,
                            uriString = attachmentUriString
                        ) || (hasAttachmentDescriptor && (attachmentBytes != null && attachmentBytes.isNotEmpty()))
                        ))
                )

            val effectiveRawPrompt = if (isPdf) {
                stripAutoPdfBadgePrefix(rawUserPrompt)
            } else {
                rawUserPrompt.trim()
            }

            val promptWithAttachment = when {
                isTextDoc -> buildDocumentPrompt(
                    userText = effectiveRawPrompt,
                    fileName = attachmentFileName ?: extractCleanExtension(attachmentUriString).takeIf { it.isNotBlank() }?.let { "document.$it" },
                    documentBytes = effectiveDocBytes,
                    maxDocumentChars = MAX_DOCUMENT_PROMPT_CHARS,
                    isPreExtractedUtf8Text = effectivePreExtractedUtf8
                )
                effectiveRawPrompt.isNotEmpty() -> effectiveRawPrompt
                attachmentBytes != null && attachmentBytes.isNotEmpty() -> {
                    val label = attachmentFileName?.trim()?.takeIf { it.isNotBlank() }
                        ?: if (isPdf) "document.pdf" else "attached file"
                    if (isPdf) {
                        "Please analyze this attached PDF ($label)."
                    } else {
                        "Please analyze this attached file ($label)."
                    }
                }
                hasAudioInput -> "Please respond to this voice input."
                else -> ""
            }

            val (sanitizedHistory, mergedPrompt) = sanitizeAndCoalesceOutboundTurns(
                history = history,
                outgoingUserPrompt = promptWithAttachment
            )

            // When a document (.pdf, .zip, .txt, .md, .csv, .json, .docx, .doc, .rtf, .log, etc.) is
            // inlined as bounded text, omit raw binary inlineData so Gemini never rejects or uses remote file_uri.
            // Scanned image-only PDFs with 0 extracted text still pass raw PDF bytes via inlineData when online.
            val outboundBytes = if (isTextDoc) null else attachmentBytes
            val outboundMime = if (isTextDoc) null else resolvedMime

            val basePrompt = mergedPrompt.ifBlank { promptWithAttachment.trim() }
            val cleanPinnedBlock = pinnedContextBlock.trim()
            val finalPromptWithPins = if (cleanPinnedBlock.isNotBlank()) {
                if (basePrompt.isNotBlank()) "$cleanPinnedBlock\n\n$basePrompt" else cleanPinnedBlock
            } else {
                basePrompt
            }

            return SanitizedGeminiRequest(
                history = sanitizedHistory,
                userPrompt = finalPromptWithPins,
                attachmentBytes = outboundBytes,
                attachmentMimeType = outboundMime,
                inlinedDocumentAttachment = isTextDoc
            )
        }
    }

    private val chatDao: ChatDao by lazy(LazyThreadSafetyMode.SYNCHRONIZED, chatDaoProvider)
    private val messageDao: MessageDao? by lazy(LazyThreadSafetyMode.SYNCHRONIZED, messageDaoProvider)

    private val diskWriteLock = Any()
    private val bufferStateLock = Any()
    private val evictionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val cacheDir: File by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        File(context.cacheDir, "chat_disk_buffers").apply {
            if (!exists()) mkdirs()
        }
    }

    private val _bufferMetrics = MutableStateFlow(BufferMetrics())
    val bufferMetrics: StateFlow<BufferMetrics> = _bufferMetrics.asStateFlow()

    private val _hotMessages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val hotMessages: StateFlow<List<ChatMessage>> = _hotMessages.asStateFlow()

    private val _evictedCacheEntities = MutableStateFlow<List<ChatCacheEntity>>(emptyList())
    val evictedCacheEntities: StateFlow<List<ChatCacheEntity>> = _evictedCacheEntities.asStateFlow()

    private val _isLoadingOlder = MutableStateFlow(false)
    val isLoadingOlder: StateFlow<Boolean> = _isLoadingOlder.asStateFlow()

    private val _hasMoreOlderMessages = MutableStateFlow(false)
    val hasMoreOlderMessages: StateFlow<Boolean> = _hasMoreOlderMessages.asStateFlow()

    private val _oldestLoadedTimestampFlow = MutableStateFlow<Long?>(null)
    val oldestLoadedTimestampFlow: StateFlow<Long?> = _oldestLoadedTimestampFlow.asStateFlow()

    @Volatile
    var oldestLoadedTimestamp: Long? = null
        private set

    /**
     * Controls whether reaching [HIGH_WATERMARK_TURNS] (80 turns) automatically drains oldest
     * non-pinned turns down to [LOW_WATERMARK_TURNS] (50 turns). Enabled (`true`) by default.
     * When `false`, the active turn buffer fills all the way up to [maxBufferTurns] (100 turns).
     */
    @Volatile
    var autoWatermarkDrainEnabled: Boolean = true

    private var currentChatId: Long? = null
    private var hotBufferSizeLimit: Int = DEFAULT_HOT_WINDOW_LIMIT
    private var maxBufferTurns: Int =
        AppSettingsManager.getMaxBufferTurns(context).coerceIn(MIN_BUFFER_TURNS, MAX_BUFFER_TURNS)
    private var userTurnBufferLimit: Int =
        AppSettingsManager.getUserTurnBufferLimit(context).coerceIn(1, MAX_BUFFER_TURNS)

    private var watermarkDrainEventsCount: Int = 0
    private var lastDrainedTurnsCount: Int = 0

    /**
     * Active conversational turn buffer (holding up to [maxBufferTurns] = 100 turns in RAM, with
     * `80 -> 50` High-to-Low Watermark drainage preserving pinned messages and active prompts).
     */
    private val activeTurnsBuffer: ArrayDeque<ChatMessage> = ArrayDeque()

    /**
     * Rolling user-side turn buffer preserving recent user turns up to [userTurnBufferLimit]
     * (default 100 turns, with `80 -> 50` watermark drainage when ceiling >= 80).
     */
    private val rollingUserTurnsBuffer: ArrayDeque<ChatMessage> = ArrayDeque()

    /**
     * Tracks turn keys evicted via `80 -> 50` watermark drainage per chat so evicted turns never
     * re-hydrate from disk cache or subsequent Room `Flow` emissions.
     */
    private val evictedTurnKeysByChat = ConcurrentHashMap<Long, MutableSet<String>>()

    /**
     * Tracks the timestamp watermark of the last manual Flush / Empty RAM Buffer per chat so
     * pre-flush turns never re-hydrate into transient RAM/disk buffers while Room chats stay intact.
     */
    private val flushFloorTimestampByChat = ConcurrentHashMap<Long, Long>()

    private var hasExpandedOlderHistory: Boolean = false
    @Volatile
    private var jumpHydratedChatId: Long? = null
    private var allCachedMessagesForCurrentChat: MutableList<ChatMessage> = mutableListOf()

    private fun turnIdentityKeys(msg: ChatMessage): List<String> {
        val keys = ArrayList<String>(2)
        if (msg.id > 0L) {
            keys.add("id:${msg.id}")
        }
        val role = if (msg.sender.equals("user", ignoreCase = true)) "user" else "gemini"
        if (msg.timestamp > 0L) {
            keys.add("ts:${msg.timestamp}:$role")
        }
        return keys
    }

    private fun markTurnEvictedForChat(chatId: Long, msg: ChatMessage) {
        if (chatId <= 0L) return
        val set = evictedTurnKeysByChat.getOrPut(chatId) { ConcurrentHashMap.newKeySet() }
        set.addAll(turnIdentityKeys(msg))
    }

    private fun isTurnSuppressedFromTransientBuffer(chatId: Long, msg: ChatMessage): Boolean {
        if (chatId <= 0L) return false
        if (isTurnPinned(msg)) return false
        val floorTs = flushFloorTimestampByChat[chatId] ?: 0L
        if (floorTs > 0L && msg.timestamp <= floorTs) {
            return true
        }
        val evictedSet = evictedTurnKeysByChat[chatId] ?: return false
        return turnIdentityKeys(msg).any { it in evictedSet }
    }

    private fun isTurnPinned(msg: ChatMessage): Boolean {
        return msg.id > 0L && AppSettingsManager.isMessagePinned(context, msg.id)
    }

    private fun updateOldestTimestamp(timestamp: Long?) {
        oldestLoadedTimestamp = timestamp
        _oldestLoadedTimestampFlow.value = timestamp
    }

    private fun ensureStableUniqueIds(messages: List<ChatMessage>): List<ChatMessage> {
        val seenIds = HashSet<Long>(messages.size * 2)
        return messages.mapIndexed { index, msg ->
            var candidateId = if (msg.id > 0L) msg.id else (msg.timestamp * 31L + index + 1L).coerceAtLeast(1L)
            while (!seenIds.add(candidateId)) {
                candidateId++
            }
            if (candidateId == msg.id) msg else msg.copy(id = candidateId)
        }
    }

    fun setBufferSizeLimit(limit: Int) {
        hotBufferSizeLimit = limit.coerceIn(10, MAX_BUFFER_TURNS)
        hasExpandedOlderHistory = false
        refreshHotWindowFromCache()
    }

    fun getMaxBufferTurns(): Int = synchronized(bufferStateLock) { maxBufferTurns }

    fun setMaxBufferTurns(limit: Int) {
        val safeLimit = limit.coerceIn(MIN_BUFFER_TURNS, MAX_BUFFER_TURNS)
        var drainedAny = false
        synchronized(bufferStateLock) {
            maxBufferTurns = safeLimit
            userTurnBufferLimit = safeLimit
            drainedAny = enforceActiveTurnWatermarksLocked(
                chatId = currentChatId ?: 0L,
                protectedMessageIds = emptySet()
            ).isNotEmpty()
            enforceRollingUserBufferBoundsLocked(
                chatId = currentChatId ?: 0L,
                protectedMessageIds = emptySet()
            )
        }
        AppSettingsManager.setMaxBufferTurns(context, safeLimit)
        currentChatId?.let { id ->
            if (drainedAny) {
                writeDiskCacheFileSync(id)
            } else {
                writeDiskCacheFileAsync(id, getActiveBufferedTurns())
            }
        }
        refreshMetricsSnapshot()
    }

    fun syncMaxBufferTurnsFromSettings(limit: Int) {
        val safeLimit = limit.coerceIn(MIN_BUFFER_TURNS, MAX_BUFFER_TURNS)
        var changed = false
        synchronized(bufferStateLock) {
            if (maxBufferTurns != safeLimit) {
                maxBufferTurns = safeLimit
                if (userTurnBufferLimit >= MIN_BUFFER_TURNS) {
                    userTurnBufferLimit = safeLimit
                }
                enforceActiveTurnWatermarksLocked(currentChatId ?: 0L, emptySet())
                enforceRollingUserBufferBoundsLocked(currentChatId ?: 0L, emptySet())
                changed = true
            }
        }
        if (changed) {
            currentChatId?.let { writeDiskCacheFileSync(it) }
            refreshMetricsSnapshot()
        }
    }

    fun refreshPinnedStateMetrics() {
        refreshMetricsSnapshot()
    }

    fun getUserTurnBufferLimit(): Int = synchronized(bufferStateLock) { userTurnBufferLimit }

    fun setUserTurnBufferLimit(limit: Int) {
        val safeLimit = limit.coerceIn(1, MAX_BUFFER_TURNS)
        synchronized(bufferStateLock) {
            userTurnBufferLimit = safeLimit
            if (safeLimit >= MIN_BUFFER_TURNS) {
                maxBufferTurns = safeLimit
                enforceActiveTurnWatermarksLocked(currentChatId ?: 0L, emptySet())
            }
            enforceRollingUserBufferBoundsLocked(currentChatId ?: 0L, emptySet())
        }
        AppSettingsManager.setUserTurnBufferLimit(context, safeLimit)
        currentChatId?.let { id ->
            writeDiskCacheFileSync(id)
        }
        refreshMetricsSnapshot()
    }

    fun getRollingUserTurns(): List<ChatMessage> = synchronized(bufferStateLock) {
        rollingUserTurnsBuffer.toList()
    }

    fun getActiveBufferedTurns(): List<ChatMessage> = synchronized(bufferStateLock) {
        activeTurnsBuffer.toList()
    }

    /**
     * Returns the outbound context window for Gemini from the active RAM turn buffer (or sanitized
     * fallback list), excluding [excludeMessageId] (the outgoing prompt turn itself).
     */
    fun getOutboundContextWindow(
        chatId: Long,
        fallbackMessages: List<ChatMessage> = emptyList(),
        excludeMessageId: Long = 0L
    ): List<ChatMessage> {
        val activeSnapshot = synchronized(bufferStateLock) {
            if (currentChatId == chatId && activeTurnsBuffer.isNotEmpty()) {
                activeTurnsBuffer.toList()
            } else {
                emptyList()
            }
        }
        val base = if (activeSnapshot.isNotEmpty()) {
            activeSnapshot
        } else {
            fallbackMessages
                .filter { it.chatId == chatId && !it.isDeleted && it.hasPersistableContent && !isTurnSuppressedFromTransientBuffer(chatId, it) }
                .sortedWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })
                .takeLast(getMaxBufferTurns())
        }
        return base.filter { msg ->
            (excludeMessageId <= 0L || msg.id != excludeMessageId) &&
                !msg.isDeleted &&
                msg.sanitizedTextContent.trim().isNotBlank() &&
                !msg.sanitizedTextContent.trim().startsWith("⚠️ Error:")
        }
    }

    /**
     * Explicitly drains the active turn buffer (and rolling user buffer) down to the 50-turn
     * Low Watermark floor ([LOW_WATERMARK_TURNS] / [LOW_WATERMARK_CHARS]), preserving all pinned
     * messages and any [protectedMessageIds] (such as the active prompt), and synchronously writes
     * the trimmed buffer to disk cache. Used both when reaching 80 turns and on empty-candidate retry.
     */
    fun drainToLowWatermark(
        chatId: Long? = currentChatId,
        protectedMessageIds: Set<Long> = emptySet()
    ): List<ChatMessage> {
        val targetChatId = chatId ?: currentChatId ?: 0L
        val drained: List<ChatMessage>
        synchronized(bufferStateLock) {
            val floorTurns = resolveLowWatermarkForCeiling(maxBufferTurns)
            drained = drainBufferListToTargetLocked(
                deque = activeTurnsBuffer,
                chatId = targetChatId,
                targetTurns = floorTurns,
                targetChars = LOW_WATERMARK_CHARS,
                protectedMessageIds = protectedMessageIds
            )
            drainBufferListToTargetLocked(
                deque = rollingUserTurnsBuffer,
                chatId = targetChatId,
                targetTurns = minOf(floorTurns, userTurnBufferLimit),
                targetChars = LOW_WATERMARK_CHARS,
                protectedMessageIds = protectedMessageIds
            )
            if (drained.isNotEmpty()) {
                watermarkDrainEventsCount += 1
                lastDrainedTurnsCount = drained.size
                val drainedKeySet = drained.flatMap { turnIdentityKeys(it) }.toHashSet()
                synchronized(allCachedMessagesForCurrentChat) {
                    allCachedMessagesForCurrentChat.removeAll { candidate ->
                        !isTurnPinned(candidate) &&
                            candidate.id !in protectedMessageIds &&
                            turnIdentityKeys(candidate).any { it in drainedKeySet }
                    }
                }
            }
        }
        if (targetChatId > 0L) {
            writeDiskCacheFileSync(targetChatId)
        }
        refreshHotWindowFromCache()
        return drained
    }

    private fun sanitizeTurnForBuffer(message: ChatMessage): ChatMessage {
        return if (message.content.length > HIGH_WATERMARK_CHARS) {
            message.copy(content = message.content.take(HIGH_WATERMARK_CHARS))
        } else {
            message
        }
    }

    private fun drainBufferListToTargetLocked(
        deque: ArrayDeque<ChatMessage>,
        chatId: Long,
        targetTurns: Int,
        targetChars: Int,
        protectedMessageIds: Set<Long>
    ): List<ChatMessage> {
        if (deque.isEmpty()) return emptyList()
        val drained = mutableListOf<ChatMessage>()
        val items = deque.toMutableList()
        var totalChars = items.sumOf { it.content.length }
        // Always protect the newest turn in the buffer (active prompt) if no explicit ID was supplied
        val newestProtectedIndex = items.lastIndex

        var idx = 0
        while (idx < items.size && (items.size > targetTurns || (totalChars > targetChars && items.size > 1))) {
            val candidate = items[idx]
            val isLastRemainingPrompt = items.size == 1 || (idx == items.lastIndex && idx == newestProtectedIndex && items.size <= targetTurns)
            val isProtected = isTurnPinned(candidate) ||
                (candidate.id > 0L && candidate.id in protectedMessageIds) ||
                isLastRemainingPrompt
            if (isProtected) {
                idx++
                continue
            }
            val removed = items.removeAt(idx)
            totalChars -= removed.content.length
            if (chatId > 0L) {
                markTurnEvictedForChat(chatId, removed)
            }
            drained.add(removed)
        }

        // Hard safety ceiling if even pinned items exceed maxBufferTurns
        while (items.size > maxBufferTurns && items.size > 1) {
            val nonProtectedIdx = items.indexOfFirst { !isTurnPinned(it) && it.id !in protectedMessageIds }
            val removeIdx = if (nonProtectedIdx >= 0) nonProtectedIdx else 0
            val removed = items.removeAt(removeIdx)
            if (chatId > 0L) {
                markTurnEvictedForChat(chatId, removed)
            }
            drained.add(removed)
        }

        deque.clear()
        deque.addAll(items)
        return drained
    }

    private fun enforceActiveTurnWatermarksLocked(
        chatId: Long,
        protectedMessageIds: Set<Long>
    ): List<ChatMessage> {
        val highTurns = resolveHighWatermarkForCeiling(maxBufferTurns)
        val lowTurns = resolveLowWatermarkForCeiling(maxBufferTurns)
        val totalChars = activeTurnsBuffer.sumOf { it.content.length }

        val shouldTriggerWatermarkDrain = if (autoWatermarkDrainEnabled) {
            if (maxBufferTurns > HIGH_WATERMARK_TURNS) {
                activeTurnsBuffer.size >= highTurns || totalChars >= HIGH_WATERMARK_CHARS
            } else if (maxBufferTurns == HIGH_WATERMARK_TURNS) {
                activeTurnsBuffer.size >= HIGH_WATERMARK_TURNS || totalChars >= HIGH_WATERMARK_CHARS
            } else {
                activeTurnsBuffer.size > maxBufferTurns || totalChars >= HIGH_WATERMARK_CHARS
            }
        } else {
            activeTurnsBuffer.size > maxBufferTurns || totalChars > HIGH_WATERMARK_CHARS
        }

        if (!shouldTriggerWatermarkDrain) {
            return emptyList()
        }

        val targetTurns = if (autoWatermarkDrainEnabled) {
            if (maxBufferTurns >= HIGH_WATERMARK_TURNS) lowTurns else maxBufferTurns
        } else {
            maxBufferTurns
        }
        val targetChars = if (autoWatermarkDrainEnabled) LOW_WATERMARK_CHARS else HIGH_WATERMARK_CHARS

        val drained = drainBufferListToTargetLocked(
            deque = activeTurnsBuffer,
            chatId = chatId,
            targetTurns = targetTurns,
            targetChars = targetChars,
            protectedMessageIds = protectedMessageIds
        )
        if (drained.isNotEmpty()) {
            watermarkDrainEventsCount += 1
            lastDrainedTurnsCount = drained.size
            val drainedKeySet = drained.flatMap { turnIdentityKeys(it) }.toHashSet()
            synchronized(allCachedMessagesForCurrentChat) {
                allCachedMessagesForCurrentChat.removeAll { candidate ->
                    !isTurnPinned(candidate) &&
                        candidate.id !in protectedMessageIds &&
                        turnIdentityKeys(candidate).any { it in drainedKeySet }
                }
            }
        }
        return drained
    }

    private fun enforceRollingUserBufferBoundsLocked(
        chatId: Long,
        protectedMessageIds: Set<Long>
    ) {
        if (userTurnBufferLimit >= HIGH_WATERMARK_TURNS && autoWatermarkDrainEnabled) {
            val highTurns = resolveHighWatermarkForCeiling(userTurnBufferLimit)
            val lowTurns = resolveLowWatermarkForCeiling(userTurnBufferLimit)
            val totalChars = rollingUserTurnsBuffer.sumOf { it.content.length }
            if (rollingUserTurnsBuffer.size >= highTurns || totalChars >= HIGH_WATERMARK_CHARS) {
                drainBufferListToTargetLocked(
                    deque = rollingUserTurnsBuffer,
                    chatId = chatId,
                    targetTurns = lowTurns,
                    targetChars = LOW_WATERMARK_CHARS,
                    protectedMessageIds = protectedMessageIds
                )
            }
            return
        }

        // Exact turn-cap mode (including legacy programmatic limits such as 5 or 3 in unit tests)
        var idx = 0
        val items = rollingUserTurnsBuffer.toMutableList()
        while (items.size > userTurnBufferLimit && idx < items.size) {
            val candidate = items[idx]
            if (isTurnPinned(candidate) && items.any { !isTurnPinned(it) }) {
                idx++
                continue
            }
            items.removeAt(idx)
        }
        var totalChars = items.sumOf { it.content.length }
        idx = 0
        while (totalChars > MAX_USER_BUFFER_CHARS && items.size > 1 && idx < items.size) {
            val candidate = items[idx]
            if (isTurnPinned(candidate) && items.any { !isTurnPinned(it) }) {
                idx++
                continue
            }
            val removed = items.removeAt(idx)
            totalChars -= removed.content.length
        }
        if (items.size == 1 && items.first().content.length > MAX_USER_BUFFER_CHARS) {
            items[0] = sanitizeTurnForBuffer(items[0])
        }
        rollingUserTurnsBuffer.clear()
        rollingUserTurnsBuffer.addAll(items)
    }

    private fun appendTurnToActiveAndUserBuffers(message: ChatMessage): Boolean {
        if (message.isDeleted || !message.hasPersistableContent) return false
        val sanitized = sanitizeTurnForBuffer(message)
        val chatId = sanitized.chatId.takeIf { it > 0L } ?: currentChatId ?: 0L

        // A newly appended message whose timestamp is strictly newer than any past flush floor is live
        val floorTs = if (chatId > 0L) (flushFloorTimestampByChat[chatId] ?: 0L) else 0L
        if (floorTs > 0L && sanitized.timestamp <= floorTs && !isTurnPinned(sanitized)) {
            return false
        }

        var drainedOnWatermark = false
        synchronized(bufferStateLock) {
            upsertIntoDequeLocked(activeTurnsBuffer, sanitized)
            val protectedIds = if (sanitized.id > 0L) setOf(sanitized.id) else emptySet()
            if (enforceActiveTurnWatermarksLocked(chatId, protectedIds).isNotEmpty()) {
                drainedOnWatermark = true
            }

            if (sanitized.sender.equals("user", ignoreCase = true)) {
                upsertIntoDequeLocked(rollingUserTurnsBuffer, sanitized)
                enforceRollingUserBufferBoundsLocked(chatId, protectedIds)
            }
        }
        return drainedOnWatermark
    }

    private fun upsertIntoDequeLocked(deque: ArrayDeque<ChatMessage>, sanitized: ChatMessage) {
        val list = deque.toMutableList()
        val existingIdx = list.indexOfFirst {
            (sanitized.id > 0L && it.id == sanitized.id) ||
                (it.chatId == sanitized.chatId &&
                    it.timestamp == sanitized.timestamp &&
                    it.sender.equals(sanitized.sender, ignoreCase = true))
        }
        if (existingIdx != -1) {
            list[existingIdx] = sanitized
        } else {
            list.add(sanitized)
            list.sortWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })
        }
        deque.clear()
        deque.addAll(list)
    }

    private fun syncBuffersFromSnapshot(chatId: Long, messages: List<ChatMessage>): Boolean {
        val eligible = messages
            .filter {
                it.chatId == chatId &&
                    !it.isDeleted &&
                    it.hasPersistableContent &&
                    !isTurnSuppressedFromTransientBuffer(chatId, it)
            }
            .sortedWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })

        var drainedOnWatermark = false
        synchronized(bufferStateLock) {
            if (eligible.isEmpty()) {
                // If chat was explicitly flushed, keep transient buffers at 0; otherwise preserve live turns
                if ((flushFloorTimestampByChat[chatId] ?: 0L) > 0L) {
                    activeTurnsBuffer.clear()
                    rollingUserTurnsBuffer.clear()
                } else {
                    enforceActiveTurnWatermarksLocked(chatId, emptySet())
                    enforceRollingUserBufferBoundsLocked(chatId, emptySet())
                }
                return false
            }

            // Preserve pinned messages across full history + recent turns up to maxBufferTurns
            val pinnedTurns = eligible.filter { isTurnPinned(it) }
            val recentWindow = eligible.takeLast(maxBufferTurns)
            val mergedActive = (pinnedTurns + recentWindow)
                .distinctBy { if (it.id > 0L) "id:${it.id}" else "ts:${it.timestamp}:${it.sender}" }
                .sortedWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })
                .map { sanitizeTurnForBuffer(it) }

            activeTurnsBuffer.clear()
            activeTurnsBuffer.addAll(mergedActive)
            if (enforceActiveTurnWatermarksLocked(chatId, emptySet()).isNotEmpty()) {
                drainedOnWatermark = true
            }

            // Rolling user turns mirror eligible non-evicted user turns
            val survivingActiveIds = activeTurnsBuffer.mapNotNull { it.id.takeIf { id -> id > 0L } }.toHashSet()
            val eligibleUsers = eligible
                .filter { msg ->
                    msg.sender.equals("user", ignoreCase = true) &&
                        !isTurnSuppressedFromTransientBuffer(chatId, msg) &&
                        (survivingActiveIds.isEmpty() || msg.id <= 0L || msg.id in survivingActiveIds || userTurnBufferLimit < maxBufferTurns)
                }
                .takeLast(userTurnBufferLimit)
                .map { sanitizeTurnForBuffer(it) }

            rollingUserTurnsBuffer.clear()
            rollingUserTurnsBuffer.addAll(eligibleUsers)
            enforceRollingUserBufferBoundsLocked(chatId, emptySet())
        }
        return drainedOnWatermark
    }

    /**
     * Persists a list of FIFO-evicted [ChatMessage] items to the SQLite Disk Cache
     * ([GemiLocalDatabase] and [ChatDao]) and triggers an opportunistic [ChromeSyncWorker]
     * background sync relay.
     */
    suspend fun persistEvictedMessagesToSqlite(
        evictedMessages: List<ChatMessage>,
        evictedAtMs: Long = System.currentTimeMillis()
    ): List<ChatCacheEntity> = withContext(Dispatchers.IO) {
        if (evictedMessages.isEmpty()) return@withContext emptyList()
        val entities = evictedMessages.mapIndexed { idx, msg ->
            ChatCacheEntity.fromChatMessage(
                message = msg,
                evictedAtMs = evictedAtMs + idx
            )
        }
        try {
            val gemiDao = GemiLocalDatabase.getDatabase(context).chatDao()
            gemiDao.insertCachedMessages(entities)
        } catch (e: Throwable) {
            Log.w(TAG, "GemiLocalDatabase insertCachedMessages fallback: ${e.message}")
        }
        try {
            chatDao.insertCachedMessages(entities)
        } catch (e: Throwable) {
            Log.w(TAG, "AppDatabase ChatDao insertCachedMessages fallback: ${e.message}")
        }

        val updatedEvicted = (_evictedCacheEntities.value + entities)
            .distinctBy { "${it.chatId}_${it.id}_${it.timestamp}" }
        _evictedCacheEntities.value = updatedEvicted

        val targetChatId = evictedMessages.firstOrNull()?.chatId ?: currentChatId ?: 0L
        ChromeSyncWorker.enqueueOpportunisticEvictionSync(
            context = context,
            chatId = targetChatId
        )
        entities
    }

    /**
     * Batch preloads the initial chunk (up to [hotBufferSizeLimit] = 30 items for UI viewport)
     * and hydrates up to [maxBufferTurns] (100 turns) into the active turn buffer while respecting
     * watermark evictions and manual flush floors so evicted/flushed turns never re-hydrate.
     */
    suspend fun preloadAndAttachChat(chatId: Long) = withContext(Dispatchers.IO) {
        val preserveJumpHydration = jumpHydratedChatId == chatId && hasExpandedOlderHistory && _hotMessages.value.isNotEmpty()
        currentChatId = chatId
        if (!preserveJumpHydration) {
            jumpHydratedChatId = null
            hasExpandedOlderHistory = false
        }
        _bufferMetrics.value = _bufferMetrics.value.copy(
            preloadStatus = "Warming disk cache...",
            isPreloaded = false
        )

        try {
            com.example.data.model.MessagePayloadOffloadManager.initialize(context)
            val recentDesc = try {
                (messageDao?.getRecentMessages(chatId, hotBufferSizeLimit)
                    ?: chatDao.getRecentMessages(chatId, hotBufferSizeLimit))
                    .map { com.example.data.model.MessagePayloadOffloadManager.hydrateMessageIfNeeded(it, context) }
            } catch (_: Throwable) {
                emptyList()
            }

            val initialChronological = if (recentDesc.isNotEmpty()) {
                recentDesc
                    .filter { it.chatId == chatId && !it.isDeleted && it.hasPersistableContent }
                    .asReversed()
                    .sortedWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })
            } else {
                val sqliteCached = try {
                    GemiLocalDatabase.getDatabase(context).chatDao()
                        .getPaginatedCachedMessages(chatId = chatId, limit = hotBufferSizeLimit, offset = 0)
                        .map { com.example.data.model.MessagePayloadOffloadManager.hydrateMessageIfNeeded(it.toChatMessage(), context) }
                        .asReversed()
                } catch (_: Throwable) {
                    emptyList()
                }
                if (sqliteCached.isNotEmpty()) {
                    sqliteCached
                } else {
                    (readDiskCacheFile(chatId) ?: emptyList())
                        .map { com.example.data.model.MessagePayloadOffloadManager.hydrateMessageIfNeeded(it, context) }
                        .filter {
                            it.chatId == chatId &&
                                !it.isDeleted &&
                                it.hasPersistableContent &&
                                !isTurnSuppressedFromTransientBuffer(chatId, it)
                        }
                        .sortedWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })
                        .takeLast(hotBufferSizeLimit)
                }
            }

            val stabilizedHot = ensureStableUniqueIds(initialChronological.takeLast(hotBufferSizeLimit))
            val oldestTs = stabilizedHot.firstOrNull()?.timestamp
            updateOldestTimestamp(oldestTs)

            val olderCountInDb = if (oldestTs != null) {
                val mainCount = try {
                    messageDao?.countMessagesBefore(chatId, oldestTs)
                        ?: chatDao.countMessagesBefore(chatId, oldestTs)
                } catch (_: Throwable) {
                    0
                }
                val sqliteCacheCount = try {
                    GemiLocalDatabase.getDatabase(context).chatDao()
                        .getCachedMessagesBeforeTimestamp(chatId, oldestTs, 1).size
                } catch (_: Throwable) {
                    0
                }
                maxOf(mainCount, sqliteCacheCount)
            } else {
                0
            }

            val fullDbSnapshot = try {
                (messageDao?.getMessagesForChatSync(chatId) ?: chatDao.getMessagesForChatSync(chatId))
                    .map { com.example.data.model.MessagePayloadOffloadManager.hydrateMessageIfNeeded(it, context) }
                    .filter { it.chatId == chatId && !it.isDeleted && it.hasPersistableContent }
                    .sortedWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })
            } catch (_: Throwable) {
                stabilizedHot
            }

            val nonSuppressedSnapshot = ensureStableUniqueIds(
                fullDbSnapshot.filter { !isTurnSuppressedFromTransientBuffer(chatId, it) }
            )
            synchronized(allCachedMessagesForCurrentChat) {
                allCachedMessagesForCurrentChat.clear()
                allCachedMessagesForCurrentChat.addAll(nonSuppressedSnapshot)
            }
            syncBuffersFromSnapshot(chatId, nonSuppressedSnapshot)

            if (nonSuppressedSnapshot.isNotEmpty()) {
                writeDiskCacheFileSync(chatId)
            }

            val effectivePreserveJump = preserveJumpHydration ||
                (jumpHydratedChatId == chatId && hasExpandedOlderHistory && _hotMessages.value.isNotEmpty())
            val hydratedWindow = if (effectivePreserveJump) {
                val existingIds = _hotMessages.value.map { it.id }.toHashSet()
                val mergedJump = (_hotMessages.value + nonSuppressedSnapshot.filter { it.id !in existingIds })
                    .distinctBy { if (it.id > 0L) "id:${it.id}" else "ts:${it.timestamp}:${it.sender}" }
                    .sortedWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })
                ensureStableUniqueIds(mergedJump)
            } else {
                stabilizedHot
            }
            val effectiveOldestTs = hydratedWindow.firstOrNull()?.timestamp ?: oldestTs
            updateOldestTimestamp(effectiveOldestTs)
            val totalCount = maxOf(nonSuppressedSnapshot.size, hydratedWindow.size + olderCountInDb)
            val hasMoreOlder = if (effectivePreserveJump) {
                nonSuppressedSnapshot.size > hydratedWindow.size
            } else {
                olderCountInDb > 0 || fullDbSnapshot.size > hydratedWindow.size
            }

            _hotMessages.value = hydratedWindow
            _hasMoreOlderMessages.value = hasMoreOlder
            updateMetrics(
                hotList = hydratedWindow,
                totalDiskCount = if ((flushFloorTimestampByChat[chatId] ?: 0L) > 0L && nonSuppressedSnapshot.isEmpty()) 0 else totalCount,
                statusOverride = if (hasMoreOlder) {
                    "Preloaded & Warm (${hydratedWindow.size} in RAM, ${(totalCount - hydratedWindow.size).coerceAtLeast(0)} on Disk)"
                } else {
                    "Preloaded & Warm"
                }
            )
        } catch (e: Exception) {
            Log.e(TAG, "Preload failed for chat $chatId", e)
            _bufferMetrics.value = _bufferMetrics.value.copy(
                preloadStatus = "Ready (Fallback mode)"
            )
        }
    }

    /**
     * Hydrates a specific search-jump slice (containing an older target message and all newer turns)
     * into the visible RAM window without being truncated down to [hotBufferSizeLimit].
     */
    fun injectHydratedMessagesForJump(chatId: Long, hydratedMessages: List<ChatMessage>) {
        if (chatId <= 0L || hydratedMessages.isEmpty()) return
        currentChatId = chatId
        hasExpandedOlderHistory = true
        jumpHydratedChatId = chatId
        val stabilized = ensureStableUniqueIds(
            hydratedMessages
                .filter { it.chatId == chatId && !it.isDeleted && it.hasPersistableContent }
                .sortedWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })
        )
        if (stabilized.isEmpty()) return
        synchronized(allCachedMessagesForCurrentChat) {
            val merged = (allCachedMessagesForCurrentChat + stabilized)
                .distinctBy { if (it.id > 0L) "id:${it.id}" else "ts:${it.timestamp}:${it.sender}" }
                .sortedWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })
            allCachedMessagesForCurrentChat = merged.toMutableList()
        }
        _hotMessages.value = stabilized
        updateOldestTimestamp(stabilized.firstOrNull()?.timestamp)
        _hasMoreOlderMessages.value = true
        updateMetrics(hotList = stabilized, totalDiskCount = stabilized.size, statusOverride = "Hydrated for jump (${stabilized.size} msgs)")
    }

    /**
     * Detaches the active chat session from RAM, immediately purging in-memory message
     * buffers and resetting keyset pagination state to prevent cross-session memory bleeding.
     */
    fun detachChat() {
        currentChatId = null
        hasExpandedOlderHistory = false
        jumpHydratedChatId = null
        updateOldestTimestamp(null)
        synchronized(allCachedMessagesForCurrentChat) {
            allCachedMessagesForCurrentChat.clear()
        }
        synchronized(bufferStateLock) {
            activeTurnsBuffer.clear()
            rollingUserTurnsBuffer.clear()
        }
        _hotMessages.value = emptyList()
        _hasMoreOlderMessages.value = false
        _isLoadingOlder.value = false
        _bufferMetrics.value = BufferMetrics(
            hotMemoryCount = 0,
            totalDiskCount = 0,
            diskCacheSizeBytes = 0L,
            incomingDiskCount = 0,
            outgoingDiskCount = 0,
            incomingDiskSizeBytes = 0L,
            outgoingDiskSizeBytes = 0L,
            hotBufferSizeLimit = hotBufferSizeLimit,
            userTurnBufferLimit = userTurnBufferLimit,
            bufferedUserTurnsCount = 0,
            bufferedUserCharsCount = 0,
            maxUserBufferChars = MAX_USER_BUFFER_CHARS,
            isPreloaded = false,
            preloadStatus = "Detached",
            fifoEvictedCount = _evictedCacheEntities.value.size,
            maxBufferTurns = maxBufferTurns,
            activeTurnCount = 0,
            activeBufferCharsCount = 0,
            lowWatermarkTurns = resolveLowWatermarkForCeiling(maxBufferTurns),
            highWatermarkTurns = resolveHighWatermarkForCeiling(maxBufferTurns),
            lowWatermarkChars = LOW_WATERMARK_CHARS,
            highWatermarkChars = HIGH_WATERMARK_CHARS,
            pinnedTurnsCount = 0,
            watermarkDrainEventsCount = watermarkDrainEventsCount,
            lastDrainedTurnsCount = lastDrainedTurnsCount
        )
    }

    /**
     * Updates the full cache and slides the active 30-item hot UI window while keeping the 100-turn
     * active RAM buffer synchronized and preventing evicted/flushed turns from re-hydrating.
     */
    fun updateFullMessageList(chatId: Long, messages: List<ChatMessage>) {
        if (currentChatId != null && currentChatId != chatId) {
            return
        }
        currentChatId = chatId
        val fullChronological = ensureStableUniqueIds(
            messages
                .filter { it.chatId == chatId && !it.isDeleted && it.hasPersistableContent }
                .sortedWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })
        )
        val nonSuppressed = fullChronological.filter { !isTurnSuppressedFromTransientBuffer(chatId, it) }

        synchronized(allCachedMessagesForCurrentChat) {
            allCachedMessagesForCurrentChat = nonSuppressed.toMutableList()
        }
        syncBuffersFromSnapshot(chatId, nonSuppressed)

        if (!hasExpandedOlderHistory && fullChronological.size > hotBufferSizeLimit) {
            val overflowEvicted = fullChronological.dropLast(hotBufferSizeLimit)
            evictionScope.launch {
                persistEvictedMessagesToSqlite(overflowEvicted)
            }
        }

        if (nonSuppressed.isNotEmpty()) {
            writeDiskCacheFileSync(chatId)
        }

        // For UI display, if chat was flushed and no new messages arrived yet, keep hot RAM empty;
        // otherwise render the newest hot window from fullChronological so active chat stays responsive.
        val floorTs = flushFloorTimestampByChat[chatId] ?: 0L
        if (floorTs > 0L && nonSuppressed.isEmpty()) {
            _hotMessages.value = emptyList()
            updateOldestTimestamp(fullChronological.lastOrNull()?.timestamp?.plus(1L))
            _hasMoreOlderMessages.value = fullChronological.isNotEmpty()
            updateMetrics(hotList = emptyList(), totalDiskCount = 0, statusOverride = "RAM & Disk Buffer Flushed (0 turns)")
        } else {
            val displaySource = if (floorTs > 0L) nonSuppressed else fullChronological
            val targetWindowSize = if (hasExpandedOlderHistory) {
                maxOf(_hotMessages.value.size, hotBufferSizeLimit).coerceAtMost(displaySource.size.coerceAtLeast(hotBufferSizeLimit))
            } else {
                hotBufferSizeLimit
            }
            val hotList = ensureStableUniqueIds(displaySource.takeLast(targetWindowSize))
            _hotMessages.value = hotList
            updateOldestTimestamp(hotList.firstOrNull()?.timestamp)
            _hasMoreOlderMessages.value = fullChronological.size > hotList.size
            updateMetrics(hotList = hotList, totalDiskCount = nonSuppressed.size)
        }
    }

    /**
     * Appends a newly sent or received message to the 30-message UI viewport AND the 100-turn
     * active RAM context buffer. When active turns hit [HIGH_WATERMARK_TURNS] (80), drains oldest
     * non-pinned turns down to [LOW_WATERMARK_TURNS] (50) and writes synchronously to disk cache.
     */
    fun appendMessage(message: ChatMessage) {
        if (currentChatId != null && currentChatId != message.chatId) {
            return
        }
        if (!message.hasPersistableContent) {
            return
        }
        if (currentChatId == null && message.chatId > 0L) {
            currentChatId = message.chatId
        }
        val chatId = message.chatId.takeIf { it > 0L } ?: currentChatId ?: 0L

        synchronized(allCachedMessagesForCurrentChat) {
            if (message.id > 0L) {
                allCachedMessagesForCurrentChat.removeAll { it.id == message.id }
            }
            allCachedMessagesForCurrentChat.removeAll {
                it.chatId == message.chatId &&
                    it.timestamp == message.timestamp &&
                    it.sender.equals(message.sender, ignoreCase = true)
            }
            allCachedMessagesForCurrentChat.add(message)
            allCachedMessagesForCurrentChat.sortWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })
        }

        val drainedOnWatermark = appendTurnToActiveAndUserBuffers(message)

        val currentHot = _hotMessages.value.toMutableList()
        if (message.id > 0L) {
            currentHot.removeAll { it.id == message.id }
        }
        currentHot.removeAll {
            it.chatId == message.chatId &&
                it.timestamp == message.timestamp &&
                it.sender.equals(message.sender, ignoreCase = true)
        }
        currentHot.add(message)
        currentHot.sortWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })

        val effectiveWindowCap = if (hasExpandedOlderHistory) {
            maxOf(currentHot.size, hotBufferSizeLimit)
        } else {
            hotBufferSizeLimit
        }

        val fifoEvictedMessages = if (currentHot.size > effectiveWindowCap) {
            currentHot.dropLast(effectiveWindowCap)
        } else {
            emptyList()
        }

        val updatedHot = ensureStableUniqueIds(currentHot.takeLast(effectiveWindowCap))
        _hotMessages.value = updatedHot
        updateOldestTimestamp(updatedHot.firstOrNull()?.timestamp)

        if (fifoEvictedMessages.isNotEmpty()) {
            evictionScope.launch {
                persistEvictedMessagesToSqlite(fifoEvictedMessages)
            }
        }

        if (chatId > 0L) {
            if (drainedOnWatermark) {
                writeDiskCacheFileSync(chatId)
            } else {
                writeDiskCacheFileSync(chatId)
            }
        }

        val activeBufferedCount = synchronized(bufferStateLock) { activeTurnsBuffer.size }
        val totalCached = synchronized(allCachedMessagesForCurrentChat) { allCachedMessagesForCurrentChat.size }
        _hasMoreOlderMessages.value = totalCached > updatedHot.size || fifoEvictedMessages.isNotEmpty()
        updateMetrics(
            hotList = updatedHot,
            totalDiskCount = maxOf(activeBufferedCount, totalCached)
        )
    }

    /**
     * Suspend variant of [appendMessage] that awaits SQLite persistence of any FIFO-evicted
     * messages (when message #31+ arrives) and returns the newly persisted [ChatCacheEntity] list.
     */
    suspend fun appendMessageWithFifoEviction(message: ChatMessage): List<ChatCacheEntity> =
        withContext(Dispatchers.IO) {
            if (currentChatId != null && currentChatId != message.chatId) {
                return@withContext emptyList()
            }
            if (!message.hasPersistableContent) {
                return@withContext emptyList()
            }
            if (currentChatId == null && message.chatId > 0L) {
                currentChatId = message.chatId
            }
            val chatId = message.chatId.takeIf { it > 0L } ?: currentChatId ?: 0L

            synchronized(allCachedMessagesForCurrentChat) {
                if (message.id > 0L) {
                    allCachedMessagesForCurrentChat.removeAll { it.id == message.id }
                }
                allCachedMessagesForCurrentChat.removeAll {
                    it.chatId == message.chatId &&
                        it.timestamp == message.timestamp &&
                        it.sender.equals(message.sender, ignoreCase = true)
                }
                allCachedMessagesForCurrentChat.add(message)
                allCachedMessagesForCurrentChat.sortWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })
            }
            appendTurnToActiveAndUserBuffers(message)

            val currentHot = _hotMessages.value.toMutableList()
            if (message.id > 0L) {
                currentHot.removeAll { it.id == message.id }
            }
            currentHot.removeAll {
                it.chatId == message.chatId &&
                    it.timestamp == message.timestamp &&
                    it.sender.equals(message.sender, ignoreCase = true)
            }
            currentHot.add(message)
            currentHot.sortWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })

            val effectiveWindowCap = if (hasExpandedOlderHistory) {
                maxOf(currentHot.size, hotBufferSizeLimit)
            } else {
                hotBufferSizeLimit
            }

            val fifoEvictedMessages = if (currentHot.size > effectiveWindowCap) {
                currentHot.dropLast(effectiveWindowCap)
            } else {
                emptyList()
            }

            val updatedHot = ensureStableUniqueIds(currentHot.takeLast(effectiveWindowCap))
            _hotMessages.value = updatedHot
            updateOldestTimestamp(updatedHot.firstOrNull()?.timestamp)

            val persistedEntities = if (fifoEvictedMessages.isNotEmpty()) {
                persistEvictedMessagesToSqlite(fifoEvictedMessages)
            } else {
                emptyList()
            }

            if (chatId > 0L) {
                writeDiskCacheFileSync(chatId)
            }

            val activeBufferedCount = synchronized(bufferStateLock) { activeTurnsBuffer.size }
            val totalCached = synchronized(allCachedMessagesForCurrentChat) { allCachedMessagesForCurrentChat.size }
            _hasMoreOlderMessages.value = totalCached > updatedHot.size || persistedEntities.isNotEmpty()
            updateMetrics(hotList = updatedHot, totalDiskCount = maxOf(activeBufferedCount, totalCached))
            persistedEntities
        }

    fun updateMessage(message: ChatMessage) {
        if (currentChatId != null && currentChatId != message.chatId) {
            return
        }

        synchronized(allCachedMessagesForCurrentChat) {
            val index = allCachedMessagesForCurrentChat.indexOfFirst { it.id == message.id }
            if (index != -1) {
                allCachedMessagesForCurrentChat[index] = message
            }
        }

        val currentHot = _hotMessages.value.toMutableList()
        val hotIndex = currentHot.indexOfFirst { it.id == message.id }
        if (hotIndex != -1) {
            currentHot[hotIndex] = message
            _hotMessages.value = currentHot
        }

        appendTurnToActiveAndUserBuffers(message)
        currentChatId?.let { id ->
            writeDiskCacheFileSync(id)
        }
        refreshMetricsSnapshot()
    }

    suspend fun loadOlderMessagesChunk() = withContext(Dispatchers.IO) {
        if (_isLoadingOlder.value || !_hasMoreOlderMessages.value) return@withContext
        val chatId = currentChatId ?: return@withContext
        val currentHot = _hotMessages.value
        val beforeTs = oldestLoadedTimestamp ?: currentHot.firstOrNull()?.timestamp ?: Long.MAX_VALUE

        _isLoadingOlder.value = true
        try {
            val dbOlderDesc = try {
                messageDao?.getMessagesBefore(
                    chatId = chatId,
                    beforeTimestamp = beforeTs,
                    limit = hotBufferSizeLimit
                ) ?: chatDao.getMessagesBefore(
                    chatId = chatId,
                    beforeTimestamp = beforeTs,
                    limit = hotBufferSizeLimit
                )
            } catch (_: Throwable) {
                emptyList()
            }

            val sqliteCacheOlderDesc = try {
                val fromGemiDb = GemiLocalDatabase.getDatabase(context).chatDao()
                    .getCachedMessagesBeforeTimestamp(
                        chatId = chatId,
                        beforeTimestamp = beforeTs,
                        limit = hotBufferSizeLimit
                    )
                val fromAppDao = runCatching {
                    chatDao.getCachedMessagesBeforeTimestamp(
                        chatId = chatId,
                        beforeTimestamp = beforeTs,
                        limit = hotBufferSizeLimit
                    )
                }.getOrDefault(emptyList())
                (fromGemiDb + fromAppDao)
                    .distinctBy { "${it.id}_${it.timestamp}" }
                    .map { it.toChatMessage() }
            } catch (_: Throwable) {
                emptyList()
            }

            val mergedOlderSource = (dbOlderDesc + sqliteCacheOlderDesc)
                .distinctBy { "${it.id}_${it.timestamp}_${it.sender}" }
                .map { com.example.data.model.MessagePayloadOffloadManager.hydrateMessageIfNeeded(it, context) }

            val olderChronological = if (mergedOlderSource.isNotEmpty()) {
                mergedOlderSource
                    .filter { it.chatId == chatId && !it.isDeleted && it.hasPersistableContent }
                    .sortedWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })
                    .takeLast(hotBufferSizeLimit)
            } else {
                synchronized(allCachedMessagesForCurrentChat) {
                    allCachedMessagesForCurrentChat
                        .filter { it.timestamp < beforeTs }
                        .takeLast(hotBufferSizeLimit)
                }
            }

            if (olderChronological.isEmpty()) {
                _hasMoreOlderMessages.value = false
                return@withContext
            }

            val existingIds = currentHot.map { it.id }.toHashSet()
            val deduplicatedOlder = olderChronological.filter { older ->
                (older.id <= 0L || older.id !in existingIds) &&
                    currentHot.none { existing ->
                        existing.timestamp == older.timestamp &&
                            existing.sender.equals(older.sender, ignoreCase = true)
                    }
            }

            val combined = ensureStableUniqueIds(
                (deduplicatedOlder + currentHot)
                    .sortedWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })
            )
            val newOldestTs = combined.firstOrNull()?.timestamp
            updateOldestTimestamp(newOldestTs)
            hasExpandedOlderHistory = true

            val remainingOlderInDb = if (newOldestTs != null) {
                val mainRemaining = try {
                    messageDao?.countMessagesBefore(chatId, newOldestTs)
                        ?: chatDao.countMessagesBefore(chatId, newOldestTs)
                } catch (_: Throwable) {
                    0
                }
                val sqliteRemaining = try {
                    GemiLocalDatabase.getDatabase(context).chatDao()
                        .getCachedMessagesBeforeTimestamp(chatId, newOldestTs, 1).size
                } catch (_: Throwable) {
                    0
                }
                maxOf(mainRemaining, sqliteRemaining)
            } else {
                0
            }
            val remainingOlderInCache = synchronized(allCachedMessagesForCurrentChat) {
                if (newOldestTs != null) {
                    allCachedMessagesForCurrentChat.count { it.timestamp < newOldestTs }
                } else {
                    0
                }
            }
            val hasMore = remainingOlderInDb > 0 || remainingOlderInCache > 0

            val totalKnown = maxOf(
                synchronized(allCachedMessagesForCurrentChat) { allCachedMessagesForCurrentChat.size },
                combined.size + maxOf(remainingOlderInDb, remainingOlderInCache)
            )

            _hotMessages.value = combined
            _hasMoreOlderMessages.value = hasMore
            updateMetrics(
                hotList = combined,
                totalDiskCount = totalKnown,
                statusOverride = "Paged (${combined.size}/$totalKnown in RAM)"
            )
        } finally {
            _isLoadingOlder.value = false
        }
    }

    private fun refreshHotWindowFromCache() {
        val snapshot = synchronized(allCachedMessagesForCurrentChat) {
            allCachedMessagesForCurrentChat.toList()
        }
        val total = snapshot.size
        val targetWindowSize = if (hasExpandedOlderHistory) {
            maxOf(_hotMessages.value.size, hotBufferSizeLimit).coerceAtMost(total.coerceAtLeast(hotBufferSizeLimit))
        } else {
            hotBufferSizeLimit
        }
        val hotList = ensureStableUniqueIds(
            if (total <= targetWindowSize) {
                snapshot
            } else {
                snapshot.takeLast(targetWindowSize)
            }
        )

        _hotMessages.value = hotList
        updateOldestTimestamp(hotList.firstOrNull()?.timestamp)
        _hasMoreOlderMessages.value = total > hotList.size
        updateMetrics(hotList = hotList, totalDiskCount = total)
    }

    private fun refreshMetricsSnapshot() {
        val currentHot = _hotMessages.value
        val activeCount = synchronized(bufferStateLock) { activeTurnsBuffer.size }
        val cachedSize = synchronized(allCachedMessagesForCurrentChat) { allCachedMessagesForCurrentChat.size }
        updateMetrics(
            hotList = currentHot,
            totalDiskCount = maxOf(activeCount, cachedSize)
        )
    }

    private fun updateMetrics(
        hotList: List<ChatMessage>,
        totalDiskCount: Int,
        statusOverride: String? = null
    ) {
        val incomingFile = currentChatId?.let { getIncomingCacheFile(it) }
        val outgoingFile = currentChatId?.let { getOutgoingCacheFile(it) }
        val incomingSize = if (incomingFile != null && incomingFile.exists()) incomingFile.length() else 0L
        val outgoingSize = if (outgoingFile != null && outgoingFile.exists()) outgoingFile.length() else 0L
        val totalFileSize = incomingSize + outgoingSize

        val (
            rollingUserCount,
            rollingUserChars,
            currentTurnLimit,
            activeTurnsSnapshot,
            currentMaxBufferTurns,
            drainEvents,
            lastDrained
        ) = synchronized(bufferStateLock) {
            MetricsLockSnapshot(
                rollingUserCount = rollingUserTurnsBuffer.size,
                rollingUserChars = rollingUserTurnsBuffer.sumOf { it.content.length },
                currentTurnLimit = userTurnBufferLimit,
                activeTurns = activeTurnsBuffer.toList(),
                currentMaxBufferTurns = maxBufferTurns,
                drainEvents = watermarkDrainEventsCount,
                lastDrained = lastDrainedTurnsCount
            )
        }

        val activeCount = activeTurnsSnapshot.size
        val activeChars = activeTurnsSnapshot.sumOf { it.content.length }
        val incomingCount = activeTurnsSnapshot.count { !it.sender.equals("user", ignoreCase = true) }
        val pinnedCount = activeTurnsSnapshot.count { isTurnPinned(it) }
        val lowTurns = resolveLowWatermarkForCeiling(currentMaxBufferTurns)
        val highTurns = resolveHighWatermarkForCeiling(currentMaxBufferTurns)

        val resolvedStatus = statusOverride ?: if (totalDiskCount > hotList.size) {
            "Buffered ($activeCount/$currentMaxBufferTurns turns in RAM)"
        } else {
            "Optimal ($activeCount/$currentMaxBufferTurns turns in RAM)"
        }

        _bufferMetrics.value = _bufferMetrics.value.copy(
            hotMemoryCount = hotList.size,
            totalDiskCount = totalDiskCount,
            diskCacheSizeBytes = totalFileSize,
            incomingDiskCount = incomingCount,
            outgoingDiskCount = rollingUserCount,
            incomingDiskSizeBytes = incomingSize,
            outgoingDiskSizeBytes = outgoingSize,
            hotBufferSizeLimit = hotBufferSizeLimit,
            userTurnBufferLimit = currentTurnLimit,
            bufferedUserTurnsCount = rollingUserCount,
            bufferedUserCharsCount = rollingUserChars,
            maxUserBufferChars = MAX_USER_BUFFER_CHARS,
            isPreloaded = true,
            preloadStatus = resolvedStatus,
            maxBufferTurns = currentMaxBufferTurns,
            activeTurnCount = activeCount,
            activeBufferCharsCount = activeChars,
            lowWatermarkTurns = lowTurns,
            highWatermarkTurns = highTurns,
            lowWatermarkChars = LOW_WATERMARK_CHARS,
            highWatermarkChars = HIGH_WATERMARK_CHARS,
            pinnedTurnsCount = pinnedCount,
            watermarkDrainEventsCount = drainEvents,
            lastDrainedTurnsCount = lastDrained
        )
    }

    private data class MetricsLockSnapshot(
        val rollingUserCount: Int,
        val rollingUserChars: Int,
        val currentTurnLimit: Int,
        val activeTurns: List<ChatMessage>,
        val currentMaxBufferTurns: Int,
        val drainEvents: Int,
        val lastDrained: Int
    )

    internal fun getIncomingCacheFile(chatId: Long): File {
        return File(cacheDir, "chat_cache_incoming_$chatId.json")
    }

    internal fun getOutgoingCacheFile(chatId: Long): File {
        return File(cacheDir, "chat_cache_outgoing_$chatId.json")
    }

    fun getDiskCachedMessagesForChat(chatId: Long): List<ChatMessage> {
        return readDiskCacheFile(chatId).orEmpty()
    }

    /**
     * Synchronously writes the current trimmed [activeTurnsBuffer] & [rollingUserTurnsBuffer]
     * to `chat_cache_incoming_<chatId>.json` and `chat_cache_outgoing_<chatId>.json` so that
     * watermark-drained or flushed turns never remain on disk or re-hydrate.
     */
    private fun writeDiskCacheFileSync(chatId: Long) {
        if (chatId <= 0L) return
        synchronized(diskWriteLock) {
            try {
                val (activeSnapshot, rollingSnapshot) = synchronized(bufferStateLock) {
                    activeTurnsBuffer.toList() to rollingUserTurnsBuffer.toList()
                }
                val incomingMessages = activeSnapshot
                    .filter { !it.sender.equals("user", ignoreCase = true) }
                    .takeLast(MAX_DISK_CACHE_MESSAGES_PER_STREAM)
                val outgoingMessages = if (activeSnapshot.isNotEmpty()) {
                    activeSnapshot
                        .filter { it.sender.equals("user", ignoreCase = true) }
                        .takeLast(maxBufferTurns)
                } else {
                    rollingSnapshot
                }

                writeMessagesToFile(getIncomingCacheFile(chatId), incomingMessages)
                writeMessagesToFile(getOutgoingCacheFile(chatId), outgoingMessages)
                val legacy = File(cacheDir, "chat_cache_$chatId.json")
                if (legacy.exists()) legacy.delete()
            } catch (e: Throwable) {
                Log.w(TAG, "Failed to synchronously write disk cache files", e)
            }
        }
    }

    private fun writeDiskCacheFileAsync(chatId: Long, messages: List<ChatMessage>) {
        if (chatId <= 0L) return
        synchronized(diskWriteLock) {
            try {
                val snapshot = messages.filter { !isTurnSuppressedFromTransientBuffer(chatId, it) }
                val incomingMessages = snapshot
                    .filter { !it.sender.equals("user", ignoreCase = true) }
                    .takeLast(MAX_DISK_CACHE_MESSAGES_PER_STREAM)
                val outgoingMessages = synchronized(bufferStateLock) {
                    if (activeTurnsBuffer.isNotEmpty()) {
                        activeTurnsBuffer.filter { it.sender.equals("user", ignoreCase = true) }
                    } else if (rollingUserTurnsBuffer.isNotEmpty()) {
                        rollingUserTurnsBuffer.toList()
                    } else {
                        snapshot
                            .filter { it.sender.equals("user", ignoreCase = true) }
                            .takeLast(userTurnBufferLimit)
                            .map { sanitizeTurnForBuffer(it) }
                    }
                }

                writeMessagesToFile(getIncomingCacheFile(chatId), incomingMessages)
                writeMessagesToFile(getOutgoingCacheFile(chatId), outgoingMessages)
            } catch (e: Throwable) {
                Log.w(TAG, "Failed to write disk cache files", e)
            }
        }
    }

    private fun writeMessagesToFile(file: File, messages: List<ChatMessage>) {
        try {
            if (!cacheDir.exists()) cacheDir.mkdirs()
            val jsonArray = JSONArray()
            val fallbackNow = System.currentTimeMillis().coerceAtLeast(1L)
            messages.forEachIndexed { index, msg ->
                try {
                    val validTimestamp = if (msg.timestamp > 0L) msg.timestamp else fallbackNow + index
                    val obj = JSONObject().apply {
                        put("id", if (msg.id > 0L) msg.id else (fallbackNow + index))
                        put("chatId", msg.chatId)
                        put("sender", msg.sender.ifBlank { "gemini" })
                        put("content", msg.content)
                        put("timestamp", validTimestamp)
                        put("triggeredByWakeWord", msg.triggeredByWakeWord)
                    }
                    jsonArray.put(obj)
                } catch (_: Throwable) {
                }
            }
            val payload = jsonArray.toString()
            val tempFile = File(cacheDir, "${file.name}.tmp")
            tempFile.writeText(payload)
            if (!tempFile.renameTo(file)) {
                file.writeText(payload)
                tempFile.delete()
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Failed writing cache file ${file.name}", e)
        }
    }

    internal fun readDiskCacheFile(chatId: Long): List<ChatMessage>? {
        return try {
            val incomingFile = getIncomingCacheFile(chatId)
            val outgoingFile = getOutgoingCacheFile(chatId)
            val legacyFile = File(cacheDir, "chat_cache_$chatId.json")

            val list = mutableListOf<ChatMessage>()
            if (incomingFile.exists()) {
                readMessagesFromFile(incomingFile)?.let { list.addAll(it) }
            }
            if (outgoingFile.exists()) {
                readMessagesFromFile(outgoingFile)?.let { list.addAll(it) }
            }

            if (list.isEmpty() && legacyFile.exists()) {
                readMessagesFromFile(legacyFile)?.let { list.addAll(it) }
            }

            val filtered = list
                .filter { !isTurnSuppressedFromTransientBuffer(chatId, it) }
                .sortedWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })
            if (filtered.isNotEmpty()) filtered else null
        } catch (e: Throwable) {
            Log.w(TAG, "Failed reading disk cache for chat $chatId", e)
            null
        }
    }

    private fun readMessagesFromFile(file: File): List<ChatMessage>? {
        if (!file.exists()) return null
        return try {
            val jsonString = file.readText()
            if (jsonString.isBlank()) return emptyList()
            val jsonArray = JSONArray(jsonString)
            val list = mutableListOf<ChatMessage>()
            val fallbackNow = System.currentTimeMillis().coerceAtLeast(1L)
            for (i in 0 until jsonArray.length()) {
                try {
                    val obj = jsonArray.optJSONObject(i) ?: continue
                    val rawTimestamp = obj.optLong("timestamp", 0L)
                    val resolvedTimestamp = if (rawTimestamp > 0L) rawTimestamp else (fallbackNow + i)
                    val rawId = obj.optLong("id", 0L)
                    val resolvedId = if (rawId > 0L) rawId else (resolvedTimestamp + i)
                    val sender = obj.optString("sender", "gemini").ifBlank { "gemini" }
                    val content = obj.optString("content", "")
                    list.add(
                        ChatMessage(
                            id = resolvedId,
                            chatId = obj.optLong("chatId", 0L),
                            sender = sender,
                            content = content,
                            timestamp = resolvedTimestamp,
                            triggeredByWakeWord = obj.optBoolean("triggeredByWakeWord", false)
                        )
                    )
                } catch (_: Throwable) {
                }
            }
            list
        } catch (e: Throwable) {
            Log.w(TAG, "Corrupted cache file ${file.name}, deleting to recover", e)
            try {
                file.delete()
            } catch (_: Throwable) {
            }
            null
        }
    }

    fun repairOrClearCorruptedDiskCaches(): Int {
        var removedCount = 0
        try {
            val files = cacheDir.listFiles() ?: return 0
            for (f in files) {
                if (!f.isFile || !f.name.endsWith(".json")) continue
                try {
                    val text = f.readText()
                    if (text.isNotBlank()) {
                        JSONArray(text)
                    }
                } catch (_: Throwable) {
                    try {
                        if (f.delete()) removedCount++
                    } catch (_: Throwable) {
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return removedCount
    }

    fun clearIncomingDiskCache(chatId: Long) {
        try {
            synchronized(diskWriteLock) {
                val file = getIncomingCacheFile(chatId)
                if (file.exists()) file.delete()
            }
            synchronized(allCachedMessagesForCurrentChat) {
                allCachedMessagesForCurrentChat.removeAll { !it.sender.equals("user", ignoreCase = true) }
            }
            synchronized(bufferStateLock) {
                val remaining = activeTurnsBuffer.filter { it.sender.equals("user", ignoreCase = true) }
                activeTurnsBuffer.clear()
                activeTurnsBuffer.addAll(remaining)
            }
            refreshHotWindowFromCache()
        } catch (_: Throwable) {
        }
    }

    fun clearOutgoingDiskCache(chatId: Long) {
        try {
            synchronized(diskWriteLock) {
                val file = getOutgoingCacheFile(chatId)
                if (file.exists()) file.delete()
            }
            synchronized(allCachedMessagesForCurrentChat) {
                allCachedMessagesForCurrentChat.removeAll { it.sender.equals("user", ignoreCase = true) }
            }
            synchronized(bufferStateLock) {
                val remaining = activeTurnsBuffer.filter { !it.sender.equals("user", ignoreCase = true) }
                activeTurnsBuffer.clear()
                activeTurnsBuffer.addAll(remaining)
                rollingUserTurnsBuffer.clear()
            }
            refreshHotWindowFromCache()
        } catch (_: Throwable) {
        }
    }

    /**
     * One-Tap Flush / Empty RAM Buffer Hygiene:
     * Clears both the in-memory rolling/active turn buffers AND transient disk cache JSON files
     * back to `0` transient turns, recording a flush floor timestamp so pre-flush turns never
     * re-hydrate on Room emissions — while keeping saved Room SQLite chats 100% intact.
     */
    fun flushRamAndTransientDiskBuffer(chatId: Long? = currentChatId): Int {
        val targetChatId = chatId ?: currentChatId
        val nowMs = System.currentTimeMillis()
        val maxKnownTimestamp = maxOf(
            nowMs,
            synchronized(bufferStateLock) { activeTurnsBuffer.maxOfOrNull { it.timestamp } ?: 0L },
            synchronized(allCachedMessagesForCurrentChat) { allCachedMessagesForCurrentChat.maxOfOrNull { it.timestamp } ?: 0L },
            _hotMessages.value.maxOfOrNull { it.timestamp } ?: 0L
        )
        if (targetChatId != null && targetChatId > 0L) {
            flushFloorTimestampByChat[targetChatId] = maxKnownTimestamp
            evictedTurnKeysByChat.remove(targetChatId)
        }

        var deletedFiles = 0
        synchronized(diskWriteLock) {
            try {
                val files = cacheDir.listFiles().orEmpty()
                for (f in files) {
                    if (f.isFile && (targetChatId == null || targetChatId <= 0L || f.name.contains("_$targetChatId.") || f.name.endsWith(".json") || f.name.endsWith(".tmp"))) {
                        if (f.delete()) {
                            deletedFiles++
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }

        hasExpandedOlderHistory = false
        updateOldestTimestamp(null)
        synchronized(allCachedMessagesForCurrentChat) {
            allCachedMessagesForCurrentChat.clear()
        }
        synchronized(bufferStateLock) {
            activeTurnsBuffer.clear()
            rollingUserTurnsBuffer.clear()
        }
        _hotMessages.value = emptyList()
        _isLoadingOlder.value = false
        _bufferMetrics.value = BufferMetrics(
            hotMemoryCount = 0,
            totalDiskCount = 0,
            diskCacheSizeBytes = 0L,
            incomingDiskCount = 0,
            outgoingDiskCount = 0,
            incomingDiskSizeBytes = 0L,
            outgoingDiskSizeBytes = 0L,
            hotBufferSizeLimit = hotBufferSizeLimit,
            userTurnBufferLimit = userTurnBufferLimit,
            bufferedUserTurnsCount = 0,
            bufferedUserCharsCount = 0,
            maxUserBufferChars = MAX_USER_BUFFER_CHARS,
            isPreloaded = false,
            preloadStatus = "RAM & Disk Buffer Flushed (0 turns)",
            fifoEvictedCount = _evictedCacheEntities.value.size,
            maxBufferTurns = maxBufferTurns,
            activeTurnCount = 0,
            activeBufferCharsCount = 0,
            lowWatermarkTurns = resolveLowWatermarkForCeiling(maxBufferTurns),
            highWatermarkTurns = resolveHighWatermarkForCeiling(maxBufferTurns),
            lowWatermarkChars = LOW_WATERMARK_CHARS,
            highWatermarkChars = HIGH_WATERMARK_CHARS,
            pinnedTurnsCount = 0,
            watermarkDrainEventsCount = watermarkDrainEventsCount,
            lastDrainedTurnsCount = lastDrainedTurnsCount
        )
        return deletedFiles
    }

    /**
     * Clears all disk buffers (both incoming and outgoing) and resets transient RAM turns for [chatId].
     */
    fun clearDiskCache(chatId: Long) {
        flushRamAndTransientDiskBuffer(chatId)
        _bufferMetrics.value = _bufferMetrics.value.copy(
            preloadStatus = "All Disk Caches Purged"
        )
    }

    /**
     * Clears the active in-memory RAM window and transient disk turn buffer while preserving
     * persistent Room database history.
     */
    fun clear() {
        flushRamAndTransientDiskBuffer(currentChatId)
        _bufferMetrics.value = _bufferMetrics.value.copy(
            hotMemoryCount = 0,
            activeTurnCount = 0,
            bufferedUserTurnsCount = 0,
            hotBufferSizeLimit = hotBufferSizeLimit,
            preloadStatus = "Active RAM Window Cleared (0/$maxBufferTurns turns in RAM)"
        )
    }

    /**
     * Purges all staged ephemeral disk cache JSON files across all chats and clears the active RAM window.
     */
    fun forceResetAndClear(): Int {
        val deletedFiles = flushRamAndTransientDiskBuffer(null)
        _bufferMetrics.value = _bufferMetrics.value.copy(
            preloadStatus = "Ephemeral Disk Cache Purged ($deletedFiles file(s) removed)"
        )
        return deletedFiles
    }
}
