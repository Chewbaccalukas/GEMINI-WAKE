package com.example.ui.components

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Flare
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material.icons.filled.Workspaces
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.example.Screen
import com.example.tracker.MultimodalAssetAndDocumentEngine
import com.example.tracker.OfflineTrackerAuditLogger
import com.example.tracker.ProgrammableTrackerManager
import com.example.tracker.ScheduledTaskCategory
import com.example.tracker.ScheduledTaskEntity
import com.example.tracker.TrackedAssetRecordEntity
import com.example.tracker.TrackedAssetType
import com.example.tracker.TrackerDefinitionEntity
import com.example.tracker.TrackerDocumentFormat
import com.example.tracker.TrackerEntryEntity
import com.example.tracker.TrackerSource
import com.example.tracker.TrackerValueType
import com.example.tracker.VoiceTrackerConfirmationState
import com.example.ui.auth.AuthViewModel
import com.example.ui.auth.GoogleAuthManager
import com.google.android.gms.auth.api.signin.GoogleSignIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object GlobalDrawerController {
    private val _isLeftNavDrawerOpen = kotlinx.coroutines.flow.MutableStateFlow(false)
    val isLeftNavDrawerOpen: kotlinx.coroutines.flow.StateFlow<Boolean> = _isLeftNavDrawerOpen

    private val _isRightQuickActionDrawerOpen = kotlinx.coroutines.flow.MutableStateFlow(false)
    val isRightQuickActionDrawerOpen: kotlinx.coroutines.flow.StateFlow<Boolean> = _isRightQuickActionDrawerOpen

    fun openLeftNavDrawer() {
        _isRightQuickActionDrawerOpen.value = false
        _isLeftNavDrawerOpen.value = true
    }

    fun closeLeftNavDrawer() {
        _isLeftNavDrawerOpen.value = false
    }

    fun openRightQuickActionDrawer() {
        _isLeftNavDrawerOpen.value = false
        _isRightQuickActionDrawerOpen.value = true
    }

    fun closeRightQuickActionDrawer() {
        _isRightQuickActionDrawerOpen.value = false
    }

    private val _toggleCategoriesEdgeEvent = kotlinx.coroutines.flow.MutableStateFlow(0L)
    val toggleCategoriesEdgeEvent: kotlinx.coroutines.flow.StateFlow<Long> = _toggleCategoriesEdgeEvent

    private val _openPinnedTurnsEdgeEvent = kotlinx.coroutines.flow.MutableStateFlow(0L)
    val openPinnedTurnsEdgeEvent: kotlinx.coroutines.flow.StateFlow<Long> = _openPinnedTurnsEdgeEvent

    fun requestToggleCategoriesPanel() {
        _toggleCategoriesEdgeEvent.value = _toggleCategoriesEdgeEvent.value + 1L
    }

    fun requestOpenPinnedTurnsSheet() {
        _openPinnedTurnsEdgeEvent.value = _openPinnedTurnsEdgeEvent.value + 1L
    }

    fun resetForTesting() {
        _isLeftNavDrawerOpen.value = false
        _isRightQuickActionDrawerOpen.value = false
        _toggleCategoriesEdgeEvent.value = 0L
        _openPinnedTurnsEdgeEvent.value = 0L
    }
}

data class GlobalDrawerActions(
    val isLeftNavDrawerOpen: Boolean = false,
    val isRightQuickActionDrawerOpen: Boolean = false,
    val openLeftNavDrawer: () -> Unit = { GlobalDrawerController.openLeftNavDrawer() },
    val closeLeftNavDrawer: () -> Unit = { GlobalDrawerController.closeLeftNavDrawer() },
    val openRightQuickActionDrawer: () -> Unit = { GlobalDrawerController.openRightQuickActionDrawer() },
    val closeRightQuickActionDrawer: () -> Unit = { GlobalDrawerController.closeRightQuickActionDrawer() }
)

val LocalGlobalDrawerActions = compositionLocalOf { GlobalDrawerActions() }
val LocalHasGlobalDrawerHost = compositionLocalOf { false }

/**
 * Accessible `>= 48.dp` top-bar button opening the Left Main Navigation & Google Auth Side Panel.
 */
@Composable
fun TopBarLeftNavDrawerButton(
    onClick: (() -> Unit)? = null,
    testTag: String = "top_bar_left_nav_drawer_button",
    modifier: Modifier = Modifier
) {
    val drawerActions = LocalGlobalDrawerActions.current
    IconButton(
        onClick = { (onClick ?: drawerActions.openLeftNavDrawer).invoke() },
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .minimumInteractiveComponentSize()
            .testTag(testTag)
    ) {
        Icon(
            imageVector = Icons.Default.Menu,
            contentDescription = stringResource(R.string.left_drawer_open_desc),
            tint = MaterialTheme.colorScheme.primary
        )
    }
}

/**
 * Accessible `>= 48.dp` top-bar button opening the Right Universal Clock & Programmable Tracker
 * Quick-Action Drawer (`GlobalWakeActionDrawer`) cleanly without colliding with the Nexus right-edge
 * sliver or Android back gesture.
 */
@Composable
fun TopBarClockTrackerDrawerButton(
    onClick: (() -> Unit)? = null,
    testTag: String = "top_bar_clock_tracker_drawer_button",
    modifier: Modifier = Modifier
) {
    val drawerActions = LocalGlobalDrawerActions.current
    IconButton(
        onClick = { (onClick ?: drawerActions.openRightQuickActionDrawer).invoke() },
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .minimumInteractiveComponentSize()
            .testTag(testTag)
    ) {
        Icon(
            imageVector = Icons.Default.AccessTime,
            contentDescription = stringResource(R.string.right_drawer_open_desc),
            tint = MaterialTheme.colorScheme.primary
        )
    }
}

// =============================================================================
// 1. Left Main Navigation Side Panel (Relocated Google Login beside Quit / Exit)
// =============================================================================

@Suppress("DEPRECATION")
@Composable
fun MainLeftNavigationSidePanel(
    isOpen: Boolean,
    currentScreen: Screen,
    activeChatId: Long?,
    onNavigate: (Screen) -> Unit,
    onQuitExit: () -> Unit,
    onDismiss: () -> Unit,
    authViewModel: AuthViewModel = viewModel(),
    modifier: Modifier = Modifier,
    signedInEmailOverride: String? = null,
    onOpenCloudBackupVault: (() -> Unit)? = null,
    onOpenNexusWorkspace: (() -> Unit)? = null,
    onOpenTasksWindow: (() -> Unit)? = null,
    extraNavContent: (@Composable ColumnScope.() -> Unit)? = null
) {
    if (isOpen) {
        BackHandler(onBack = onDismiss)
    }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val authState by GoogleAuthManager.authUiState.collectAsStateWithLifecycle()
    val vmUser by authViewModel.currentUser.collectAsStateWithLifecycle()
    val accountName by authViewModel.googleAccountName.collectAsStateWithLifecycle()
    val accountEmail by authViewModel.googleAccountEmail.collectAsStateWithLifecycle()
    val isDriveAuthorized by authViewModel.isDriveScopeAuthorized.collectAsStateWithLifecycle()
    var authFeedback by remember { mutableStateOf<String?>(null) }
    var showSignOutConfirmDialog by remember { mutableStateOf(false) }

    val sidePanelGoogleSignInLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(result.data)
        authViewModel.handleGoogleSignInResult(
            context = context,
            completedTask = task,
            onSuccess = { authFeedback = "Signed in with Google & Workspace" },
            onError = { err -> authFeedback = err.localizedMessage ?: "Google Sign-In failed" }
        )
    }

    val sidePanelWorkspaceConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { _ ->
        authViewModel.syncDriveFileAccessToken(context) { token ->
            authFeedback = if (!token.isNullOrBlank()) {
                "Google Drive & Workspace scopes connected"
            } else {
                "Workspace authorization updated"
            }
        }
    }

    val effectiveUser = vmUser ?: authState.currentUser
    val isSignedIn = effectiveUser != null || !signedInEmailOverride.isNullOrBlank()
    val effectiveEmail = signedInEmailOverride?.takeIf { it.isNotBlank() }
        ?: accountEmail
        ?: effectiveUser?.email
    val effectiveName = accountName ?: effectiveUser?.displayName

    if (showSignOutConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showSignOutConfirmDialog = false },
            modifier = Modifier.testTag("confirm_sign_out_dialog"),
            title = {
                Text(
                    text = "Sign Out of Google Account?",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            },
            text = {
                Text(
                    text = "Cloud sync will pause until you sign back in. All local Room conversations, wake words, and device settings remain saved on this device.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showSignOutConfirmDialog = false
                        authViewModel.signOut(context) {
                            authFeedback = "Signed out (local Room preserved)"
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("confirm_sign_out_button")
                ) {
                    Text("Sign Out")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showSignOutConfirmDialog = false },
                    modifier = Modifier.testTag("cancel_sign_out_button")
                ) {
                    Text("Keep Signed In")
                }
            }
        )
    }

    AnimatedVisibility(
        visible = isOpen,
        enter = fadeIn(),
        exit = fadeOut()
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.62f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
                .testTag("main_left_side_panel_scrim")
        )
    }

    AnimatedVisibility(
        visible = isOpen,
        enter = slideInHorizontally(initialOffsetX = { -it }) + fadeIn(),
        exit = slideOutHorizontally(targetOffsetX = { -it }) + fadeOut()
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.CenterStart
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxHeight()
                    .padding(end = 44.dp)
                    .widthIn(max = 380.dp)
                    .fillMaxWidth()
                    .gemiLightBorder(
                        surfaceTarget = com.example.haptics.LightBorderSurfaceTarget.DRAWERS_AND_MENUS,
                        cornerRadius = 24.dp
                    )
                    .testTag("main_left_side_panel"),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 8.dp,
                shadowElevation = 18.dp,
                shape = RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f, fill = true)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp)
                            .testTag("side_panel_nav_scroll_container"),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Header
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.side_panel_title),
                                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold)
                                )
                                Text(
                                    text = stringResource(R.string.side_panel_subtitle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("main_left_side_panel_close_button")
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Close Side Panel")
                            }
                        }

                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                        SidePanelSectionHeader(title = "Core")
                        SidePanelNavButton(
                            label = "Home Dashboard",
                            icon = Icons.Default.Home,
                            selected = currentScreen is Screen.Home,
                            testTag = "side_nav_home",
                            onClick = {
                                onDismiss()
                                onNavigate(Screen.Home)
                            }
                        )
                        if (activeChatId != null && activeChatId > 0L) {
                            SidePanelNavButton(
                                label = "Active Conversation",
                                icon = Icons.AutoMirrored.Filled.Chat,
                                selected = currentScreen is Screen.Chat,
                                testTag = "side_nav_chat",
                                onClick = {
                                    onDismiss()
                                    onNavigate(Screen.Chat(activeChatId))
                                }
                            )
                        }
                        SidePanelNavButton(
                            label = "Analytics Dashboard",
                            icon = Icons.Default.Analytics,
                            selected = currentScreen is Screen.AnalyticsDashboard,
                            testTag = "side_nav_analytics",
                            onClick = {
                                com.example.haptics.HapticFeedbackManager.triggerUiGestureTick(
                                    context = context,
                                    constantKind = com.example.haptics.HapticConstantKind.CONFIRM,
                                    triggerLabel = "Open Analytics Dashboard"
                                )
                                GlobalDrawerController.closeLeftNavDrawer()
                                onDismiss()
                                onNavigate(Screen.AnalyticsDashboard)
                            }
                        )
                        SidePanelNavButton(
                            label = stringResource(R.string.side_nav_general_settings_label),
                            icon = Icons.Default.Settings,
                            selected = currentScreen is Screen.Settings,
                            testTag = "side_nav_settings",
                            onClick = {
                                com.example.haptics.HapticFeedbackManager.triggerUiGestureTick(
                                    context = context,
                                    constantKind = com.example.haptics.HapticConstantKind.CLOCK_TICK,
                                    triggerLabel = "Open Settings"
                                )
                                GlobalDrawerController.closeLeftNavDrawer()
                                onDismiss()
                                onNavigate(Screen.Settings)
                            },
                            onLongClick = {
                                GlobalDrawerController.closeLeftNavDrawer()
                                onDismiss()
                                onNavigate(Screen.HiddenSyncDiagnostics)
                            }
                        )

                        SidePanelSectionHeader(title = "Voice & Audio")
                        SidePanelNavButton(
                            label = stringResource(R.string.side_nav_wake_word_settings_label),
                            icon = Icons.Default.RecordVoiceOver,
                            selected = currentScreen is Screen.WakeWordSettings,
                            testTag = "side_nav_wake_word_settings",
                            onClick = {
                                onDismiss()
                                onNavigate(Screen.WakeWordSettings)
                            }
                        )
                        SidePanelNavButton(
                            label = stringResource(R.string.side_nav_neural_voices_label),
                            icon = Icons.AutoMirrored.Filled.VolumeUp,
                            selected = currentScreen is Screen.NeuralVoicesSettings,
                            testTag = "side_nav_neural_voices_settings",
                            onClick = {
                                onDismiss()
                                onNavigate(Screen.NeuralVoicesSettings)
                            }
                        )
                        SidePanelNavButton(
                            label = stringResource(R.string.side_nav_custom_dictation_label),
                            icon = Icons.Default.Mic,
                            selected = currentScreen is Screen.CustomDictationSettings,
                            testTag = "side_nav_custom_dictation_settings",
                            onClick = {
                                onDismiss()
                                onNavigate(Screen.CustomDictationSettings)
                            }
                        )
                        SidePanelNavButton(
                            label = "Haptic & Light Manager",
                            icon = Icons.Default.Vibration,
                            selected = currentScreen is Screen.HapticManager ||
                                currentScreen is Screen.GeneralHapticElements ||
                                currentScreen is Screen.AdaptiveHapticCalibration,
                            testTag = "side_nav_haptic_manager",
                            onClick = {
                                onDismiss()
                                onNavigate(Screen.HapticManager)
                            }
                        )
                        SidePanelNavButton(
                            label = "Custom Wake Word Studio",
                            icon = Icons.Default.GraphicEq,
                            selected = currentScreen is Screen.WakeWordStudio,
                            testTag = "side_nav_studio",
                            onClick = {
                                onDismiss()
                                onNavigate(Screen.WakeWordStudio)
                            }
                        )

                        SidePanelSectionHeader(title = "Analytics & Logs")
                        SidePanelNavButton(
                            label = "Conversation & Voice History",
                            icon = Icons.Default.History,
                            selected = currentScreen is Screen.History || currentScreen is Screen.VoiceInteractionHistory,
                            testTag = "side_nav_history",
                            onClick = {
                                onDismiss()
                                onNavigate(Screen.History)
                            }
                        )
                        SidePanelNavButton(
                            label = "System Diagnostics Log",
                            icon = Icons.Default.BugReport,
                            selected = currentScreen is Screen.DiagnosticLog,
                            testTag = "side_nav_diagnostics",
                            onClick = {
                                onDismiss()
                                onNavigate(Screen.DiagnosticLog)
                            }
                        )

                        SidePanelSectionHeader(title = "Automation & Cloud")
                        SidePanelNavButton(
                            label = "Nexus Workspace",
                            icon = Icons.Default.Workspaces,
                            selected = false,
                            testTag = "side_nav_nexus_workspace",
                            onClick = {
                                onDismiss()
                                if (onOpenNexusWorkspace != null) {
                                    onOpenNexusWorkspace()
                                } else {
                                    onNavigate(Screen.Home)
                                }
                            }
                        )
                        SidePanelNavButton(
                            label = "Google Workspace Tasks",
                            icon = Icons.Default.CheckCircle,
                            selected = currentScreen is Screen.TasksWindow,
                            testTag = "side_nav_google_tasks",
                            onClick = {
                                onDismiss()
                                (onOpenTasksWindow ?: { onNavigate(Screen.TasksWindow) }).invoke()
                            }
                        )
                        SidePanelNavButton(
                            label = stringResource(R.string.side_nav_reddit_studio_label),
                            icon = Icons.Default.Edit,
                            selected = currentScreen is Screen.RedditPostStudio,
                            testTag = "side_nav_reddit_studio",
                            onClick = {
                                onDismiss()
                                onNavigate(Screen.RedditPostStudio)
                            }
                        )
                        SidePanelNavButton(
                            label = stringResource(R.string.side_nav_reddit_watcher_label),
                            icon = Icons.Default.Notifications,
                            selected = currentScreen is Screen.RedditWatchedPosts,
                            testTag = "side_nav_reddit_watcher",
                            onClick = {
                                onDismiss()
                                onNavigate(Screen.RedditWatchedPosts)
                            }
                        )
                        SidePanelNavButton(
                            label = "Cloud Backup & Restore Vault",
                            icon = Icons.Default.CloudDone,
                            selected = currentScreen is Screen.CloudBackupVault,
                            testTag = "side_nav_cloud_vault",
                            onClick = {
                                onDismiss()
                                (onOpenCloudBackupVault ?: { onNavigate(Screen.CloudBackupVault) }).invoke()
                            }
                        )
                        extraNavContent?.invoke(this)
                    }

                    // Sticky Bottom Dock: Compact Account Status Strip + Pinned Sign In / Exit App Row
                    val exitContentDesc = stringResource(R.string.side_panel_quit_exit_desc)
                    val compactAccountSubtitle = when {
                        !effectiveEmail.isNullOrBlank() -> effectiveEmail
                        isSignedIn -> effectiveName?.takeIf { it.isNotBlank() } ?: "Google Connected"
                        else -> "Offline • Tap to sync"
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 8.dp)
                            .testTag("side_panel_sticky_footer"),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        HorizontalDivider()

                        // Compact Google Account Status Strip above the side-by-side action buttons
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("side_panel_google_auth_card"),
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                            ),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AccountCircle,
                                    contentDescription = null,
                                    tint = if (isSignedIn) Color(0xFF10B981) else MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (isSignedIn) {
                                            effectiveName?.takeIf { it.isNotBlank() } ?: "Google Connected"
                                        } else {
                                            "Google Account (Offline-First)"
                                        },
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = when {
                                            !effectiveEmail.isNullOrBlank() ->
                                                effectiveEmail + if (isDriveAuthorized) " • Drive Ready" else ""
                                            isSignedIn -> "Signed in • Cloud Sync Ready"
                                            else -> "Sign in for Drive, Calendar & Sync"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.testTag("side_panel_account_status_text")
                                    )
                                }
                                if (isSignedIn) {
                                    FilledTonalButton(
                                        onClick = {
                                            scope.launch {
                                                val res = GoogleAuthManager.requestWorkspaceReadWriteAuthorization(context)
                                                if (res != null && !res.accessToken.isNullOrBlank() && !res.hasResolution()) {
                                                    authFeedback = "Authorized Drive, Calendar & Tasks scopes"
                                                } else if (res?.hasResolution() == true && res.pendingIntent != null) {
                                                    com.example.util.SafeMultiWindowLauncher.launchIntentSenderSafely(
                                                        launcher = sidePanelWorkspaceConsentLauncher,
                                                        pendingIntent = res.pendingIntent
                                                    ) {
                                                        authFeedback = "Requested Workspace OAuth scopes"
                                                    }
                                                } else {
                                                    com.example.util.SafeMultiWindowLauncher.launchResultIntentSafely(
                                                        launcher = sidePanelGoogleSignInLauncher,
                                                        intent = authViewModel.getGoogleSignInClient(context).signInIntent
                                                    ) {
                                                        authFeedback = "Requested Workspace OAuth scopes"
                                                    }
                                                }
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("side_panel_authorize_drive_button")
                                    ) {
                                        Text(
                                            text = if (isDriveAuthorized) "Drive Ready" else "Workspace",
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                                        )
                                    }
                                }
                            }
                        }

                        if (!authFeedback.isNullOrBlank()) {
                            Text(
                                text = authFeedback.orEmpty(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("side_panel_auth_feedback_text")
                            )
                        }

                        // Dedicated Pinned Bottom Footer Row (with Modifier.navigationBarsPadding() and >= 48.dp height)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding()
                                .padding(top = 2.dp, bottom = 10.dp)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("side_panel_auth_and_quit_row"),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (!isSignedIn) {
                                Button(
                                    onClick = {
                                        authViewModel.signInWithCredentialManager(
                                            context = context,
                                            syncDriveToken = true,
                                            onSuccess = { authFeedback = "Signed in with Google" },
                                            onError = { err ->
                                                authFeedback = err
                                                runCatching {
                                                    sidePanelGoogleSignInLauncher.launch(
                                                        authViewModel.getGoogleSignInClient(context).signInIntent
                                                    )
                                                }
                                            }
                                        )
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .semantics {
                                            contentDescription = "Sign in with Google Account ($compactAccountSubtitle)"
                                        }
                                        .testTag("side_panel_google_sign_in_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.AccountCircle,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Column(
                                        modifier = Modifier.weight(1f, fill = false),
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        Text(
                                            text = stringResource(R.string.side_panel_sign_in_google),
                                            style = MaterialTheme.typography.labelLarge.copy(
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.Bold
                                            ),
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = compactAccountSubtitle,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontSize = 9.5.sp,
                                                lineHeight = 11.sp
                                            ),
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            } else {
                                OutlinedButton(
                                    onClick = {
                                        showSignOutConfirmDialog = true
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .semantics {
                                            contentDescription = "Sign out of Google Account ($compactAccountSubtitle)"
                                        }
                                        .testTag("side_panel_google_sign_out_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ExitToApp,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Column(
                                        modifier = Modifier.weight(1f, fill = false),
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        Text(
                                            text = stringResource(R.string.side_panel_sign_out_google),
                                            style = MaterialTheme.typography.labelLarge.copy(
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.SemiBold
                                            ),
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = compactAccountSubtitle,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontSize = 9.5.sp,
                                                lineHeight = 11.sp
                                            ),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }

                            Button(
                                onClick = {
                                    onDismiss()
                                    onQuitExit()
                                },
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .semantics { contentDescription = exitContentDesc }
                                    .testTag("side_panel_quit_exit_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.PowerSettingsNew,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.side_panel_quit_exit),
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Bold
                                    ),
                                    maxLines = 1,
                                    softWrap = false,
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SidePanelNavButton(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null
) {
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            Color.Transparent
        },
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(14.dp))
            .then(
                if (onLongClick != null) {
                    Modifier.combinedClickable(
                        onClick = onClick,
                        onLongClick = {
                            haptic.performHapticFeedback(
                                androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress
                            )
                            onLongClick()
                        }
                    )
                } else {
                    Modifier.clickable(onClick = onClick)
                }
            )
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                ),
                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SidePanelSectionHeader(
    title: String
) {
    Text(
        text = title.uppercase(),
        style = MaterialTheme.typography.labelSmall.copy(
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp
        ),
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 2.dp)
    )
}

// =============================================================================
// 2. Right Universal Quick-Action Drawer (GlobalWakeActionDrawer)
//    Relocated ScreenClockCard inside ClockAndTrackerSwipeDeck + 6 Shortcuts
// =============================================================================

@Composable
fun GlobalWakeActionDrawer(
    isOpen: Boolean,
    stopwatchSeconds: Long,
    isStopwatchRunning: Boolean,
    onToggleStopwatch: () -> Unit,
    onResetStopwatch: () -> Unit,
    onDispatchPromptToChat: (String) -> Unit = {},
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (isOpen) {
        BackHandler(onBack = onDismiss)
    }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    ReactivelyInitializeTracker(context)

    val definitions by ProgrammableTrackerManager.definitions.collectAsStateWithLifecycle()
    val recentEntries by ProgrammableTrackerManager.recentEntries.collectAsStateWithLifecycle()
    val scheduledTasks by ProgrammableTrackerManager.scheduledTasks.collectAsStateWithLifecycle()
    val trackedAssets by ProgrammableTrackerManager.trackedAssets.collectAsStateWithLifecycle()
    val statusBanner by ProgrammableTrackerManager.lastStatusBanner.collectAsStateWithLifecycle()

    var activeQuickShortcutCategory by rememberSaveable { mutableStateOf<ScheduledTaskCategory?>(null) }
    var quickShortcutTitle by rememberSaveable { mutableStateOf("") }
    var quickShortcutMinutesFromNow by rememberSaveable { mutableStateOf("30") }
    var quickShortcutCritical by rememberSaveable { mutableStateOf(false) }

    var showAddVariableForm by rememberSaveable { mutableStateOf(false) }
    var newVarName by rememberSaveable { mutableStateOf("") }
    var newVarUnit by rememberSaveable { mutableStateOf("") }
    var newVarGoal by rememberSaveable { mutableStateOf("") }
    var newVarWakeTrigger by rememberSaveable { mutableStateOf("") }

    var showInspectorForm by rememberSaveable { mutableStateOf(false) }
    var inspectorRawText by rememberSaveable { mutableStateOf("") }
    var showExportFormatMenu by remember { mutableStateOf(false) }
    var pendingSafExportContent by remember { mutableStateOf("") }

    // Zero-permission Android Photo Picker for Multimodal UPC / Coupon / Subscription Inspection
    val visualAssetPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = ProgrammableTrackerManager.inspectAndPersistUri(
                    context = context,
                    uri = uri,
                    sourceLabel = "Photo Picker Scan"
                )
                Toast.makeText(context, res.summary, Toast.LENGTH_SHORT).show()
            }
        }
    }

    // SAF OpenDocument for importing .csv, .json, .txt, .md or inspecting receipts
    val safImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
                val (_, text) = MultimodalAssetAndDocumentEngine.readBytesAndTextFromUri(context, uri)
                val seg = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "imported_tracker.txt" }
                    ?: "imported_tracker.txt"
                if (text.isNotBlank()) {
                    ProgrammableTrackerManager.importDocumentWithConflictCheck(
                        context = context,
                        fileName = seg,
                        content = text,
                        mimeType = mime
                    )
                } else {
                    ProgrammableTrackerManager.inspectAndPersistUri(
                        context = context,
                        uri = uri,
                        sourceLabel = seg
                    )
                }
            }
        }
    }

    val safExportCreateLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
        if (uri != null && pendingSafExportContent.isNotBlank()) {
            val ok = MultimodalAssetAndDocumentEngine.writeTextToSafUri(context, uri, pendingSafExportContent)
            Toast.makeText(
                context,
                if (ok) "Exported tracker file via SAF!" else "Unable to save export.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    var drawerOpenedTimestampMs by remember(isOpen) {
        androidx.compose.runtime.mutableLongStateOf(if (isOpen) System.currentTimeMillis() else 0L)
    }

    AnimatedVisibility(
        visible = isOpen,
        enter = fadeIn(),
        exit = fadeOut()
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.62f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {
                        val now = System.currentTimeMillis()
                        if ((now - drawerOpenedTimestampMs) >= 350L) {
                            onDismiss()
                        }
                    }
                )
                .testTag("global_wake_action_drawer_scrim")
        )
    }

    AnimatedVisibility(
        visible = isOpen,
        enter = slideInHorizontally(initialOffsetX = { it }) + fadeIn(),
        exit = slideOutHorizontally(targetOffsetX = { it }) + fadeOut()
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.CenterEnd
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxHeight()
                    .padding(start = 32.dp)
                    .widthIn(max = 388.dp)
                    .fillMaxWidth()
                    .gemiLightBorder(
                        surfaceTarget = com.example.haptics.LightBorderSurfaceTarget.DRAWERS_AND_MENUS,
                        cornerRadius = 24.dp
                    )
                    .testTag("global_wake_action_drawer"),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 8.dp,
                shadowElevation = 20.dp,
                shape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Drawer Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.quick_drawer_title),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold)
                            )
                            Text(
                                text = stringResource(R.string.quick_drawer_subtitle),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("global_wake_action_drawer_close_button")
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Close Quick-Action Drawer")
                        }
                    }

                    if (!statusBanner.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("drawer_tracker_status_banner")
                        ) {
                            Text(
                                text = statusBanner.orEmpty(),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }

                    // Swipeable + One-Tap Toggled Clock & Tracker Deck
                    ClockAndTrackerSwipeDeck(
                        stopwatchSeconds = stopwatchSeconds,
                        isStopwatchRunning = isStopwatchRunning,
                        onToggleStopwatch = onToggleStopwatch,
                        onResetStopwatch = onResetStopwatch,
                        definitions = definitions,
                        recentEntries = recentEntries,
                        scheduledTasks = scheduledTasks,
                        trackedAssets = trackedAssets,
                        onQuickIncrementVariable = { def ->
                            scope.launch {
                                ProgrammableTrackerManager.recordEntry(
                                    context = context,
                                    trackerId = def.trackerId,
                                    numericValue = 1.0,
                                    textValue = "+1 ${def.unit}".trim(),
                                    source = TrackerSource.VOICE
                                )
                            }
                        },
                        onCompleteTask = { task ->
                            scope.launch {
                                ProgrammableTrackerManager.toggleTaskCompleted(context, task.taskId, !task.isCompleted)
                            }
                        },
                        onTriggerCriticalDazzle = { task ->
                            scope.launch {
                                ProgrammableTrackerManager.triggerTaskDazzleNow(context, task)
                            }
                        },
                        onToggleAddVariableForm = { showAddVariableForm = !showAddVariableForm },
                        onToggleInspectorForm = { showInspectorForm = !showInspectorForm },
                        onPickPhotoForInspection = {
                            visualAssetPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        onOpenSafImport = {
                            safImportLauncher.launch(
                                arrayOf("text/*", "application/json", "text/csv", "image/*")
                            )
                        },
                        showExportFormatMenu = showExportFormatMenu,
                        onSetShowExportFormatMenu = { showExportFormatMenu = it },
                        onExportFormatSelected = { format, shareViaIntent ->
                            showExportFormatMenu = false
                            scope.launch {
                                val fileName = "gemi_tracker_export.${format.extension}"
                                val snapshot = ProgrammableTrackerManager.buildCurrentSnapshot(context)
                                val serialized = MultimodalAssetAndDocumentEngine.serializeSnapshot(snapshot, format)
                                pendingSafExportContent = serialized
                                val saveRes = ProgrammableTrackerManager.exportWorkspaceSnapshotWithConflictCheck(
                                    context = context,
                                    desiredFileName = fileName,
                                    format = format
                                )
                                if (saveRes is com.example.tracker.WorkspaceSaveResult.Saved && shareViaIntent) {
                                    MultimodalAssetAndDocumentEngine.buildShareExportIntent(
                                        context = context,
                                        fileName = saveRes.file.name,
                                        content = serialized,
                                        format = format
                                    )?.let { shareIntent ->
                                        runCatching {
                                            context.startActivity(
                                                Intent.createChooser(shareIntent, "Export Tracker Data")
                                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            )
                                        }
                                    }
                                } else if (saveRes is com.example.tracker.WorkspaceSaveResult.Saved && !shareViaIntent) {
                                    runCatching { safExportCreateLauncher.launch(fileName) }
                                }
                            }
                        }
                    )

                    // Inline New Programmable Variable Composer
                    AnimatedVisibility(visible = showAddVariableForm) {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("drawer_add_variable_form_card"),
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                            )
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "New Programmable Tracker Variable",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                                )
                                OutlinedTextField(
                                    value = newVarName,
                                    onValueChange = { newVarName = it },
                                    singleLine = true,
                                    label = { Text("Variable Name (e.g., Water, Espresso)") },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("drawer_new_var_name_input")
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = newVarUnit,
                                        onValueChange = { newVarUnit = it },
                                        singleLine = true,
                                        label = { Text("Unit (ml, USD)") },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("drawer_new_var_unit_input")
                                    )
                                    OutlinedTextField(
                                        value = newVarGoal,
                                        onValueChange = { newVarGoal = it },
                                        singleLine = true,
                                        label = { Text("Goal") },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("drawer_new_var_goal_input")
                                    )
                                }
                                OutlinedTextField(
                                    value = newVarWakeTrigger,
                                    onValueChange = { newVarWakeTrigger = it },
                                    singleLine = true,
                                    label = { Text("Custom Voice Trigger (optional)") },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("drawer_new_var_wake_input")
                                )
                                Button(
                                    onClick = {
                                        if (newVarName.isNotBlank()) {
                                            val nameCapture = newVarName
                                            val unitCapture = newVarUnit
                                            val goalCapture = newVarGoal.toDoubleOrNull()
                                            val wakeCapture = newVarWakeTrigger
                                            newVarName = ""
                                            newVarUnit = ""
                                            newVarGoal = ""
                                            newVarWakeTrigger = ""
                                            showAddVariableForm = false
                                            scope.launch {
                                                ProgrammableTrackerManager.createOrUpdateDefinition(
                                                    context = context,
                                                    name = nameCapture,
                                                    unit = unitCapture,
                                                    valueType = if (unitCapture.equals("USD", ignoreCase = true) || unitCapture == "$") {
                                                        TrackerValueType.CURRENCY
                                                    } else {
                                                        TrackerValueType.NUMBER
                                                    },
                                                    targetGoal = goalCapture,
                                                    customWakeTrigger = wakeCapture
                                                )
                                            }
                                        }
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("drawer_save_new_var_button")
                                ) {
                                    Text("Save Tracked Variable")
                                }
                            }
                        }
                    }

                    // Inline Hybrid Multimodal UPC / Coupon / Subscription Inspector Form
                    AnimatedVisibility(visible = showInspectorForm) {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("drawer_multimodal_inspector_card"),
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                            )
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "Hybrid UPC / Coupon / Subscription Inspector",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                                )
                                OutlinedTextField(
                                    value = inspectorRawText,
                                    onValueChange = { inspectorRawText = it },
                                    label = { Text("Paste UPC barcode, coupon expiry, or subscription receipt…") },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("drawer_inspector_text_input")
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = {
                                            visualAssetPickerLauncher.launch(
                                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                            )
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .defaultMinSize(minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("drawer_inspector_pick_photo_button")
                                    ) {
                                        Icon(Icons.Default.QrCodeScanner, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Scan Photo", maxLines = 1)
                                    }
                                    Button(
                                        onClick = {
                                            if (inspectorRawText.isNotBlank()) {
                                                val payload = inspectorRawText
                                                inspectorRawText = ""
                                                showInspectorForm = false
                                                scope.launch {
                                                    val res = MultimodalAssetAndDocumentEngine.inspectAttachmentOrText(
                                                        context = context,
                                                        rawText = payload,
                                                        sourceLabel = "Inline Inspector"
                                                    )
                                                    res.extractedAssets.forEach {
                                                        ProgrammableTrackerManager.saveTrackedAsset(context, it)
                                                    }
                                                    res.suggestedSchedules.forEach { task ->
                                                        ProgrammableTrackerManager.scheduleTask(
                                                            context = context,
                                                            title = task.title,
                                                            category = task.category,
                                                            triggerAtEpochMs = task.triggerAtEpochMs,
                                                            recurrenceRule = task.recurrenceRule,
                                                            isCritical = task.isCritical
                                                        )
                                                    }
                                                }
                                            }
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .defaultMinSize(minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("drawer_inspector_extract_button")
                                    ) {
                                        Text("Extract & Schedule", maxLines = 1)
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider()

                    // Directly below ClockAndTrackerSwipeDeck: 6 >= 48.dp Quick-Action Shortcuts
                    Text(
                        text = "Quick Scheduling & Voice Prompts",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("drawer_quick_shortcuts_grid"),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            DrawerQuickActionShortcutTile(
                                label = stringResource(R.string.shortcut_scheduling_label),
                                icon = Icons.Default.CalendarMonth,
                                testTag = "drawer_shortcut_scheduling",
                                isSelected = activeQuickShortcutCategory == ScheduledTaskCategory.SCHEDULE,
                                onClick = { activeQuickShortcutCategory = ScheduledTaskCategory.SCHEDULE },
                                modifier = Modifier.weight(1f)
                            )
                            DrawerQuickActionShortcutTile(
                                label = stringResource(R.string.shortcut_alarms_label),
                                icon = Icons.Default.Alarm,
                                testTag = "drawer_shortcut_alarms",
                                isSelected = activeQuickShortcutCategory == ScheduledTaskCategory.ALARM,
                                onClick = { activeQuickShortcutCategory = ScheduledTaskCategory.ALARM },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            DrawerQuickActionShortcutTile(
                                label = stringResource(R.string.shortcut_timers_label),
                                icon = Icons.Default.Timer,
                                testTag = "drawer_shortcut_timers",
                                isSelected = activeQuickShortcutCategory == ScheduledTaskCategory.TIMER,
                                onClick = { activeQuickShortcutCategory = ScheduledTaskCategory.TIMER },
                                modifier = Modifier.weight(1f)
                            )
                            DrawerQuickActionShortcutTile(
                                label = stringResource(R.string.shortcut_reminders_label),
                                icon = Icons.Default.NotificationsActive,
                                testTag = "drawer_shortcut_reminders",
                                isSelected = activeQuickShortcutCategory == ScheduledTaskCategory.REMINDER,
                                onClick = { activeQuickShortcutCategory = ScheduledTaskCategory.REMINDER },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            DrawerQuickActionShortcutTile(
                                label = stringResource(R.string.shortcut_meetings_label),
                                icon = Icons.Default.Groups,
                                testTag = "drawer_shortcut_meetings",
                                isSelected = activeQuickShortcutCategory == ScheduledTaskCategory.MEETING,
                                onClick = { activeQuickShortcutCategory = ScheduledTaskCategory.MEETING },
                                modifier = Modifier.weight(1f)
                            )
                            DrawerQuickActionShortcutTile(
                                label = stringResource(R.string.shortcut_notes_label),
                                icon = Icons.AutoMirrored.Filled.NoteAdd,
                                testTag = "drawer_shortcut_notes",
                                isSelected = activeQuickShortcutCategory == ScheduledTaskCategory.NOTE,
                                onClick = { activeQuickShortcutCategory = ScheduledTaskCategory.NOTE },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    // Inline Shortcut Task / Prompt Composer when any of the 6 shortcuts is tapped
                    AnimatedVisibility(visible = activeQuickShortcutCategory != null) {
                        val chosenCategory = activeQuickShortcutCategory ?: ScheduledTaskCategory.REMINDER
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("drawer_shortcut_composer_card"),
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                            ),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "Create ${chosenCategory.displayLabel}",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                                )
                                OutlinedTextField(
                                    value = quickShortcutTitle,
                                    onValueChange = { quickShortcutTitle = it },
                                    singleLine = true,
                                    label = { Text("${chosenCategory.displayLabel} Title or Prompt") },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("drawer_shortcut_title_input")
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedTextField(
                                        value = quickShortcutMinutesFromNow,
                                        onValueChange = { quickShortcutMinutesFromNow = it },
                                        singleLine = true,
                                        label = { Text("In Minutes") },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("drawer_shortcut_minutes_input")
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 48.dp)
                                            .clickable { quickShortcutCritical = !quickShortcutCritical }
                                            .padding(horizontal = 4.dp)
                                            .testTag("drawer_shortcut_critical_toggle")
                                    ) {
                                        Checkbox(
                                            checked = quickShortcutCritical,
                                            onCheckedChange = { quickShortcutCritical = it }
                                        )
                                        Text("Critical Dazzle", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        onClick = {
                                            val cleanTitle = quickShortcutTitle.trim()
                                                .ifBlank { "Quick ${chosenCategory.displayLabel}" }
                                            val mins = quickShortcutMinutesFromNow.toLongOrNull() ?: 15L
                                            val triggerAt = System.currentTimeMillis() + (mins * 60_000L)
                                            val critical = quickShortcutCritical
                                            quickShortcutTitle = ""
                                            activeQuickShortcutCategory = null
                                            scope.launch {
                                                ProgrammableTrackerManager.scheduleTask(
                                                    context = context,
                                                    title = cleanTitle,
                                                    category = chosenCategory,
                                                    triggerAtEpochMs = triggerAt,
                                                    isCritical = critical
                                                )
                                            }
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .defaultMinSize(minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("drawer_shortcut_save_room_button")
                                    ) {
                                        Text("Save Offline", maxLines = 1)
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            val cleanTitle = quickShortcutTitle.trim()
                                                .ifBlank { chosenCategory.displayLabel }
                                            val promptText = "${chosenCategory.defaultPromptPrefix}$cleanTitle"
                                            quickShortcutTitle = ""
                                            activeQuickShortcutCategory = null
                                            onDismiss()
                                            onDispatchPromptToChat(promptText)
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .defaultMinSize(minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("drawer_shortcut_send_chat_button")
                                    ) {
                                        Text("Ask in Chat", maxLines = 1)
                                    }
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
private fun ReactivelyInitializeTracker(context: android.content.Context) {
    androidx.compose.runtime.LaunchedEffect(context) {
        ProgrammableTrackerManager.ensureInitialized(context)
    }
}

@Composable
fun ClockAndTrackerSwipeDeck(
    stopwatchSeconds: Long,
    isStopwatchRunning: Boolean,
    onToggleStopwatch: () -> Unit,
    onResetStopwatch: () -> Unit,
    definitions: List<TrackerDefinitionEntity>,
    recentEntries: List<TrackerEntryEntity>,
    scheduledTasks: List<ScheduledTaskEntity>,
    trackedAssets: List<TrackedAssetRecordEntity>,
    onQuickIncrementVariable: (TrackerDefinitionEntity) -> Unit,
    onCompleteTask: (ScheduledTaskEntity) -> Unit,
    onTriggerCriticalDazzle: (ScheduledTaskEntity) -> Unit,
    onToggleAddVariableForm: () -> Unit,
    onToggleInspectorForm: () -> Unit,
    onPickPhotoForInspection: () -> Unit,
    onOpenSafImport: () -> Unit,
    showExportFormatMenu: Boolean,
    onSetShowExportFormatMenu: (Boolean) -> Unit,
    onExportFormatSelected: (TrackerDocumentFormat, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { 2 })
    val scope = rememberCoroutineScope()

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("clock_and_tracker_swipe_deck"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // One-tap toggle pills synced with HorizontalPager
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = pagerState.currentPage == 0,
                    onClick = { scope.launch { pagerState.animateScrollToPage(0) } },
                    label = {
                        Text(
                            text = stringResource(R.string.deck_tab_clock_label),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1
                        )
                    },
                    leadingIcon = {
                        Icon(Icons.Default.AccessTime, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("deck_tab_clock")
                )

                FilterChip(
                    selected = pagerState.currentPage == 1,
                    onClick = { scope.launch { pagerState.animateScrollToPage(1) } },
                    label = {
                        Text(
                            text = stringResource(R.string.deck_tab_tracker_label),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1
                        )
                    },
                    leadingIcon = {
                        Icon(Icons.Default.Analytics, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("deck_tab_tracker")
                )
            }

            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("clock_and_tracker_pager")
            ) { page ->
                if (page == 0) {
                    // Page 0: Relocated System Clock & Active Timers/Alarms
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("deck_page_clock"),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ScreenClockCard(
                            stopwatchSeconds = stopwatchSeconds,
                            isStopwatchRunning = isStopwatchRunning,
                            accentColor = MaterialTheme.colorScheme.primary,
                            onToggleStopwatch = onToggleStopwatch,
                            onResetStopwatch = onResetStopwatch
                        )

                        val activeTasks = scheduledTasks.filter { !it.isCompleted }.take(4)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("deck_active_timers_alarms_section"),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Active Timers, Alarms & Schedules (${scheduledTasks.count { !it.isCompleted }})",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (activeTasks.isEmpty()) {
                                Text(
                                    text = "No active alarms or timers scheduled yet. Tap a shortcut below or speak a schedule command.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                val timeFmt = remember { SimpleDateFormat("MMM d, HH:mm", Locale.US) }
                                activeTasks.forEach { task ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surface,
                                        border = BorderStroke(
                                            1.dp,
                                            if (task.isCritical) MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
                                            else MaterialTheme.colorScheme.outlineVariant
                                        ),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "${task.category.displayLabel}: ${task.title}",
                                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = timeFmt.format(Date(task.triggerAtEpochMs)) +
                                                        if (task.isCritical) " • Critical" else "",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Row {
                                                if (task.isCritical) {
                                                    IconButton(
                                                        onClick = { onTriggerCriticalDazzle(task) },
                                                        modifier = Modifier
                                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                            .minimumInteractiveComponentSize()
                                                    ) {
                                                        Icon(
                                                            Icons.Default.Flare,
                                                            contentDescription = "Trigger Critical Dazzle",
                                                            tint = MaterialTheme.colorScheme.primary
                                                        )
                                                    }
                                                }
                                                IconButton(
                                                    onClick = { onCompleteTask(task) },
                                                    modifier = Modifier
                                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                        .minimumInteractiveComponentSize()
                                                ) {
                                                    Icon(
                                                        Icons.Default.CheckCircle,
                                                        contentDescription = "Mark Completed",
                                                        tint = Color(0xFF10B981)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    // Page 1: On-Demand Tracked Variables, Active Subscriptions & Expiring Coupons + Quick Export
                    val entriesByTracker = remember(recentEntries) { recentEntries.groupBy { it.trackerId } }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("deck_page_tracker"),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        // Top Action Row: Add Variable | Inspect UPC/Coupon | Import | Quick Export
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FilledTonalButton(
                                onClick = onToggleAddVariableForm,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("deck_tracker_add_variable_button")
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Variable", maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = onToggleInspectorForm,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("deck_tracker_inspect_button")
                            ) {
                                Icon(Icons.Default.DocumentScanner, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Inspect", maxLines = 1)
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedButton(
                                onClick = onOpenSafImport,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("deck_tracker_import_button")
                            ) {
                                Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Import", maxLines = 1)
                            }

                            Box(modifier = Modifier.weight(1f)) {
                                Button(
                                    onClick = { onSetShowExportFormatMenu(true) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("deck_tracker_export_button")
                                ) {
                                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Export", maxLines = 1)
                                }

                                DropdownMenu(
                                    expanded = showExportFormatMenu,
                                    onDismissRequest = { onSetShowExportFormatMenu(false) },
                                    modifier = Modifier.gemiLightBorder(
                                        surfaceTarget = com.example.haptics.LightBorderSurfaceTarget.DRAWERS_AND_MENUS,
                                        cornerRadius = 12.dp
                                    )
                                ) {
                                    TrackerDocumentFormat.entries.forEach { fmt ->
                                        DropdownMenuItem(
                                            text = { Text("Share ${fmt.displayLabel}") },
                                            leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                                            modifier = Modifier.testTag("deck_export_share_${fmt.extension}"),
                                            onClick = { onExportFormatSelected(fmt, true) }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Save ${fmt.displayLabel} to Device") },
                                            leadingIcon = { Icon(Icons.Default.Download, contentDescription = null) },
                                            modifier = Modifier.testTag("deck_export_saf_${fmt.extension}"),
                                            onClick = { onExportFormatSelected(fmt, false) }
                                        )
                                    }
                                }
                            }
                        }

                        // Tracked Variables List
                        Text(
                            text = "On-Demand Tracked Variables (${definitions.size})",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (definitions.isEmpty()) {
                            Text(
                                text = "No variables tracked yet. Tap + Variable or say \"Hey Gemini, log 2 cups of coffee\".",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            definitions.take(5).forEach { def ->
                                val sum = entriesByTracker[def.trackerId].orEmpty()
                                    .mapNotNull { it.numericValue }
                                    .sum()
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("deck_tracked_variable_row_${def.trackerId}")
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = def.name,
                                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = buildString {
                                                    append("Total: ${OfflineTrackerAuditLogger.formatCompactDouble(sum)} ${def.unit}".trim())
                                                    def.targetGoal?.let { goal ->
                                                        append(" / ${OfflineTrackerAuditLogger.formatCompactDouble(goal)}")
                                                    }
                                                    if (def.customWakeTrigger.isNotBlank()) {
                                                        append(" • Wake: \"${def.customWakeTrigger}\"")
                                                    }
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        IconButton(
                                            onClick = { onQuickIncrementVariable(def) },
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                .minimumInteractiveComponentSize()
                                                .testTag("deck_increment_var_${def.trackerId}")
                                        ) {
                                            Icon(
                                                Icons.Default.Add,
                                                contentDescription = "Log +1 for ${def.name}",
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Active Subscriptions, Expiring Coupons & Scanned UPCs
                        Text(
                            text = "Subscriptions, Expiring Coupons & UPCs (${trackedAssets.size})",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (trackedAssets.isEmpty()) {
                            Text(
                                text = "No subscriptions, coupons, or UPC barcodes scanned yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            val dateFmt = remember { SimpleDateFormat("yyyy-MM-dd", Locale.US) }
                            trackedAssets.take(5).forEach { asset ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("deck_tracked_asset_row_${asset.recordId}")
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = "${asset.assetType.displayLabel}: ${asset.title}",
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = buildString {
                                                if (asset.amountOrDiscount.isNotBlank()) append(asset.amountOrDiscount).append(" • ")
                                                if (asset.upcCode.isNotBlank()) append("UPC ${asset.upcCode} • ")
                                                val renewalEpoch = asset.renewalOrExpiryEpochMs
                                                if (renewalEpoch != null) {
                                                    append("Due ${dateFmt.format(Date(renewalEpoch))}")
                                                } else {
                                                    append("Saved offline")
                                                }
                                            },
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
}

@Composable
private fun DrawerQuickActionShortcutTile(
    label: String,
    icon: ImageVector,
    testTag: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        border = BorderStroke(
            1.dp,
            if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .minimumInteractiveComponentSize()
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

// =============================================================================
// 3. Interactive Voice + Tap Confirmation Banner for Spoken Tracker/Schedules
// =============================================================================

@Composable
fun VoiceTrackerConfirmationBanner(
    confirmationState: VoiceTrackerConfirmationState?,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (confirmationState == null) return

    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .focusProperties { canFocus = false }
            .testTag("voice_tracker_confirmation_banner"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer
        ),
        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
        elevation = CardDefaults.cardElevation(defaultElevation = 10.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.RecordVoiceOver,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = confirmationState.summaryTitle,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.testTag("voice_tracker_confirmation_title")
                    )
                    Text(
                        text = confirmationState.summaryDetail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f)
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onConfirm,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("voice_tracker_confirm_button")
                ) {
                    Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Confirm & Save", fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("voice_tracker_cancel_button")
                ) {
                    Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Cancel")
                }
            }
        }
    }
}
