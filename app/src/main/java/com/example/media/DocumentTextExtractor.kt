package com.example.media

import android.os.Build
import android.os.ParcelFileDescriptor
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset
import java.util.Locale
import java.util.zip.Inflater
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
    const val OFFLINE_ATTACHMENT_MAX_CHARS = 24_000
    const val MAX_NON_PDF_DOCUMENT_BYTES = 12L * 1024L * 1024L
    const val MAX_PDF_DOCUMENT_BYTES = 20L * 1024L * 1024L
    const val STREAM_COPY_TIMEOUT_MS = 12_000L

    private const val MAX_ZIP_ENTRY_BYTES = 4 * 1024 * 1024
    private const val MAX_TOTAL_ZIP_BYTES = 8 * 1024 * 1024
    private const val MAX_ZIP_ENTRIES = 256
    private const val MAX_LEGACY_DOC_SCAN_BYTES = 2 * 1024 * 1024
    private const val MAX_LEGACY_RUNS = 4096
    private const val MAX_PDF_STREAM_INFLATE_BYTES = 4 * 1024 * 1024

    private val READABLE_ZIP_ENTRY_EXTENSIONS = setOf(
        "txt", "md", "markdown", "json", "csv", "tsv", "xml", "yaml", "yml",
        "log", "ini", "cfg", "conf", "properties", "toml", "html", "htm", "css",
        "sql", "kt", "kts", "java", "py", "js", "ts", "jsx", "tsx", "c", "cpp",
        "h", "hpp", "rs", "go", "swift", "rb", "php", "sh", "bat", "ps1", "gradle", "rtf"
    )

    val UNSUPPORTED_BINARY_EXTENSIONS = setOf(
        "apk", "exe", "tar", "gz", "tgz", "bz2", "xz", "7z", "rar",
        "jar", "so", "bin", "dll", "dmg", "iso", "xlsx", "xls", "pptx", "ppt",
        "ods", "odp", "odt", "db", "sqlite", "class", "dex"
    )

    private val UNSUPPORTED_BINARY_MIMES = setOf(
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
                reason = "Unsupported file format ($displayName). Allowed: images, videos, PDFs, .zip archives, .doc/.docx/.rtf, .txt, .md, .csv, .json, and code files.",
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
        val isKnownZip = ext == "zip" || cleanMime == "application/zip" || cleanMime == "application/x-zip-compressed"
        val isKnownLegacyDoc = ext == "doc" || cleanMime == "application/msword"

        // Check unambiguous binary/archive/executable magic headers
        if (isZipContainerBytes(headerBytes) && !isKnownDocx && !isKnownZip) {
            return DocumentValidationResult.Rejected(
                reason = "Unsupported archive or binary Office container in $displayName. Only .zip archives and .docx documents are supported.",
                isUnsupportedType = true
            )
        }
        if (hasDisallowedBinaryMagic(headerBytes)) {
            return DocumentValidationResult.Rejected(
                reason = "Unsupported binary executable or compressed archive ($displayName).",
                isUnsupportedType = true
            )
        }
        if (!isKnownDocx && !isKnownZip && !isKnownLegacyDoc && isMostlyBinaryNoise(headerBytes)) {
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
        maxChars: Int = OFFLINE_ATTACHMENT_MAX_CHARS,
        localFile: File? = null
    ): String {
        val safeCap = maxChars.coerceIn(1, 500_000)
        val ext = fileName?.substringAfterLast('.', "")?.lowercase(Locale.US).orEmpty()
        val cleanMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()

        val isPdf = ext == "pdf" ||
            cleanMime == "application/pdf" ||
            cleanMime == "application/x-pdf" ||
            (bytes != null && startsWithAscii(bytes, "%PDF"))
        if (isPdf) {
            return extractPdfReadableText(
                file = localFile,
                bytes = bytes,
                maxChars = minOf(safeCap, OFFLINE_ATTACHMENT_MAX_CHARS)
            )
        }

        if (bytes == null || bytes.isEmpty()) return ""

        val isZipBytes = isZipContainerBytes(bytes)
        val isZipExtOrMime = ext == "zip" || cleanMime == "application/zip" || cleanMime == "application/x-zip-compressed"
        if (isZipBytes || isZipExtOrMime) {
            val isDocxCandidate = ext == "docx" || cleanMime.contains("wordprocessingml")
            if (isDocxCandidate) {
                return extractDocxText(bytes, safeCap)
            }
            if (isZipExtOrMime) {
                return extractZipReadableText(bytes, minOf(safeCap, OFFLINE_ATTACHMENT_MAX_CHARS))
            }
            if (ext.isBlank() && cleanMime.isBlank()) {
                val docxText = extractDocxText(bytes, safeCap)
                if (docxText.isNotBlank()) return docxText
            }
            return ""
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

    fun extractZipReadableText(
        bytes: ByteArray,
        maxChars: Int = OFFLINE_ATTACHMENT_MAX_CHARS
    ): String {
        if (bytes.isEmpty()) return ""
        val safeCap = maxChars.coerceIn(1, OFFLINE_ATTACHMENT_MAX_CHARS)
        return try {
            val sb = StringBuilder()
            var entriesProcessed = 0
            var totalDecompressedBytes = 0
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                var entry = runCatching { zis.nextEntry }.getOrNull()
                while (entry != null &&
                    entriesProcessed < MAX_ZIP_ENTRIES &&
                    totalDecompressedBytes < MAX_TOTAL_ZIP_BYTES &&
                    sb.length < safeCap
                ) {
                    entriesProcessed++
                    val rawName = entry.name.orEmpty()
                    val normalizedName = rawName.replace('\\', '/')
                    val lowerName = normalizedName.lowercase(Locale.US)
                    if (normalizedName.contains("..")) {
                        runCatching { zis.closeEntry() }
                        entry = runCatching { zis.nextEntry }.getOrNull()
                        continue
                    }
                    // Skip APK or OOXML spreadsheet/presentation binary containers cleanly
                    if (lowerName == "xl/workbook.xml" ||
                        lowerName == "ppt/presentation.xml" ||
                        lowerName == "androidmanifest.xml" ||
                        lowerName == "classes.dex"
                    ) {
                        return ""
                    }
                    val skipMeta = entry.isDirectory ||
                        lowerName.startsWith("__macosx/") ||
                        lowerName.contains("/__macosx/") ||
                        lowerName.endsWith("/.ds_store") ||
                        lowerName == ".ds_store"
                    if (!skipMeta) {
                        val entryFileName = normalizedName.substringAfterLast('/')
                        val entryExt = entryFileName.substringAfterLast('.', "").lowercase(Locale.US)
                        val isTextExt = entryExt in READABLE_ZIP_ENTRY_EXTENSIONS
                        val isExtensionlessDoc = !entryFileName.contains('.') && entryFileName.isNotBlank()
                        if (isTextExt || isExtensionlessDoc) {
                            val remainingBudget = (MAX_TOTAL_ZIP_BYTES - totalDecompressedBytes)
                                .coerceIn(0, MAX_ZIP_ENTRY_BYTES)
                            if (remainingBudget > 0) {
                                val entryBytes = runCatching {
                                    readZipEntryBounded(zis, remainingBudget)
                                }.getOrDefault(ByteArray(0))
                                totalDecompressedBytes += entryBytes.size
                                if (entryBytes.isNotEmpty() && !isMostlyBinaryNoise(entryBytes)) {
                                    val entryRemainingChars = (safeCap - sb.length).coerceAtLeast(0)
                                    val decoded = if (entryExt == "rtf" || startsWithAscii(entryBytes, "{\\rtf")) {
                                        extractRtfText(decodeTextWithBom(entryBytes, entryRemainingChars * 3), entryRemainingChars)
                                    } else {
                                        decodeTextWithBom(entryBytes, entryRemainingChars)
                                    }.trim()
                                    if (decoded.isNotBlank()) {
                                        val header = "--- File: $normalizedName ---\n"
                                        val spaceLeft = safeCap - sb.length
                                        if (spaceLeft > header.length) {
                                            if (sb.isNotEmpty()) sb.append("\n\n")
                                            val bodyBudget = (safeCap - sb.length - header.length).coerceAtLeast(0)
                                            if (bodyBudget > 0) {
                                                sb.append(header)
                                                sb.append(decoded.take(bodyBudget))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    runCatching { zis.closeEntry() }
                    entry = runCatching { zis.nextEntry }.getOrNull()
                }
            }
            sb.toString().trim().take(safeCap)
        } catch (_: Throwable) {
            ""
        }
    }

    data class PdfPageTextExtractionResult(
        val pageTexts: Map<Int, String>,
        val pagesWithText: Int,
        val pagesWithoutText: Int,
        val usedNativeApi35: Boolean
    )

    fun extractPdfPagesText(
        file: File? = null,
        bytes: ByteArray? = null,
        pageNumbersOneBased: List<Int>,
        maxChars: Int = 120_000
    ): PdfPageTextExtractionResult {
        val uniquePages = pageNumbersOneBased.distinct().filter { it >= 1 }.sorted()
        if (uniquePages.isEmpty()) {
            return PdfPageTextExtractionResult(
                pageTexts = emptyMap(),
                pagesWithText = 0,
                pagesWithoutText = 0,
                usedNativeApi35 = false
            )
        }
        val safeCap = maxChars.coerceIn(1, 500_000)

        // 1. Android 15+ (API 35+) native PdfRenderer.Page.getTextContents() for selected pages
        if (Build.VERSION.SDK_INT >= 35 && file != null && file.exists() && file.canRead()) {
            val nativeMap = extractPdfPagesViaNativeRenderer(file, uniquePages, safeCap)
            val nonBlankCount = nativeMap.values.count { it.isNotBlank() }
            if (nonBlankCount > 0) {
                val withText = uniquePages.count { !nativeMap[it].isNullOrBlank() }
                return PdfPageTextExtractionResult(
                    pageTexts = nativeMap,
                    pagesWithText = withText,
                    pagesWithoutText = (uniquePages.size - withText).coerceAtLeast(0),
                    usedNativeApi35 = true
                )
            }
        }

        // 2. Pure-Kotlin /Catalog -> /Pages -> /Kids page-tree resolver (supports Android 7-14)
        val rawBytes = readBoundedPdfBytes(file, bytes)
        if (rawBytes.isEmpty()) {
            return PdfPageTextExtractionResult(
                pageTexts = uniquePages.associateWith { "" },
                pagesWithText = 0,
                pagesWithoutText = uniquePages.size,
                usedNativeApi35 = false
            )
        }

        val perPageMap = extractPdfPagesPureKotlin(rawBytes, uniquePages, safeCap)
        val withText = uniquePages.count { !perPageMap[it].isNullOrBlank() }
        return PdfPageTextExtractionResult(
            pageTexts = perPageMap,
            pagesWithText = withText,
            pagesWithoutText = (uniquePages.size - withText).coerceAtLeast(0),
            usedNativeApi35 = false
        )
    }

    private fun readBoundedPdfBytes(file: File?, bytes: ByteArray?): ByteArray {
        if (bytes != null && bytes.isNotEmpty()) return bytes
        if (file == null || !file.exists() || !file.canRead()) return ByteArray(0)
        return runCatching {
            val maxRead = minOf(file.length(), MAX_PDF_DOCUMENT_BYTES).toInt().coerceAtLeast(0)
            if (maxRead == 0) ByteArray(0) else file.inputStream().use { input ->
                val out = ByteArrayOutputStream(minOf(maxRead, 65536))
                val buf = ByteArray(16384)
                var total = 0
                while (total < maxRead) {
                    val read = input.read(buf, 0, minOf(buf.size, maxRead - total))
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    total += read
                }
                out.toByteArray()
            }
        }.getOrDefault(ByteArray(0))
    }

    fun extractPdfReadableText(
        file: File? = null,
        bytes: ByteArray? = null,
        maxChars: Int = OFFLINE_ATTACHMENT_MAX_CHARS
    ): String {
        val safeCap = maxChars.coerceIn(1, OFFLINE_ATTACHMENT_MAX_CHARS)
        // 1. Android 15+ (API 35+) native PdfRenderer.Page.getTextContents() when local file is available
        if (Build.VERSION.SDK_INT >= 35 && file != null && file.exists() && file.canRead()) {
            val nativeText = extractPdfViaNativeRenderer(file, safeCap)
            if (nativeText.isNotBlank()) {
                return nativeText.take(safeCap)
            }
        }
        // 2. Fallback pure-Kotlin PDF text extractor (supports Android 7-14 incl. Note 20 5G & IdeaTab Gen 2)
        val rawBytes = readBoundedPdfBytes(file, bytes)
        if (rawBytes.isEmpty()) return ""
        return extractPdfTextPureKotlin(rawBytes, safeCap)
    }

    private fun extractPdfPagesViaNativeRenderer(
        file: File,
        pageNumbersOneBased: List<Int>,
        maxChars: Int
    ): Map<Int, String> {
        val result = linkedMapOf<Int, String>()
        try {
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) ?: return emptyMap()
            pfd.use { descriptor ->
                val rendererClass = Class.forName("android.graphics.pdf.PdfRenderer")
                val rendererCtor = rendererClass.getConstructor(ParcelFileDescriptor::class.java)
                val renderer = rendererCtor.newInstance(descriptor)
                try {
                    val getPageCount = rendererClass.getMethod("getPageCount")
                    val openPage = rendererClass.getMethod("openPage", Int::class.javaPrimitiveType)
                    val pageCount = (getPageCount.invoke(renderer) as? Int) ?: 0
                    var usedChars = 0
                    for (oneBased in pageNumbersOneBased) {
                        val pageIdx = oneBased - 1
                        if (pageIdx < 0 || pageIdx >= pageCount) {
                            result[oneBased] = ""
                            continue
                        }
                        if (usedChars >= maxChars) {
                            result[oneBased] = ""
                            continue
                        }
                        val page = openPage.invoke(renderer, pageIdx)
                        if (page == null) {
                            result[oneBased] = ""
                            continue
                        }
                        try {
                            val pageClass = page.javaClass
                            val getTextContents = pageClass.methods.firstOrNull {
                                it.name == "getTextContents" && it.parameterCount == 0
                            }
                            val textList = getTextContents?.invoke(page) as? List<*>
                            val pageSb = StringBuilder()
                            if (!textList.isNullOrEmpty()) {
                                for (item in textList) {
                                    if (item == null) continue
                                    val getTextMethod = item.javaClass.methods.firstOrNull {
                                        it.name == "getText" && it.parameterCount == 0
                                    }
                                    val chunk = getTextMethod?.invoke(item) as? String ?: continue
                                    if (chunk.isNotBlank()) {
                                        if (pageSb.isNotEmpty()) pageSb.append(' ')
                                        pageSb.append(chunk.trim())
                                    }
                                }
                            }
                            val remaining = (maxChars - usedChars).coerceAtLeast(0)
                            val clipped = pageSb.toString().trim().take(remaining)
                            usedChars += clipped.length
                            result[oneBased] = clipped
                        } finally {
                            runCatching { page.javaClass.getMethod("close").invoke(page) }
                        }
                    }
                } finally {
                    runCatching { rendererClass.getMethod("close").invoke(renderer) }
                }
            }
        } catch (_: Throwable) {
            return emptyMap()
        }
        return result
    }

    private fun extractPdfPagesPureKotlin(
        pdfBytes: ByteArray,
        pageNumbersOneBased: List<Int>,
        maxChars: Int
    ): Map<Int, String> {
        val result = linkedMapOf<Int, String>()
        return try {
            val latin = String(pdfBytes, Charsets.ISO_8859_1)
            val objects = parseIndirectPdfObjects(pdfBytes, latin)
            val pageObjectNumbers = resolvePdfLeafPageObjectNumbers(objects, latin)
            if (pageObjectNumbers.isEmpty()) {
                return pageNumbersOneBased.associateWith { "" }
            }

            var totalChars = 0
            for (oneBased in pageNumbersOneBased) {
                val pageIdx = oneBased - 1
                if (pageIdx < 0 || pageIdx >= pageObjectNumbers.size || totalChars >= maxChars) {
                    result[oneBased] = ""
                    continue
                }
                val pageObjNum = pageObjectNumbers[pageIdx]
                val pageObj = objects[pageObjNum]
                if (pageObj == null) {
                    result[oneBased] = ""
                    continue
                }
                val contentRefs = parsePdfContentsRefs(pageObj.bodyText)
                val pageSb = StringBuilder()
                for (refObjNum in contentRefs) {
                    if (totalChars + pageSb.length >= maxChars) break
                    val streamObj = objects[refObjNum] ?: continue
                    val decoded = extractStreamBytesForObject(pdfBytes, latin, streamObj)
                    if (decoded.isNotEmpty()) {
                        val budget = (maxChars - totalChars - pageSb.length).coerceAtLeast(0)
                        val chunk = parsePdfContentStreamText(String(decoded, Charsets.ISO_8859_1), budget)
                        if (chunk.isNotBlank()) {
                            if (pageSb.isNotEmpty() && pageSb.last() != '\n') pageSb.append('\n')
                            pageSb.append(chunk)
                        }
                    }
                }
                val cleaned = pageSb.toString()
                    .replace(Regex("[ \\t]{2,}"), " ")
                    .replace(Regex("\n{3,}"), "\n\n")
                    .trim()
                    .take((maxChars - totalChars).coerceAtLeast(0))
                totalChars += cleaned.length
                result[oneBased] = cleaned
            }
            result
        } catch (_: Throwable) {
            pageNumbersOneBased.associateWith { "" }
        }
    }

    private data class ParsedPdfObject(
        val objNum: Int,
        val bodyText: String,
        val streamStartByte: Int,
        val streamEndByte: Int
    )

    private fun parseIndirectPdfObjects(pdfBytes: ByteArray, latin: String): Map<Int, ParsedPdfObject> {
        val objects = HashMap<Int, ParsedPdfObject>()
        val objHeaderRegex = Regex("""(?:^|[\r\n\s])(\d+)\s+\d+\s+obj\b""")
        val matches = objHeaderRegex.findAll(latin)
        for (match in matches) {
            val objNum = match.groupValues[1].toIntOrNull() ?: continue
            val bodyStart = match.range.last + 1
            val endObjIdx = latin.indexOf("endobj", bodyStart)
            if (endObjIdx < 0) continue
            val rawBody = latin.substring(bodyStart, endObjIdx)
            val relStreamIdx = rawBody.indexOf("stream")
            var streamStartByte = -1
            var streamEndByte = -1
            if (relStreamIdx >= 0) {
                val absStreamKeyword = bodyStart + relStreamIdx
                val afterKeyword = absStreamKeyword + 6
                val contentStart = when {
                    afterKeyword + 1 < latin.length && latin[afterKeyword] == '\r' && latin[afterKeyword + 1] == '\n' -> afterKeyword + 2
                    afterKeyword < latin.length && (latin[afterKeyword] == '\n' || latin[afterKeyword] == '\r') -> afterKeyword + 1
                    else -> -1
                }
                if (contentStart >= 0 && contentStart <= endObjIdx) {
                    val absEndStream = latin.indexOf("endstream", contentStart)
                    if (absEndStream in contentStart..endObjIdx) {
                        var contentEnd = absEndStream
                        if (contentEnd > contentStart && latin[contentEnd - 1] == '\n') contentEnd--
                        if (contentEnd > contentStart && latin[contentEnd - 1] == '\r') contentEnd--
                        if (contentEnd > contentStart && contentEnd - contentStart <= MAX_PDF_STREAM_INFLATE_BYTES) {
                            streamStartByte = contentStart
                            streamEndByte = contentEnd
                        }
                    }
                }
            }
            val dictHeaderText = if (relStreamIdx >= 0) rawBody.substring(0, relStreamIdx) else rawBody
            objects[objNum] = ParsedPdfObject(
                objNum = objNum,
                bodyText = dictHeaderText,
                streamStartByte = streamStartByte,
                streamEndByte = streamEndByte
            )
        }

        // Also unpack PDF 1.5+ compressed /Type /ObjStm streams if present
        val objStmCandidates = objects.values.filter {
            it.streamStartByte >= 0 &&
                (it.bodyText.contains("/Type/ObjStm") || it.bodyText.contains("/Type /ObjStm"))
        }
        for (stmObj in objStmCandidates) {
            val inflated = extractStreamBytesForObject(pdfBytes, latin, stmObj)
            if (inflated.isEmpty()) continue
            val firstOffset = Regex("""/First\s+(\d+)""").find(stmObj.bodyText)?.groupValues?.get(1)?.toIntOrNull()
                ?: continue
            val count = Regex("""/N\s+(\d+)""").find(stmObj.bodyText)?.groupValues?.get(1)?.toIntOrNull()
                ?: continue
            if (firstOffset <= 0 || firstOffset > inflated.size || count <= 0 || count > 5000) continue
            val headerStr = String(inflated, 0, firstOffset, Charsets.ISO_8859_1)
            val headerNums = Regex("""\d+""").findAll(headerStr).mapNotNull { it.value.toIntOrNull() }.toList()
            val entries = mutableListOf<Pair<Int, Int>>()
            var idx = 0
            while (idx + 1 < headerNums.size && entries.size < count) {
                entries += headerNums[idx] to headerNums[idx + 1]
                idx += 2
            }
            val payloadStr = String(inflated, firstOffset, inflated.size - firstOffset, Charsets.ISO_8859_1)
            for (i in entries.indices) {
                val (innerObjNum, relOffset) = entries[i]
                val nextOffset = if (i + 1 < entries.size) entries[i + 1].second else payloadStr.length
                if (relOffset in 0..payloadStr.length && nextOffset in relOffset..payloadStr.length) {
                    objects.putIfAbsent(
                        innerObjNum,
                        ParsedPdfObject(
                            objNum = innerObjNum,
                            bodyText = payloadStr.substring(relOffset, nextOffset),
                            streamStartByte = -1,
                            streamEndByte = -1
                        )
                    )
                }
            }
        }
        return objects
    }

    private fun resolvePdfLeafPageObjectNumbers(
        objects: Map<Int, ParsedPdfObject>,
        latin: String
    ): List<Int> {
        val rootRef = Regex("""/Root\s+(\d+)\s+\d+\s+R""").findAll(latin).lastOrNull()
            ?.groupValues?.get(1)?.toIntOrNull()
            ?: objects.values.firstOrNull {
                it.bodyText.contains("/Type/Catalog") || it.bodyText.contains("/Type /Catalog")
            }?.objNum

        val rootPagesRef = rootRef?.let { ref ->
            objects[ref]?.bodyText?.let { body ->
                Regex("""/Pages\s+(\d+)\s+\d+\s+R""").find(body)?.groupValues?.get(1)?.toIntOrNull()
            }
        } ?: objects.values.firstOrNull {
            (it.bodyText.contains("/Type/Pages") || it.bodyText.contains("/Type /Pages")) &&
                it.bodyText.contains("/Kids")
        }?.objNum

        if (rootPagesRef == null) return emptyList()

        val result = mutableListOf<Int>()
        val visited = HashSet<Int>()
        fun walk(nodeObjNum: Int) {
            if (!visited.add(nodeObjNum) || result.size >= 5000) return
            val obj = objects[nodeObjNum] ?: return
            val body = obj.bodyText
            val kidsMatch = Regex("""/Kids\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL).find(body)
            if (kidsMatch != null) {
                val childRefs = Regex("""(\d+)\s+\d+\s+R""").findAll(kidsMatch.groupValues[1])
                    .mapNotNull { it.groupValues[1].toIntOrNull() }
                for (child in childRefs) {
                    walk(child)
                }
            } else {
                result += nodeObjNum
            }
        }
        walk(rootPagesRef)
        return result
    }

    private fun parsePdfContentsRefs(pageBody: String): List<Int> {
        val arrayMatch = Regex("""/Contents\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL).find(pageBody)
        if (arrayMatch != null) {
            return Regex("""(\d+)\s+\d+\s+R""").findAll(arrayMatch.groupValues[1])
                .mapNotNull { it.groupValues[1].toIntOrNull() }
                .toList()
        }
        val singleMatch = Regex("""/Contents\s+(\d+)\s+\d+\s+R""").find(pageBody)
        val single = singleMatch?.groupValues?.get(1)?.toIntOrNull()
        return if (single != null) listOf(single) else emptyList()
    }

    private fun extractStreamBytesForObject(
        pdfBytes: ByteArray,
        latin: String,
        obj: ParsedPdfObject
    ): ByteArray {
        if (obj.streamStartByte < 0 || obj.streamEndByte <= obj.streamStartByte) return ByteArray(0)
        val isImage = obj.bodyText.contains("/Subtype/Image") ||
            obj.bodyText.contains("/Subtype /Image") ||
            obj.bodyText.contains("/DCTDecode") ||
            obj.bodyText.contains("/JPXDecode")
        if (isImage) return ByteArray(0)
        val slice = pdfBytes.copyOfRange(obj.streamStartByte, obj.streamEndByte)
        return if (obj.bodyText.contains("/FlateDecode") || isLikelyZlibStream(slice)) {
            inflatePdfStreamBounded(slice, MAX_PDF_STREAM_INFLATE_BYTES)
        } else {
            slice
        }
    }

    private fun extractPdfViaNativeRenderer(file: File, maxChars: Int): String {
        return try {
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) ?: return ""
            pfd.use { descriptor ->
                val rendererClass = Class.forName("android.graphics.pdf.PdfRenderer")
                val rendererCtor = rendererClass.getConstructor(ParcelFileDescriptor::class.java)
                val renderer = rendererCtor.newInstance(descriptor)
                try {
                    val getPageCount = rendererClass.getMethod("getPageCount")
                    val openPage = rendererClass.getMethod("openPage", Int::class.javaPrimitiveType)
                    val pageCount = (getPageCount.invoke(renderer) as? Int) ?: 0
                    val sb = StringBuilder()
                    for (pageIdx in 0 until minOf(pageCount, 200)) {
                        if (sb.length >= maxChars) break
                        val page = openPage.invoke(renderer, pageIdx) ?: continue
                        try {
                            val pageClass = page.javaClass
                            val getTextContents = pageClass.methods.firstOrNull {
                                it.name == "getTextContents" && it.parameterCount == 0
                            }
                            val textList = getTextContents?.invoke(page) as? List<*>
                            if (!textList.isNullOrEmpty()) {
                                val pageSb = StringBuilder()
                                for (item in textList) {
                                    if (item == null) continue
                                    val getTextMethod = item.javaClass.methods.firstOrNull {
                                        it.name == "getText" && it.parameterCount == 0
                                    }
                                    val chunk = getTextMethod?.invoke(item) as? String ?: continue
                                    if (chunk.isNotBlank()) {
                                        if (pageSb.isNotEmpty()) pageSb.append(' ')
                                        pageSb.append(chunk.trim())
                                    }
                                }
                                if (pageSb.isNotBlank()) {
                                    if (sb.isNotEmpty()) sb.append("\n\n")
                                    sb.append(pageSb.toString().take((maxChars - sb.length).coerceAtLeast(0)))
                                }
                            }
                        } finally {
                            runCatching { page.javaClass.getMethod("close").invoke(page) }
                        }
                    }
                    sb.toString().trim().take(maxChars)
                } finally {
                    runCatching { rendererClass.getMethod("close").invoke(renderer) }
                }
            }
        } catch (_: Throwable) {
            ""
        }
    }

    private fun extractPdfTextPureKotlin(pdfBytes: ByteArray, maxChars: Int): String {
        return try {
            val latin = String(pdfBytes, Charsets.ISO_8859_1)
            val sb = StringBuilder()
            var searchIndex = 0
            while (searchIndex < latin.length && sb.length < maxChars) {
                val streamKeywordIdx = latin.indexOf("stream", searchIndex)
                if (streamKeywordIdx < 0) break
                val afterKeyword = streamKeywordIdx + 6
                // Ensure 'stream' is followed immediately by LF or CRLF
                val contentStart = when {
                    afterKeyword + 1 < latin.length && latin[afterKeyword] == '\r' && latin[afterKeyword + 1] == '\n' -> afterKeyword + 2
                    afterKeyword < latin.length && (latin[afterKeyword] == '\n' || latin[afterKeyword] == '\r') -> afterKeyword + 1
                    else -> {
                        searchIndex = afterKeyword
                        continue
                    }
                }
                val endStreamIdx = latin.indexOf("endstream", contentStart)
                if (endStreamIdx < 0) break
                var contentEnd = endStreamIdx
                if (contentEnd > contentStart && latin[contentEnd - 1] == '\n') contentEnd--
                if (contentEnd > contentStart && latin[contentEnd - 1] == '\r') contentEnd--

                if (contentEnd > contentStart && contentEnd - contentStart <= MAX_PDF_STREAM_INFLATE_BYTES) {
                    val streamSlice = pdfBytes.copyOfRange(contentStart, contentEnd)
                    val dictWindowStart = (streamKeywordIdx - 512).coerceAtLeast(0)
                    val dictWindow = latin.substring(dictWindowStart, streamKeywordIdx)
                    val isImageOrBinaryXObject = dictWindow.contains("/Subtype/Image") ||
                        dictWindow.contains("/Subtype /Image") ||
                        dictWindow.contains("/DCTDecode") ||
                        dictWindow.contains("/JPXDecode")

                    if (!isImageOrBinaryXObject) {
                        val decodedBytes = if (dictWindow.contains("/FlateDecode") || isLikelyZlibStream(streamSlice)) {
                            inflatePdfStreamBounded(streamSlice, MAX_PDF_STREAM_INFLATE_BYTES)
                        } else {
                            streamSlice
                        }
                        if (decodedBytes.isNotEmpty()) {
                            val streamScript = String(decodedBytes, Charsets.ISO_8859_1)
                            val extractedFromStream = parsePdfContentStreamText(streamScript, maxChars - sb.length)
                            if (extractedFromStream.isNotBlank()) {
                                if (sb.isNotEmpty() && sb.last() != '\n') sb.append('\n')
                                sb.append(extractedFromStream)
                            }
                        }
                    }
                }
                searchIndex = endStreamIdx + 9
            }
            sb.toString()
                .replace(Regex("[ \\t]{2,}"), " ")
                .replace(Regex("\n{3,}"), "\n\n")
                .trim()
                .take(maxChars)
        } catch (_: Throwable) {
            ""
        }
    }

    private fun isLikelyZlibStream(bytes: ByteArray): Boolean {
        if (bytes.size < 2) return false
        val cmf = bytes[0].toInt() and 0xFF
        val flg = bytes[1].toInt() and 0xFF
        return (cmf and 0x0F) == 8 && ((cmf * 256 + flg) % 31 == 0)
    }

    private fun inflatePdfStreamBounded(compressed: ByteArray, maxOutputBytes: Int): ByteArray {
        val inflater = Inflater()
        return try {
            inflater.setInput(compressed)
            val out = ByteArrayOutputStream(minOf(compressed.size * 3, maxOutputBytes).coerceAtLeast(256))
            val buf = ByteArray(8192)
            while (!inflater.finished() && out.size() < maxOutputBytes) {
                val count = inflater.inflate(buf)
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    val allowed = minOf(count, maxOutputBytes - out.size())
                    out.write(buf, 0, allowed)
                }
            }
            out.toByteArray()
        } catch (_: Throwable) {
            ByteArray(0)
        } finally {
            runCatching { inflater.end() }
        }
    }

    private fun parsePdfContentStreamText(stream: String, maxChars: Int): String {
        if (maxChars <= 0 || (!stream.contains("Tj") && !stream.contains("TJ"))) return ""
        val sb = StringBuilder()
        val len = stream.length
        var i = 0
        val pendingStrings = mutableListOf<String>()

        while (i < len && sb.length < maxChars) {
            val ch = stream[i]
            when {
                ch == '%' -> {
                    while (i < len && stream[i] != '\n' && stream[i] != '\r') i++
                }
                ch == '(' -> {
                    val (decoded, nextIdx) = readPdfLiteralString(stream, i)
                    if (decoded.isNotEmpty()) pendingStrings.add(decoded)
                    i = nextIdx
                }
                ch == '<' && i + 1 < len && stream[i + 1] != '<' -> {
                    val (decoded, nextIdx) = readPdfHexString(stream, i)
                    if (decoded.isNotEmpty()) pendingStrings.add(decoded)
                    i = nextIdx
                }
                ch == '[' -> {
                    i++
                    val arrayBuf = StringBuilder()
                    while (i < len && stream[i] != ']') {
                        when (stream[i]) {
                            '(' -> {
                                val (decoded, nextIdx) = readPdfLiteralString(stream, i)
                                arrayBuf.append(decoded)
                                i = nextIdx
                            }
                            '<' -> {
                                val (decoded, nextIdx) = readPdfHexString(stream, i)
                                arrayBuf.append(decoded)
                                i = nextIdx
                            }
                            '-' -> {
                                val numStart = i
                                i++
                                while (i < len && (stream[i].isDigit() || stream[i] == '.')) i++
                                val kern = stream.substring(numStart, i).toDoubleOrNull() ?: 0.0
                                if (kern <= -120.0 && arrayBuf.isNotEmpty() && !arrayBuf.last().isWhitespace()) {
                                    arrayBuf.append(' ')
                                }
                            }
                            else -> i++
                        }
                    }
                    if (i < len && stream[i] == ']') i++
                    if (arrayBuf.isNotEmpty()) pendingStrings.add(arrayBuf.toString())
                }
                ch.isLetter() || ch == '\'' || ch == '"' -> {
                    val tokenStart = i
                    if (ch == '\'' || ch == '"') {
                        i++
                    } else {
                        while (i < len && (stream[i].isLetterOrDigit() || stream[i] == '*')) i++
                    }
                    val token = stream.substring(tokenStart, i)
                    when (token) {
                        "Tj", "TJ" -> {
                            if (pendingStrings.isNotEmpty()) {
                                val textChunk = pendingStrings.joinToString("")
                                appendPdfTextChunk(sb, textChunk, maxChars)
                                pendingStrings.clear()
                            }
                        }
                        "'", "\"" -> {
                            if (sb.isNotEmpty() && sb.last() != '\n') sb.append('\n')
                            if (pendingStrings.isNotEmpty()) {
                                appendPdfTextChunk(sb, pendingStrings.joinToString(""), maxChars)
                                pendingStrings.clear()
                            }
                        }
                        "T*", "Td", "TD" -> {
                            pendingStrings.clear()
                            if (sb.isNotEmpty() && sb.last() != '\n' && sb.last() != ' ') {
                                sb.append(if (token == "T*") '\n' else ' ')
                            }
                        }
                        "ET" -> {
                            pendingStrings.clear()
                            if (sb.isNotEmpty() && sb.last() != '\n') sb.append('\n')
                        }
                        "BT" -> pendingStrings.clear()
                        else -> if (pendingStrings.size > 16) pendingStrings.clear()
                    }
                }
                else -> i++
            }
        }
        return sb.toString().trim()
    }

    private fun appendPdfTextChunk(sb: StringBuilder, chunk: String, maxChars: Int) {
        if (chunk.isEmpty() || sb.length >= maxChars) return
        val cleaned = chunk.filter { c ->
            c == '\n' || c == '\t' || (c.code >= 32 && !c.isISOControl())
        }
        if (cleaned.isNotEmpty()) {
            sb.append(cleaned.take((maxChars - sb.length).coerceAtLeast(0)))
        }
    }

    private fun readPdfLiteralString(stream: String, startIdx: Int): Pair<String, Int> {
        val len = stream.length
        var i = startIdx + 1
        var depth = 1
        val out = ByteArrayOutputStream()
        while (i < len && depth > 0) {
            val ch = stream[i]
            when (ch) {
                '\\' -> {
                    i++
                    if (i >= len) break
                    val esc = stream[i]
                    when (esc) {
                        'n' -> { out.write('\n'.code); i++ }
                        'r' -> { out.write('\r'.code); i++ }
                        't' -> { out.write('\t'.code); i++ }
                        'b' -> { out.write('\b'.code); i++ }
                        'f' -> { out.write(12); i++ }
                        '(', ')', '\\' -> { out.write(esc.code); i++ }
                        '\r' -> {
                            i++
                            if (i < len && stream[i] == '\n') i++
                        }
                        '\n' -> i++
                        in '0'..'7' -> {
                            var oct = 0
                            var digits = 0
                            while (i < len && digits < 3 && stream[i] in '0'..'7') {
                                oct = (oct shl 3) or (stream[i] - '0')
                                i++
                                digits++
                            }
                            out.write(oct and 0xFF)
                        }
                        else -> { out.write(esc.code); i++ }
                    }
                }
                '(' -> {
                    depth++
                    out.write('('.code)
                    i++
                }
                ')' -> {
                    depth--
                    if (depth > 0) out.write(')'.code)
                    i++
                }
                else -> {
                    out.write(ch.code and 0xFF)
                    i++
                }
            }
        }
        return decodePdfStringBytes(out.toByteArray()) to i
    }

    private fun readPdfHexString(stream: String, startIdx: Int): Pair<String, Int> {
        val len = stream.length
        var i = startIdx + 1
        val hexDigits = StringBuilder()
        while (i < len && stream[i] != '>') {
            val c = stream[i]
            if (c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F') {
                hexDigits.append(c)
            }
            i++
        }
        if (i < len && stream[i] == '>') i++
        if (hexDigits.length % 2 == 1) hexDigits.append('0')
        val byteLen = hexDigits.length / 2
        val raw = ByteArray(byteLen)
        for (b in 0 until byteLen) {
            raw[b] = hexDigits.substring(b * 2, b * 2 + 2).toInt(16).toByte()
        }
        return decodePdfStringBytes(raw) to i
    }

    private fun decodePdfStringBytes(raw: ByteArray): String {
        if (raw.isEmpty()) return ""
        if (raw.size >= 2 && raw[0] == 0xFE.toByte() && raw[1] == 0xFF.toByte()) {
            return String(raw, 2, raw.size - 2, Charsets.UTF_16BE)
        }
        if (raw.size >= 2 && raw.size % 2 == 0 && raw[0].toInt() == 0 && (raw[1].toInt() and 0xFF) in 32..126) {
            return String(raw, Charsets.UTF_16BE)
        }
        return String(raw, Charsets.ISO_8859_1)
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
