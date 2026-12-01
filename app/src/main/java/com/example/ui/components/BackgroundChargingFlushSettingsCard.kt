package com.example.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.firebase.VoiceSessionSnapshotStore
import com.example.sync.BackgroundChargingFlushWorker
import com.example.sync.ChargingFlushOutcome
import com.example.util.AppSettingsManager
import com.example.util.RoomFirestoreSyncStatusMonitor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Material 3 Settings card controlling Background Charging Flush (WorkManager):
 * - Enable/disable charging-only WorkManager sync (immediate + 15-minute periodic sweep).
 * - Configurable Wi-Fi / Unmetered Only network constraint toggle.
 * - Live status badge, pending Room + Voice Session telemetry, manual Offline Cache Mode notice,
 *   and an accessible "Queue Charging Flush" action button.
 */
@Composable
fun BackgroundChargingFlushSettingsCard(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val enabled by AppSettingsManager.backgroundChargingFlushEnabled.collectAsStateWithLifecycle()
    val wifiOnly by AppSettingsManager.backgroundChargingFlushWifiOnly.collectAsStateWithLifecycle()
    val offlineMode by AppSettingsManager.offlineQuestQueueingEnabled.collectAsStateWithLifecycle()
    val flushStatus by BackgroundChargingFlushWorker.statusState.collectAsStateWithLifecycle()
    val syncSnapshot by RoomFirestoreSyncStatusMonitor.syncSnapshot.collectAsStateWithLifecycle()
    val voiceSnapshot by VoiceSessionSnapshotStore.latestSnapshot.collectAsStateWithLifecycle()

    var queueConfirmationBanner by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(context) {
        AppSettingsManager.ensureInitialized(context)
        VoiceSessionSnapshotStore.bindContext(context)
        BackgroundChargingFlushWorker.hydrateStatus(context)
    }

    val accentColor = when {
        !enabled -> MaterialTheme.colorScheme.outline
        offlineMode || flushStatus.lastOutcome == ChargingFlushOutcome.DEFERRED_OFFLINE_MODE ->
            MaterialTheme.colorScheme.tertiary
        flushStatus.lastOutcome == ChargingFlushOutcome.ERROR ->
            MaterialTheme.colorScheme.error
        flushStatus.lastOutcome == ChargingFlushOutcome.FLUSHED ||
            flushStatus.lastOutcome == ChargingFlushOutcome.UP_TO_DATE ->
            MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.secondary
    }

    val statusBadgeText = when {
        !enabled -> "Paused in Settings"
        offlineMode -> "Deferred • Manual Offline Mode"
        flushStatus.lastOutcome == ChargingFlushOutcome.FLUSHED && flushStatus.lastRunAtMs > 0L ->
            "Flushed ${flushStatus.lastTotalFlushedCount} item(s) on charge"
        flushStatus.lastOutcome == ChargingFlushOutcome.DEFERRED_SIGNED_OUT ->
            "Deferred • Sign in with Google to flush"
        flushStatus.lastOutcome == ChargingFlushOutcome.RETRY_SCHEDULED ->
            "Retry scheduled on next charge window"
        flushStatus.lastOutcome == ChargingFlushOutcome.ERROR ->
            "Last flush error • Tap Queue to retry"
        wifiOnly -> "Armed • Charging + Wi-Fi (15m sweep)"
        else -> "Armed • Charging + Any Network (15m sweep)"
    }

    val enableCd = stringResource(R.string.settings_charging_flush_enable_cd)
    val wifiOnlyCd = stringResource(R.string.settings_charging_flush_wifi_only_cd)

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_charging_flush_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(
            width = 1.dp,
            color = if (enabled) accentColor.copy(alpha = 0.42f) else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header row + Master Enable Switch
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.Bolt,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(24.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.settings_charging_flush_title),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.settings_charging_flush_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = enabled,
                    onCheckedChange = { nextEnabled ->
                        BackgroundChargingFlushWorker.applyPreferencesAndReschedule(
                            context = context,
                            enabled = nextEnabled,
                            wifiOnly = wifiOnly
                        )
                        queueConfirmationBanner = if (nextEnabled) {
                            "Charging flush armed (${if (wifiOnly) "Wi-Fi only" else "any network"})"
                        } else {
                            "Charging flush jobs paused"
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .semantics { contentDescription = enableCd }
                        .testTag("settings_charging_flush_enable_switch")
                )
            }

            // Live Status Pill
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = accentColor.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, accentColor.copy(alpha = 0.34f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = when {
                            offlineMode -> Icons.Filled.Warning
                            flushStatus.lastOutcome == ChargingFlushOutcome.FLUSHED -> Icons.Filled.CloudDone
                            else -> Icons.Filled.CloudSync
                        },
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        AnimatedContent(
                            targetState = statusBadgeText,
                            label = "charging_flush_badge_transition"
                        ) { label ->
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = accentColor,
                                modifier = Modifier.testTag("settings_charging_flush_status_badge")
                            )
                        }
                        val pendingVoiceLabel = if (voiceSnapshot?.pendingCloudFlush == true) {
                            "Voice snapshot pending"
                        } else {
                            "Voice snapshot synced"
                        }
                        val lastRunLabel = if (flushStatus.lastRunAtMs > 0L) {
                            val fmt = SimpleDateFormat("HH:mm", Locale.US)
                            "Last run ${fmt.format(Date(flushStatus.lastRunAtMs))}"
                        } else {
                            "Waiting for charger"
                        }
                        Text(
                            text = "${syncSnapshot.totalPendingCount} Room pending • $pendingVoiceLabel • $lastRunLabel",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("settings_charging_flush_stats_text")
                        )
                    }
                }
            }

            // Wi-Fi / Unmetered Only Toggle Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.Wifi,
                        contentDescription = null,
                        tint = if (enabled && wifiOnly) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.settings_charging_flush_wifi_only_title),
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.settings_charging_flush_wifi_only_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = wifiOnly,
                    enabled = enabled,
                    onCheckedChange = { nextWifiOnly ->
                        BackgroundChargingFlushWorker.applyPreferencesAndReschedule(
                            context = context,
                            enabled = enabled,
                            wifiOnly = nextWifiOnly
                        )
                        queueConfirmationBanner = if (nextWifiOnly) {
                            "Rescheduled for charging + Wi-Fi only"
                        } else {
                            "Rescheduled for charging + any network"
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .semantics { contentDescription = wifiOnlyCd }
                        .testTag("settings_charging_flush_wifi_only_switch")
                )
            }

            // Manual Offline Cache Mode deferral notice
            AnimatedVisibility(visible = offlineMode) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.settings_charging_flush_offline_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }

            // Action Button: Queue Charging Flush
            FilledTonalButton(
                onClick = {
                    VoiceSessionSnapshotStore.captureFromLiveRuntime(context = context, markPending = true)
                    val armed = BackgroundChargingFlushWorker.enqueueImmediateChargingFlush(
                        context = context,
                        reason = "settings_manual_queue",
                        replaceExisting = true
                    )
                    queueConfirmationBanner = when {
                        !armed -> "Enable Background Charging Flush first"
                        offlineMode -> "Queued • Will flush after Offline Cache Mode is turned off while charging"
                        wifiOnly -> "Immediate charging flush queued (runs when plugged in on Wi-Fi)"
                        else -> "Immediate charging flush queued (runs as soon as device is plugged in)"
                    }
                },
                enabled = enabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("settings_charging_flush_queue_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.CloudSync,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.settings_charging_flush_queue_button),
                    style = MaterialTheme.typography.labelLarge
                )
            }

            AnimatedVisibility(visible = !queueConfirmationBanner.isNullOrBlank()) {
                Text(
                    text = queueConfirmationBanner.orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("settings_charging_flush_confirmation_text")
                )
            }
        }
    }
}
