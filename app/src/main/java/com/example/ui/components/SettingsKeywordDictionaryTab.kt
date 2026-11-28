package com.example.ui.components

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.ChatSession
import com.example.util.AppSettingsManager
import com.example.util.KeywordDictionaryLogExporter
import com.example.util.KeywordDictionaryLogManager
import com.example.util.KeywordDictionaryStatsSnapshot
import com.example.util.KeywordLogExportFormat
import com.example.voice.KeywordAppFunction
import com.example.voice.KeywordDictionaryEngine
import com.example.voice.KeywordDictionaryEvaluationResult
import com.example.voice.KeywordDictionaryLogEntry
import com.example.voice.KeywordDictionaryRule
import com.example.voice.KeywordEvaluationOutcome
import com.example.voice.KeywordMatchMode
import com.example.voice.KeywordTargetType
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Dedicated Settings tab for managing the Spoken Keyword Dictionary mapped to Gemini Chat IDs
 * and App Functions, searching rules, testing Utterance Shape Filter behavior, and viewing /
 * exporting the non-blocking Keyword Dictionary Log Catalog in 6 formats (.txt, .md, .json,
 * .csv, .docx, .pdf).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsKeywordDictionaryTabContent(
    rules: List<KeywordDictionaryRule>,
    availableChats: List<ChatSession>,
    logEntries: List<KeywordDictionaryLogEntry>,
    statsSnapshot: KeywordDictionaryStatsSnapshot,
    onUpsertRule: (KeywordDictionaryRule) -> Unit,
    onDeleteRule: (String) -> Unit,
    onToggleRuleEnabled: (String, Boolean) -> Unit,
    onInstallPresets: () -> Unit,
    onEvaluateDryRun: (String) -> KeywordDictionaryEvaluationResult,
    onClearLogs: () -> Unit,
    onOpenWakeWordSettings: () -> Unit,
    onOpenChat: (Long) -> Unit,
    onOpenVoiceBookmarks: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(context) {
        AppSettingsManager.ensureInitialized(context)
        KeywordDictionaryLogManager.ensureInitialized(context)
    }

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var targetFilterName by rememberSaveable { mutableStateOf("ALL") }
    var onlyEnabledFilter by rememberSaveable { mutableStateOf(false) }

    var testTranscript by rememberSaveable { mutableStateOf("") }
    var lastDryRunResult by remember { mutableStateOf<KeywordDictionaryEvaluationResult?>(null) }

    var logSearchQuery by rememberSaveable { mutableStateOf("") }
    var selectedExportFormat by rememberSaveable { mutableStateOf(KeywordLogExportFormat.TXT) }
    var exportStatusMessage by remember { mutableStateOf<String?>(null) }

    var editingRule by remember { mutableStateOf<KeywordDictionaryRule?>(null) }
    var showRuleDialog by remember { mutableStateOf(false) }

    val activeTargetFilter = when (targetFilterName) {
        "CHAT_ID" -> KeywordTargetType.CHAT_ID
        "APP_FUNCTION" -> KeywordTargetType.APP_FUNCTION
        else -> null
    }

    val filteredRules = remember(rules, searchQuery, activeTargetFilter, onlyEnabledFilter) {
        KeywordDictionaryEngine.filterRules(
            rules = rules,
            searchQuery = searchQuery,
            targetFilter = activeTargetFilter,
            onlyEnabled = onlyEnabledFilter
        )
    }

    val filteredLogs = remember(logEntries, logSearchQuery) {
        val q = logSearchQuery.trim().lowercase(Locale.US)
        if (q.isEmpty()) {
            logEntries
        } else {
            val tokens = q.split(Regex("\\s+")).filter { it.isNotBlank() }
            logEntries.filter { entry ->
                val hay = "${entry.spokenTranscript} ${entry.matchedKeyword.orEmpty()} ${entry.outcome.displayLabel} ${entry.resolvedTargetSummary} ${entry.debugTrace}".lowercase(Locale.US)
                tokens.all { hay.contains(it) }
            }
        }
    }

    val saveExportToUri = { uri: android.net.Uri?, format: KeywordLogExportFormat ->
        if (uri != null) {
            coroutineScope.launch {
                val res = KeywordDictionaryLogExporter.writeExportToUri(
                    context = context,
                    targetUri = uri,
                    format = format,
                    rules = rules,
                    logs = filteredLogs,
                    stats = statsSnapshot
                )
                res.onSuccess { count ->
                    exportStatusMessage = "Saved ${format.shortLabel} ($count logs, max 500)"
                    Toast.makeText(context, "Saved ${format.displayLabel}", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    exportStatusMessage = "Save failed: ${err.message}"
                    Toast.makeText(context, "Save failed: ${err.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    val txtSaveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        saveExportToUri(uri, KeywordLogExportFormat.TXT)
    }
    val mdSaveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        saveExportToUri(uri, KeywordLogExportFormat.MD)
    }
    val jsonSaveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        saveExportToUri(uri, KeywordLogExportFormat.JSON)
    }
    val csvSaveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        saveExportToUri(uri, KeywordLogExportFormat.CSV)
    }
    val docxSaveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
    ) { uri ->
        saveExportToUri(uri, KeywordLogExportFormat.DOCX)
    }
    val pdfSaveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        saveExportToUri(uri, KeywordLogExportFormat.PDF)
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .navigationBarsPadding()
                .testTag("settings_keyword_dictionary_tab_list"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 1. Header Card & Quick Actions
            item(key = "kw_header_card") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.30f)
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.42f))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.RecordVoiceOver,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.keyword_dict_card_title),
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = stringResource(R.string.keyword_dict_card_subtitle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    editingRule = null
                                    showRuleDialog = true
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("keyword_dict_add_rule_button")
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.keyword_dict_add_rule))
                            }

                            FilledTonalButton(
                                onClick = onInstallPresets,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("keyword_dict_install_presets_button")
                            ) {
                                Text("Add Presets")
                            }

                            OutlinedButton(
                                onClick = onOpenWakeWordSettings,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("keyword_dict_open_wake_settings_button")
                            ) {
                                Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Wake Word Settings")
                            }

                            OutlinedButton(
                                onClick = onOpenVoiceBookmarks,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("keyword_dict_open_voice_bookmarks_button")
                            ) {
                                Icon(Icons.Default.Bookmark, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.voice_bookmarks_screen_title))
                            }
                        }
                    }
                }
            }

            // 2. Dedicated Search Bar & Target Filters
            item(key = "kw_search_card") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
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
                            singleLine = true,
                            leadingIcon = {
                                Icon(Icons.Default.Search, contentDescription = null)
                            },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(
                                        onClick = { searchQuery = "" },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("keyword_dict_search_clear_button")
                                    ) {
                                        Icon(Icons.Default.Clear, contentDescription = "Clear search")
                                    }
                                }
                            },
                            placeholder = {
                                Text(stringResource(R.string.keyword_dict_search_placeholder))
                            },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("keyword_dict_search_input")
                        )

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FilterChip(
                                selected = targetFilterName == "ALL" && !onlyEnabledFilter,
                                onClick = {
                                    targetFilterName = "ALL"
                                    onlyEnabledFilter = false
                                },
                                label = { Text("All (${rules.size})") },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("keyword_dict_filter_all")
                            )
                            FilterChip(
                                selected = targetFilterName == "CHAT_ID",
                                onClick = {
                                    targetFilterName = if (targetFilterName == "CHAT_ID") "ALL" else "CHAT_ID"
                                },
                                label = { Text("Chats (${rules.count { it.targetType == KeywordTargetType.CHAT_ID }})") },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("keyword_dict_filter_chats")
                            )
                            FilterChip(
                                selected = targetFilterName == "APP_FUNCTION",
                                onClick = {
                                    targetFilterName = if (targetFilterName == "APP_FUNCTION") "ALL" else "APP_FUNCTION"
                                },
                                label = { Text("Functions (${rules.count { it.targetType == KeywordTargetType.APP_FUNCTION }})") },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("keyword_dict_filter_functions")
                            )
                            FilterChip(
                                selected = onlyEnabledFilter,
                                onClick = { onlyEnabledFilter = !onlyEnabledFilter },
                                label = { Text("Enabled Only") },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("keyword_dict_filter_enabled")
                            )
                        }
                    }
                }
            }

            // 3. Dictionary Rules List
            if (filteredRules.isEmpty()) {
                item(key = "kw_empty_rules") {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("keyword_dict_empty_state")
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = if (rules.isEmpty()) {
                                    "No keyword rules configured yet"
                                } else {
                                    "No rules match \"$searchQuery\""
                                },
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = "Map spoken keywords to a specific Gemini Chat ID (e.g. #42) or an App Function. Long mid-sentence mentions are safely kept as normal dictation.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(filteredRules, key = { it.id }) { rule ->
                    KeywordDictionaryRuleCard(
                        rule = rule,
                        onToggleEnabled = { enabled -> onToggleRuleEnabled(rule.id, enabled) },
                        onEdit = {
                            editingRule = rule
                            showRuleDialog = true
                        },
                        onDelete = { onDeleteRule(rule.id) },
                        onOpenTargetChat = { chatId -> onOpenChat(chatId) }
                    )
                }
            }

            // 4. Utterance Shape Filter Dry-Run Tester (Guard 1)
            item(key = "kw_dry_run_tester") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Dry-Run Spoken Input Tester (Guard 1 Utterance Filter)",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Triggers only if total words <= 6 OR keyword starts in tokens 1..3. Mid-sentence dictation is logged as IGNORED_CONVERSATIONAL_CONTEXT.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = testTranscript,
                                onValueChange = { testTranscript = it },
                                singleLine = true,
                                placeholder = { Text("e.g. open settings or I had to open settings yesterday") },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("keyword_dict_test_input")
                            )
                            Button(
                                onClick = {
                                    if (testTranscript.isNotBlank()) {
                                        lastDryRunResult = onEvaluateDryRun(testTranscript)
                                    }
                                },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 52.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("keyword_dict_test_run_button")
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = "Run test")
                                Spacer(Modifier.width(4.dp))
                                Text("Test")
                            }
                        }

                        lastDryRunResult?.let { result ->
                            val outcomeColor = when (result.outcome) {
                                KeywordEvaluationOutcome.MATCHED_CHAT,
                                KeywordEvaluationOutcome.MATCHED_FUNCTION -> Color(0xFF10B981)
                                KeywordEvaluationOutcome.IGNORED_CONVERSATIONAL_CONTEXT -> Color(0xFFF59E0B)
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = outcomeColor.copy(alpha = 0.12f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("keyword_dict_test_result_card")
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "${result.outcome.displayLabel} • words=${result.wordCount} • shapeOk=${result.utteranceShapePassed}",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        color = outcomeColor
                                    )
                                    Text(
                                        text = result.logEntry.debugTrace,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 5. Applied Keyword Dictionary Log Catalog, Stats & 6-Format Exporter
            item(key = "kw_log_catalog_card") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("keyword_dict_log_catalog_card"),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.30f))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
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
                                Icon(Icons.Default.BugReport, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Column {
                                    Text(
                                        text = stringResource(R.string.keyword_dict_log_catalog_title),
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                    )
                                    Text(
                                        text = "Non-blocking debug telemetry • Export capped at 500 records",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            TextButton(
                                onClick = onClearLogs,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("keyword_dict_clear_logs_button")
                            ) {
                                Text("Clear")
                            }
                        }

                        // Stats Grid
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            KeywordStatPill("Evals", statsSnapshot.totalEvaluations.toString())
                            KeywordStatPill("Chats", statsSnapshot.matchedChatsCount.toString(), Color(0xFF10B981))
                            KeywordStatPill("Funcs", statsSnapshot.matchedFunctionsCount.toString(), Color(0xFF0EA5E9))
                            KeywordStatPill("Ignored", statsSnapshot.ignoredConversationalCount.toString(), Color(0xFFF59E0B))
                            KeywordStatPill("Cancelled", statsSnapshot.cancelledByUserCount.toString(), Color(0xFFEF4444))
                            KeywordStatPill(
                                "Rate",
                                String.format(Locale.US, "%.1f%%", statsSnapshot.matchRatePercent)
                            )
                            KeywordStatPill(
                                "Avg Latency",
                                String.format(Locale.US, "%.2f ms", statsSnapshot.averageParseLatencyMs)
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))

                        Text(
                            text = "Export Format (TXT, MD, JSON, CSV, DOCS, PDF)",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            KeywordLogExportFormat.entries.forEach { fmt ->
                                FilterChip(
                                    selected = selectedExportFormat == fmt,
                                    onClick = { selectedExportFormat = fmt },
                                    label = { Text(fmt.shortLabel) },
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .testTag("keyword_dict_export_format_${fmt.extension}")
                                )
                            }
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    KeywordDictionaryLogExporter.copyToClipboard(
                                        context = context,
                                        format = selectedExportFormat,
                                        rules = rules,
                                        logs = filteredLogs,
                                        stats = statsSnapshot
                                    )
                                    exportStatusMessage = "Copied ${selectedExportFormat.shortLabel} catalog to clipboard"
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("keyword_dict_copy_log_button")
                            ) {
                                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Copy")
                            }

                            FilledTonalButton(
                                onClick = {
                                    coroutineScope.launch {
                                        val shareRes = KeywordDictionaryLogExporter.launchShareSheet(
                                            context = context,
                                            format = selectedExportFormat,
                                            rules = rules,
                                            logs = filteredLogs,
                                            stats = statsSnapshot
                                        )
                                        shareRes.onSuccess {
                                            exportStatusMessage = "Opened share sheet (${selectedExportFormat.shortLabel})"
                                        }.onFailure { err ->
                                            exportStatusMessage = "Share failed: ${err.message}"
                                        }
                                    }
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("keyword_dict_share_log_button")
                            ) {
                                Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Share")
                            }

                            Button(
                                onClick = {
                                    val fileName = KeywordDictionaryLogExporter.suggestedFileName(selectedExportFormat)
                                    when (selectedExportFormat) {
                                        KeywordLogExportFormat.TXT -> txtSaveLauncher.launch(fileName)
                                        KeywordLogExportFormat.MD -> mdSaveLauncher.launch(fileName)
                                        KeywordLogExportFormat.JSON -> jsonSaveLauncher.launch(fileName)
                                        KeywordLogExportFormat.CSV -> csvSaveLauncher.launch(fileName)
                                        KeywordLogExportFormat.DOCX -> docxSaveLauncher.launch(fileName)
                                        KeywordLogExportFormat.PDF -> pdfSaveLauncher.launch(fileName)
                                    }
                                },
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("keyword_dict_save_log_button")
                            ) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Save ${selectedExportFormat.shortLabel}")
                            }
                        }

                        exportStatusMessage?.let { statusMsg ->
                            Text(
                                text = statusMsg,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.testTag("keyword_dict_export_status_text")
                            )
                        }

                        OutlinedTextField(
                            value = logSearchQuery,
                            onValueChange = { logSearchQuery = it },
                            singleLine = true,
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                            placeholder = { Text("Search evaluation logs & debug traces...") },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("keyword_dict_log_search_input")
                        )

                        if (filteredLogs.isEmpty()) {
                            Text(
                                text = "No evaluation logs recorded yet. Speak a mapped command or use the Dry-Run Tester above.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 8.dp)
                            )
                        } else {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 360.dp)
                                    .verticalScroll(rememberScrollState())
                                    .testTag("keyword_dict_log_feed")
                            ) {
                                filteredLogs.take(40).forEach { entry ->
                                    KeywordLogEntryRow(entry = entry)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showRuleDialog) {
        KeywordDictionaryRuleEditorDialog(
            initialRule = editingRule,
            availableChats = availableChats,
            onDismiss = { showRuleDialog = false },
            onSave = { savedRule ->
                onUpsertRule(savedRule)
                showRuleDialog = false
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KeywordDictionaryRuleCard(
    rule: KeywordDictionaryRule,
    onToggleEnabled: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onOpenTargetChat: (Long) -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("keyword_dict_rule_card_${rule.id}"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (rule.isEnabled) {
                MaterialTheme.colorScheme.surfaceContainerLow
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
            }
        ),
        border = BorderStroke(
            width = 1.dp,
            color = if (rule.isEnabled) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            }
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "\"${rule.keyword}\"",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "-> ${rule.targetSummary()}",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Switch(
                    checked = rule.isEnabled,
                    onCheckedChange = onToggleEnabled,
                    modifier = Modifier.testTag("keyword_dict_rule_switch_${rule.id}")
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        text = rule.matchMode.displayLabel,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer
                ) {
                    Text(
                        text = "Hits: ${rule.hitCount}",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
                if (rule.requiresConfirmation || rule.targetType == KeywordTargetType.CHAT_ID || rule.functionType.isNavigationalOrDestructive) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color(0xFF0EA5E9).copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = "1.5s Cancel Guard",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF0284C7),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
                rule.aliases.forEach { alias ->
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = "Alias: $alias",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            if (!rule.starterPrompt.isNullOrBlank()) {
                Text(
                    text = "Prompt: \"${rule.starterPrompt}\"",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (rule.targetType == KeywordTargetType.CHAT_ID && (rule.targetChatId ?: 0L) > 0L) {
                    TextButton(
                        onClick = { onOpenTargetChat(rule.targetChatId!!) },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Open Chat #${rule.targetChatId}")
                    }
                }
                IconButton(
                    onClick = onEdit,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .semantics { contentDescription = "Edit keyword rule ${rule.keyword}" }
                        .testTag("keyword_dict_edit_rule_${rule.id}")
                ) {
                    Icon(Icons.Default.Edit, contentDescription = null)
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .semantics { contentDescription = "Delete keyword rule ${rule.keyword}" }
                        .testTag("keyword_dict_delete_rule_${rule.id}")
                ) {
                    Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun KeywordStatPill(
    label: String,
    value: String,
    accent: Color = MaterialTheme.colorScheme.primary
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = accent.copy(alpha = 0.11f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.28f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.Start
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = accent
            )
        }
    }
}

@Composable
private fun KeywordLogEntryRow(entry: KeywordDictionaryLogEntry) {
    val badgeColor = when (entry.outcome) {
        KeywordEvaluationOutcome.MATCHED_CHAT -> Color(0xFF10B981)
        KeywordEvaluationOutcome.MATCHED_FUNCTION -> Color(0xFF0EA5E9)
        KeywordEvaluationOutcome.IGNORED_CONVERSATIONAL_CONTEXT -> Color(0xFFF59E0B)
        KeywordEvaluationOutcome.CANCELLED_BY_USER -> Color(0xFFEF4444)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val timeText = remember(entry.timestampMs) {
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(entry.timestampMs))
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = entry.outcome.displayLabel,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = badgeColor
                )
                Text(
                    text = "$timeText • ${String.format(Locale.US, "%.2f", entry.parseDurationMs)}ms",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = "\"${entry.spokenTranscript}\"",
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium)
            )
            if (entry.resolvedTargetSummary.isNotBlank()) {
                Text(
                    text = "Target: ${entry.resolvedTargetSummary}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Text(
                text = entry.debugTrace,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KeywordDictionaryRuleEditorDialog(
    initialRule: KeywordDictionaryRule?,
    availableChats: List<ChatSession>,
    onDismiss: () -> Unit,
    onSave: (KeywordDictionaryRule) -> Unit
) {
    var keywordText by rememberSaveable { mutableStateOf(initialRule?.keyword.orEmpty()) }
    var aliasesText by rememberSaveable { mutableStateOf(initialRule?.aliases?.joinToString(", ").orEmpty()) }
    var matchMode by rememberSaveable { mutableStateOf(initialRule?.matchMode ?: KeywordMatchMode.WHOLE_WORD) }
    var targetType by rememberSaveable { mutableStateOf(initialRule?.targetType ?: KeywordTargetType.CHAT_ID) }
    var selectedChatIdText by rememberSaveable {
        mutableStateOf(
            initialRule?.targetChatId?.toString()
                ?: availableChats.firstOrNull()?.id?.toString()
                ?: ""
        )
    }
    var selectedFunction by rememberSaveable {
        mutableStateOf(initialRule?.functionType ?: KeywordAppFunction.OPEN_SETTINGS)
    }
    var starterPromptText by rememberSaveable { mutableStateOf(initialRule?.starterPrompt.orEmpty()) }
    var requiresConfirmation by rememberSaveable {
        mutableStateOf(initialRule?.requiresConfirmation ?: true)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (initialRule == null) "Add Keyword Mapping" else "Edit Keyword Mapping")
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = keywordText,
                    onValueChange = { keywordText = it },
                    label = { Text("Primary Spoken Keyword / Phrase") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("keyword_dict_dialog_keyword_input")
                )

                OutlinedTextField(
                    value = aliasesText,
                    onValueChange = { aliasesText = it },
                    label = { Text("Aliases (comma-separated, optional)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("keyword_dict_dialog_aliases_input")
                )

                Text("Match Mode", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    KeywordMatchMode.entries.forEach { mode ->
                        FilterChip(
                            selected = matchMode == mode,
                            onClick = { matchMode = mode },
                            label = { Text(mode.displayLabel) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        )
                    }
                }

                Text("Target Destination", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = targetType == KeywordTargetType.CHAT_ID,
                        onClick = { targetType = KeywordTargetType.CHAT_ID },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        label = { Text("Gemini Chat ID") },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("keyword_dict_dialog_target_chat_chip")
                    )
                    FilterChip(
                        selected = targetType == KeywordTargetType.APP_FUNCTION,
                        onClick = { targetType = KeywordTargetType.APP_FUNCTION },
                        leadingIcon = { Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        label = { Text("App Function") },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("keyword_dict_dialog_target_func_chip")
                    )
                }

                if (targetType == KeywordTargetType.CHAT_ID) {
                    OutlinedTextField(
                        value = selectedChatIdText,
                        onValueChange = { selectedChatIdText = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Gemini Chat ID") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("keyword_dict_dialog_chat_id_input")
                    )
                    if (availableChats.isNotEmpty()) {
                        Text(
                            text = "Pick Existing Gemini Chat:",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            availableChats.take(8).forEach { chat ->
                                val selected = selectedChatIdText.toLongOrNull() == chat.id
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { selectedChatIdText = chat.id.toString() }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "${chat.title} (#${chat.id})",
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (selected) {
                                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Text("Select App Function:", style = MaterialTheme.typography.labelSmall)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        KeywordAppFunction.entries.forEach { fn ->
                            FilterChip(
                                selected = selectedFunction == fn,
                                onClick = { selectedFunction = fn },
                                label = { Text(fn.displayLabel) },
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = starterPromptText,
                    onValueChange = { starterPromptText = it },
                    label = { Text("Optional Starter Prompt on Trigger") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "1.5s Cancellable Confirmation",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = requiresConfirmation,
                        onCheckedChange = { requiresConfirmation = it }
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmedKw = keywordText.trim()
                    if (trimmedKw.isNotBlank()) {
                        val parsedAliases = aliasesText.split(',')
                            .map { it.trim() }
                            .filter { it.isNotBlank() }
                            .distinct()
                        val parsedChatId = selectedChatIdText.toLongOrNull()?.takeIf { it > 0L }
                        val resolvedChatTitle = parsedChatId?.let { id ->
                            availableChats.firstOrNull { it.id == id }?.title ?: initialRule?.targetChatTitle
                        }
                        onSave(
                            KeywordDictionaryRule(
                                id = initialRule?.id ?: UUID.randomUUID().toString(),
                                keyword = trimmedKw,
                                aliases = parsedAliases,
                                matchMode = matchMode,
                                targetType = targetType,
                                targetChatId = if (targetType == KeywordTargetType.CHAT_ID) parsedChatId else null,
                                targetChatTitle = if (targetType == KeywordTargetType.CHAT_ID) resolvedChatTitle else null,
                                functionType = selectedFunction,
                                starterPrompt = starterPromptText.trim().ifBlank { null },
                                requiresConfirmation = requiresConfirmation,
                                isEnabled = initialRule?.isEnabled ?: true,
                                hitCount = initialRule?.hitCount ?: 0,
                                lastTriggeredAtMs = initialRule?.lastTriggeredAtMs ?: 0L,
                                createdAtMs = initialRule?.createdAtMs ?: System.currentTimeMillis()
                            )
                        )
                    }
                },
                enabled = keywordText.trim().isNotBlank() &&
                    (targetType == KeywordTargetType.APP_FUNCTION || (selectedChatIdText.toLongOrNull() ?: 0L) > 0L),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("keyword_dict_dialog_save_button")
            ) {
                Text("Save Rule")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Cancel")
            }
        }
    )
}
