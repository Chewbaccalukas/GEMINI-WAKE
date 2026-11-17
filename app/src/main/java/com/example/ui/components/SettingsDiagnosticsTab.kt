package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.Button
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
    onSimulateWakeWordFlow: (() -> Unit)? = null,
    activeSimulationReport: WakeWordSimulationDiagnosticReport? = null,
    globalSearchQuery: String = "",
    selectedCategory: SettingsFilterCategory = SettingsFilterCategory.ALL,
    onResetGlobalFilter: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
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
        cardTitleAndKeywords = "far-field wake sensitivity vad near-miss evaluation log gemi jimmy jamie gemma jenny semi alias posture threshold rms",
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
    val isSilentHudEnabled by AppSettingsManager.silentDebugOverlayEnabled.collectAsStateWithLifecycle()
    val latencySnapshot by LatencyTelemetryTracker.metrics.collectAsStateWithLifecycle()
    val nearMissEntries by WakeNearMissDiagnosticsRegistry.entriesFlow.collectAsStateWithLifecycle()
    val anyDiagnosticsCardVisible = showPlayStoreCard ||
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
        // 0. Google Play Store Update Readiness (v45.0 / versionCode 45)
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
    val customAliases by AppSettingsManager.customWakeAliasesState.collectAsStateWithLifecycle()
    var aliasInput by remember { mutableStateOf("") }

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
                text = "Active VAD Gate: >= ${String.format(Locale.US, "%.1f", environmentPreset.minVadRmsDb)} dB RMS • ${environmentPreset.displayLabel}",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("${tagPrefix}_wake_vad_gate_readout")
            )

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
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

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

            OutlinedButton(
                onClick = onClearEntries,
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
            if (crashlyticsSnap.recentBreadcrumbs.isNotEmpty()) {
                appendLine("--- Recent SR & Audio Focus Breadcrumbs ---")
                crashlyticsSnap.recentBreadcrumbs.takeLast(40).forEachIndexed { idx, crumb ->
                    appendLine("  #${idx + 1} $crumb")
                }
            } else {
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
        val bounded = logText.take(SpeechRecognitionCoordinator.MAX_CLIPBOARD_CHARS)
        return try {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return false
            val clip = ClipData.newPlainText(
                "Gemi Unified Diagnostics Log v${BuildConfig.VERSION_NAME}",
                bounded
            )
            clipboard.setPrimaryClip(clip)
            true
        } catch (_: Exception) {
            false
        }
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

