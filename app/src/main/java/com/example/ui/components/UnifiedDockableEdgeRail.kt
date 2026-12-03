package com.example.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Workspaces
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.haptics.HapticConstantKind
import com.example.haptics.HapticFeedbackManager
import com.example.util.CustomEdgeTabItem
import com.example.util.EdgeDockSide
import com.example.util.EdgeRailConfig
import com.example.util.EdgeTabActionType
import com.example.util.InAppBrowserLauncher
import com.example.util.LocalCustomEdgeTabsStore
import kotlin.math.roundToInt

private val EdgeRailObsidianBg = Color(0xFF0A0D12)
private val EdgeRailCyanAccent = Color(0xFF00E5FF)

/**
 * Unified dockable left/right edge tab rail persisted atomically in
 * `context.filesDir/local_state/custom_edge_tabs.json`. Combines Nexus, Categories, Browser,
 * Pinned Turns, and user-created custom edge tabs with vertical drag repositioning, side
 * toggling, and a full CRUD manager sheet.
 */
@Composable
fun UnifiedDockableEdgeRailHost(
    pendingSyncCount: Int = 0,
    pinnedTurnsCount: Int = 0,
    activeCategoryLabel: String = "All",
    onTriggerTabAction: (CustomEdgeTabItem) -> Unit,
    topSafeMargin: Dp = 72.dp,
    bottomSafeMargin: Dp = 96.dp,
    testTagPrefix: String = "global",
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current

    LaunchedEffect(Unit) {
        LocalCustomEdgeTabsStore.ensureLoadedSynchronously(context)
    }

    val config by LocalCustomEdgeTabsStore.edgeRailConfig.collectAsState()
    var showManagerSheet by remember { mutableStateOf(false) }
    var isDraggingRail by remember { mutableStateOf(false) }
    var liveNormY by remember(config.normalizedY) { mutableFloatStateOf(config.normalizedY) }
    var measuredHeightPx by remember { mutableIntStateOf(with(density) { 180.dp.roundToPx() }) }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        if (maxWidth < 48.dp || maxHeight < 48.dp) return@BoxWithConstraints

        val containerHeightPx = with(density) { maxHeight.roundToPx() }.coerceAtLeast(160)
        val topSafePx = with(density) { topSafeMargin.roundToPx() }
        val bottomSafePx = with(density) { bottomSafeMargin.roundToPx() }
        val maxExpandedHeightDp = with(density) {
            (containerHeightPx - topSafePx - bottomSafePx).coerceAtLeast(160).toDp()
        }
        val safeTabHeightPx = measuredHeightPx.coerceIn(48, (containerHeightPx - topSafePx - bottomSafePx).coerceAtLeast(48))
        val minY = topSafePx.coerceAtLeast(0)
        val maxY = (containerHeightPx - bottomSafePx - safeTabHeightPx).coerceAtLeast(minY)
        val effectiveNormY = (if (isDraggingRail) liveNormY else config.normalizedY).coerceIn(0f, 1f)
        val offsetYPx = (minY + ((maxY - minY) * effectiveNormY)).roundToInt().coerceIn(minY, maxY)
        val isLeft = config.dockSide == EdgeDockSide.LEFT

        val railShape = if (isLeft) {
            RoundedCornerShape(topEnd = 18.dp, bottomEnd = 18.dp)
        } else {
            RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp)
        }

        Box(
            modifier = Modifier
                .align(if (isLeft) Alignment.TopStart else Alignment.TopEnd)
                .offset { IntOffset(0, offsetYPx) }
                .padding(start = if (isLeft) 2.dp else 0.dp, end = if (isLeft) 0.dp else 2.dp)
                .onSizeChanged { sz ->
                    if (sz.height >= 48) {
                        measuredHeightPx = sz.height
                    }
                }
        ) {
            AnimatedContent(
                targetState = config.isRailCollapsed,
                transitionSpec = {
                    val direction = if (isLeft) -1 else 1
                    (slideInHorizontally { direction * it / 2 } + fadeIn())
                        .togetherWith(slideOutHorizontally { direction * it / 2 } + fadeOut())
                },
                label = "unified_edge_rail_collapse"
            ) { collapsed ->
                if (collapsed) {
                    Surface(
                        shape = railShape,
                        color = EdgeRailObsidianBg.copy(alpha = 0.96f),
                        border = BorderStroke(1.dp, EdgeRailCyanAccent.copy(alpha = 0.55f)),
                        tonalElevation = 6.dp,
                        shadowElevation = 4.dp,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .clip(railShape)
                            .pointerInput(Unit) {
                                detectTapGestures(
                                    onTap = {
                                        HapticFeedbackManager.triggerUiGestureTick(
                                            context = context,
                                            constantKind = HapticConstantKind.CLOCK_TICK,
                                            triggerLabel = "Expand Unified Edge Rail",
                                            view = view
                                        )
                                        LocalCustomEdgeTabsStore.setRailCollapsed(context, false)
                                    },
                                    onDoubleTap = {
                                        LocalCustomEdgeTabsStore.resetNormalizedY(context)
                                    },
                                    onLongPress = { showManagerSheet = true }
                                )
                            }
                            .pointerInput(containerHeightPx, safeTabHeightPx) {
                                var pixelY = offsetYPx.toFloat()
                                detectVerticalDragGestures(
                                    onDragStart = {
                                        isDraggingRail = true
                                        pixelY = offsetYPx.toFloat()
                                    },
                                    onVerticalDrag = { change, dragAmount ->
                                        change.consume()
                                        if (dragAmount.isFinite()) {
                                            pixelY += dragAmount
                                            val span = (maxY - minY).coerceAtLeast(1)
                                            liveNormY = ((pixelY - minY) / span.toFloat()).coerceIn(0f, 1f)
                                        }
                                    },
                                    onDragEnd = {
                                        isDraggingRail = false
                                        LocalCustomEdgeTabsStore.setNormalizedY(context, liveNormY)
                                    },
                                    onDragCancel = { isDraggingRail = false }
                                )
                            }
                            .testTag("${testTagPrefix}_edge_rail_collapsed_pill")
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = if (isLeft) Icons.AutoMirrored.Filled.KeyboardArrowRight else Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                contentDescription = "Expand Edge Rail",
                                tint = EdgeRailCyanAccent,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Rail (${config.tabs.size})",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = Color(0xFFE2E8F0)
                            )
                        }
                    }
                } else {
                    Surface(
                        shape = railShape,
                        color = EdgeRailObsidianBg.copy(alpha = 0.95f),
                        border = BorderStroke(1.dp, EdgeRailCyanAccent.copy(alpha = 0.50f)),
                        tonalElevation = 8.dp,
                        shadowElevation = 6.dp,
                        modifier = Modifier
                            .widthIn(min = 56.dp, max = 92.dp)
                            .heightIn(max = maxExpandedHeightDp)
                            .testTag("${testTagPrefix}_edge_rail_expanded")
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            // Drag + Dock Side + Collapse Strip
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .pointerInput(containerHeightPx, safeTabHeightPx) {
                                        var pixelY = offsetYPx.toFloat()
                                        detectVerticalDragGestures(
                                            onDragStart = {
                                                isDraggingRail = true
                                                pixelY = offsetYPx.toFloat()
                                            },
                                            onVerticalDrag = { change, dragAmount ->
                                                change.consume()
                                                if (dragAmount.isFinite()) {
                                                    pixelY += dragAmount
                                                    val span = (maxY - minY).coerceAtLeast(1)
                                                    liveNormY = ((pixelY - minY) / span.toFloat()).coerceIn(0f, 1f)
                                                }
                                            },
                                            onDragEnd = {
                                                isDraggingRail = false
                                                LocalCustomEdgeTabsStore.setNormalizedY(context, liveNormY)
                                            },
                                            onDragCancel = { isDraggingRail = false }
                                        )
                                    },
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(
                                    onClick = { LocalCustomEdgeTabsStore.toggleDockSide(context) },
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("${testTagPrefix}_edge_rail_swap_side_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.SwapHoriz,
                                        contentDescription = if (isLeft) "Dock Rail to Right" else "Dock Rail to Left",
                                        tint = EdgeRailCyanAccent,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }

                            HorizontalDivider(color = EdgeRailCyanAccent.copy(alpha = 0.2f))

                            Column(
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .verticalScroll(rememberScrollState()),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                config.tabs.sortedBy { it.orderIndex }.forEach { tab ->
                                    val badgeSuffix = when (tab.actionType) {
                                        EdgeTabActionType.NEXUS -> if (pendingSyncCount > 0) " ($pendingSyncCount)" else ""
                                        EdgeTabActionType.PINNED_TURNS -> if (pinnedTurnsCount > 0) " ($pinnedTurnsCount)" else ""
                                        EdgeTabActionType.CATEGORIES -> if (!activeCategoryLabel.equals("All", true)) " · ${activeCategoryLabel.take(4)}" else ""
                                        else -> ""
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = Color(0xFF141B29),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable {
                                                HapticFeedbackManager.triggerUiGestureTick(
                                                    context = context,
                                                    constantKind = HapticConstantKind.CLOCK_TICK,
                                                    triggerLabel = "Edge Tab ${tab.label}",
                                                    view = view
                                                )
                                                onTriggerTabAction(tab)
                                            }
                                            .testTag("${testTagPrefix}_edge_tab_${tab.id}")
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.Center
                                        ) {
                                            Icon(
                                                imageVector = iconForEdgeTabAction(tab.actionType),
                                                contentDescription = tab.label,
                                                tint = EdgeRailCyanAccent,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(modifier = Modifier.height(2.dp))
                                            Text(
                                                text = "${tab.label}$badgeSuffix",
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontSize = 9.5.sp,
                                                    fontWeight = FontWeight.Medium
                                                ),
                                                color = Color(0xFFE2E8F0),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }

                            HorizontalDivider(color = EdgeRailCyanAccent.copy(alpha = 0.2f))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(
                                    onClick = { showManagerSheet = true },
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("${testTagPrefix}_edge_rail_manage_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Add,
                                        contentDescription = "Manage Custom Edge Tabs",
                                        tint = EdgeRailCyanAccent,
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                            }

                            IconButton(
                                onClick = { LocalCustomEdgeTabsStore.setRailCollapsed(context, true) },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("${testTagPrefix}_edge_rail_collapse_button")
                            ) {
                                Icon(
                                    imageVector = if (isLeft) Icons.AutoMirrored.Filled.KeyboardArrowLeft else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = "Collapse Edge Rail",
                                    tint = Color(0xFF94A3B8),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showManagerSheet) {
        EdgeRailManagerSheet(
            config = config,
            onDismiss = { showManagerSheet = false }
        )
    }
}

private fun iconForEdgeTabAction(actionType: EdgeTabActionType): ImageVector = when (actionType) {
    EdgeTabActionType.NEXUS -> Icons.Default.AutoAwesome
    EdgeTabActionType.WORKBENCH -> Icons.Default.Workspaces
    EdgeTabActionType.CATEGORIES -> Icons.Default.Folder
    EdgeTabActionType.IN_APP_BROWSER -> Icons.Default.Public
    EdgeTabActionType.BOOKMARKS -> Icons.Default.Bookmark
    EdgeTabActionType.PINNED_TURNS -> Icons.Default.PushPin
    EdgeTabActionType.VOICE_DIAGNOSTICS -> Icons.Default.GraphicEq
    EdgeTabActionType.URL -> Icons.Default.Language
    EdgeTabActionType.PROMPT -> Icons.Default.Tune
    EdgeTabActionType.CHAT_ROUTE -> Icons.Default.AutoAwesome
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EdgeRailManagerSheet(
    config: EdgeRailConfig,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var newTabLabel by remember { mutableStateOf("") }
    var newTabAction by remember { mutableStateOf(EdgeTabActionType.URL) }
    var newTabTarget by remember { mutableStateOf("") }
    var addError by remember { mutableStateOf<String?>(null) }
    var renamingTab by remember { mutableStateOf<CustomEdgeTabItem?>(null) }
    var renameDraft by remember { mutableStateOf("") }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.testTag("edge_rail_manager_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Dockable Edge Tab Rail",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "Saved atomically on-device in custom_edge_tabs.json",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Close Edge Rail Manager")
                }
            }

            // Dock Left / Right Selector
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = config.dockSide == EdgeDockSide.LEFT,
                    onClick = { LocalCustomEdgeTabsStore.setDockSide(context, EdgeDockSide.LEFT) },
                    label = { Text("Dock Left") },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("edge_rail_dock_left_chip")
                )
                FilterChip(
                    selected = config.dockSide == EdgeDockSide.RIGHT,
                    onClick = { LocalCustomEdgeTabsStore.setDockSide(context, EdgeDockSide.RIGHT) },
                    label = { Text("Dock Right") },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("edge_rail_dock_right_chip")
                )
            }

            HorizontalDivider()

            // Add Custom Edge Tab Form
            Text(
                text = "Add Custom Edge Tab",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    EdgeTabActionType.URL to "Web URL",
                    EdgeTabActionType.PROMPT to "Prompt",
                    EdgeTabActionType.BOOKMARKS to "Bookmarks",
                    EdgeTabActionType.VOICE_DIAGNOSTICS to "Voice HUD"
                ).forEach { (type, title) ->
                    FilterChip(
                        selected = newTabAction == type,
                        onClick = {
                            newTabAction = type
                            addError = null
                        },
                        label = { Text(title, maxLines = 1) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("edge_rail_add_type_${type.name.lowercase()}")
                    )
                }
            }

            OutlinedTextField(
                value = newTabLabel,
                onValueChange = {
                    newTabLabel = it
                    addError = null
                },
                label = { Text("Tab Label (e.g., Docs, Daily Prompt)") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("edge_rail_new_label_input")
            )

            if (newTabAction == EdgeTabActionType.URL || newTabAction == EdgeTabActionType.PROMPT) {
                OutlinedTextField(
                    value = newTabTarget,
                    onValueChange = {
                        newTabTarget = it
                        addError = null
                    },
                    label = {
                        Text(
                            if (newTabAction == EdgeTabActionType.URL) {
                                "HTTPS / HTTP URL (e.g., https://developer.android.com)"
                            } else {
                                "Prompt text to insert into composer"
                            }
                        )
                    },
                    singleLine = newTabAction == EdgeTabActionType.URL,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("edge_rail_new_target_input")
                )
            }

            if (addError != null) {
                Text(
                    text = addError!!,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Button(
                onClick = {
                    if (newTabAction == EdgeTabActionType.URL &&
                        InAppBrowserLauncher.normalizeHttpUrlOrNull(newTabTarget) == null
                    ) {
                        addError = "Enter a valid http:// or https:// URL."
                        return@Button
                    }
                    if (newTabAction == EdgeTabActionType.PROMPT && newTabTarget.isBlank()) {
                        addError = "Enter prompt text to insert when tapped."
                        return@Button
                    }
                    LocalCustomEdgeTabsStore.addCustomTab(
                        context = context,
                        label = newTabLabel,
                        actionType = newTabAction,
                        targetValue = newTabTarget
                    )
                    newTabLabel = ""
                    newTabTarget = ""
                    addError = null
                },
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("edge_rail_add_confirm_button")
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Add to Edge Rail")
            }

            HorizontalDivider()

            Text(
                text = "Reorder, Rename or Remove Tabs (${config.tabs.size})",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
            )

            val sortedTabs = remember(config.tabs) { config.tabs.sortedBy { it.orderIndex } }
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 260.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                itemsIndexed(sortedTabs, key = { _, item -> item.id }) { index, tab ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.DragIndicator,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = tab.label,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (tab.targetValue.isNotBlank()) {
                                        "${tab.actionType.defaultLabel}: ${tab.targetValue}"
                                    } else {
                                        tab.actionType.defaultLabel + if (tab.isBuiltIn) " (Core)" else ""
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            IconButton(
                                onClick = { LocalCustomEdgeTabsStore.moveTab(context, tab.id, -1) },
                                enabled = index > 0,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("edge_rail_move_up_${tab.id}")
                            ) {
                                Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Move Up")
                            }
                            IconButton(
                                onClick = { LocalCustomEdgeTabsStore.moveTab(context, tab.id, 1) },
                                enabled = index < sortedTabs.lastIndex,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("edge_rail_move_down_${tab.id}")
                            ) {
                                Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Move Down")
                            }
                            IconButton(
                                onClick = {
                                    renamingTab = tab
                                    renameDraft = tab.label
                                },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("edge_rail_rename_${tab.id}")
                            ) {
                                Icon(Icons.Default.Edit, contentDescription = "Rename Tab")
                            }
                            if (!tab.isBuiltIn) {
                                IconButton(
                                    onClick = { LocalCustomEdgeTabsStore.removeTab(context, tab.id) },
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("edge_rail_remove_${tab.id}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Delete,
                                        contentDescription = "Remove Custom Tab",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    renamingTab?.let { tab ->
        AlertDialog(
            onDismissRequest = { renamingTab = null },
            title = { Text("Rename Edge Tab") },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    label = { Text("Tab Label") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                OutlinedButton(
                    onClick = {
                        LocalCustomEdgeTabsStore.renameTab(context, tab.id, renameDraft)
                        renamingTab = null
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { renamingTab = null },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}
