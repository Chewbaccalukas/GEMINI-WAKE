package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.R
import com.example.Screen
import com.example.ui.SessionStatisticsUiState
import com.example.ui.diagnostics.SettingsFilterCategory
import com.example.ui.diagnostics.SettingsSearchMatcher
import com.example.ui.diagnostics.UiRoutingDiagnosticReport
import com.example.ui.diagnostics.UiRoutingDiagnosticScanner
import com.example.util.AppSettingsManager
import com.example.util.BackupExportFormat
import com.example.util.LatencyTelemetryTracker
import com.example.util.StudioStorageLifecycleLogger
import com.example.util.StudioStorageLogHelper
import com.example.util.StudioStorageLogSummary
import com.example.util.VoiceCrashlyticsMonitor
import com.example.util.WakeWordEnvironmentPreset
import com.example.voice.SpeechRecognitionCoordinator
import com.example.voice.VoicePackCloudSyncManager
import com.example.voice.WakeEvaluationOutcome
import com.example.voice.WakeNearMissDiagnosticEntry
import com.example.voice.WakeNearMissDiagnosticsRegistry
import com.example.voice.WakeWordManager
import com.example.voice.WakeWordSimulationDiagnosticReport
import com.example.voice.WakeWordVoiceService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dedicated `'Diagnostics'` UI inside the Settings panel consolidating all log file settings,
 * Studio storage lifecycle logs, session & SpeechRecognizer diagnostic reports, and JSON/CSV/TXT
 * log file export actions.
 */
@Composable
fun SettingsDiagnosticsTabContent(
    sessionStatisticsState: SessionStatisticsUiState? = null,
    onOpenDiagnosticLog: () -> Unit = {},
    onCreateGeneralLogFile: () -> Unit = {},
    onBuildGeneralLogText: (() -> String)? = null,
    onSaveBackupToDevice: (BackupExportFormat) -> Unit = {},
    onShareBackupFile: (BackupExportFormat) -> Unit = {},
    onOpenVoiceHistoryTab: () -> Unit = {},
    onRetriggerVoiceCommand: (com.example.analytics.CommandHistoryRecord) -> Unit = {},
    onSimulateWakeWordFlow: (() -> Unit)? = null,
    activeSimulationReport: WakeWordSimulationDiagnosticReport? = null,
    globalSearchQuery: String = "",
    selectedCategory: SettingsFilterCategory = SettingsFilterCategory.ALL,
    onResetGlobalFilter: (() -> Unit)? = null,
    availableChats: List<com.example.data.model.ChatSession> = emptyList(),
    onFactoryResetSettings: (suspend () -> Unit)? = null,
    onAfterFactoryResetSettings: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showFactoryResetConfirmDialog by remember { mutableStateOf(false) }
    var isFactoryResetInProgress by remember { mutableStateOf(false) }
    var uiRouteReport by remember { mutableStateOf<UiRoutingDiagnosticReport?>(null) }

    val loggingEnabledFlow = remember(context) {
        AppSettingsManager.observeStudioLifecycleLoggingEnabled(context)
    }
    val isLifecycleLoggingEnabled by loggingEnabledFlow.collectAsStateWithLifecycle(
        initialValue = AppSettingsManager.isStudioLifecycleLoggingEnabled(context)
    )

    var refreshNonce by remember { mutableIntStateOf(0) }
    var showStorageLogDialog by remember { mutableStateOf(false) }

    val logStats by produceState(
        initialValue = StudioStorageLogHelper.readSummary(context),
        key1 = refreshNonce,
        key2 = isLifecycleLoggingEnabled
    ) {
        value = withContext(Dispatchers.IO) {
            StudioStorageLogHelper.readSummary(context)
        }
    }

    var pendingExportText by remember { mutableStateOf("") }
    var lastUnifiedLogActionStatus by remember { mutableStateOf<String?>(null) }

    var pendingVoiceGestureExportText by remember { mutableStateOf("") }
    var pendingVoiceGestureExportMime by remember { mutableStateOf("text/plain") }
    val createVoiceGestureDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(pendingVoiceGestureExportMime)
    ) { uri ->
        if (uri != null) {
            val payload = pendingVoiceGestureExportText
            scope.launch(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { os ->
                        os.write(payload.toByteArray(StandardCharsets.UTF_8))
                        os.flush()
                    }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "Voice gesture logs exported successfully!", Toast.LENGTH_SHORT).show()
                    }
                }.onFailure { e ->
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "Export failed: ${e.localizedMessage}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }
    val createTxtDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri != null) {
            val payload = pendingExportText
            scope.launch(Dispatchers.IO) {
                val ok = StudioStorageLogHelper.saveToSafUri(
                    context = context,
                    destinationUri = uri,
                    logTextOverride = payload
                )
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        context,
                        if (ok) "Log file exported successfully!" else "Unable to write log file.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    if (showStorageLogDialog) {
        StudioStorageLogViewerDialog(
            logText = logStats.logText,
            onCopy = {
                StudioStorageLogHelper.copyToClipboard(
                    context = context,
                    logTextOverride = logStats.logText
                )
                Toast.makeText(
                    context,
                    "Studio storage log copied to clipboard!",
                    Toast.LENGTH_SHORT
                ).show()
            },
            onClear = {
                StudioStorageLogHelper.clearLog(context)
                refreshNonce++
                Toast.makeText(
                    context,
                    "Studio storage log cleared.",
                    Toast.LENGTH_SHORT
                ).show()
            },
            onDismiss = { showStorageLogDialog = false },
            onShare = {
                runCatching {
                    context.startActivity(
                        StudioStorageLogHelper.createShareLogFileIntent(
                            context = context,
                            logTextOverride = logStats.logText
                        )
                    )
                }
            }
        )
    }

    val sizeKbFormatted = String.format(Locale.US, "%.1f", logStats.sizeBytes.toDouble() / 1024.0)

    val crashlyticsSnapshot by VoiceCrashlyticsMonitor.telemetrySnapshot.collectAsStateWithLifecycle()

    val showPlayStoreCard = SettingsSearchMatcher.matchesDiagnosticsCard(
        cardTitleAndKeywords = "google play store update readiness versioncode ${BuildConfig.VERSION_CODE} ${BuildConfig.VERSION_NAME} package sdk",
        cardCategories = setOf(SettingsFilterCategory.UI_DISPLAY, SettingsFilterCategory.STORAGE_LOGS),
        query = globalSearchQuery,
        selectedCategory = selectedCategory
    )
    val showCrashlyticsCard = SettingsSearchMatcher.matchesDiagnosticsCard(
        cardTitleAndKeywords = "firebase crashlytics voice stability runtime exceptions non-fatal breadcrumbs toggle sm-n981u",
        cardCategories = setOf(SettingsFilterCategory.VOICE_AUDIO, SettingsFilterCategory.STORAGE_LOGS),
        query = globalSearchQuery,
        selectedCategory = selectedCategory
    )
    val showUiRoutingScannerCard = SettingsSearchMatcher.matchesDiagnosticsCard(
        cardTitleAndKeywords = "ui routing touch target diagnostic scanner 48dp routes tabs drawers side panel galaxy note 20 5g",
        cardCategories = setOf(SettingsFilterCategory.UI_DISPLAY, SettingsFilterCategory.VOICE_AUDIO),
        query = globalSearchQuery,
        selectedCategory = selectedCategory
    )
    val showStorageLifecycleCard = SettingsSearchMatcher.matchesDiagnosticsCard(
        cardTitleAndKeywords = "studio storage lifecycle log settings exports pruning txt retention",
        cardCategories = setOf(SettingsFilterCategory.STORAGE_LOGS),
        query = globalSearchQuery,
        selectedCategory = selectedCategory
    )
    val showSessionMutexCard = SettingsSearchMatcher.matchesDiagnosticsCard(
        cardTitleAndKeywords = "session speechrecognizer diagnostic logs mutex trace wake word simulation general log",
        cardCategories = setOf(SettingsFilterCategory.VOICE_AUDIO, SettingsFilterCategory.STORAGE_LOGS),
        query = globalSearchQuery,
        selectedCategory = selectedCategory
    )
    val showBackupExportCard = SettingsSearchMatcher.matchesDiagnosticsCard(
        cardTitleAndKeywords = "backup chat history voice audit usage statistics exports json csv",
        cardCategories = setOf(SettingsFilterCategory.STORAGE_LOGS, SettingsFilterCategory.VOICE_AUDIO),
        query = globalSearchQuery,
        selectedCategory = selectedCategory
    )
    val showWakeSensitivityAndNearMissCard = SettingsSearchMatcher.matchesDiagnosticsCard(
        cardTitleAndKeywords = "far-field wake sensitivity manual vad silence threshold offset noisy environment near-miss evaluation log copy export gemi jimmy jamie gemma jenny semi alias posture threshold rms",
        cardCategories = setOf(SettingsFilterCategory.VOICE_AUDIO, SettingsFilterCategory.STORAGE_LOGS),
        query = globalSearchQuery,
        selectedCategory = selectedCategory
    )
    val showSilentHudCard = SettingsSearchMatcher.matchesDiagnosticsCard(
        cardTitleAndKeywords = "silent speech latency hud debug overlay telemetry bt builtin wake response stream ttft",
        cardCategories = setOf(SettingsFilterCategory.VOICE_AUDIO, SettingsFilterCategory.UI_DISPLAY),
        query = globalSearchQuery,
        selectedCategory = selectedCategory
    )
    val showBridge60mDashboardCard = SettingsSearchMatcher.matchesDiagnosticsCard(
        cardTitleAndKeywords = "60-minute chrome bridge latency websocket stability firestore sync performance telemetry graph chart probe",
        cardCategories = setOf(SettingsFilterCategory.STORAGE_LOGS, SettingsFilterCategory.UI_DISPLAY, SettingsFilterCategory.NOTIFICATIONS),
        query = globalSearchQuery,
        selectedCategory = selectedCategory
    )
    val showPacketFlowCard = SettingsSearchMatcher.matchesDiagnosticsCard(
        cardTitleAndKeywords = "live packet verification flow d3 websocket bridge firestore sync animated checksum",
        cardCategories = setOf(SettingsFilterCategory.STORAGE_LOGS, SettingsFilterCategory.UI_DISPLAY),
        query = globalSearchQuery,
        selectedCategory = selectedCategory
    )
    val isSilentHudEnabled by AppSettingsManager.silentDebugOverlayEnabled.collectAsStateWithLifecycle()
    val latencySnapshot by LatencyTelemetryTracker.metrics.collectAsStateWithLifecycle()
    val nearMissEntries by WakeNearMissDiagnosticsRegistry.entriesFlow.collectAsStateWithLifecycle()
    val voicePackSyncState by VoicePackCloudSyncManager.syncUiState.collectAsStateWithLifecycle()
    val showVoicePackSyncCard = SettingsSearchMatcher.matchesDiagnosticsCard(
        cardTitleAndKeywords = "offline voice pack cloud sync multi-device persona firestore sync available ${voicePackSyncState.originatingDeviceLabel} ${voicePackSyncState.activeVoicePersona}",
        cardCategories = setOf(SettingsFilterCategory.VOICE_AUDIO, SettingsFilterCategory.STORAGE_LOGS),
        query = globalSearchQuery,
        selectedCategory = selectedCategory
    )
    val showCommandHistory20Card = SettingsSearchMatcher.matchesDiagnosticsCard(
        cardTitleAndKeywords = "command history last 20 voice commands retrigger export json md txt doc pdf",
        cardCategories = setOf(SettingsFilterCategory.VOICE_AUDIO, SettingsFilterCategory.STORAGE_LOGS),
        query = globalSearchQuery,
        selectedCategory = selectedCategory
    )
    val showHardwareMeshCard = SettingsSearchMatcher.matchesDiagnosticsCard(
        cardTitleAndKeywords = "hardware mesh workspace ipc capture_node obsidian quill tellinor agentTasks editorPresence log fault spec decision stage proposal uri spillover",
        cardCategories = setOf(SettingsFilterCategory.VOICE_AUDIO, SettingsFilterCategory.STORAGE_LOGS, SettingsFilterCategory.UI_DISPLAY),
        query = globalSearchQuery,
        selectedCategory = selectedCategory
    )
    val showWorkbenchHealthCheckCard = SettingsSearchMatcher.matchesDiagnosticsCard(
        cardTitleAndKeywords = "workbench health check 1-tap self-test michardwaremutex wakewordvoiceservice datastore profile integrity haptic offset firestore lkg sm-n981u lenovo tb336fu",
        cardCategories = setOf(SettingsFilterCategory.VOICE_AUDIO, SettingsFilterCategory.STORAGE_LOGS, SettingsFilterCategory.UI_DISPLAY),
        query = globalSearchQuery,
        selectedCategory = selectedCategory
    )
    val anyDiagnosticsCardVisible = showWorkbenchHealthCheckCard ||
        showBridge60mDashboardCard ||
        showPacketFlowCard ||
        showPlayStoreCard ||
        showHardwareMeshCard ||
        showVoicePackSyncCard ||
        showCommandHistory20Card ||
        showCrashlyticsCard ||
        showSilentHudCard ||
        showUiRoutingScannerCard ||
        showStorageLifecycleCard ||
        showSessionMutexCard ||
        showBackupExportCard ||
        showWakeSensitivityAndNearMissCard

    LazyColumn(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .testTag("settings_diagnostics_tab_content"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item(key = "settings_factory_reset_card") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("factory_reset_settings_card"),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f)
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "Factory Settings Reset",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Text(
                        text = "Resets audio, voice, calibration, theme, and saved Google/Firebase auth tokens back to defaults. Room SQLite chats, pinned turns, and local attachment/export files remain untouched.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = { showFactoryResetConfirmDialog = true },
                        enabled = !isFactoryResetInProgress,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("factory_reset_settings_button")
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            if (isFactoryResetInProgress) "Resetting Settings…" else "Reset Settings to Defaults"
                        )
                    }
                }
            }
        }
        if (showWorkbenchHealthCheckCard) {
            item(key = "settings_workbench_health_check_card") {
                WorkbenchHealthCheckCard()
            }
        }
        item(key = "settings_all_diagnostic_logs_bundle_card") {
            AllDiagnosticLogsExportCard(
                onBuildSessionReport = onBuildGeneralLogText
            )
        }
        item(key = "settings_haptic_waveform_timeline_card") {
            HapticWaveformAndTimelineCard()
        }
        item(key = "settings_last_ten_voice_commands_card") {
            LastTenVoiceCommandsSummaryCard()
        }
        item(key = "voice_gesture_settings_card") {
            VoiceGestureSettingsCard(
                availableChats = availableChats,
                modifier = Modifier.testTag("settings_voice_gesture_settings_card")
            )
        }
        item(key = "voice_gesture_log_card") {
            VoiceGestureLogCard(
                onExportTxt = {
                    pendingVoiceGestureExportText = com.example.voice.VoiceGestureManager.exportLogsAsTxt()
                    pendingVoiceGestureExportMime = "text/plain"
                    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    createVoiceGestureDocLauncher.launch("gemi_voice_gesture_logs_$stamp.txt")
                },
                onExportMd = {
                    pendingVoiceGestureExportText = com.example.voice.VoiceGestureManager.exportLogsAsMd()
                    pendingVoiceGestureExportMime = "text/markdown"
                    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    createVoiceGestureDocLauncher.launch("gemi_voice_gesture_logs_$stamp.md")
                },
                modifier = Modifier.testTag("settings_voice_gesture_log_card")
            )
        }
        item(key = "voice_diagnostic_rolling_log_card") {
            VoiceDiagnosticRollingLogCard(
                modifier = Modifier.testTag("settings_voice_diagnostic_rolling_log_card")
            )
        }
        item(key = "quick_command_reference_card") {
            QuickCommandReferenceCard(
                modifier = Modifier.testTag("settings_quick_command_reference_card")
            )
        }
        if (showCommandHistory20Card) {
            item(key = "diagnostics_command_history_20_card") {
                DiagnosticsCommandHistory20Card(
                    onRetriggerCommand = onRetriggerVoiceCommand
                )
            }
        }

        if (!anyDiagnosticsCardVisible) {
            item(key = "diagnostics_search_empty_state") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_search_empty_state"),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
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
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(32.dp)
                        )
                        Text(
                            text = "No Diagnostics cards match your filter",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Category: ${selectedCategory.displayLabel}" +
                                if (globalSearchQuery.isNotBlank()) " • Query: \"$globalSearchQuery\"" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (onResetGlobalFilter != null) {
                            FilledTonalButton(
                                onClick = onResetGlobalFilter,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("settings_search_reset_button")
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Reset Search & Filters")
                            }
                        }
                    }
                }
            }
        }

        // =====================================================================
        // 0. 60-Minute Chrome Bridge, WebSocket Stability & Firestore Dashboard
        // =====================================================================
        if (showBridge60mDashboardCard) {
            item(key = "diagnostics_60m_bridge_dashboard_card") {
                SixtyMinuteBridgeAndFirestoreDiagnosticsCard()
            }
        }

        if (showPacketFlowCard) {
            item(key = "diagnostics_animated_packet_flow_card") {
                AnimatedBridgeFirestorePacketFlowCard()
            }
        }

        if (showHardwareMeshCard) {
            item(key = "diagnostics_hardware_mesh_card") {
                HardwareMeshDiagnosticsCard()
            }
        }

        // =====================================================================
        // 0A. UI Routing & Touch-Target Diagnostic Scanner (SM-N981U • 412x915dp)
        // =====================================================================
        if (showUiRoutingScannerCard) {
            item(key = "diagnostics_ui_routing_scanner_card") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_diagnostics_ui_routing_card"),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = stringResource(R.string.diagnostics_ui_routing_title),
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = stringResource(R.string.diagnostics_ui_routing_subtitle),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Button(
                            onClick = {
                                uiRouteReport = UiRoutingDiagnosticScanner.runFullAudit(
                                    activeScreen = Screen.Settings
                                )
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("diagnostics_scan_ui_routes_button")
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.diagnostics_scan_ui_routes_button))
                        }

                        uiRouteReport?.let { report ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(
                                    1.dp,
                                    if (report.allPassed) MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
                                    else MaterialTheme.colorScheme.error
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("diagnostics_ui_routes_report_card")
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = if (report.allPassed) {
                                            "PASS • ${report.passedChecks}/${report.totalChecks} Routes, Tabs & >= 48dp Touch Targets Verified"
                                        } else {
                                            "ISSUES DETECTED • ${report.passedChecks}/${report.totalChecks} Passed"
                                        },
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        color = if (report.allPassed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                        modifier = Modifier.testTag("diagnostics_ui_routes_report_summary")
                                    )
                                    Text(
                                        text = report.deviceProfile,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    report.checks.take(6).forEach { entry ->
                                        Text(
                                            text = "✓ ${entry.componentOrRoute} (${entry.minTouchTargetDp}dp)",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // =====================================================================
        // 0. Google Play Store Update Readiness (v53.0 / versionCode 53)
        // =====================================================================
        if (showPlayStoreCard) item(key = "diagnostics_play_store_readiness_card") {
            val targetSdk = context.applicationInfo?.targetSdkVersion ?: 36
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_diagnostics_play_store_card"),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))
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
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = stringResource(R.string.settings_diagnostics_play_store_title),
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = stringResource(R.string.settings_diagnostics_play_store_subtitle),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text(
                                text = stringResource(R.string.settings_diagnostics_play_store_ready_badge),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "Package: ${BuildConfig.APPLICATION_ID}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.testTag("diagnostics_play_store_package_text")
                            )
                            Text(
                                text = "Version: ${BuildConfig.VERSION_NAME} (versionCode ${BuildConfig.VERSION_CODE}) • Target SDK $targetSdk",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.testTag("diagnostics_play_store_version_text")
                            )
                        }
                    }
                }
            }
        }

        // =====================================================================
        // 0A-2. Multi-Device Offline Voice Pack Cloud Sync (Firestore)
        // =====================================================================
        if (showVoicePackSyncCard) item(key = "diagnostics_voice_pack_cloud_sync_card") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("diagnostics_voice_pack_cloud_sync_card"),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                ),
                border = BorderStroke(
                    width = 1.dp,
                    color = if (voicePackSyncState.hasSyncAvailable) {
                        androidx.compose.ui.graphics.Color(0xFF0EA5E9).copy(alpha = 0.55f)
                    } else {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                    }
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
                                text = stringResource(R.string.voice_pack_sync_card_title),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = stringResource(R.string.voice_pack_sync_card_subtitle),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (voicePackSyncState.hasSyncAvailable) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = androidx.compose.ui.graphics.Color(0xFF0EA5E9).copy(alpha = 0.18f),
                                modifier = Modifier.testTag("diagnostics_voice_pack_sync_available_badge")
                            ) {
                                Text(
                                    text = "${stringResource(R.string.voice_pack_sync_badge)} (${voicePackSyncState.syncAvailablePackIds.size})",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = androidx.compose.ui.graphics.Color(0xFF0284C7),
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        } else {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (voicePackSyncState.isListening) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceContainerHighest
                            ) {
                                Text(
                                    text = if (voicePackSyncState.isListening) "LIVE" else "LOCAL",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = if (voicePackSyncState.isListening) MaterialTheme.colorScheme.onPrimaryContainer
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "Status: ${voicePackSyncState.lastSyncStatus}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.testTag("diagnostics_voice_pack_sync_status_text")
                            )
                            Text(
                                text = "Persona: ${voicePackSyncState.activeVoicePersona.ifBlank { "Default" }} (${voicePackSyncState.regionalLanguageTag}) • Device: ${voicePackSyncState.originatingDeviceLabel.ifBlank { VoicePackCloudSyncManager.resolveDeviceLabel() }}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (voicePackSyncState.hasSyncAvailable) {
                            Button(
                                onClick = {
                                    scope.launch {
                                        val pulled = VoicePackCloudSyncManager.pullMissingSyncedPacks(context)
                                        Toast.makeText(
                                            context,
                                            if (pulled > 0) "Downloaded $pulled synced voice pack(s)" else "Voice packs already synced",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("diagnostics_voice_pack_pull_button")
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.voice_pack_sync_pull_missing))
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                VoicePackCloudSyncManager.pushLocalState(context)
                                Toast.makeText(context, "Voice pack metadata synced", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("diagnostics_voice_pack_sync_now_button")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.voice_pack_sync_now))
                        }
                    }
                }
            }
        }

        // =====================================================================
        // 0B. Firebase Crashlytics & Voice Assistant Stability Telemetry
        // =====================================================================
        if (showCrashlyticsCard) item(key = "diagnostics_crashlytics_stability_card") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_diagnostics_crashlytics_card"),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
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
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.BugReport,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = stringResource(R.string.settings_crashlytics_card_title),
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = stringResource(R.string.settings_crashlytics_card_subtitle),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (crashlyticsSnapshot.collectionEnabled) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHighest
                            }
                        ) {
                            Text(
                                text = if (crashlyticsSnapshot.collectionEnabled) "ACTIVE" else "PAUSED",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = if (crashlyticsSnapshot.collectionEnabled) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                    .testTag("settings_crashlytics_status_badge")
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                VoiceCrashlyticsMonitor.setCollectionEnabled(
                                    context,
                                    !crashlyticsSnapshot.collectionEnabled
                                )
                            }
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = stringResource(R.string.settings_crashlytics_collection_toggle_title),
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                            )
                            Text(
                                text = stringResource(R.string.settings_crashlytics_collection_toggle_subtitle),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = crashlyticsSnapshot.collectionEnabled,
                            onCheckedChange = { enabled ->
                                VoiceCrashlyticsMonitor.setCollectionEnabled(context, enabled)
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("settings_crashlytics_collection_switch")
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(enabled = crashlyticsSnapshot.collectionEnabled) {
                                VoiceCrashlyticsMonitor.setVerboseVoiceLogsEnabled(
                                    context,
                                    !crashlyticsSnapshot.verboseBreadcrumbsEnabled
                                )
                            }
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = stringResource(R.string.settings_crashlytics_verbose_toggle_title),
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                            )
                            Text(
                                text = stringResource(R.string.settings_crashlytics_verbose_toggle_subtitle),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = crashlyticsSnapshot.verboseBreadcrumbsEnabled,
                            enabled = crashlyticsSnapshot.collectionEnabled,
                            onCheckedChange = { enabled ->
                                VoiceCrashlyticsMonitor.setVerboseVoiceLogsEnabled(context, enabled)
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("settings_crashlytics_verbose_switch")
                        )
                    }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("diagnostics_crashlytics_telemetry_summary")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            val loopState = crashlyticsSnapshot.customKeys["voice_loop_state"] ?: "PAUSED_OR_IDLE"
                            val handoffStage = crashlyticsSnapshot.customKeys["wake_handoff_stage"] ?: "IDLE"
                            Text(
                                text = "Non-Fatal Events: ${crashlyticsSnapshot.recordedNonFatalCount} • Breadcrumbs: ${crashlyticsSnapshot.recordedBreadcrumbCount}",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.testTag("diagnostics_crashlytics_counts_text")
                            )
                            Text(
                                text = "Loop: $loopState • Wake Handoff: $handoffStage • v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            crashlyticsSnapshot.recentNonFatals.firstOrNull()?.let { latest ->
                                Text(
                                    text = "Last Non-Fatal: [${latest.component}::${latest.operation}] ${latest.exceptionClass} — ${latest.message}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.testTag("diagnostics_crashlytics_last_nonfatal_text")
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = {
                                val recorded = VoiceCrashlyticsMonitor.recordTestNonFatalDiagnostic()
                                Toast.makeText(
                                    context,
                                    if (recorded != null) {
                                        context.getString(R.string.settings_crashlytics_test_nonfatal_toast)
                                    } else {
                                        "Enable Crashlytics reporting first to record test diagnostics."
                                    },
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            enabled = crashlyticsSnapshot.collectionEnabled,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("diagnostics_crashlytics_test_nonfatal_button")
                        ) {
                            Icon(Icons.Default.BugReport, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.settings_crashlytics_test_nonfatal_button))
                        }

                        OutlinedButton(
                            onClick = {
                                VoiceCrashlyticsMonitor.clearSessionMirror()
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("diagnostics_crashlytics_clear_button")
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }

        // =====================================================================
        // 0C. Silent Speech & Latency Debug HUD Toggle (Zero Toast / Sound)
        // =====================================================================
        if (showSilentHudCard) item(key = "diagnostics_silent_debug_hud_card") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_diagnostics_silent_hud_card"),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                AppSettingsManager.setSilentDebugOverlayEnabled(
                                    context,
                                    !isSilentHudEnabled
                                )
                            }
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Tune,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = stringResource(R.string.settings_silent_debug_hud_title),
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = stringResource(R.string.settings_silent_debug_hud_subtitle),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Switch(
                            checked = isSilentHudEnabled,
                            onCheckedChange = { enabled ->
                                AppSettingsManager.setSilentDebugOverlayEnabled(context, enabled)
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("settings_silent_debug_hud_switch")
                        )
                    }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        val routeTag = latencySnapshot.activeAudioInputRoute.ifBlank { "BUILTIN" }
                        val wakeDelayText = "${latencySnapshot.wakeToStreamDelayConfiguredMs}ms"
                        val ttftText = latencySnapshot.geminiTtftMs?.let { "${it}ms" } ?: "--"
                        Text(
                            text = "Route: [$routeTag] • Post-Wake Delay: $wakeDelayText • Gemini TTFT: $ttftText • Chunks: ${latencySnapshot.geminiChunkCount}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                .testTag("diagnostics_silent_hud_preview_text")
                        )
                    }
                }
            }
        }

        // =====================================================================
        // 1. Studio Storage Lifecycle Log Settings & Exports
        // =====================================================================
        if (showStorageLifecycleCard) item(key = "diagnostics_storage_lifecycle_card") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_diagnostics_storage_log_card"),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Description,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(
                                text = stringResource(R.string.settings_diagnostics_storage_log_title),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = stringResource(R.string.settings_diagnostics_storage_log_subtitle),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "File: files/logs/${StudioStorageLifecycleLogger.LOG_FILE_NAME}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = stringResource(
                                    R.string.settings_diagnostics_log_retention_readout,
                                    logStats.eventCount,
                                    logStats.retainedDayCount,
                                    sizeKbFormatted
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("diagnostics_storage_log_status_text")
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.settings_diagnostics_logging_toggle_title),
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                            )
                            Text(
                                text = stringResource(R.string.settings_diagnostics_logging_toggle_subtitle),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = isLifecycleLoggingEnabled,
                            onCheckedChange = { enabled ->
                                scope.launch {
                                    AppSettingsManager.setStudioLifecycleLoggingEnabled(context, enabled)
                                    refreshNonce++
                                }
                            },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("settings_studio_lifecycle_logging_switch")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                refreshNonce++
                                showStorageLogDialog = true
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("diagnostics_view_storage_log_button")
                        ) {
                            Icon(Icons.Default.Description, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.settings_studio_view_log_button))
                        }

                        OutlinedButton(
                            onClick = {
                                StudioStorageLifecycleLogger.clearLog(context)
                                refreshNonce++
                                Toast.makeText(context, "Studio storage log cleared.", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("diagnostics_clear_storage_log_button")
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.settings_studio_log_clear_button))
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                val text = StudioStorageLifecycleLogger.readLogText(context)
                                    .ifBlank { "No pruning or auto-upload lifecycle events recorded yet.\n" }
                                pendingExportText = text
                                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                                runCatching {
                                    createTxtDocumentLauncher.launch("gemi_studio_storage_lifecycle_$stamp.txt")
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("diagnostics_export_storage_log_button")
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.settings_diagnostics_export_txt_button))
                        }

                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        StudioStorageLogHelper.createShareLogFileIntent(
                                            context = context,
                                            subject = "Gemi Studio Storage Lifecycle Log"
                                        )
                                    )
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("diagnostics_share_storage_log_button")
                        ) {
                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.settings_diagnostics_share_txt_button))
                        }
                    }
                }
            }
        }

        // =====================================================================
        // 2. Session & SpeechRecognizer Diagnostic Logs
        // =====================================================================
        if (showSessionMutexCard) item(key = "diagnostics_session_and_mutex_card") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_diagnostics_session_card"),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.BugReport,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(
                                text = stringResource(R.string.settings_diagnostics_session_card_title),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = stringResource(R.string.settings_diagnostics_session_card_subtitle),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onCreateGeneralLogFile() }
                            .testTag("settings_create_general_log_file_link")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.BugReport,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = "Create a general log file",
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontWeight = FontWeight.Bold,
                                            textDecoration = TextDecoration.Underline
                                        ),
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = "Collects session network, permissions & error diagnostics to clipboard",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = "Copy general session log to clipboard",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }

                    // Unified Build, Session & SpeechRecognizer Trace Log Controls (Copy / Save / Share)
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("diagnostics_unified_log_export_panel")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Unified Diagnostic Log (Build + Session + SR Trace)",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Exports BuildConfig v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), permissions, Crashlytics & SpeechRecognizer trace logs.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilledTonalButton(
                                    onClick = {
                                        val unified = DiagnosticsUnifiedLogExporter.buildUnifiedDiagnosticLog(
                                            context = context,
                                            generalSessionLogProvider = onBuildGeneralLogText
                                        )
                                        val copied = DiagnosticsUnifiedLogExporter.copyUnifiedLogToClipboard(
                                            context = context,
                                            logText = unified
                                        )
                                        lastUnifiedLogActionStatus = if (copied) {
                                            "Copied unified log (${unified.length} chars) to clipboard"
                                        } else {
                                            "Unable to access system clipboard"
                                        }
                                        Toast.makeText(
                                            context,
                                            if (copied) "Unified diagnostic log copied to clipboard!" else "Unable to copy diagnostic log.",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("diagnostics_copy_unified_log_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ContentCopy,
                                        contentDescription = "Copy unified diagnostic log to clipboard",
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Copy Log", style = MaterialTheme.typography.labelMedium)
                                }

                                OutlinedButton(
                                    onClick = {
                                        val unified = DiagnosticsUnifiedLogExporter.buildUnifiedDiagnosticLog(
                                            context = context,
                                            generalSessionLogProvider = onBuildGeneralLogText
                                        )
                                        val savedFile = DiagnosticsUnifiedLogExporter.saveUnifiedLogSnapshotToCache(
                                            context = context,
                                            logText = unified
                                        )
                                        pendingExportText = unified
                                        lastUnifiedLogActionStatus = "Saved snapshot (${savedFile.name}) — ready to export"
                                        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                                        runCatching {
                                            createTxtDocumentLauncher.launch(
                                                "gemi_unified_diagnostics_v${BuildConfig.VERSION_NAME}_$stamp.txt"
                                            )
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("diagnostics_save_unified_log_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Download,
                                        contentDescription = "Save unified diagnostic log file",
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Save Log", style = MaterialTheme.typography.labelMedium)
                                }

                                OutlinedButton(
                                    onClick = {
                                        val unified = DiagnosticsUnifiedLogExporter.buildUnifiedDiagnosticLog(
                                            context = context,
                                            generalSessionLogProvider = onBuildGeneralLogText
                                        )
                                        val shareIntent = DiagnosticsUnifiedLogExporter.createShareUnifiedLogIntent(
                                            context = context,
                                            logText = unified
                                        )
                                        lastUnifiedLogActionStatus = "Opened share sheet (${unified.length} chars)"
                                        runCatching {
                                            context.startActivity(shareIntent)
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("diagnostics_share_unified_log_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Share,
                                        contentDescription = "Share unified diagnostic log",
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Share Log", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                            if (lastUnifiedLogActionStatus != null) {
                                Text(
                                    text = lastUnifiedLogActionStatus!!,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.testTag("diagnostics_unified_log_status_text")
                                )
                            }
                        }
                    }

                    if (onBuildGeneralLogText != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    pendingExportText = onBuildGeneralLogText()
                                    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                                    runCatching {
                                        createTxtDocumentLauncher.launch("gemi_general_session_log_$stamp.txt")
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("diagnostics_export_general_log_button")
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Export Session .txt")
                            }

                            OutlinedButton(
                                onClick = {
                                    val content = onBuildGeneralLogText()
                                    runCatching {
                                        context.startActivity(
                                            StudioStorageLifecycleLogger.createShareTextIntent(
                                                subject = "Gemi General Session Diagnostic Log",
                                                content = content
                                            )
                                        )
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("diagnostics_share_general_log_button")
                            ) {
                                Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Share Session .txt")
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = onOpenDiagnosticLog,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("settings_open_diagnostic_log_card_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.BugReport,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("View SpeechRecognizer Thread & Mutex Trace Log")
                    }

                    if (onSimulateWakeWordFlow != null) {
                        FilledTonalButton(
                            onClick = onSimulateWakeWordFlow,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("diagnostics_simulate_wake_word_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.settings_simulate_wake_word_flow_button))
                        }
                    }

                    if (activeSimulationReport != null) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("diagnostics_wake_simulation_summary")
                        ) {
                            Text(
                                text = "${stringResource(R.string.settings_simulate_wake_word_passed_badge)} • \"${activeSimulationReport.matchedPhrase}\" (${String.format(Locale.US, "%.0f", activeSimulationReport.phraseSimilarityScore * 100f)}%)",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }
            }
        }

        // =====================================================================
        // 3. Backup Chat History, Voice Audit & Usage Statistics Exports
        // =====================================================================
        if (showBackupExportCard) item(key = "diagnostics_backup_and_audit_exports_card") {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_backup_export_card"),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(
                                text = "Backup Chat History & Usage Statistics",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = "Export all chat turns, voice commands, and 7-day wake-word telemetry as JSON or CSV",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (sessionStatisticsState != null) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surface
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text(
                                        text = "7-Day Wake Sessions: ${sessionStatisticsState.wakeTriggeredSessions7d} / ${sessionStatisticsState.totalSessions7d} (${sessionStatisticsState.wakeSessionPercentage7d}%)",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = "All-Time: ${sessionStatisticsState.allTimeSessionsCount} chats • ${sessionStatisticsState.allTimeMessagesCount} turns • ${sessionStatisticsState.allTimeWakeTriggerCount} wake triggers",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { onSaveBackupToDevice(BackupExportFormat.JSON) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("settings_save_json_backup_button")
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Save JSON")
                        }
                        Button(
                            onClick = { onSaveBackupToDevice(BackupExportFormat.CSV) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("settings_save_csv_backup_button")
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Save CSV")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { onShareBackupFile(BackupExportFormat.JSON) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("settings_share_json_backup_button")
                        ) {
                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Share JSON")
                        }
                        OutlinedButton(
                            onClick = { onShareBackupFile(BackupExportFormat.CSV) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("settings_share_csv_backup_button")
                        ) {
                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Share CSV")
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    OutlinedButton(
                        onClick = onOpenVoiceHistoryTab,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("diagnostics_open_voice_history_export_button")
                    ) {
                        Icon(Icons.Default.History, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Open Voice History (.txt Audit Export)")
                    }
                }
            }
        }

        // =====================================================================
        // 4. Far-Field Wake Sensitivity, Environment Preset & Custom Aliases
        // =====================================================================
        if (showWakeSensitivityAndNearMissCard) item(key = "diagnostics_wake_sensitivity_and_aliases_card") {
            WakeSensitivityAndAliasesCard(tagPrefix = "diagnostics")
        }

        // =====================================================================
        // 5. 25-Entry Wake-Word Near-Miss & Evaluation Log
        // =====================================================================
        if (showWakeSensitivityAndNearMissCard) item(key = "diagnostics_wake_near_miss_log_card") {
            WakeNearMissDiagnosticsCard(
                entries = nearMissEntries,
                onClearEntries = { WakeNearMissDiagnosticsRegistry.clear() }
            )
        }
    }

    if (showFactoryResetConfirmDialog) {
        AlertDialog(
            onDismissRequest = { if (!isFactoryResetInProgress) showFactoryResetConfirmDialog = false },
            modifier = Modifier.testTag("factory_reset_confirm_dialog"),
            title = { Text("Reset Settings to Defaults?") },
            text = {
                Text(
                    "All app preferences, acoustic calibration, themes, and saved Google/Firebase auth tokens will reset to factory defaults.\n\nYour local Room chats, pinned turns (`pinned_turns.json`), and saved attachments/exports will NOT be deleted."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (isFactoryResetInProgress) return@Button
                        isFactoryResetInProgress = true
                        showFactoryResetConfirmDialog = false
                        scope.launch {
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    if (onFactoryResetSettings != null) {
                                        onFactoryResetSettings.invoke()
                                    } else {
                                        AppSettingsManager.resetSettingsToDefaultsPreservingChatsAndPins(context)
                                    }
                                }
                            }.onSuccess {
                                onAfterFactoryResetSettings()
                                Toast.makeText(
                                    context,
                                    "Settings, calibration & auth tokens reset. Chats & pins preserved.",
                                    Toast.LENGTH_LONG
                                ).show()
                            }.onFailure { err ->
                                Toast.makeText(
                                    context,
                                    "Factory reset error: ${err.localizedMessage ?: "Unknown error"}",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                            isFactoryResetInProgress = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("factory_reset_confirm_button")
                ) {
                    Text("Reset Defaults")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showFactoryResetConfirmDialog = false },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("factory_reset_cancel_button")
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}

/**
 * Shared Far-Field Wake-Word Sensitivity (`0.40f..0.95f`, default `0.60f`), Environment VAD Preset
 * (`RELAXED_FAR_FIELD`, `BALANCED`, `STRICT`), and Custom Wake Aliases configuration card.
 * Rendered in both Settings Voice section (`tagPrefix = "settings_voice"`) and Diagnostics tab (`tagPrefix = "diagnostics"`).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WakeSensitivityAndAliasesCard(
    tagPrefix: String = "settings_voice",
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val sensitivityThreshold by AppSettingsManager.wakeWordSensitivityThresholdState.collectAsStateWithLifecycle()
    val environmentPreset by AppSettingsManager.wakeWordEnvironmentPresetState.collectAsStateWithLifecycle()
    val manualVadOffsetEnabled by AppSettingsManager.manualVadOffsetEnabledState.collectAsStateWithLifecycle()
    val manualVadTargetDb by AppSettingsManager.manualVadOffsetTargetDbState.collectAsStateWithLifecycle()
    val noiseFloorOffsetDb by AppSettingsManager.ambientNoiseFloorOffsetDbState.collectAsStateWithLifecycle()
    val customAliases by AppSettingsManager.customWakeAliasesState.collectAsStateWithLifecycle()
    var aliasInput by remember { mutableStateOf("") }
    val effectiveVadFloorDb = environmentPreset.minVadRmsDb + if (manualVadOffsetEnabled) noiseFloorOffsetDb else 0f

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("${tagPrefix}_wake_sensitivity_aliases_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Tune,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text(
                        text = stringResource(R.string.wake_sensitivity_card_title),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = stringResource(R.string.wake_sensitivity_card_subtitle),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Environment VAD Preset Chips
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                WakeWordEnvironmentPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = environmentPreset == preset,
                        onClick = {
                            AppSettingsManager.setWakeWordEnvironmentPreset(context, preset)
                        },
                        label = {
                            Text(
                                text = preset.displayLabel,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                            )
                        },
                        modifier = Modifier
                            .testTag("${tagPrefix}_wake_env_chip_${preset.name.lowercase(Locale.US)}")
                            .minimumInteractiveComponentSize()
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    )
                }
            }

            Text(
                text = "Active VAD Gate: >= ${String.format(Locale.US, "%.1f", effectiveVadFloorDb)} dB RMS " +
                    "(Base ${String.format(Locale.US, "%.0f", environmentPreset.minVadRmsDb)} + " +
                    if (manualVadOffsetEnabled) {
                        "Manual Offset +${String.format(Locale.US, "%.0f", noiseFloorOffsetDb)} dB"
                    } else {
                        "Auto Preset"
                    } +
                    ") • ${environmentPreset.displayLabel}",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("${tagPrefix}_wake_vad_gate_readout")
            )

            // Dedicated UI Toggle for Manual VAD Silence Threshold Offset (0..24 dB)
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    1.dp,
                    if (manualVadOffsetEnabled) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                    } else {
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    }
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("${tagPrefix}_wake_manual_vad_offset_container")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                AppSettingsManager.setManualVadOffsetEnabled(
                                    context,
                                    !manualVadOffsetEnabled
                                )
                            }
                            .padding(vertical = 2.dp)
                            .testTag("${tagPrefix}_wake_manual_vad_offset_row"),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.wake_manual_vad_offset_toggle_title),
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = if (manualVadOffsetEnabled) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerHighest
                                    }
                                ) {
                                    Text(
                                        text = if (manualVadOffsetEnabled) {
                                            "+${String.format(Locale.US, "%.0f", noiseFloorOffsetDb)} dB"
                                        } else {
                                            "AUTO"
                                        },
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold
                                        ),
                                        color = if (manualVadOffsetEnabled) {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier
                                            .padding(horizontal = 8.dp, vertical = 2.dp)
                                            .testTag("${tagPrefix}_wake_manual_vad_offset_badge")
                                    )
                                }
                            }
                            Text(
                                text = stringResource(R.string.wake_manual_vad_offset_toggle_subtitle),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = manualVadOffsetEnabled,
                            onCheckedChange = { enabled ->
                                AppSettingsManager.setManualVadOffsetEnabled(context, enabled)
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("${tagPrefix}_wake_manual_vad_offset_switch")
                        )
                    }

                    if (!manualVadOffsetEnabled) {
                        Text(
                            text = "Preset floor active (remembered manual offset: +${String.format(Locale.US, "%.0f", manualVadTargetDb)} dB). Toggle on to manually tune for fans, HVAC, or noisy rooms.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("${tagPrefix}_wake_manual_vad_auto_note")
                        )
                    }

                    AnimatedVisibility(
                        visible = manualVadOffsetEnabled,
                        enter = fadeIn(animationSpec = tween(200)) + expandVertically(animationSpec = tween(220)),
                        exit = fadeOut(animationSpec = tween(160)) + shrinkVertically(animationSpec = tween(180))
                    ) {
                        // Ambient Noise Floor Offset (0..24 dB) for broadband fan / A/C environments
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("${tagPrefix}_wake_noise_floor_offset_section"),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.wake_noise_floor_offset_label,
                                    noiseFloorOffsetDb
                                ),
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                modifier = Modifier.testTag("${tagPrefix}_wake_noise_floor_offset_label")
                            )
                            Text(
                                text = stringResource(R.string.wake_noise_floor_offset_subtitle),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                listOf(0f, 6f, 12f, 18f).forEach { presetOffsetDb ->
                                    val offsetInt = presetOffsetDb.toInt()
                                    FilterChip(
                                        selected = kotlin.math.abs(noiseFloorOffsetDb - presetOffsetDb) < 0.5f,
                                        onClick = {
                                            AppSettingsManager.setAmbientNoiseFloorOffsetDb(context, presetOffsetDb)
                                        },
                                        label = {
                                            Text(
                                                text = if (offsetInt == 0) "+0 dB" else "+$offsetInt dB",
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                                            )
                                        },
                                        modifier = Modifier
                                            .testTag("${tagPrefix}_wake_noise_floor_chip_$offsetInt")
                                            .minimumInteractiveComponentSize()
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    )
                                }
                            }
                            Slider(
                                value = noiseFloorOffsetDb.coerceIn(
                                    AppSettingsManager.MIN_AMBIENT_NOISE_FLOOR_OFFSET_DB,
                                    AppSettingsManager.MAX_AMBIENT_NOISE_FLOOR_OFFSET_DB
                                ),
                                onValueChange = { rawOffset ->
                                    val stepped = kotlin.math.round(rawOffset)
                                        .coerceIn(
                                            AppSettingsManager.MIN_AMBIENT_NOISE_FLOOR_OFFSET_DB,
                                            AppSettingsManager.MAX_AMBIENT_NOISE_FLOOR_OFFSET_DB
                                        )
                                    AppSettingsManager.setAmbientNoiseFloorOffsetDb(context, stepped)
                                },
                                valueRange = AppSettingsManager.MIN_AMBIENT_NOISE_FLOOR_OFFSET_DB..AppSettingsManager.MAX_AMBIENT_NOISE_FLOOR_OFFSET_DB,
                                steps = 23,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("${tagPrefix}_wake_noise_floor_offset_slider")
                                    .minimumInteractiveComponentSize()
                                    .defaultMinSize(minHeight = 48.dp)
                            )
                        }
                    }
                }
            }

            // Sensitivity Threshold Slider (0.40f..0.95f, default 0.60f)
            Text(
                text = stringResource(
                    R.string.wake_sensitivity_slider_label,
                    sensitivityThreshold
                ),
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.testTag("${tagPrefix}_wake_sensitivity_threshold_label")
            )

            Slider(
                value = sensitivityThreshold.coerceIn(
                    AppSettingsManager.MIN_WAKE_WORD_SENSITIVITY_THRESHOLD,
                    AppSettingsManager.MAX_WAKE_WORD_SENSITIVITY_THRESHOLD
                ),
                onValueChange = { updated ->
                    val clamped = updated.coerceIn(
                        AppSettingsManager.MIN_WAKE_WORD_SENSITIVITY_THRESHOLD,
                        AppSettingsManager.MAX_WAKE_WORD_SENSITIVITY_THRESHOLD
                    )
                    AppSettingsManager.setWakeWordSensitivityThreshold(context, clamped)
                },
                valueRange = AppSettingsManager.MIN_WAKE_WORD_SENSITIVITY_THRESHOLD..AppSettingsManager.MAX_WAKE_WORD_SENSITIVITY_THRESHOLD,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("${tagPrefix}_wake_sensitivity_threshold_slider")
                    .minimumInteractiveComponentSize()
                    .defaultMinSize(minHeight = 48.dp)
            )

            // Built-in Phonetic Variants Summary
            Text(
                text = "Built-in Phonetic Variants: ${WakeWordManager.BUILTIN_PHONETIC_WAKE_VARIANTS.joinToString(", ")}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("${tagPrefix}_builtin_phonetic_variants_text")
            )

            // Custom Wake Alias Input + >= 48.dp Add Button
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = aliasInput,
                    onValueChange = { aliasInput = it },
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = stringResource(R.string.wake_custom_alias_placeholder),
                            style = MaterialTheme.typography.bodySmall
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("${tagPrefix}_custom_wake_alias_input")
                )

                FilledTonalButton(
                    onClick = {
                        val cleaned = aliasInput.trim()
                        if (cleaned.length >= 2) {
                            AppSettingsManager.addCustomWakeAlias(context, cleaned)
                            aliasInput = ""
                        }
                    },
                    modifier = Modifier
                        .testTag("${tagPrefix}_custom_wake_alias_add_button")
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.wake_custom_alias_add_button))
                }
            }

            if (customAliases.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    customAliases.sorted().forEach { alias ->
                        val slug = alias.replace(Regex("[^a-z0-9]+"), "_").trim('_')
                        FilterChip(
                            selected = true,
                            onClick = {
                                AppSettingsManager.removeCustomWakeAlias(context, alias)
                            },
                            label = {
                                Text(
                                    text = alias,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                                )
                            },
                            trailingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Remove custom wake alias $alias",
                                    modifier = Modifier.size(14.dp)
                                )
                            },
                            modifier = Modifier
                                .testTag("${tagPrefix}_custom_wake_alias_chip_$slug")
                                .minimumInteractiveComponentSize()
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Displays the bounded 25-entry Wake-Word Near-Miss & Evaluation Log in Settings -> Diagnostics,
 * reporting UI posture (`"Bare Home/Chat"` vs `"Overlay/Shade/Background"`), heard text,
 * confidence vs. threshold, peak RMS dB, and evaluation outcome.
 */
@Composable
fun WakeNearMissDiagnosticsCard(
    entries: List<WakeNearMissDiagnosticEntry>,
    onClearEntries: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
    var nearMissActionStatus by remember { mutableStateOf<String?>(null) }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("diagnostics_near_miss_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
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
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Hearing,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.wake_near_miss_card_title),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = stringResource(R.string.wake_near_miss_card_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Text(
                    text = "${entries.size} / ${WakeNearMissDiagnosticsRegistry.MAX_DIAGNOSTIC_ENTRIES}",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    ),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("diagnostics_near_miss_count_badge")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilledTonalButton(
                    onClick = {
                        val copied = WakeNearMissDiagnosticsRegistry.copyDiagnosticLogToClipboard(context)
                        nearMissActionStatus = if (copied) {
                            "Copied ${entries.size} near-miss entries & VAD JSON summary to clipboard"
                        } else {
                            "Unable to access system clipboard"
                        }
                        Toast.makeText(
                            context,
                            if (copied) "Wake near-miss diagnostic log copied!" else "Unable to copy log.",
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("diagnostics_near_miss_copy_button")
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.wake_near_miss_copy_button),
                        maxLines = 1
                    )
                }

                FilledTonalButton(
                    onClick = {
                        val exportedFile = WakeNearMissDiagnosticsRegistry.saveDiagnosticLogToCache(context)
                        val shareIntent = WakeNearMissDiagnosticsRegistry.createShareDiagnosticLogIntent(context)
                        nearMissActionStatus = "Exported ${entries.size} near-miss entries (${exportedFile.name})"
                        runCatching {
                            context.startActivity(shareIntent)
                        }.onFailure {
                            Toast.makeText(
                                context,
                                "Saved diagnostic log: ${exportedFile.name}",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(0.75f)
                        .testTag("diagnostics_near_miss_export_button")
                        .minimumInteractiveComponentSize()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.wake_near_miss_export_button),
                        maxLines = 1
                    )
                }
            }

            OutlinedButton(
                onClick = {
                    onClearEntries()
                    nearMissActionStatus = "Cleared near-miss diagnostic log"
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("diagnostics_near_miss_clear_button")
                    .minimumInteractiveComponentSize()
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) {
                Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.wake_near_miss_clear_button))
            }

            if (!nearMissActionStatus.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = nearMissActionStatus!!,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                            .testTag("diagnostics_near_miss_action_status_text")
                    )
                }
            }

            if (entries.isEmpty()) {
                Text(
                    text = stringResource(R.string.wake_near_miss_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("diagnostics_near_miss_empty_text")
                )
            } else {
                entries.take(WakeNearMissDiagnosticsRegistry.MAX_DIAGNOSTIC_ENTRIES).forEachIndexed { index, entry ->
                    val badgeColor = when (entry.outcome) {
                        WakeEvaluationOutcome.MATCHED -> MaterialTheme.colorScheme.primary
                        WakeEvaluationOutcome.NEAR_MISS -> MaterialTheme.colorScheme.tertiary
                        WakeEvaluationOutcome.BELOW_VAD_RMS -> MaterialTheme.colorScheme.error
                        WakeEvaluationOutcome.REJECTED -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("diagnostics_near_miss_entry_$index")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${timeFormatter.format(Date(entry.timestampEpochMs))} • ${entry.uiPosture}",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = entry.outcome.displayBadge,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = badgeColor
                                )
                            }
                            Text(
                                text = "Heard: \"${entry.heardText}\" -> \"${entry.matchedOrClosestPhrase}\"",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Conf ${(entry.confidenceScore * 100f).toInt()}% vs Thr ${(entry.threshold * 100f).toInt()}% • Peak ${String.format(Locale.US, "%.1f", entry.peakRmsDb)} dB",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Builds, copies to clipboard, saves to `cacheDir/exports/`, and creates a zero-permission
 * `FileProvider` share chooser `Intent` for the unified Gemi diagnostic report combining:
 * 1. `BuildConfig` & Play Store Readiness (`APPLICATION_ID`, `VERSION_NAME`, `VERSION_CODE`, Room Schema v29)
 * 2. General Session & Permission Telemetry
 * 3. Crashlytics & SpeechRecognizer / WakeWordVoiceService Trace Breadcrumbs
 * 4. Wake Near-Miss & Studio Storage Lifecycle Summary
 */
object DiagnosticsUnifiedLogExporter {

    const val UNIFIED_EXPORT_FILE_NAME = "gemi_unified_diagnostics.txt"

    fun buildUnifiedDiagnosticLog(
        context: Context,
        generalSessionLogProvider: (() -> String)? = null
    ): String {
        val nowFormatted = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
            .format(Date(System.currentTimeMillis()))
        val targetSdk = context.applicationInfo?.targetSdkVersion ?: 36
        val crashlyticsSnap = VoiceCrashlyticsMonitor.telemetrySnapshot.value
        val nearMissEntries = WakeNearMissDiagnosticsRegistry.entriesFlow.value
        val storageSummary = runCatching { StudioStorageLogHelper.readSummary(context) }.getOrNull()
        val sessionSection = generalSessionLogProvider?.invoke()?.trim().orEmpty()

        return buildString {
            appendLine("=== GEMI UNIFIED DIAGNOSTIC LOG REPORT ===")
            appendLine("Generated At: $nowFormatted")
            appendLine()
            appendLine("=== 1. BUILDCONFIG & RELEASE READINESS ===")
            appendLine("Application ID: ${BuildConfig.APPLICATION_ID}")
            appendLine("Version: ${BuildConfig.VERSION_NAME} (versionCode ${BuildConfig.VERSION_CODE})")
            appendLine("Build Type: ${BuildConfig.BUILD_TYPE} | Target SDK: $targetSdk | Room Schema: v29")
            appendLine("External SR Active: ${WakeWordVoiceService.isExternalSpeechRecognizerActive.value} | Keyword Loop Active: ${WakeWordVoiceService.isKeywordLoopActiveGlobal.value}")
            appendLine()
            val healthCheckReport = WorkbenchHealthCheckRunner.latestReport.value
                ?: WorkbenchHealthCheckRunner.runHealthCheck(context)
            appendLine("=== 1B. WORKBENCH 5-SUBSYSTEM HEALTH CHECK MATRIX ===")
            appendLine(
                "Overall Status: ${if (healthCheckReport.allPassed) "PASS" else "ATTENTION"} " +
                    "(${healthCheckReport.passedCount}/${healthCheckReport.totalCount}) • Elapsed: ${healthCheckReport.elapsedMs}ms"
            )
            healthCheckReport.checks.forEach { check ->
                appendLine("  [${if (check.passed) "PASS" else "WARN"}] ${check.subsystemName}: ${check.detail}")
            }
            appendLine()
            appendLine("=== 2. SESSION & PERMISSION TELEMETRY ===")
            if (sessionSection.isNotBlank()) {
                appendLine(sessionSection)
            } else {
                val audioGranted = androidx.core.content.ContextCompat.checkSelfPermission(
                    context,
                    android.Manifest.permission.RECORD_AUDIO
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                appendLine("RECORD_AUDIO Permission: ${if (audioGranted) "GRANTED" else "DENIED"}")
                appendLine("(Standalone Diagnostics session — attach MainViewModel for live chat/relay counters)")
            }
            appendLine()
            appendLine("=== 3. CRASHLYTICS & SPEECHRECOGNIZER TRACE BREADCRUMBS ===")
            appendLine(
                "Collection Enabled: ${crashlyticsSnap.collectionEnabled} | Verbose Breadcrumbs: ${crashlyticsSnap.verboseBreadcrumbsEnabled} | " +
                    "Non-Fatals: ${crashlyticsSnap.recordedNonFatalCount} | Breadcrumbs: ${crashlyticsSnap.recordedBreadcrumbCount}"
            )
            if (crashlyticsSnap.customKeys.isNotEmpty()) {
                appendLine("--- Custom Keys ---")
                crashlyticsSnap.customKeys.entries.sortedBy { it.key }.forEach { (k, v) ->
                    appendLine("  $k = $v")
                }
            }
            if (crashlyticsSnap.recentNonFatals.isNotEmpty()) {
                appendLine("--- Recent Non-Fatal Anomalies ---")
                crashlyticsSnap.recentNonFatals.take(15).forEachIndexed { idx, entry ->
                    appendLine("  #${idx + 1} [${entry.formattedTimestamp}] ${entry.component}::${entry.operation} (${entry.exceptionClass}): ${entry.message}")
                }
            }
            val srTraceEntries = SpeechRecognitionCoordinator.getLatestSrTraceRingBufferSnapshot()
            if (srTraceEntries.isNotEmpty()) {
                appendLine("--- [SR-Trace] Ring Buffer (${srTraceEntries.size}/${SpeechRecognitionCoordinator.MAX_DIAGNOSTIC_REPORT_ENTRIES}) ---")
                srTraceEntries.forEachIndexed { idx, traceLine ->
                    appendLine("  #${idx + 1} $traceLine")
                }
            }
            if (crashlyticsSnap.recentBreadcrumbs.isNotEmpty()) {
                appendLine("--- Recent SR & Audio Focus Breadcrumbs ---")
                crashlyticsSnap.recentBreadcrumbs.takeLast(40).forEachIndexed { idx, crumb ->
                    appendLine("  #${idx + 1} $crumb")
                }
            } else if (srTraceEntries.isEmpty()) {
                appendLine("(No SpeechRecognizer or Crashlytics breadcrumbs recorded yet)")
            }
            appendLine()
            appendLine("=== 4. WAKE NEAR-MISS & STUDIO STORAGE SUMMARY ===")
            appendLine("Near-Miss Entries: ${nearMissEntries.size}")
            nearMissEntries.take(10).forEachIndexed { idx, nm ->
                appendLine(
                    "  NearMiss #${idx + 1}: outcome=${nm.outcome.name} heard=\"${nm.heardText}\" " +
                        "conf=${(nm.confidenceScore * 100f).toInt()}% thr=${(nm.threshold * 100f).toInt()}%"
                )
            }
            if (storageSummary != null) {
                appendLine(
                    "Studio Lifecycle Log: events=${storageSummary.eventCount}, days=${storageSummary.retainedDayCount}, bytes=${storageSummary.sizeBytes}"
                )
            }
        }.trimEnd().take(SpeechRecognitionCoordinator.MAX_CLIPBOARD_CHARS)
    }

    fun copyUnifiedLogToClipboard(context: Context, logText: String): Boolean {
        val bounded = com.example.util.ClipboardHelper.boundForClipboard(
            logText,
            SpeechRecognitionCoordinator.MAX_CLIPBOARD_CHARS
        )
        return com.example.util.ClipboardHelper.copyPlainText(
            context = context,
            label = "Gemi Unified Diagnostics Log v${BuildConfig.VERSION_NAME}",
            text = bounded,
            maxChars = SpeechRecognitionCoordinator.MAX_CLIPBOARD_CHARS
        )
    }

    fun saveUnifiedLogSnapshotToCache(context: Context, logText: String): File {
        val appContext = context.applicationContext ?: context
        val exportDir = File(appContext.cacheDir, StudioStorageLogHelper.EXPORT_CACHE_SUBDIR).apply {
            if (!exists()) mkdirs()
        }
        val targetFile = File(exportDir, UNIFIED_EXPORT_FILE_NAME)
        targetFile.writeText(
            logText.take(SpeechRecognitionCoordinator.MAX_CLIPBOARD_CHARS),
            StandardCharsets.UTF_8
        )
        return targetFile
    }

    fun createShareUnifiedLogIntent(context: Context, logText: String): Intent {
        val savedFile = saveUnifiedLogSnapshotToCache(context, logText)
        val bodyText = savedFile.readText(StandardCharsets.UTF_8)
        val subject = "Gemi v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) Unified Diagnostic Log"
        val contentUri = runCatching { StudioStorageLogHelper.getFileProviderUri(context, savedFile) }.getOrNull()

        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, bodyText)
            if (contentUri != null) {
                putExtra(Intent.EXTRA_STREAM, contentUri)
                clipData = ClipData.newRawUri(subject, contentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        return Intent.createChooser(sendIntent, subject).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (contentUri != null) {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }
}

/**
 * Diagnostic UI card displaying the contents of the local filesDir rolling voice log in real-time,
 * real-time counter cards for ERROR_RECOGNIZER_BUSY (8) and ERROR_NO_MATCH (7), and Copy, Share,
 * Export, and Reset actions.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceDiagnosticRollingLogCard(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val eventCounts by com.example.util.VoiceDiagnosticLogManager.eventCountsState.collectAsStateWithLifecycle()
    var refreshNonce by remember { mutableIntStateOf(0) }
    var autoRefreshEnabled by remember { mutableStateOf(false) }
    var selectedFilter by remember { mutableStateOf("ALL") }

    // Auto-refresh ticker every 5 seconds when enabled
    androidx.compose.runtime.LaunchedEffect(autoRefreshEnabled) {
        if (autoRefreshEnabled) {
            while (true) {
                kotlinx.coroutines.delay(5000L)
                refreshNonce++
            }
        }
    }

    val rollingLogText = remember(refreshNonce, eventCounts, selectedFilter) {
        com.example.util.VoiceDiagnosticLogManager.readFilteredRollingLog(context, selectedFilter)
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.3f))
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
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.BugReport,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "SpeechRecognizer Rolling Voice Log & Error Monitor",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Tracks ERROR_RECOGNIZER_BUSY (8) & ERROR_NO_MATCH (7)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Auto-refresh toggle switch + status in top header section above error counters
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Auto-Refresh (5s ticker)",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                )
                Switch(
                    checked = autoRefreshEnabled,
                    onCheckedChange = { autoRefreshEnabled = it },
                    modifier = Modifier
                        .testTag("diagnostics_voice_autorefresh_switch")
                        .minimumInteractiveComponentSize()
                )
            }

            // Filter toggle chips (ALL vs BUSY vs NO_MATCH)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf("ALL" to "All Events", "BUSY" to "BUSY (8)", "NO_MATCH" to "NO_MATCH (7)").forEach { (key, label) ->
                    FilterChip(
                        selected = selectedFilter.equals(key, ignoreCase = true),
                        onClick = { selectedFilter = key },
                        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                        modifier = Modifier
                            .testTag("diagnostics_voice_filter_${key.lowercase()}")
                            .minimumInteractiveComponentSize()
                            .defaultMinSize(minHeight = 48.dp)
                    )
                }
            }

            // Real-time counter cards for ERROR_RECOGNIZER_BUSY (8) and ERROR_NO_MATCH (7)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f)),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "BUSY (8)",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.error
                        )
                        Text(
                            text = "${eventCounts.first}",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            ),
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("diagnostics_error_busy_count")
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.4f)),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "NO_MATCH (7)",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.tertiary
                        )
                        Text(
                            text = "${eventCounts.second}",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            ),
                            color = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.testTag("diagnostics_error_nomatch_count")
                        )
                    }
                }
            }

            // Responsive FlowRow with minimum 48dp touch targets for Copy, Share, TXT, CSV, Reset
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = {
                        val copied = com.example.util.VoiceDiagnosticLogManager.copyReportToClipboard(context)
                        Toast.makeText(
                            context,
                            if (copied) "Voice diagnostic report copied to clipboard!" else "Failed to copy report.",
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 100.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("diagnostics_voice_copy_button")
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Copy")
                }

                FilledTonalButton(
                    onClick = {
                        runCatching {
                            val intent = com.example.util.VoiceDiagnosticLogManager.createShareReportIntent(context)
                            context.startActivity(intent)
                        }.onFailure { e ->
                            Toast.makeText(context, "Share failed: ${e.localizedMessage}", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 100.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("diagnostics_voice_share_button")
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Share")
                }

                FilledTonalButton(
                    onClick = {
                        scope.launch(Dispatchers.IO) {
                            val savedFilename = com.example.util.VoiceDiagnosticLogManager.exportSnapshotToPublicDownloads(context)
                            withContext(Dispatchers.Main) {
                                Toast.makeText(
                                    context,
                                    if (savedFilename != null) "Exported: $savedFilename" else "Export failed.",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 100.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("diagnostics_voice_export_button")
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("TXT")
                }

                FilledTonalButton(
                    onClick = {
                        scope.launch(Dispatchers.IO) {
                            val savedCsv = com.example.util.VoiceDiagnosticLogManager.exportSnapshotToCsv(context)
                            withContext(Dispatchers.Main) {
                                Toast.makeText(
                                    context,
                                    if (savedCsv != null) "Exported CSV: $savedCsv" else "CSV Export failed.",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 100.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("diagnostics_voice_export_csv_button")
                ) {
                    Icon(Icons.Default.Description, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("CSV")
                }

                OutlinedButton(
                    onClick = {
                        com.example.util.VoiceDiagnosticLogManager.resetCountersAndLog(context)
                        refreshNonce++
                        Toast.makeText(context, "Voice diagnostic log & counters reset.", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 100.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("diagnostics_voice_reset_button")
                ) {
                    Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Reset")
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
            ) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp)
                        .testTag("diagnostics_voice_rolling_log_list"),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    item {
                        Text(
                            text = rollingLogText,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.testTag("diagnostics_voice_rolling_log_content")
                        )
                    }
                }
            }
        }
    }
}

data class WorkbenchSubsystemCheck(
    val subsystemId: String,
    val subsystemName: String,
    val passed: Boolean,
    val detail: String
)

data class WorkbenchHealthCheckReport(
    val checks: List<WorkbenchSubsystemCheck>,
    val elapsedMs: Long,
    val timestampMs: Long = System.currentTimeMillis()
) {
    val totalCount: Int get() = checks.size
    val passedCount: Int get() = checks.count { it.passed }
    val allPassed: Boolean get() = checks.isNotEmpty() && checks.all { it.passed }
}

/**
 * Fast, non-blocking (< 50ms) 5-subsystem self-test auditing:
 * 1. `MicHardwareMutex` lock contention state
 * 2. `WakeWordVoiceService` binding & settle-buffer invariant (`300ms`)
 * 3. `DataStore` hardware profile envelope & finite parameter integrity
 * 4. `HapticLightPreferenceRepository` & `AudioStateMediator` canonical route offset (`-100..300ms`)
 * 5. `Firestore` Cloud LKG sync status & 26-key `device_profiles` lock parity
 */
object WorkbenchHealthCheckRunner {
    private val _latestReport = kotlinx.coroutines.flow.MutableStateFlow<WorkbenchHealthCheckReport?>(null)
    val latestReport: kotlinx.coroutines.flow.StateFlow<WorkbenchHealthCheckReport?> = _latestReport

    fun resetForTest() {
        _latestReport.value = null
    }

    fun runHealthCheck(context: Context? = null): WorkbenchHealthCheckReport {
        val startNs = System.nanoTime()

        // 1. MicHardwareMutex
        val mutexLocked = com.example.profile.MicHardwareMutex.isLocked()
        val mutexCheck = WorkbenchSubsystemCheck(
            subsystemId = "mic_hardware_mutex",
            subsystemName = "MicHardwareMutex Contention Guard",
            passed = !mutexLocked,
            detail = if (!mutexLocked) {
                "IDLE_UNLOCKED (ready for SpeechRecognizer / room calibration)"
            } else {
                "LOCKED (active calibration or live multimodal stream holds lock)"
            }
        )

        // 2. WakeWordVoiceService & Settle Buffer Lock
        val settleBufferMs = WakeWordManager.POST_TTS_SETTLE_BUFFER_MS
        val keywordLoopActive = WakeWordVoiceService.isKeywordLoopActiveGlobal.value
        val externalSrActive = WakeWordVoiceService.isExternalSpeechRecognizerActive.value
        val wakeCheck = WorkbenchSubsystemCheck(
            subsystemId = "wake_word_service",
            subsystemName = "WakeWordVoiceService & Settle Lock",
            passed = settleBufferMs == 300L,
            detail = "POST_TTS_SETTLE_BUFFER_MS=${settleBufferMs}ms | KeywordLoop=$keywordLoopActive | ExternalSR=$externalSrActive"
        )

        // 3. DataStore Device Profile Integrity
        val envelope = com.example.profile.HardwareProfileOptimizerAndSyncManager.activeEnvelope.value
        val params = envelope.activeParameters
        val paramsFinite = params.rmsNoiseGateDb.isFinite() &&
            params.wakeSensitivityThreshold.isFinite() &&
            params.silenceThresholdMs in com.example.profile.HardwareProfileModels.MIN_SILENCE_FLOOR_MS..com.example.profile.HardwareProfileModels.MAX_SILENCE_CEILING_MS
        val dataStoreCheck = WorkbenchSubsystemCheck(
            subsystemId = "datastore_profile_integrity",
            subsystemName = "DataStore Hardware Profile Integrity",
            passed = paramsFinite && envelope.profileSchemaVersion >= 1,
            detail = "Target=${envelope.hardwareKey.name} | Slot=${envelope.activeAcousticSlot} | Gate=${params.rmsNoiseGateDb}dB | Silence=${params.silenceThresholdMs}ms"
        )

        // 4. Haptic & Canonical Audio-Route Latency Sync
        val hapticState = com.example.haptics.HapticLightPreferenceRepository.configState.value
        val routeState = com.example.voice.AudioStateMediator.audioRouteHapticState.value
        val routeOffsetInBounds = routeState.effectiveTotalOffsetMs in
            com.example.voice.AudioStateMediator.MIN_HAPTIC_TOTAL_OFFSET_MS..com.example.voice.AudioStateMediator.MAX_HAPTIC_TOTAL_OFFSET_MS
        val hapticCheck = WorkbenchSubsystemCheck(
            subsystemId = "haptic_audio_route_sync",
            subsystemName = "Haptic & Audio-Route Latency Sync",
            passed = routeOffsetInBounds,
            detail = "Route=${routeState.activeRouteKind.id} (+${routeState.routeDeltaMs}ms) | Effective=${routeState.effectiveTotalOffsetMs}ms | CustomRhythms=${hapticState.customRhythmLibrary.size}"
        )

        // 5. Firestore Cloud LKG & 26-Key Schema Lock
        val syncStatus = com.example.profile.HardwareProfileOptimizerAndSyncManager.syncCheckupStatus.value
        val allowedKeysCount = com.example.profile.HardwareProfileModels.FIRESTORE_ALLOWED_KEYS.size
        val firestoreCheck = WorkbenchSubsystemCheck(
            subsystemId = "firestore_lkg_sync",
            subsystemName = "Firestore LKG & 26-Key Schema Lock",
            passed = allowedKeysCount == 26,
            detail = "SyncStatus=${syncStatus.badgeLabel} | AllowedKeys=$allowedKeysCount/26 | Rev=${envelope.profileRevision}"
        )

        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
        val report = WorkbenchHealthCheckReport(
            checks = listOf(mutexCheck, wakeCheck, dataStoreCheck, hapticCheck, firestoreCheck),
            elapsedMs = elapsedMs
        )
        _latestReport.value = report
        return report
    }
}

@Composable
fun WorkbenchHealthCheckCard(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val latestReport by WorkbenchHealthCheckRunner.latestReport.collectAsStateWithLifecycle()

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("diagnostics_workbench_health_check_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column {
                        Text(
                            text = "1-Tap Workbench Health Check (v${BuildConfig.VERSION_NAME})",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Non-blocking 5-subsystem self-test (MicMutex • WakeService • DataStore • HapticRoute • Firestore LKG)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Button(
                onClick = {
                    WorkbenchHealthCheckRunner.runHealthCheck(context)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("diagnostics_run_workbench_health_check_button")
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Run 1-Tap Workbench Health Check")
            }

            latestReport?.let { report ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(
                        1.dp,
                        if (report.allPassed) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                        else MaterialTheme.colorScheme.tertiary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("diagnostics_workbench_health_check_report")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (report.allPassed) {
                                "PASS • ${report.passedCount}/${report.totalCount} Subsystems Healthy (${report.elapsedMs}ms)"
                            } else {
                                "ATTENTION • ${report.passedCount}/${report.totalCount} Subsystems Healthy (${report.elapsedMs}ms)"
                            },
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = if (report.allPassed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.testTag("diagnostics_workbench_health_check_summary")
                        )

                        report.checks.forEach { check ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("workbench_health_item_${check.subsystemId}"),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.Top
                            ) {
                                Text(
                                    text = "${if (check.passed) "✓" else "!"} ${check.subsystemName}: ${check.detail}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}



