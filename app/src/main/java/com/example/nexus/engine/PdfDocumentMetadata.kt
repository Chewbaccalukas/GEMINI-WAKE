package com.example.nexus.engine

import android.graphics.Typeface
import androidx.compose.ui.text.font.FontFamily
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/**
 * Pre-defined font families users can select in the Nexus Export Settings menu for exported PDFs.
 */
enum class PdfFontStyle(
    val storageKey: String,
    val displayLabel: String,
    val shortLabel: String,
    val description: String,
    val androidTypefaceFamily: Typeface,
    val composeFontFamily: FontFamily,
    val pdfRegularBaseFont: String,
    val pdfBoldBaseFont: String
) {
    SANS_SERIF(
        storageKey = "sans_serif",
        displayLabel = "Sans-serif",
        shortLabel = "Sans",
        description = "Clean modern Helvetica / Roboto typography",
        androidTypefaceFamily = Typeface.SANS_SERIF,
        composeFontFamily = FontFamily.SansSerif,
        pdfRegularBaseFont = "Helvetica",
        pdfBoldBaseFont = "Helvetica-Bold"
    ),
    SERIF(
        storageKey = "serif",
        displayLabel = "Serif",
        shortLabel = "Serif",
        description = "Editorial Times / Georgia book styling",
        androidTypefaceFamily = Typeface.SERIF,
        composeFontFamily = FontFamily.Serif,
        pdfRegularBaseFont = "Times-Roman",
        pdfBoldBaseFont = "Times-Bold"
    ),
    MONOSPACE(
        storageKey = "monospace",
        displayLabel = "Mono",
        shortLabel = "Mono",
        description = "Fixed-width Courier technical layout",
        androidTypefaceFamily = Typeface.MONOSPACE,
        composeFontFamily = FontFamily.Monospace,
        pdfRegularBaseFont = "Courier",
        pdfBoldBaseFont = "Courier-Bold"
    );

    companion object {
        fun fromStored(raw: String?): PdfFontStyle {
            val clean = raw?.trim().orEmpty()
            return entries.firstOrNull {
                it.storageKey.equals(clean, ignoreCase = true) ||
                    it.name.equals(clean, ignoreCase = true) ||
                    it.displayLabel.equals(clean, ignoreCase = true)
            } ?: SANS_SERIF
        }
    }
}

/**
 * Standard PDF Document Information Dictionary payload (`Author`, `CreationDate`, `Subject`, `Title`).
 */
data class PdfDocumentMetadata(
    val title: String,
    val author: String,
    val subject: String,
    val creator: String = "Gemi Nexus Workspace",
    val creationDatePdf: String,
    val creationTimestampMs: Long
) {
    fun toInfoDictionaryContent(): String {
        val safeTitle = PdfMetadataEngine.escapePdfString(title)
        val safeAuthor = PdfMetadataEngine.escapePdfString(author)
        val safeSubject = PdfMetadataEngine.escapePdfString(subject)
        val safeCreator = PdfMetadataEngine.escapePdfString(creator)
        val safeDate = PdfMetadataEngine.escapePdfString(creationDatePdf)
        return "<< /Title ($safeTitle) /Author ($safeAuthor) /Subject ($safeSubject) " +
            "/Creator ($safeCreator) /CreationDate ($safeDate) >>"
    }
}

object PdfMetadataEngine {

    private const val DEFAULT_AUTHOR = "Gemi User"

    fun buildChatPdfMetadata(
        chat: ChatSession?,
        messages: List<ChatMessage>,
        fontStyle: PdfFontStyle = PdfFontStyle.SANS_SERIF,
        exportedAtMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        authorOverride: String? = null
    ): PdfDocumentMetadata {
        val resolvedTitle = ChatSessionTranscriptExporter.resolveChatDisplayTitle(chat)
        val turns = ChatSessionTranscriptExporter.filterAndNormalizeMessages(messages, timeZone)
        val naming = IntelligentExportFileNamer.buildChatExportNamingResult(
            chatTitle = chat?.title,
            messages = messages,
            format = ChatExportFormat.PDF,
            timestampMs = exportedAtMs,
            timeZone = timeZone
        )
        val resolvedAuthor = authorOverride?.trim()?.takeIf { it.isNotBlank() } ?: DEFAULT_AUTHOR
        val subjectLine = buildString {
            append("Gemi chat transcript: ")
            append(naming.topicSummary)
            append(" (${turns.size} message${if (turns.size == 1) "" else "s"}, ${fontStyle.displayLabel})")
        }.take(240)

        return PdfDocumentMetadata(
            title = resolvedTitle.take(160),
            author = resolvedAuthor.take(120),
            subject = subjectLine,
            creator = "Gemi Nexus Workspace (${fontStyle.displayLabel})",
            creationDatePdf = formatPdfCreationDate(exportedAtMs, timeZone),
            creationTimestampMs = exportedAtMs
        )
    }

    fun buildWorkspacePdfMetadata(
        title: String,
        bodyText: String,
        fontStyle: PdfFontStyle = PdfFontStyle.SANS_SERIF,
        exportedAtMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        authorOverride: String? = null,
        subjectOverride: String? = null
    ): PdfDocumentMetadata {
        val cleanTitle = title.trim().ifBlank { "Gemi Workspace Document" }
        val resolvedAuthor = authorOverride?.trim()?.takeIf { it.isNotBlank() } ?: DEFAULT_AUTHOR
        val derivedKeywords = IntelligentExportFileNamer.extractTopicWordsFromText(
            if (bodyText.isNotBlank()) bodyText.take(600) else cleanTitle
        )
        val generatedSubject = subjectOverride?.trim()?.takeIf { it.isNotBlank() } ?: buildString {
            append("Gemi Workspace export: ")
            if (derivedKeywords.isNotEmpty()) {
                append(derivedKeywords.joinToString(" "))
            } else {
                append(cleanTitle)
            }
            append(" (${fontStyle.displayLabel})")
        }.take(240)

        return PdfDocumentMetadata(
            title = cleanTitle.take(160),
            author = resolvedAuthor.take(120),
            subject = generatedSubject,
            creator = "Gemi Nexus Workspace (${fontStyle.displayLabel})",
            creationDatePdf = formatPdfCreationDate(exportedAtMs, timeZone),
            creationTimestampMs = exportedAtMs
        )
    }

    /**
     * Formats timestamp per PDF ISO-32000 Section 7.9.4: `D:YYYYMMDDHHmmSSOHH'mm'`.
     */
    fun formatPdfCreationDate(
        timestampMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val safeTs = timestampMs.coerceAtLeast(0L)
        val core = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply {
            this.timeZone = timeZone
        }.format(Date(safeTs))
        val offsetMs = timeZone.getOffset(safeTs)
        if (offsetMs == 0) {
            return "D:${core}+00'00'"
        }
        val sign = if (offsetMs >= 0) '+' else '-'
        val absMinutes = abs(offsetMs) / 60_000
        val hours = absMinutes / 60
        val mins = absMinutes % 60
        return String.format(Locale.US, "D:%s%c%02d'%02d'", core, sign, hours, mins)
    }

    /**
     * Appends an incremental PDF 1.4 `/Info` update containing `/Title`, `/Author`, `/Subject`,
     * `/Creator`, and `/CreationDate` onto classic trailer-based PDF output (such as Android
     * `android.graphics.pdf.PdfDocument`) without disturbing existing page or font objects.
     */
    fun injectInfoMetadataIfClassicPdf(
        pdfBytes: ByteArray,
        metadata: PdfDocumentMetadata
    ): ByteArray {
        if (pdfBytes.size < 32) return pdfBytes
        val latin = String(pdfBytes, StandardCharsets.ISO_8859_1)
        if (!latin.startsWith("%PDF-")) return pdfBytes
        if (latin.contains("/Type /XRef") || latin.contains("/Type/XRef")) {
            return pdfBytes
        }

        val tailStart = (latin.length - 4096).coerceAtLeast(0)
        val tail = latin.substring(tailStart)
        val startXrefMatch = Regex("""startxref\s+(\d+)\s*%%EOF""").findAll(tail).lastOrNull()
            ?: return pdfBytes
        val prevStartXref = startXrefMatch.groupValues[1].toLongOrNull() ?: return pdfBytes

        val trailerMatch = Regex("""trailer\s*<<(.*?)>>""", setOf(RegexOption.DOT_MATCHES_ALL))
            .findAll(tail)
            .lastOrNull() ?: return pdfBytes
        val trailerBody = trailerMatch.groupValues[1]
        val size = Regex("""/Size\s+(\d+)""").find(trailerBody)?.groupValues?.get(1)?.toIntOrNull()
            ?: return pdfBytes
        val rootRef = Regex("""/Root\s+(\d+\s+\d+\s+R)""").find(trailerBody)?.groupValues?.get(1)
            ?: return pdfBytes

        val infoObjId = size
        val newSize = size + 1

        val out = ByteArrayOutputStream(pdfBytes.size + 512)
        out.write(pdfBytes)
        if (pdfBytes.last() != '\n'.code.toByte()) {
            out.write('\n'.code)
        }

        val infoOffset = out.size()
        val infoObjBlock = "$infoObjId 0 obj\n${metadata.toInfoDictionaryContent()}\nendobj\n"
        out.write(infoObjBlock.toByteArray(StandardCharsets.US_ASCII))

        val xrefOffset = out.size()
        val incrementalTail = buildString {
            append("xref\n")
            append("0 1\n")
            append("0000000000 65535 f \n")
            append("$infoObjId 1\n")
            append(String.format(Locale.US, "%010d 00000 n \n", infoOffset))
            append("trailer\n")
            append("<< /Size $newSize /Root $rootRef /Info $infoObjId 0 R /Prev $prevStartXref >>\n")
            append("startxref\n")
            append("$xrefOffset\n")
            append("%%EOF\n")
        }
        out.write(incrementalTail.toByteArray(StandardCharsets.US_ASCII))
        return out.toByteArray()
    }

    /**
     * Parses `/Title`, `/Author`, `/Subject`, `/Creator`, and `/CreationDate` strings from PDF bytes.
     */
    fun extractPdfInfoMetadata(pdfBytes: ByteArray): Map<String, String> {
        if (pdfBytes.isEmpty()) return emptyMap()
        val raw = String(pdfBytes, StandardCharsets.ISO_8859_1)
        val keys = listOf("Title", "Author", "Subject", "Creator", "CreationDate")
        val result = linkedMapOf<String, String>()
        for (key in keys) {
            val match = Regex("""/$key\s*\(((?:[^()\\]|\\.)*)\)""").findAll(raw).lastOrNull()
            if (match != null) {
                result[key] = unescapePdfString(match.groupValues[1])
            }
        }
        return result
    }

    fun escapePdfString(input: String): String {
        val asciiNormalized = buildString(input.length) {
            for (ch in input) {
                when (ch) {
                    '\u2022' -> append('-')
                    '\u2013', '\u2014' -> append('-')
                    '\u2018', '\u2019' -> append('\'')
                    '\u201C', '\u201D' -> append('"')
                    '\u2026' -> append("...")
                    else -> if (ch.code in 32..126) append(ch) else if (ch == '\t') append(' ') else append('?')
                }
            }
        }
        return asciiNormalized
            .replace("\\", "\\\\")
            .replace("(", "\\(")
            .replace(")", "\\)")
    }

    private fun unescapePdfString(raw: String): String {
        return raw
            .replace("\\(", "(")
            .replace("\\)", ")")
            .replace("\\\\", "\\")
    }
}
