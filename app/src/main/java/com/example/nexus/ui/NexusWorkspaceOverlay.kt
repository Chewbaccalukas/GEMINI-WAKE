package com.example.nexus.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Workspaces
import androidx.compose.material3.Badge
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.studio.clipboard.VideoSnippetClipboardPanel
import com.example.studio.conflict.DocumentConflictCombineSheet
import com.example.studio.conflict.DuplicateFileConflictDialog
import com.example.util.AppSettingsManager
import com.example.voice.SpeechRecognitionCoordinator
import kotlin.math.roundToInt

/**
 * Floating Nexus Workspace Suite Overlay for Samsung Galaxy Note 20 5G (`SM-N981U`).
 *
 * Supports compact & hideable postures:
 * 1. Hidden Sliver (`isTabVisible == false`): Ultra-thin upper-right edge restore handle (`>= 48.dp` hit target).
 * 2. [NexusOverlayPosture.MINIMIZED_PILL]: Compact upper-right edge pill (default on cold launch).
 * 3. [NexusOverlayPosture.SWIPE_SHEET_COLLAPSED] / [NexusOverlayPosture.SWIPE_SHEET_HALF] /
 *    [NexusOverlayPosture.SWIPE_SHEET_FULL]: 3-detent swipe-up bottom sheet.
 * 4. [NexusOverlayPosture.FLOATING_WINDOW]: 2D S-Pen & touch draggable floating window clamped
 *    within `BoxWithConstraints` safe bounds.
 */
@Composable
fun NexusWorkspaceOverlay(
    nexusViewModel: NexusWorkspaceViewModel,
    speechCoordinator: SpeechRecognitionCoordinator?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val posture by nexusViewModel.posture.collectAsStateWithLifecycle()
    val isTabVisible by nexusViewModel.isTabVisible.collectAsStateWithLifecycle()
    val selectedTab by nexusViewModel.selectedTab.collectAsStateWithLifecycle()
    val pendingSyncCount by nexusViewModel.pendingSyncCount.collectAsStateWithLifecycle()
    val statusBanner by nexusViewModel.statusBanner.collectAsStateWithLifecycle()
    val workspaceFiles by nexusViewModel.workspaceFiles.collectAsStateWithLifecycle()
    val activeFileConflict by nexusViewModel.activeFileConflict.collectAsStateWithLifecycle()
    val isCombineSheetOpen by nexusViewModel.isDocumentCombineSheetOpen.collectAsStateWithLifecycle()
    val savedNormX by AppSettingsManager.nexusWindowNormX.collectAsStateWithLifecycle()
    val savedNormY by AppSettingsManager.nexusWindowNormY.collectAsStateWithLifecycle()

    var pendingCreateMime by remember { mutableStateOf("application/pdf") }

    val safOpenLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            nexusViewModel.importFromSafUri(uri)
        }
    }

    val safCreateLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
        if (uri != null) {
            nexusViewModel.completePendingSafExport(uri)
        }
    }

    val launchSafOpen: () -> Unit = {
        safOpenLauncher.launch(
            arrayOf(
                "text/*",
                "application/json",
                "application/pdf",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            )
        )
    }

    val launchSafCreate: (String, String) -> Unit = { mime, suggestedName ->
        pendingCreateMime = mime
        safCreateLauncher.launch(suggestedName)
    }

    if (isTabVisible && posture != NexusOverlayPosture.MINIMIZED_PILL) {
        BackHandler {
            nexusViewModel.setPosture(NexusOverlayPosture.MINIMIZED_PILL)
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        val density = LocalDensity.current
        val containerWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val containerHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)

        if (!isTabVisible) {
            NexusHiddenEdgeSliver(
                pendingSyncCount = pendingSyncCount,
                onRestore = { nexusViewModel.restoreTabFromSliver() },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 68.dp)
            )
            return@BoxWithConstraints
        }

        when (posture) {
            NexusOverlayPosture.MINIMIZED_PILL -> {
                FloatingMinimizedPill(
                    pendingSyncCount = pendingSyncCount,
                    onExpandSheet = { nexusViewModel.setPosture(NexusOverlayPosture.SWIPE_SHEET_HALF) },
                    onExpandFloatingWindow = { nexusViewModel.setPosture(NexusOverlayPosture.FLOATING_WINDOW) },
                    onHideToSliver = { nexusViewModel.hideTabToSliver() },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 64.dp, end = 2.dp)
                )
            }

            NexusOverlayPosture.SWIPE_SHEET_COLLAPSED,
            NexusOverlayPosture.SWIPE_SHEET_HALF,
            NexusOverlayPosture.SWIPE_SHEET_FULL -> {
                val targetHeight = when (posture) {
                    NexusOverlayPosture.SWIPE_SHEET_COLLAPSED -> 176.dp
                    NexusOverlayPosture.SWIPE_SHEET_HALF -> (maxHeight * 0.56f).coerceAtLeast(300.dp)
                    else -> (maxHeight * 0.90f).coerceAtLeast(400.dp)
                }
                var cumulativeDragY by remember(posture) { mutableFloatStateOf(0f) }

                Card(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(targetHeight)
                        .testTag("nexus_swipe_sheet_container"),
                    shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    elevation = CardDefaults.cardElevation(defaultElevation = 12.dp)
                ) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        NexusWorkspaceHeaderBar(
                            title = "Nexus Workspace",
                            posture = posture,
                            statusBanner = statusBanner,
                            onCycleSheetDetent = {
                                val next = when (posture) {
                                    NexusOverlayPosture.SWIPE_SHEET_COLLAPSED -> NexusOverlayPosture.SWIPE_SHEET_HALF
                                    NexusOverlayPosture.SWIPE_SHEET_HALF -> NexusOverlayPosture.SWIPE_SHEET_FULL
                                    else -> NexusOverlayPosture.SWIPE_SHEET_HALF
                                }
                                nexusViewModel.setPosture(next)
                            },
                            onSwitchToFloating = { nexusViewModel.setPosture(NexusOverlayPosture.FLOATING_WINDOW) },
                            onMinimizeToPill = { nexusViewModel.setPosture(NexusOverlayPosture.MINIMIZED_PILL) },
                            onHideToSliver = {
                                nexusViewModel.setPosture(NexusOverlayPosture.MINIMIZED_PILL)
                                nexusViewModel.hideTabToSliver()
                            },
                            modifier = Modifier.pointerInput(posture) {
                                detectVerticalDragGestures(
                                    onVerticalDrag = { _, dragAmount ->
                                        cumulativeDragY += dragAmount
                                    },
                                    onDragEnd = {
                                        when {
                                            cumulativeDragY < -90f -> {
                                                val expanded = if (posture == NexusOverlayPosture.SWIPE_SHEET_COLLAPSED) {
                                                    NexusOverlayPosture.SWIPE_SHEET_HALF
                                                } else {
                                                    NexusOverlayPosture.SWIPE_SHEET_FULL
                                                }
                                                nexusViewModel.setPosture(expanded)
                                            }
                                            cumulativeDragY > 90f -> {
                                                val collapsed = when (posture) {
                                                    NexusOverlayPosture.SWIPE_SHEET_FULL -> NexusOverlayPosture.SWIPE_SHEET_HALF
                                                    NexusOverlayPosture.SWIPE_SHEET_HALF -> NexusOverlayPosture.SWIPE_SHEET_COLLAPSED
                                                    else -> NexusOverlayPosture.MINIMIZED_PILL
                                                }
                                                nexusViewModel.setPosture(collapsed)
                                            }
                                        }
                                        cumulativeDragY = 0f
                                    }
                                )
                            }
                        )

                        NexusWorkspaceBodyContent(
                            selectedTab = selectedTab,
                            onSelectTab = nexusViewModel::selectTab,
                            nexusViewModel = nexusViewModel,
                            speechCoordinator = speechCoordinator,
                            onLaunchSafOpen = launchSafOpen,
                            onLaunchSafCreateDocument = launchSafCreate,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            NexusOverlayPosture.FLOATING_WINDOW -> {
                val windowWidth = (maxWidth * 0.90f).coerceIn(280.dp, 520.dp)
                val windowHeight = (maxHeight * 0.64f).coerceIn(320.dp, 620.dp)
                val windowWidthPx = with(density) { windowWidth.toPx() }
                val windowHeightPx = with(density) { windowHeight.toPx() }
                val marginPx = with(density) { 8.dp.toPx() }
                val maxOffsetX = (containerWidthPx - windowWidthPx - marginPx).coerceAtLeast(marginPx)
                val maxOffsetY = (containerHeightPx - windowHeightPx - marginPx).coerceAtLeast(marginPx)

                var offsetX by remember {
                    mutableFloatStateOf((savedNormX * containerWidthPx).coerceIn(marginPx, maxOffsetX))
                }
                var offsetY by remember {
                    mutableFloatStateOf((savedNormY * containerHeightPx).coerceIn(marginPx, maxOffsetY))
                }

                Card(
                    modifier = Modifier
                        .offset {
                            IntOffset(
                                offsetX.coerceIn(marginPx, maxOffsetX).roundToInt(),
                                offsetY.coerceIn(marginPx, maxOffsetY).roundToInt()
                            )
                        }
                        .width(windowWidth)
                        .height(windowHeight)
                        .testTag("nexus_floating_window_container"),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
                    elevation = CardDefaults.cardElevation(defaultElevation = 16.dp)
                ) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        NexusWorkspaceHeaderBar(
                            title = "Nexus Deck",
                            posture = posture,
                            statusBanner = statusBanner,
                            onCycleSheetDetent = { nexusViewModel.setPosture(NexusOverlayPosture.SWIPE_SHEET_HALF) },
                            onSwitchToFloating = { nexusViewModel.setPosture(NexusOverlayPosture.SWIPE_SHEET_FULL) },
                            onMinimizeToPill = { nexusViewModel.setPosture(NexusOverlayPosture.MINIMIZED_PILL) },
                            onHideToSliver = {
                                nexusViewModel.setPosture(NexusOverlayPosture.MINIMIZED_PILL)
                                nexusViewModel.hideTabToSliver()
                            },
                            modifier = Modifier.pointerInput(maxOffsetX, maxOffsetY) {
                                detectDragGestures(
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        offsetX = (offsetX + dragAmount.x).coerceIn(marginPx, maxOffsetX)
                                        offsetY = (offsetY + dragAmount.y).coerceIn(marginPx, maxOffsetY)
                                    },
                                    onDragEnd = {
                                        AppSettingsManager.setNexusWindowNormalizedOffset(
                                            context = context,
                                            normX = offsetX / containerWidthPx,
                                            normY = offsetY / containerHeightPx
                                        )
                                    }
                                )
                            }
                        )

                        NexusWorkspaceBodyContent(
                            selectedTab = selectedTab,
                            onSelectTab = nexusViewModel::selectTab,
                            nexusViewModel = nexusViewModel,
                            speechCoordinator = speechCoordinator,
                            onLaunchSafOpen = launchSafOpen,
                            onLaunchSafCreateDocument = launchSafCreate,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }

    val currentConflict = activeFileConflict
    if (currentConflict != null) {
        val existingNames = remember(workspaceFiles) {
            workspaceFiles.map { it.name }
        }
        if (isCombineSheetOpen) {
            DocumentConflictCombineSheet(
                conflict = currentConflict,
                existingFileNames = existingNames,
                onRequestAiMerge = nexusViewModel::requestAiSmartMerge,
                onSaveCombinedFile = nexusViewModel::saveCombinedConflictDocument,
                onCancel = nexusViewModel::cancelCombineSheet
            )
        } else {
            DuplicateFileConflictDialog(
                conflict = currentConflict,
                existingFileNames = existingNames,
                onResolve = nexusViewModel::resolveFileConflict
            )
        }
    }
}

/**
 * Ultra-thin right-edge restore sliver rendered when the user hides the Nexus tab.
 * Maintains a full `48.dp x 52.dp` accessibility touch target aligned to the right edge while
 * visually rendering only a subtle `6.dp` translucent accent strip so it never crowds the chat view.
 */
@Composable
private fun NexusHiddenEdgeSliver(
    pendingSyncCount: Int,
    onRestore: () -> Unit,
    modifier: Modifier = Modifier
) {
    val restoreDesc = stringResource(R.string.nexus_restore_sliver_desc)
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 52.dp)
            .minimumInteractiveComponentSize()
            .semantics {
                contentDescription = restoreDesc
                role = Role.Button
            }
            .clickable(onClickLabel = restoreDesc, onClick = onRestore)
            .testTag("nexus_hidden_restore_sliver"),
        contentAlignment = Alignment.CenterEnd
    ) {
        Box(
            modifier = Modifier
                .width(6.dp)
                .height(42.dp)
                .clip(RoundedCornerShape(topStart = 6.dp, bottomStart = 6.dp))
                .background(
                    if (pendingSyncCount > 0) {
                        MaterialTheme.colorScheme.tertiary.copy(alpha = 0.72f)
                    } else {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                    }
                )
        )
    }
}

/**
 * Compact upper-right Nexus pill with reduced footprint and one-tap Hide-to-Sliver action.
 */
@Composable
private fun FloatingMinimizedPill(
    pendingSyncCount: Int,
    onExpandSheet: () -> Unit,
    onExpandFloatingWindow: () -> Unit,
    onHideToSliver: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hideDesc = stringResource(R.string.nexus_hide_tab_desc)
    AnimatedContent(
        targetState = pendingSyncCount,
        transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(150)) },
        label = "nexus_compact_pill_anim",
        modifier = modifier
    ) { syncCount ->
        Surface(
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .testTag("nexus_minimized_pill_container"),
            shape = RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp, topEnd = 8.dp, bottomEnd = 8.dp),
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.92f),
            tonalElevation = 6.dp,
            shadowElevation = 4.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f))
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(0.dp)
            ) {
                Row(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 54.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .semantics {
                            contentDescription = "Open Nexus Workspace"
                            role = Role.Button
                        }
                        .clickable(onClickLabel = "Open Nexus Workspace", onClick = onExpandSheet)
                        .padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 4.dp)
                        .testTag("nexus_minimized_pill"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Workspaces,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = "Nexus",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1
                    )
                    if (syncCount > 0) {
                        Badge(containerColor = MaterialTheme.colorScheme.tertiary) {
                            Text(syncCount.toString(), fontSize = 10.sp)
                        }
                    }
                }
                IconButton(
                    onClick = onHideToSliver,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .size(48.dp)
                        .testTag("nexus_hide_to_sliver_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = hideDesc,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun NexusWorkspaceHeaderBar(
    title: String,
    posture: NexusOverlayPosture,
    statusBanner: String?,
    onCycleSheetDetent: () -> Unit,
    onSwitchToFloating: () -> Unit,
    onMinimizeToPill: () -> Unit,
    onHideToSliver: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hideDesc = stringResource(R.string.nexus_hide_tab_desc)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f))
            .padding(horizontal = 10.dp, vertical = 2.dp)
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .width(34.dp)
                .height(3.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.outline)
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!statusBanner.isNullOrBlank()) {
                    Text(
                        text = statusBanner,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                com.example.ui.components.TopBarClockTrackerDrawerButton(
                    testTag = "nexus_header_clock_tracker_drawer_button"
                )
                IconButton(
                    onClick = onCycleSheetDetent,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("nexus_cycle_detent_button")
                ) {
                    Icon(
                        imageVector = if (posture == NexusOverlayPosture.SWIPE_SHEET_FULL) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
                        contentDescription = "Cycle sheet height",
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = onSwitchToFloating,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("nexus_toggle_floating_mode_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = "Toggle Floating Window mode",
                        modifier = Modifier.size(16.dp)
                    )
                }
                IconButton(
                    onClick = onHideToSliver,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("nexus_header_hide_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.VisibilityOff,
                        contentDescription = hideDesc,
                        modifier = Modifier.size(17.dp)
                    )
                }
                IconButton(
                    onClick = onMinimizeToPill,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("nexus_minimize_to_pill_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Minimize to Edge Pill",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun NexusWorkspaceBodyContent(
    selectedTab: NexusWorkspaceTab,
    onSelectTab: (NexusWorkspaceTab) -> Unit,
    nexusViewModel: NexusWorkspaceViewModel,
    speechCoordinator: SpeechRecognitionCoordinator?,
    onLaunchSafOpen: () -> Unit,
    onLaunchSafCreateDocument: (String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = selectedTab.ordinal) {
            NexusWorkspaceTab.entries.forEach { tab ->
                Tab(
                    selected = selectedTab == tab,
                    onClick = { onSelectTab(tab) },
                    text = {
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 11.sp,
                                fontWeight = if (selectedTab == tab) FontWeight.Bold else FontWeight.Medium
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("nexus_tab_${tab.name.lowercase()}")
                )
            }
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (selectedTab) {
                NexusWorkspaceTab.FILES -> NexusFilesEditorTabContent(
                    nexusViewModel = nexusViewModel,
                    speechCoordinator = speechCoordinator,
                    onLaunchSafOpen = onLaunchSafOpen,
                    onLaunchSafCreateDocument = onLaunchSafCreateDocument
                )
                NexusWorkspaceTab.CONVERTER -> NexusConverterTabContent(
                    nexusViewModel = nexusViewModel
                )
                NexusWorkspaceTab.CLIPS -> VideoSnippetClipboardPanel(
                    clipboard = nexusViewModel.activeVideoClipboard,
                    onStatusMessage = nexusViewModel::postStatus
                )
                NexusWorkspaceTab.TASKS_VAULT -> NexusTasksAndVaultTabContent(
                    nexusViewModel = nexusViewModel,
                    speechCoordinator = speechCoordinator
                )
                NexusWorkspaceTab.SYNC_DIAGNOSTICS -> NexusSyncAndDiagnosticsTabContent(
                    nexusViewModel = nexusViewModel,
                    onLaunchSafCreateDocument = onLaunchSafCreateDocument
                )
            }
        }
    }
}

/**
 * Rendered on launch ONLY when the user has explicitly opted into `requireStartupLock` in Settings.
 */
@Composable
fun OptionalStartupVaultLockScreen(
    onUnlocked: () -> Unit
) {
    var codeInput by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(24.dp)
            .testTag("optional_startup_lock_screen"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            VaultUnlockControlsCard(
                pinCodeInput = codeInput,
                onPinCodeChange = {
                    codeInput = it
                    errorMsg = null
                },
                onUnlocked = onUnlocked,
                onError = { err -> errorMsg = err }
            )
            if (!errorMsg.isNullOrBlank()) {
                Text(
                    text = errorMsg.orEmpty(),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}
