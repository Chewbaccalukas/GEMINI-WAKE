package com.example.nexus.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import java.io.File
import java.util.TimeZone
import kotlin.math.roundToInt

/**
 * Lightweight standard-Android PDF preview renderer backed by `android.graphics.pdf.PdfRenderer`
 * and `ParcelFileDescriptor`, with an automatic Android `Canvas`/`Bitmap` page rasterization
 * fallback on headless JVM unit-test hosts where native `libpdfium` is unavailable.
 */
object PdfPreviewRenderer {

    private const val PREVIEW_SUBDIR = "pdf_previews"
    private const val TARGET_BITMAP_WIDTH_PX = 840
    private const val A4_SCALE = TARGET_BITMAP_WIDTH_PX.toFloat() / MultiFormatAndCryptoEngine.A4_WIDTH_PT.toFloat()

    data class PdfPreviewSession(
        val id: String,
        val fileName: String,
        val chatTitle: String,
        val pdfBytes: ByteArray,
        val tempPdfFile: File?,
        val pageCount: Int,
        val byteSize: Long,
        val messageCount: Int,
        val exportedAtMs: Long,
        val fontStyle: PdfFontStyle = PdfFontStyle.SANS_SERIF,
        val usedNativePdfRenderer: Boolean,
        val initialPageBitmap: Bitmap?,
        internal val fallbackPages: List<List<ChatSessionTranscriptExporter.PdfStyledLine>>,
        val isExternalSourcePdf: Boolean = false,
        val sourceUriString: String? = null
    ) {
        fun readPdfBytes(): ByteArray {
            if (pdfBytes.isNotEmpty()) return pdfBytes
            val file = tempPdfFile
            if (file != null && file.exists() && file.canRead()) {
                return runCatching { file.readBytes() }.getOrDefault(ByteArray(0))
            }
            return ByteArray(0)
        }

        fun renderPageBitmap(pageIndex: Int): Bitmap? {
            if (pageIndex < 0 || pageIndex >= pageCount) return null
            if (pageIndex == 0 && initialPageBitmap != null && !initialPageBitmap.isRecycled) {
                return initialPageBitmap
            }
            val file = tempPdfFile
            if (usedNativePdfRenderer && file != null && file.exists()) {
                val nativeRendered = renderNativePdfPage(file, pageIndex)
                if (nativeRendered != null) {
                    return nativeRendered
                }
            }
            val lines = fallbackPages.getOrNull(pageIndex) ?: emptyList()
            return renderFallbackPageBitmap(
                pageLines = lines,
                pageIndex = pageIndex,
                totalPages = pageCount,
                fontStyle = fontStyle
            )
        }

        fun closeCleanup() {
            runCatching { tempPdfFile?.delete() }
        }
    }

    fun openPreviewSession(
        context: Context,
        chat: ChatSession?,
        messages: List<ChatMessage>,
        exportedAtMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        fontStyle: PdfFontStyle = PdfFontStyle.SANS_SERIF,
        authorName: String? = null,
        onProgress: ((Float, String) -> Unit)? = null
    ): PdfPreviewSession {
        val fileName = IntelligentExportFileNamer.buildChatExportFileName(
            chatTitle = chat?.title,
            messages = messages,
            format = ChatExportFormat.PDF,
            timestampMs = exportedAtMs,
            timeZone = timeZone
        )
        val chatTitle = ChatSessionTranscriptExporter.resolveChatDisplayTitle(chat)
        val turns = ChatSessionTranscriptExporter.filterAndNormalizeMessages(messages, timeZone)

        val pdfBytes = ChatSessionTranscriptExporter.formatChatToPaginatedA4PdfBytes(
            chat = chat,
            messages = messages,
            exportedAtMs = exportedAtMs,
            timeZone = timeZone,
            fontStyle = fontStyle,
            authorName = authorName,
            onProgress = { p, msg ->
                onProgress?.invoke((p * 0.85f).coerceIn(0.05f, 0.85f), msg)
            }
        )

        onProgress?.invoke(0.92f, "Rendering PDF preview pages…")
        val previewDir = ensureCleanPreviewDir(context)
        val tempFile = File(previewDir, "preview_${System.nanoTime()}.pdf")
        tempFile.writeBytes(pdfBytes)

        val fallbackPages = ChatSessionTranscriptExporter.buildPaginatedPreviewPages(
            chat = chat,
            messages = messages,
            exportedAtMs = exportedAtMs,
            timeZone = timeZone,
            fontStyle = fontStyle
        )

        val isRobolectricHost = Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
        val nativePageCount = if (isRobolectricHost) null else probeNativePdfPageCount(tempFile)
        val usedNative = nativePageCount != null && nativePageCount > 0
        val resolvedPageCount = (nativePageCount ?: fallbackPages.size).coerceAtLeast(1)

        val firstBitmap = if (usedNative) {
            renderNativePdfPage(tempFile, 0)
        } else {
            null
        } ?: renderFallbackPageBitmap(
            pageLines = fallbackPages.firstOrNull().orEmpty(),
            pageIndex = 0,
            totalPages = resolvedPageCount,
            fontStyle = fontStyle
        )

        onProgress?.invoke(1.0f, "Preview ready ($resolvedPageCount pages)")
        return PdfPreviewSession(
            id = "preview_${exportedAtMs}_${System.nanoTime()}",
            fileName = fileName,
            chatTitle = chatTitle,
            pdfBytes = pdfBytes,
            tempPdfFile = tempFile,
            pageCount = resolvedPageCount,
            byteSize = pdfBytes.size.toLong(),
            messageCount = turns.size,
            exportedAtMs = exportedAtMs,
            fontStyle = fontStyle,
            usedNativePdfRenderer = usedNative,
            initialPageBitmap = firstBitmap,
            fallbackPages = fallbackPages,
            isExternalSourcePdf = false,
            sourceUriString = null
        )
    }

    fun openPreviewFromPdfUri(
        context: Context,
        uri: android.net.Uri,
        displayFileNameHint: String? = null,
        fallbackBytes: ByteArray? = null,
        onProgress: ((Float, String) -> Unit)? = null
    ): PdfPreviewSession {
        onProgress?.invoke(0.15f, "Opening PDF on device…")
        val previewDir = ensureCleanPreviewDir(context)
        val meta = com.example.media.MediaAttachmentManager.queryDisplayNameAndSize(context, uri)
        val resolvedName = displayFileNameHint?.takeIf { it.isNotBlank() }
            ?: meta.displayName.takeIf { it.isNotBlank() && it != "attachment" }
            ?: "document.pdf"
        val finalName = if (resolvedName.lowercase().endsWith(".pdf")) resolvedName else "$resolvedName.pdf"
        val tempFile = File(previewDir, "external_${System.nanoTime()}.pdf")

        var copiedOk = false
        val openedStream = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
            ?: if (uri.scheme.equals("file", ignoreCase = true) && !uri.path.isNullOrBlank()) {
                val f = File(uri.path!!)
                if (f.exists() && f.canRead()) f.inputStream() else null
            } else {
                null
            }
        if (openedStream != null) {
            openedStream.use { input ->
                tempFile.outputStream().use { output ->
                    input.copyTo(output)
                    output.flush()
                }
            }
            copiedOk = tempFile.exists() && tempFile.length() > 0L
        } else if (fallbackBytes != null && fallbackBytes.isNotEmpty()) {
            tempFile.writeBytes(fallbackBytes)
            copiedOk = true
        }

        if (!copiedOk) {
            runCatching { tempFile.delete() }
            error("Could not read PDF file ($finalName). Make sure it is still stored on device.")
        }

        return openPreviewFromPreparedTempPdfFile(
            tempPdfFile = tempFile,
            displayFileName = finalName,
            title = finalName.substringBeforeLast('.'),
            sourceUriString = uri.toString(),
            onProgress = onProgress
        )
    }

    fun openPreviewFromPdfFile(
        context: Context,
        sourceFile: File,
        displayFileName: String = sourceFile.name,
        title: String? = null,
        onProgress: ((Float, String) -> Unit)? = null
    ): PdfPreviewSession {
        require(sourceFile.exists() && sourceFile.canRead()) {
            "PDF file not found on device (${sourceFile.name})."
        }
        onProgress?.invoke(0.2f, "Copying PDF to preview workspace…")
        val previewDir = ensureCleanPreviewDir(context)
        val tempFile = File(previewDir, "external_${System.nanoTime()}.pdf")
        sourceFile.inputStream().use { input ->
            tempFile.outputStream().use { output ->
                input.copyTo(output)
                output.flush()
            }
        }
        return openPreviewFromPreparedTempPdfFile(
            tempPdfFile = tempFile,
            displayFileName = displayFileName,
            title = title ?: displayFileName.substringBeforeLast('.'),
            sourceUriString = android.net.Uri.fromFile(sourceFile).toString(),
            onProgress = onProgress
        )
    }

    private fun openPreviewFromPreparedTempPdfFile(
        tempPdfFile: File,
        displayFileName: String,
        title: String,
        sourceUriString: String?,
        onProgress: ((Float, String) -> Unit)?
    ): PdfPreviewSession {
        onProgress?.invoke(0.65f, "Inspecting PDF pages…")
        val header = ByteArray(16)
        val headerRead = runCatching {
            tempPdfFile.inputStream().use { it.read(header) }
        }.getOrDefault(0)
        val headerStr = if (headerRead > 0) String(header, 0, headerRead, Charsets.ISO_8859_1) else ""
        if (!headerStr.trimStart().startsWith("%PDF")) {
            runCatching { tempPdfFile.delete() }
            error("Selected file ($displayFileName) is not a valid PDF document.")
        }

        val isRobolectricHost = Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
        val nativePageCount = if (isRobolectricHost) 1 else probeNativePdfPageCount(tempPdfFile)
        val usedNative = !isRobolectricHost && nativePageCount != null && nativePageCount > 0
        val resolvedPageCount = (nativePageCount ?: 1).coerceAtLeast(1)

        onProgress?.invoke(0.88f, "Rendering first page…")
        val firstBitmap = if (usedNative) {
            renderNativePdfPage(tempPdfFile, 0)
        } else {
            null
        } ?: renderExternalUnavailableFallbackBitmap(displayFileName, resolvedPageCount)

        onProgress?.invoke(1.0f, "Ready ($resolvedPageCount pages)")
        val nowMs = System.currentTimeMillis()
        return PdfPreviewSession(
            id = "pdf_ext_${nowMs}_${System.nanoTime()}",
            fileName = displayFileName,
            chatTitle = title,
            pdfBytes = ByteArray(0),
            tempPdfFile = tempPdfFile,
            pageCount = resolvedPageCount,
            byteSize = tempPdfFile.length(),
            messageCount = 0,
            exportedAtMs = nowMs,
            fontStyle = PdfFontStyle.SANS_SERIF,
            usedNativePdfRenderer = usedNative,
            initialPageBitmap = firstBitmap,
            fallbackPages = emptyList(),
            isExternalSourcePdf = true,
            sourceUriString = sourceUriString
        )
    }

    private fun ensureCleanPreviewDir(context: Context): File {
        return File(context.cacheDir, PREVIEW_SUBDIR).apply {
            if (!exists()) mkdirs()
            listFiles()?.forEach { old ->
                if (old.isFile && (System.currentTimeMillis() - old.lastModified()) > 180_000L) {
                    runCatching { old.delete() }
                }
            }
        }
    }

    private fun renderExternalUnavailableFallbackBitmap(fileName: String, pageCount: Int): Bitmap {
        val widthPx = TARGET_BITMAP_WIDTH_PX
        val heightPx = (MultiFormatAndCryptoEngine.A4_HEIGHT_PT * A4_SCALE).roundToInt()
        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(30, 41, 59)
            textSize = 28f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        canvas.drawText(fileName, 48f, 120f, paint)
        paint.textSize = 22f
        paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        canvas.drawText("PDF ready ($pageCount page(s))", 48f, 170f, paint)
        return bitmap
    }

    private fun probeNativePdfPageCount(pdfFile: File): Int? {
        return runCatching {
            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    renderer.pageCount
                }
            }
        }.getOrNull()
    }

    private fun renderNativePdfPage(pdfFile: File, pageIndex: Int): Bitmap? {
        return runCatching {
            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (pageIndex < 0 || pageIndex >= renderer.pageCount) return null
                    renderer.openPage(pageIndex).use { page ->
                        val pageW = page.width.coerceAtLeast(1)
                        val pageH = page.height.coerceAtLeast(1)
                        val outW = TARGET_BITMAP_WIDTH_PX
                        val outH = ((pageH.toFloat() / pageW.toFloat()) * outW).roundToInt().coerceAtLeast(1)
                        val bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                        Canvas(bitmap).drawColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bitmap
                    }
                }
            }
        }.getOrNull()
    }

    private fun renderFallbackPageBitmap(
        pageLines: List<ChatSessionTranscriptExporter.PdfStyledLine>,
        pageIndex: Int,
        totalPages: Int,
        fontStyle: PdfFontStyle = PdfFontStyle.SANS_SERIF
    ): Bitmap {
        val widthPx = TARGET_BITMAP_WIDTH_PX
        val heightPx = (MultiFormatAndCryptoEngine.A4_HEIGHT_PT * A4_SCALE).roundToInt()
        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        canvas.save()
        canvas.scale(A4_SCALE, A4_SCALE)

        val marginPt = 42f
        val footerYPt = MultiFormatAndCryptoEngine.A4_HEIGHT_PT - 24f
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

        var y = marginPt
        if (pageIndex == 0) {
            val headerCount = pageLines.takeWhile {
                it.kind == ChatSessionTranscriptExporter.PdfLineKind.TITLE ||
                    it.kind == ChatSessionTranscriptExporter.PdfLineKind.META
            }.size
            val bannerHeight = (headerCount * 17f) + 18f
            val bannerRect = RectF(
                marginPt - 6f,
                y - 14f,
                MultiFormatAndCryptoEngine.A4_WIDTH_PT - marginPt + 6f,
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
                ChatSessionTranscriptExporter.PdfLineKind.TITLE ->
                    canvas.drawText(line.text, marginPt + 6f, y, titlePaint)
                ChatSessionTranscriptExporter.PdfLineKind.META ->
                    canvas.drawText(line.text, marginPt + 6f, y, metaPaint)
                ChatSessionTranscriptExporter.PdfLineKind.DIVIDER ->
                    canvas.drawLine(
                        marginPt,
                        y - 4f,
                        MultiFormatAndCryptoEngine.A4_WIDTH_PT - marginPt,
                        y - 4f,
                        dividerPaint
                    )
                ChatSessionTranscriptExporter.PdfLineKind.SPEAKER_USER ->
                    canvas.drawText("${line.text}  •  ${line.secondaryText}", marginPt, y, userSpeakerPaint)
                ChatSessionTranscriptExporter.PdfLineKind.SPEAKER_GEMINI ->
                    canvas.drawText("${line.text}  •  ${line.secondaryText}", marginPt, y, geminiSpeakerPaint)
                ChatSessionTranscriptExporter.PdfLineKind.BODY ->
                    canvas.drawText(line.text, marginPt, y, bodyPaint)
                ChatSessionTranscriptExporter.PdfLineKind.SPACER -> Unit
            }
            y += line.heightPt
        }

        canvas.drawLine(
            marginPt,
            footerYPt - 14f,
            MultiFormatAndCryptoEngine.A4_WIDTH_PT - marginPt,
            footerYPt - 14f,
            dividerPaint
        )
        canvas.drawText(
            "Gemi Nexus Workspace  •  Page ${pageIndex + 1} of $totalPages",
            marginPt,
            footerYPt,
            footerPaint
        )
        canvas.restore()
        return bitmap
    }
}
