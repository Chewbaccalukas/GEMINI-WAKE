package com.example.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ai.ActiveKeyType
import com.example.cache.BufferMetrics
import com.example.data.model.ChatSession
import com.example.ui.theme.AppTheme
import com.example.voice.HandsFreeVoiceState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GeminiControlSheet(
    chat: ChatSession?,
    bufferMetrics: BufferMetrics,
    appTheme: AppTheme,
    onSetAppTheme: (AppTheme) -> Unit,
    isHandsFreeActive: Boolean,
    handsFreeVoiceState: HandsFreeVoiceState,
    onToggleHandsFree: (Boolean) -> Unit,
    wakeWordSensitivity: Float,
    onSetWakeWordSensitivity: (Float) -> Unit,
    stopwatchSeconds: Long,
    isStopwatchRunning: Boolean,
    onToggleStopwatch: () -> Unit,
    onResetStopwatch: () -> Unit,
    onOpenCoupler: () -> Unit,
    onOpenBufferBridge: () -> Unit,
    onOpenSettingsScreen: () -> Unit = {},
    onOpenDiagnosticLog: () -> Unit = {},
    onEditChat: () -> Unit,
    onExportConversation: () -> Unit,
    onShareLogsAsJson: () -> Unit = {},
    onShareLogsAsCsv: () -> Unit = {},
    notifyActiveChatReplies: Boolean = true,
    onToggleNotifyActiveChatReplies: (Boolean) -> Unit = {},
    permissionsResetCount: Int = 0,
    onResetPermissions: () -> Unit = {},
    onRequestRequiredPermissions: () -> Unit = {},
    primaryApiKey: String = "",
    backupApiKey: String = "",
    activeKeyType: ActiveKeyType = ActiveKeyType.PRIMARY,
    onSavePrimaryApiKey: (String) -> Unit = {},
    onSaveBackupApiKey: (String) -> Unit = {},
    onToggleActiveKey: () -> Unit = {},
    geminiModelTier: com.example.util.GeminiModelTier? = null,
    onSetGeminiModelTier: ((com.example.util.GeminiModelTier) -> Unit)? = null,
    geminiProcessingMode: com.example.util.GeminiProcessingMode? = null,
    onSetGeminiProcessingMode: ((com.example.util.GeminiProcessingMode) -> Unit)? = null,
    useGoogleSearch: Boolean = false,
    onToggleGoogleSearch: (Boolean) -> Unit = {},
    useGoogleMaps: Boolean = false,
    onToggleGoogleMaps: (Boolean) -> Unit = {},
    onOpenImageGen: () -> Unit = {},
    onAttachPhoto: () -> Unit = {},
    onAttachVideo: () -> Unit = {},
    assistantVoiceEnabled: Boolean = true,
    onToggleAssistantVoice: (Boolean) -> Unit = {},
    assistantVoiceVolume: Float = 1.0f,
    onSetAssistantVoiceVolume: (Float) -> Unit = {},
    onOpenUniversalClockDrawer: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val globalModelTier by com.example.util.AppSettingsManager.geminiModelTier.collectAsState()
    val effectiveModelTier = geminiModelTier ?: globalModelTier
    val globalProcessingMode by com.example.util.AppSettingsManager.geminiProcessingMode.collectAsState()
    val effectiveProcessingMode = geminiProcessingMode ?: globalProcessingMode
    val clipboardManager = LocalClipboardManager.current
    var primaryKeyDraft by remember(primaryApiKey) { mutableStateOf(primaryApiKey) }
    var backupKeyDraft by remember(backupApiKey) { mutableStateOf(backupApiKey) }
    var showKeysPlainText by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        // Header with Close "X" button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Tune,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Gemini Control & Settings",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("control_sheet_close_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Close Settings",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // 00. Compact Workspace & Profile Chrome Visibility / Pin Controls
        val isNexusTabVisible by com.example.util.AppSettingsManager.nexusTabVisible.collectAsState()
        val isNexusQuickBarVisible by com.example.util.AppSettingsManager.nexusQuickBarVisible.collectAsState()
        val isChatProfileVisible by com.example.util.AppSettingsManager.chatProfileTabVisible.collectAsState()
        val isChatProfilePinned by com.example.util.AppSettingsManager.chatProfileTabPinned.collectAsState()

        ControlSection(
            title = stringResource(R.string.control_sheet_chrome_section_title),
            icon = Icons.Default.Workspaces
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = stringResource(R.string.control_sheet_nexus_tab_title),
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Text(
                        text = stringResource(R.string.control_sheet_nexus_tab_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = isNexusTabVisible,
                    onCheckedChange = { visible ->
                        com.example.util.AppSettingsManager.setNexusTabVisible(context, visible)
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("control_sheet_nexus_tab_switch")
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = stringResource(R.string.control_sheet_nexus_quick_bar_title),
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Text(
                        text = stringResource(R.string.control_sheet_nexus_quick_bar_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = isNexusQuickBarVisible,
                    onCheckedChange = { visible ->
                        com.example.util.AppSettingsManager.setNexusQuickBarVisible(context, visible)
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("control_sheet_nexus_quick_bar_switch")
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = stringResource(R.string.control_sheet_profile_tab_title),
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Text(
                        text = stringResource(R.string.control_sheet_profile_tab_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = isChatProfileVisible,
                    onCheckedChange = { visible ->
                        com.example.util.AppSettingsManager.setChatProfileTabVisible(context, visible)
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("control_sheet_profile_tab_switch")
                )
            }

            if (isChatProfileVisible) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = stringResource(R.string.control_sheet_profile_pin_title),
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Text(
                            text = stringResource(R.string.control_sheet_profile_pin_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = isChatProfilePinned,
                        onCheckedChange = { pinned ->
                            com.example.util.AppSettingsManager.setChatProfileTabPinned(context, pinned)
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("control_sheet_profile_pin_switch")
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            val chatTextSizeMode by com.example.util.AppSettingsManager.chatTextSizeMode.collectAsState()
            ChatTextSizeSelectorRow(
                selectedMode = chatTextSizeMode,
                onSelectMode = { mode ->
                    com.example.util.AppSettingsManager.setChatTextSizeMode(context, mode)
                },
                testTagPrefix = "control_sheet"
            )
        }

        // 0a. Gemini Model Tier Configuration ("Add Gemini intelligence", "Enable high thinking", "Add low-latency responses")
        GeminiModelTierSettingsCard(
            selectedTier = effectiveModelTier,
            onSelectTier = { tier ->
                if (onSetGeminiModelTier != null) {
                    onSetGeminiModelTier(tier)
                } else {
                    com.example.util.AppSettingsManager.setGeminiModelTier(context, tier)
                }
            },
            selectedProcessingMode = effectiveProcessingMode,
            onSelectProcessingMode = { mode ->
                if (onSetGeminiProcessingMode != null) {
                    onSetGeminiProcessingMode(mode)
                } else {
                    com.example.util.AppSettingsManager.setGeminiProcessingMode(context, mode)
                }
            },
            testTagPrefix = "control_sheet"
        )

        // 0b. Grounding & Tools (Google Search & Maps)
        ControlSection(title = "Grounding & Tools", icon = Icons.Default.Public) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Use Google Search data", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Query the live web for up-to-date info",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = useGoogleSearch,
                    onCheckedChange = onToggleGoogleSearch,
                    modifier = Modifier.testTag("control_sheet_google_search_switch")
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Use Google Maps data", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Fetch location details and navigation",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = useGoogleMaps,
                    onCheckedChange = onToggleGoogleMaps,
                    modifier = Modifier.testTag("control_sheet_google_maps_switch")
                )
            }
        }

        // 0c. Multimodal & Vision (Image Generation & Media Analysis)
        ControlSection(title = "Multimodal & Vision", icon = Icons.Default.AutoAwesome) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onOpenImageGen,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("control_sheet_generate_image_button"),
                    shape = MaterialTheme.shapes.large
                ) {
                    Icon(Icons.Default.Image, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Create & Edit Images")
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onAttachPhoto,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("control_sheet_attach_photo_button"),
                        shape = MaterialTheme.shapes.large
                    ) {
                        Icon(Icons.Default.AddPhotoAlternate, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Analyze Photo", fontSize = 12.sp)
                    }

                    FilledTonalButton(
                        onClick = onAttachVideo,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("control_sheet_attach_video_button"),
                        shape = MaterialTheme.shapes.large
                    ) {
                        Icon(Icons.Default.VideoFile, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Analyze Video", fontSize = 12.sp)
                    }
                }
            }
        }

        // 0. Quick Gemini API Key Setup (Primary & Backup Failover)
        ControlSection(title = "Gemini API Key (Direct & Failover)", icon = Icons.Default.Key) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (primaryApiKey.isNotBlank() || backupApiKey.isNotBlank()) {
                        "Active Key: ${activeKeyType.shortLabel}"
                    } else {
                        "Using Firebase / BuildConfig Default"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(
                        onClick = { showKeysPlainText = !showKeysPlainText },
                        modifier = Modifier.testTag("toggle_api_key_visibility_button")
                    ) {
                        Text(if (showKeysPlainText) "Hide" else "Show")
                    }
                    if (primaryApiKey.isNotBlank() && backupApiKey.isNotBlank()) {
                        TextButton(
                            onClick = onToggleActiveKey,
                            modifier = Modifier.testTag("control_sheet_switch_active_key_button")
                        ) {
                            Text("Switch Key")
                        }
                    }
                }
            }

            OutlinedTextField(
                value = primaryKeyDraft,
                onValueChange = { primaryKeyDraft = it },
                label = { Text("Primary Gemini API Key (AIza...)") },
                singleLine = true,
                visualTransformation = if (showKeysPlainText) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(
                        onClick = {
                            val clip = com.example.util.ClipboardHelper.readPlainText(context)?.trim().orEmpty()
                            if (clip.isNotBlank()) {
                                primaryKeyDraft = clip
                                onSavePrimaryApiKey(clip)
                            }
                        },
                        modifier = Modifier.testTag("paste_primary_api_key_button")
                    ) {
                        Icon(Icons.Default.ContentPaste, contentDescription = "Paste Primary API Key")
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("primary_api_key_input")
            )

            Spacer(modifier = Modifier.height(8.dp))

            OutlinedTextField(
                value = backupKeyDraft,
                onValueChange = { backupKeyDraft = it },
                label = { Text("Backup API Key (Optional 429 Failover)") },
                singleLine = true,
                visualTransformation = if (showKeysPlainText) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(
                        onClick = {
                            val clip = com.example.util.ClipboardHelper.readPlainText(context)?.trim().orEmpty()
                            if (clip.isNotBlank()) {
                                backupKeyDraft = clip
                                onSaveBackupApiKey(clip)
                            }
                        },
                        modifier = Modifier.testTag("paste_backup_api_key_button")
                    ) {
                        Icon(Icons.Default.ContentPaste, contentDescription = "Paste Backup API Key")
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("backup_api_key_input")
            )

            Spacer(modifier = Modifier.height(8.dp))

            Button(
                onClick = {
                    onSavePrimaryApiKey(primaryKeyDraft.trim())
                    onSaveBackupApiKey(backupKeyDraft.trim())
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("save_api_keys_button")
            ) {
                Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Save API Keys to Device")
            }
        }

        // 1. Hands-Free & Wake Word Section (Permission-gated RECORD_AUDIO Hands-Free Radar Switch)
        ControlSection(title = "Voice & Hands-Free", icon = Icons.Default.Hearing) {
            HandsFreeRadarSwitchRow(
                isHandsFreeModeEnabled = isHandsFreeActive,
                onSetHandsFreeModeEnabled = onToggleHandsFree,
                switchTestTag = "control_sheet_hands_free_switch"
            )

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Wake Word Sensitivity",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = "${(wakeWordSensitivity * 100).toInt()}%",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Slider(
                value = wakeWordSensitivity,
                onValueChange = onSetWakeWordSensitivity,
                valueRange = 0.5f..0.99f,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("control_sheet_sensitivity_slider")
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Assistant Voice Responses", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Spoken audio output for replies",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = assistantVoiceEnabled,
                    onCheckedChange = onToggleAssistantVoice,
                    modifier = Modifier.testTag("control_sheet_assistant_voice_switch")
                )
            }

            if (assistantVoiceEnabled) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Assistant Voice Volume", style = MaterialTheme.typography.bodySmall)
                    Text(
                        "${(assistantVoiceVolume * 100).toInt()}%",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = assistantVoiceVolume,
                    onValueChange = onSetAssistantVoiceVolume,
                    valueRange = 0f..1f,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("control_sheet_assistant_volume_slider")
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            FilledTonalButton(
                onClick = onOpenSettingsScreen,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("control_sheet_open_settings_button")
            ) {
                Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Customize Wake Words & Sensitivity")
            }
            Spacer(modifier = Modifier.height(6.dp))
            OutlinedButton(
                onClick = onOpenDiagnosticLog,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("control_sheet_open_diagnostics_button")
            ) {
                Icon(Icons.Default.BugReport, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Open Speech & Mutex Diagnostic Log")
            }
        }

        // 2. Chat Export & Session Tools
        ControlSection(title = "Chat History & Export", icon = Icons.Default.Description) {
            if (chat != null) {
                Text(
                    text = "Active: \"${chat.title}\" (Trigger: \"${chat.wakeWord}\")",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(10.dp))
                Button(
                    onClick = onShareLogsAsJson,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("share_json_logs_button"),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) {
                    Icon(Icons.Default.Share, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Share Interaction Logs (.json)")
                }
                Spacer(modifier = Modifier.height(8.dp))
                FilledTonalButton(
                    onClick = onShareLogsAsCsv,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("share_csv_logs_button")
                ) {
                    Icon(Icons.Default.Share, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Share Chat & Usage Data (.csv)")
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onExportConversation,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("export_conversation_button")
                ) {
                    Icon(Icons.Default.Download, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Export Conversation (.txt)")
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onEditChat,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("edit_chat_samples_button")
                ) {
                    Icon(Icons.Default.Edit, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Edit Chat & Wake Samples")
                }
            } else {
                Text(
                    text = "Export all Room database chat interaction logs and share via temporary FileProvider URI.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(10.dp))
                Button(
                    onClick = onShareLogsAsJson,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("share_json_logs_button"),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) {
                    Icon(Icons.Default.Share, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Share Interaction Logs (.json)")
                }
                Spacer(modifier = Modifier.height(8.dp))
                FilledTonalButton(
                    onClick = onShareLogsAsCsv,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("share_csv_logs_button")
                ) {
                    Icon(Icons.Default.Share, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Share Chat & Usage Data (.csv)")
                }
            }
        }

        // 3. Telemetry: Relocated to Universal Quick-Action Clock & Tracker Drawer
        val drawerActions = LocalGlobalDrawerActions.current
        ControlSection(title = "Universal Clock & Programmable Tracker", icon = Icons.Default.Timer) {
            Text(
                text = "System Clock, Active Stopwatch, Subscriptions, Expiring Coupons, and Voice Tracked Variables now slide out from any screen in the Universal Quick-Action Drawer.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(10.dp))
            FilledTonalButton(
                onClick = {
                    onDismiss()
                    if (onOpenUniversalClockDrawer != null) {
                        onOpenUniversalClockDrawer()
                    } else {
                        drawerActions.openRightQuickActionDrawer()
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("control_sheet_open_universal_clock_drawer_btn")
            ) {
                Icon(Icons.Default.AccessTime, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Open Clock & Tracker Quick-Action Drawer")
            }
        }

        // 4. Infrastructure: Coupler & Bridge
        ControlSection(title = "Infrastructure & Data", icon = Icons.Default.Storage) {
            OutlinedButton(
                onClick = onOpenCoupler,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("control_sheet_coupler_btn")
            ) {
                Icon(Icons.Default.SwapHoriz, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Gemini Coupler & Piggyback")
            }
            Spacer(modifier = Modifier.height(6.dp))
            OutlinedButton(
                onClick = onOpenBufferBridge,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("control_sheet_bridge_btn")
            ) {
                Icon(Icons.Default.Memory, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Memory Buffer & Chrome Bridge")
            }
            Spacer(modifier = Modifier.height(10.dp))
            UsageLimitVsCacheComparisonCard(
                metrics = bufferMetrics,
                showComparison = true,
                onToggleComparison = {}
            )
        }

        // 5. Personalization / Appearance
        ControlSection(title = "Appearance", icon = Icons.Default.Palette) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AppTheme.values().forEach { theme ->
                    val isSelected = appTheme == theme
                    FilterChip(
                        selected = isSelected,
                        onClick = { onSetAppTheme(theme) },
                        label = { Text(theme.displayName) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // 6. Notifications & Permissions
        ControlSection(title = "Notifications & Permissions", icon = Icons.Default.Security) {
            PermissionsAndNotificationSettingsCard(
                notifyActiveChatReplies = notifyActiveChatReplies,
                onToggleNotifyActiveChatReplies = onToggleNotifyActiveChatReplies,
                permissionsResetCount = permissionsResetCount,
                onResetPermissions = onResetPermissions,
                onRequestRequiredPermissions = onRequestRequiredPermissions
            )
        }

        Spacer(modifier = Modifier.height(32.dp))
    }
}

@Composable
fun ControlSection(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp),
                color = MaterialTheme.colorScheme.primary
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        content()
        HorizontalDivider(
            modifier = Modifier.padding(top = 16.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        )
    }
}
