package com.example.nexus.engine

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.example.nexus.data.DiagnosticLogEntity
import com.example.nexus.data.NexusWorkspaceRepository
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Zero-permission multi-format file converter, OOXML `.docx` reader/writer, paginated A4 PDF
 * renderer, and diagnostic report exporter for Gemi v26.0 Nexus Workspace.
 */
object MultiFormatAndCryptoEngine {

    const val A4_WIDTH_PT = 595
    const val A4_HEIGHT_PT = 842

    data class ImportedDocument(
        val fileName: String,
        val format: String,
        val textContent: String
    )

    // =========================================================================
    // 1. Zero-Permission SAF Document Reader & Writer
    // =========================================================================

    fun resolveDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else null
                    } else {
                        null
                    }
                }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
    }

    fun readDocumentFromUri(
        context: Context,
        uri: Uri,
        fallbackName: String = "imported_document.txt"
    ): ImportedDocument {
        val displayName = resolveDisplayName(context, uri)?.takeIf { it.isNotBlank() } ?: fallbackName
        val format = NexusWorkspaceRepository.inferFormatFromName(displayName)
        val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: ByteArray(0)
        val extractedText = when (format) {
            "docx" -> extractTextFromDocxBytes(rawBytes)
            "pdf" -> extractReadableTextFromPdfBytes(rawBytes)
            else -> String(rawBytes, StandardCharsets.UTF_8)
        }
        return ImportedDocument(
            fileName = displayName,
            format = format,
            textContent = extractedText
        )
    }

    fun writeBytesToUri(context: Context, uri: Uri, bytes: ByteArray): Boolean {
        return runCatching {
            context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(bytes)
                out.flush()
            }
            true
        }.getOrDefault(false)
    }

    fun writeTextToUri(context: Context, uri: Uri, content: String): Boolean =
        writeBytesToUri(context, uri, content.toByteArray(StandardCharsets.UTF_8))

    // =========================================================================
    // 2. RFC-4180 CSV <-> JSON <-> Markdown Table Conversions
    // =========================================================================

    /**
     * Parses RFC-4180 CSV content including quoted fields, embedded commas, escaped quotes (`""`),
     * and multiline quoted cells.
     */
    fun parseCsvRfc4180(csv: String): List<List<String>> {
        if (csv.isBlank()) return emptyList()
        val normalized = csv.replace("\r\n", "\n").replace('\r', '\n')
        val rows = mutableListOf<List<String>>()
        var currentRow = mutableListOf<String>()
        val currentCell = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < normalized.length) {
            val ch = normalized[i]
            when {
                inQuotes -> {
                    if (ch == '"') {
                        if (i + 1 < normalized.length && normalized[i + 1] == '"') {
                            currentCell.append('"')
                            i++
                        } else {
                            inQuotes = false
                        }
                    } else {
                        currentCell.append(ch)
                    }
                }
                ch == '"' -> {
                    inQuotes = true
                }
                ch == ',' -> {
                    currentRow.add(currentCell.toString())
                    currentCell.setLength(0)
                }
                ch == '\n' -> {
                    currentRow.add(currentCell.toString())
                    currentCell.setLength(0)
                    if (currentRow.size > 1 || currentRow.firstOrNull()?.isNotEmpty() == true) {
                        rows.add(currentRow)
                    }
                    currentRow = mutableListOf()
                }
                else -> {
                    currentCell.append(ch)
                }
            }
            i++
        }
        if (currentCell.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(currentCell.toString())
            if (currentRow.size > 1 || currentRow.firstOrNull()?.isNotEmpty() == true) {
                rows.add(currentRow)
            }
        }
        return rows
    }

    fun escapeCsvCell(value: String): String {
        val needsQuotes = value.contains(',') || value.contains('"') || value.contains('\n') || value.contains('\r')
        return if (!needsQuotes) {
            value
        } else {
            "\"${value.replace("\"", "\"\"")}\""
        }
    }

    fun csvToJson(csv: String): String {
        val rows = parseCsvRfc4180(csv)
        if (rows.isEmpty()) return "[]"
        val headers = rows.first().mapIndexed { idx, raw ->
            raw.trim().ifBlank { "col_${idx + 1}" }
        }
        val array = JSONArray()
        for (row in rows.drop(1)) {
            val obj = JSONObject()
            for (colIndex in headers.indices) {
                val cell = row.getOrNull(colIndex).orEmpty()
                obj.put(headers[colIndex], cell)
            }
            array.put(obj)
        }
        return array.toString(2)
    }

    fun jsonToCsv(json: String): String {
        val trimmed = json.trim()
        if (trimmed.isEmpty()) return ""
        val array = if (trimmed.startsWith("[")) {
            JSONArray(trimmed)
        } else {
            JSONArray().apply { put(JSONObject(trimmed)) }
        }
        if (array.length() == 0) return ""

        val headerSet = LinkedHashSet<String>()
        for (idx in 0 until array.length()) {
            val obj = array.optJSONObject(idx) ?: continue
            val keys = obj.keys()
            while (keys.hasNext()) {
                headerSet.add(keys.next())
            }
        }
        val headers = headerSet.toList()
        if (headers.isEmpty()) return ""

        val sb = StringBuilder()
        sb.append(headers.joinToString(",") { escapeCsvCell(it) }).append('\n')
        for (idx in 0 until array.length()) {
            val obj = array.optJSONObject(idx) ?: continue
            val line = headers.joinToString(",") { key ->
                val rawVal = if (obj.isNull(key)) "" else obj.opt(key)?.toString().orEmpty()
                escapeCsvCell(rawVal)
            }
            sb.append(line)
            if (idx < array.length() - 1) sb.append('\n')
        }
        return sb.toString()
    }

    fun csvToMarkdownTable(csv: String): String {
        val rows = parseCsvRfc4180(csv)
        if (rows.isEmpty()) return ""
        val headers = rows.first().mapIndexed { idx, raw -> raw.trim().ifBlank { "Col ${idx + 1}" } }
        val sb = StringBuilder()
        sb.append("| ").append(headers.joinToString(" | ") { it.replace("|", "\\|") }).append(" |\n")
        sb.append("| ").append(headers.joinToString(" | ") { "---" }).append(" |")
        for (row in rows.drop(1)) {
            sb.append('\n')
            val cells = headers.indices.map { idx ->
                row.getOrNull(idx).orEmpty().replace("\n", " ").replace("|", "\\|")
            }
            sb.append("| ").append(cells.joinToString(" | ")).append(" |")
        }
        return sb.toString()
    }

    // =========================================================================
    // 3. Native OOXML `.docx` ZIP Reader & Writer
    // =========================================================================

    fun writeMarkdownOrTextToDocxBytes(text: String): ByteArray {
        val lines = text.replace("\r\n", "\n").split('\n')
        val documentXml = buildString {
            append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
            append("""<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>""")
            for (rawLine in lines) {
                val headingMatch = Regex("^(#{1,3})\\s+(.*)$").find(rawLine)
                if (headingMatch != null) {
                    val level = headingMatch.groupValues[1].length
                    val headingText = escapeXml(headingMatch.groupValues[2])
                    append("""<w:p><w:pPr><w:pStyle w:val="Heading$level"/></w:pPr>""")
                    append("""<w:r><w:rPr><w:b/></w:rPr><w:t xml:space="preserve">$headingText</w:t></w:r></w:p>""")
                } else {
                    val safeText = escapeXml(rawLine)
                    append("""<w:p><w:r><w:t xml:space="preserve">$safeText</w:t></w:r></w:p>""")
                }
            }
            append("""</w:body></w:document>""")
        }

        val contentTypesXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                <Default Extension="xml" ContentType="application/xml"/>
                <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
            </Types>
        """.trimIndent()

        val relsXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
            </Relationships>
        """.trimIndent()

        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("[Content_Types].xml"))
            zip.write(contentTypesXml.toByteArray(StandardCharsets.UTF_8))
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("_rels/.rels"))
            zip.write(relsXml.toByteArray(StandardCharsets.UTF_8))
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("word/document.xml"))
            zip.write(documentXml.toByteArray(StandardCharsets.UTF_8))
            zip.closeEntry()
        }
        return out.toByteArray()
    }

    fun extractTextFromDocxBytes(docxBytes: ByteArray): String {
        if (docxBytes.isEmpty()) return ""
        var documentXml: String? = null
        ZipInputStream(ByteArrayInputStream(docxBytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (entry.name.equals("word/document.xml", ignoreCase = true)) {
                    documentXml = String(zip.readBytes(), StandardCharsets.UTF_8)
                    break
                }
                entry = zip.nextEntry
            }
        }
        val xml = documentXml ?: return ""
        return parseWordDocumentXml(xml)
    }

    private fun parseWordDocumentXml(xml: String): String {
        return runCatching {
            val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }
            val parser = factory.newPullParser()
            parser.setInput(StringReader(xml))
            val paragraphs = mutableListOf<String>()
            val currentParagraph = StringBuilder()
            var insideTextTag = false
            var headingPrefix = ""

            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        when (parser.name) {
                            "p" -> {
                                currentParagraph.setLength(0)
                                headingPrefix = ""
                            }
                            "pStyle" -> {
                                val styleVal = parser.getAttributeValue(null, "val")
                                    ?: (0 until parser.attributeCount)
                                        .firstOrNull { parser.getAttributeName(it).endsWith("val") }
                                        ?.let { parser.getAttributeValue(it) }
                                headingPrefix = when (styleVal) {
                                    "Heading1" -> "# "
                                    "Heading2" -> "## "
                                    "Heading3" -> "### "
                                    else -> ""
                                }
                            }
                            "t" -> insideTextTag = true
                            "tab" -> currentParagraph.append('\t')
                            "br" -> currentParagraph.append('\n')
                        }
                    }
                    XmlPullParser.TEXT -> {
                        if (insideTextTag) {
                            currentParagraph.append(parser.text.orEmpty())
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        when (parser.name) {
                            "t" -> insideTextTag = false
                            "p" -> paragraphs.add(headingPrefix + currentParagraph.toString())
                        }
                    }
                }
                eventType = parser.next()
            }
            paragraphs.joinToString("\n")
        }.getOrElse {
            // Regex fallback if XmlPullParser is unavailable in plain JVM environment
            Regex("<w:p[\\s>].*?</w:p>", setOf(RegexOption.DOT_MATCHES_ALL))
                .findAll(xml)
                .map { pMatch ->
                    val pXml = pMatch.value
                    val hPrefix = when {
                        pXml.contains("Heading1") -> "# "
                        pXml.contains("Heading2") -> "## "
                        pXml.contains("Heading3") -> "### "
                        else -> ""
                    }
                    val runText = Regex("<w:t[^>]*>(.*?)</w:t>", setOf(RegexOption.DOT_MATCHES_ALL))
                        .findAll(pXml)
                        .joinToString("") { unescapeXml(it.groupValues[1]) }
                    hPrefix + runText
                }
                .joinToString("\n")
        }
    }

    private fun escapeXml(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun unescapeXml(escaped: String): String = escaped
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")

    // =========================================================================
    // 4. Native Paginated A4 PDF Renderer & Text Extractor
    // =========================================================================

    fun renderTextToPaginatedA4PdfBytes(
        title: String,
        bodyText: String,
        fontStyle: PdfFontStyle = PdfFontStyle.SANS_SERIF,
        author: String? = null,
        subject: String? = null,
        exportedAtMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): ByteArray {
        val marginPt = 42f
        val usableWidth = A4_WIDTH_PT - (marginPt * 2f)
        val lineHeight = 15f
        val maxCharsPerLine = if (fontStyle == PdfFontStyle.MONOSPACE) 74 else 78

        val wrappedLines = wrapLinesForA4(bodyText, maxCharsPerLine)
        val linesPerPage = ((A4_HEIGHT_PT - 120f) / lineHeight).toInt().coerceAtLeast(10)
        val chunks = if (wrappedLines.isEmpty()) listOf(listOf("")) else wrappedLines.chunked(linesPerPage)
        val metadata = PdfMetadataEngine.buildWorkspacePdfMetadata(
            title = title,
            bodyText = bodyText,
            fontStyle = fontStyle,
            exportedAtMs = exportedAtMs,
            timeZone = timeZone,
            authorOverride = author,
            subjectOverride = subject
        )

        if (!Build.FINGERPRINT.equals("robolectric", ignoreCase = true)) {
            val document = PdfDocument()
            val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(15, 23, 42)
                textSize = 14f
                typeface = Typeface.create(fontStyle.androidTypefaceFamily, Typeface.BOLD)
            }
            val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(30, 41, 59)
                textSize = 10.5f
                typeface = Typeface.create(fontStyle.androidTypefaceFamily, Typeface.NORMAL)
            }
            val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(100, 116, 139)
                textSize = 9f
                typeface = Typeface.create(fontStyle.androidTypefaceFamily, Typeface.NORMAL)
            }

            try {
                chunks.forEachIndexed { pageIndex, pageLines ->
                    val pageInfo = PdfDocument.PageInfo.Builder(A4_WIDTH_PT, A4_HEIGHT_PT, pageIndex + 1).create()
                    val page = document.startPage(pageInfo)
                    val canvas: Canvas = page.canvas
                    canvas.drawColor(Color.WHITE)

                    canvas.drawText(
                        title.take(64),
                        marginPt,
                        marginPt + 8f,
                        titlePaint
                    )

                    var y = marginPt + 34f
                    for (line in pageLines) {
                        if (y > usableWidth + 240f && y > A4_HEIGHT_PT - 48f) break
                        canvas.drawText(line, marginPt, y, bodyPaint)
                        y += lineHeight
                    }

                    canvas.drawText(
                        "Gemi v26.0 Nexus Workspace • Page ${pageIndex + 1} of ${chunks.size}",
                        marginPt,
                        A4_HEIGHT_PT - 24f,
                        footerPaint
                    )
                    document.finishPage(page)
                }

                val out = ByteArrayOutputStream()
                document.writeTo(out)
                val rendered = out.toByteArray()
                if (rendered.isNotEmpty()) {
                    return PdfMetadataEngine.injectInfoMetadataIfClassicPdf(rendered, metadata)
                }
            } catch (_: Throwable) {
                // Fall through to pure-Kotlin A4 PDF 1.4 writer when native libpdfium is unavailable.
            } finally {
                runCatching { document.close() }
            }
        }
        return buildMinimalStandardPdfFallback(title, chunks, fontStyle, metadata)
    }

    private fun wrapLinesForA4(text: String, maxCharsPerLine: Int): List<String> {
        val result = mutableListOf<String>()
        for (rawLine in text.replace("\r\n", "\n").split('\n')) {
            if (rawLine.length <= maxCharsPerLine) {
                result.add(rawLine)
            } else {
                var start = 0
                while (start < rawLine.length) {
                    val end = (start + maxCharsPerLine).coerceAtMost(rawLine.length)
                    result.add(rawLine.substring(start, end))
                    start = end
                }
            }
        }
        return result
    }

    private fun buildMinimalStandardPdfFallback(
        title: String,
        chunks: List<List<String>>,
        fontStyle: PdfFontStyle,
        metadata: PdfDocumentMetadata
    ): ByteArray {
        val escapedTitle = PdfMetadataEngine.escapePdfString(title)
        val regularFontObjId = 3
        val boldFontObjId = 4
        val infoObjId = 5
        val firstPageObjId = 6
        val pageIds = chunks.indices.map { idx -> firstPageObjId + (idx * 2) }
        val kidsRefs = pageIds.joinToString(" ") { "$it 0 R" }

        val sb = StringBuilder()
        val offsets = linkedMapOf<Int, Int>()
        fun appendObject(id: Int, body: String) {
            offsets[id] = sb.length
            sb.append(body)
        }

        sb.append("%PDF-1.4\n")
        appendObject(1, "1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n")
        appendObject(2, "2 0 obj << /Type /Pages /Kids [$kidsRefs] /Count ${chunks.size} >> endobj\n")
        appendObject(regularFontObjId, "$regularFontObjId 0 obj << /Type /Font /Subtype /Type1 /BaseFont /${fontStyle.pdfRegularBaseFont} >> endobj\n")
        appendObject(boldFontObjId, "$boldFontObjId 0 obj << /Type /Font /Subtype /Type1 /BaseFont /${fontStyle.pdfBoldBaseFont} >> endobj\n")
        appendObject(infoObjId, "$infoObjId 0 obj ${metadata.toInfoDictionaryContent()} endobj\n")

        chunks.forEachIndexed { idx, pageLines ->
            val pageObjId = firstPageObjId + (idx * 2)
            val contentObjId = pageObjId + 1
            val contentOps = buildString {
                append("BT /F2 12 Tf 42 798 Td ($escapedTitle) Tj ET\n")
                var y = 774
                for (line in pageLines) {
                    val safe = PdfMetadataEngine.escapePdfString(line)
                    append("BT /F1 10 Tf 42 $y Td ($safe) Tj ET\n")
                    y -= 15
                    if (y < 48) break
                }
                append("BT /F1 9 Tf 42 24 Td (Gemi v26.0 Nexus Workspace - Page ${idx + 1} of ${chunks.size}) Tj ET\n")
            }
            val contentLength = contentOps.toByteArray(StandardCharsets.US_ASCII).size
            appendObject(
                pageObjId,
                "$pageObjId 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 $A4_WIDTH_PT $A4_HEIGHT_PT] " +
                    "/Contents $contentObjId 0 R /Resources << /Font << /F1 $regularFontObjId 0 R /F2 $boldFontObjId 0 R >> >> >> endobj\n"
            )
            appendObject(
                contentObjId,
                "$contentObjId 0 obj << /Length $contentLength >> stream\n" +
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

    fun extractReadableTextFromPdfBytes(pdfBytes: ByteArray): String {
        if (pdfBytes.isEmpty()) return ""
        val rawLatin = String(pdfBytes, StandardCharsets.ISO_8859_1)
        val matches = Regex("\\(([^()\\\\]*(?:\\\\.[^()\\\\]*)*)\\)\\s*Tj")
            .findAll(rawLatin)
            .map { match ->
                match.groupValues[1]
                    .replace("\\(", "(")
                    .replace("\\)", ")")
                    .replace("\\\\", "\\")
            }
            .toList()
        return if (matches.isNotEmpty()) {
            matches.joinToString("\n")
        } else {
            "[Imported PDF binary (${pdfBytes.size} bytes)]"
        }
    }

    // =========================================================================
    // 5. Diagnostic Telemetry Exporters (JSON / CSV / PDF)
    // =========================================================================

    fun exportDiagnosticsToJson(logs: List<DiagnosticLogEntity>): String {
        val formatter = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US)
        val array = JSONArray()
        for (log in logs) {
            val obj = JSONObject().apply {
                put("logId", log.logId)
                put("timestampMs", log.timestampMs)
                put("isoTimestamp", formatter.format(Date(log.timestampMs)))
                put("subsystem", log.subsystem)
                put("level", log.level)
                put("eventTag", log.eventTag)
                put("message", log.message)
            }
            array.put(obj)
        }
        return array.toString(2)
    }

    fun exportDiagnosticsToCsv(logs: List<DiagnosticLogEntity>): String {
        val sb = StringBuilder()
        sb.append("logId,timestampMs,subsystem,level,eventTag,message\n")
        logs.forEachIndexed { index, log ->
            sb.append(log.logId).append(',')
                .append(log.timestampMs).append(',')
                .append(escapeCsvCell(log.subsystem)).append(',')
                .append(escapeCsvCell(log.level)).append(',')
                .append(escapeCsvCell(log.eventTag)).append(',')
                .append(escapeCsvCell(log.message))
            if (index < logs.lastIndex) sb.append('\n')
        }
        return sb.toString()
    }

    fun exportDiagnosticsToPdfBytes(logs: List<DiagnosticLogEntity>): ByteArray {
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val formattedBody = logs.joinToString("\n") { log ->
            "[${formatter.format(Date(log.timestampMs))}] [${log.level}] ${log.subsystem}/${log.eventTag}: ${log.message}"
        }.ifBlank { "No diagnostic entries recorded." }
        return renderTextToPaginatedA4PdfBytes(
            title = "Gemi v26.0 — Diagnostic Telemetry Report",
            bodyText = formattedBody
        )
    }
}
