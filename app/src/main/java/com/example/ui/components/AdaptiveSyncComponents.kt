package com.example.ui.components

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.util.AppSettingsManager
import com.example.util.BridgeAndSyncTelemetryTracker
import com.example.util.RoomFirestoreSyncStatusMonitor
import com.example.util.SyncErrorAndFlushCoordinator
import com.example.voice.AdaptiveSyncBatteryTier
import com.example.voice.AudioStateMediator
import com.example.voice.BatterySaverMonitorWorker
import com.example.voice.VoiceSessionRecoveryPhase
import com.example.voice.WakeAndKeywordCloudSyncEngine
import com.example.voice.WakeBatterySaverUiState

/**
 * Tiny Adaptive Sync battery pill rendered in every TopAppBar beside Sync Status when
 * Adaptive Sync is enabled:
 * - **> 50%** (or charging): Glows **green** (`#10B981`).
 * - **34% – 50%**: Calm **healthy teal** (`#14B8A6`) badge.
 * - **<= 33% (20%–33%)**: Turns **orange** (`#F59E0B`) & unlocks the dismissible Low Power reminder.
 * - **< 20%**: Pulses **red** (`#EF4444`); below 15% or Battery Saver pauses Room-to-Firestore sync.
 */
@Composable
fun AdaptiveSyncTopBarPill(
    modifier: Modifier = Modifier,
    testTag: String = "top_bar_adaptive_sync_pill",
    stateOverride: WakeBatterySaverUiState? = null
) {
    val context = LocalContext.current
    val adaptiveEnabled by AppSettingsManager.adaptiveSyncEnabled.collectAsStateWithLifecycle()
    val liveState by BatterySaverMonitorWorker.batterySaverUiState.collectAsStateWithLifecycle()
    val syncSnapshot by RoomFirestoreSyncStatusMonitor.syncSnapshot.collectAsStateWithLifecycle()
    var showControlDialog by rememberSaveable { mutableStateOf(false) }

    val state = stateOverride ?: liveState
    if (!state.adaptiveSyncEnabled && !adaptiveEnabled && stateOverride == null) return

    val tier = state.adaptiveSyncTier
    val isPulsingRed = tier == AdaptiveSyncBatteryTier.RED_PULSE_BELOW_20 ||
        tier == AdaptiveSyncBatteryTier.PAUSED_CRITICAL_OR_SAVER
    val isGlowingGreen = tier == AdaptiveSyncBatteryTier.GREEN_ABOVE_50

    val pillColor = when (tier) {
        AdaptiveSyncBatteryTier.GREEN_ABOVE_50 -> Color(0xFF10B981)
        AdaptiveSyncBatteryTier.HEALTHY_34_TO_50 -> Color(0xFF14B8A6)
        AdaptiveSyncBatteryTier.ORANGE_LOW_POWER_33 -> Color(0xFFF59E0B)
        AdaptiveSyncBatteryTier.RED_PULSE_BELOW_20,
        AdaptiveSyncBatteryTier.PAUSED_CRITICAL_OR_SAVER -> Color(0xFFEF4444)
    }

    val pulseTransition = rememberInfiniteTransition(label = "adaptiveSyncPillPulse")
    val animAlpha by pulseTransition.animateFloat(
        initialValue = if (isPulsingRed) 0.35f else 0.30f,
        targetValue = if (isPulsingRed) 0.95f else 0.72f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (isPulsingRed) 750 else 1450,
                easing = FastOutSlowInEasing
            ),
            repeatMode = RepeatMode.Reverse
        ),
        label = "adaptiveSyncGlowAlpha"
    )
    val dotScale by pulseTransition.animateFloat(
        initialValue = 0.88f,
        targetValue = if (isPulsingRed) 1.38f else if (isGlowingGreen) 1.18f else 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (isPulsingRed) 750 else 1450,
                easing = FastOutSlowInEasing
            ),
            repeatMode = RepeatMode.Reverse
        ),
        label = "adaptiveSyncDotScale"
    )

    val labelText = when {
        state.isCharging -> "${state.batteryPercent}%⚡"
        tier == AdaptiveSyncBatteryTier.PAUSED_CRITICAL_OR_SAVER && !state.isManualLowBatterySyncOverride ->
            "${state.batteryPercent}%"
        else -> "${state.batteryPercent}%"
    }
    val accessibleDesc = buildString {
        append("Adaptive Sync ")
        append("${state.batteryPercent}% battery. ")
        append(tier.accessibleSummary)
        if (state.isRoomFirestoreSyncPausedByAdaptiveSync) {
            append(". Sync paused; tap for manual Flush and Sync override.")
        }
    }

    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(999.dp))
            .clickable { showControlDialog = true }
            .semantics(mergeDescendants = true) {
                contentDescription = accessibleDesc
                stateDescription = tier.shortBadge
            }
            .testTag(testTag),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = pillColor.copy(alpha = if (isPulsingRed) 0.18f else 0.13f),
            modifier = Modifier.drawBehind {
                val glowAlpha = when {
                    isPulsingRed -> animAlpha * 0.45f
                    isGlowingGreen -> animAlpha * 0.34f
                    else -> 0.25f
                }
                drawRoundRect(
                    color = pillColor.copy(alpha = glowAlpha),
                    cornerRadius = CornerRadius(size.height / 2f, size.height / 2f),
                    style = Stroke(width = if (isPulsingRed || isGlowingGreen) 2.5.dp.toPx() else 1.dp.toPx())
                )
            }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .graphicsLayer {
                            if (isPulsingRed || isGlowingGreen) {
                                scaleX = dotScale
                                scaleY = dotScale
                            }
                        }
                        .clip(CircleShape)
                        .background(pillColor)
                )
                Icon(
                    imageVector = when (tier) {
                        AdaptiveSyncBatteryTier.GREEN_ABOVE_50,
                        AdaptiveSyncBatteryTier.HEALTHY_34_TO_50 -> Icons.Default.Bolt
                        AdaptiveSyncBatteryTier.ORANGE_LOW_POWER_33,
                        AdaptiveSyncBatteryTier.RED_PULSE_BELOW_20 -> Icons.Default.Warning
                        AdaptiveSyncBatteryTier.PAUSED_CRITICAL_OR_SAVER -> Icons.Default.PowerSettingsNew
                    },
                    contentDescription = null,
                    tint = pillColor,
                    modifier = Modifier.size(11.dp)
                )
                Text(
                    text = labelText,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        fontFeatureSettings = "tnum"
                    ),
                    color = pillColor,
                    maxLines = 1
                )
            }
        }
    }

    if (showControlDialog) {
        AdaptiveSyncQuickControlDialog(
            state = state,
            pendingCount = syncSnapshot.totalPendingCount,
            hasSyncError = syncSnapshot.hasRecentSyncError || !state.lastAutoCorrectedErrorSummary.isNullOrBlank(),
            onDismiss = { showControlDialog = false },
            onFlushAndSync = {
                val res = SyncErrorAndFlushCoordinator.triggerManualFlushAndSync(
                    context = context,
                    source = "topbar_pill"
                )
                Toast.makeText(context, res.noticeMessage, Toast.LENGTH_LONG).show()
            },
            onResetOverride = {
                BatterySaverMonitorWorker.resetManualSyncOverride(
                    context = context,
                    reason = "topbar_dialog"
                )
            },
            onResetErrors = {
                SyncErrorAndFlushCoordinator.clearAllErrorsEverywhere(
                    context = context,
                    triggerFlushAfterReset = false,
                    reason = "topbar_dialog_clear"
                )
                Toast.makeText(context, "Sync and transient UI errors cleared.", Toast.LENGTH_SHORT).show()
            }
        )
    }
}

@Composable
private fun AdaptiveSyncQuickControlDialog(
    state: WakeBatterySaverUiState,
    pendingCount: Int,
    hasSyncError: Boolean,
    onDismiss: () -> Unit,
    onFlushAndSync: () -> Unit,
    onResetOverride: () -> Unit,
    onResetErrors: () -> Unit
) {
    val isCriticalOrSaver = (!state.isCharging && state.batteryPercent < BatterySaverMonitorWorker.LOW_BATTERY_PAUSE_THRESHOLD_PCT) ||
        state.isSystemPowerSaveMode
    val tierColor = when (state.adaptiveSyncTier) {
        AdaptiveSyncBatteryTier.GREEN_ABOVE_50 -> Color(0xFF10B981)
        AdaptiveSyncBatteryTier.HEALTHY_34_TO_50 -> Color(0xFF14B8A6)
        AdaptiveSyncBatteryTier.ORANGE_LOW_POWER_33 -> Color(0xFFF59E0B)
        AdaptiveSyncBatteryTier.RED_PULSE_BELOW_20,
        AdaptiveSyncBatteryTier.PAUSED_CRITICAL_OR_SAVER -> Color(0xFFEF4444)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(tierColor)
                )
                Text(
                    text = stringResource(R.string.adaptive_sync_dialog_title),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = tierColor.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, tierColor.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "${state.batteryPercent}% • ${state.adaptiveSyncTier.shortBadge}",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = tierColor
                        )
                        Text(
                            text = state.adaptiveSyncTier.accessibleSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                if (isCriticalOrSaver) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("adaptive_sync_dialog_low_battery_notice")
                    ) {
                        Text(
                            text = stringResource(
                                R.string.adaptive_sync_manual_override_notice_format,
                                state.batteryPercent,
                                pendingCount
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
                val dialogVoiceSession by AudioStateMediator.voiceSessionState.collectAsStateWithLifecycle()
                val dialogRecovery by AudioStateMediator.voiceSessionRecoveryState.collectAsStateWithLifecycle()
                Text(
                    text = "Voice Session: ${dialogVoiceSession.displayLabel} • Auto-Reset: ${dialogRecovery.phase.displayLabel}" +
                        if (dialogRecovery.phase == VoiceSessionRecoveryPhase.RECOVERING) {
                            " (${dialogRecovery.attempt}/${dialogRecovery.maxAttempts})"
                        } else {
                            ""
                        },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("adaptive_sync_dialog_voice_session_status")
                )
                Text(
                    text = "Error Auto-Reset: ${if (state.autoResetErrorCorrectionEnabled) "Enabled" else "Off"} • " +
                        "Auto-Reset Override (<15% / Saver): ${if (state.autoResetOverrideOnLowBatteryEnabled) "Enabled" else "Off"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (hasSyncError) {
                    OutlinedButton(
                        onClick = onResetErrors,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("adaptive_sync_dialog_reset_errors_button")
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Clear")
                    }
                }
                if (state.isManualLowBatterySyncOverride) {
                    OutlinedButton(
                        onClick = onResetOverride,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("adaptive_sync_dialog_reset_override_button")
                    ) {
                        Text("Reset Manual Sync Override")
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onFlushAndSync()
                    onDismiss()
                },
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("adaptive_sync_dialog_flush_sync_button")
            ) {
                Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    if (isCriticalOrSaver) {
                        stringResource(R.string.adaptive_sync_flush_override_button)
                    } else {
                        stringResource(R.string.adaptive_sync_flush_normal_button)
                    }
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("adaptive_sync_dialog_close_button")
            ) {
                Text("Close")
            }
        }
    )
}

/**
 * Global dismissible `'Low Power'` reminder prompt rendered across screens whenever battery
 * drops to `<= 33%` (or Battery Saver is ON) while Adaptive Sync is enabled.
 * Dismissing suppresses the banner for the current drop until battery recovers above 33% or charges.
 */
@Composable
fun GlobalAdaptiveSyncLowPowerBanner(
    modifier: Modifier = Modifier,
    stateOverride: WakeBatterySaverUiState? = null
) {
    val context = LocalContext.current
    val liveState by BatterySaverMonitorWorker.batterySaverUiState.collectAsStateWithLifecycle()
    val state = stateOverride ?: liveState
    var lastManualFlushNotice by rememberSaveable { mutableStateOf<String?>(null) }

    val syncSnapshot by RoomFirestoreSyncStatusMonitor.syncSnapshot.collectAsStateWithLifecycle()
    val telemetry by BridgeAndSyncTelemetryTracker.telemetryState.collectAsStateWithLifecycle()
    val wakeSync by WakeAndKeywordCloudSyncEngine.syncStatus.collectAsStateWithLifecycle()
    val hasSyncError = syncSnapshot.hasRecentSyncError ||
        !telemetry.lastFirestoreSyncSuccess ||
        !wakeSync.lastError.isNullOrBlank() ||
        !state.lastAutoCorrectedErrorSummary.isNullOrBlank()

    val visible = state.adaptiveSyncEnabled && state.isLowPowerReminderPromptVisible
    val isCritical = state.adaptiveSyncTier == AdaptiveSyncBatteryTier.RED_PULSE_BELOW_20 ||
        state.adaptiveSyncTier == AdaptiveSyncBatteryTier.PAUSED_CRITICAL_OR_SAVER
    val accentColor = if (isCritical) Color(0xFFEF4444) else Color(0xFFF59E0B)

    AnimatedVisibility(
        visible = visible || !lastManualFlushNotice.isNullOrBlank(),
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
        modifier = modifier.fillMaxWidth()
    ) {
        Surface(
            color = accentColor.copy(alpha = 0.14f),
            border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f)),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 720.dp)
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .testTag("global_low_power_reminder_banner")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (state.isRoomFirestoreSyncPausedByAdaptiveSync) {
                                "Low Power • Sync Paused (${state.batteryPercent}%)"
                            } else {
                                "Low Power Reminder (${state.batteryPercent}%)"
                            },
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = accentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = when {
                                !lastManualFlushNotice.isNullOrBlank() -> lastManualFlushNotice!!
                                state.isRoomFirestoreSyncPausedByAdaptiveSync ->
                                    "Room ↔ Firestore sync paused (<15% or Battery Saver). Tap Flush to Cloud Now to override manually."
                                state.batteryPercent < BatterySaverMonitorWorker.CRITICAL_RED_PULSE_THRESHOLD_PCT ->
                                    "Battery below 20% — Adaptive Sync pulsing red and preparing to pause Room ↔ Firestore sync."
                                else ->
                                    "Battery at ${state.batteryPercent}% (≤33%). Adaptive Sync is conserving background power."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    IconButton(
                        onClick = {
                            lastManualFlushNotice = null
                            BatterySaverMonitorWorker.dismissLowPowerReminderPrompt(context)
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("global_low_power_banner_dismiss")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.adaptive_sync_low_power_dismiss_cd),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (hasSyncError || !lastManualFlushNotice.isNullOrBlank()) {
                        TextButton(
                            onClick = {
                                lastManualFlushNotice = null
                                SyncErrorAndFlushCoordinator.clearAllErrorsEverywhere(
                                    context = context,
                                    triggerFlushAfterReset = false,
                                    reason = "low_power_banner_clear"
                                )
                                Toast.makeText(context, "Sync and UI errors cleared.", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("global_low_power_banner_clear_errors_button")
                        ) {
                            Text("Clear")
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    TextButton(
                        onClick = {
                            lastManualFlushNotice = null
                            BatterySaverMonitorWorker.dismissLowPowerReminderPrompt(context)
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("global_low_power_banner_dismiss_text_button")
                    ) {
                        Text("Dismiss")
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    OutlinedButton(
                        onClick = {
                            val result = SyncErrorAndFlushCoordinator.triggerManualFlushAndSync(
                                context = context,
                                source = "low_power_banner"
                            )
                            lastManualFlushNotice = result.noticeMessage
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("global_low_power_banner_flush_sync_button")
                    ) {
                        Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Flush to Cloud Now")
                    }
                }
            }
        }
    }
}

/**
 * Full Settings configuration card for Real-Time **Adaptive Sync**, **Auto-Reset Error Correction**,
 * **Automatic Sync Override Reset** on `< 15%` / Battery Saver, and **Manual Flush & Sync** with notice.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AdaptiveSyncSettingsCard(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val batteryUiState by BatterySaverMonitorWorker.batterySaverUiState.collectAsStateWithLifecycle()
    val adaptiveEnabled by AppSettingsManager.adaptiveSyncEnabled.collectAsStateWithLifecycle()
    val autoResetErrors by AppSettingsManager.adaptiveSyncAutoResetErrorEnabled.collectAsStateWithLifecycle()
    val autoResetOverride by AppSettingsManager.autoResetOverrideOnLowBatteryEnabled.collectAsStateWithLifecycle()
    val floatingPillEnabled by AppSettingsManager.adaptiveSyncResetPillEnabled.collectAsStateWithLifecycle()
    val manualOverride by AppSettingsManager.manualLowBatterySyncOverride.collectAsStateWithLifecycle()
    val syncSnapshot by RoomFirestoreSyncStatusMonitor.syncSnapshot.collectAsStateWithLifecycle()
    val telemetry by BridgeAndSyncTelemetryTracker.telemetryState.collectAsStateWithLifecycle()
    val wakeSync by WakeAndKeywordCloudSyncEngine.syncStatus.collectAsStateWithLifecycle()
    val voiceSessionState by AudioStateMediator.voiceSessionState.collectAsStateWithLifecycle()
    val voiceRecoveryState by AudioStateMediator.voiceSessionRecoveryState.collectAsStateWithLifecycle()

    var manualNoticeBanner by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(context) {
        AppSettingsManager.ensureInitialized(context)
        BatterySaverMonitorWorker.refreshBatterySaverStatus(context)
    }

    val tier = batteryUiState.adaptiveSyncTier
    val tierColor = when (tier) {
        AdaptiveSyncBatteryTier.GREEN_ABOVE_50 -> Color(0xFF10B981)
        AdaptiveSyncBatteryTier.HEALTHY_34_TO_50 -> Color(0xFF14B8A6)
        AdaptiveSyncBatteryTier.ORANGE_LOW_POWER_33 -> Color(0xFFF59E0B)
        AdaptiveSyncBatteryTier.RED_PULSE_BELOW_20,
        AdaptiveSyncBatteryTier.PAUSED_CRITICAL_OR_SAVER -> Color(0xFFEF4444)
    }
    val hasSyncError = syncSnapshot.hasRecentSyncError ||
        !telemetry.lastFirestoreSyncSuccess ||
        !wakeSync.lastError.isNullOrBlank()
    val isCriticalOrSaver = (!batteryUiState.isCharging &&
        batteryUiState.batteryPercent < BatterySaverMonitorWorker.LOW_BATTERY_PAUSE_THRESHOLD_PCT) ||
        batteryUiState.isSystemPowerSaveMode

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_adaptive_sync_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(
            1.dp,
            if (adaptiveEnabled) tierColor.copy(alpha = 0.45f)
            else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_adaptive_sync_title),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = stringResource(R.string.settings_adaptive_sync_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = adaptiveEnabled,
                    onCheckedChange = { enabled ->
                        AppSettingsManager.setAdaptiveSyncEnabled(context, enabled)
                        BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("settings_adaptive_sync_switch")
                )
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = tierColor.copy(alpha = 0.11f),
                border = BorderStroke(1.dp, tierColor.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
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
                            text = "Live Pill: ${batteryUiState.batteryPercent}% • ${tier.shortBadge}",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = tierColor,
                            modifier = Modifier.testTag("settings_adaptive_sync_tier_badge")
                        )
                        Text(
                            text = tier.accessibleSummary,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = buildString {
                                append("Voice Session: ${voiceSessionState.displayLabel} • ")
                                append("Auto-Reset: ${voiceRecoveryState.phase.displayLabel}")
                                if (voiceRecoveryState.phase == VoiceSessionRecoveryPhase.RECOVERING) {
                                    append(" (attempt ${voiceRecoveryState.attempt}/${voiceRecoveryState.maxAttempts})")
                                }
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .testTag("settings_adaptive_sync_voice_session_status")
                        )
                    }
                    AdaptiveSyncTopBarPill(testTag = "settings_adaptive_sync_preview_pill")
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_adaptive_sync_auto_error_title),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Text(
                        text = stringResource(R.string.settings_adaptive_sync_auto_error_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = autoResetErrors,
                    onCheckedChange = { enabled ->
                        AppSettingsManager.setAdaptiveSyncAutoResetErrorEnabled(context, enabled)
                        if (enabled) {
                            BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
                        }
                    },
                    enabled = adaptiveEnabled,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("settings_adaptive_sync_auto_reset_error_switch")
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_adaptive_sync_auto_reset_override_title),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Text(
                        text = stringResource(R.string.settings_adaptive_sync_auto_reset_override_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = autoResetOverride,
                    onCheckedChange = { enabled ->
                        AppSettingsManager.setAutoResetOverrideOnLowBatteryEnabled(context, enabled)
                        BatterySaverMonitorWorker.refreshBatterySaverStatus(context)
                    },
                    enabled = adaptiveEnabled,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("settings_adaptive_sync_auto_reset_override_switch")
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_adaptive_sync_pill_toggle_title),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Text(
                        text = stringResource(R.string.settings_adaptive_sync_pill_toggle_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = floatingPillEnabled,
                    onCheckedChange = { enabled ->
                        AppSettingsManager.setAdaptiveSyncResetPillEnabled(context, enabled)
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("settings_adaptive_sync_pill_switch")
                )
            }

            if (!manualNoticeBanner.isNullOrBlank() || isCriticalOrSaver || manualOverride) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (isCriticalOrSaver) {
                        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_adaptive_sync_flush_notice")
                ) {
                    Text(
                        text = manualNoticeBanner ?: when {
                            manualOverride ->
                                "Manual Flush & Sync Override ACTIVE (${batteryUiState.batteryPercent}%). Auto-resets next time battery falls below 15% or Battery Saver activates."
                            isCriticalOrSaver ->
                                "Notice: Battery is ${batteryUiState.batteryPercent}% (<15%) or Battery Saver is ON — Room ↔ Firestore sync is paused. Use Manual Flush & Sync below to override with notice."
                            else -> ""
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        val res = SyncErrorAndFlushCoordinator.triggerManualFlushAndSync(
                            context = context,
                            source = "settings_card"
                        )
                        manualNoticeBanner = res.noticeMessage
                    },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    colors = if (isCriticalOrSaver) {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        )
                    } else {
                        ButtonDefaults.buttonColors()
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("settings_adaptive_sync_manual_flush_button")
                ) {
                    Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        if (isCriticalOrSaver) "Manual Flush & Sync (Override)" else "Flush to Cloud Now"
                    )
                }

                OutlinedButton(
                    onClick = {
                        BatterySaverMonitorWorker.resetManualSyncOverride(
                            context = context,
                            reason = "settings_button"
                        )
                        manualNoticeBanner = "Automatic/manual sync override reset to safe paused posture."
                    },
                    enabled = manualOverride,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("settings_adaptive_sync_reset_override_button")
                ) {
                    Text("Reset Sync Override")
                }

                if (hasSyncError || !batteryUiState.lastAutoCorrectedErrorSummary.isNullOrBlank()) {
                    OutlinedButton(
                        onClick = {
                            SyncErrorAndFlushCoordinator.clearAllErrorsEverywhere(
                                context = context,
                                triggerFlushAfterReset = false,
                                reason = "settings_manual_reset"
                            )
                            manualNoticeBanner = "Sync error state cleared."
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("settings_adaptive_sync_reset_errors_button")
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Clear")
                    }
                }
            }
        }
    }
}
