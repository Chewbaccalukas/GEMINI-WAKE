package com.example.nexus.engine

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import com.example.media.DocumentTextExtractor
import com.example.media.MediaAttachmentManager
import com.example.ui.AttachmentPayload
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 100% On-device Page-Range PDF Split & Text/Markdown Extraction engine.
 *
 * Designed for flat memory usage on Samsung Galaxy Note 20 5G and Lenovo IdeaTab Gen 2:
 * - Renders only the selected 1-based pages sequentially at balanced 150 DPI using `PdfRenderer`,
 *   immediately closing each `PdfRenderer.Page` and recycling temporary bitmaps before advancing.
 * - Extracts page-scoped `.md` / `.txt` via Android 15+ native `getTextContents()` or pure-Kotlin
 *   `/Pages` -> `/Kids` content-stream traversal on Android 7–14.
 * - Writes outputs atomically (`.tmp` write + `fd.sync()` + rename) into `filesDir/exports/` or
 *   `filesDir/offline_attachments/` with zero cloud or Firebase Auth dependency.
 */
object PdfPageRangeSplitEngine {

    const val TARGET_SLICE_DPI = 150f
    private const val PDF_POINTS_PER_INCH = 72f
    private const val MAX_RASTER_EDGE_PX = 2048
    private const val MAX_INLINE_DRAFT_CHARS = 18_000

    data class PageRangeParseResult(
        val resolvedPagesOneBased: List<Int>,
        val startPage: Int,
        val endPage: Int,
        val formattedExpression: String,
        val validationError: String? = null,
        val clampedNotice: String? = null
    ) {
        val isValid: Boolean
            get() = validationError == null && resolvedPagesOneBased.isNotEmpty()
    }

    data class PdfSliceResult(
        val fileName: String,
        val pdfBytes: ByteArray,
        val resolvedPagesOneBased: List<Int>,
        val byteSize: Long
    )

    data class PdfTextExtractResult(
        val fileName: String,
        val formattedText: String,
        val textBytes: ByteArray,
        val resolvedPagesOneBased: List<Int>,
        val pagesWithText: Int,
        val pagesWithoutText: Int,
        val isMarkdown: Boolean,
        val scannedWarningNotice: String?
    )

    fun formatRangeFromSteppers(
        startPage: Int,
        endPage: Int,
        totalPages: Int
    ): PageRangeParseResult {
        val safeTotal = totalPages.coerceAtLeast(1)
        val clampedStart = startPage.coerceIn(1, safeTotal)
        val clampedEnd = endPage.coerceIn(clampedStart, safeTotal)
        val pages = (clampedStart..clampedEnd).toList()
        val expr = if (clampedStart == clampedEnd) "$clampedStart" else "$clampedStart-$clampedEnd"
        return PageRangeParseResult(
            resolvedPagesOneBased = pages,
            startPage = clampedStart,
            endPage = clampedEnd,
            formattedExpression = expr,
            validationError = null,
            clampedNotice = null
        )
    }

    fun parsePageRangeExpression(
        expression: String,
        totalPages: Int
    ): PageRangeParseResult {
        val safeTotal = totalPages.coerceAtLeast(1)
        val trimmed = expression.trim()
        if (trimmed.isEmpty()) {
            return PageRangeParseResult(
                resolvedPagesOneBased = emptyList(),
                startPage = 1,
                endPage = 1,
                formattedExpression = "",
                validationError = "Enter a page or range (e.g. 1-3, 5)"
            )
        }

        val tokens = trimmed.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (tokens.isEmpty()) {
            return PageRangeParseResult(
                resolvedPagesOneBased = emptyList(),
                startPage = 1,
                endPage = 1,
                formattedExpression = "",
                validationError = "Enter a page or range (e.g. 1-3, 5)"
            )
        }

        val selectedSet = sortedSetOf<Int>()
        var clampedAny = false

        for (token in tokens) {
            if (token.contains('-')) {
                val parts = token.split('-')
                if (parts.size != 2) {
                    return PageRangeParseResult(
                        resolvedPagesOneBased = emptyList(),
                        startPage = 1,
                        endPage = safeTotal,
                        formattedExpression = trimmed,
                        validationError = "Invalid range \"$token\". Use format like 2-5."
                    )
                }
                val rawA = parts[0].trim().toIntOrNull()
                val rawB = parts[1].trim().toIntOrNull()
                if (rawA == null || rawB == null) {
                    return PageRangeParseResult(
                        resolvedPagesOneBased = emptyList(),
                        startPage = 1,
                        endPage = safeTotal,
                        formattedExpression = trimmed,
                        validationError = "Invalid page number in \"$token\"."
                    )
                }
                if (rawA < 1 || rawA > safeTotal || rawB < 1 || rawB > safeTotal) {
                    clampedAny = true
                }
                val lo = minOf(rawA, rawB).coerceIn(1, safeTotal)
                val hi = maxOf(rawA, rawB).coerceIn(1, safeTotal)
                for (p in lo..hi) {
                    selectedSet.add(p)
                }
            } else {
                val raw = token.toIntOrNull()
                if (raw == null) {
                    return PageRangeParseResult(
                        resolvedPagesOneBased = emptyList(),
                        startPage = 1,
                        endPage = safeTotal,
                        formattedExpression = trimmed,
                        validationError = "Invalid page \"$token\". Use numbers, commas, and hyphens."
                    )
                }
                if (raw < 1 || raw > safeTotal) {
                    clampedAny = true
                }
                selectedSet.add(raw.coerceIn(1, safeTotal))
            }
        }

        if (selectedSet.isEmpty()) {
            return PageRangeParseResult(
                resolvedPagesOneBased = emptyList(),
                startPage = 1,
                endPage = safeTotal,
                formattedExpression = trimmed,
                validationError = "No valid pages within 1–$safeTotal."
            )
        }

        val resolved = selectedSet.toList()
        return PageRangeParseResult(
            resolvedPagesOneBased = resolved,
            startPage = resolved.first(),
            endPage = resolved.last(),
            formattedExpression = formatCanonicalExpression(resolved),
            validationError = null,
            clampedNotice = if (clampedAny) {
                "Clamped out-of-range page numbers to 1–$safeTotal."
            } else {
                null
            }
        )
    }

    fun formatCanonicalExpression(pagesOneBased: List<Int>): String {
        val sorted = pagesOneBased.distinct().sorted()
        if (sorted.isEmpty()) return ""
        val segments = mutableListOf<String>()
        var runStart = sorted.first()
        var runPrev = sorted.first()
        for (i in 1 until sorted.size) {
            val cur = sorted[i]
            if (cur == runPrev + 1) {
                runPrev = cur
            } else {
                segments += if (runStart == runPrev) "$runStart" else "$runStart-$runPrev"
                runStart = cur
                runPrev = cur
            }
        }
        segments += if (runStart == runPrev) "$runStart" else "$runStart-$runPrev"
        return segments.joinToString(", ")
    }

    fun formatCompactPageSuffix(
        resolvedPagesOneBased: List<Int>,
        totalPages: Int
    ): String {
        val sorted = resolvedPagesOneBased.distinct().sorted()
        if (sorted.isEmpty()) return "pages"
        if (sorted.size == totalPages && sorted.first() == 1 && sorted.last() == totalPages) {
            return "all_${totalPages}p"
        }
        val compactExpr = formatCanonicalExpression(sorted)
            .replace(", ", "_")
            .replace("-", "-")
            .take(32)
            .trimEnd('_', '-')
        return if (sorted.size == 1) "page_${sorted.first()}" else "pages_$compactExpr"
    }

    fun buildSlicePdfFileName(
        sourceFileName: String,
        resolvedPagesOneBased: List<Int>,
        totalPages: Int
    ): String {
        val stem = sanitizeStem(sourceFileName)
        val suffix = formatCompactPageSuffix(resolvedPagesOneBased, totalPages)
        return "${stem}_${suffix}.pdf"
    }

    fun buildExtractTextFileName(
        sourceFileName: String,
        resolvedPagesOneBased: List<Int>,
        totalPages: Int,
        isMarkdown: Boolean
    ): String {
        val stem = sanitizeStem(sourceFileName)
        val suffix = formatCompactPageSuffix(resolvedPagesOneBased, totalPages)
        val ext = if (isMarkdown) "md" else "txt"
        return "${stem}_${suffix}.$ext"
    }

    private fun sanitizeStem(fileName: String): String {
        val noExt = fileName.substringBeforeLast('.').ifBlank { "document" }
        return noExt
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .replace(Regex("_+"), "_")
            .trim('_', '.')
            .ifBlank { "document" }
            .take(64)
    }

    /**
     * Renders only [resolvedPagesOneBased] one by one from [sourcePdfFile] at balanced 150 DPI
     * using `PdfRenderer` and writes them into a fresh `PdfDocument`. Each `PdfRenderer.Page` is
     * closed and each temporary bitmap is recycled immediately after drawing onto `PdfDocument`.
     */
    fun slicePdfPages(
        sourcePdfFile: File,
        sourceFileName: String,
        resolvedPagesOneBased: List<Int>,
        fallbackPdfBytes: ByteArray? = null,
        contextForTemp: Context? = null,
        onProgress: ((Float, String) -> Unit)? = null
    ): PdfSliceResult {
        val selected = resolvedPagesOneBased.distinct().filter { it >= 1 }.sorted()
        require(selected.isNotEmpty()) { "No pages selected to split." }

        var tempMaterializedFile: File? = null
        val readableFile = if (sourcePdfFile.exists() && sourcePdfFile.canRead()) {
            sourcePdfFile
        } else if (fallbackPdfBytes != null && fallbackPdfBytes.isNotEmpty() && contextForTemp != null) {
            val cacheDir = File(contextForTemp.cacheDir, "pdf_previews").apply { mkdirs() }
            File(cacheDir, "slice_src_${System.nanoTime()}.pdf").apply {
                writeBytes(fallbackPdfBytes)
                tempMaterializedFile = this
            }
        } else {
            error("Source PDF file is no longer available on device.")
        }

        val pdfDocument = PdfDocument()
        val drawPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        try {
            ParcelFileDescriptor.open(readableFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val totalPages = renderer.pageCount.coerceAtLeast(1)
                    val validSelected = selected.filter { it in 1..totalPages }
                    require(validSelected.isNotEmpty()) {
                        "Selected pages are outside PDF page count (1–$totalPages)."
                    }
                    val targetName = buildSlicePdfFileName(sourceFileName, validSelected, totalPages)
                    val dpiScale = TARGET_SLICE_DPI / PDF_POINTS_PER_INCH

                    validSelected.forEachIndexed { outIdx, oneBasedPage ->
                        onProgress?.invoke(
                            (outIdx.toFloat() / validSelected.size.toFloat()).coerceIn(0.05f, 0.92f),
                            "Rendering page $oneBasedPage (${outIdx + 1}/${validSelected.size}) at 150 DPI…"
                        )
                        val pageIndex = oneBasedPage - 1
                        var tempBitmap: Bitmap? = null
                        try {
                            renderer.openPage(pageIndex).use { srcPage ->
                                val pagePtW = srcPage.width.coerceAtLeast(1)
                                val pagePtH = srcPage.height.coerceAtLeast(1)
                                var rasterW = (pagePtW * dpiScale).roundToInt().coerceAtLeast(1)
                                var rasterH = (pagePtH * dpiScale).roundToInt().coerceAtLeast(1)
                                val longEdge = max(rasterW, rasterH)
                                if (longEdge > MAX_RASTER_EDGE_PX) {
                                    val clampRatio = MAX_RASTER_EDGE_PX.toFloat() / longEdge.toFloat()
                                    rasterW = (rasterW * clampRatio).roundToInt().coerceAtLeast(1)
                                    rasterH = (rasterH * clampRatio).roundToInt().coerceAtLeast(1)
                                }

                                val bmp = Bitmap.createBitmap(rasterW, rasterH, Bitmap.Config.ARGB_8888)
                                tempBitmap = bmp
                                Canvas(bmp).drawColor(Color.WHITE)
                                srcPage.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

                                val pageInfo = PdfDocument.PageInfo.Builder(
                                    pagePtW,
                                    pagePtH,
                                    outIdx + 1
                                ).create()
                                val outPage = pdfDocument.startPage(pageInfo)
                                outPage.canvas.drawColor(Color.WHITE)
                                outPage.canvas.drawBitmap(
                                    bmp,
                                    null,
                                    Rect(0, 0, pagePtW, pagePtH),
                                    drawPaint
                                )
                                pdfDocument.finishPage(outPage)
                            }
                        } finally {
                            runCatching {
                                if (tempBitmap != null && !tempBitmap!!.isRecycled) {
                                    tempBitmap!!.recycle()
                                }
                            }
                        }
                    }

                    onProgress?.invoke(0.96f, "Writing sliced PDF…")
                    val outBytes = ByteArrayOutputStream().use { baos ->
                        pdfDocument.writeTo(baos)
                        baos.toByteArray()
                    }
                    onProgress?.invoke(1.0f, "Sliced ${validSelected.size} page(s)")
                    return PdfSliceResult(
                        fileName = targetName,
                        pdfBytes = outBytes,
                        resolvedPagesOneBased = validSelected,
                        byteSize = outBytes.size.toLong()
                    )
                }
            }
        } finally {
            runCatching { pdfDocument.close() }
            runCatching { tempMaterializedFile?.delete() }
        }
    }

    /**
     * Extracts readable text for only [resolvedPagesOneBased] strictly on device and formats it
     * as structured Markdown (`.md`) or clean Plain Text (`.txt`). Emits an explicit scanned/empty
     * warning if any or all requested pages lack an extractable text layer.
     */
    fun extractPageRangeText(
        sourcePdfFile: File?,
        pdfBytesFallback: ByteArray?,
        sourceFileName: String,
        documentTitle: String,
        totalPages: Int,
        resolvedPagesOneBased: List<Int>,
        isMarkdown: Boolean,
        onProgress: ((Float, String) -> Unit)? = null
    ): PdfTextExtractResult {
        val safeTotal = totalPages.coerceAtLeast(1)
        val validSelected = resolvedPagesOneBased.distinct().filter { it in 1..safeTotal }.sorted()
        require(validSelected.isNotEmpty()) { "Select at least one valid page to extract." }

        onProgress?.invoke(0.2f, "Extracting text from ${validSelected.size} page(s)…")
        val perPageResult = DocumentTextExtractor.extractPdfPagesText(
            file = sourcePdfFile,
            bytes = pdfBytesFallback,
            pageNumbersOneBased = validSelected,
            maxChars = 120_000
        )

        val rangeLabel = formatCanonicalExpression(validSelected)
        val cleanTitle = documentTitle.trim().ifBlank { sourceFileName.substringBeforeLast('.') }
        val sb = StringBuilder()
        if (isMarkdown) {
            sb.append("# ").append(cleanTitle).append("\n")
            sb.append("_Source: ").append(sourceFileName)
                .append(" • Pages: ").append(rangeLabel).append(" of ").append(safeTotal)
                .append(" (On-Device Extract)_\n\n")
        } else {
            sb.append(cleanTitle).append("\n")
            sb.append("Source: ").append(sourceFileName)
                .append(" | Pages: ").append(rangeLabel).append(" of ").append(safeTotal).append("\n")
            sb.append("----------------------------------------\n\n")
        }

        for ((idx, pageNum) in validSelected.withIndex()) {
            val pageText = perPageResult.pageTexts[pageNum].orEmpty().trim()
            if (idx > 0) sb.append("\n\n")
            if (isMarkdown) {
                sb.append("## Page ").append(pageNum).append("\n\n")
                if (pageText.isNotEmpty()) {
                    sb.append(pageText)
                } else {
                    sb.append("> _No extractable text layer found on page ").append(pageNum)
                        .append(" (likely scanned or image-only page)._")
                }
            } else {
                sb.append("=== Page ").append(pageNum).append(" ===\n")
                if (pageText.isNotEmpty()) {
                    sb.append(pageText)
                } else {
                    sb.append("[No extractable text layer found on page ").append(pageNum)
                        .append(" — likely scanned or image-only page.]")
                }
            }
        }

        val finalBody = sb.toString().trim()
        val fileName = buildExtractTextFileName(
            sourceFileName = sourceFileName,
            resolvedPagesOneBased = validSelected,
            totalPages = safeTotal,
            isMarkdown = isMarkdown
        )
        val warning = when {
            perPageResult.pagesWithText == 0 ->
                "No extractable text layer found in selected page(s) ($rangeLabel). Scanned/image-only PDFs can still be sliced as .pdf and analyzed visually in Chat."
            perPageResult.pagesWithoutText > 0 ->
                "${perPageResult.pagesWithoutText} of ${validSelected.size} selected page(s) had no extractable text layer (likely scanned/image-only)."
            else -> null
        }

        onProgress?.invoke(1.0f, "Extracted ${perPageResult.pagesWithText}/${validSelected.size} page(s)")
        return PdfTextExtractResult(
            fileName = fileName,
            formattedText = finalBody,
            textBytes = finalBody.toByteArray(Charsets.UTF_8),
            resolvedPagesOneBased = validSelected,
            pagesWithText = perPageResult.pagesWithText,
            pagesWithoutText = perPageResult.pagesWithoutText,
            isMarkdown = isMarkdown,
            scannedWarningNotice = warning
        )
    }

    /**
     * Atomically writes [bytes] to `context.filesDir/exports/[fileName]` via `.tmp` + rename.
     */
    fun saveBytesAtomicallyToExports(
        context: Context,
        fileName: String,
        bytes: ByteArray
    ): File {
        val dir = SingleChatZipExporter.getExportsDir(context)
        val safeName = sanitizeOutputFileName(fileName, defaultName = "gemi_export.pdf")
        return writeAtomicFile(dir = dir, fileName = safeName, bytes = bytes)
    }

    /**
     * Writes an artifact atomically into `context.filesDir/offline_attachments/` and builds an
     * [AttachmentPayload] ready for staging in the active Chat composer.
     */
    fun stageArtifactToOfflineAttachments(
        context: Context,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
        extractedDocumentText: String? = null
    ): AttachmentPayload {
        val attachmentsDir = MediaAttachmentManager.getOfflineAttachmentsDir(context)
        val safeName = sanitizeOutputFileName(fileName, defaultName = "gemi_attachment")
        val uniqueDiskName = "${UUID.randomUUID().toString().take(8)}_$safeName"
        val destFile = writeAtomicFile(dir = attachmentsDir, fileName = uniqueDiskName, bytes = bytes)
        val cappedPayloadBytes = if (bytes.size <= 4 * 1024 * 1024) bytes else ByteArray(0)
        return AttachmentPayload(
            uri = Uri.fromFile(destFile),
            fileName = safeName,
            mimeType = mimeType,
            bytes = cappedPayloadBytes,
            sizeBytes = destFile.length(),
            summaryNote = extractedDocumentText
                ?.take(DocumentTextExtractor.OFFLINE_ATTACHMENT_MAX_CHARS)
                ?.takeIf { it.isNotBlank() },
            isPreExtractedUtf8Text = mimeType.startsWith("text/")
        )
    }

    fun buildChatDraftSnippet(extractResult: PdfTextExtractResult): String {
        return if (extractResult.formattedText.length <= MAX_INLINE_DRAFT_CHARS) {
            extractResult.formattedText
        } else {
            extractResult.formattedText.take(MAX_INLINE_DRAFT_CHARS) +
                "\n\n…[Truncated cleanly for composer draft; full file available via Save/Stage]"
        }
    }

    fun createShareFileIntent(
        context: Context,
        file: File,
        mimeType: String = resolveMimeTypeForExportFile(file.name),
        subjectTitle: String = file.nameWithoutExtension
    ): Intent {
        val contentUri: Uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, contentUri)
            putExtra(Intent.EXTRA_SUBJECT, subjectTitle)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(sendIntent, "Share ${file.name}")
    }

    fun resolveMimeTypeForExportFile(fileName: String): String {
        return when (fileName.substringAfterLast('.', "").lowercase(Locale.US)) {
            "pdf" -> "application/pdf"
            "md", "markdown" -> "text/markdown"
            "txt" -> "text/plain"
            "zip" -> "application/zip"
            "json" -> "application/json"
            "csv" -> "text/csv"
            else -> "*/*"
        }
    }

    private fun sanitizeOutputFileName(fileName: String, defaultName: String): String {
        val clean = fileName
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .replace(Regex("_+"), "_")
            .trim('_', '.')
        return clean.ifBlank { defaultName }
    }

    private fun writeAtomicFile(dir: File, fileName: String, bytes: ByteArray): File {
        if (!dir.exists()) dir.mkdirs()
        val target = File(dir, fileName)
        val tmp = File(dir, "$fileName.tmp")
        FileOutputStream(tmp, false).use { fos ->
            fos.write(bytes)
            fos.flush()
            runCatching { fos.fd.sync() }
        }
        try {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: AtomicMoveNotSupportedException) {
            if (!tmp.renameTo(target)) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }
        return target
    }
}
