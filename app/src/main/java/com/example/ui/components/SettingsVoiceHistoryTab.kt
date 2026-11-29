package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.ChatSession
import com.example.data.model.WakeWord
import com.example.ui.diagnostics.SettingsFilterCategory
import com.example.ui.diagnostics.SettingsSearchMatcher
import com.example.voice.VoiceHistoryQuickTimeFilter
import com.example.voice.VoiceInteractionLogEntry
import com.example.voice.VoiceRoutingOutcome
import com.example.voice.WakeWordLogEntry
import com.example.voice.WakeWordRoutingEngine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class SettingsSectionTab(val title: String) {
    GENERAL_SETTINGS("Wake & Audio"),
    KEYWORD_DICTIONARY("Keywords"),
    DEVICE_PROFILE("Device Profile"),
    VOICE_HISTORY("Voice History"),
    DIAGNOSTICS("Diagnostics")
}

/**
 * Top tab bar in [com.example.ui.screens.SettingsScreen] allowing users to switch between
 * general Wake & Audio Settings, Keyword Dictionary & Logs, Device Profile, Voice History, and Diagnostics.
 */
@Composable
fun SettingsTopTabSelector(
    selectedTab: SettingsSectionTab,
    voiceHistoryCount: Int,
    onSelectTab: (SettingsSectionTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val cappedCount = voiceHistoryCount.coerceIn(0, WakeWordRoutingEngine.SETTINGS_VOICE_HISTORY_MAX_ITEMS)
    ScrollableTabRow(
        selectedTabIndex = selectedTab.ordinal,
        edgePadding = 8.dp,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.primary,
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_top_tab_row")
    ) {
        Tab(
            selected = selectedTab == SettingsSectionTab.GENERAL_SETTINGS,
            onClick = { onSelectTab(SettingsSectionTab.GENERAL_SETTINGS) },
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .minimumInteractiveComponentSize()
                .testTag("settings_tab_general"),
            text = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = SettingsSectionTab.GENERAL_SETTINGS.title,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
            }
        )

        Tab(
            selected = selectedTab == SettingsSectionTab.KEYWORD_DICTIONARY,
            onClick = { onSelectTab(SettingsSectionTab.KEYWORD_DICTIONARY) },
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .minimumInteractiveComponentSize()
                .testTag("settings_tab_keyword_dictionary"),
            text = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.RecordVoiceOver,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = SettingsSectionTab.KEYWORD_DICTIONARY.title,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
            }
        )

        Tab(
            selected = selectedTab == SettingsSectionTab.DEVICE_PROFILE,
            onClick = { onSelectTab(SettingsSectionTab.DEVICE_PROFILE) },
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .minimumInteractiveComponentSize()
                .testTag("settings_tab_device_profile"),
            text = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Memory,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = SettingsSectionTab.DEVICE_PROFILE.title,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
            }
        )

        Tab(
            selected = selectedTab == SettingsSectionTab.VOICE_HISTORY,
            onClick = { onSelectTab(SettingsSectionTab.VOICE_HISTORY) },
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .minimumInteractiveComponentSize()
                .testTag("settings_tab_voice_history"),
            text = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.History,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = SettingsSectionTab.VOICE_HISTORY.title,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (selectedTab == SettingsSectionTab.VOICE_HISTORY) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                        modifier = Modifier.testTag("settings_tab_voice_history_count_badge")
                    ) {
                        Text(
                            text = "$cappedCount/10",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = if (selectedTab == SettingsSectionTab.VOICE_HISTORY) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }
                }
            }
        )

        Tab(
            selected = selectedTab == SettingsSectionTab.DIAGNOSTICS,
            onClick = { onSelectTab(SettingsSectionTab.DIAGNOSTICS) },
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .minimumInteractiveComponentSize()
                .testTag("settings_tab_diagnostics"),
            text = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.BugReport,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = SettingsSectionTab.DIAGNOSTICS.title,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
            }
        )
    }
}

/**
 * Dedicated 'Voice History' tab inside App Settings that logs the last 10 detected wake-word
 * triggers and their subsequent intent actions so users can audit assistant performance.
 * Supports:
 * - Search bar at the top to filter previous wake-word triggers by keyword (wake phrase, chat,
 *   spoken prompt, intent action) or formatted timestamp (`10:30`, `Nov 12`, `2026-11-12`) plus
 *   quick time filter chips (`All`, `Today`, `Last 1h`, `Last 24h`)
 * - Tapping an entry (or "Open Chat") to navigate directly to the target chat session
 * - Exporting the currently filtered (or all 10) wake-word trigger logs + device & wake
 *   configuration header to a `.txt` file via either the Android Storage Access Framework file
 *   picker or the System Share Sheet
 * - Copying the filtered audit log or any individual trigger record to the clipboard
 * - Clearing the recorded wake-word history
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsVoiceHistoryTabContent(
    voiceInteractionEntries: List<VoiceInteractionLogEntry>,
    fallbackWakeWordLogs: List<WakeWordLogEntry>,
    availableChats: List<ChatSession>,
    onOpenChat: (Long) -> Unit,
    onClearVoiceHistory: () -> Unit,
    onCopyAuditLog: ((String) -> Unit)? = null,
    configuredWakeWords: List<WakeWord> = emptyList(),
    wakeWordSensitivity: Float = 0.78f,
    isHandsFreeActive: Boolean = false,
    isSleepMode: Boolean = false,
    globalSearchQuery: String = "",
    selectedCategory: SettingsFilterCategory = SettingsFilterCategory.ALL,
    onResetGlobalFilter: (() -> Unit)? = null,
    onRetriggerWakeEvent: ((VoiceInteractionLogEntry) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedTimeFilter by rememberSaveable { mutableStateOf(VoiceHistoryQuickTimeFilter.ALL) }

    val categoryMatchesTab = remember(globalSearchQuery, selectedCategory) {
        SettingsSearchMatcher.matchesVoiceHistoryTab(globalSearchQuery, selectedCategory)
    }
    val combinedQuery = remember(searchQuery, globalSearchQuery) {
        listOf(globalSearchQuery.trim(), searchQuery.trim())
            .filter { it.isNotEmpty() }
            .joinToString(" ")
    }
    val headerMatchesGlobalQuery = remember(globalSearchQuery) {
        val clean = globalSearchQuery.trim().lowercase(Locale.US)
        clean.isEmpty() || listOf(
            "voice", "history", "wake", "audit", "log", "export", "txt", "intent", "trigger"
        ).any { it.contains(clean) || clean.contains(it) }
    }

    val lastTenAuditLogs = remember(voiceInteractionEntries, fallbackWakeWordLogs, availableChats) {
        runCatching {
            WakeWordRoutingEngine.getLastTenWakeWordAuditLogs(
                interactionEntries = voiceInteractionEntries,
                fallbackWakeWordLogs = fallbackWakeWordLogs,
                availableChats = availableChats
            )
        }.getOrDefault(emptyList())
    }

    val filteredAuditLogs = remember(lastTenAuditLogs, combinedQuery, selectedTimeFilter, categoryMatchesTab) {
        if (!categoryMatchesTab) {
            emptyList()
        } else {
            runCatching {
                WakeWordRoutingEngine.filterWakeWordAuditLogsByKeywordOrTimestamp(
                    entries = lastTenAuditLogs,
                    searchQuery = combinedQuery,
                    timeFilter = selectedTimeFilter
                )
            }.getOrDefault(lastTenAuditLogs)
        }
    }

    val hasActiveFilter = combinedQuery.isNotBlank() ||
        selectedTimeFilter != VoiceHistoryQuickTimeFilter.ALL ||
        selectedCategory != SettingsFilterCategory.ALL

    var showExportTxtDialog by rememberSaveable { mutableStateOf(false) }
    var pendingExportTextPayload by remember { mutableStateOf("") }
    var lastExportStatusBanner by remember { mutableStateOf<String?>(null) }

    val saveTxtDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { targetUri ->
        if (targetUri != null && pendingExportTextPayload.isNotEmpty()) {
            val saved = WakeWordRoutingEngine.writeVoiceInteractionLogToUri(
                context = context,
                uri = targetUri,
                reportText = pendingExportTextPayload
            )
            val feedback = if (saved) {
                "Exported ${filteredAuditLogs.size} wake-word logs to .txt file!"
            } else {
                "Failed to write .txt export file"
            }
            lastExportStatusBanner = feedback
            Toast.makeText(context, feedback, Toast.LENGTH_SHORT).show()
        }
    }

    val copyTextToClipboard: (String, String) -> Unit = { label, text ->
        com.example.util.ClipboardHelper.copyPlainText(
            context = context,
            label = label,
            text = text,
            toastMessage = "$label copied to clipboard!"
        )
        onCopyAuditLog?.invoke(text)
    }

    val buildFullExportReport: () -> String = {
        runCatching {
            WakeWordRoutingEngine.buildLastTenWakeWordAuditTextReport(
                context = context,
                interactionEntries = voiceInteractionEntries,
                fallbackWakeWordLogs = fallbackWakeWordLogs,
                availableChats = availableChats,
                configuredWakeWords = configuredWakeWords,
                wakeWordSensitivity = wakeWordSensitivity,
                isHandsFreeActive = isHandsFreeActive,
                isSleepMode = isSleepMode,
                filteredEntriesOverride = filteredAuditLogs,
                activeSearchQuery = searchQuery,
                activeTimeFilter = selectedTimeFilter
            )
        }.getOrDefault("No wake-word audit logs available.")
    }

    if (showExportTxtDialog) {
        val exportReportText = remember(
            filteredAuditLogs,
            searchQuery,
            selectedTimeFilter,
            configuredWakeWords,
            wakeWordSensitivity,
            isHandsFreeActive,
            isSleepMode
        ) {
            buildFullExportReport()
        }
        val suggestedFileName = remember {
            WakeWordRoutingEngine.buildSuggestedLastTenAuditFileName()
        }

        AlertDialog(
            onDismissRequest = { showExportTxtDialog = false },
            modifier = Modifier.testTag("settings_voice_history_export_dialog"),
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = if (hasActiveFilter) {
                            "Export Filtered Wake Triggers (.txt)"
                        } else {
                            "Export Last 10 Wake Triggers (.txt)"
                        },
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "Includes Device & Wake Config Header + ${filteredAuditLogs.size} trigger records",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "File: $suggestedFileName",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_voice_history_export_preview_box")
                    ) {
                        SelectionContainer {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 240.dp)
                                    .padding(10.dp)
                            ) {
                                item {
                                    Text(
                                        text = exportReportText,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalButton(
                        onClick = {
                            val file = WakeWordRoutingEngine.shareLastTenWakeWordAuditAsTxtFile(
                                context = context,
                                reportText = exportReportText,
                                fileName = suggestedFileName
                            )
                            lastExportStatusBanner = "Shared ${file.name} (${filteredAuditLogs.size} wake triggers)"
                            showExportTxtDialog = false
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("settings_voice_history_share_file_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text("Share .txt")
                    }

                    Button(
                        onClick = {
                            pendingExportTextPayload = exportReportText
                            showExportTxtDialog = false
                            saveTxtDocumentLauncher.launch(suggestedFileName)
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("settings_voice_history_save_device_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text("Save to Device")
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showExportTxtDialog = false },
                    modifier = Modifier.testTag("settings_voice_history_export_cancel_button")
                ) {
                    Text("Close")
                }
            }
        )
    }

    val timestampFormatter = remember {
        SimpleDateFormat("MMM d, HH:mm:ss", Locale.US)
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .navigationBarsPadding()
            .testTag("settings_voice_history_lazy_column"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_voice_history_header_card"),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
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
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.RecordVoiceOver,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Column {
                                Text(
                                    text = "Wake-Word & Intent Audit Log",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = if (hasActiveFilter) {
                                        "Showing ${filteredAuditLogs.size} matching of ${lastTenAuditLogs.size} wake triggers"
                                    } else {
                                        "Showing ${lastTenAuditLogs.size} of last ${WakeWordRoutingEngine.SETTINGS_VOICE_HISTORY_MAX_ITEMS} wake triggers & intent actions"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    // Search Bar + Quick Time Filter Chips at the top of Voice History
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = "Search wake word triggers"
                            )
                        },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(
                                    onClick = { searchQuery = "" },
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("settings_voice_history_search_clear_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Clear,
                                        contentDescription = "Clear search query"
                                    )
                                }
                            }
                        },
                        placeholder = {
                            Text(
                                text = "Filter by keyword or timestamp (e.g. Hey Gemini, 10:30, Nov 12)...",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_voice_history_search_bar")
                    )

                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_voice_history_time_filter_row"),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        VoiceHistoryQuickTimeFilter.entries.forEach { filter ->
                            val isSelected = selectedTimeFilter == filter
                            FilterChip(
                                selected = isSelected,
                                onClick = { selectedTimeFilter = filter },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Schedule,
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp)
                                    )
                                },
                                label = {
                                    Text(
                                        text = filter.displayLabel,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                        )
                                    )
                                },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("settings_voice_history_time_chip_${filter.name.lowercase(Locale.ROOT)}")
                            )
                        }
                    }

                    if (filteredAuditLogs.isNotEmpty()) {
                        val routedCount = filteredAuditLogs.count {
                            it.routingOutcome == VoiceRoutingOutcome.ROUTED_TO_CHAT ||
                                it.routingOutcome == VoiceRoutingOutcome.FALLBACK_CHAT
                        }
                        val avgConfidencePct = (filteredAuditLogs.map { it.confidenceScore }.average() * 100.0).toInt()
                        Text(
                            text = "Routed Intents: $routedCount/${filteredAuditLogs.size} • Avg Match Confidence: $avgConfidencePct% • Tap any entry to open its target chat",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    if (!lastExportStatusBanner.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0xFF10B981).copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, Color(0xFF10B981).copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_voice_history_export_status_banner")
                        ) {
                            Text(
                                text = lastExportStatusBanner!!,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = Color(0xFF10B981),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                pendingExportTextPayload = buildFullExportReport()
                                showExportTxtDialog = true
                            },
                            modifier = Modifier
                                .weight(1.1f)
                                .minimumInteractiveComponentSize()
                                .testTag("settings_voice_history_export_txt_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Download,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text("Export .txt", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }

                        FilledTonalButton(
                            onClick = {
                                val report = buildFullExportReport()
                                copyTextToClipboard("Voice History Audit Log", report)
                            },
                            enabled = filteredAuditLogs.isNotEmpty(),
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .testTag("settings_voice_history_copy_all_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text("Copy Log", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }

                        OutlinedButton(
                            onClick = {
                                onClearVoiceHistory()
                                searchQuery = ""
                                selectedTimeFilter = VoiceHistoryQuickTimeFilter.ALL
                                lastExportStatusBanner = null
                                Toast.makeText(
                                    context,
                                    "Voice wake history cleared",
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            enabled = lastTenAuditLogs.isNotEmpty(),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .testTag("settings_voice_history_clear_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text("Clear", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        if (!categoryMatchesTab || (globalSearchQuery.isNotBlank() && filteredAuditLogs.isEmpty() && !headerMatchesGlobalQuery)) {
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_search_empty_state"),
                    shape = RoundedCornerShape(16.dp),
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
                            text = "No Voice History settings match your filter",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Active category: ${selectedCategory.displayLabel}" +
                                if (globalSearchQuery.isNotBlank()) " • Query: \"$globalSearchQuery\"" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (onResetGlobalFilter != null) {
                            FilledTonalButton(
                                onClick = {
                                    searchQuery = ""
                                    selectedTimeFilter = VoiceHistoryQuickTimeFilter.ALL
                                    onResetGlobalFilter()
                                },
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
        } else if (filteredAuditLogs.isEmpty()) {
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_voice_history_empty_state"),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.History,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(32.dp)
                        )
                        Text(
                            text = if (hasActiveFilter && lastTenAuditLogs.isNotEmpty()) {
                                "No wake triggers match \"$combinedQuery\" (${selectedTimeFilter.displayLabel})"
                            } else {
                                "No wake-word triggers recorded yet"
                            },
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                        )
                        Text(
                            text = if (hasActiveFilter && lastTenAuditLogs.isNotEmpty()) {
                                "Try clearing the search query or switching the time filter chip back to All."
                            } else {
                                "When Hands-Free Radar detects a wake phrase, the last 10 wake triggers and their subsequent chat/intent actions will appear here for auditing and .txt export."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (hasActiveFilter && onResetGlobalFilter != null) {
                            OutlinedButton(
                                onClick = {
                                    searchQuery = ""
                                    selectedTimeFilter = VoiceHistoryQuickTimeFilter.ALL
                                    onResetGlobalFilter()
                                },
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
        } else {
            itemsIndexed(
                items = filteredAuditLogs,
                key = { index, item -> "${item.id}_$index" }
            ) { index, entry ->
                val resolvedTargetChatId = remember(entry, availableChats) {
                    entry.targetChatId?.takeIf { it > 0L }
                        ?: availableChats.firstOrNull {
                            !entry.targetChatTitle.isNullOrBlank() &&
                                it.title.equals(entry.targetChatTitle, ignoreCase = true)
                        }?.id
                        ?: availableChats.firstOrNull {
                            it.wakeWord.equals(entry.detectedWakePhrase, ignoreCase = true)
                        }?.id
                }
                val isSuccessOutcome = entry.routingOutcome == VoiceRoutingOutcome.ROUTED_TO_CHAT ||
                    entry.routingOutcome == VoiceRoutingOutcome.FALLBACK_CHAT ||
                    entry.routingOutcome == VoiceRoutingOutcome.IN_MEMORY_SIMULATION
                val badgeColor = if (isSuccessOutcome) {
                    Color(0xFF10B981)
                } else {
                    MaterialTheme.colorScheme.error
                }

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .clickable(enabled = resolvedTargetChatId != null) {
                            resolvedTargetChatId?.let { onOpenChat(it) }
                        }
                        .testTag("settings_voice_history_item_$index"),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer
                    ),
                    border = BorderStroke(
                        width = 1.dp,
                        color = badgeColor.copy(alpha = 0.32f)
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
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
                                        text = "#${index + 1}",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = FontFamily.Monospace
                                        ),
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                                    )
                                }
                                Text(
                                    text = "\"${entry.detectedWakePhrase}\"",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Text(
                                text = timestampFormatter.format(Date(entry.timestampEpochMs)),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        // Subsequent Intent Action & Target Chat Pill Row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = badgeColor.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.4f))
                            ) {
                                Text(
                                    text = entry.routingOutcome.displayLabel,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = badgeColor,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }

                            if (!entry.targetChatTitle.isNullOrBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
                                ) {
                                    Text(
                                        text = "Chat: ${entry.targetChatTitle}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.weight(1f))

                            Text(
                                text = "${(entry.confidenceScore * 100).toInt()}% • ${String.format(Locale.US, "%.1f", entry.acousticRmsDb)} dB",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        if (!entry.followUpQuery.isNullOrBlank()) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.65f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "Spoken Prompt: \"${entry.followUpQuery}\"",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }

                        Text(
                            text = "Intent Action: ${entry.routingDetail}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                        )

                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    if (onRetriggerWakeEvent != null) {
                                        onRetriggerWakeEvent(entry)
                                    } else {
                                        com.example.voice.WakeWordVoiceService.simulateWakeWordDetectionFlow(
                                            context = context,
                                            wakePhraseOverride = entry.detectedWakePhrase,
                                            configuredWakeWords = configuredWakeWords,
                                            dispatchToDetectionCallbacks = true
                                        )
                                        Toast.makeText(
                                            context,
                                            "Re-triggered \"${entry.detectedWakePhrase}\"",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("settings_voice_history_retrigger_$index")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = "Re-trigger Wake Event",
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(
                                    text = "Re-trigger",
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }

                            if (resolvedTargetChatId != null) {
                                FilledTonalButton(
                                    onClick = { onOpenChat(resolvedTargetChatId) },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("settings_voice_history_open_chat_$index")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                        contentDescription = "Open Target Chat",
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text(
                                        text = "Open Chat",
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                }
                            }

                            OutlinedButton(
                                onClick = {
                                    val singleFormatted = WakeWordRoutingEngine.formatSingleVoiceInteractionForClipboard(
                                        entry = entry,
                                        rank = index + 1
                                    )
                                    copyTextToClipboard("Wake Trigger #${index + 1}", singleFormatted)
                                },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("settings_voice_history_copy_item_$index")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = "Copy Wake Trigger Log",
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(
                                    text = "Copy Entry",
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
