package com.example.nexus.ui

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.nexus.engine.ChatSessionTranscriptExporter
import com.example.nexus.engine.PdfPageRangeSplitEngine
import com.example.nexus.engine.PdfPreviewRenderer
import com.example.ui.AttachmentPayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class PdfWorkbenchMode {
    SPLIT_PDF,
    EXTRACT_TEXT
}

/**
 * Unified 100% On-Device PDF Previewer & Page-Range Split/Extract Modal.
 * Works identically for Nexus exported PDFs, Chat message/staged PDF attachments, and local picked PDFs:
 * - Page-by-page 150 DPI PDF slicing via `PdfRenderer` -> `PdfDocument` saved atomically to `filesDir/exports/`
 *   or via SAF `CreateDocument`, Share sheet, or `filesDir/offline_attachments/`.
 * - On-device Page-Range `.md` / `.txt` text extraction with scanned-PDF warnings, atomic local save, SAF save,
 *   Chat draft prefill (never auto-sends), and offline attachment staging.
 * - Adaptive split-pane layout on Lenovo IdeaTab Gen 2 (`maxWidth >= 680.dp`) and vertical scrollable layout
 *   on Samsung Galaxy Note 20 5G with `>= 48.dp` touch targets throughout.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LightweightPdfPreviewModal(
    previewSession: PdfPreviewRenderer.PdfPreviewSession,
    onConfirmSave: (() -> Unit)? = null,
    onConfirmShare: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    onSaveSafDocument: ((mimeType: String, suggestedFileName: String, bytes: ByteArray) -> Unit)? = null,
    onLaunchShareFileIntent: ((Intent) -> Unit)? = null,
    onStageAttachmentPayload: ((AttachmentPayload) -> Unit)? = null,
    onPrefillDraftText: ((String) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val totalPages = previewSession.pageCount.coerceAtLeast(1)

    var currentPageIndex by remember(previewSession.id) { mutableIntStateOf(0) }
    var isZoomedIn by remember(previewSession.id) { mutableStateOf(false) }
    val pageCache = remember(previewSession.id) {
        mutableStateMapOf<Int, Bitmap>().apply {
            previewSession.initialPageBitmap?.let { put(0, it) }
        }
    }

    // Hybrid range state: Start/End steppers <-> custom range expression ("1-3, 5, 8-10")
    var startPage by remember(previewSession.id) { mutableIntStateOf(1) }
    var endPage by remember(previewSession.id) { mutableIntStateOf(totalPages) }
    var rangeExpressionText by remember(previewSession.id) {
        mutableStateOf(if (totalPages == 1) "1" else "1-$totalPages")
    }
    var rangeParseResult by remember(previewSession.id) {
        mutableStateOf(PdfPageRangeSplitEngine.formatRangeFromSteppers(1, totalPages, totalPages))
    }

    // Workbench mode & progress/result states
    var workbenchMode by remember(previewSession.id) { mutableStateOf(PdfWorkbenchMode.SPLIT_PDF) }
    var extractAsMarkdown by remember(previewSession.id) { mutableStateOf(true) }
    var isProcessingOp by remember(previewSession.id) { mutableStateOf(false) }
    var opProgressFraction by remember(previewSession.id) { mutableStateOf<Float?>(null) }
    var opProgressLabel by remember(previewSession.id) { mutableStateOf<String?>(null) }
    var opFeedbackBanner by remember(previewSession.id) { mutableStateOf<String?>(null) }
    var opErrorBanner by remember(previewSession.id) { mutableStateOf<String?>(null) }
    var lastExtractResult by remember(previewSession.id) {
        mutableStateOf<PdfPageRangeSplitEngine.PdfTextExtractResult?>(null)
    }

    // Fallback internal SAF launcher if host did not supply one
    var pendingInternalSafBytes by remember(previewSession.id) { mutableStateOf<ByteArray?>(null) }
    val internalSafLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
        val payload = pendingInternalSafBytes
        pendingInternalSafBytes = null
        if (uri != null && payload != null) {
            scope.launch(Dispatchers.IO) {
                val res = runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(payload)
                        out.flush()
                    } ?: error("Unable to open destination file.")
                }
                withContext(Dispatchers.Main) {
                    res.onSuccess {
                        opFeedbackBanner = "Saved export via Android file picker."
                        opErrorBanner = null
                    }.onFailure { err ->
                        opErrorBanner = "SAF save failed: ${err.localizedMessage ?: "error"}"
                    }
                }
            }
        }
    }

    val dispatchSafSave: (String, String, ByteArray) -> Unit = { mime, suggestedName, bytes ->
        if (onSaveSafDocument != null) {
            onSaveSafDocument(mime, suggestedName, bytes)
        } else {
            pendingInternalSafBytes = bytes
            internalSafLauncher.launch(suggestedName)
        }
    }

    val applySteppers: (Int, Int) -> Unit = { nextStart, nextEnd ->
        val res = PdfPageRangeSplitEngine.formatRangeFromSteppers(nextStart, nextEnd, totalPages)
        startPage = res.startPage
        endPage = res.endPage
        rangeExpressionText = res.formattedExpression
        rangeParseResult = res
        opErrorBanner = null
    }

    val applyExpression: (String) -> Unit = { rawText ->
        rangeExpressionText = rawText
        val res = PdfPageRangeSplitEngine.parsePageRangeExpression(rawText, totalPages)
        rangeParseResult = res
        if (res.isValid) {
            startPage = res.startPage
            endPage = res.endPage
        }
        opErrorBanner = null
    }

    val runSliceOperation: (
        onSuccess: suspend (PdfPageRangeSplitEngine.PdfSliceResult) -> Unit
    ) -> Unit = { onSuccess ->
        val pages = rangeParseResult.resolvedPagesOneBased
        val srcFile = previewSession.tempPdfFile
        if (!rangeParseResult.isValid || pages.isEmpty()) {
            opErrorBanner = rangeParseResult.validationError ?: "Select at least one valid page."
        } else if (isProcessingOp) {
            // Busy
        } else {
            scope.launch {
                isProcessingOp = true
                opProgressFraction = 0.05f
                opProgressLabel = "Preparing 150 DPI PDF slice…"
                opErrorBanner = null
                opFeedbackBanner = null
                val sliceAttempt = withContext(Dispatchers.IO) {
                    runCatching {
                        val safeFile = srcFile ?: java.io.File(context.cacheDir, "pdf_previews/tmp_${System.nanoTime()}.pdf").apply {
                            parentFile?.mkdirs()
                            writeBytes(previewSession.readPdfBytes())
                        }
                        PdfPageRangeSplitEngine.slicePdfPages(
                            sourcePdfFile = safeFile,
                            sourceFileName = previewSession.fileName,
                            resolvedPagesOneBased = pages,
                            fallbackPdfBytes = previewSession.pdfBytes.takeIf { it.isNotEmpty() },
                            contextForTemp = context,
                            onProgress = { fraction, label ->
                                opProgressFraction = fraction
                                opProgressLabel = label
                            }
                        )
                    }
                }
                sliceAttempt.onSuccess { res ->
                    runCatching { onSuccess(res) }.onFailure { err ->
                        opErrorBanner = err.localizedMessage ?: "Failed to deliver sliced PDF."
                    }
                }.onFailure { err ->
                    opErrorBanner = "PDF split failed: ${err.localizedMessage ?: "unexpected error"}"
                }
                isProcessingOp = false
                opProgressFraction = null
                opProgressLabel = null
            }
        }
    }

    val runExtractOperation: (
        afterExtract: (suspend (PdfPageRangeSplitEngine.PdfTextExtractResult) -> Unit)?
    ) -> Unit = { afterExtract ->
        val pages = rangeParseResult.resolvedPagesOneBased
        if (!rangeParseResult.isValid || pages.isEmpty()) {
            opErrorBanner = rangeParseResult.validationError ?: "Select at least one valid page."
        } else if (!isProcessingOp) {
            scope.launch {
                isProcessingOp = true
                opProgressFraction = 0.2f
                opProgressLabel = "Extracting text from ${pages.size} page(s)…"
                opErrorBanner = null
                val attempt = withContext(Dispatchers.IO) {
                    runCatching {
                        PdfPageRangeSplitEngine.extractPageRangeText(
                            sourcePdfFile = previewSession.tempPdfFile,
                            pdfBytesFallback = previewSession.pdfBytes.takeIf { it.isNotEmpty() },
                            sourceFileName = previewSession.fileName,
                            documentTitle = previewSession.chatTitle,
                            totalPages = totalPages,
                            resolvedPagesOneBased = pages,
                            isMarkdown = extractAsMarkdown,
                            onProgress = { fraction, label ->
                                opProgressFraction = fraction
                                opProgressLabel = label
                            }
                        )
                    }
                }
                attempt.onSuccess { res ->
                    lastExtractResult = res
                    if (afterExtract != null) {
                        runCatching { afterExtract(res) }.onFailure { err ->
                            opErrorBanner = err.localizedMessage ?: "Failed to save extracted text."
                        }
                    } else {
                        opFeedbackBanner = "Extracted ${res.pagesWithText}/${pages.size} page(s) (${res.formattedText.length} chars)."
                    }
                }.onFailure { err ->
                    opErrorBanner = "Text extraction failed: ${err.localizedMessage ?: "unexpected error"}"
                }
                isProcessingOp = false
                opProgressFraction = null
                opProgressLabel = null
            }
        }
    }

    LaunchedEffect(previewSession.id, currentPageIndex) {
        if (pageCache[currentPageIndex] == null) {
            val rendered = withContext(Dispatchers.IO) {
                previewSession.renderPageBitmap(currentPageIndex)
            }
            if (rendered != null) {
                pageCache[currentPageIndex] = rendered
            }
        }
    }

    val currentBitmap = pageCache[currentPageIndex]
    val sizeLabel = remember(previewSession.byteSize) {
        ChatSessionTranscriptExporter.formatByteSizeLabel(previewSession.byteSize)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            val isTabletSplit = maxWidth >= 680.dp
            val dialogMaxWidth = if (isTabletSplit) 900.dp else 620.dp

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = dialogMaxWidth)
                    .heightIn(max = if (isTabletSplit) 760.dp else 860.dp)
                    .testTag("nexus_pdf_preview_modal"),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 10.dp,
                shadowElevation = 14.dp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Description,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier
                                        .padding(8.dp)
                                        .size(20.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.nexus_pdf_preview_modal_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${previewSession.fileName} • $totalPages p • $sizeLabel",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace
                                    ),
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("nexus_pdf_preview_filename")
                                )
                            }
                        }

                        FilledTonalButton(
                            onClick = { isZoomedIn = !isZoomedIn },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("nexus_pdf_preview_zoom_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = stringResource(R.string.nexus_pdf_preview_zoom_in_cd),
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(if (isZoomedIn) "1.5x" else "Fit")
                        }

                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("nexus_pdf_preview_close_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.nexus_pdf_preview_close_cd)
                            )
                        }
                    }

                    val previewPane: @Composable (Modifier) -> Unit = { paneMod ->
                        Column(
                            modifier = paneMod,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            // Rendered PDF Page Viewport
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 180.dp, max = if (isTabletSplit) 470.dp else 300.dp),
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                val vScroll = rememberScrollState()
                                val hScroll = rememberScrollState()
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .verticalScroll(vScroll)
                                        .then(
                                            if (isZoomedIn) {
                                                Modifier.horizontalScroll(hScroll)
                                            } else {
                                                Modifier
                                            }
                                        )
                                        .padding(10.dp),
                                    contentAlignment = Alignment.TopCenter
                                ) {
                                    if (currentBitmap != null) {
                                        val imgAspect = remember(currentBitmap) {
                                            (currentBitmap.width.toFloat() / currentBitmap.height.coerceAtLeast(1).toFloat())
                                                .coerceIn(0.45f, 2.2f)
                                        }
                                        Surface(
                                            modifier = if (isZoomedIn) {
                                                Modifier
                                                    .width(540.dp)
                                                    .aspectRatio(imgAspect)
                                            } else {
                                                Modifier
                                                    .fillMaxWidth()
                                                    .aspectRatio(imgAspect)
                                            },
                                            shape = RoundedCornerShape(6.dp),
                                            color = Color.White,
                                            shadowElevation = 4.dp,
                                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                        ) {
                                            Image(
                                                bitmap = currentBitmap.asImageBitmap(),
                                                contentDescription = stringResource(
                                                    R.string.nexus_pdf_preview_page_indicator,
                                                    currentPageIndex + 1,
                                                    totalPages
                                                ),
                                                contentScale = ContentScale.Fit,
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .background(Color.White)
                                                    .testTag("nexus_pdf_preview_page_image")
                                            )
                                        }
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 180.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            CircularProgressIndicator()
                                        }
                                    }
                                }
                            }

                            // Page Navigation Row
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("nexus_pdf_preview_pager"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                OutlinedButton(
                                    onClick = { if (currentPageIndex > 0) currentPageIndex -= 1 },
                                    enabled = currentPageIndex > 0,
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("nexus_pdf_preview_prev_page")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.nexus_pdf_preview_prev_page))
                                }

                                Text(
                                    text = stringResource(
                                        R.string.nexus_pdf_preview_page_indicator,
                                        currentPageIndex + 1,
                                        totalPages
                                    ),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.testTag("nexus_pdf_preview_page_indicator")
                                )

                                OutlinedButton(
                                    onClick = {
                                        if (currentPageIndex < totalPages - 1) {
                                            currentPageIndex += 1
                                        }
                                    },
                                    enabled = currentPageIndex < totalPages - 1,
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("nexus_pdf_preview_next_page")
                                ) {
                                    Text(stringResource(R.string.nexus_pdf_preview_next_page))
                                    Spacer(Modifier.width(4.dp))
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }

                    val workbenchPane: @Composable (Modifier) -> Unit = { paneMod ->
                        Surface(
                            modifier = paneMod.testTag("pdf_split_extract_workbench"),
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                // Workbench Title + Mode Tabs
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Compress,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Text(
                                            text = stringResource(R.string.pdf_workbench_section_title),
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    Text(
                                        text = "${rangeParseResult.resolvedPagesOneBased.size} / $totalPages selected",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.testTag("pdf_workbench_selected_count_badge")
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    FilterChip(
                                        selected = workbenchMode == PdfWorkbenchMode.SPLIT_PDF,
                                        onClick = { workbenchMode = PdfWorkbenchMode.SPLIT_PDF },
                                        label = { Text(stringResource(R.string.pdf_workbench_mode_split_pdf)) },
                                        leadingIcon = {
                                            Icon(Icons.Default.Compress, contentDescription = null, modifier = Modifier.size(16.dp))
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .defaultMinSize(minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("pdf_workbench_tab_split_pdf")
                                    )
                                    FilterChip(
                                        selected = workbenchMode == PdfWorkbenchMode.EXTRACT_TEXT,
                                        onClick = { workbenchMode = PdfWorkbenchMode.EXTRACT_TEXT },
                                        label = { Text(stringResource(R.string.pdf_workbench_mode_extract_text)) },
                                        leadingIcon = {
                                            Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .defaultMinSize(minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("pdf_workbench_tab_extract_text")
                                    )
                                }

                                // Presets + Start/End Steppers
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    val viewedOneBased = currentPageIndex + 1
                                    OutlinedButton(
                                        onClick = { applySteppers(viewedOneBased, viewedOneBased) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("pdf_range_preset_this_page")
                                    ) {
                                        Text(stringResource(R.string.pdf_workbench_preset_this_page, viewedOneBased))
                                    }
                                    OutlinedButton(
                                        onClick = { applySteppers(1, totalPages) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("pdf_range_preset_all_pages")
                                    ) {
                                        Text(stringResource(R.string.pdf_workbench_preset_all_pages, totalPages))
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    PageStepperControl(
                                        label = stringResource(R.string.pdf_workbench_start_page_label),
                                        value = startPage,
                                        min = 1,
                                        max = totalPages,
                                        onStep = { target -> applySteppers(target, maxOf(target, endPage)) },
                                        minusTag = "pdf_range_start_minus",
                                        plusTag = "pdf_range_start_plus",
                                        modifier = Modifier.weight(1f)
                                    )
                                    PageStepperControl(
                                        label = stringResource(R.string.pdf_workbench_end_page_label),
                                        value = endPage,
                                        min = 1,
                                        max = totalPages,
                                        onStep = { target -> applySteppers(minOf(startPage, target), target) },
                                        minusTag = "pdf_range_end_minus",
                                        plusTag = "pdf_range_end_plus",
                                        modifier = Modifier.weight(1f)
                                    )
                                }

                                // Custom range expression input ("1-3, 5, 8-10")
                                OutlinedTextField(
                                    value = rangeExpressionText,
                                    onValueChange = applyExpression,
                                    singleLine = true,
                                    label = { Text(stringResource(R.string.pdf_workbench_range_expr_label)) },
                                    isError = rangeParseResult.validationError != null,
                                    supportingText = {
                                        val msg = rangeParseResult.validationError
                                            ?: rangeParseResult.clampedNotice
                                            ?: "Pages: ${rangeParseResult.formattedExpression}"
                                        Text(
                                            text = msg,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("pdf_range_expression_input")
                                )

                                // Progress & Feedback Indicators
                                if (isProcessingOp) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        if (opProgressFraction != null) {
                                            LinearProgressIndicator(
                                                progress = { opProgressFraction ?: 0f },
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        } else {
                                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                        }
                                        opProgressLabel?.let { lbl ->
                                            Text(
                                                text = lbl,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                }

                                opErrorBanner?.let { err ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.errorContainer,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(10.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Warning,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Text(
                                                text = err,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onErrorContainer
                                            )
                                        }
                                    }
                                }

                                opFeedbackBanner?.let { ok ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(10.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.CheckCircle,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Text(
                                                text = ok,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer
                                            )
                                        }
                                    }
                                }

                                // Mode-specific Actions
                                if (workbenchMode == PdfWorkbenchMode.SPLIT_PDF) {
                                    Text(
                                        text = "Balanced 150 DPI page-by-page PdfRenderer -> PdfDocument slice • 100% offline",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Button(
                                            enabled = !isProcessingOp && rangeParseResult.isValid,
                                            onClick = {
                                                runSliceOperation { res ->
                                                    val saved = withContext(Dispatchers.IO) {
                                                        PdfPageRangeSplitEngine.saveBytesAtomicallyToExports(
                                                            context = context,
                                                            fileName = res.fileName,
                                                            bytes = res.pdfBytes
                                                        )
                                                    }
                                                    opFeedbackBanner = "Saved ${saved.name} (${ChatSessionTranscriptExporter.formatByteSizeLabel(res.byteSize)}) to filesDir/exports/"
                                                }
                                            },
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                .minimumInteractiveComponentSize()
                                                .testTag("pdf_slice_save_exports_button")
                                        ) {
                                            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Save to Exports")
                                        }

                                        OutlinedButton(
                                            enabled = !isProcessingOp && rangeParseResult.isValid,
                                            onClick = {
                                                runSliceOperation { res ->
                                                    dispatchSafSave("application/pdf", res.fileName, res.pdfBytes)
                                                }
                                            },
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                .minimumInteractiveComponentSize()
                                                .testTag("pdf_slice_save_saf_button")
                                        ) {
                                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Save As (SAF)")
                                        }

                                        OutlinedButton(
                                            enabled = !isProcessingOp && rangeParseResult.isValid,
                                            onClick = {
                                                runSliceOperation { res ->
                                                    val saved = withContext(Dispatchers.IO) {
                                                        PdfPageRangeSplitEngine.saveBytesAtomicallyToExports(
                                                            context = context,
                                                            fileName = res.fileName,
                                                            bytes = res.pdfBytes
                                                        )
                                                    }
                                                    val shareIntent = PdfPageRangeSplitEngine.createShareFileIntent(
                                                        context = context,
                                                        file = saved,
                                                        mimeType = "application/pdf",
                                                        subjectTitle = "${previewSession.chatTitle} (Pages ${rangeParseResult.formattedExpression})"
                                                    )
                                                    if (onLaunchShareFileIntent != null) {
                                                        onLaunchShareFileIntent(shareIntent)
                                                    } else {
                                                        context.startActivity(shareIntent)
                                                    }
                                                    opFeedbackBanner = "Ready to share ${saved.name}"
                                                }
                                            },
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                .minimumInteractiveComponentSize()
                                                .testTag("pdf_slice_share_button")
                                        ) {
                                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Share Slice")
                                        }

                                        if (onStageAttachmentPayload != null) {
                                            OutlinedButton(
                                                enabled = !isProcessingOp && rangeParseResult.isValid,
                                                onClick = {
                                                    runSliceOperation { res ->
                                                        val payload = withContext(Dispatchers.IO) {
                                                            PdfPageRangeSplitEngine.stageArtifactToOfflineAttachments(
                                                                context = context,
                                                                fileName = res.fileName,
                                                                mimeType = "application/pdf",
                                                                bytes = res.pdfBytes
                                                            )
                                                        }
                                                        onStageAttachmentPayload(payload)
                                                        opFeedbackBanner = "Staged ${payload.fileName} into offline_attachments/"
                                                    }
                                                },
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                                modifier = Modifier
                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("pdf_slice_stage_chat_button")
                                            ) {
                                                Icon(Icons.Default.AttachFile, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Stage in Chat")
                                            }
                                        }
                                    }
                                } else {
                                    // EXTRACT TEXT (.md / .txt) MODE
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        FilterChip(
                                            selected = extractAsMarkdown,
                                            onClick = {
                                                extractAsMarkdown = true
                                                lastExtractResult = null
                                            },
                                            label = { Text("Markdown (.md)") },
                                            modifier = Modifier
                                                .defaultMinSize(minHeight = 48.dp)
                                                .minimumInteractiveComponentSize()
                                                .testTag("pdf_extract_format_md")
                                        )
                                        FilterChip(
                                            selected = !extractAsMarkdown,
                                            onClick = {
                                                extractAsMarkdown = false
                                                lastExtractResult = null
                                            },
                                            label = { Text("Plain Text (.txt)") },
                                            modifier = Modifier
                                                .defaultMinSize(minHeight = 48.dp)
                                                .minimumInteractiveComponentSize()
                                                .testTag("pdf_extract_format_txt")
                                        )
                                        Spacer(Modifier.weight(1f))
                                        FilledTonalButton(
                                            enabled = !isProcessingOp && rangeParseResult.isValid,
                                            onClick = { runExtractOperation(null) },
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                .minimumInteractiveComponentSize()
                                                .testTag("pdf_extract_preview_button")
                                        ) {
                                            Text("Preview Text")
                                        }
                                    }

                                    val extracted = lastExtractResult
                                    if (extracted != null) {
                                        extracted.scannedWarningNotice?.let { warn ->
                                            Surface(
                                                shape = RoundedCornerShape(10.dp),
                                                color = MaterialTheme.colorScheme.tertiaryContainer,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .testTag("pdf_extract_scanned_warning")
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(10.dp),
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.Warning,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                    Text(
                                                        text = warn,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onTertiaryContainer
                                                    )
                                                }
                                            }
                                        }

                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = MaterialTheme.colorScheme.surface,
                                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 84.dp, max = 140.dp)
                                        ) {
                                            Text(
                                                text = extracted.formattedText,
                                                style = MaterialTheme.typography.bodySmall.copy(
                                                    fontFamily = FontFamily.Monospace
                                                ),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .verticalScroll(rememberScrollState())
                                                    .padding(10.dp)
                                                    .testTag("pdf_extract_preview_text")
                                            )
                                        }
                                    }

                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        val extLabel = if (extractAsMarkdown) ".md" else ".txt"
                                        Button(
                                            enabled = !isProcessingOp && rangeParseResult.isValid,
                                            onClick = {
                                                runExtractOperation { res ->
                                                    val saved = withContext(Dispatchers.IO) {
                                                        PdfPageRangeSplitEngine.saveBytesAtomicallyToExports(
                                                            context = context,
                                                            fileName = res.fileName,
                                                            bytes = res.textBytes
                                                        )
                                                    }
                                                    opFeedbackBanner = "Saved ${saved.name} (${res.pagesWithText}/${res.resolvedPagesOneBased.size} text pages) to filesDir/exports/"
                                                }
                                            },
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                .minimumInteractiveComponentSize()
                                                .testTag("pdf_extract_save_exports_button")
                                        ) {
                                            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Save $extLabel")
                                        }

                                        OutlinedButton(
                                            enabled = !isProcessingOp && rangeParseResult.isValid,
                                            onClick = {
                                                runExtractOperation { res ->
                                                    val mime = if (res.isMarkdown) "text/markdown" else "text/plain"
                                                    dispatchSafSave(mime, res.fileName, res.textBytes)
                                                }
                                            },
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                .minimumInteractiveComponentSize()
                                                .testTag("pdf_extract_save_saf_button")
                                        ) {
                                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Save As (SAF)")
                                        }

                                        if (onPrefillDraftText != null) {
                                            OutlinedButton(
                                                enabled = !isProcessingOp && rangeParseResult.isValid,
                                                onClick = {
                                                    runExtractOperation { res ->
                                                        val snippet = PdfPageRangeSplitEngine.buildChatDraftSnippet(res)
                                                        onPrefillDraftText(snippet)
                                                        opFeedbackBanner = "Inserted ${res.fileName} text into Chat draft (not sent)."
                                                    }
                                                },
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                                modifier = Modifier
                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("pdf_extract_insert_draft_button")
                                            ) {
                                                Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("+ Draft")
                                            }
                                        }

                                        if (onStageAttachmentPayload != null) {
                                            OutlinedButton(
                                                enabled = !isProcessingOp && rangeParseResult.isValid,
                                                onClick = {
                                                    runExtractOperation { res ->
                                                        val mime = if (res.isMarkdown) "text/markdown" else "text/plain"
                                                        val payload = withContext(Dispatchers.IO) {
                                                            PdfPageRangeSplitEngine.stageArtifactToOfflineAttachments(
                                                                context = context,
                                                                fileName = res.fileName,
                                                                mimeType = mime,
                                                                bytes = res.textBytes,
                                                                extractedDocumentText = res.formattedText
                                                            )
                                                        }
                                                        onStageAttachmentPayload(payload)
                                                        opFeedbackBanner = "Staged ${payload.fileName} into offline_attachments/"
                                                    }
                                                },
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                                modifier = Modifier
                                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("pdf_extract_stage_chat_button")
                                            ) {
                                                Icon(Icons.Default.AttachFile, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text("Stage File")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Body: Adaptive two-pane on IdeaTab Gen 2 / Tablet, scrollable column on Note 20 5G
                    if (isTabletSplit) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            previewPane(Modifier.weight(1.05f))
                            Column(
                                modifier = Modifier
                                    .weight(0.95f)
                                    .verticalScroll(rememberScrollState())
                            ) {
                                workbenchPane(Modifier.fillMaxWidth())
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            previewPane(Modifier.fillMaxWidth())
                            workbenchPane(Modifier.fillMaxWidth())
                        }
                    }

                    // Bottom Full-PDF Export Row (for Nexus exports or general Save/Share/Close)
                    if (onConfirmSave != null || onConfirmShare != null) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onDismiss,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("nexus_pdf_preview_cancel_button")
                            ) {
                                Text(stringResource(R.string.nexus_pdf_preview_back_button))
                            }
                            if (onConfirmShare != null) {
                                OutlinedButton(
                                    onClick = onConfirmShare,
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("nexus_pdf_preview_confirm_share_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Share,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = stringResource(R.string.nexus_pdf_preview_share_button),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (onConfirmSave != null) {
                                Button(
                                    onClick = onConfirmSave,
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("nexus_pdf_preview_confirm_save_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Save,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = stringResource(R.string.nexus_pdf_preview_save_button),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PageStepperControl(
    label: String,
    value: Int,
    min: Int,
    max: Int,
    onStep: (Int) -> Unit,
    minusTag: String,
    plusTag: String,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(
                enabled = value > min,
                onClick = { onStep((value - 1).coerceAtLeast(min)) },
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .semantics { contentDescription = "Decrease $label page" }
                    .testTag(minusTag)
            ) {
                Text(
                    text = "−",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = if (value > min) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    }
                )
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = value.toString(),
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                )
            }
            IconButton(
                enabled = value < max,
                onClick = { onStep((value + 1).coerceAtMost(max)) },
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag(plusTag)
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "Increase $label page"
                )
            }
        }
    }
}
