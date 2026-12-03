package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Workspaces
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.ChatSession
import com.example.ui.theme.AppTheme
import kotlin.math.abs

/**
 * Compact secondary control strip placed directly beneath `TopAppBar` inside Chat's Scaffold.
 * Guarantees an unobstructed `>= 48.dp` toggle button (`chat_options_drawer_toggle_button`) on
 * both `412x915dp` (Samsung Galaxy Note 20 5G) and `800x1280dp` (Lenovo Idea Tab Gen 2) screens
 * without crowding the TopAppBar actions or colliding with One UI status bar / camera cutouts.
 */
@Composable
fun ChatSecondaryControlsStrip(
    chat: ChatSession,
    accentColor: Color,
    isAutoSpeakEnabled: Boolean,
    isSleepMode: Boolean,
    isNexusTabVisible: Boolean,
    onOpenDrawer: () -> Unit,
    modifier: Modifier = Modifier,
    pinnedTurnsCount: Int = 0,
    onOpenPinnedTurns: (() -> Unit)? = null,
    onOpenInAppBrowser: (() -> Unit)? = null,
    trailingVoiceBadge: (@Composable () -> Unit)? = null,
    trailingSyncAction: (@Composable () -> Unit)? = null
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
        tonalElevation = 1.dp,
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .testTag("chat_secondary_controls_strip")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = accentColor.copy(alpha = 0.14f),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClick = onOpenDrawer)
                        .testTag("chat_options_drawer_toggle_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = "Open Chat Options Drawer",
                            tint = accentColor,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Options",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1
                        )
                    }
                }

                if (onOpenPinnedTurns != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (pinnedTurnsCount > 0) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(onClick = onOpenPinnedTurns)
                            .testTag("chat_top_pinned_turns_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.PushPin,
                                contentDescription = "Open Pinned Turns",
                                tint = if (pinnedTurnsCount > 0) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    accentColor
                                },
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "Pinned Turns ($pinnedTurnsCount)",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = if (pinnedTurnsCount > 0) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                if (onOpenInAppBrowser != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(onClick = onOpenInAppBrowser)
                            .testTag("chat_top_browser_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Public,
                                contentDescription = "Open In-App Web Browser",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "Web",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1
                            )
                        }
                    }
                }

                if (trailingVoiceBadge != null) {
                    trailingVoiceBadge()
                }

                if (trailingSyncAction != null) {
                    trailingSyncAction()
                }
            }
            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
            )
        }
    }
}

/**
 * Start-aligned (left-side) swipeable Chat Options Drawer overlay containing all session actions,
 * workspace toggles, export actions, and theme controls migrated out of the covered 3-dots menu.
 */
@Composable
fun ChatOptionsDrawerOverlay(
    isOpen: Boolean,
    chat: ChatSession,
    accentColor: Color,
    isAutoSpeakEnabled: Boolean,
    isSleepMode: Boolean,
    isPinnedChat: Boolean,
    isFavoriteChat: Boolean,
    isNexusTabVisible: Boolean,
    isChatProfileTabVisible: Boolean,
    isChatProfileTabPinned: Boolean,
    onDismiss: () -> Unit,
    onToggleAutoSpeak: () -> Unit,
    onOpenBufferBridgeDialog: () -> Unit,
    onOpenCouplerDialog: () -> Unit,
    onToggleWebHistoryBar: () -> Unit,
    onOpenImportDialog: () -> Unit,
    onToggleNexusTabVisible: () -> Unit,
    onToggleChatProfileTabVisible: () -> Unit,
    onToggleChatProfileTabPinned: () -> Unit,
    onOpenControlSheet: () -> Unit,
    onEditChat: () -> Unit,
    onTogglePinChat: () -> Unit,
    onToggleFavoriteChat: () -> Unit,
    onShareLogsAsJson: () -> Unit,
    onShareLogsAsCsv: () -> Unit,
    onEnterSleepMode: () -> Unit,
    onExitSleepMode: () -> Unit,
    onOpenThemeCustomization: () -> Unit,
    onClearHistory: () -> Unit,
    onPowerExit: () -> Unit,
    onUpdateChatTheme: (AppTheme) -> Unit,
    onShareChatAsText: () -> Unit = {},
    isCloudSyncFlushing: Boolean = false,
    onFlushToCloud: () -> Unit = {},
    onRollbackTuning: () -> Unit = {},
    pinnedTurnsCount: Int = 0,
    onOpenPinnedTurns: () -> Unit = {},
    onExportChatAsZip: () -> Unit = {},
    onOpenImportExportHub: () -> Unit = {},
    onOpenLocalPdfSplitter: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val closeSwipeThresholdPx = with(density) { 56.dp.toPx() }
    val touchSlopPx = with(density) { 10.dp.toPx() }

    Box(modifier = modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = isOpen,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(160))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClickLabel = "Close Chat Options Drawer",
                        onClick = onDismiss
                    )
                    .testTag("chat_options_drawer_scrim")
            )
        }

        AnimatedVisibility(
            visible = isOpen,
            enter = slideInHorizontally(tween(220)) { fullWidth -> -fullWidth },
            exit = slideOutHorizontally(tween(180)) { fullWidth -> -fullWidth },
            modifier = Modifier.align(Alignment.CenterStart)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 8.dp,
                shadowElevation = 12.dp,
                shape = RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp),
                modifier = Modifier
                    .fillMaxHeight()
                    .widthIn(min = 280.dp, max = 336.dp)
                    .testTag("chat_options_drawer_panel")
                    // Consume non-interactive surface taps so taps inside the panel never leak through to the scrim.
                    .pointerInput(Unit) {
                        detectTapGestures { /* Consumed on drawer surface */ }
                    }
                    // Allow intuitive right-to-left swipe inside the drawer to close cleanly while preserving vertical scroll.
                    .pointerInput(onDismiss) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            var totalDx = 0f
                            var totalDy = 0f
                            var lockedAxis = false
                            var trackingHorizontal = false
                            var lastPos = down.position

                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                    ?: event.changes.firstOrNull()
                                    ?: break
                                if (!change.pressed) break

                                val delta = change.position - lastPos
                                lastPos = change.position
                                totalDx += delta.x
                                totalDy += delta.y

                                if (!lockedAxis && (abs(totalDx) > touchSlopPx || abs(totalDy) > touchSlopPx)) {
                                    lockedAxis = true
                                    trackingHorizontal = abs(totalDx) > abs(totalDy) * 1.25f && totalDx < 0f
                                }

                                if (trackingHorizontal) {
                                    change.consume()
                                    if (totalDx <= -closeSwipeThresholdPx) {
                                        onDismiss()
                                        break
                                    }
                                }
                            }
                        }
                    }
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .imePadding()
                ) {
                    // Header
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(accentColor.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Tune,
                                contentDescription = null,
                                tint = accentColor,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Chat Options",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                maxLines = 1
                            )
                            Text(
                                text = chat.title,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .testTag("chat_options_drawer_close_button")
                                .minimumInteractiveComponentSize()
                                .size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close Chat Options Drawer"
                            )
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        DrawerSectionHeader("Voice & Live Pipeline", accentColor)

                        ChatOptionsDrawerActionRow(
                            label = if (isAutoSpeakEnabled) "Disable Read Aloud (TTS)" else "Enable Read Aloud (TTS)",
                            icon = if (isAutoSpeakEnabled) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                            iconTint = if (isAutoSpeakEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            testTag = "toggle_auto_speak_button",
                            onClick = {
                                onDismiss()
                                onToggleAutoSpeak()
                            }
                        )
                        ChatOptionsDrawerActionRow(
                            label = if (isSleepMode) "Wake Up Listener (\"Gemini, wake up\")" else "Sleep Listener (\"Gemini, sleep\")",
                            icon = if (isSleepMode) Icons.Default.Mic else Icons.Default.MicOff,
                            iconTint = if (isSleepMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                            testTag = "chat_drawer_sleep_toggle_button",
                            onClick = {
                                onDismiss()
                                if (isSleepMode) onExitSleepMode() else onEnterSleepMode()
                            }
                        )
                        ChatOptionsDrawerActionRow(
                            label = "Two-Tier Buffer & Chrome Bridge",
                            icon = Icons.Default.Memory,
                            iconTint = MaterialTheme.colorScheme.primary,
                            testTag = "chat_drawer_buffer_bridge_button",
                            onClick = {
                                onDismiss()
                                onOpenBufferBridgeDialog()
                            }
                        )
                        ChatOptionsDrawerActionRow(
                            label = "Rollback Tuning",
                            icon = Icons.Default.Refresh,
                            iconTint = MaterialTheme.colorScheme.secondary,
                            testTag = "chat_drawer_rollback_tuning_button",
                            onClick = {
                                onDismiss()
                                onRollbackTuning()
                            }
                        )
                        ChatOptionsDrawerActionRow(
                            label = "Gemini Coupler & Piggyback",
                            icon = Icons.Default.SwapHoriz,
                            iconTint = MaterialTheme.colorScheme.primary,
                            testTag = "chat_drawer_coupler_button",
                            onClick = {
                                onDismiss()
                                onOpenCouplerDialog()
                            }
                        )

                        Spacer(modifier = Modifier.height(6.dp))
                        DrawerSectionHeader("Workspace & Controls", accentColor)

                        ChatOptionsDrawerActionRow(
                            label = "Pinned Turns ($pinnedTurnsCount)",
                            icon = Icons.Default.PushPin,
                            iconTint = MaterialTheme.colorScheme.primary,
                            isSelected = pinnedTurnsCount > 0,
                            testTag = "chat_drawer_pinned_turns_button",
                            onClick = {
                                onDismiss()
                                onOpenPinnedTurns()
                            }
                        )
                        ChatOptionsDrawerActionRow(
                            label = "Import & Export Hub (Local + ZIP/PDF)",
                            icon = Icons.Default.Add,
                            iconTint = MaterialTheme.colorScheme.primary,
                            testTag = "chat_drawer_import_export_hub_button",
                            onClick = {
                                onDismiss()
                                onOpenImportExportHub()
                            }
                        )
                        ChatOptionsDrawerActionRow(
                            label = "Open & Split Local PDF...",
                            icon = Icons.Default.Tune,
                            iconTint = MaterialTheme.colorScheme.primary,
                            testTag = "chat_drawer_open_split_pdf_button",
                            onClick = {
                                onDismiss()
                                onOpenLocalPdfSplitter()
                            }
                        )
                        ChatOptionsDrawerActionRow(
                            label = "Web Search & Link History Bar",
                            icon = Icons.Default.Public,
                            iconTint = MaterialTheme.colorScheme.primary,
                            testTag = "chat_web_history_button",
                            onClick = {
                                onDismiss()
                                onToggleWebHistoryBar()
                            }
                        )
                        ChatOptionsDrawerActionRow(
                            label = "Import Chat or Context",
                            icon = Icons.Default.Add,
                            iconTint = MaterialTheme.colorScheme.primary,
                            testTag = "chat_import_button",
                            onClick = {
                                onDismiss()
                                onOpenImportDialog()
                            }
                        )
                        ChatOptionsDrawerActionRow(
                            label = "Gemini Control & Settings Sheet",
                            icon = Icons.Default.Tune,
                            iconTint = MaterialTheme.colorScheme.primary,
                            testTag = "chat_control_sheet_button",
                            onClick = {
                                onDismiss()
                                onOpenControlSheet()
                            }
                        )
                        ChatOptionsDrawerActionRow(
                            label = if (isNexusTabVisible) "Hide Nexus Workspace Tab" else "Show Nexus Workspace Tab",
                            icon = Icons.Default.Workspaces,
                            iconTint = if (isNexusTabVisible) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            testTag = "chat_menu_toggle_nexus_tab",
                            onClick = {
                                onDismiss()
                                onToggleNexusTabVisible()
                            }
                        )
                        ChatOptionsDrawerActionRow(
                            label = if (isChatProfileTabVisible) "Hide Chat Profile Tab" else "Show Chat Profile Tab",
                            icon = Icons.Default.Star,
                            iconTint = if (isChatProfileTabVisible) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            testTag = "chat_menu_toggle_profile_tab",
                            onClick = {
                                onDismiss()
                                onToggleChatProfileTabVisible()
                            }
                        )
                        ChatOptionsDrawerActionRow(
                            label = if (isChatProfileTabPinned) "Unpin Chat Profile Tab (Auto-Hide)" else "Pin Chat Profile Tab Open",
                            icon = if (isChatProfileTabPinned) Icons.Default.PushPin else Icons.Outlined.PushPin,
                            iconTint = if (isChatProfileTabPinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            testTag = "chat_menu_pin_profile_tab",
                            onClick = {
                                onDismiss()
                                onToggleChatProfileTabPinned()
                            }
                        )

                        Spacer(modifier = Modifier.height(6.dp))
                        DrawerSectionHeader("Session & Export", accentColor)

                        ChatOptionsDrawerActionRow(
                            label = if (isCloudSyncFlushing) {
                                stringResource(R.string.sync_now_flushing_toast)
                            } else {
                                stringResource(R.string.sync_now_flush_to_cloud_label)
                            },
                            icon = Icons.Default.CloudUpload,
                            iconTint = MaterialTheme.colorScheme.primary,
                            testTag = "chat_drawer_sync_now_button",
                            onClick = {
                                onDismiss()
                                onFlushToCloud()
                            }
                        )
                        ChatOptionsDrawerActionRow(
                            label = "Edit Chat, Greeting & Wake Word",
                            icon = Icons.Default.Edit,
                            iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
                            testTag = "chat_drawer_edit_chat_button",
                            onClick = {
                                onDismiss()
                                onEditChat()
                            }
                        )
                        ChatOptionsDrawerActionRow(
                            label = if (isPinnedChat) "Unpin from Top of List" else "Pin Chat to Top of List",
                            icon = if (isPinnedChat) Icons.Default.PushPin else Icons.Outlined.PushPin,
                            iconTint = if (isPinnedChat) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                            testTag = "chat_menu_toggle_pin",
                            onClick = {
                                onDismiss()
                                onTogglePinChat()
                            }
                        )
                        ChatOptionsDrawerActionRow(
                            label = if (isFavoriteChat) "Remove from Favorite Chats" else "Star as Favorite Chat",
                            icon = Icons.Default.Star,
                            iconTint = if (isFavoriteChat) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            testTag = "chat_menu_toggle_favorite",
                            onClick = {
                                onDismiss()
                                onToggleFavoriteChat()
                            }
                        )
                        ChatOptionsDrawerActionRow(
                            label = "Export Chat as ZIP",
                            icon = Icons.Default.Share,
                            iconTint = MaterialTheme.colorScheme.primary,
                            testTag = "chat_drawer_export_zip_button",
                            onClick = {
                                onDismiss()
                                onExportChatAsZip()
                            }
                        )
                        ChatOptionsDrawerActionRow(
                            label = stringResource(R.string.chat_share_txt_label),
                            icon = Icons.Default.Share,
                            iconTint = MaterialTheme.colorScheme.primary,
                            testTag = "chat_drawer_share_txt_button",
                            onClick = {
                                onDismiss()
                                onShareChatAsText()
                            }
                        )
                        ChatOptionsDrawerActionRow(
                            label = "Export & Share Logs (.json)",
                            icon = Icons.Default.Share,
                            iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
                            testTag = "chat_menu_share_json_logs",
                            onClick = {
                                onDismiss()
                                onShareLogsAsJson()
                            }
                        )
                        ChatOptionsDrawerActionRow(
                            label = "Export & Share Data (.csv)",
                            icon = Icons.Default.Share,
                            iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
                            testTag = "chat_menu_share_csv_logs",
                            onClick = {
                                onDismiss()
                                onShareLogsAsCsv()
                            }
                        )

                        Spacer(modifier = Modifier.height(6.dp))
                        DrawerSectionHeader("Chat Appearance & Theme", accentColor)

                        ChatOptionsDrawerActionRow(
                            label = "Customize Palette & Background",
                            icon = Icons.Default.Palette,
                            iconTint = accentColor,
                            testTag = "chat_menu_customize_theme",
                            onClick = {
                                onDismiss()
                                onOpenThemeCustomization()
                            }
                        )

                        AppTheme.entries.forEach { theme ->
                            val isSelected = chat.themeMode == theme
                            ChatOptionsDrawerActionRow(
                                label = "Chat Theme: ${theme.displayName}",
                                icon = if (isSelected) Icons.Default.Check else Icons.Default.Palette,
                                iconTint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                                isSelected = isSelected,
                                testTag = "chat_drawer_theme_${theme.name.lowercase()}",
                                onClick = {
                                    onDismiss()
                                    onUpdateChatTheme(theme)
                                }
                            )
                        }

                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                        ChatOptionsDrawerActionRow(
                            label = "Clear Channel History",
                            icon = Icons.Default.DeleteSweep,
                            iconTint = MaterialTheme.colorScheme.error,
                            labelColor = MaterialTheme.colorScheme.error,
                            testTag = "chat_drawer_clear_history_button",
                            onClick = {
                                onDismiss()
                                onClearHistory()
                            }
                        )
                        ChatOptionsDrawerActionRow(
                            label = "Power Off / Exit App",
                            icon = Icons.Default.PowerSettingsNew,
                            iconTint = MaterialTheme.colorScheme.error,
                            labelColor = MaterialTheme.colorScheme.error,
                            testTag = "chat_power_exit_button",
                            onClick = {
                                onDismiss()
                                onPowerExit()
                            }
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerSectionHeader(
    title: String,
    accentColor: Color
) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
        color = accentColor,
        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
    )
}

@Composable
private fun ChatOptionsDrawerActionRow(
    label: String,
    icon: ImageVector,
    iconTint: Color,
    testTag: String,
    onClick: () -> Unit,
    labelColor: Color = MaterialTheme.colorScheme.onSurface,
    isSelected: Boolean = false
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        } else {
            Color.Transparent
        },
        modifier = Modifier
            .testTag(testTag)
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                ),
                color = labelColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
    }
}
