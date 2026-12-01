package com.example.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.components.GemiSecondaryBackButton
import com.example.ui.components.rememberAdaptiveTopBarExpandedHeight
import com.example.util.ClipboardHelper
import com.example.util.RoomFirestoreSyncHistoryManager
import com.example.util.RoomFirestoreSyncLogEntry
import com.example.util.RoomFirestoreSyncOutcome
import com.example.util.RoomFirestoreSyncState
import com.example.util.RoomFirestoreSyncStatusMonitor
import com.example.util.RoomFirestoreSyncStatusSnapshot
import com.example.util.SyncBatterySnapshot
import com.example.voice.BatterySaverMonitorWorker
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class HiddenSyncEventFilter(
    val label: String,
    val testTag: String
) {
    ALL("All", "hidden_sync_filter_all"),
    SYNCED("Synced", "hidden_sync_filter_synced"),
    QUEUED_OR_DEFERRED("Queued / Deferred", "hidden_sync_filter_queued"),
    FAILED("Failed", "hidden_sync_filter_failed")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HiddenSyncDiagnosticsScreen(
    onBack: () -> Unit,
    onTriggerSyncNow: () -> Unit = {}
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    LaunchedEffect(context) {
        RoomFirestoreSyncHistoryManager.initialize(context)
        RoomFirestoreSyncStatusMonitor.ensureStarted(context)
        BatterySaverMonitorWorker.refreshBatterySaverStatus(context)
    }

    val syncEvents by RoomFirestoreSyncHistoryManager.syncEvents.collectAsStateWithLifecycle()
    val syncStatusSnapshot by RoomFirestoreSyncStatusMonitor.syncSnapshot.collectAsStateWithLifecycle()
    val batteryUiState by BatterySaverMonitorWorker.batterySaverUiState.collectAsStateWithLifecycle()
    var selectedFilter by rememberSaveable { mutableStateOf(HiddenSyncEventFilter.ALL) }
    var refreshNonce by remember { mutableStateOf(0) }

    val liveBattery = remember(batteryUiState, refreshNonce) {
        RoomFirestoreSyncHistoryManager.captureBatterySnapshot(context)
    }

    val filteredEvents = remember(syncEvents, selectedFilter) {
        when (selectedFilter) {
            HiddenSyncEventFilter.ALL -> syncEvents
            HiddenSyncEventFilter.SYNCED ->
                syncEvents.filter { it.outcome == RoomFirestoreSyncOutcome.SYNCED }
            HiddenSyncEventFilter.QUEUED_OR_DEFERRED ->
                syncEvents.filter {
                    it.outcome == RoomFirestoreSyncOutcome.OFFLINE_QUEUED ||
                        it.outcome == RoomFirestoreSyncOutcome.DEFERRED_AUTH
                }
            HiddenSyncEventFilter.FAILED ->
                syncEvents.filter { it.outcome == RoomFirestoreSyncOutcome.FAILED }
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .testTag("hidden_sync_diagnostics_screen"),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                expandedHeight = rememberAdaptiveTopBarExpandedHeight(),
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                navigationIcon = {
                    GemiSecondaryBackButton(
                        onBack = onBack,
                        testTag = "hidden_sync_diag_back_button",
                        contentDescription = stringResource(R.string.hidden_sync_diag_back_cd),
                        hapticLabel = "Hidden Sync Diagnostics Back"
                    )
                },
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.hidden_sync_diag_title),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(R.string.hidden_sync_diag_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            BatterySaverMonitorWorker.refreshBatterySaverStatus(context)
                            onTriggerSyncNow()
                            refreshNonce++
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("hidden_sync_diag_sync_now_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.hidden_sync_diag_sync_now_cd),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(
                        onClick = {
                            val report = RoomFirestoreSyncHistoryManager.formatDiagnosticReportText(syncEvents)
                            val copied = ClipboardHelper.copyPlainText(
                                context = context,
                                label = "Room-to-Firestore Sync Diagnostics",
                                text = report
                            )
                            Toast.makeText(
                                context,
                                if (copied) "Copied ${syncEvents.size} sync events to clipboard"
                                else "Unable to copy sync log",
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("hidden_sync_diag_copy_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = stringResource(R.string.hidden_sync_diag_copy_cd)
                        )
                    }
                    IconButton(
                        onClick = {
                            RoomFirestoreSyncHistoryManager.clearHistory(context)
                            Toast.makeText(context, "Cleared Room ↔ Firestore sync log", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("hidden_sync_diag_clear_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteSweep,
                            contentDescription = stringResource(R.string.hidden_sync_diag_clear_cd)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding(),
            contentAlignment = Alignment.TopCenter
        ) {
            val isWideScreen = maxWidth >= 600.dp
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 920.dp)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                SyncDiagnosticsOverviewCard(
                    syncSnapshot = syncStatusSnapshot,
                    liveBattery = liveBattery,
                    totalEvents = syncEvents.size,
                    syncedCount = syncEvents.count { it.outcome == RoomFirestoreSyncOutcome.SYNCED },
                    queuedCount = syncEvents.count {
                        it.outcome == RoomFirestoreSyncOutcome.OFFLINE_QUEUED ||
                            it.outcome == RoomFirestoreSyncOutcome.DEFERRED_AUTH
                    },
                    failedCount = syncEvents.count { it.outcome == RoomFirestoreSyncOutcome.FAILED },
                    isWideScreen = isWideScreen
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HiddenSyncEventFilter.entries.forEach { filter ->
                        val count = when (filter) {
                            HiddenSyncEventFilter.ALL -> syncEvents.size
                            HiddenSyncEventFilter.SYNCED ->
                                syncEvents.count { it.outcome == RoomFirestoreSyncOutcome.SYNCED }
                            HiddenSyncEventFilter.QUEUED_OR_DEFERRED ->
                                syncEvents.count {
                                    it.outcome == RoomFirestoreSyncOutcome.OFFLINE_QUEUED ||
                                        it.outcome == RoomFirestoreSyncOutcome.DEFERRED_AUTH
                                }
                            HiddenSyncEventFilter.FAILED ->
                                syncEvents.count { it.outcome == RoomFirestoreSyncOutcome.FAILED }
                        }
                        FilterChip(
                            selected = selectedFilter == filter,
                            onClick = { selectedFilter = filter },
                            label = { Text("${filter.label} ($count)") },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag(filter.testTag)
                        )
                    }
                }

                if (filteredEvents.isEmpty()) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("hidden_sync_diag_empty_state"),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            horizontalAlignment = Alignment.Start
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Sync,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = stringResource(R.string.hidden_sync_diag_empty_title),
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                )
                            }
                            Text(
                                text = stringResource(R.string.hidden_sync_diag_empty_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = {
                                    onTriggerSyncNow()
                                    refreshNonce++
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("hidden_sync_diag_empty_sync_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Sync,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.hidden_sync_diag_trigger_check))
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("hidden_sync_diag_list"),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(
                            items = filteredEvents,
                            key = { it.id }
                        ) { entry ->
                            SyncEventDiagnosticCard(entry = entry)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncDiagnosticsOverviewCard(
    syncSnapshot: RoomFirestoreSyncStatusSnapshot,
    liveBattery: SyncBatterySnapshot,
    totalEvents: Int,
    syncedCount: Int,
    queuedCount: Int,
    failedCount: Int,
    isWideScreen: Boolean
) {
    val isOutOfSync = syncSnapshot.syncState == RoomFirestoreSyncState.OUT_OF_SYNC ||
        syncSnapshot.totalPendingCount > 0 ||
        syncSnapshot.hasRecentSyncError
    val syncAccent = if (isOutOfSync) {
        MaterialTheme.colorScheme.error
    } else {
        Color(0xFF10B981)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("hidden_sync_diag_summary_card"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        if (isWideScreen) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1.2f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SyncParityHeadlineRow(syncSnapshot, syncAccent)
                    Text(
                        text = "Logged: $totalEvents • Synced: $syncedCount • Queued/Deferred: $queuedCount • Failed: $failedCount",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                LiveBatterySnapshotPanel(
                    liveBattery = liveBattery,
                    modifier = Modifier.weight(1f)
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SyncParityHeadlineRow(syncSnapshot, syncAccent)
                Text(
                    text = "Logged: $totalEvents • Synced: $syncedCount • Queued/Deferred: $queuedCount • Failed: $failedCount",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                LiveBatterySnapshotPanel(
                    liveBattery = liveBattery,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun SyncParityHeadlineRow(
    syncSnapshot: RoomFirestoreSyncStatusSnapshot,
    syncAccent: Color
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(syncAccent)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = syncSnapshot.statusSummary,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = syncAccent,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "Pending Room -> Chats ${syncSnapshot.pendingRoomChatsCount}, Msgs ${syncSnapshot.pendingRoomMessagesCount}, Wake ${syncSnapshot.pendingRoomWakeWordsCount}, Ops ${syncSnapshot.pendingNexusOpsCount}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun LiveBatterySnapshotPanel(
    liveBattery: SyncBatterySnapshot,
    modifier: Modifier = Modifier
) {
    val batteryColor = when {
        liveBattery.isCharging -> Color(0xFF10B981)
        liveBattery.isPowerSaveMode || liveBattery.batteryPercent < 15 -> MaterialTheme.colorScheme.error
        liveBattery.batteryPercent < 20 -> Color(0xFFF59E0B)
        else -> MaterialTheme.colorScheme.primary
    }
    val batteryIcon = when {
        liveBattery.isCharging -> Icons.Default.Bolt
        liveBattery.isPowerSaveMode -> Icons.Default.PowerSettingsNew
        liveBattery.batteryPercent < 20 -> Icons.Default.Warning
        else -> Icons.Default.Bolt
    }
    val statusText = buildString {
        append("Current Battery: ${liveBattery.batteryPercent}%")
        append(if (liveBattery.isCharging) " • Charging (${liveBattery.chargeSource})" else " • Discharging")
        if (liveBattery.isPowerSaveMode) append(" • Battery Saver ON")
    }
    Surface(
        modifier = modifier.testTag("hidden_sync_diag_live_battery"),
        shape = RoundedCornerShape(12.dp),
        color = batteryColor.copy(alpha = 0.10f),
        border = BorderStroke(1.dp, batteryColor.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = batteryIcon,
                contentDescription = null,
                tint = batteryColor,
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = batteryColor
                )
                Text(
                    text = "Sync Tier: ${formatThrottleTierLabel(liveBattery.syncThrottleTierName)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SyncEventDiagnosticCard(entry: RoomFirestoreSyncLogEntry) {
    val outcomeColor = when (entry.outcome) {
        RoomFirestoreSyncOutcome.SYNCED -> Color(0xFF10B981)
        RoomFirestoreSyncOutcome.OFFLINE_QUEUED -> Color(0xFFF59E0B)
        RoomFirestoreSyncOutcome.DEFERRED_AUTH -> MaterialTheme.colorScheme.secondary
        RoomFirestoreSyncOutcome.FAILED -> MaterialTheme.colorScheme.error
    }
    val outcomeIcon = when (entry.outcome) {
        RoomFirestoreSyncOutcome.SYNCED -> Icons.Default.CheckCircle
        RoomFirestoreSyncOutcome.OFFLINE_QUEUED -> Icons.Default.CloudUpload
        RoomFirestoreSyncOutcome.DEFERRED_AUTH -> Icons.Default.Schedule
        RoomFirestoreSyncOutcome.FAILED -> Icons.Default.ErrorOutline
    }
    val formattedTime = remember(entry.timestampMs) {
        SimpleDateFormat("HH:mm:ss • MMM d", Locale.US).format(Date(entry.timestampMs))
    }
    val batteryColor = when {
        entry.isCharging -> Color(0xFF10B981)
        entry.isPowerSaveMode || entry.batteryPercent < 15 -> MaterialTheme.colorScheme.error
        entry.batteryPercent < 20 -> Color(0xFFF59E0B)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val batteryIcon = when {
        entry.isCharging -> Icons.Default.Bolt
        entry.isPowerSaveMode -> Icons.Default.PowerSettingsNew
        entry.batteryPercent < 20 -> Icons.Default.Warning
        else -> Icons.Default.Bolt
    }
    val batteryLine = buildString {
        append("Battery at Sync: ${entry.batteryPercent}%")
        append(if (entry.isCharging) " • Charging (${entry.chargeSource})" else " • Discharging (${entry.chargeSource})")
        if (entry.isPowerSaveMode) append(" • Battery Saver ON")
        append(" • ${formatThrottleTierLabel(entry.syncThrottleTierName)}")
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("hidden_sync_event_card_${entry.id}"),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = outcomeIcon,
                        contentDescription = entry.outcome.displayLabel,
                        tint = outcomeColor,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = entry.operation,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = outcomeColor.copy(alpha = 0.14f)
                ) {
                    Text(
                        text = "${entry.outcome.displayLabel} • ${entry.latencyMs}ms",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = outcomeColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            if (entry.summary.isNotBlank()) {
                Text(
                    text = entry.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            if (entry.docPath.isNotBlank()) {
                Text(
                    text = entry.docPath,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (!entry.errorMessage.isNullOrBlank()) {
                Text(
                    text = "Error: ${entry.errorMessage}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("hidden_sync_event_battery_${entry.id}"),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = batteryIcon,
                            contentDescription = "Battery status at sync time",
                            tint = batteryColor,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = batteryLine,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                            color = batteryColor
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = formattedTime,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

private fun formatThrottleTierLabel(rawTier: String): String = when (rawTier) {
    "DEEP_CONSERVATION_120M" -> "Conservation (120m)"
    "THROTTLED_60M" -> "Throttled (60m)"
    "NORMAL_15M" -> "Normal (15m)"
    else -> rawTier
}
