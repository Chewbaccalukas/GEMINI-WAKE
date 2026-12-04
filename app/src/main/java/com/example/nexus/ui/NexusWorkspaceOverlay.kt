package com.example.nexus.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Workspaces
import androidx.compose.material3.Badge
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.studio.clipboard.VideoSnippetClipboardPanel
import com.example.studio.conflict.DocumentConflictCombineSheet
import com.example.studio.conflict.DuplicateFileConflictDialog
import com.example.ui.MainViewModel
import com.example.ui.prefillDraftFromPdfWorkbench
import com.example.ui.stageAttachmentFromPdfWorkbench
import com.example.ui.auth.GoogleAuthManager
import com.example.ui.components.showAudioGatedSnackbar
import com.example.util.AppSettingsManager
import com.example.voice.SpeechRecognitionCoordinator
import com.google.android.gms.auth.api.identity.Identity
import kotlinx.coroutines.launch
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
    modifier: Modifier = Modifier,
    mainViewModel: MainViewModel? = null,
    activeChatSessionOverride: ChatSession? = null,
    activeChatMessagesOverride: List<ChatMessage> = emptyList(),
    onShareIntentOverride: ((Intent) -> Unit)? = null,
    renderCollapsedEdgePill: Boolean = true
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
    val isChatExportDialogOpen by nexusViewModel.isChatExportDialogOpen.collectAsStateWithLifecycle()
    val selectedChatExportFormat by nexusViewModel.selectedChatExportFormat.collectAsStateWithLifecycle()
    val isChatExportInProgress by nexusViewModel.isChatExportInProgress.collectAsStateWithLifecycle()
    val isPdfGenerationInProgress by nexusViewModel.isPdfGenerationInProgress.collectAsStateWithLifecycle()
    val pdfExportProgressLabel by nexusViewModel.pdfExportProgressLabel.collectAsStateWithLifecycle()
    val exportProgressFraction by nexusViewModel.exportProgressFraction.collectAsStateWithLifecycle()
    val recentExports by nexusViewModel.recentExports.collectAsStateWithLifecycle()
    val selectedRecentExportIds by nexusViewModel.selectedRecentExportIds.collectAsStateWithLifecycle()
    val pdfPreviewSession by nexusViewModel.pdfPreviewSession.collectAsStateWithLifecycle()
    val selectedPdfFontStyle by nexusViewModel.selectedPdfFontStyle.collectAsStateWithLifecycle()
    val autoUploadToDriveEnabled by nexusViewModel.autoUploadToDriveEnabled.collectAsStateWithLifecycle()
    val isDriveAutoUploading by nexusViewModel.isDriveAutoUploading.collectAsStateWithLifecycle()
    val lastDriveBackupStatus by nexusViewModel.lastDriveBackupStatus.collectAsStateWithLifecycle()
    val exportSuccessEvent by nexusViewModel.exportSuccessEvent.collectAsStateWithLifecycle()
    val headerExportSuccessActive by nexusViewModel.headerExportSuccessActive.collectAsStateWithLifecycle()
    val safExportFailureEvent by nexusViewModel.safExportFailureEvent.collectAsStateWithLifecycle()
    val safSnackbarHostState = remember { SnackbarHostState() }
    val workspaceAccessToken by GoogleAuthManager.workspaceAccessToken.collectAsStateWithLifecycle()
    val isDriveAuthorized = !workspaceAccessToken.isNullOrBlank()
    val exportAuthorName = remember(isChatExportDialogOpen) { nexusViewModel.resolveExportAuthor() }
    val coroutineScope = rememberCoroutineScope()
    val savedNormX by AppSettingsManager.nexusWindowNormX.collectAsStateWithLifecycle()
    val savedNormY by AppSettingsManager.nexusWindowNormY.collectAsStateWithLifecycle()
    val activeAcousticVault by com.example.profile.AcousticProfileVaultManager.activeVault.collectAsStateWithLifecycle()

    val driveConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        coroutineScope.launch {
            val authResult = runCatching {
                Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(result.data)
            }.getOrNull()
            val token = authResult?.accessToken?.takeIf { it.isNotBlank() }
                ?: GoogleAuthManager.requestDriveFileAuthorization(context)?.accessToken
            if (!token.isNullOrBlank()) {
                GoogleAuthManager.setWorkspaceAccessToken(token)
                nexusViewModel.postStatus("Google Drive Gemi backup authorized")
            }
        }
    }

    val vmCurrentChat by (mainViewModel?.currentChat?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf<ChatSession?>(null) })
    val vmAllChats by (mainViewModel?.allChats?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf<List<ChatSession>>(emptyList()) })
    val vmCurrentMessages by (mainViewModel?.allMessages?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf<List<ChatMessage>>(emptyList()) })

    val fallbackChat = remember(vmCurrentChat, vmAllChats) {
        if (vmCurrentChat != null) null else vmAllChats.firstOrNull { !it.isDeleted }
    }
    var fallbackChatMessages by remember(fallbackChat?.id) { mutableStateOf<List<ChatMessage>>(emptyList()) }
    LaunchedEffect(mainViewModel, fallbackChat?.id, isChatExportDialogOpen) {
        val targetFallbackId = fallbackChat?.id
        if (mainViewModel != null && vmCurrentChat == null && targetFallbackId != null && targetFallbackId > 0L) {
            fallbackChatMessages = runCatching {
                mainViewModel.messageRepository.getMessagesForChatSync(targetFallbackId)
            }.getOrDefault(emptyList())
        } else {
            fallbackChatMessages = emptyList()
        }
    }

    val resolvedExportChat = when {
        mainViewModel != null -> vmCurrentChat ?: fallbackChat
        else -> activeChatSessionOverride
    }
    val resolvedExportMessages = when {
        mainViewModel != null -> if (vmCurrentChat != null) vmCurrentMessages else fallbackChatMessages
        else -> activeChatMessagesOverride
    }
    val isUsingFallbackChat = mainViewModel != null && vmCurrentChat == null && fallbackChat != null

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
        } else {
            nexusViewModel.cancelPendingSafExport()
        }
    }

    val safCreatePdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        if (uri != null) {
            nexusViewModel.completePendingSafExport(uri)
        } else {
            nexusViewModel.cancelPendingSafExport()
        }
    }

    val safCreateTxtLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) {
            nexusViewModel.completePendingSafExport(uri)
        } else {
            nexusViewModel.cancelPendingSafExport()
        }
    }

    val safCreateZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) {
            nexusViewModel.completePendingSafExport(uri)
        } else {
            nexusViewModel.cancelPendingSafExport()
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
        runCatching {
            when (mime.lowercase()) {
                "application/pdf" -> safCreatePdfLauncher.launch(suggestedName)
                "text/plain" -> safCreateTxtLauncher.launch(suggestedName)
                "application/zip" -> safCreateZipLauncher.launch(suggestedName)
                else -> safCreateLauncher.launch(suggestedName)
            }
        }.onFailure {
            nexusViewModel.reportSafExportFailure(
                message = context.getString(R.string.nexus_saf_export_failed_picker),
                canRetry = true
            )
        }
    }

    LaunchedEffect(safExportFailureEvent?.eventId) {
        val failure = safExportFailureEvent ?: return@LaunchedEffect
        val retryLabel = if (failure.canRetry) {
            context.getString(R.string.nexus_saf_export_failed_retry)
        } else {
            null
        }
        val result = safSnackbarHostState.showAudioGatedSnackbar(
            context = context,
            message = failure.message,
            actionLabel = retryLabel,
            withDismissAction = true,
            duration = if (failure.canRetry) SnackbarDuration.Long else SnackbarDuration.Short,
            category = "NEXUS_SAF_EXPORT_FAILURE"
        )
        nexusViewModel.dismissSafExportFailure()
        if (result == SnackbarResult.ActionPerformed && failure.canRetry) {
            when (failure.retryTarget) {
                SafExportRetryTarget.DIRECT_CHAT_SAF -> {
                    nexusViewModel.exportCurrentChatDirectToSaf(
                        chat = resolvedExportChat,
                        messages = resolvedExportMessages,
                        onReady = launchSafCreate
                    )
                }
                SafExportRetryTarget.DIALOG_CHAT_SAF -> {
                    nexusViewModel.stageChatSessionExportForSaf(
                        chat = resolvedExportChat,
                        messages = resolvedExportMessages,
                        format = selectedChatExportFormat,
                        onReady = launchSafCreate
                    )
                }
                SafExportRetryTarget.NONE -> Unit
            }
        }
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
        if (maxWidth < 48.dp || maxHeight < 48.dp) {
            return@BoxWithConstraints
        }
        val density = LocalDensity.current
        val containerWidthPx = with(density) { maxWidth.toPx() }.takeIf { it.isFinite() && it >= 1f } ?: 1f
        val containerHeightPx = with(density) { maxHeight.toPx() }.takeIf { it.isFinite() && it >= 1f } ?: 1f

        val view = androidx.compose.ui.platform.LocalView.current
        val persistedNexusNormY by AppSettingsManager.nexusEdgeTabNormY.collectAsStateWithLifecycle()
        val persistedCategoriesNormY by AppSettingsManager.categoriesEdgeTabNormY.collectAsStateWithLifecycle()
        var liveNexusNormY by remember(persistedNexusNormY) { mutableFloatStateOf(persistedNexusNormY) }
        var isDraggingNexusTab by remember { mutableStateOf(false) }

        val usableContainerHeightPx = containerHeightPx.toInt().coerceAtLeast(160)
        val topSafeMarginPx = with(density) { 64.dp.roundToPx() }
        val bottomSafeMarginPx = with(density) { 64.dp.roundToPx() }
        val nexusPillHeightPx = with(density) { 50.dp.roundToPx() }
        val categoriesPillHeightPx = with(density) { 50.dp.roundToPx() }
        val minGapPx = with(density) { 12.dp.roundToPx() }

        val resolvedEdgeTabs = com.example.ui.components.RightEdgeDraggableTabsResolver.resolveVerticalOffsetsPx(
            containerHeightPx = usableContainerHeightPx,
            nexusTabHeightPx = nexusPillHeightPx,
            categoriesTabHeightPx = categoriesPillHeightPx,
            nexusNormY = if (isDraggingNexusTab) liveNexusNormY else persistedNexusNormY,
            categoriesNormY = persistedCategoriesNormY,
            topSafeMarginPx = topSafeMarginPx,
            bottomSafeMarginPx = bottomSafeMarginPx,
            minSeparationGapPx = minGapPx,
            isNexusVisible = true,
            isCategoriesVisible = true,
            activeDraggedTab = if (isDraggingNexusTab) com.example.ui.components.RightEdgeTabId.NEXUS else null
        )

        val handleResetNexusEdgeY = {
            com.example.haptics.HapticFeedbackManager.triggerUiGestureTick(
                context = context,
                constantKind = com.example.haptics.HapticConstantKind.CONFIRM,
                triggerLabel = "Reset Nexus Edge Tab Y",
                view = view
            )
            AppSettingsManager.resetNexusEdgeTabNormY(context)
            liveNexusNormY = AppSettingsManager.DEFAULT_NEXUS_EDGE_TAB_NORM_Y
        }

        val handleNexusVerticalDrag: (Float) -> Unit = { dragDeltaPx ->
            if (dragDeltaPx.isFinite()) {
                val nextPx = resolvedEdgeTabs.nexusOffsetYPx.toFloat() + dragDeltaPx
                val candidateNorm = com.example.ui.components.RightEdgeDraggableTabsResolver.pixelYToNormalized(
                    pixelY = nextPx,
                    containerHeightPx = usableContainerHeightPx,
                    tabHeightPx = nexusPillHeightPx,
                    topSafeMarginPx = topSafeMarginPx,
                    bottomSafeMarginPx = bottomSafeMarginPx
                )
                liveNexusNormY = candidateNorm
                val stepLayout = com.example.ui.components.RightEdgeDraggableTabsResolver.resolveVerticalOffsetsPx(
                    containerHeightPx = usableContainerHeightPx,
                    nexusTabHeightPx = nexusPillHeightPx,
                    categoriesTabHeightPx = categoriesPillHeightPx,
                    nexusNormY = candidateNorm,
                    categoriesNormY = AppSettingsManager.categoriesEdgeTabNormY.value,
                    topSafeMarginPx = topSafeMarginPx,
                    bottomSafeMarginPx = bottomSafeMarginPx,
                    minSeparationGapPx = minGapPx,
                    isNexusVisible = true,
                    isCategoriesVisible = true,
                    activeDraggedTab = com.example.ui.components.RightEdgeTabId.NEXUS
                )
                AppSettingsManager.setNexusEdgeTabNormY(context, stepLayout.nexusNormalizedY)
                if (kotlin.math.abs(stepLayout.categoriesNormalizedY - AppSettingsManager.categoriesEdgeTabNormY.value) > 0.002f) {
                    AppSettingsManager.setCategoriesEdgeTabNormY(context, stepLayout.categoriesNormalizedY)
                }
            }
        }

        if (!isTabVisible) {
            if (renderCollapsedEdgePill) {
                NexusHiddenEdgeSliver(
                    pendingSyncCount = pendingSyncCount,
                    onRestore = {
                        com.example.haptics.HapticFeedbackManager.triggerUiGestureTick(
                            context = context,
                            constantKind = com.example.haptics.HapticConstantKind.CLOCK_TICK,
                            triggerLabel = "Restore Nexus Edge Tab",
                            view = view
                        )
                        nexusViewModel.restoreTabFromSliver()
                    },
                    onDoubleTapReset = handleResetNexusEdgeY,
                    onDragStart = {
                        isDraggingNexusTab = true
                        com.example.haptics.HapticFeedbackManager.triggerUiGestureTick(
                            context = context,
                            constantKind = com.example.haptics.HapticConstantKind.GESTURE_START,
                            triggerLabel = "Drag Nexus Sliver",
                            view = view
                        )
                    },
                    onVerticalDragDelta = handleNexusVerticalDrag,
                    onDragEnd = { isDraggingNexusTab = false },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset { IntOffset(0, resolvedEdgeTabs.nexusOffsetYPx) }
                )
            }
        } else {
        when (posture) {
            NexusOverlayPosture.MINIMIZED_PILL -> {
                if (renderCollapsedEdgePill) {
                FloatingMinimizedPill(
                    pendingSyncCount = pendingSyncCount,
                    activeAcousticSlot = activeAcousticVault.activeSlot,
                    onExpandSheet = {
                        com.example.haptics.HapticFeedbackManager.triggerUiGestureTick(
                            context = context,
                            constantKind = com.example.haptics.HapticConstantKind.CLOCK_TICK,
                            triggerLabel = "Expand Nexus Edge Tab",
                            view = view
                        )
                        nexusViewModel.setPosture(NexusOverlayPosture.SWIPE_SHEET_HALF)
                    },
                    onExpandFloatingWindow = { nexusViewModel.setPosture(NexusOverlayPosture.FLOATING_WINDOW) },
                    onHideToSliver = {
                        com.example.haptics.HapticFeedbackManager.triggerUiGestureTick(
                            context = context,
                            constantKind = com.example.haptics.HapticConstantKind.CLOCK_TICK,
                            triggerLabel = "Hide Nexus Edge Tab",
                            view = view
                        )
                        nexusViewModel.hideTabToSliver()
                    },
                    onDoubleTapReset = handleResetNexusEdgeY,
                    onDragStart = {
                        isDraggingNexusTab = true
                        com.example.haptics.HapticFeedbackManager.triggerUiGestureTick(
                            context = context,
                            constantKind = com.example.haptics.HapticConstantKind.GESTURE_START,
                            triggerLabel = "Drag Nexus Edge Tab",
                            view = view
                        )
                    },
                    onVerticalDragDelta = handleNexusVerticalDrag,
                    onDragEnd = { isDraggingNexusTab = false },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset { IntOffset(0, resolvedEdgeTabs.nexusOffsetYPx) }
                        .padding(end = 2.dp)
                )
                }
            }

            NexusOverlayPosture.SWIPE_SHEET_COLLAPSED,
            NexusOverlayPosture.SWIPE_SHEET_HALF,
            NexusOverlayPosture.SWIPE_SHEET_FULL -> {
                val safeMaxSheetHeight = maxHeight.coerceAtLeast(48.dp)
                val targetHeight = when (posture) {
                    NexusOverlayPosture.SWIPE_SHEET_COLLAPSED -> 176.dp.coerceAtMost(safeMaxSheetHeight)
                    NexusOverlayPosture.SWIPE_SHEET_HALF ->
                        (maxHeight * 0.56f).coerceIn(160.dp.coerceAtMost(safeMaxSheetHeight), safeMaxSheetHeight)
                    else ->
                        (maxHeight * 0.90f).coerceIn(200.dp.coerceAtMost(safeMaxSheetHeight), safeMaxSheetHeight)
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
                            activeAcousticSlot = activeAcousticVault.activeSlot,
                            selectedExportFormat = selectedChatExportFormat,
                            isExportInProgress = isChatExportInProgress || isPdfGenerationInProgress,
                            exportProgressFraction = exportProgressFraction,
                            isExportSuccessActive = headerExportSuccessActive,
                            onToggleExportFormat = nexusViewModel::toggleChatExportFormat,
                            onDirectSafExport = {
                                nexusViewModel.exportCurrentChatDirectToSaf(
                                    chat = resolvedExportChat,
                                    messages = resolvedExportMessages,
                                    onReady = launchSafCreate
                                )
                            },
                            onCycleSheetDetent = {
                                val next = when (posture) {
                                    NexusOverlayPosture.SWIPE_SHEET_COLLAPSED -> NexusOverlayPosture.SWIPE_SHEET_HALF
                                    NexusOverlayPosture.SWIPE_SHEET_HALF -> NexusOverlayPosture.SWIPE_SHEET_FULL
                                    else -> NexusOverlayPosture.SWIPE_SHEET_HALF
                                }
                                nexusViewModel.setPosture(next)
                            },
                            onOpenChatExport = { nexusViewModel.openChatExportDialog() },
                            onSwitchToFloating = { nexusViewModel.setPosture(NexusOverlayPosture.FLOATING_WINDOW) },
                            onMinimizeToPill = { nexusViewModel.setPosture(NexusOverlayPosture.MINIMIZED_PILL) },
                            onHideToSliver = {
                                nexusViewModel.setPosture(NexusOverlayPosture.MINIMIZED_PILL)
                                nexusViewModel.hideTabToSliver()
                            },
                            modifier = Modifier.pointerInput(posture) {
                                detectVerticalDragGestures(
                                    onVerticalDrag = { _, dragAmount ->
                                        if (dragAmount.isFinite()) {
                                            cumulativeDragY += dragAmount
                                        }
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

                        NexusWorkspacePdfProgressBanner(
                            visible = isPdfGenerationInProgress,
                            label = pdfExportProgressLabel
                        )

                        val nexusEnvelope by com.example.profile.HardwareProfileOptimizerAndSyncManager.activeEnvelope.collectAsStateWithLifecycle()
                        val nexusCleanMode by (mainViewModel?.cleanMainScreenModeEnabled?.collectAsStateWithLifecycle()
                            ?: remember { mutableStateOf(false) })
                        var isNexusSPenDockExpanded by remember { mutableStateOf(false) }

                        com.example.ui.components.CollapsibleSPenQuickActionsDockBar(
                            enabled = nexusEnvelope.activeParameters.enableSPenQuickActions ||
                                nexusEnvelope.hardwareKey == com.example.profile.HardwareTargetKey.SAMSUNG_SM_N981U,
                            expanded = isNexusSPenDockExpanded,
                            onExpandedChange = { isNexusSPenDockExpanded = it },
                            onStylusDictate = {
                                nexusViewModel.postStatus("S-Pen Stylus Dictation ready in Nexus")
                            },
                            onClipToNexus = {
                                nexusViewModel.selectTab(NexusWorkspaceTab.CLIPS)
                                nexusViewModel.postStatus("S-Pen Clips opened in Nexus")
                            },
                            onStylusBargeIn = {
                                nexusViewModel.postStatus("S-Pen Stylus Barge-In triggered")
                            },
                            onInsertQuickStamp = {
                                val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
                                nexusViewModel.postStatus("S-Pen Quick Stamp [$stamp] logged")
                            },
                            cleanMainScreenModeEnabled = nexusCleanMode,
                            clearEdgeRailAndFloatingInput = false,
                            applyImePadding = false,
                            tagPrefix = "nexus"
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
                val maxAllowedWidth = (maxWidth - 16.dp).coerceAtLeast(48.dp).coerceAtMost(560.dp)
                val minAllowedWidth = 280.dp.coerceAtMost(maxAllowedWidth)
                val maxAllowedHeight = (maxHeight - 16.dp).coerceAtLeast(48.dp).coerceAtMost(640.dp)
                val minAllowedHeight = 320.dp.coerceAtMost(maxAllowedHeight)
                val windowWidth = (maxWidth * 0.90f).coerceIn(minAllowedWidth, maxAllowedWidth)
                val windowHeight = (maxHeight * 0.64f).coerceIn(minAllowedHeight, maxAllowedHeight)
                val windowWidthPx = with(density) { windowWidth.toPx() }.takeIf { it.isFinite() } ?: containerWidthPx
                val windowHeightPx = with(density) { windowHeight.toPx() }.takeIf { it.isFinite() } ?: containerHeightPx
                val marginPx = with(density) { 8.dp.toPx() }.coerceAtMost((containerWidthPx * 0.25f).coerceAtLeast(0f))
                val maxOffsetX = (containerWidthPx - windowWidthPx - marginPx).coerceAtLeast(marginPx)
                val maxOffsetY = (containerHeightPx - windowHeightPx - marginPx).coerceAtLeast(marginPx)
                val safeNormX = savedNormX.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0.05f
                val safeNormY = savedNormY.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0.12f

                var offsetX by remember(maxOffsetX) {
                    mutableFloatStateOf((safeNormX * containerWidthPx).coerceIn(marginPx, maxOffsetX))
                }
                var offsetY by remember(maxOffsetY) {
                    mutableFloatStateOf((safeNormY * containerHeightPx).coerceIn(marginPx, maxOffsetY))
                }

                Card(
                    modifier = Modifier
                        .offset {
                            val resolvedX = (offsetX.takeIf { it.isFinite() } ?: marginPx).coerceIn(marginPx, maxOffsetX)
                            val resolvedY = (offsetY.takeIf { it.isFinite() } ?: marginPx).coerceIn(marginPx, maxOffsetY)
                            IntOffset(
                                resolvedX.roundToInt(),
                                resolvedY.roundToInt()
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
                            activeAcousticSlot = activeAcousticVault.activeSlot,
                            selectedExportFormat = selectedChatExportFormat,
                            isExportInProgress = isChatExportInProgress || isPdfGenerationInProgress,
                            exportProgressFraction = exportProgressFraction,
                            isExportSuccessActive = headerExportSuccessActive,
                            onToggleExportFormat = nexusViewModel::toggleChatExportFormat,
                            onDirectSafExport = {
                                nexusViewModel.exportCurrentChatDirectToSaf(
                                    chat = resolvedExportChat,
                                    messages = resolvedExportMessages,
                                    onReady = launchSafCreate
                                )
                            },
                            onCycleSheetDetent = { nexusViewModel.setPosture(NexusOverlayPosture.SWIPE_SHEET_HALF) },
                            onOpenChatExport = { nexusViewModel.openChatExportDialog() },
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
                                        if (dragAmount.x.isFinite() && dragAmount.y.isFinite()) {
                                            offsetX = (offsetX + dragAmount.x).coerceIn(marginPx, maxOffsetX)
                                            offsetY = (offsetY + dragAmount.y).coerceIn(marginPx, maxOffsetY)
                                        }
                                    },
                                    onDragEnd = {
                                        if (containerWidthPx > 0f && containerHeightPx > 0f) {
                                            AppSettingsManager.setNexusWindowNormalizedOffset(
                                                context = context,
                                                normX = (offsetX / containerWidthPx).coerceIn(0f, 1f),
                                                normY = (offsetY / containerHeightPx).coerceIn(0f, 1f)
                                            )
                                        }
                                    }
                                )
                            }
                        )

                        NexusWorkspacePdfProgressBanner(
                            visible = isPdfGenerationInProgress,
                            label = pdfExportProgressLabel
                        )

                        val nexusFloatingEnvelope by com.example.profile.HardwareProfileOptimizerAndSyncManager.activeEnvelope.collectAsStateWithLifecycle()
                        val nexusFloatingCleanMode by (mainViewModel?.cleanMainScreenModeEnabled?.collectAsStateWithLifecycle()
                            ?: remember { mutableStateOf(false) })
                        var isNexusFloatingSPenExpanded by remember { mutableStateOf(false) }

                        com.example.ui.components.CollapsibleSPenQuickActionsDockBar(
                            enabled = nexusFloatingEnvelope.activeParameters.enableSPenQuickActions ||
                                nexusFloatingEnvelope.hardwareKey == com.example.profile.HardwareTargetKey.SAMSUNG_SM_N981U,
                            expanded = isNexusFloatingSPenExpanded,
                            onExpandedChange = { isNexusFloatingSPenExpanded = it },
                            onStylusDictate = {
                                nexusViewModel.postStatus("S-Pen Stylus Dictation ready in Nexus")
                            },
                            onClipToNexus = {
                                nexusViewModel.selectTab(NexusWorkspaceTab.CLIPS)
                                nexusViewModel.postStatus("S-Pen Clips opened in Nexus")
                            },
                            onStylusBargeIn = {
                                nexusViewModel.postStatus("S-Pen Stylus Barge-In triggered")
                            },
                            onInsertQuickStamp = {
                                val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
                                nexusViewModel.postStatus("S-Pen Quick Stamp [$stamp] logged")
                            },
                            cleanMainScreenModeEnabled = nexusFloatingCleanMode,
                            clearEdgeRailAndFloatingInput = false,
                            applyImePadding = false,
                            tagPrefix = "nexus_floating"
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

        SnackbarHost(
            hostState = safSnackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .widthIn(max = 560.dp)
                .padding(horizontal = 12.dp, vertical = 12.dp)
                .imePadding()
                .testTag("nexus_saf_export_snackbar_host")
        ) { snackbarData ->
            Snackbar(
                modifier = Modifier.testTag("nexus_saf_export_error_snackbar"),
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                actionContentColor = MaterialTheme.colorScheme.error,
                dismissActionContentColor = MaterialTheme.colorScheme.onErrorContainer,
                action = snackbarData.visuals.actionLabel?.let { actionLabel ->
                    {
                        TextButton(
                            onClick = { snackbarData.performAction() },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("nexus_saf_export_retry_button")
                        ) {
                            Text(
                                text = actionLabel,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                },
                dismissAction = if (snackbarData.visuals.withDismissAction) {
                    {
                        IconButton(
                            onClick = { snackbarData.dismiss() },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("nexus_saf_export_snackbar_dismiss")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.nexus_chat_export_dialog_close_cd),
                                tint = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                } else null
            ) {
                Text(
                    text = snackbarData.visuals.message,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("nexus_saf_export_snackbar_message")
                )
            }
        }
    }

    if (isChatExportDialogOpen) {
        NexusChatExportDialog(
            chat = resolvedExportChat,
            messages = resolvedExportMessages,
            isUsingFallbackChat = isUsingFallbackChat,
            selectedFormat = selectedChatExportFormat,
            isExporting = isChatExportInProgress,
            onSelectFormat = nexusViewModel::selectChatExportFormat,
            onSaveToDevice = { exportTimestampMs ->
                nexusViewModel.stageChatSessionExportForSaf(
                    chat = resolvedExportChat,
                    messages = resolvedExportMessages,
                    format = selectedChatExportFormat,
                    exportTimestampMs = exportTimestampMs,
                    onReady = launchSafCreate
                )
            },
            onShareFile = { exportTimestampMs ->
                nexusViewModel.exportAndShareChatSession(
                    context = context,
                    chat = resolvedExportChat,
                    messages = resolvedExportMessages,
                    format = selectedChatExportFormat,
                    exportTimestampMs = exportTimestampMs,
                    onLaunchShareIntent = onShareIntentOverride
                )
            },
            onDismiss = nexusViewModel::dismissChatExportDialog,
            exportProgressFraction = exportProgressFraction,
            exportStatusLabel = pdfExportProgressLabel,
            onPreviewPdf = { exportTimestampMs ->
                nexusViewModel.generatePdfPreviewModal(
                    context = context,
                    chat = resolvedExportChat,
                    messages = resolvedExportMessages,
                    exportTimestampMs = exportTimestampMs
                )
            },
            recentExports = recentExports,
            selectedRecentExportIds = selectedRecentExportIds,
            onToggleRecentSelection = nexusViewModel::toggleRecentExportSelection,
            onToggleSelectAllRecent = nexusViewModel::toggleSelectAllRecentExports,
            onBulkZipSave = {
                nexusViewModel.stageBulkZipExportForSaf(onReady = launchSafCreate)
            },
            onBulkZipShare = {
                nexusViewModel.exportAndShareBulkZip(
                    context = context,
                    onLaunchShareIntent = onShareIntentOverride
                )
            },
            onRedownloadRecentExport = { entry ->
                nexusViewModel.stageRecentExportRedownloadForSaf(
                    entry = entry,
                    onReady = launchSafCreate
                )
            },
            onShareRecentExport = { entry ->
                nexusViewModel.shareRecentExport(
                    context = context,
                    entry = entry,
                    onLaunchShareIntent = onShareIntentOverride
                )
            },
            onOpenRecentExport = { entry ->
                nexusViewModel.openRecentExport(
                    context = context,
                    entry = entry,
                    onLaunchIntent = onShareIntentOverride
                )
            },
            selectedPdfFontStyle = selectedPdfFontStyle,
            onSelectPdfFontStyle = nexusViewModel::selectPdfFontStyle,
            autoUploadToDriveEnabled = autoUploadToDriveEnabled,
            isDriveAuthorized = isDriveAuthorized,
            isDriveAutoUploading = isDriveAutoUploading,
            lastDriveBackupStatus = lastDriveBackupStatus,
            onToggleAutoUploadToDrive = nexusViewModel::setAutoUploadToDriveEnabled,
            onRequestDriveAuthorization = {
                coroutineScope.launch {
                    val res = GoogleAuthManager.requestDriveFileAuthorization(context)
                        ?: GoogleAuthManager.requestWorkspaceReadWriteAuthorization(context)
                    if (res != null && !res.accessToken.isNullOrBlank() && !res.hasResolution()) {
                        nexusViewModel.postStatus("Google Drive Gemi backup authorized")
                    } else if (res?.hasResolution() == true && res.pendingIntent != null) {
                        runCatching {
                            driveConsentLauncher.launch(
                                IntentSenderRequest.Builder(res.pendingIntent!!.intentSender).build()
                            )
                        }.onFailure {
                            nexusViewModel.postStatus("Sign in with Google in Settings or Sync tab to connect Drive")
                        }
                    } else {
                        nexusViewModel.postStatus("Sign in with Google in Settings or Sync tab to connect Drive")
                    }
                }
            },
            exportSuccessEvent = exportSuccessEvent,
            onDismissExportSuccess = nexusViewModel::clearExportSuccessEvent,
            exportAuthorName = exportAuthorName,
            onBatchRenameRecentExports = { previews ->
                nexusViewModel.applyBatchRenameToRecentExports(previews)
            }
        )
    }

    val activePdfPreview = pdfPreviewSession
    if (activePdfPreview != null) {
        LightweightPdfPreviewModal(
            previewSession = activePdfPreview,
            onConfirmSave = {
                nexusViewModel.confirmSaveFromPdfPreview(onReady = launchSafCreate)
            },
            onConfirmShare = {
                nexusViewModel.confirmShareFromPdfPreview(
                    context = context,
                    onLaunchShareIntent = onShareIntentOverride
                )
            },
            onDismiss = nexusViewModel::dismissPdfPreviewModal,
            onSaveSafDocument = { mimeType, suggestedName, bytes ->
                nexusViewModel.stageArbitrarySafExport(
                    bytes = bytes,
                    fileName = suggestedName,
                    mimeType = mimeType
                )
                launchSafCreate(mimeType, suggestedName)
            },
            onLaunchShareFileIntent = onShareIntentOverride,
            onStageAttachmentPayload = mainViewModel?.let { vm ->
                { payload ->
                    vm.stageAttachmentFromPdfWorkbench(payload)
                }
            },
            onPrefillDraftText = mainViewModel?.let { vm ->
                { snippet ->
                    vm.prefillDraftFromPdfWorkbench(snippet)
                }
            }
        )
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
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NexusHiddenEdgeSliver(
    pendingSyncCount: Int,
    onRestore: () -> Unit,
    onDoubleTapReset: () -> Unit = {},
    onDragStart: () -> Unit = {},
    onVerticalDragDelta: (Float) -> Unit = {},
    onDragEnd: () -> Unit = {},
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
            .combinedClickable(
                role = Role.Button,
                onClick = onRestore,
                onLongClick = onDoubleTapReset
            )
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { onDragStart() },
                    onVerticalDrag = { change, dragAmount ->
                        change.consume()
                        onVerticalDragDelta(dragAmount)
                    },
                    onDragEnd = { onDragEnd() },
                    onDragCancel = { onDragEnd() }
                )
            }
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
                        androidx.compose.ui.graphics.Color(0xFF10B981)
                    } else {
                        androidx.compose.ui.graphics.Color(0xFF00E5FF).copy(alpha = 0.72f)
                    }
                )
        )
    }
}

/**
 * Compact right-edge Nexus pill with vertical drag positioning, double-tap reset, and one-tap Hide-to-Sliver action.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FloatingMinimizedPill(
    pendingSyncCount: Int,
    activeAcousticSlot: com.example.profile.AcousticProfileSlot = com.example.profile.AcousticProfileSlot.GENERAL,
    onExpandSheet: () -> Unit,
    onExpandFloatingWindow: () -> Unit,
    onHideToSliver: () -> Unit,
    onDoubleTapReset: () -> Unit = {},
    onDragStart: () -> Unit = {},
    onVerticalDragDelta: (Float) -> Unit = {},
    onDragEnd: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val hideDesc = stringResource(R.string.nexus_hide_tab_desc)
    val modeBadgeCd = stringResource(R.string.nexus_acoustic_mode_badge_cd, activeAcousticSlot.displayName)
    AnimatedContent(
        targetState = pendingSyncCount to activeAcousticSlot,
        transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(150)) },
        label = "nexus_compact_pill_anim",
        modifier = modifier
    ) { (syncCount, slotMode) ->
        Surface(
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .pointerInput(Unit) {
                    detectVerticalDragGestures(
                        onDragStart = { onDragStart() },
                        onVerticalDrag = { change, dragAmount ->
                            change.consume()
                            onVerticalDragDelta(dragAmount)
                        },
                        onDragEnd = { onDragEnd() },
                        onDragCancel = { onDragEnd() }
                    )
                }
                .testTag("nexus_minimized_pill_container"),
            shape = RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp, topEnd = 8.dp, bottomEnd = 8.dp),
            color = androidx.compose.ui.graphics.Color(0xFF0A0D12).copy(alpha = 0.95f),
            tonalElevation = 6.dp,
            shadowElevation = 4.dp,
            border = BorderStroke(1.dp, androidx.compose.ui.graphics.Color(0xFF00E5FF).copy(alpha = 0.65f))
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
                            contentDescription = "Open Nexus Workspace. Tap to open, drag vertically to move, long-press to reset"
                            role = Role.Button
                        }
                        .combinedClickable(
                            role = Role.Button,
                            onClick = onExpandSheet,
                            onLongClick = onDoubleTapReset
                        )
                        .padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 4.dp)
                        .testTag("nexus_minimized_pill"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Workspaces,
                        contentDescription = null,
                        tint = androidx.compose.ui.graphics.Color(0xFF00E5FF),
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = "Nexus",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = androidx.compose.ui.graphics.Color(0xFFE2E8F0),
                        maxLines = 1
                    )
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = androidx.compose.ui.graphics.Color(0xFF00E5FF).copy(alpha = 0.18f),
                        modifier = Modifier
                            .semantics { contentDescription = modeBadgeCd }
                            .testTag("nexus_active_acoustic_mode_badge")
                    ) {
                        Text(
                            text = slotMode.shortBadge,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = androidx.compose.ui.graphics.Color(0xFF00E5FF),
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                        )
                    }
                    if (syncCount > 0) {
                        Badge(containerColor = androidx.compose.ui.graphics.Color(0xFF10B981)) {
                            Text(syncCount.toString(), fontSize = 10.sp, color = androidx.compose.ui.graphics.Color(0xFF0A0D12))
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
                        tint = androidx.compose.ui.graphics.Color(0xFF94A3B8),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

private enum class HeaderExportVisualState {
    IDLE,
    IN_PROGRESS,
    SUCCESS
}

@Composable
private fun NexusHeaderFormatToggleChip(
    selectedFormat: com.example.nexus.engine.ChatExportFormat,
    onToggleFormat: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isPdf = selectedFormat == com.example.nexus.engine.ChatExportFormat.PDF
    val pdfLabel = stringResource(R.string.nexus_header_format_toggle_pdf)
    val txtLabel = stringResource(R.string.nexus_header_format_toggle_txt)
    val currentLabel = if (isPdf) "A4 $pdfLabel" else txtLabel
    val toggleCd = stringResource(R.string.nexus_header_format_toggle_cd, currentLabel)

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .minimumInteractiveComponentSize()
            .semantics {
                contentDescription = toggleCd
                role = Role.Switch
            }
            .clickable(onClickLabel = toggleCd, onClick = onToggleFormat)
            .testTag("nexus_header_format_toggle")
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (isPdf) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface
                ) {
                    Text(
                        text = pdfLabel,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = if (isPdf) FontWeight.Bold else FontWeight.Medium
                        ),
                        color = if (isPdf) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        modifier = Modifier
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                            .testTag("nexus_header_format_badge_pdf")
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (!isPdf) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface
                ) {
                    Text(
                        text = txtLabel,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = if (!isPdf) FontWeight.Bold else FontWeight.Medium
                        ),
                        color = if (!isPdf) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        modifier = Modifier
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                            .testTag("nexus_header_format_badge_txt")
                    )
                }
            }
        }
    }
}

@Composable
private fun NexusHeaderAnimatedExportButton(
    selectedFormat: com.example.nexus.engine.ChatExportFormat,
    isExportInProgress: Boolean,
    exportProgressFraction: Float?,
    isExportSuccessActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val visualState = when {
        isExportInProgress -> HeaderExportVisualState.IN_PROGRESS
        isExportSuccessActive -> HeaderExportVisualState.SUCCESS
        else -> HeaderExportVisualState.IDLE
    }
    val formatLabel = if (selectedFormat == com.example.nexus.engine.ChatExportFormat.PDF) {
        "A4 PDF"
    } else {
        "Plain Text (.txt)"
    }
    val buttonCd = when (visualState) {
        HeaderExportVisualState.IN_PROGRESS -> stringResource(R.string.nexus_header_export_generating_cd, formatLabel)
        HeaderExportVisualState.SUCCESS -> stringResource(R.string.nexus_header_export_success_cd)
        HeaderExportVisualState.IDLE -> stringResource(R.string.nexus_header_direct_saf_download_cd, formatLabel)
    }
    val successScale by animateFloatAsState(
        targetValue = if (visualState == HeaderExportVisualState.SUCCESS) 1.15f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "nexus_header_export_success_scale"
    )

    IconButton(
        onClick = { if (!isExportInProgress) onClick() },
        enabled = !isExportInProgress,
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .minimumInteractiveComponentSize()
            .testTag("nexus_header_direct_saf_export_button")
    ) {
        AnimatedContent(
            targetState = visualState,
            transitionSpec = {
                (fadeIn(tween(180)) + scaleIn(initialScale = 0.8f, animationSpec = tween(180)))
                    .togetherWith(fadeOut(tween(140)) + scaleOut(targetScale = 0.8f, animationSpec = tween(140)))
            },
            label = "nexus_header_export_state_anim"
        ) { state ->
            when (state) {
                HeaderExportVisualState.IN_PROGRESS -> {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(24.dp)
                            .semantics { contentDescription = buttonCd }
                            .testTag("nexus_header_export_progress_indicator")
                    ) {
                        val fraction = exportProgressFraction?.takeIf { it.isFinite() }?.coerceIn(0.05f, 1f)
                        if (fraction != null) {
                            CircularProgressIndicator(
                                progress = { fraction },
                                strokeWidth = 2.4.dp,
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
                                modifier = Modifier.size(20.dp)
                            )
                        } else {
                            CircularProgressIndicator(
                                strokeWidth = 2.4.dp,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
                HeaderExportVisualState.SUCCESS -> {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = buttonCd,
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier
                            .size((19f * successScale).dp)
                            .testTag("nexus_header_export_success_icon")
                    )
                }
                HeaderExportVisualState.IDLE -> {
                    Icon(
                        imageVector = Icons.Default.FileDownload,
                        contentDescription = buttonCd,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .size(19.dp)
                            .testTag("nexus_header_direct_saf_export_icon")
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
    activeAcousticSlot: com.example.profile.AcousticProfileSlot = com.example.profile.AcousticProfileSlot.GENERAL,
    selectedExportFormat: com.example.nexus.engine.ChatExportFormat = com.example.nexus.engine.ChatExportFormat.PDF,
    isExportInProgress: Boolean = false,
    exportProgressFraction: Float? = null,
    isExportSuccessActive: Boolean = false,
    onToggleExportFormat: () -> Unit = {},
    onDirectSafExport: () -> Unit = {},
    onCycleSheetDetent: () -> Unit,
    onOpenChatExport: () -> Unit,
    onSwitchToFloating: () -> Unit,
    onMinimizeToPill: () -> Unit,
    onHideToSliver: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hideDesc = stringResource(R.string.nexus_hide_tab_desc)
    val exportChatDesc = stringResource(R.string.nexus_export_chat_cd)
    val exportOptionsDesc = stringResource(R.string.nexus_header_export_options_cd)
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f))
            .padding(horizontal = 10.dp, vertical = 2.dp)
    ) {
        val isWideHeader = maxWidth >= 440.dp
        val isCollapsedPeek = posture == NexusOverlayPosture.SWIPE_SHEET_COLLAPSED
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .width(34.dp)
                    .height(3.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.outline)
            )
            if (isWideHeader) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        NexusHeaderTitleAndBadge(
                            title = title,
                            activeAcousticSlot = activeAcousticSlot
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
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    ) {
                        NexusHeaderFormatToggleChip(
                            selectedFormat = selectedExportFormat,
                            onToggleFormat = onToggleExportFormat
                        )
                        NexusHeaderAnimatedExportButton(
                            selectedFormat = selectedExportFormat,
                            isExportInProgress = isExportInProgress,
                            exportProgressFraction = exportProgressFraction,
                            isExportSuccessActive = isExportSuccessActive,
                            onClick = onDirectSafExport
                        )
                        IconButton(
                            onClick = onOpenChatExport,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("nexus_header_export_chat_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Description,
                                contentDescription = exportOptionsDesc,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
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
            } else if (isCollapsedPeek) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    NexusHeaderTitleAndBadge(
                        title = title,
                        activeAcousticSlot = activeAcousticSlot,
                        modifier = Modifier.weight(1f)
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    ) {
                        NexusHeaderFormatToggleChip(
                            selectedFormat = selectedExportFormat,
                            onToggleFormat = onToggleExportFormat
                        )
                        NexusHeaderAnimatedExportButton(
                            selectedFormat = selectedExportFormat,
                            isExportInProgress = isExportInProgress,
                            exportProgressFraction = exportProgressFraction,
                            isExportSuccessActive = isExportSuccessActive,
                            onClick = onDirectSafExport
                        )
                        IconButton(
                            onClick = onOpenChatExport,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("nexus_header_export_chat_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Description,
                                contentDescription = exportOptionsDesc,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(
                            onClick = onCycleSheetDetent,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("nexus_cycle_detent_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.ExpandLess,
                                contentDescription = "Cycle sheet height",
                                modifier = Modifier.size(18.dp)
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
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    NexusHeaderTitleAndBadge(
                        title = title,
                        activeAcousticSlot = activeAcousticSlot,
                        modifier = Modifier.weight(1f)
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        NexusHeaderFormatToggleChip(
                            selectedFormat = selectedExportFormat,
                            onToggleFormat = onToggleExportFormat
                        )
                        NexusHeaderAnimatedExportButton(
                            selectedFormat = selectedExportFormat,
                            isExportInProgress = isExportInProgress,
                            exportProgressFraction = exportProgressFraction,
                            isExportSuccessActive = isExportSuccessActive,
                            onClick = onDirectSafExport
                        )
                        IconButton(
                            onClick = onOpenChatExport,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("nexus_header_export_chat_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Description,
                                contentDescription = exportOptionsDesc,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = statusBanner?.takeIf { it.isNotBlank() } ?: exportChatDesc,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (!statusBanner.isNullOrBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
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
                    }
                }
            }
        }
    }
}

@Composable
private fun NexusWorkspacePdfProgressBanner(
    visible: Boolean,
    label: String?,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f))
                .testTag("nexus_workspace_pdf_progress_banner")
        ) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .testTag("nexus_workspace_pdf_progress_bar")
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = label?.takeIf { it.isNotBlank() }
                        ?: stringResource(R.string.nexus_pdf_generating_status),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun NexusHeaderTitleAndBadge(
    title: String,
    activeAcousticSlot: com.example.profile.AcousticProfileSlot,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.testTag("nexus_header_acoustic_mode_badge")
        ) {
            Text(
                text = activeAcousticSlot.shortBadge,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
            )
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
