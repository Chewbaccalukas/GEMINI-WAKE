package com.example.voxbridge.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.Screen
import com.example.util.NetworkConnectionState
import com.example.voxbridge.ChatWindowActivity
import com.example.voxbridge.ai.HybridGeminiRouter
import com.example.voxbridge.ai.HybridRouteMode
import com.example.voxbridge.crypto.E2eeProbeResult
import com.example.voxbridge.crypto.VoxCryptoVaultManager
import com.example.voxbridge.voice.VoxNeuralVoiceController

/**
 * Launches [ChatWindowActivity] in an adjacent split-screen / Samsung DeX / Lenovo tablet window
 * using `FLAG_ACTIVITY_LAUNCH_ADJACENT | FLAG_ACTIVITY_NEW_TASK`.
 */
fun buildPopOutChatWindowIntent(
    context: Context,
    chatId: Long,
    chatTitle: String
): Intent {
    return Intent(context, ChatWindowActivity::class.java).apply {
        putExtra(ChatWindowActivity.EXTRA_CHAT_ID, chatId)
        putExtra(ChatWindowActivity.EXTRA_CHAT_TITLE, chatTitle)
        addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

fun launchChatInSeparateWindow(
    context: Context,
    chatId: Long,
    chatTitle: String
) {
    val intent = buildPopOutChatWindowIntent(context, chatId, chatTitle)
    runCatching { context.startActivity(intent) }
}

/**
 * Persistent Live Gemini Route Pill (`CLOUD GEMINI`, `ON-DEVICE NANO`, `LOCAL ASSIST`)
 * with tap-to-inspect failover diagnostics modal.
 */
@Composable
fun LiveGeminiRoutePill(
    networkState: NetworkConnectionState? = null,
    testTag: String = "live_gemini_route_pill",
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val routeStatus by HybridGeminiRouter.routeStatus.collectAsStateWithLifecycle()
    var showDiagnosticsDialog by remember { mutableStateOf(false) }

    LaunchedEffect(networkState) {
        HybridGeminiRouter.refreshRoute(context, networkState)
    }

    val badgeColor = when (routeStatus.activeMode) {
        HybridRouteMode.CLOUD_GEMINI -> Color(0xFF0EA5E9)
        HybridRouteMode.ON_DEVICE_NANO -> Color(0xFF10B981)
        HybridRouteMode.LOCAL_ASSIST -> Color(0xFFF59E0B)
    }

    Surface(
        shape = RoundedCornerShape(999.dp),
        color = badgeColor.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.55f)),
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 32.dp)
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(999.dp))
            .clickable { showDiagnosticsDialog = true }
            .semantics {
                contentDescription = "Live Gemini Route: ${routeStatus.activeMode.badgeLabel}"
            }
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = if (compact) 8.dp else 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = when (routeStatus.activeMode) {
                    HybridRouteMode.CLOUD_GEMINI -> Icons.Default.Bolt
                    HybridRouteMode.ON_DEVICE_NANO -> Icons.Default.Memory
                    HybridRouteMode.LOCAL_ASSIST -> Icons.Default.Shield
                },
                contentDescription = null,
                tint = badgeColor,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = if (compact) routeStatus.activeMode.shortBadge else routeStatus.activeMode.badgeLabel,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 10.sp,
                    fontWeight = FontWeight.ExtraBold
                ),
                color = badgeColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }

    if (showDiagnosticsDialog) {
        AlertDialog(
            onDismissRequest = { showDiagnosticsDialog = false },
            modifier = Modifier.testTag("gemini_route_diagnostics_dialog"),
            title = { Text("Live Hybrid Gemini Router") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Active Route: ${routeStatus.activeMode.badgeLabel}",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = badgeColor
                    )
                    Text(
                        text = routeStatus.activeMode.modelDescriptor,
                        style = MaterialTheme.typography.bodySmall
                    )
                    HorizontalDivider()
                    Text(
                        text = "Network: ${routeStatus.networkLabel} • AICore Nano Installed: ${if (routeStatus.isAiCoreInstalled) "Yes" else "No"}",
                        style = MaterialTheme.typography.labelMedium
                    )
                    Text(
                        text = "Mid-Stream Failovers: ${routeStatus.midStreamFailoverCount}" +
                            (routeStatus.lastFailoverReason?.let { " ($it)" } ?: ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = routeStatus.preferredOverride == null,
                            onClick = { HybridGeminiRouter.setPreferredRouteOverride(context, null) },
                            label = { Text("Auto", fontSize = 11.sp) },
                            modifier = Modifier.testTag("route_override_auto_chip")
                        )
                        FilterChip(
                            selected = routeStatus.preferredOverride == HybridRouteMode.ON_DEVICE_NANO,
                            onClick = {
                                HybridGeminiRouter.setPreferredRouteOverride(
                                    context,
                                    HybridRouteMode.ON_DEVICE_NANO
                                )
                            },
                            label = { Text("Nano", fontSize = 11.sp) },
                            modifier = Modifier.testTag("route_override_nano_chip")
                        )
                        FilterChip(
                            selected = routeStatus.preferredOverride == HybridRouteMode.LOCAL_ASSIST,
                            onClick = {
                                HybridGeminiRouter.setPreferredRouteOverride(
                                    context,
                                    HybridRouteMode.LOCAL_ASSIST
                                )
                            },
                            label = { Text("Local", fontSize = 11.sp) },
                            modifier = Modifier.testTag("route_override_local_chip")
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showDiagnosticsDialog = false },
                    modifier = Modifier.testTag("gemini_route_dialog_close_button")
                ) {
                    Text("Done")
                }
            }
        )
    }
}

/**
 * Per-session AES-256-GCM (`VXB_E2EE_V1`) Lock Chip + **Verify E2EE** dialog
 * (SHA-256 DEK fingerprint + live round-trip encrypt/decrypt probe).
 */
@Composable
fun SessionE2eeLockChip(
    chatId: Long,
    testTag: String = "chat_session_e2ee_lock_chip",
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    LaunchedEffect(chatId) {
        VoxCryptoVaultManager.ensureInitialized(context)
    }
    val encryptedIds by VoxCryptoVaultManager.encryptedChatIds.collectAsStateWithLifecycle()
    val lockedIds by VoxCryptoVaultManager.lockedChatIds.collectAsStateWithLifecycle()
    val isEncrypted = encryptedIds.contains(chatId)
    val isLocked = lockedIds.contains(chatId)
    var showVerifyDialog by remember { mutableStateOf(false) }
    var latestProbe by remember(chatId) { mutableStateOf<E2eeProbeResult?>(null) }

    val chipColor = when {
        isEncrypted && !isLocked -> Color(0xFF10B981)
        isEncrypted && isLocked -> Color(0xFFF59E0B)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (isEncrypted) chipColor.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
        border = if (isEncrypted) BorderStroke(1.dp, chipColor.copy(alpha = 0.5f)) else null,
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 32.dp)
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(10.dp))
            .clickable {
                latestProbe = VoxCryptoVaultManager.runLiveVerificationProbe(context, chatId)
                showVerifyDialog = true
            }
            .semantics {
                contentDescription = if (isEncrypted) {
                    if (isLocked) "Session E2EE Locked — Tap to Verify or Unlock" else "Session E2EE Active — Tap to Verify"
                } else {
                    "Enable AES-256-GCM Session E2EE"
                }
            }
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = if (isEncrypted) Icons.Default.Lock else Icons.Default.LockOpen,
                contentDescription = null,
                tint = chipColor,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = when {
                    isEncrypted && isLocked -> "LOCKED"
                    isEncrypted -> "E2EE"
                    else -> "E2EE OFF"
                },
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                ),
                color = chipColor
            )
        }
    }

    if (showVerifyDialog) {
        val fingerprint = remember(chatId, encryptedIds, lockedIds) {
            VoxCryptoVaultManager.getDekFingerprintHex(context)
        }
        AlertDialog(
            onDismissRequest = { showVerifyDialog = false },
            modifier = Modifier.testTag("verify_e2ee_dialog"),
            title = { Text("Verify Session E2EE (VXB_E2EE_V1)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Encrypt Session Turns (AES-256-GCM)",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = "Stores VXB_E2EE_V1|<iv>|<cipher> (<= 65,536 chars) in Room v29 & Firestore",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = isEncrypted,
                            onCheckedChange = { enabled ->
                                VoxCryptoVaultManager.setSessionEncrypted(context, chatId, enabled)
                                latestProbe = VoxCryptoVaultManager.runLiveVerificationProbe(context, chatId)
                            },
                            modifier = Modifier.testTag("verify_e2ee_enable_switch")
                        )
                    }

                    if (isEncrypted) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Mask Session Display & Relay (Lock)",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Switch(
                                checked = isLocked,
                                onCheckedChange = { locked ->
                                    VoxCryptoVaultManager.setSessionLocked(chatId, locked)
                                },
                                modifier = Modifier.testTag("verify_e2ee_mask_lock_switch")
                            )
                        }
                    }

                    HorizontalDivider()
                    Text(
                        text = "SHA-256 DEK Fingerprint",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = fingerprint.chunked(8).joinToString(" "),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("verify_e2ee_fingerprint_text")
                    )

                    latestProbe?.let { probe ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("verify_e2ee_probe_card")
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = if (probe.passed) "LIVE PROBE PASSED" else "PROBE FAILED",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.ExtraBold),
                                    color = if (probe.passed) Color(0xFF10B981) else MaterialTheme.colorScheme.error
                                )
                                Text(
                                    text = "${probe.detailMessage} • AAD=${probe.aadBinding}",
                                    style = MaterialTheme.typography.labelSmall
                                )
                                if (probe.envelopePreview.isNotBlank()) {
                                    Text(
                                        text = probe.envelopePreview,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    FilledTonalButton(
                        onClick = {
                            latestProbe = VoxCryptoVaultManager.runLiveVerificationProbe(context, chatId)
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("verify_e2ee_run_probe_button")
                    ) {
                        Text("Run Live Encrypt / Decrypt Probe")
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { showVerifyDialog = false },
                    modifier = Modifier.testTag("verify_e2ee_done_button")
                ) {
                    Text("Close")
                }
            }
        )
    }
}

@Composable
fun OpenInSeparateWindowButton(
    chatId: Long,
    chatTitle: String,
    testTag: String = "chat_open_separate_window_button",
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    IconButton(
        onClick = { launchChatInSeparateWindow(context, chatId, chatTitle) },
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .minimumInteractiveComponentSize()
            .testTag(testTag)
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
            contentDescription = "Open in Separate Window",
            tint = MaterialTheme.colorScheme.primary
        )
    }
}

/**
 * Compact Continuous Hands-Free Auto-Send toggle chip inside the chat mic composer.
 */
@Composable
fun ContinuousHandsFreeComposerChip(
    onToggleContinuous: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val composerState by VoxNeuralVoiceController.composerState.collectAsStateWithLifecycle()
    val active = composerState.isContinuousAutoSendEnabled
    val label = when {
        composerState.isAwaitingPostTtsSettle -> "300ms TTS Settle…"
        active -> "Hands-Free Auto-Send ON"
        else -> "Auto-Send Mic"
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (active) {
            Color(0xFF10B981).copy(alpha = 0.18f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f)
        },
        border = if (active) BorderStroke(1.dp, Color(0xFF10B981).copy(alpha = 0.6f)) else null,
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 32.dp)
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(14.dp))
            .clickable { onToggleContinuous(!active) }
            .semantics {
                contentDescription = "Toggle Continuous Hands-Free Auto-Send Dictation"
            }
            .testTag("composer_continuous_hands_free_chip")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Hearing,
                contentDescription = null,
                tint = if (active) Color(0xFF10B981) else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = if (active) Color(0xFF10B981) else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Persistent Material 3 `NavigationRail` rendered on `>= 600.dp` wide viewports
 * (Lenovo Idea Tab Gen 2, foldables, and Samsung DeX).
 */
@Composable
fun AdaptiveMainNavigationRail(
    currentScreen: Screen,
    activeChatId: Long?,
    onNavigate: (Screen) -> Unit,
    modifier: Modifier = Modifier
) {
    NavigationRail(
        modifier = modifier
            .fillMaxHeight()
            .statusBarsPadding()
            .testTag("adaptive_tablet_navigation_rail"),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Spacer(modifier = Modifier.height(8.dp))
        NavigationRailItem(
            selected = currentScreen is Screen.Home,
            onClick = { onNavigate(Screen.Home) },
            icon = { Icon(Icons.Default.Home, contentDescription = "Home Dashboard") },
            label = { Text("Home", maxLines = 1) },
            modifier = Modifier.testTag("rail_nav_home")
        )
        if (activeChatId != null && activeChatId > 0L) {
            NavigationRailItem(
                selected = currentScreen is Screen.Chat,
                onClick = { onNavigate(Screen.Chat(activeChatId)) },
                icon = { Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = "Active Chat") },
                label = { Text("Chat", maxLines = 1) },
                modifier = Modifier.testTag("rail_nav_chat")
            )
        }
        NavigationRailItem(
            selected = currentScreen is Screen.VoxBridgeStudio,
            onClick = { onNavigate(Screen.VoxBridgeStudio) },
            icon = { Icon(Icons.Default.RecordVoiceOver, contentDescription = "VoxBridge Studio") },
            label = { Text("VoxBridge", maxLines = 1) },
            modifier = Modifier.testTag("rail_nav_voxbridge_studio")
        )
        NavigationRailItem(
            selected = currentScreen is Screen.WakeWordStudio,
            onClick = { onNavigate(Screen.WakeWordStudio) },
            icon = { Icon(Icons.Default.GraphicEq, contentDescription = "Wake Studio") },
            label = { Text("Wake", maxLines = 1) },
            modifier = Modifier.testTag("rail_nav_wake_studio")
        )
        NavigationRailItem(
            selected = currentScreen is Screen.History || currentScreen is Screen.VoiceInteractionHistory,
            onClick = { onNavigate(Screen.History) },
            icon = { Icon(Icons.Default.History, contentDescription = "History") },
            label = { Text("History", maxLines = 1) },
            modifier = Modifier.testTag("rail_nav_history")
        )
        NavigationRailItem(
            selected = currentScreen is Screen.CloudBackupVault,
            onClick = { onNavigate(Screen.CloudBackupVault) },
            icon = { Icon(Icons.Default.CloudDone, contentDescription = "Cloud Vault") },
            label = { Text("Vault", maxLines = 1) },
            modifier = Modifier.testTag("rail_nav_cloud_vault")
        )
        Spacer(modifier = Modifier.weight(1f))
        NavigationRailItem(
            selected = currentScreen is Screen.Settings,
            onClick = { onNavigate(Screen.Settings) },
            icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
            label = { Text("Settings", maxLines = 1) },
            modifier = Modifier.testTag("rail_nav_settings")
        )
        Spacer(modifier = Modifier.height(12.dp))
    }
}
