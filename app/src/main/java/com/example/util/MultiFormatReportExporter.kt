package com.example.util

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class GemiReportFormat(
    val extension: String,
    val mimeType: String,
    val displayLabel: String
) {
    JSON("json", "application/json", "JSON"),
    CSV("csv", "text/csv", "CSV"),
    MD("md", "text/markdown", "MD"),
    TXT("txt", "text/plain", "TXT"),
    DOC("doc", "application/msword", "DOC"),
    PDF("pdf", "application/pdf", "PDF");

    companion object {
        fun fromExtension(raw: String?): GemiReportFormat =
            entries.firstOrNull { it.extension.equals(raw?.trim(), ignoreCase = true) } ?: TXT
    }
}

data class StructuredReportDocument(
    val title: String,
    val subtitle: String,
    val generatedAtLabel: String,
    val jsonContent: String,
    val markdownContent: String,
    val plainTextContent: String,
    val htmlBodyContent: String,
    val pdfLines: List<String>,
    val csvContent: String = ""
)

/**
 * Shared 6-format exporter (.json, .csv, .md, .txt, Word-compatible .doc, and native PdfDocument .pdf)
 * used by the Analytics Dashboard (#2) and the 20-Command History Log (#5).
 */
object MultiFormatReportExporter {

    fun buildSuggestedFileName(
        prefix: String,
        format: GemiReportFormat,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))
        val cleanPrefix = prefix.lowercase(Locale.US).replace(Regex("[^a-z0-9_]+"), "_").trim('_')
        return "${cleanPrefix}_$stamp.${format.extension}"
    }

    fun buildWordCompatibleDocHtml(document: StructuredReportDocument): String {
        val escapedTitle = escapeHtml(document.title)
        val escapedSubtitle = escapeHtml(document.subtitle)
        val escapedGenerated = escapeHtml(document.generatedAtLabel)
        return buildString {
            appendLine("""<html xmlns:o="urn:schemas-microsoft-com:office:office" xmlns:w="urn:schemas-microsoft-com:office:word" xmlns="http://www.w3.org/TR/REC-html40">""")
            appendLine("<head>")
            appendLine("""<meta http-equiv="Content-Type" content="text/html; charset=utf-8" />""")
            appendLine("<title>$escapedTitle</title>")
            appendLine(
                """
                <style>
                body { font-family: Calibri, Arial, sans-serif; color: #1f2937; margin: 24px; line-height: 1.45; }
                h1 { color: #0f172a; font-size: 20pt; margin-bottom: 4px; }
                .subtitle { color: #475569; font-size: 11pt; margin-bottom: 12px; }
                .meta { color: #64748b; font-size: 9.5pt; margin-bottom: 18px; border-bottom: 1px solid #cbd5e1; padding-bottom: 8px; }
                h2 { color: #1e293b; font-size: 14pt; margin-top: 18px; }
                table { width: 100%; border-collapse: collapse; margin-top: 10px; font-size: 10pt; }
                th, td { border: 1px solid #cbd5e1; padding: 6px 8px; text-align: left; }
                th { background-color: #f1f5f9; font-weight: bold; }
                .badge-ok { color: #047857; font-weight: bold; }
                .badge-warn { color: #b91c1c; font-weight: bold; }
                </style>
                """.trimIndent()
            )
            appendLine("</head>")
            appendLine("<body>")
            appendLine("<h1>$escapedTitle</h1>")
            appendLine("""<div class="subtitle">$escapedSubtitle</div>""")
            appendLine("""<div class="meta">Generated: $escapedGenerated</div>""")
            appendLine(document.htmlBodyContent)
            appendLine("</body>")
            appendLine("</html>")
        }
    }

    fun writePdfBytes(document: StructuredReportDocument): ByteArray {
        return runCatching {
            val pdfDocument = PdfDocument()
            try {
                val pageWidth = 595
                val pageHeight = 842
                val marginHorizontal = 40f
                val maxTextWidth = pageWidth - marginHorizontal * 2f

                val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.parseColor("#0F172A")
                    textSize = 17f
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                }
                val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.parseColor("#475569")
                    textSize = 10.5f
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
                }
                val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.parseColor("#1E293B")
                    textSize = 10f
                    typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
                }
                val dividerPaint = Paint().apply {
                    color = Color.parseColor("#CBD5E1")
                    strokeWidth = 1f
                }

                var pageNumber = 1
                var currentPage = pdfDocument.startPage(
                    PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
                )
                var canvas = currentPage.canvas
                var y = 48f

                canvas.drawText(document.title.take(72), marginHorizontal, y, titlePaint)
                y += 18f
                canvas.drawText(document.subtitle.take(96), marginHorizontal, y, subtitlePaint)
                y += 15f
                canvas.drawText("Generated: ${document.generatedAtLabel}", marginHorizontal, y, subtitlePaint)
                y += 10f
                canvas.drawLine(marginHorizontal, y, pageWidth - marginHorizontal, y, dividerPaint)
                y += 18f

                val wrappedLines = document.pdfLines.flatMap { rawLine ->
                    wrapLine(rawLine, bodyPaint, maxTextWidth)
                }

                for (line in wrappedLines) {
                    if (y > pageHeight - 44f) {
                        pdfDocument.finishPage(currentPage)
                        pageNumber++
                        currentPage = pdfDocument.startPage(
                            PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create()
                        )
                        canvas = currentPage.canvas
                        y = 44f
                        canvas.drawText(
                            "${document.title.take(54)} (Page $pageNumber)",
                            marginHorizontal,
                            y,
                            subtitlePaint
                        )
                        y += 18f
                    }
                    canvas.drawText(line, marginHorizontal, y, bodyPaint)
                    y += 14f
                }

                pdfDocument.finishPage(currentPage)
                val baos = ByteArrayOutputStream()
                pdfDocument.writeTo(baos)
                baos.toByteArray()
            } finally {
                runCatching { pdfDocument.close() }
            }
        }.getOrElse {
            buildMinimalFallbackPdfBytes(document)
        }
    }

    private fun buildMinimalFallbackPdfBytes(document: StructuredReportDocument): ByteArray {
        fun escapePdfString(raw: String): String = raw
            .replace("\\", "\\\\")
            .replace("(", "\\(")
            .replace(")", "\\)")
            .filter { it.code in 32..126 }

        val lines = buildList {
            add(document.title.take(80))
            add(document.subtitle.take(96))
            add("Generated: ${document.generatedAtLabel}")
            add("------------------------------------------------------------")
            document.pdfLines.take(44).forEach { add(it.take(96)) }
        }

        val contentStream = buildString {
            appendLine("BT")
            appendLine("/F1 10 Tf")
            var y = 780
            for (line in lines) {
                if (y < 40) break
                appendLine("1 0 0 1 40 $y Tm")
                appendLine("(${escapePdfString(line)}) Tj")
                y -= 14
            }
            appendLine("ET")
        }
        val contentBytes = contentStream.toByteArray(Charsets.US_ASCII)

        val objects = listOf(
            "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n",
            "2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n",
            "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>\nendobj\n",
            "4 0 obj\n<< /Length ${contentBytes.size} >>\nstream\n$contentStream\nendstream\nendobj\n",
            "5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n"
        )

        val out = ByteArrayOutputStream()
        out.write("%PDF-1.4\n".toByteArray(Charsets.US_ASCII))
        val offsets = mutableListOf(0)
        for (obj in objects) {
            offsets.add(out.size())
            out.write(obj.toByteArray(Charsets.US_ASCII))
        }
        val xrefOffset = out.size()
        val xref = buildString {
            appendLine("xref")
            appendLine("0 ${objects.size + 1}")
            appendLine("0000000000 65535 f ")
            for (i in 1..objects.size) {
                appendLine(String.format(Locale.US, "%010d 00000 n ", offsets[i]))
            }
            appendLine("trailer")
            appendLine("<< /Size ${objects.size + 1} /Root 1 0 R >>")
            appendLine("startxref")
            appendLine("$xrefOffset")
            append("%%EOF")
        }
        out.write(xref.toByteArray(Charsets.US_ASCII))
        return out.toByteArray()
    }

    fun writeReportToStream(
        outputStream: OutputStream,
        format: GemiReportFormat,
        document: StructuredReportDocument
    ) {
        when (format) {
            GemiReportFormat.JSON -> outputStream.write(document.jsonContent.toByteArray(Charsets.UTF_8))
            GemiReportFormat.CSV -> outputStream.write(resolveCsvContent(document).toByteArray(Charsets.UTF_8))
            GemiReportFormat.MD -> outputStream.write(document.markdownContent.toByteArray(Charsets.UTF_8))
            GemiReportFormat.TXT -> outputStream.write(document.plainTextContent.toByteArray(Charsets.UTF_8))
            GemiReportFormat.DOC -> outputStream.write(buildWordCompatibleDocHtml(document).toByteArray(Charsets.UTF_8))
            GemiReportFormat.PDF -> outputStream.write(writePdfBytes(document))
        }
        outputStream.flush()
    }

    fun writeTempExportFile(
        context: Context,
        fileNamePrefix: String,
        format: GemiReportFormat,
        document: StructuredReportDocument
    ): File {
        val dir = File(context.cacheDir, "gemi_reports").apply { mkdirs() }
        val file = File(dir, buildSuggestedFileName(fileNamePrefix, format))
        file.outputStream().use { out ->
            writeReportToStream(out, format, document)
        }
        return file
    }

    fun writeReportToUri(
        context: Context,
        targetUri: Uri,
        format: GemiReportFormat,
        document: StructuredReportDocument
    ): Result<String> = runCatching {
        val stream = context.contentResolver.openOutputStream(targetUri)
            ?: error("Unable to open destination file stream.")
        stream.use { out ->
            writeReportToStream(out, format, document)
        }
        "Saved ${format.displayLabel} report successfully."
    }

    fun shareReportFile(
        context: Context,
        fileNamePrefix: String,
        format: GemiReportFormat,
        document: StructuredReportDocument,
        subject: String
    ): Result<Unit> = runCatching {
        val exported = writeTempExportFile(context, fileNamePrefix, format, document)
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            exported
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = format.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, subject)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "Share ${format.displayLabel} Report").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    fun copyReportToClipboard(
        context: Context,
        format: GemiReportFormat,
        document: StructuredReportDocument
    ) {
        val text = when (format) {
            GemiReportFormat.JSON -> document.jsonContent
            GemiReportFormat.CSV -> resolveCsvContent(document)
            GemiReportFormat.MD -> document.markdownContent
            GemiReportFormat.TXT -> document.plainTextContent
            GemiReportFormat.DOC -> document.markdownContent
            GemiReportFormat.PDF -> document.plainTextContent
        }
        ClipboardHelper.copyPlainText(
            context = context,
            label = document.title,
            text = text,
            toastMessage = "Copied ${format.displayLabel} report to clipboard"
        )
    }

    fun showSaveResultToast(context: Context, result: Result<String>) {
        val msg = result.getOrElse { err -> "Export failed: ${err.localizedMessage ?: "unknown error"}" }
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    fun resolveCsvContent(document: StructuredReportDocument): String {
        if (document.csvContent.isNotBlank()) return document.csvContent
        return buildString {
            appendLine("title,generated_at,entry")
            val sourceLines = document.pdfLines.ifEmpty {
                document.plainTextContent.lines().filter { it.isNotBlank() }
            }
            if (sourceLines.isEmpty()) {
                appendLine(
                    listOf(
                        escapeCsvField(document.title),
                        escapeCsvField(document.generatedAtLabel),
                        escapeCsvField(document.subtitle)
                    ).joinToString(",")
                )
            } else {
                sourceLines.forEach { line ->
                    appendLine(
                        listOf(
                            escapeCsvField(document.title),
                            escapeCsvField(document.generatedAtLabel),
                            escapeCsvField(line)
                        ).joinToString(",")
                    )
                }
            }
        }
    }

    fun escapeCsvField(raw: String): String {
        val needsQuoting = raw.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        return if (needsQuoting) {
            "\"${raw.replace("\"", "\"\"")}\""
        } else {
            raw
        }
    }

    fun escapeHtml(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun wrapLine(text: String, paint: Paint, maxWidth: Float): List<String> {
        if (text.isEmpty()) return listOf("")
        val result = mutableListOf<String>()
        var remaining = text
        while (remaining.isNotEmpty()) {
            val count = paint.breakText(remaining, true, maxWidth, null).coerceAtLeast(1)
            if (count >= remaining.length) {
                result.add(remaining)
                break
            }
            var breakIdx = count
            val lastSpace = remaining.lastIndexOf(' ', count - 1)
            if (lastSpace > count / 3) {
                breakIdx = lastSpace + 1
            }
            result.add(remaining.substring(0, breakIdx).trimEnd())
            remaining = remaining.substring(breakIdx).trimStart()
        }
        return result
    }
}
