package com.example.util

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import com.example.voice.KeywordDictionaryLogEntry
import com.example.voice.KeywordDictionaryRule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

enum class KeywordLogExportFormat(
    val extension: String,
    val mimeType: String,
    val displayLabel: String,
    val shortLabel: String
) {
    TXT("txt", "text/plain", "Plain Text (.txt)", "TXT"),
    MD("md", "text/markdown", "Markdown (.md)", "MD"),
    JSON("json", "application/json", "JSON (.json)", "JSON"),
    CSV("csv", "text/csv", "CSV Spreadsheet (.csv)", "CSV"),
    DOCX(
        extension = "docx",
        mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        displayLabel = "Word / Docs (.docx)",
        shortLabel = "DOCS"
    ),
    PDF("pdf", "application/pdf", "PDF Document (.pdf)", "PDF")
}

/**
 * Guard 4: Bounded 6-format exporter (TXT, MD, JSON, CSV, DOCX, PDF) for the Applied
 * Keyword Dictionary log catalog. Strictly caps exports to the most recent
 * [KeywordDictionaryLogManager.MAX_EXPORT_RECORDS] (500) records to prevent OOM spikes.
 */
object KeywordDictionaryLogExporter {

    private const val EXPORT_SUBDIR = "exports"
    private const val MAX_PDF_LINE_CHARS = 86

    private fun boundedRecords(logs: List<KeywordDictionaryLogEntry>): List<KeywordDictionaryLogEntry> =
        logs.take(KeywordDictionaryLogManager.MAX_EXPORT_RECORDS)

    private fun formatIsoTimestamp(epochMs: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date(epochMs))
    }

    fun suggestedFileName(format: KeywordLogExportFormat, nowMs: Long = System.currentTimeMillis()): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))
        return "gemi_keyword_dictionary_log_$stamp.${format.extension}"
    }

    fun buildTxtReport(
        rules: List<KeywordDictionaryRule>,
        logs: List<KeywordDictionaryLogEntry>,
        stats: KeywordDictionaryStatsSnapshot,
        exportedAtMs: Long = System.currentTimeMillis()
    ): String {
        val capped = boundedRecords(logs)
        return buildString {
            appendLine("GEMI APPLIED KEYWORD DICTIONARY LOG CATALOG & DEBUG REPORT")
            appendLine("Exported At (UTC): ${formatIsoTimestamp(exportedAtMs)}")
            appendLine("Records Included: ${capped.size} (Max cap: ${KeywordDictionaryLogManager.MAX_EXPORT_RECORDS})")
            appendLine("Active Rules: ${rules.count { it.isEnabled }} / ${rules.size}")
            appendLine(
                String.format(
                    Locale.US,
                    "Stats: total=%d | matchedChats=%d | matchedFunctions=%d | ignoredConversational=%d | cancelled=%d | matchRate=%.1f%% | avgLatency=%.2fms",
                    stats.totalEvaluations,
                    stats.matchedChatsCount,
                    stats.matchedFunctionsCount,
                    stats.ignoredConversationalCount,
                    stats.cancelledByUserCount,
                    stats.matchRatePercent,
                    stats.averageParseLatencyMs
                )
            )
            appendLine("--------------------------------------------------------------------------------")
            appendLine("CONFIGURED KEYWORD DICTIONARY RULES:")
            if (rules.isEmpty()) {
                appendLine("  (No custom keyword dictionary rules configured)")
            } else {
                rules.forEachIndexed { idx, r ->
                    val aliasesText = if (r.aliases.isNotEmpty()) " aliases=${r.aliases.joinToString(",")}" else ""
                    appendLine("  ${idx + 1}. \"${r.keyword}\"$aliasesText | mode=${r.matchMode.name} | target=${r.targetSummary()} | enabled=${r.isEnabled} | hits=${r.hitCount}")
                }
            }
            appendLine("--------------------------------------------------------------------------------")
            appendLine("EVALUATION LOGS & DEBUG TRACES:")
            if (capped.isEmpty()) {
                appendLine("  (No keyword evaluation entries recorded yet)")
            } else {
                capped.forEachIndexed { idx, entry ->
                    appendLine(
                        "[${idx + 1}] ${formatIsoTimestamp(entry.timestampMs)} | ${entry.outcome.name} | kw=${entry.matchedKeyword ?: "-"} | words=${entry.wordCount} | token=${if (entry.matchPositionTokenIndex >= 0) entry.matchPositionTokenIndex + 1 else -1} | shapeOk=${entry.utteranceShapePassed} | ${String.format(Locale.US, "%.2f", entry.parseDurationMs)}ms"
                    )
                    appendLine("    Transcript: \"${entry.spokenTranscript}\"")
                    appendLine("    Target: ${entry.resolvedTargetSummary}")
                    appendLine("    Trace: ${entry.debugTrace}")
                }
            }
        }
    }

    fun buildMarkdownReport(
        rules: List<KeywordDictionaryRule>,
        logs: List<KeywordDictionaryLogEntry>,
        stats: KeywordDictionaryStatsSnapshot,
        exportedAtMs: Long = System.currentTimeMillis()
    ): String {
        val capped = boundedRecords(logs)
        return buildString {
            appendLine("# Gemi Applied Keyword Dictionary Log Catalog")
            appendLine()
            appendLine("- **Exported At (UTC):** `${formatIsoTimestamp(exportedAtMs)}`")
            appendLine("- **Records Exported:** `${capped.size}` (hard cap `${KeywordDictionaryLogManager.MAX_EXPORT_RECORDS}`)")
            appendLine("- **Rules Configured:** `${rules.count { it.isEnabled }}` enabled / `${rules.size}` total")
            appendLine()
            appendLine("## Summary Statistics")
            appendLine()
            appendLine("| Metric | Value |")
            appendLine("| --- | --- |")
            appendLine("| Total Evaluations | ${stats.totalEvaluations} |")
            appendLine("| Matched Chats | ${stats.matchedChatsCount} |")
            appendLine("| Matched App Functions | ${stats.matchedFunctionsCount} |")
            appendLine("| Ignored (Conversational Guard) | ${stats.ignoredConversationalCount} |")
            appendLine("| Cancelled by User | ${stats.cancelledByUserCount} |")
            appendLine("| Match Rate | ${String.format(Locale.US, "%.1f%%", stats.matchRatePercent)} |")
            appendLine("| Avg Parse Latency | ${String.format(Locale.US, "%.2f ms", stats.averageParseLatencyMs)} |")
            appendLine()
            appendLine("## Dictionary Rules")
            appendLine()
            if (rules.isEmpty()) {
                appendLine("_No custom dictionary rules configured._")
            } else {
                appendLine("| Keyword | Aliases | Mode | Target | Enabled | Hits |")
                appendLine("| --- | --- | --- | --- | --- | --- |")
                rules.forEach { r ->
                    appendLine(
                        "| ${escapeMd(r.keyword)} | ${escapeMd(r.aliases.joinToString(", "))} | ${r.matchMode.shortOrName()} | ${escapeMd(r.targetSummary())} | ${r.isEnabled} | ${r.hitCount} |"
                    )
                }
            }
            appendLine()
            appendLine("## Evaluation Logs & Debug Data")
            appendLine()
            if (capped.isEmpty()) {
                appendLine("_No evaluation logs recorded yet._")
            } else {
                capped.forEach { e ->
                    appendLine(
                        "- **${formatIsoTimestamp(e.timestampMs)}** • `${e.outcome.name}` • keyword=`${e.matchedKeyword ?: "-"}` • words=${e.wordCount} • shapePassed=${e.utteranceShapePassed} • ${String.format(Locale.US, "%.2f", e.parseDurationMs)}ms"
                    )
                    appendLine("  - Spoken: `${escapeMd(e.spokenTranscript)}`")
                    appendLine("  - Target: `${escapeMd(e.resolvedTargetSummary)}`")
                    appendLine("  - Debug: `${escapeMd(e.debugTrace)}`")
                }
            }
        }
    }

    fun buildJsonReport(
        rules: List<KeywordDictionaryRule>,
        logs: List<KeywordDictionaryLogEntry>,
        stats: KeywordDictionaryStatsSnapshot,
        exportedAtMs: Long = System.currentTimeMillis()
    ): String {
        val capped = boundedRecords(logs)
        val root = JSONObject().apply {
            put("schema", "gemi_keyword_dictionary_log_v1")
            put("exportedAtUtc", formatIsoTimestamp(exportedAtMs))
            put("maxExportCap", KeywordDictionaryLogManager.MAX_EXPORT_RECORDS)
            put("exportedRecordCount", capped.size)
            put(
                "statistics",
                JSONObject().apply {
                    put("totalEvaluations", stats.totalEvaluations)
                    put("matchedChatsCount", stats.matchedChatsCount)
                    put("matchedFunctionsCount", stats.matchedFunctionsCount)
                    put("ignoredConversationalCount", stats.ignoredConversationalCount)
                    put("cancelledByUserCount", stats.cancelledByUserCount)
                    put("noMatchCount", stats.noMatchCount)
                    put("matchRatePercent", stats.matchRatePercent.toDouble())
                    put("averageParseLatencyMs", stats.averageParseLatencyMs)
                }
            )
            put("rules", JSONArray(KeywordDictionaryEngineCompat.rulesToJson(rules)))
            put(
                "entries",
                JSONArray().apply {
                    capped.forEach { e ->
                        put(JSONObject(KeywordDictionaryLogManager.serializeLine(e)))
                    }
                }
            )
        }
        return root.toString(2)
    }

    fun buildCsvReport(
        logs: List<KeywordDictionaryLogEntry>
    ): String {
        val capped = boundedRecords(logs)
        return buildString {
            appendLine("timestamp_utc,outcome,matched_keyword,resolved_target,word_count,match_token_index,utterance_shape_passed,confidence,parse_duration_ms,spoken_transcript,debug_trace")
            capped.forEach { e ->
                append(escapeCsv(formatIsoTimestamp(e.timestampMs))).append(',')
                append(escapeCsv(e.outcome.name)).append(',')
                append(escapeCsv(e.matchedKeyword.orEmpty())).append(',')
                append(escapeCsv(e.resolvedTargetSummary)).append(',')
                append(e.wordCount).append(',')
                append(if (e.matchPositionTokenIndex >= 0) e.matchPositionTokenIndex + 1 else -1).append(',')
                append(e.utteranceShapePassed).append(',')
                append(String.format(Locale.US, "%.2f", e.confidenceScore)).append(',')
                append(String.format(Locale.US, "%.3f", e.parseDurationMs)).append(',')
                append(escapeCsv(e.spokenTranscript)).append(',')
                appendLine(escapeCsv(e.debugTrace))
            }
        }
    }

    /**
     * Generates a genuine OOXML `.docx` ZIP archive readable by Google Docs / Microsoft Word
     * using JDK `ZipOutputStream` (zero extra dependencies), bounded to 500 log records.
     */
    fun buildDocxBytes(
        rules: List<KeywordDictionaryRule>,
        logs: List<KeywordDictionaryLogEntry>,
        stats: KeywordDictionaryStatsSnapshot,
        exportedAtMs: Long = System.currentTimeMillis()
    ): ByteArray {
        val plainLines = buildTxtReport(rules, logs, stats, exportedAtMs).lines()
        val paragraphsXml = buildString {
            plainLines.forEach { line ->
                val escaped = escapeXml(line)
                append("<w:p><w:r><w:t xml:space=\"preserve\">")
                append(escaped)
                append("</w:t></w:r></w:p>")
            }
        }
        val documentXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                $paragraphsXml
                <w:sectPr><w:pgSz w:w="12240" w:h="15840"/></w:sectPr>
              </w:body>
            </w:document>
        """.trimIndent()

        val contentTypesXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
              <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
              <Default Extension="xml" ContentType="application/xml"/>
              <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
            </Types>
        """.trimIndent()

        val rootRelsXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
            </Relationships>
        """.trimIndent()

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zip ->
            zip.putNextEntry(ZipEntry("[Content_Types].xml"))
            zip.write(contentTypesXml.toByteArray(Charsets.UTF_8))
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("_rels/.rels"))
            zip.write(rootRelsXml.toByteArray(Charsets.UTF_8))
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("word/document.xml"))
            zip.write(documentXml.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return baos.toByteArray()
    }

    /**
     * Generates an A4 multi-page PDF document using Android's native [PdfDocument]
     * bounded to the most recent 500 records.
     */
    fun buildPdfBytes(
        rules: List<KeywordDictionaryRule>,
        logs: List<KeywordDictionaryLogEntry>,
        stats: KeywordDictionaryStatsSnapshot,
        exportedAtMs: Long = System.currentTimeMillis()
    ): ByteArray {
        val wrappedLines = buildTxtReport(rules, logs, stats, exportedAtMs)
            .lines()
            .flatMap { rawLine ->
                if (rawLine.length <= MAX_PDF_LINE_CHARS) {
                    listOf(rawLine)
                } else {
                    rawLine.chunked(MAX_PDF_LINE_CHARS)
                }
            }

        val pageWidth = 595
        val pageHeight = 842
        val marginX = 32f
        val startY = 44f
        val lineHeight = 13f
        val maxY = pageHeight - 40f

        val pdf = PdfDocument()
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 9.2f
            typeface = Typeface.MONOSPACE
        }
        val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(16, 100, 140)
            textSize = 11f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }

        try {
            var pageNumber = 1
            var pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
            var page = pdf.startPage(pageInfo)
            var canvas: Canvas = page.canvas
            var y = startY
            canvas.drawText("Gemi Keyword Dictionary Log Catalog • Page $pageNumber", marginX, y, headerPaint)
            y += lineHeight * 1.6f

            for (line in wrappedLines) {
                if (y > maxY) {
                    pdf.finishPage(page)
                    pageNumber++
                    pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
                    page = pdf.startPage(pageInfo)
                    canvas = page.canvas
                    y = startY
                    canvas.drawText("Gemi Keyword Dictionary Log Catalog • Page $pageNumber", marginX, y, headerPaint)
                    y += lineHeight * 1.6f
                }
                canvas.drawText(line, marginX, y, textPaint)
                y += lineHeight
            }
            pdf.finishPage(page)

            val baos = ByteArrayOutputStream()
            pdf.writeTo(baos)
            val rendered = baos.toByteArray()
            if (rendered.isNotEmpty()) {
                return rendered
            }
        } catch (_: Throwable) {
            // Native libpdfium is unavailable on JVM/Robolectric test hosts; fall back to pure-Kotlin PDF 1.4.
        } finally {
            runCatching { pdf.close() }
        }
        return buildMinimalPdfFallback(wrappedLines, pageWidth, pageHeight)
    }

    private fun buildMinimalPdfFallback(
        wrappedLines: List<String>,
        pageWidth: Int,
        pageHeight: Int
    ): ByteArray {
        val linesPerPage = 50
        val chunks = if (wrappedLines.isEmpty()) listOf(listOf("")) else wrappedLines.chunked(linesPerPage)
        val fontObjId = 3
        val firstPageObjId = 4
        val pageIds = chunks.indices.map { idx -> firstPageObjId + (idx * 2) }
        val kidsRefs = pageIds.joinToString(" ") { "$it 0 R" }

        val sb = StringBuilder()
        sb.append("%PDF-1.4\n")
        sb.append("1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n")
        sb.append("2 0 obj << /Type /Pages /Kids [$kidsRefs] /Count ${chunks.size} >> endobj\n")
        sb.append("$fontObjId 0 obj << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> endobj\n")

        chunks.forEachIndexed { idx, pageLines ->
            val pageObjId = firstPageObjId + (idx * 2)
            val contentObjId = pageObjId + 1
            val contentOps = buildString {
                append("BT /F1 11 Tf 32 800 Td (Gemi Keyword Dictionary Log Catalog - Page ${idx + 1} of ${chunks.size}) Tj ET\n")
                var y = 780
                for (line in pageLines) {
                    val safe = line.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")
                    append("BT /F1 9 Tf 32 $y Td ($safe) Tj ET\n")
                    y -= 13
                    if (y < 40) break
                }
            }
            sb.append("$pageObjId 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 $pageWidth $pageHeight] /Contents $contentObjId 0 R /Resources << /Font << /F1 $fontObjId 0 R >> >> >> endobj\n")
            sb.append("$contentObjId 0 obj << /Length ${contentOps.length} >> stream\n")
            sb.append(contentOps)
            sb.append("endstream endobj\n")
        }
        sb.append("trailer << /Root 1 0 R >>\n%%EOF\n")
        return sb.toString().toByteArray(Charsets.US_ASCII)
    }

    fun generatePayloadBytes(
        format: KeywordLogExportFormat,
        rules: List<KeywordDictionaryRule>,
        logs: List<KeywordDictionaryLogEntry>,
        stats: KeywordDictionaryStatsSnapshot,
        exportedAtMs: Long = System.currentTimeMillis()
    ): ByteArray {
        return when (format) {
            KeywordLogExportFormat.TXT -> buildTxtReport(rules, logs, stats, exportedAtMs).toByteArray(Charsets.UTF_8)
            KeywordLogExportFormat.MD -> buildMarkdownReport(rules, logs, stats, exportedAtMs).toByteArray(Charsets.UTF_8)
            KeywordLogExportFormat.JSON -> buildJsonReport(rules, logs, stats, exportedAtMs).toByteArray(Charsets.UTF_8)
            KeywordLogExportFormat.CSV -> buildCsvReport(logs).toByteArray(Charsets.UTF_8)
            KeywordLogExportFormat.DOCX -> buildDocxBytes(rules, logs, stats, exportedAtMs)
            KeywordLogExportFormat.PDF -> buildPdfBytes(rules, logs, stats, exportedAtMs)
        }
    }

    fun copyToClipboard(
        context: Context,
        format: KeywordLogExportFormat,
        rules: List<KeywordDictionaryRule>,
        logs: List<KeywordDictionaryLogEntry>,
        stats: KeywordDictionaryStatsSnapshot
    ) {
        val text = when (format) {
            KeywordLogExportFormat.TXT,
            KeywordLogExportFormat.DOCX,
            KeywordLogExportFormat.PDF -> buildTxtReport(rules, logs, stats)
            KeywordLogExportFormat.MD -> buildMarkdownReport(rules, logs, stats)
            KeywordLogExportFormat.JSON -> buildJsonReport(rules, logs, stats)
            KeywordLogExportFormat.CSV -> buildCsvReport(logs)
        }
        ClipboardHelper.copyPlainText(
            context = context,
            label = "Gemi Keyword Dictionary Log (${format.shortLabel})",
            text = text,
            toastMessage = "Copied ${format.shortLabel} log catalog to clipboard"
        )
    }

    suspend fun writeExportToFile(
        context: Context,
        format: KeywordLogExportFormat,
        rules: List<KeywordDictionaryRule>,
        logs: List<KeywordDictionaryLogEntry>,
        stats: KeywordDictionaryStatsSnapshot
    ): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, EXPORT_SUBDIR).apply { mkdirs() }
        ChatLogJsonExporter.pruneExpiredTempExportFiles(dir)
        val outFile = File(dir, suggestedFileName(format))
        val bytes = generatePayloadBytes(format, rules, logs, stats)
        outFile.writeBytes(bytes)
        outFile
    }

    suspend fun writeExportToUri(
        context: Context,
        targetUri: Uri,
        format: KeywordLogExportFormat,
        rules: List<KeywordDictionaryRule>,
        logs: List<KeywordDictionaryLogEntry>,
        stats: KeywordDictionaryStatsSnapshot
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = generatePayloadBytes(format, rules, logs, stats)
            context.contentResolver.openOutputStream(targetUri)?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: error("Unable to open destination URI for writing")
            boundedRecords(logs).size
        }
    }

    suspend fun launchShareSheet(
        context: Context,
        format: KeywordLogExportFormat,
        rules: List<KeywordDictionaryRule>,
        logs: List<KeywordDictionaryLogEntry>,
        stats: KeywordDictionaryStatsSnapshot
    ): Result<Uri> = runCatching {
        val file = writeExportToFile(context, format, rules, logs, stats)
        val uri = ChatLogJsonExporter.generateTemporarySharedFileUri(context, file)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = format.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Gemi Keyword Dictionary Log (${format.shortLabel})")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, "Share ${format.displayLabel}")
        if (context !is android.app.Activity) {
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
        uri
    }

    private fun escapeCsv(raw: String): String {
        val needsQuotes = raw.contains(',') || raw.contains('"') || raw.contains('\n') || raw.contains('\r')
        val escaped = raw.replace("\"", "\"\"")
        return if (needsQuotes) "\"$escaped\"" else escaped
    }

    private fun escapeMd(raw: String): String =
        raw.replace("|", "\\|").replace("\n", " ").replace("\r", "")

    private fun escapeXml(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun com.example.voice.KeywordMatchMode.shortOrName(): String = when (this) {
        com.example.voice.KeywordMatchMode.EXACT -> "EXACT"
        com.example.voice.KeywordMatchMode.WHOLE_WORD -> "WORD"
        com.example.voice.KeywordMatchMode.CONTAINS -> "CONTAINS"
        com.example.voice.KeywordMatchMode.FUZZY -> "FUZZY"
    }

    private object KeywordDictionaryEngineCompat {
        fun rulesToJson(rules: List<KeywordDictionaryRule>): String =
            com.example.voice.KeywordDictionaryEngine.rulesToJson(rules)
    }
}
