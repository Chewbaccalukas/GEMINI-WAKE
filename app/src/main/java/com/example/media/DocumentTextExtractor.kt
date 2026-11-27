package com.example.media

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.Locale
import java.util.zip.ZipInputStream

sealed class DocumentValidationResult {
    data object Valid : DocumentValidationResult()
    data class Rejected(val reason: String, val isUnsupportedType: Boolean = false) : DocumentValidationResult()
}

/**
 * Extracts clean, bounded UTF-8 readable text from plain text, source code, markup,
 * RTF, legacy `.doc`, and OOXML `.docx` documents without requiring external dependencies.
 */
object DocumentTextExtractor {

    const val DEFAULT_MAX_EXTRACTED_CHARS = 200_000
    const val MAX_NON_PDF_DOCUMENT_BYTES = 12L * 1024L * 1024L
    const val MAX_PDF_DOCUMENT_BYTES = 20L * 1024L * 1024L
    const val STREAM_COPY_TIMEOUT_MS = 12_000L

    private const val MAX_ZIP_ENTRY_BYTES = 4 * 1024 * 1024
    private const val MAX_TOTAL_ZIP_BYTES = 8 * 1024 * 1024
    private const val MAX_ZIP_ENTRIES = 256
    private const val MAX_LEGACY_DOC_SCAN_BYTES = 2 * 1024 * 1024
    private const val MAX_LEGACY_RUNS = 4096

    val UNSUPPORTED_BINARY_EXTENSIONS = setOf(
        "zip", "apk", "exe", "tar", "gz", "tgz", "bz2", "xz", "7z", "rar",
        "jar", "so", "bin", "dll", "dmg", "iso", "xlsx", "xls", "pptx", "ppt",
        "ods", "odp", "odt", "db", "sqlite", "class", "dex"
    )

    private val UNSUPPORTED_BINARY_MIMES = setOf(
        "application/zip",
        "application/x-zip-compressed",
        "application/vnd.android.package-archive",
        "application/x-msdownload",
        "application/x-executable",
        "application/x-sharedlib",
        "application/java-archive",
        "application/x-tar",
        "application/gzip",
        "application/x-gzip",
        "application/x-7z-compressed",
        "application/x-rar-compressed",
        "application/vnd.rar",
        "application/vnd.ms-excel",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.ms-powerpoint",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "application/vnd.oasis.opendocument.text",
        "application/vnd.oasis.opendocument.spreadsheet",
        "application/vnd.oasis.opendocument.presentation",
        "application/x-unsupported-binary"
    )

    fun isOfficeDocumentExtension(ext: String): Boolean {
        return ext.lowercase(Locale.US) in setOf("doc", "docx", "rtf")
    }

    fun isExplicitlyUnsupportedBinary(fileName: String?, mimeType: String?): Boolean {
        val ext = fileName?.substringAfterLast('.', "")?.lowercase(Locale.US)?.trim().orEmpty()
        if (ext in UNSUPPORTED_BINARY_EXTENSIONS) return true
        val cleanMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        return cleanMime in UNSUPPORTED_BINARY_MIMES ||
            cleanMime.contains("unsupported-binary") ||
            cleanMime.contains("spreadsheetml") ||
            cleanMime.contains("presentationml")
    }

    fun validateMetadataEarly(
        fileName: String?,
        mimeType: String?,
        reportedSizeBytes: Long?,
        isMediaOrAudio: Boolean = false
    ): DocumentValidationResult {
        val displayName = fileName?.takeIf { it.isNotBlank() } ?: "attachment"
        if (isExplicitlyUnsupportedBinary(displayName, mimeType)) {
            return DocumentValidationResult.Rejected(
                reason = "Unsupported file format ($displayName). Allowed: images, videos, PDFs, .doc/.docx/.rtf, .txt, .md, .csv, .json, and code files.",
                isUnsupportedType = true
            )
        }
        if (isMediaOrAudio) {
            return DocumentValidationResult.Valid
        }
        val cleanMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        val ext = displayName.substringAfterLast('.', "").lowercase(Locale.US).trim()
        val isPdf = ext == "pdf" || cleanMime == "application/pdf" || cleanMime == "application/x-pdf"
        if (reportedSizeBytes != null && reportedSizeBytes > 0L) {
            if (isPdf && reportedSizeBytes > MAX_PDF_DOCUMENT_BYTES) {
                return DocumentValidationResult.Rejected(
                    reason = "PDF ($displayName) exceeds Gemini's 20 MB multimodal attachment limit."
                )
            }
            if (!isPdf && reportedSizeBytes > MAX_NON_PDF_DOCUMENT_BYTES) {
                val maxMb = MAX_NON_PDF_DOCUMENT_BYTES / (1024L * 1024L)
                return DocumentValidationResult.Rejected(
                    reason = "Document ($displayName) exceeds the $maxMb MB non-PDF upload limit."
                )
            }
        }
        return DocumentValidationResult.Valid
    }

    fun validateHeaderBytes(
        headerBytes: ByteArray?,
        fileName: String?,
        mimeType: String?,
        isMediaOrAudio: Boolean = false
    ): DocumentValidationResult {
        if (isMediaOrAudio) return DocumentValidationResult.Valid
        if (headerBytes == null || headerBytes.isEmpty()) return DocumentValidationResult.Valid

        val displayName = fileName?.takeIf { it.isNotBlank() } ?: "attachment"
        val ext = displayName.substringAfterLast('.', "").lowercase(Locale.US).trim()
        val cleanMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()

        // Valid PDF header always allowed (even if filename lacked .pdf extension)
        if (headerBytes.size >= 4 &&
            headerBytes[0] == '%'.code.toByte() &&
            headerBytes[1] == 'P'.code.toByte() &&
            headerBytes[2] == 'D'.code.toByte() &&
            headerBytes[3] == 'F'.code.toByte()
        ) {
            return DocumentValidationResult.Valid
        }

        val isKnownDocx = ext == "docx" || cleanMime.contains("wordprocessingml")
        val isKnownLegacyDoc = ext == "doc" || cleanMime == "application/msword"

        // Check unambiguous binary/archive/executable magic headers
        if (isZipContainerBytes(headerBytes) && !isKnownDocx) {
            return DocumentValidationResult.Rejected(
                reason = "Unsupported archive or binary Office container in $displayName. Only .docx documents are extracted from ZIP containers.",
                isUnsupportedType = true
            )
        }
        if (hasDisallowedBinaryMagic(headerBytes)) {
            return DocumentValidationResult.Rejected(
                reason = "Unsupported binary executable or compressed archive ($displayName).",
                isUnsupportedType = true
            )
        }
        if (!isKnownDocx && !isKnownLegacyDoc && isMostlyBinaryNoise(headerBytes)) {
            return DocumentValidationResult.Rejected(
                reason = "Cannot extract readable text from binary file ($displayName).",
                isUnsupportedType = true
            )
        }
        return DocumentValidationResult.Valid
    }

    private fun hasDisallowedBinaryMagic(bytes: ByteArray): Boolean {
        // ELF executable: 0x7F E L F
        if (bytes.size >= 4 &&
            bytes[0] == 0x7F.toByte() &&
            bytes[1] == 'E'.code.toByte() &&
            bytes[2] == 'L'.code.toByte() &&
            bytes[3] == 'F'.code.toByte()
        ) return true

        // GZIP: 0x1F 0x8B 0x08
        if (bytes.size >= 3 &&
            bytes[0] == 0x1F.toByte() &&
            bytes[1] == 0x8B.toByte() &&
            bytes[2] == 0x08.toByte()
        ) return true

        // 7z: 37 7A BC AF 27 1C
        if (bytes.size >= 6 &&
            bytes[0] == 0x37.toByte() &&
            bytes[1] == 0x7A.toByte() &&
            bytes[2] == 0xBC.toByte() &&
            bytes[3] == 0xAF.toByte() &&
            bytes[4] == 0x27.toByte() &&
            bytes[5] == 0x1C.toByte()
        ) return true

        // RAR: Rar!
        if (bytes.size >= 4 &&
            bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'a'.code.toByte() &&
            bytes[2] == 'r'.code.toByte() &&
            bytes[3] == '!'.code.toByte()
        ) return true

        // SQLite 3 database header
        if (bytes.size >= 16 &&
            String(bytes, 0, 15, Charsets.US_ASCII) == "SQLite format 3"
        ) return true

        // Windows PE/EXE ("MZ" accompanied by binary control bytes)
        if (bytes.size >= 4 &&
            bytes[0] == 'M'.code.toByte() &&
            bytes[1] == 'Z'.code.toByte() &&
            isMostlyBinaryNoise(bytes)
        ) return true

        return false
    }

    fun isZipContainerBytes(bytes: ByteArray?): Boolean {
        return bytes != null &&
            bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() &&
            bytes[3] == 0x04.toByte()
    }

    fun isOle2LegacyDocBytes(bytes: ByteArray?): Boolean {
        return bytes != null &&
            bytes.size >= 8 &&
            bytes[0] == 0xD0.toByte() &&
            bytes[1] == 0xCF.toByte() &&
            bytes[2] == 0x11.toByte() &&
            bytes[3] == 0xE0.toByte() &&
            bytes[4] == 0xA1.toByte() &&
            bytes[5] == 0xB1.toByte() &&
            bytes[6] == 0x1A.toByte() &&
            bytes[7] == 0xE1.toByte()
    }

    fun extractReadableText(
        bytes: ByteArray?,
        fileName: String? = null,
        mimeType: String? = null,
        maxChars: Int = DEFAULT_MAX_EXTRACTED_CHARS
    ): String {
        if (bytes == null || bytes.isEmpty()) return ""
        val safeCap = maxChars.coerceIn(1, 500_000)
        val ext = fileName?.substringAfterLast('.', "")?.lowercase(Locale.US).orEmpty()
        val cleanMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()

        val isZip = isZipContainerBytes(bytes)
        if (isZip) {
            val isDocxCandidate = ext == "docx" || cleanMime.contains("wordprocessingml") || (ext.isBlank() && cleanMime.isBlank())
            if (!isDocxCandidate) {
                return ""
            }
            val docxText = extractDocxText(bytes, safeCap)
            if (docxText.isNotBlank()) return docxText
            if (ext == "docx" || cleanMime.contains("wordprocessingml")) {
                return ""
            }
        }

        if (startsWithAscii(bytes, "{\\rtf")) {
            return extractRtfText(decodeTextWithBom(bytes, safeCap * 3), safeCap)
        }

        val isOle2Doc = isOle2LegacyDocBytes(bytes)
        val looksBinaryNoise = isMostlyBinaryNoise(bytes)
        if (isOle2Doc || (looksBinaryNoise && (ext == "doc" || cleanMime == "application/msword"))) {
            return extractLegacyDocText(bytes, safeCap)
        }

        if (looksBinaryNoise) {
            return ""
        }

        return decodeTextWithBom(bytes, safeCap)
    }

    fun toNormalizedUtf8Bytes(
        bytes: ByteArray,
        fileName: String? = null,
        mimeType: String? = null,
        maxChars: Int = DEFAULT_MAX_EXTRACTED_CHARS
    ): ByteArray {
        val extracted = extractReadableText(
            bytes = bytes,
            fileName = fileName,
            mimeType = mimeType,
            maxChars = maxChars
        )
        return if (extracted.isNotEmpty()) {
            extracted.toByteArray(Charsets.UTF_8)
        } else {
            ByteArray(0)
        }
    }

    fun decodeTextWithBom(bytes: ByteArray, maxChars: Int = DEFAULT_MAX_EXTRACTED_CHARS): String {
        if (bytes.isEmpty()) return ""
        val (charset, offset) = when {
            bytes.size >= 3 &&
                bytes[0] == 0xEF.toByte() &&
                bytes[1] == 0xBB.toByte() &&
                bytes[2] == 0xBF.toByte() -> Charsets.UTF_8 to 3
            bytes.size >= 2 &&
                bytes[0] == 0xFF.toByte() &&
                bytes[1] == 0xFE.toByte() -> Charsets.UTF_16LE to 2
            bytes.size >= 2 &&
                bytes[0] == 0xFE.toByte() &&
                bytes[1] == 0xFF.toByte() -> Charsets.UTF_16BE to 2
            looksLikeUnbommedUtf16Le(bytes) -> Charsets.UTF_16LE to 0
            looksLikeUnbommedUtf16Be(bytes) -> Charsets.UTF_16BE to 0
            else -> Charsets.UTF_8 to 0
        }
        val maxByteSlice = minOf(bytes.size - offset, maxChars * 4).coerceAtLeast(0)
        val raw = runCatching {
            String(bytes, offset, maxByteSlice, charset)
        }.getOrElse {
            String(bytes, offset, maxByteSlice, Charset.forName("UTF-8"))
        }
        return raw
            .replace("\u0000", "")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .trim()
            .take(maxChars)
    }

    private fun extractDocxText(bytes: ByteArray, maxChars: Int): String {
        return runCatching {
            val collectedSections = linkedMapOf<String, String>()
            var entriesProcessed = 0
            var totalDecompressedBytes = 0
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null && entriesProcessed < MAX_ZIP_ENTRIES && totalDecompressedBytes < MAX_TOTAL_ZIP_BYTES) {
                    entriesProcessed++
                    val entryName = entry.name.lowercase(Locale.US)
                    // Abort early if this ZIP is actually an Excel, PowerPoint, or Android APK package
                    if (entryName == "xl/workbook.xml" ||
                        entryName == "ppt/presentation.xml" ||
                        entryName == "androidmanifest.xml" ||
                        entryName == "classes.dex"
                    ) {
                        return@runCatching ""
                    }
                    val isReadableWordXml = !entry.isDirectory && (
                        entryName == "word/document.xml" ||
                            (entryName.startsWith("word/header") && entryName.endsWith(".xml")) ||
                            (entryName.startsWith("word/footer") && entryName.endsWith(".xml")) ||
                            entryName == "word/footnotes.xml" ||
                            entryName == "word/endnotes.xml"
                        )
                    if (isReadableWordXml) {
                        val remainingBudget = (MAX_TOTAL_ZIP_BYTES - totalDecompressedBytes)
                            .coerceIn(0, MAX_ZIP_ENTRY_BYTES)
                        val xmlBytes = readZipEntryBounded(zis, remainingBudget)
                        totalDecompressedBytes += xmlBytes.size
                        val parsed = parseWordprocessingXml(xmlBytes, maxChars)
                        if (parsed.isNotBlank()) {
                            collectedSections[entryName] = parsed
                        }
                    }
                    runCatching { zis.closeEntry() }
                    entry = zis.nextEntry
                }
            }
            if (collectedSections.isEmpty()) return@runCatching ""
            val orderedKeys = collectedSections.keys.sortedWith(
                compareBy<String>(
                    {
                        when {
                            it.startsWith("word/header") -> 0
                            it == "word/document.xml" -> 1
                            it == "word/footnotes.xml" -> 2
                            it == "word/endnotes.xml" -> 3
                            else -> 4
                        }
                    },
                    { it }
                )
            )
            val sb = StringBuilder()
            for (key in orderedKeys) {
                val section = collectedSections[key].orEmpty().trim()
                if (section.isBlank()) continue
                if (sb.isNotEmpty()) sb.append("\n\n")
                val remaining = maxChars - sb.length
                if (remaining <= 0) break
                sb.append(section.take(remaining))
            }
            sb.toString().trim().take(maxChars)
        }.getOrDefault("")
    }

    private fun readZipEntryBounded(zis: ZipInputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (total < maxBytes) {
            val toRead = minOf(buf.size, maxBytes - total)
            val read = zis.read(buf, 0, toRead)
            if (read <= 0) break
            out.write(buf, 0, read)
            total += read
        }
        return out.toByteArray()
    }

    private fun parseWordprocessingXml(xmlBytes: ByteArray, maxChars: Int): String {
        if (xmlBytes.isEmpty()) return ""
        val sb = StringBuilder()
        val factory = XmlPullParserFactory.newInstance().apply {
            isNamespaceAware = true
        }
        val parser = factory.newPullParser()
        parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")
        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT && sb.length < maxChars) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val localName = parser.name?.substringAfter(':')?.lowercase(Locale.US).orEmpty()
                    when (localName) {
                        "t", "deltext", "instrtext" -> {
                            val text = runCatching { parser.nextText() }.getOrDefault("")
                            if (text.isNotEmpty()) {
                                sb.append(text.take((maxChars - sb.length).coerceAtLeast(0)))
                            }
                        }
                        "tab" -> if (sb.length < maxChars) sb.append('\t')
                        "br", "cr" -> if (sb.length < maxChars) sb.append('\n')
                        "tc" -> {
                            if (sb.isNotEmpty() && sb.last() != '\n' && sb.last() != '\t' && sb.length < maxChars) {
                                sb.append('\t')
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val localName = parser.name?.substringAfter(':')?.lowercase(Locale.US).orEmpty()
                    if ((localName == "p" || localName == "tr") &&
                        sb.isNotEmpty() &&
                        sb.last() != '\n' &&
                        sb.length < maxChars
                    ) {
                        sb.append('\n')
                    }
                }
            }
            eventType = parser.next()
        }
        return sb.toString()
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    private fun extractRtfText(rawRtf: String, maxChars: Int): String {
        if (rawRtf.isBlank()) return ""
        val sb = StringBuilder()
        val length = rawRtf.length
        var i = 0
        var depth = 0
        var skipGroupDepth = Int.MAX_VALUE

        while (i < length && sb.length < maxChars) {
            val ch = rawRtf[i]
            when (ch) {
                '{' -> {
                    depth++
                    if (skipGroupDepth == Int.MAX_VALUE && i + 1 < length && rawRtf[i + 1] == '\\') {
                        val lookahead = rawRtf.substring(i + 2, minOf(length, i + 20))
                        if (lookahead.startsWith("fonttbl") ||
                            lookahead.startsWith("colortbl") ||
                            lookahead.startsWith("stylesheet") ||
                            lookahead.startsWith("info") ||
                            lookahead.startsWith("pict") ||
                            lookahead.startsWith("object") ||
                            lookahead.startsWith("*")
                        ) {
                            skipGroupDepth = depth
                        }
                    }
                    i++
                }
                '}' -> {
                    if (depth <= skipGroupDepth) {
                        skipGroupDepth = Int.MAX_VALUE
                    }
                    depth = (depth - 1).coerceAtLeast(0)
                    i++
                }
                '\\' -> {
                    i++
                    if (i >= length) break
                    val next = rawRtf[i]
                    if (next == '\\' || next == '{' || next == '}') {
                        if (depth < skipGroupDepth) sb.append(next)
                        i++
                    } else if (next == '\'') {
                        if (i + 2 < length) {
                            val hex = rawRtf.substring(i + 1, i + 3)
                            val byteVal = hex.toIntOrNull(16)
                            if (byteVal != null && depth < skipGroupDepth && byteVal >= 32) {
                                sb.append(byteVal.toChar())
                            }
                            i += 3
                        } else {
                            i++
                        }
                    } else if (next == 'u' && i + 1 < length && (rawRtf[i + 1].isDigit() || rawRtf[i + 1] == '-')) {
                        i++
                        val numStart = i
                        if (rawRtf[i] == '-') i++
                        while (i < length && rawRtf[i].isDigit()) i++
                        val code = rawRtf.substring(numStart, i).toIntOrNull()
                        if (code != null && depth < skipGroupDepth) {
                            val resolved = if (code < 0) code + 65536 else code
                            sb.append(resolved.toChar())
                        }
                        if (i < length && rawRtf[i] == ' ') i++
                        if (i < length && rawRtf[i] == '?') i++
                    } else if (next == '\r' || next == '\n') {
                        if (depth < skipGroupDepth) sb.append('\n')
                        i++
                    } else {
                        val wordStart = i
                        while (i < length && rawRtf[i].isLetter()) i++
                        val word = rawRtf.substring(wordStart, i)
                        if (i < length && (rawRtf[i] == '-' || rawRtf[i].isDigit())) {
                            if (rawRtf[i] == '-') i++
                            while (i < length && rawRtf[i].isDigit()) i++
                        }
                        if (i < length && rawRtf[i] == ' ') i++
                        if (depth < skipGroupDepth) {
                            when (word) {
                                "par", "line" -> sb.append('\n')
                                "tab" -> sb.append('\t')
                                "emdash" -> sb.append('—')
                                "endash" -> sb.append('–')
                                "lquote", "rquote" -> sb.append('\'')
                                "ldblquote", "rdblquote" -> sb.append('"')
                            }
                        }
                    }
                }
                '\r', '\n' -> i++
                else -> {
                    if (depth < skipGroupDepth) {
                        sb.append(ch)
                    }
                    i++
                }
            }
        }
        return sb.toString()
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
            .take(maxChars)
    }

    private fun extractLegacyDocText(bytes: ByteArray, maxChars: Int): String {
        val scanLimit = minOf(bytes.size, MAX_LEGACY_DOC_SCAN_BYTES)
        val runs = mutableListOf<String>()
        val asciiSb = StringBuilder()
        var pos = 0
        while (pos < scanLimit && runs.size < MAX_LEGACY_RUNS) {
            val v = bytes[pos].toInt() and 0xFF
            when {
                v == 9 || v == 10 || v == 13 || (v in 32..126) -> asciiSb.append(v.toChar())
                else -> {
                    if (asciiSb.length >= 6) {
                        val run = asciiSb.toString().trim()
                        if (isHumanReadableRun(run)) runs.add(run)
                    }
                    asciiSb.setLength(0)
                }
            }
            pos++
        }
        if (asciiSb.length >= 6 && runs.size < MAX_LEGACY_RUNS) {
            val run = asciiSb.toString().trim()
            if (isHumanReadableRun(run)) runs.add(run)
        }

        val utf16Sb = StringBuilder()
        var idx = 0
        while (idx + 1 < scanLimit && runs.size < MAX_LEGACY_RUNS) {
            val low = bytes[idx].toInt() and 0xFF
            val high = bytes[idx + 1].toInt() and 0xFF
            val code = (high shl 8) or low
            if (high == 0 && (code == 9 || code == 10 || code == 13 || (code in 32..126))) {
                utf16Sb.append(code.toChar())
            } else {
                if (utf16Sb.length >= 8) {
                    val run = utf16Sb.toString().trim()
                    if (isHumanReadableRun(run)) runs.add(run)
                }
                utf16Sb.setLength(0)
            }
            idx += 2
        }
        if (utf16Sb.length >= 8 && runs.size < MAX_LEGACY_RUNS) {
            val run = utf16Sb.toString().trim()
            if (isHumanReadableRun(run)) runs.add(run)
        }

        val filtered = runs
            .map { it.replace("\r\n", "\n").replace('\r', '\n').trim() }
            .filter { line ->
                line.isNotBlank() &&
                    !line.equals("Root Entry", ignoreCase = true) &&
                    !line.equals("WordDocument", ignoreCase = true) &&
                    !line.equals("1Table", ignoreCase = true) &&
                    !line.equals("0Table", ignoreCase = true) &&
                    !line.equals("SummaryInformation", ignoreCase = true) &&
                    !line.equals("DocumentSummaryInformation", ignoreCase = true) &&
                    !line.startsWith("Microsoft Office Word", ignoreCase = true)
            }
            .distinct()

        return filtered.joinToString("\n")
            .trim()
            .take(maxChars)
    }

    private fun isHumanReadableRun(run: String): Boolean {
        if (run.length < 4) return false
        val lettersOrDigits = run.count { it.isLetterOrDigit() }
        return lettersOrDigits >= (run.length / 2).coerceAtLeast(3)
    }

    private fun looksLikeUnbommedUtf16Le(bytes: ByteArray): Boolean {
        val sampleLen = minOf(bytes.size, 64)
        if (sampleLen < 8) return false
        var zeroHighBytes = 0
        var pairs = 0
        var i = 0
        while (i + 1 < sampleLen) {
            pairs++
            if (bytes[i + 1].toInt() == 0 && bytes[i].toInt() != 0) zeroHighBytes++
            i += 2
        }
        return pairs > 0 && zeroHighBytes * 2 >= pairs
    }

    private fun looksLikeUnbommedUtf16Be(bytes: ByteArray): Boolean {
        val sampleLen = minOf(bytes.size, 64)
        if (sampleLen < 8) return false
        var zeroHighBytes = 0
        var pairs = 0
        var i = 0
        while (i + 1 < sampleLen) {
            pairs++
            if (bytes[i].toInt() == 0 && bytes[i + 1].toInt() != 0) zeroHighBytes++
            i += 2
        }
        return pairs > 0 && zeroHighBytes * 2 >= pairs
    }

    private fun isMostlyBinaryNoise(bytes: ByteArray): Boolean {
        if (looksLikeUnbommedUtf16Le(bytes) || looksLikeUnbommedUtf16Be(bytes)) return false
        val sampleLen = minOf(bytes.size, 512)
        var controlCount = 0
        for (i in 0 until sampleLen) {
            val v = bytes[i].toInt() and 0xFF
            if (v < 32 && v != 9 && v != 10 && v != 13) {
                controlCount++
            }
        }
        return sampleLen > 0 && controlCount * 5 > sampleLen
    }

    private fun startsWithAscii(bytes: ByteArray, prefix: String): Boolean {
        if (bytes.size < prefix.length) return false
        val header = String(bytes, 0, minOf(bytes.size, 64), Charsets.US_ASCII).trimStart()
        return header.startsWith(prefix, ignoreCase = true)
    }
}
