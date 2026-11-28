package com.example.nexus.engine

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Build
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.util.AppSettingsManager
import com.example.util.ChatLogJsonExporter
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

enum class ChatExportFormat(
    val extension: String,
    val mimeType: String,
    val shortLabel: String
) {
    PDF(
        extension = "pdf",
        mimeType = "application/pdf",
        shortLabel = "Formatted PDF"
    ),
    PLAIN_TEXT(
        extension = "txt",
        mimeType = "text/plain",
        shortLabel = "Plain Text (.txt)"
    )
}

/**
 * Formats and exports a [ChatSession] and its chronological [ChatMessage] turns as either
 * a paginated, formatted A4 PDF or a structured UTF-8 plain text (`.txt`) transcript directly
 * from the Nexus Workspace overlay.
 */
object ChatSessionTranscriptExporter {

    private const val EXPORT_SUBDIR = "exports"
    private const val RECENT_EXPORTS_SUBDIR = "recent_chat_exports"
    private const val PREF_RECENT_CHAT_EXPORTS = "nexus_recent_chat_exports_v1"
    private const val PREF_PDF_FONT_STYLE = "nexus_export_pdf_font_style_v1"
    private const val PREF_AUTO_UPLOAD_DRIVE = "nexus_export_auto_upload_drive_v1"
    private const val PREF_GEMI_DRIVE_FOLDER_ID = "nexus_export_gemi_drive_folder_id_v1"
    const val MAX_RECENT_EXPORTS = 5
    private const val MAX_SHARE_EXTRA_TEXT_CHARS = 100_000
    private const val MARGIN_PT = 42f
    private const val USABLE_WIDTH_PT = MultiFormatAndCryptoEngine.A4_WIDTH_PT - (MARGIN_PT * 2f)
    private const val FOOTER_Y_PT = MultiFormatAndCryptoEngine.A4_HEIGHT_PT - 24f
    private const val CONTENT_BOTTOM_LIMIT_PT = MultiFormatAndCryptoEngine.A4_HEIGHT_PT - 48f

    enum class PdfLineKind {
        TITLE,
        META,
        DIVIDER,
        SPEAKER_USER,
        SPEAKER_GEMINI,
        BODY,
        SPACER
    }

    data class PdfStyledLine(
        val kind: PdfLineKind,
        val text: String = "",
        val secondaryText: String = "",
        val heightPt: Float
    )

    data class ExportableChatTurn(
        val id: Long,
        val senderLabel: String,
        val isUser: Boolean,
        val timestampMs: Long,
        val formattedTimestamp: String,
        val bodyText: String
    )

    data class ChatExportPreviewModel(
        val title: String,
        val exportedLabel: String,
        val createdLabel: String?,
        val wakeWord: String,
        val messageCount: Int,
        val turns: List<ExportableChatTurn>,
        val plainTextPreview: String
    )

    data class RecentChatExportEntry(
        val id: String,
        val fileName: String,
        val chatTitle: String,
        val format: ChatExportFormat,
        val messageCount: Int,
        val byteSize: Long,
        val exportedAtMs: Long,
        val filePath: String
    )

    fun filterAndNormalizeMessages(
        messages: List<ChatMessage>,
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<ExportableChatTurn> {
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
            this.timeZone = timeZone
        }
        return messages
            .asSequence()
            .filter { !it.isDeleted }
            .sortedWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })
            .mapNotNull { msg ->
                val cleanText = msg.sanitizedTextContent
                val attachmentLine = if (msg.hasVisibleNonAudioAttachment) {
                    val name = msg.attachmentName?.trim().takeIf { !it.isNullOrBlank() } ?: "Attachment"
                    "[Attachment: $name]"
                } else {
                    ""
                }
                val combinedBody = when {
                    cleanText.isNotBlank() && attachmentLine.isNotBlank() -> "$cleanText\n$attachmentLine"
                    cleanText.isNotBlank() -> cleanText
                    attachmentLine.isNotBlank() -> attachmentLine
                    else -> ""
                }
                if (combinedBody.isBlank()) return@mapNotNull null
                val isUser = msg.sender.equals("user", ignoreCase = true)
                ExportableChatTurn(
                    id = msg.id,
                    senderLabel = if (isUser) "You" else "Gemini",
                    isUser = isUser,
                    timestampMs = msg.timestamp,
                    formattedTimestamp = formatter.format(Date(msg.timestamp.coerceAtLeast(0L))),
                    bodyText = combinedBody
                )
            }
            .toList()
    }

    fun resolveChatDisplayTitle(chat: ChatSession?): String {
        return chat?.title?.trim()?.takeIf { it.isNotBlank() } ?: "Current Chat Session"
    }

    /**
     * Generates an intelligent default export filename prefixed with a timestamp and a
     * concise topic summary derived from the opening messages of the chat session
     * (for example, `2026-11-27_12-39-06_Nexus_Export_Requirements.pdf`).
     */
    fun buildSuggestedExportFileName(
        chatTitle: String? = null,
        format: ChatExportFormat,
        timestampMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        messages: List<ChatMessage> = emptyList()
    ): String {
        return IntelligentExportFileNamer.buildChatExportFileName(
            chatTitle = chatTitle,
            messages = messages,
            format = format,
            timestampMs = timestampMs,
            timeZone = timeZone
        )
    }

    fun buildPreviewModel(
        chat: ChatSession?,
        messages: List<ChatMessage>,
        exportedAtMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): ChatExportPreviewModel {
        val title = resolveChatDisplayTitle(chat)
        val turns = filterAndNormalizeMessages(messages, timeZone)
        val exportFormatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).apply {
            this.timeZone = timeZone
        }
        val exportedLabel = exportFormatter.format(Date(exportedAtMs.coerceAtLeast(0L)))
        val createdLabel = if (chat != null && chat.createdAt > 0L) {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
                this.timeZone = timeZone
            }.format(Date(chat.createdAt))
        } else {
            null
        }
        val wakeWord = chat?.wakeWord?.trim().orEmpty()
        val plainText = formatChatToPlainText(
            chat = chat,
            messages = messages,
            exportedAtMs = exportedAtMs,
            timeZone = timeZone
        )
        return ChatExportPreviewModel(
            title = title,
            exportedLabel = exportedLabel,
            createdLabel = createdLabel,
            wakeWord = wakeWord,
            messageCount = turns.size,
            turns = turns,
            plainTextPreview = plainText
        )
    }

    fun formatChatToPlainText(
        chat: ChatSession?,
        messages: List<ChatMessage>,
        exportedAtMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val title = resolveChatDisplayTitle(chat)
        val turns = filterAndNormalizeMessages(messages, timeZone)
        val exportFormatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).apply {
            this.timeZone = timeZone
        }
        val exportedLabel = exportFormatter.format(Date(exportedAtMs.coerceAtLeast(0L)))
        val wakeWord = chat?.wakeWord?.trim().orEmpty()

        val sb = StringBuilder()
        sb.appendLine("============================================================")
        sb.appendLine(title)
        sb.appendLine("============================================================")
        sb.appendLine("Exported: $exportedLabel")
        sb.appendLine("Messages: ${turns.size}")
        if (wakeWord.isNotBlank()) {
            sb.appendLine("Wake Phrase: $wakeWord")
        }
        if (chat != null && chat.createdAt > 0L) {
            val createdLabel = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
                this.timeZone = timeZone
            }.format(Date(chat.createdAt))
            sb.appendLine("Created: $createdLabel")
        }
        sb.appendLine("------------------------------------------------------------")
        sb.appendLine()

        if (turns.isEmpty()) {
            sb.appendLine("No messages recorded in this chat session yet.")
        } else {
            turns.forEachIndexed { index, turn ->
                sb.appendLine("[${turn.formattedTimestamp}] ${turn.senderLabel}:")
                sb.appendLine(turn.bodyText)
                if (index < turns.lastIndex) {
                    sb.appendLine()
                }
            }
        }
        return sb.toString()
    }

    fun formatChatToPaginatedA4PdfBytes(
        chat: ChatSession?,
        messages: List<ChatMessage>,
        exportedAtMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        fontStyle: PdfFontStyle = PdfFontStyle.SANS_SERIF,
        authorName: String? = null,
        onProgress: ((Float, String) -> Unit)? = null
    ): ByteArray {
        val title = resolveChatDisplayTitle(chat)
        val turns = filterAndNormalizeMessages(messages, timeZone)
        onProgress?.invoke(0.10f, "Preparing ${turns.size} messages…")
        val exportFormatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
            this.timeZone = timeZone
        }
        val exportedLabel = exportFormatter.format(Date(exportedAtMs.coerceAtLeast(0L)))
        val wakeWord = chat?.wakeWord?.trim().orEmpty()
        val metadata = PdfMetadataEngine.buildChatPdfMetadata(
            chat = chat,
            messages = messages,
            fontStyle = fontStyle,
            exportedAtMs = exportedAtMs,
            timeZone = timeZone,
            authorOverride = authorName
        )

        val baseFamily = fontStyle.androidTypefaceFamily
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(15, 23, 42)
            textSize = 15f
            typeface = Typeface.create(baseFamily, Typeface.BOLD)
        }
        val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(71, 85, 105)
            textSize = 9.5f
            typeface = Typeface.create(baseFamily, Typeface.NORMAL)
        }
        val userSpeakerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(55, 48, 163)
            textSize = 10.5f
            typeface = Typeface.create(baseFamily, Typeface.BOLD)
        }
        val geminiSpeakerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(15, 118, 110)
            textSize = 10.5f
            typeface = Typeface.create(baseFamily, Typeface.BOLD)
        }
        val timestampPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(100, 116, 139)
            textSize = 9f
            typeface = Typeface.create(baseFamily, Typeface.NORMAL)
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(30, 41, 59)
            textSize = 10.5f
            typeface = Typeface.create(baseFamily, Typeface.NORMAL)
        }
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(100, 116, 139)
            textSize = 8.5f
            typeface = Typeface.create(baseFamily, Typeface.NORMAL)
        }
        val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(203, 213, 225)
            strokeWidth = 1f
        }
        val headerBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(238, 242, 255)
            style = Paint.Style.FILL
        }
        val headerAccentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(67, 56, 202)
            style = Paint.Style.FILL
        }

        onProgress?.invoke(0.24f, "Formatting conversation (${fontStyle.displayLabel})…")
        val styledLines = buildStyledPdfLines(
            title = title,
            exportedLabel = exportedLabel,
            wakeWord = wakeWord,
            turns = turns,
            titlePaint = titlePaint,
            metaPaint = metaPaint,
            bodyPaint = bodyPaint
        )
        val pages = paginateStyledLines(styledLines, title = title)
        val totalPages = pages.size.coerceAtLeast(1)
        onProgress?.invoke(0.38f, "Paginating $totalPages A4 page${if (totalPages == 1) "" else "s"}…")

        val isRobolectricHost = Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
        if (!isRobolectricHost) {
            val document = PdfDocument()
            try {
                pages.forEachIndexed { pageIndex, pageLines ->
                    val pageFraction = 0.38f + (0.56f * ((pageIndex + 1).toFloat() / totalPages.toFloat()))
                    onProgress?.invoke(
                        pageFraction.coerceIn(0.38f, 0.94f),
                        "Rendering PDF page ${pageIndex + 1} of $totalPages…"
                    )
                    val pageInfo = PdfDocument.PageInfo.Builder(
                        MultiFormatAndCryptoEngine.A4_WIDTH_PT,
                        MultiFormatAndCryptoEngine.A4_HEIGHT_PT,
                        pageIndex + 1
                    ).create()
                    val page = document.startPage(pageInfo)
                    val canvas: Canvas = page.canvas
                    canvas.drawColor(Color.WHITE)

                    var y = MARGIN_PT
                    if (pageIndex == 0) {
                        val headerLineCount = pageLines.takeWhile {
                            it.kind == PdfLineKind.TITLE || it.kind == PdfLineKind.META
                        }.size
                        val bannerHeight = (headerLineCount * 17f) + 18f
                        val bannerRect = RectF(
                            MARGIN_PT - 6f,
                            y - 14f,
                            MultiFormatAndCryptoEngine.A4_WIDTH_PT - MARGIN_PT + 6f,
                            y - 14f + bannerHeight
                        )
                        canvas.drawRoundRect(bannerRect, 6f, 6f, headerBgPaint)
                        canvas.drawRect(
                            bannerRect.left,
                            bannerRect.top,
                            bannerRect.left + 4f,
                            bannerRect.bottom,
                            headerAccentPaint
                        )
                    }

                    for (line in pageLines) {
                        when (line.kind) {
                            PdfLineKind.TITLE -> {
                                canvas.drawText(line.text, MARGIN_PT + 6f, y, titlePaint)
                            }
                            PdfLineKind.META -> {
                                canvas.drawText(line.text, MARGIN_PT + 6f, y, metaPaint)
                            }
                            PdfLineKind.DIVIDER -> {
                                canvas.drawLine(
                                    MARGIN_PT,
                                    y - 4f,
                                    MultiFormatAndCryptoEngine.A4_WIDTH_PT - MARGIN_PT,
                                    y - 4f,
                                    dividerPaint
                                )
                            }
                            PdfLineKind.SPEAKER_USER -> {
                                canvas.drawText(line.text, MARGIN_PT, y, userSpeakerPaint)
                                val speakerWidth = safeMeasureText(userSpeakerPaint, line.text)
                                canvas.drawText(
                                    "  •  ${line.secondaryText}",
                                    MARGIN_PT + speakerWidth,
                                    y,
                                    timestampPaint
                                )
                            }
                            PdfLineKind.SPEAKER_GEMINI -> {
                                canvas.drawText(line.text, MARGIN_PT, y, geminiSpeakerPaint)
                                val speakerWidth = safeMeasureText(geminiSpeakerPaint, line.text)
                                canvas.drawText(
                                    "  •  ${line.secondaryText}",
                                    MARGIN_PT + speakerWidth,
                                    y,
                                    timestampPaint
                                )
                            }
                            PdfLineKind.BODY -> {
                                canvas.drawText(line.text, MARGIN_PT, y, bodyPaint)
                            }
                            PdfLineKind.SPACER -> {
                                // Vertical spacing only
                            }
                        }
                        y += line.heightPt
                    }

                    canvas.drawLine(
                        MARGIN_PT,
                        FOOTER_Y_PT - 14f,
                        MultiFormatAndCryptoEngine.A4_WIDTH_PT - MARGIN_PT,
                        FOOTER_Y_PT - 14f,
                        dividerPaint
                    )
                    canvas.drawText(
                        "Gemi Nexus Workspace  •  Page ${pageIndex + 1} of ${pages.size}",
                        MARGIN_PT,
                        FOOTER_Y_PT,
                        footerPaint
                    )
                    document.finishPage(page)
                }

                val out = ByteArrayOutputStream()
                document.writeTo(out)
                val rendered = out.toByteArray()
                if (rendered.isNotEmpty()) {
                    val withMetadata = PdfMetadataEngine.injectInfoMetadataIfClassicPdf(rendered, metadata)
                    onProgress?.invoke(1.0f, "PDF ready ($totalPages page${if (totalPages == 1) "" else "s"})")
                    return withMetadata
                }
            } catch (_: Throwable) {
                // Native libpdfium unavailable; fall through to pure-Kotlin PDF 1.4 writer.
            } finally {
                runCatching { document.close() }
            }
        } else {
            pages.indices.forEach { pageIndex ->
                val pageFraction = 0.38f + (0.56f * ((pageIndex + 1).toFloat() / totalPages.toFloat()))
                onProgress?.invoke(
                    pageFraction.coerceIn(0.38f, 0.94f),
                    "Rendering PDF page ${pageIndex + 1} of $totalPages…"
                )
            }
        }

        val fallbackBytes = buildMinimalChatPdfFallback(
            pages = pages,
            fontStyle = fontStyle,
            metadata = metadata
        )
        onProgress?.invoke(1.0f, "PDF ready ($totalPages page${if (totalPages == 1) "" else "s"})")
        return fallbackBytes
    }

    internal fun buildPaginatedPreviewPages(
        chat: ChatSession?,
        messages: List<ChatMessage>,
        exportedAtMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        fontStyle: PdfFontStyle = PdfFontStyle.SANS_SERIF
    ): List<List<PdfStyledLine>> {
        val title = resolveChatDisplayTitle(chat)
        val turns = filterAndNormalizeMessages(messages, timeZone)
        val exportFormatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
            this.timeZone = timeZone
        }
        val exportedLabel = exportFormatter.format(Date(exportedAtMs.coerceAtLeast(0L)))
        val wakeWord = chat?.wakeWord?.trim().orEmpty()
        val baseFamily = fontStyle.androidTypefaceFamily
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 15f
            typeface = Typeface.create(baseFamily, Typeface.BOLD)
        }
        val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 9.5f
            typeface = Typeface.create(baseFamily, Typeface.NORMAL)
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 10.5f
            typeface = Typeface.create(baseFamily, Typeface.NORMAL)
        }
        val styledLines = buildStyledPdfLines(
            title = title,
            exportedLabel = exportedLabel,
            wakeWord = wakeWord,
            turns = turns,
            titlePaint = titlePaint,
            metaPaint = metaPaint,
            bodyPaint = bodyPaint
        )
        return paginateStyledLines(styledLines, title = title)
    }

    private fun buildStyledPdfLines(
        title: String,
        exportedLabel: String,
        wakeWord: String,
        turns: List<ExportableChatTurn>,
        titlePaint: Paint,
        metaPaint: Paint,
        bodyPaint: Paint
    ): List<PdfStyledLine> {
        val lines = mutableListOf<PdfStyledLine>()
        for (titleLine in wrapTextWordBoundary(title, USABLE_WIDTH_PT - 14f, titlePaint, maxCharsFallback = 56)) {
            lines.add(PdfStyledLine(PdfLineKind.TITLE, text = titleLine, heightPt = 19f))
        }
        val metaSummary = buildString {
            append("Exported: $exportedLabel  •  Messages: ${turns.size}")
            if (wakeWord.isNotBlank()) {
                append("  •  Wake: \"$wakeWord\"")
            }
        }
        for (metaLine in wrapTextWordBoundary(metaSummary, USABLE_WIDTH_PT - 14f, metaPaint, maxCharsFallback = 84)) {
            lines.add(PdfStyledLine(PdfLineKind.META, text = metaLine, heightPt = 14f))
        }
        lines.add(PdfStyledLine(PdfLineKind.SPACER, heightPt = 12f))
        lines.add(PdfStyledLine(PdfLineKind.DIVIDER, heightPt = 10f))

        if (turns.isEmpty()) {
            lines.add(
                PdfStyledLine(
                    PdfLineKind.BODY,
                    text = "No messages recorded in this chat session yet.",
                    heightPt = 15f
                )
            )
            return lines
        }

        turns.forEachIndexed { index, turn ->
            val speakerKind = if (turn.isUser) PdfLineKind.SPEAKER_USER else PdfLineKind.SPEAKER_GEMINI
            lines.add(
                PdfStyledLine(
                    kind = speakerKind,
                    text = turn.senderLabel,
                    secondaryText = turn.formattedTimestamp,
                    heightPt = 16f
                )
            )
            for (bodyLine in wrapTextWordBoundary(turn.bodyText, USABLE_WIDTH_PT, bodyPaint, maxCharsFallback = 82)) {
                lines.add(PdfStyledLine(PdfLineKind.BODY, text = bodyLine, heightPt = 15f))
            }
            if (index < turns.lastIndex) {
                lines.add(PdfStyledLine(PdfLineKind.SPACER, heightPt = 6f))
                lines.add(PdfStyledLine(PdfLineKind.DIVIDER, heightPt = 8f))
            }
        }
        return lines
    }

    private fun paginateStyledLines(
        allLines: List<PdfStyledLine>,
        title: String
    ): List<List<PdfStyledLine>> {
        val pages = mutableListOf<List<PdfStyledLine>>()
        var currentPage = mutableListOf<PdfStyledLine>()
        var currentY = MARGIN_PT

        for (line in allLines) {
            if (currentY + line.heightPt > CONTENT_BOTTOM_LIMIT_PT && currentPage.isNotEmpty()) {
                pages.add(currentPage)
                currentPage = mutableListOf()
                currentY = MARGIN_PT
                val contHeader = PdfStyledLine(
                    kind = PdfLineKind.META,
                    text = "${title.take(54)} (continued)",
                    heightPt = 15f
                )
                val contDivider = PdfStyledLine(kind = PdfLineKind.DIVIDER, heightPt = 10f)
                currentPage.add(contHeader)
                currentPage.add(contDivider)
                currentY += contHeader.heightPt + contDivider.heightPt
            }
            if (currentPage.isEmpty() && (line.kind == PdfLineKind.SPACER || line.kind == PdfLineKind.DIVIDER)) {
                continue
            }
            currentPage.add(line)
            currentY += line.heightPt
        }
        if (currentPage.isNotEmpty() || pages.isEmpty()) {
            pages.add(currentPage)
        }
        return pages
    }

    internal fun wrapTextWordBoundary(
        text: String,
        maxWidthPt: Float,
        paint: Paint? = null,
        maxCharsFallback: Int = 80
    ): List<String> {
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val output = mutableListOf<String>()
        for (paragraph in normalized.split('\n')) {
            if (paragraph.isBlank()) {
                output.add("")
                continue
            }
            val words = paragraph.split(Regex("(?<=\\s)|(?=\\s)")).filter { it.isNotEmpty() }
            val lineBuilder = StringBuilder()
            for (token in words) {
                val candidate = if (lineBuilder.isEmpty()) token.trimStart() else lineBuilder.toString() + token
                if (fitsLineWidth(candidate, maxWidthPt, paint, maxCharsFallback)) {
                    lineBuilder.setLength(0)
                    lineBuilder.append(candidate)
                } else {
                    if (lineBuilder.isNotEmpty()) {
                        output.add(lineBuilder.toString().trimEnd())
                        lineBuilder.setLength(0)
                    }
                    val trimmedToken = token.trimStart()
                    if (fitsLineWidth(trimmedToken, maxWidthPt, paint, maxCharsFallback)) {
                        lineBuilder.append(trimmedToken)
                    } else {
                        var start = 0
                        while (start < trimmedToken.length) {
                            var end = (start + maxCharsFallback).coerceAtMost(trimmedToken.length)
                            if (paint != null) {
                                while (end > start + 1 && !fitsLineWidth(
                                        trimmedToken.substring(start, end),
                                        maxWidthPt,
                                        paint,
                                        maxCharsFallback
                                    )
                                ) {
                                    end--
                                }
                            }
                            val slice = trimmedToken.substring(start, end)
                            if (end == trimmedToken.length) {
                                lineBuilder.append(slice)
                            } else {
                                output.add(slice)
                            }
                            start = end
                        }
                    }
                }
            }
            if (lineBuilder.isNotEmpty()) {
                output.add(lineBuilder.toString().trimEnd())
            }
        }
        return if (output.isEmpty()) listOf("") else output
    }

    private fun fitsLineWidth(
        candidate: String,
        maxWidthPt: Float,
        paint: Paint?,
        maxCharsFallback: Int
    ): Boolean {
        if (paint != null) {
            val measured = safeMeasureText(paint, candidate)
            if (measured > 0f || candidate.isEmpty()) {
                return measured <= maxWidthPt
            }
        }
        return candidate.length <= maxCharsFallback
    }

    private fun safeMeasureText(paint: Paint, text: String): Float {
        return runCatching { paint.measureText(text) }.getOrDefault(0f)
    }

    private fun buildMinimalChatPdfFallback(
        pages: List<List<PdfStyledLine>>,
        fontStyle: PdfFontStyle,
        metadata: PdfDocumentMetadata
    ): ByteArray {
        val regularFontId = 3
        val boldFontId = 4
        val infoObjId = 5
        val firstPageObjId = 6
        val pageIds = pages.indices.map { idx -> firstPageObjId + (idx * 2) }
        val kidsRefs = pageIds.joinToString(" ") { "$it 0 R" }

        val sb = StringBuilder()
        val offsets = linkedMapOf<Int, Int>()
        fun appendObject(objId: Int, body: String) {
            offsets[objId] = sb.length
            sb.append(body)
        }

        sb.append("%PDF-1.4\n")
        appendObject(1, "1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n")
        appendObject(2, "2 0 obj << /Type /Pages /Kids [$kidsRefs] /Count ${pages.size} >> endobj\n")
        appendObject(regularFontId, "$regularFontId 0 obj << /Type /Font /Subtype /Type1 /BaseFont /${fontStyle.pdfRegularBaseFont} >> endobj\n")
        appendObject(boldFontId, "$boldFontId 0 obj << /Type /Font /Subtype /Type1 /BaseFont /${fontStyle.pdfBoldBaseFont} >> endobj\n")
        appendObject(infoObjId, "$infoObjId 0 obj ${metadata.toInfoDictionaryContent()} endobj\n")

        pages.forEachIndexed { pageIndex, pageLines ->
            val pageObjId = firstPageObjId + (pageIndex * 2)
            val contentObjId = pageObjId + 1
            val contentOps = buildString {
                var y = MultiFormatAndCryptoEngine.A4_HEIGHT_PT - MARGIN_PT
                for (line in pageLines) {
                    when (line.kind) {
                        PdfLineKind.TITLE -> {
                            val safe = escapePdfAscii(line.text)
                            append("BT /F2 14 Tf $MARGIN_PT ${y.toInt()} Td ($safe) Tj ET\n")
                        }
                        PdfLineKind.META -> {
                            val safe = escapePdfAscii(line.text)
                            append("BT /F1 9.5 Tf $MARGIN_PT ${y.toInt()} Td ($safe) Tj ET\n")
                        }
                        PdfLineKind.SPEAKER_USER, PdfLineKind.SPEAKER_GEMINI -> {
                            val headerText = escapePdfAscii("${line.text}  -  ${line.secondaryText}")
                            append("BT /F2 10.5 Tf $MARGIN_PT ${y.toInt()} Td ($headerText) Tj ET\n")
                        }
                        PdfLineKind.BODY -> {
                            val safe = escapePdfAscii(line.text)
                            append("BT /F1 10.5 Tf $MARGIN_PT ${y.toInt()} Td ($safe) Tj ET\n")
                        }
                        PdfLineKind.DIVIDER -> {
                            val lineY = (y + 3f).toInt()
                            val rightX = MultiFormatAndCryptoEngine.A4_WIDTH_PT - MARGIN_PT.toInt()
                            append("0.8 G 0.8 w ${MARGIN_PT.toInt()} $lineY m $rightX $lineY l S 0 G\n")
                        }
                        PdfLineKind.SPACER -> Unit
                    }
                    y -= line.heightPt
                    if (y < 44f) break
                }
                val footerText = escapePdfAscii("Gemi Nexus Workspace - Page ${pageIndex + 1} of ${pages.size}")
                append("BT /F1 8.5 Tf $MARGIN_PT 24 Td ($footerText) Tj ET\n")
            }
            val contentBytesLength = contentOps.toByteArray(StandardCharsets.US_ASCII).size
            appendObject(
                pageObjId,
                "$pageObjId 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 ${MultiFormatAndCryptoEngine.A4_WIDTH_PT} ${MultiFormatAndCryptoEngine.A4_HEIGHT_PT}] " +
                    "/Contents $contentObjId 0 R /Resources << /Font << /F1 $regularFontId 0 R /F2 $boldFontId 0 R >> >> >> endobj\n"
            )
            appendObject(
                contentObjId,
                "$contentObjId 0 obj << /Length $contentBytesLength >> stream\n" +
                    contentOps +
                    "endstream endobj\n"
            )
        }

        val maxObjId = offsets.keys.maxOrNull() ?: infoObjId
        val totalSize = maxObjId + 1
        val xrefOffset = sb.length
        sb.append("xref\n")
        sb.append("0 $totalSize\n")
        sb.append("0000000000 65535 f \n")
        for (id in 1..maxObjId) {
            val offset = offsets[id] ?: 0
            sb.append(String.format(Locale.US, "%010d 00000 n \n", offset))
        }
        sb.append("trailer << /Size $totalSize /Root 1 0 R /Info $infoObjId 0 R >>\n")
        sb.append("startxref\n")
        sb.append("$xrefOffset\n")
        sb.append("%%EOF\n")
        return sb.toString().toByteArray(StandardCharsets.US_ASCII)
    }

    private fun escapePdfAscii(input: String): String = PdfMetadataEngine.escapePdfString(input)

    fun generateExportBytes(
        chat: ChatSession?,
        messages: List<ChatMessage>,
        format: ChatExportFormat,
        exportedAtMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        fontStyle: PdfFontStyle = PdfFontStyle.SANS_SERIF,
        authorName: String? = null,
        onProgress: ((Float, String) -> Unit)? = null
    ): ByteArray {
        return when (format) {
            ChatExportFormat.PDF -> formatChatToPaginatedA4PdfBytes(
                chat = chat,
                messages = messages,
                exportedAtMs = exportedAtMs,
                timeZone = timeZone,
                fontStyle = fontStyle,
                authorName = authorName,
                onProgress = onProgress
            )
            ChatExportFormat.PLAIN_TEXT -> {
                onProgress?.invoke(0.45f, "Formatting Plain Text (.txt)…")
                val bytes = formatChatToPlainText(
                    chat = chat,
                    messages = messages,
                    exportedAtMs = exportedAtMs,
                    timeZone = timeZone
                ).toByteArray(StandardCharsets.UTF_8)
                onProgress?.invoke(1.0f, "Transcript ready")
                bytes
            }
        }
    }

    fun writeTempChatExportFile(
        context: Context,
        chat: ChatSession?,
        messages: List<ChatMessage>,
        format: ChatExportFormat,
        outputDir: File = File(context.cacheDir, EXPORT_SUBDIR),
        exportedAtMs: Long = System.currentTimeMillis(),
        fontStyle: PdfFontStyle = PdfFontStyle.SANS_SERIF,
        authorName: String? = null,
        onProgress: ((Float, String) -> Unit)? = null
    ): File {
        if (!outputDir.exists()) {
            outputDir.mkdirs()
        }
        ChatLogJsonExporter.pruneExpiredTempExportFiles(outputDir, nowMs = exportedAtMs)
        val fileName = buildSuggestedExportFileName(
            chatTitle = chat?.title,
            format = format,
            timestampMs = exportedAtMs,
            messages = messages
        )
        val outFile = File(outputDir, fileName)
        val bytes = generateExportBytes(
            chat = chat,
            messages = messages,
            format = format,
            exportedAtMs = exportedAtMs,
            fontStyle = fontStyle,
            authorName = authorName,
            onProgress = onProgress
        )
        outFile.writeBytes(bytes)
        return outFile
    }

    fun writeTempChatExportBytesFile(
        context: Context,
        fileName: String,
        bytes: ByteArray,
        outputDir: File = File(context.cacheDir, EXPORT_SUBDIR),
        nowMs: Long = System.currentTimeMillis()
    ): File {
        if (!outputDir.exists()) {
            outputDir.mkdirs()
        }
        ChatLogJsonExporter.pruneExpiredTempExportFiles(outputDir, nowMs = nowMs)
        val outFile = File(outputDir, fileName)
        outFile.writeBytes(bytes)
        return outFile
    }

    fun createShareChatExportIntent(
        context: Context,
        exportedFile: File,
        format: ChatExportFormat,
        chatTitle: String?,
        plainTextOverride: String? = null
    ): Intent {
        val resolvedTitle = chatTitle?.trim()?.takeIf { it.isNotBlank() } ?: "Current Chat Session"
        val contentUri = ChatLogJsonExporter.generateTemporarySharedFileUri(context, exportedFile)
        val shareBodyText = when (format) {
            ChatExportFormat.PLAIN_TEXT -> {
                val rawText = plainTextOverride ?: runCatching {
                    exportedFile.readText(StandardCharsets.UTF_8)
                }.getOrDefault("")
                if (rawText.isBlank()) {
                    "Exported chat session \"$resolvedTitle\" (${exportedFile.name})."
                } else if (rawText.length > MAX_SHARE_EXTRA_TEXT_CHARS) {
                    rawText.take(MAX_SHARE_EXTRA_TEXT_CHARS) +
                        "\n\n... [Truncated for share preview; full transcript attached as ${exportedFile.name}]"
                } else {
                    rawText
                }
            }
            ChatExportFormat.PDF -> {
                "Exported chat session \"$resolvedTitle\" as PDF (${exportedFile.name})."
            }
        }
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = format.mimeType
            putExtra(Intent.EXTRA_STREAM, contentUri)
            putExtra(Intent.EXTRA_SUBJECT, "Gemi Chat Export — $resolvedTitle")
            putExtra(Intent.EXTRA_TEXT, shareBodyText)
            clipData = ClipData.newRawUri(exportedFile.name, contentUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        try {
            val resInfoList = context.packageManager.queryIntentActivities(
                sendIntent,
                PackageManager.MATCH_DEFAULT_ONLY
            )
            for (resolveInfo in resInfoList) {
                val packageName = resolveInfo.activityInfo?.packageName ?: continue
                context.grantUriPermission(
                    packageName,
                    contentUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        } catch (_: Throwable) {
        }

        val chooserTitle = when (format) {
            ChatExportFormat.PDF -> "Share Chat Session (Formatted PDF)"
            ChatExportFormat.PLAIN_TEXT -> "Share Chat Session (Plain Text)"
        }
        return Intent.createChooser(sendIntent, chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    fun createViewRecentExportIntent(
        context: Context,
        entry: RecentChatExportEntry
    ): Intent? {
        val file = File(entry.filePath)
        if (!file.exists()) return null
        val contentUri = ChatLogJsonExporter.generateTemporarySharedFileUri(context, file)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, entry.format.mimeType)
            clipData = ClipData.newRawUri(entry.fileName, contentUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    fun recordRecentExport(
        context: Context,
        chatTitle: String?,
        format: ChatExportFormat,
        fileName: String,
        messageCount: Int,
        bytes: ByteArray,
        exportedAtMs: Long = System.currentTimeMillis(),
        storageDir: File = File(context.filesDir, RECENT_EXPORTS_SUBDIR)
    ): List<RecentChatExportEntry> {
        if (!storageDir.exists()) {
            storageDir.mkdirs()
        }
        val uniqueId = UUID.randomUUID().toString()
        val storedFile = resolveUniqueRecentFile(storageDir, fileName)
        storedFile.writeBytes(bytes)

        val newEntry = RecentChatExportEntry(
            id = uniqueId,
            fileName = fileName,
            chatTitle = chatTitle?.trim()?.takeIf { it.isNotBlank() } ?: "Current Chat Session",
            format = format,
            messageCount = messageCount.coerceAtLeast(0),
            byteSize = bytes.size.toLong(),
            exportedAtMs = exportedAtMs.coerceAtLeast(0L),
            filePath = storedFile.absolutePath
        )

        val existing = loadRecentExports(context)
        val combined = listOf(newEntry) + existing
        val retained = combined.take(MAX_RECENT_EXPORTS)
        val evicted = combined.drop(MAX_RECENT_EXPORTS)
        val retainedPaths = retained.map { it.filePath }.toSet()
        evicted.forEach { old ->
            if (old.filePath !in retainedPaths) {
                runCatching { File(old.filePath).delete() }
            }
        }

        persistRecentExports(context, retained)
        return retained
    }

    fun loadRecentExports(context: Context): List<RecentChatExportEntry> {
        val prefs = context.getSharedPreferences(AppSettingsManager.PREFS_NAME, Context.MODE_PRIVATE)
        val rawJson = prefs.getString(PREF_RECENT_CHAT_EXPORTS, null).orEmpty()
        if (rawJson.isBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(rawJson)
            val result = mutableListOf<RecentChatExportEntry>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                val fileName = obj.optString("fileName").trim()
                val chatTitle = obj.optString("chatTitle").trim().ifBlank { "Current Chat Session" }
                val formatName = obj.optString("format").trim()
                val format = ChatExportFormat.entries.firstOrNull { it.name == formatName }
                    ?: ChatExportFormat.PDF
                val messageCount = obj.optInt("messageCount", 0)
                val byteSize = obj.optLong("byteSize", 0L)
                val exportedAtMs = obj.optLong("exportedAtMs", 0L)
                val filePath = obj.optString("filePath").trim()
                if (id.isNotBlank() && fileName.isNotBlank() && filePath.isNotBlank() && File(filePath).exists()) {
                    result.add(
                        RecentChatExportEntry(
                            id = id,
                            fileName = fileName,
                            chatTitle = chatTitle,
                            format = format,
                            messageCount = messageCount,
                            byteSize = byteSize,
                            exportedAtMs = exportedAtMs,
                            filePath = filePath
                        )
                    )
                }
            }
            result.take(MAX_RECENT_EXPORTS)
        }.getOrDefault(emptyList())
    }

    fun readRecentExportBytes(entry: RecentChatExportEntry): ByteArray? {
        val file = File(entry.filePath)
        if (!file.exists() || !file.isFile) return null
        return runCatching { file.readBytes() }.getOrNull()
    }

    fun formatByteSizeLabel(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe < 1024L -> "$safe B"
            safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
            else -> String.format(Locale.US, "%.2f MB", safe / (1024.0 * 1024.0))
        }
    }

    private fun resolveUniqueRecentFile(storageDir: File, desiredName: String): File {
        val direct = File(storageDir, desiredName)
        if (!direct.exists()) return direct
        val dotIdx = desiredName.lastIndexOf('.')
        val base = if (dotIdx > 0) desiredName.substring(0, dotIdx) else desiredName
        val ext = if (dotIdx > 0) desiredName.substring(dotIdx) else ""
        var counter = 1
        while (counter < 1000) {
            val candidate = File(storageDir, "${base}_$counter$ext")
            if (!candidate.exists()) return candidate
            counter++
        }
        return File(storageDir, "${System.nanoTime()}_$desiredName")
    }

    fun persistUpdatedRecentExports(context: Context, entries: List<RecentChatExportEntry>) {
        persistRecentExports(context, entries)
    }

    fun loadPdfFontStyle(context: Context): PdfFontStyle {
        val prefs = context.getSharedPreferences(AppSettingsManager.PREFS_NAME, Context.MODE_PRIVATE)
        return PdfFontStyle.fromStored(prefs.getString(PREF_PDF_FONT_STYLE, null))
    }

    fun savePdfFontStyle(context: Context, fontStyle: PdfFontStyle) {
        val prefs = context.getSharedPreferences(AppSettingsManager.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(PREF_PDF_FONT_STYLE, fontStyle.storageKey).apply()
    }

    fun isAutoUploadToDriveEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(AppSettingsManager.PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(PREF_AUTO_UPLOAD_DRIVE, false)
    }

    fun setAutoUploadToDriveEnabled(context: Context, enabled: Boolean) {
        val prefs = context.getSharedPreferences(AppSettingsManager.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(PREF_AUTO_UPLOAD_DRIVE, enabled).apply()
    }

    fun loadGemiDriveFolderId(context: Context): String? {
        val prefs = context.getSharedPreferences(AppSettingsManager.PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(PREF_GEMI_DRIVE_FOLDER_ID, null)?.trim()?.takeIf { it.isNotBlank() }
    }

    fun saveGemiDriveFolderId(context: Context, folderId: String?) {
        val prefs = context.getSharedPreferences(AppSettingsManager.PREFS_NAME, Context.MODE_PRIVATE)
        val clean = folderId?.trim()?.takeIf { it.isNotBlank() }
        prefs.edit().apply {
            if (clean == null) remove(PREF_GEMI_DRIVE_FOLDER_ID) else putString(PREF_GEMI_DRIVE_FOLDER_ID, clean)
        }.apply()
    }

    private fun persistRecentExports(context: Context, entries: List<RecentChatExportEntry>) {
        val array = JSONArray()
        entries.take(MAX_RECENT_EXPORTS).forEach { entry ->
            val obj = JSONObject().apply {
                put("id", entry.id)
                put("fileName", entry.fileName)
                put("chatTitle", entry.chatTitle)
                put("format", entry.format.name)
                put("messageCount", entry.messageCount)
                put("byteSize", entry.byteSize)
                put("exportedAtMs", entry.exportedAtMs)
                put("filePath", entry.filePath)
            }
            array.put(obj)
        }
        val prefs = context.getSharedPreferences(AppSettingsManager.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(PREF_RECENT_CHAT_EXPORTS, array.toString()).apply()
    }
}
