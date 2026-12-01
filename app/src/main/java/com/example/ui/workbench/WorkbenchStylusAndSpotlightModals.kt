package com.example.ui.workbench

import android.graphics.Color as AndroidColor
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.ViewSidebar
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.briefing.HybridSemanticRagEngine
import com.example.briefing.RagCitationHit
import com.example.data.model.ChatSession
import com.example.nexus.data.WorkspaceFileEntity
import com.example.nexus.ui.NexusWorkspaceViewModel
import com.example.stylus.CommandPaletteEntry
import com.example.stylus.InkPoint
import com.example.stylus.InkStroke
import com.example.stylus.StylusAndCommandPaletteEngine
import kotlinx.coroutines.launch

@Composable
fun StylusInkToPromptModal(
    isOpen: Boolean,
    onAttachSketchUri: (Uri, String) -> Unit,
    onClose: () -> Unit
) {
    if (!isOpen) return
    BackHandler(onBack = onClose)

    val context = LocalContext.current
    val strokes = remember { mutableStateListOf<InkStroke>() }
    val activePoints = remember { mutableStateListOf<InkPoint>() }
    var selectedColorArgb by remember { mutableIntStateOf(AndroidColor.parseColor("#00E5FF")) }
    var captionPrompt by remember { mutableStateOf("") }
    var canvasSize by remember { mutableStateOf(IntSize(800, 600)) }

    val swatches = listOf(
        AndroidColor.parseColor("#00E5FF") to "Cyan",
        AndroidColor.parseColor("#F59E0B") to "Amber",
        AndroidColor.parseColor("#F43F5E") to "Coral",
        AndroidColor.parseColor("#10B981") to "Mint",
        AndroidColor.parseColor("#FFFFFF") to "White"
    )

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .testTag("stylus_ink_canvas_modal"),
        color = Color(0xFF070B14)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.Create, contentDescription = null, tint = Color(0xFF00E5FF))
                    Column {
                        Text(
                            text = "S-Pen & Stylus Ink-to-Prompt Studio",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = Color.White
                        )
                        Text(
                            text = "Sketch diagrams or equations • Attaches directly to Gemini Chat",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF94A3B8)
                        )
                    }
                }
                IconButton(onClick = onClose, modifier = Modifier.minimumInteractiveComponentSize()) {
                    Icon(Icons.Filled.Close, contentDescription = "Close Ink Studio", tint = Color.White)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                swatches.forEach { (argb, name) ->
                    val isSelected = selectedColorArgb == argb
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .clickable { selectedColorArgb = argb },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(if (isSelected) 32.dp else 24.dp)
                                .clip(CircleShape)
                                .background(Color(argb)),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = "$name selected",
                                    tint = Color.Black,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                OutlinedButton(
                    onClick = { if (strokes.isNotEmpty()) strokes.removeAt(strokes.lastIndex) },
                    enabled = strokes.isNotEmpty(),
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Text("Undo")
                }
                OutlinedButton(
                    onClick = {
                        strokes.clear()
                        activePoints.clear()
                    },
                    enabled = strokes.isNotEmpty(),
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(Icons.Filled.Clear, contentDescription = "Clear ink canvas")
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xFF0B1120))
                    .onSizeChanged { canvasSize = it }
                    .pointerInput(selectedColorArgb) {
                        detectDragGestures(
                            onDragStart = { offset ->
                                activePoints.clear()
                                activePoints.add(InkPoint(offset.x, offset.y, 1.0f))
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                activePoints.add(InkPoint(change.position.x, change.position.y, 1.0f))
                            },
                            onDragEnd = {
                                if (activePoints.isNotEmpty()) {
                                    strokes.add(
                                        InkStroke(
                                            points = activePoints.toList(),
                                            colorArgb = selectedColorArgb,
                                            strokeWidthPx = 8f
                                        )
                                    )
                                    activePoints.clear()
                                }
                            }
                        )
                    }
                    .testTag("stylus_ink_drawing_surface")
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    fun drawStrokeList(pts: List<InkPoint>, argb: Int, width: Float) {
                        if (pts.isEmpty()) return
                        if (pts.size == 1) {
                            drawCircle(Color(argb), radius = width / 2f, center = Offset(pts[0].x, pts[0].y))
                            return
                        }
                        val path = Path().apply {
                            moveTo(pts[0].x, pts[0].y)
                            for (i in 1 until pts.size) {
                                lineTo(pts[i].x, pts[i].y)
                            }
                        }
                        drawPath(
                            path = path,
                            color = Color(argb),
                            style = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round)
                        )
                    }
                    strokes.forEach { s -> drawStrokeList(s.points, s.colorArgb, s.strokeWidthPx) }
                    if (activePoints.isNotEmpty()) {
                        drawStrokeList(activePoints, selectedColorArgb, 8f)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = captionPrompt,
                    onValueChange = { captionPrompt = it },
                    placeholder = { Text("Optional instruction for your sketch…") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        val bmp = StylusAndCommandPaletteEngine.compositeInkStrokesOntoBitmap(
                            strokes = strokes.toList(),
                            canvasWidthPx = canvasSize.width.coerceAtLeast(320),
                            canvasHeightPx = canvasSize.height.coerceAtLeast(320)
                        )
                        val uri = StylusAndCommandPaletteEngine.exportAnnotatedBitmapToUri(context, bmp)
                        onAttachSketchUri(uri, captionPrompt.trim())
                        Toast.makeText(context, "Attached S-Pen sketch to chat!", Toast.LENGTH_SHORT).show()
                        onClose()
                    },
                    enabled = strokes.isNotEmpty(),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("stylus_attach_sketch_button")
                ) {
                    Icon(Icons.Filled.Send, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Attach Sketch")
                }
            }
        }
    }
}

@Composable
fun CommandPaletteAndRagDialog(
    isOpen: Boolean,
    initialRagMode: Boolean,
    chats: List<ChatSession>,
    nexusFiles: List<WorkspaceFileEntity>,
    macroTitlesAndIds: List<Pair<String, String>>,
    isDualPaneActive: Boolean,
    onExecuteEntry: (CommandPaletteEntry) -> Unit,
    onOpenCitationHit: (RagCitationHit) -> Unit,
    onDismiss: () -> Unit
) {
    if (!isOpen) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var isRagMode by remember(initialRagMode) { mutableStateOf(initialRagMode) }
    var selectedIdx by remember { mutableIntStateOf(0) }
    var ragHits by remember { mutableStateOf<List<RagCitationHit>>(emptyList()) }

    val filteredCommands = remember(query, chats, nexusFiles, macroTitlesAndIds, isDualPaneActive) {
        StylusAndCommandPaletteEngine.buildAndFilterCommandPalette(
            query = query,
            chats = chats,
            nexusFiles = nexusFiles,
            macroTitlesAndIds = macroTitlesAndIds,
            isDualPaneActive = isDualPaneActive
        )
    }

    LaunchedEffect(isRagMode, query) {
        selectedIdx = 0
        if (isRagMode && query.trim().length >= 2) {
            ragHits = HybridSemanticRagEngine.searchLiveWorkbenchMemory(context, query, topK = 12)
        } else if (isRagMode) {
            ragHits = emptyList()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .heightIn(max = 540.dp)
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val maxCount = if (isRagMode) ragHits.size else filteredCommands.size
                    when (event.key) {
                        Key.DirectionDown -> {
                            if (maxCount > 0) selectedIdx = (selectedIdx + 1) % maxCount
                            true
                        }
                        Key.DirectionUp -> {
                            if (maxCount > 0) selectedIdx = (selectedIdx - 1 + maxCount) % maxCount
                            true
                        }
                        Key.Enter -> {
                            if (!isRagMode) {
                                filteredCommands.getOrNull(selectedIdx)?.let(onExecuteEntry)
                            } else {
                                ragHits.getOrNull(selectedIdx)?.let(onOpenCitationHit)
                            }
                            true
                        }
                        else -> false
                    }
                }
                .testTag("workbench_command_palette_dialog"),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 8.dp
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !isRagMode,
                            onClick = { isRagMode = false },
                            label = { Text("Ctrl+K Spotlight") },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        )
                        FilterChip(
                            selected = isRagMode,
                            onClick = {
                                isRagMode = true
                                if (query.isNotBlank()) {
                                    scope.launch {
                                        ragHits = HybridSemanticRagEngine.searchLiveWorkbenchMemory(context, query)
                                    }
                                }
                            },
                            label = { Text("Semantic + BM25 RAG") },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        )
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.Filled.Close, contentDescription = "Close Command Palette")
                    }
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    placeholder = {
                        Text(
                            if (isRagMode) "Ask across all chats & Nexus notes (cited)…"
                            else "Type a command, chat, Nexus file, or macro…"
                        )
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("command_palette_search_input")
                )

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (!isRagMode) {
                        itemsIndexed(filteredCommands, key = { _, item -> item.id }) { idx, entry ->
                            val highlighted = idx == selectedIdx
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onExecuteEntry(entry) }
                                    .testTag("palette_item_${entry.id}"),
                                colors = CardDefaults.cardColors(
                                    containerColor = if (highlighted) MaterialTheme.colorScheme.primaryContainer
                                    else MaterialTheme.colorScheme.surface
                                )
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = entry.title,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = entry.subtitle,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Text(
                                        text = entry.kind.badge,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    } else {
                        if (query.trim().length < 2) {
                            item {
                                Text(
                                    text = "Enter 2+ characters to run 256-dim vector + Okapi BM25 hybrid retrieval across your local chats and Nexus notes.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(8.dp)
                                )
                            }
                        } else if (ragHits.isEmpty()) {
                            item {
                                Text(
                                    text = "No matching local citations found for \"$query\".",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(8.dp)
                                )
                            }
                        }
                        itemsIndexed(ragHits, key = { _, hit -> hit.docKey }) { idx, hit ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenCitationHit(hit) },
                                colors = CardDefaults.cardColors(
                                    containerColor = if (idx == selectedIdx) MaterialTheme.colorScheme.secondaryContainer
                                    else MaterialTheme.colorScheme.surface
                                )
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "[${hit.sourceKind.badge}] ${hit.title}",
                                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = "${(hit.hybridScore * 100).toInt()}%",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    Text(
                                        text = hit.snippet,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 2,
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
fun IdeaTabDualPaneNexusPane(
    nexusViewModel: NexusWorkspaceViewModel,
    onCloseSplit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val files by nexusViewModel.workspaceFiles.collectAsStateWithLifecycle()
    val selectedId by nexusViewModel.selectedFileId.collectAsStateWithLifecycle()
    val title by nexusViewModel.editorTitle.collectAsStateWithLifecycle()
    val content by nexusViewModel.editorContent.collectAsStateWithLifecycle()
    val context = LocalContext.current

    Surface(
        modifier = modifier
            .fillMaxHeight()
            .testTag("ideatab_dual_pane_nexus_editor"),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Filled.ViewSidebar, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(
                        text = "Nexus Live Split",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                }
                Row {
                    IconButton(
                        onClick = { nexusViewModel.startNewFile() },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = "New Nexus Markdown note")
                    }
                    IconButton(
                        onClick = {
                            nexusViewModel.saveActiveEditorFile()
                            Toast.makeText(context, "Saved $title", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.Filled.Save, contentDescription = "Save active Nexus note")
                    }
                    IconButton(onClick = onCloseSplit, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.Filled.Close, contentDescription = "Close Dual-Pane split")
                    }
                }
            }

            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(files.take(15), key = { it.id }) { file ->
                    FilterChip(
                        selected = file.id == selectedId,
                        onClick = { nexusViewModel.selectFile(file) },
                        leadingIcon = { Icon(Icons.Filled.Description, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        label = { Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }
            }

            OutlinedTextField(
                value = title,
                onValueChange = { nexusViewModel.updateEditorTitle(it) },
                label = { Text("Note Filename") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = content,
                onValueChange = { nexusViewModel.updateEditorContent(it) },
                label = { Text("Live Markdown Workspace") },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )
        }
    }
}
