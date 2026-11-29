package com.example.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FilterAltOff
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.components.BatteryOptimizationWarningBanner
import com.example.voice.BatteryOptimizationStatus
import com.example.voice.VoiceInteractionDateRangePreset
import com.example.voice.VoiceInteractionLogEntry
import com.example.voice.VoiceInteractionStatusFilter
import com.example.voice.VoiceRoutingOutcome
import com.example.voice.WakeWordRoutingEngine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 'Voice Interaction History' screen displaying a structured log of recent wake-word detections
 * and corresponding chat routing actions, with multi-criteria filtering controls (`Success`,
 * `Failure`, `Simulation`, and `Date Range` presets + custom start/end date picker) and an
 * `Export Logs` button to save or share interaction logs as a `.txt` file.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VoiceInteractionHistoryScreen(
    entries: List<VoiceInteractionLogEntry>,
    batteryOptimizationStatus: BatteryOptimizationStatus?,
    onBack: () -> Unit,
    onOpenChat: (Long?) -> Unit,
    onSimulateWakeDetection: () -> Unit,
    onClearHistory: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onShowBatteryDetailsDialog: () -> Unit = {},
    onDismissBatteryBanner: () -> Unit = {},
    onRetriggerWakeEvent: ((VoiceInteractionLogEntry) -> Unit)? = null
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current

    var searchQuery by remember { mutableStateOf("") }
    var selectedStatusFilter by remember { mutableStateOf(VoiceInteractionStatusFilter.ALL) }
    var selectedDatePreset by remember { mutableStateOf(VoiceInteractionDateRangePreset.ALL_TIME) }
    var customStartEpochMs by remember { mutableStateOf<Long?>(null) }
    var customEndEpochMs by remember { mutableStateOf<Long?>(null) }
    var showCustomDateRangePicker by remember { mutableStateOf(false) }
    var showExportLogsDialog by remember { mutableStateOf(false) }
    var statusFeedbackText by remember { mutableStateOf<String?>(null) }
    var pendingExportTextPayload by remember { mutableStateOf("") }

    val saveTxtLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { targetUri ->
        if (targetUri != null && pendingExportTextPayload.isNotEmpty()) {
            val saved = WakeWordRoutingEngine.writeVoiceInteractionLogToUri(
                context = context,
                uri = targetUri,
                reportText = pendingExportTextPayload
            )
            val msg = if (saved) {
                "Saved Voice Interaction Logs (.txt)"
            } else {
                "Failed to write log file"
            }
            statusFeedbackText = msg
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }

    val filteredEntries = remember(
        entries,
        selectedStatusFilter,
        selectedDatePreset,
        customStartEpochMs,
        customEndEpochMs,
        searchQuery
    ) {
        WakeWordRoutingEngine.filterVoiceInteractionHistory(
            entries = entries,
            statusFilter = selectedStatusFilter,
            datePreset = selectedDatePreset,
            customStartEpochMs = customStartEpochMs,
            customEndEpochMs = customEndEpochMs,
            searchQuery = searchQuery
        )
    }

    val totalMatchingCount = filteredEntries.size
    val successCount = filteredEntries.count { VoiceInteractionStatusFilter.SUCCESS.matches(it.routingOutcome) }
    val failureCount = filteredEntries.count { VoiceInteractionStatusFilter.FAILURE.matches(it.routingOutcome) }
    val avgConfidencePct = if (filteredEntries.isNotEmpty()) {
        (filteredEntries.map { it.confidenceScore }.average() * 100.0).toInt()
    } else {
        0
    }

    val hasActiveFilters = selectedStatusFilter != VoiceInteractionStatusFilter.ALL ||
        selectedDatePreset != VoiceInteractionDateRangePreset.ALL_TIME ||
        searchQuery.isNotBlank()

    val shortDateFormat = remember { SimpleDateFormat("MMM d", Locale.getDefault()) }

    if (showCustomDateRangePicker) {
        val dateRangePickerState = rememberDateRangePickerState(
            initialSelectedStartDateMillis = customStartEpochMs,
            initialSelectedEndDateMillis = customEndEpochMs
        )
        DatePickerDialog(
            onDismissRequest = { showCustomDateRangePicker = false },
            confirmButton = {
                Button(
                    onClick = {
                        customStartEpochMs = dateRangePickerState.selectedStartDateMillis
                        customEndEpochMs = dateRangePickerState.selectedEndDateMillis
                            ?: dateRangePickerState.selectedStartDateMillis
                        selectedDatePreset = VoiceInteractionDateRangePreset.CUSTOM
                        showCustomDateRangePicker = false
                    },
                    modifier = Modifier.testTag("voice_history_custom_date_confirm_button")
                ) {
                    Text("Apply Date Range")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showCustomDateRangePicker = false },
                    modifier = Modifier.testTag("voice_history_custom_date_cancel_button")
                ) {
                    Text("Cancel")
                }
            }
        ) {
            DateRangePicker(
                state = dateRangePickerState,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(420.dp)
            )
        }
    }

    if (showExportLogsDialog) {
        val exportReportText = remember(
            entries,
            selectedStatusFilter,
            selectedDatePreset,
            customStartEpochMs,
            customEndEpochMs,
            searchQuery
        ) {
            WakeWordRoutingEngine.buildVoiceInteractionLogTextReport(
                entries = entries,
                statusFilter = selectedStatusFilter,
                datePreset = selectedDatePreset,
                customStartEpochMs = customStartEpochMs,
                customEndEpochMs = customEndEpochMs,
                searchQuery = searchQuery
            )
        }
        val suggestedFileName = remember {
            WakeWordRoutingEngine.buildSuggestedVoiceLogFileName()
        }

        AlertDialog(
            onDismissRequest = { showExportLogsDialog = false },
            modifier = Modifier.testTag("voice_history_export_dialog"),
            icon = {
                Icon(
                    imageVector = Icons.Default.Download,
                    contentDescription = "Export Voice Interaction Logs",
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            title = {
                Text(
                    text = "Export Voice Interaction Logs (.txt)",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Exporting ${filteredEntries.size} of ${entries.size} log entries (Status: ${selectedStatusFilter.displayLabel}, Date Range: ${selectedDatePreset.displayLabel}).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 100.dp, max = 220.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .padding(10.dp)
                                .verticalScroll(rememberScrollState())
                        ) {
                            Text(
                                text = exportReportText,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            WakeWordRoutingEngine.exportVoiceInteractionLogToFile(
                                context = context,
                                reportText = exportReportText,
                                fileName = suggestedFileName
                            )
                            val shareIntent = WakeWordRoutingEngine.createShareVoiceInteractionLogIntent(
                                context = context,
                                reportText = exportReportText
                            )
                            runCatching {
                                context.startActivity(
                                    Intent.createChooser(shareIntent, "Share Voice Interaction Logs (.txt)")
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                            statusFeedbackText = "Opened Share sheet for $suggestedFileName"
                            showExportLogsDialog = false
                        },
                        modifier = Modifier.testTag("voice_history_share_txt_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = "Share TXT Log",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Share Log")
                    }
                    Button(
                        onClick = {
                            pendingExportTextPayload = exportReportText
                            WakeWordRoutingEngine.exportVoiceInteractionLogToFile(
                                context = context,
                                reportText = exportReportText,
                                fileName = suggestedFileName
                            )
                            showExportLogsDialog = false
                            runCatching {
                                saveTxtLauncher.launch(suggestedFileName)
                            }.onFailure {
                                statusFeedbackText = "Exported to $suggestedFileName"
                            }
                        },
                        modifier = Modifier.testTag("voice_history_save_txt_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = "Save as TXT File",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Save as TXT")
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showExportLogsDialog = false },
                    modifier = Modifier.testTag("voice_history_export_cancel_button")
                ) {
                    Text("Close")
                }
            }
        )
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .testTag("voice_interaction_history_screen"),
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("voice_history_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.GraphicEq,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Voice Interaction History",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    TextButton(
                        onClick = { showExportLogsDialog = true },
                        modifier = Modifier.testTag("voice_history_export_logs_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = "Export Logs as Text File",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Export Logs",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                    IconButton(
                        onClick = onSimulateWakeDetection,
                        modifier = Modifier.testTag("voice_history_simulate_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = "Simulate Wake Word Detection"
                        )
                    }
                    IconButton(
                        onClick = {
                            val formatted = WakeWordRoutingEngine.buildVoiceInteractionLogTextReport(
                                entries = entries,
                                statusFilter = selectedStatusFilter,
                                datePreset = selectedDatePreset,
                                customStartEpochMs = customStartEpochMs,
                                customEndEpochMs = customEndEpochMs,
                                searchQuery = searchQuery
                            )
                            val copied = com.example.util.ClipboardHelper.copyPlainText(
                                context = context,
                                label = "Voice Interaction Debug Log",
                                text = formatted
                            )
                            statusFeedbackText = if (copied) {
                                "Copied ${filteredEntries.size} log(s) to clipboard"
                            } else {
                                "Unable to copy log to clipboard"
                            }
                        },
                        modifier = Modifier.testTag("voice_history_copy_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = "Copy Voice Interaction Debug Log"
                        )
                    }
                    IconButton(
                        onClick = onClearHistory,
                        modifier = Modifier.testTag("voice_history_clear_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteSweep,
                            contentDescription = "Clear Voice Interaction History"
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (batteryOptimizationStatus?.isRestricted == true) {
                item(key = "battery_warning_banner") {
                    BatteryOptimizationWarningBanner(
                        statusSummary = batteryOptimizationStatus.statusSummary,
                        onOpenBatterySettings = onOpenBatterySettings,
                        onShowDetailsDialog = onShowBatteryDetailsDialog,
                        onDismiss = onDismissBatteryBanner
                    )
                }
            }

            item(key = "telemetry_summary_card") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("voice_history_summary_card"),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Wake-Word Routing Telemetry",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                if (statusFeedbackText != null) {
                                    Text(
                                        text = statusFeedbackText!!,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            OutlinedButton(
                                onClick = { showExportLogsDialog = true },
                                modifier = Modifier.testTag("voice_history_summary_export_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Download,
                                    contentDescription = "Export Logs",
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Export Logs")
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            SummaryMetricPill(
                                label = "Matching",
                                value = "$totalMatchingCount/${entries.size}",
                                modifier = Modifier.weight(1f)
                            )
                            SummaryMetricPill(
                                label = "Success",
                                value = successCount.toString(),
                                modifier = Modifier.weight(1f)
                            )
                            SummaryMetricPill(
                                label = "Failure",
                                value = failureCount.toString(),
                                modifier = Modifier.weight(1f)
                            )
                            SummaryMetricPill(
                                label = "Avg Conf.",
                                value = "$avgConfidencePct%",
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            item(key = "search_and_filters") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("voice_history_filter_controls_card"),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("voice_history_search_input"),
                            placeholder = { Text("Search wake phrase, chat title, or routing outcome…") },
                            leadingIcon = {
                                Icon(Icons.Default.Search, contentDescription = "Search")
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp)
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Status Filter (Success / Failure)",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (hasActiveFilters) {
                                TextButton(
                                    onClick = {
                                        selectedStatusFilter = VoiceInteractionStatusFilter.ALL
                                        selectedDatePreset = VoiceInteractionDateRangePreset.ALL_TIME
                                        customStartEpochMs = null
                                        customEndEpochMs = null
                                        searchQuery = ""
                                    },
                                    modifier = Modifier.testTag("voice_history_reset_filters_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.FilterAltOff,
                                        contentDescription = "Reset Filters",
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Reset Filters")
                                }
                            }
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            VoiceInteractionStatusFilter.entries.forEach { statusFilter ->
                                val countForStatus = entries.count { statusFilter.matches(it.routingOutcome) }
                                FilterChip(
                                    selected = selectedStatusFilter == statusFilter,
                                    onClick = { selectedStatusFilter = statusFilter },
                                    label = {
                                        Text("${statusFilter.displayLabel} ($countForStatus)")
                                    },
                                    modifier = Modifier.testTag(
                                        "voice_history_filter_${statusFilter.name.lowercase(Locale.ROOT)}"
                                    )
                                )
                            }
                        }

                        Text(
                            text = "Date Range Filter",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            VoiceInteractionDateRangePreset.entries.forEach { preset ->
                                val chipLabel = if (preset == VoiceInteractionDateRangePreset.CUSTOM &&
                                    customStartEpochMs != null
                                ) {
                                    val startStr = shortDateFormat.format(Date(customStartEpochMs!!))
                                    val endStr = shortDateFormat.format(
                                        Date(customEndEpochMs ?: customStartEpochMs!!)
                                    )
                                    "Custom: $startStr – $endStr"
                                } else {
                                    preset.displayLabel
                                }

                                FilterChip(
                                    selected = selectedDatePreset == preset,
                                    onClick = {
                                        if (preset == VoiceInteractionDateRangePreset.CUSTOM) {
                                            showCustomDateRangePicker = true
                                        } else {
                                            selectedDatePreset = preset
                                        }
                                    },
                                    leadingIcon = if (preset == VoiceInteractionDateRangePreset.CUSTOM) {
                                        {
                                            Icon(
                                                imageVector = Icons.Default.CalendarMonth,
                                                contentDescription = "Custom Date Range",
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    label = { Text(chipLabel) },
                                    modifier = Modifier.testTag(
                                        "voice_history_date_${preset.name.lowercase(Locale.ROOT)}"
                                    )
                                )
                            }
                        }
                    }
                }
            }

            if (filteredEntries.isEmpty()) {
                item(key = "empty_voice_history") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("voice_history_empty_state"),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Hearing,
                                contentDescription = "No Voice Interactions Recorded",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(36.dp)
                            )
                            Text(
                                text = if (hasActiveFilters) {
                                    "No Logs Match Selected Filters"
                                } else {
                                    "No Wake-Word Detections Logged Yet"
                                },
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = if (hasActiveFilters) {
                                    "Try switching the Status ('Success' / 'Failure') or Date Range filter, or tap Reset Filters."
                                } else {
                                    "Speak your wake word or tap Simulate below to record a wake-word detection and inspect its chat routing outcome."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (hasActiveFilters) {
                                    OutlinedButton(
                                        onClick = {
                                            selectedStatusFilter = VoiceInteractionStatusFilter.ALL
                                            selectedDatePreset = VoiceInteractionDateRangePreset.ALL_TIME
                                            customStartEpochMs = null
                                            customEndEpochMs = null
                                            searchQuery = ""
                                        }
                                    ) {
                                        Text("Reset Filters")
                                    }
                                }
                                Button(
                                    onClick = onSimulateWakeDetection,
                                    modifier = Modifier.testTag("voice_history_empty_simulate_button")
                                ) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Simulate Wake Word Detection")
                                }
                            }
                        }
                    }
                }
            } else {
                items(
                    items = filteredEntries,
                    key = { it.id }
                ) { entry ->
                    VoiceInteractionLogCard(
                        entry = entry,
                        onOpenChat = { onOpenChat(entry.targetChatId) },
                        onRetrigger = {
                            if (onRetriggerWakeEvent != null) {
                                onRetriggerWakeEvent(entry)
                            } else {
                                com.example.voice.WakeWordVoiceService.simulateWakeWordDetectionFlow(
                                    context = context,
                                    wakePhraseOverride = entry.detectedWakePhrase,
                                    dispatchToDetectionCallbacks = true
                                )
                                Toast.makeText(
                                    context,
                                    "Re-triggered \"${entry.detectedWakePhrase}\"",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun SummaryMetricPill(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                ),
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoiceInteractionLogCard(
    entry: VoiceInteractionLogEntry,
    onOpenChat: () -> Unit,
    onRetrigger: () -> Unit
) {
    val timeFormat = remember { SimpleDateFormat("MMM d, HH:mm:ss.SSS", Locale.getDefault()) }
    val formattedTimestamp = remember(entry.timestampEpochMs) {
        timeFormat.format(Date(entry.timestampEpochMs))
    }
    val confidencePct = (entry.confidenceScore * 100f).toInt()
    val rmsLabel = String.format(Locale.US, "%.1f dB", entry.acousticRmsDb)

    val isSuccess = VoiceInteractionStatusFilter.SUCCESS.matches(entry.routingOutcome)
    val isFailure = VoiceInteractionStatusFilter.FAILURE.matches(entry.routingOutcome)
    val statusCategoryTag = when {
        isSuccess -> "Success"
        isFailure -> "Failure"
        else -> "Simulation"
    }

    val badgeContainerColor = when (entry.routingOutcome) {
        VoiceRoutingOutcome.ROUTED_TO_CHAT -> MaterialTheme.colorScheme.primaryContainer
        VoiceRoutingOutcome.FALLBACK_CHAT -> MaterialTheme.colorScheme.secondaryContainer
        VoiceRoutingOutcome.IN_MEMORY_SIMULATION -> MaterialTheme.colorScheme.tertiaryContainer
        VoiceRoutingOutcome.EMPTY_STATE_BLOCKED,
        VoiceRoutingOutcome.PERMISSION_BLOCKED -> MaterialTheme.colorScheme.errorContainer
    }
    val badgeContentColor = when (entry.routingOutcome) {
        VoiceRoutingOutcome.ROUTED_TO_CHAT -> MaterialTheme.colorScheme.onPrimaryContainer
        VoiceRoutingOutcome.FALLBACK_CHAT -> MaterialTheme.colorScheme.onSecondaryContainer
        VoiceRoutingOutcome.IN_MEMORY_SIMULATION -> MaterialTheme.colorScheme.onTertiaryContainer
        VoiceRoutingOutcome.EMPTY_STATE_BLOCKED,
        VoiceRoutingOutcome.PERMISSION_BLOCKED -> MaterialTheme.colorScheme.onErrorContainer
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("voice_history_entry_${entry.id}"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = "\"${entry.detectedWakePhrase}\"",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = badgeContainerColor
                    ) {
                        Text(
                            text = "$statusCategoryTag • ${entry.routingOutcome.displayLabel}",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = badgeContentColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                Text(
                    text = formattedTimestamp,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Confidence: $confidencePct% ($rmsLabel)",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = MaterialTheme.colorScheme.onSurface
                )
                val targetLabel = if (entry.targetChatId != null) {
                    "Target: ${entry.targetChatTitle ?: "Chat"} (#${entry.targetChatId})"
                } else {
                    "Target: None"
                }
                Text(
                    text = targetLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (!entry.followUpQuery.isNullOrBlank()) {
                Text(
                    text = "Spoken Query: \"${entry.followUpQuery}\"",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            Text(
                text = entry.routingDetail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (entry.batteryRestrictedAtDetection) {
                Text(
                    text = "⚠ Battery Saver / Optimization restriction was active during this detection",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.tertiary
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilledTonalButton(
                    onClick = onRetrigger,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("voice_history_retrigger_${entry.id}")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Re-trigger wake event",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Re-trigger")
                }

                OutlinedButton(
                    onClick = onOpenChat,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("voice_history_open_chat_${entry.id}")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = "Open Chat",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (entry.targetChatId != null) {
                            "Open Chat (${entry.targetChatTitle ?: "#${entry.targetChatId}"})"
                        } else {
                            "Open Chat"
                        }
                    )
                }
            }
        }
    }
}
