package com.example.voxbridge.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.nexus.data.TaskAndNoteEntity
import com.example.ui.auth.GoogleAuthManager
import com.example.ui.components.TopBarClockTrackerDrawerButton
import com.example.ui.components.TopBarLeftNavDrawerButton
import com.example.voxbridge.bridge.VoxBridgeRelayBus
import com.example.voxbridge.data.ProductivitySummary
import com.example.voxbridge.voice.VoxNeuralVoiceController
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoxBridgeStudioScreen(
    onBack: () -> Unit,
    voxViewModel: VoxBridgeViewModel = viewModel(),
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val uiState by voxViewModel.uiState.collectAsStateWithLifecycle()
    val tasks by voxViewModel.tasksFlow.collectAsStateWithLifecycle()
    val productivity by voxViewModel.productivitySummary.collectAsStateWithLifecycle()
    val relayState by VoxBridgeRelayBus.relaySnapshot.collectAsStateWithLifecycle()
    val isBridgeServiceRunning by VoxBridgeRelayBus.isForegroundServiceRunning.collectAsStateWithLifecycle()
    val isLanMode by VoxBridgeRelayBus.lanModeEnabled.collectAsStateWithLifecycle()
    val workspaceToken by GoogleAuthManager.workspaceAccessToken.collectAsStateWithLifecycle()

    val oauthResolutionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) {
        scope.launch {
            GoogleAuthManager.requestVoxBridgeWorkspaceAuthorization(context)
        }
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .testTag("voxbridge_studio_screen"),
        topBar = {
            Column {
                TopAppBar(
                    navigationIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = onBack,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("voxbridge_back_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back to Home"
                                )
                            }
                            TopBarLeftNavDrawerButton(testTag = "voxbridge_left_drawer_button")
                        }
                    },
                    title = {
                        Column {
                            Text(
                                text = "VoxBridge Studio",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "Neural Voice • Workspace Tasks • RFC-6455 Bridge",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    actions = {
                        LiveGeminiRoutePill(
                            compact = true,
                            testTag = "voxbridge_top_route_pill",
                            modifier = Modifier.padding(end = 4.dp)
                        )
                        TopBarClockTrackerDrawerButton(testTag = "voxbridge_clock_drawer_button")
                    }
                )

                TabRow(
                    selectedTabIndex = uiState.selectedTab.ordinal,
                    modifier = Modifier.testTag("voxbridge_tab_row")
                ) {
                    VoxStudioTab.entries.forEach { tab ->
                        val tag = when (tab) {
                            VoxStudioTab.VOICE_CHANNELS -> "vox_tab_voice_channels"
                            VoxStudioTab.TASKS_PRODUCTIVITY -> "vox_tab_tasks_productivity"
                            VoxStudioTab.WEBSOCKET_BRIDGE -> "vox_tab_websocket_bridge"
                        }
                        Tab(
                            selected = uiState.selectedTab == tab,
                            onClick = { voxViewModel.selectTab(tab) },
                            text = {
                                Text(
                                    text = tab.title,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag(tag)
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val isTabletWide = maxWidth >= 700.dp
            Column(modifier = Modifier.fillMaxSize()) {
                uiState.statusBanner?.let { banner ->
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                            .testTag("voxbridge_status_banner"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            text = banner,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }

                when (uiState.selectedTab) {
                    VoxStudioTab.VOICE_CHANNELS -> VoiceAndChannelsTabContent(
                        uiState = uiState,
                        voxViewModel = voxViewModel,
                        isTabletWide = isTabletWide
                    )
                    VoxStudioTab.TASKS_PRODUCTIVITY -> TasksAndProductivityTabContent(
                        tasks = tasks,
                        summary = productivity,
                        isWorkspaceAuthorized = !workspaceToken.isNullOrBlank(),
                        isSyncing = uiState.isSyncingWorkspace,
                        onConnectWorkspaceScopes = {
                            scope.launch {
                                val res = GoogleAuthManager.requestVoxBridgeWorkspaceAuthorization(context)
                                if (res?.hasResolution() == true && res.pendingIntent != null) {
                                    runCatching {
                                        oauthResolutionLauncher.launch(
                                            IntentSenderRequest.Builder(res.pendingIntent!!.intentSender).build()
                                        )
                                    }
                                }
                            }
                        },
                        voxViewModel = voxViewModel
                    )
                    VoxStudioTab.WEBSOCKET_BRIDGE -> WebSocketBridgeTabContent(
                        relayHost = if (isLanMode) VoxBridgeRelayBus.resolveDeviceLanIp() else "127.0.0.1",
                        port = relayState.port,
                        sessionToken = relayState.sessionToken,
                        connectedClients = relayState.connectedClientsCount,
                        isServiceRunning = isBridgeServiceRunning,
                        isLanMode = isLanMode,
                        voxViewModel = voxViewModel
                    )
                }
            }
        }
    }
}

@Composable
private fun VoiceAndChannelsTabContent(
    uiState: VoxStudioUiState,
    voxViewModel: VoxBridgeViewModel,
    isTabletWide: Boolean
) {
    val activeChan = uiState.activeChannel
    var sampleInput by rememberSaveable { mutableStateOf("") }
    var syncPassphrase by rememberSaveable { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("vox_voice_channels_list"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.RecordVoiceOver, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Channel & BCP-47 Neural Locale",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(uiState.channels, key = { it.channelId }) { chan ->
                            FilterChip(
                                selected = chan.channelId == uiState.selectedChannelId,
                                onClick = { voxViewModel.selectChannel(chan.channelId) },
                                label = { Text("${chan.title} (${chan.languageTag})") },
                                modifier = Modifier.testTag("vox_channel_chip_${chan.channelId}")
                            )
                        }
                    }

                    Text(
                        text = "Locale (${VoxNeuralVoiceController.resolveLocale(activeChan.languageTag).displayName})",
                        style = MaterialTheme.typography.labelMedium
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(VoxNeuralVoiceController.SUPPORTED_LOCALES, key = { it.languageTag }) { loc ->
                            FilterChip(
                                selected = activeChan.languageTag.equals(loc.languageTag, ignoreCase = true),
                                onClick = { voxViewModel.updateActiveChannelLocale(loc.languageTag) },
                                label = { Text("${loc.regionBadge} • ${loc.languageTag}") },
                                modifier = Modifier.testTag("vox_locale_chip_${loc.languageTag}")
                            )
                        }
                    }

                    HorizontalDivider()

                    // Neural TTS Pitch & Speech Rate Sliders (0.5x–2.0x)
                    Text(
                        text = "Neural TTS Pitch: ${"%.2f".format(activeChan.pitch)}x",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Slider(
                        value = activeChan.pitch,
                        onValueChange = { voxViewModel.updateActiveChannelPitch(it) },
                        valueRange = 0.5f..2.0f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vox_tts_pitch_slider")
                    )

                    Text(
                        text = "Neural Speech Rate: ${"%.2f".format(activeChan.speechRate)}x",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Slider(
                        value = activeChan.speechRate,
                        onValueChange = { voxViewModel.updateActiveChannelRate(it) },
                        valueRange = 0.5f..2.0f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vox_tts_rate_slider")
                    )

                    OutlinedTextField(
                        value = sampleInput,
                        onValueChange = { sampleInput = it },
                        label = { Text("Voice Chunk / Neural TTS Text") },
                        placeholder = { Text("Type phrase to synthesize & sync via GZIP + AES-256-GCM…") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vox_chunk_input_field")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = { voxViewModel.previewChannelSpeech(sampleInput) },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("vox_preview_tts_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Preview TTS")
                        }
                        Button(
                            onClick = {
                                val payload = sampleInput.ifBlank {
                                    "Synced chunk for ${activeChan.title} (${activeChan.languageTag})"
                                }
                                voxViewModel.encryptAndSyncChannelChunk(payload)
                                sampleInput = ""
                            },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("vox_encrypt_sync_chunk_button")
                        ) {
                            Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Encrypt & Sync")
                        }
                    }
                }
            }
        }

        // Cross-Device PBKDF2 E2EE Passphrase Vault Card (Galaxy Note 20 5G <-> Lenovo Idea Tab Gen 2)
        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("vox_multi_device_vault_card")
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Key, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Cross-Device E2EE Key Sync (PBKDF2 • 210k Iterations)",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                    Text(
                        text = "DEK SHA-256: ${uiState.dekFingerprintHex.take(24)}…",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.primary
                    )
                    OutlinedTextField(
                        value = syncPassphrase,
                        onValueChange = { syncPassphrase = it },
                        label = { Text("Multi-Device Vault Passphrase (6+ chars)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vox_vault_passphrase_input")
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { voxViewModel.sealPassphraseToCloudVault(syncPassphrase) },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("vox_seal_dek_button")
                        ) {
                            Text("Seal DEK to Cloud")
                        }
                        FilledTonalButton(
                            onClick = { voxViewModel.unsealPassphraseFromCloudVault(syncPassphrase) },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("vox_unseal_dek_button")
                        ) {
                            Text("Unseal on Device")
                        }
                    }
                }
            }
        }

        if (uiState.syncedChunks.isNotEmpty()) {
            item {
                Text(
                    text = "Recent Encrypted GZIP Chunks (${uiState.syncedChunks.size})",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                )
            }
            items(uiState.syncedChunks, key = { it.chunkId }) { chunk ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "${chunk.channelId} • ${chunk.languageTag} • GZIP+GCM ${chunk.compressedByteCount}B (raw ${chunk.rawByteCount}B)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = chunk.decodedText,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TasksAndProductivityTabContent(
    tasks: List<TaskAndNoteEntity>,
    summary: ProductivitySummary,
    isWorkspaceAuthorized: Boolean,
    isSyncing: Boolean,
    onConnectWorkspaceScopes: () -> Unit,
    voxViewModel: VoxBridgeViewModel
) {
    var newTaskTitle by rememberSaveable { mutableStateOf("") }
    var newTaskDetails by rememberSaveable { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("vox_tasks_productivity_list"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            VoxProductivityAnalyticsCard(summary = summary)
        }

        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Google Tasks • Calendar • Drive AppData",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = if (isWorkspaceAuthorized) {
                                    "Incremental OAuth scopes active (tasks, calendar.events, drive.appdata)"
                                } else {
                                    "Offline-first Room v29 ready • Connect scopes for two-way Google sync"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (!isWorkspaceAuthorized) {
                            FilledTonalButton(
                                onClick = onConnectWorkspaceScopes,
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("vox_connect_workspace_oauth_button")
                            ) {
                                Text("Authorize")
                            }
                        } else {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = "Workspace Authorized",
                                tint = Color(0xFF10B981)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = { voxViewModel.runTwoWayGoogleTasksSync() },
                            enabled = !isSyncing,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("vox_google_tasks_sync_button")
                        ) {
                            Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Sync Tasks")
                        }
                        OutlinedButton(
                            onClick = { voxViewModel.backupTasksToDriveAppData() },
                            enabled = !isSyncing,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("vox_drive_appdata_backup_button")
                        ) {
                            Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Backup E2EE")
                        }
                        OutlinedButton(
                            onClick = { voxViewModel.restoreTasksFromDriveAppData() },
                            enabled = !isSyncing,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("vox_drive_appdata_restore_button")
                        ) {
                            Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Restore")
                        }
                    }
                }
            }
        }

        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = newTaskTitle,
                        onValueChange = { newTaskTitle = it },
                        label = { Text("New Workspace Task") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vox_new_task_title_input")
                    )
                    OutlinedTextField(
                        value = newTaskDetails,
                        onValueChange = { newTaskDetails = it },
                        label = { Text("Notes / Calendar Description (optional)") },
                        maxLines = 2,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vox_new_task_notes_input")
                    )
                    Button(
                        onClick = {
                            voxViewModel.addWorkspaceTask(newTaskTitle, newTaskDetails)
                            newTaskTitle = ""
                            newTaskDetails = ""
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("vox_add_task_button")
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Add Task")
                    }
                }
            }
        }

        items(tasks, key = { it.itemId }) { task ->
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("vox_task_row_${task.itemId}")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = task.isCompleted,
                        onCheckedChange = { voxViewModel.toggleTaskCompleted(task) },
                        modifier = Modifier.testTag("vox_task_checkbox_${task.itemId}")
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = task.title,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                        )
                        if (task.plainContent.isNotBlank()) {
                            Text(
                                text = task.plainContent,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2
                            )
                        }
                    }
                    IconButton(
                        onClick = { voxViewModel.scheduleTaskOnGoogleCalendar(task) },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("vox_task_calendar_button_${task.itemId}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.CalendarMonth,
                            contentDescription = "Create Google Calendar Event",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(
                        onClick = { voxViewModel.deleteTask(task.itemId) },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("vox_task_delete_button_${task.itemId}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "Delete Task",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WebSocketBridgeTabContent(
    relayHost: String,
    port: Int,
    sessionToken: String,
    connectedClients: Int,
    isServiceRunning: Boolean,
    isLanMode: Boolean,
    voxViewModel: VoxBridgeViewModel
) {
    val context = LocalContext.current
    val consoleUrl = "http://$relayHost:$port/?token=$sessionToken"
    val wsEndpoint = "ws://$relayHost:$port/ws?token=$sessionToken"

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("vox_websocket_bridge_list"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.SwapHoriz, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Unified Port $port HTTP + RFC-6455 WebSocket",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = "Connected Clients: $connectedClients • Dual Stream (#hybrid-chat + Live Channels)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    HorizontalDivider()

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Keep Alive in Background (remoteMessaging FGS)",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                            )
                            Text(
                                text = "Runs VoxWebSocketBridgeService for Samsung DeX & multi-window sessions",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = isServiceRunning,
                            onCheckedChange = { voxViewModel.toggleForegroundBridgeService(it) },
                            modifier = Modifier.testTag("vox_bridge_fgs_switch")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Opt-In Tokenized LAN Mode (0.0.0.0:$port)",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                            )
                            Text(
                                text = if (isLanMode) {
                                    "Active on LAN • Constant-time ?token= check (HTTP 401 on mismatch)"
                                } else {
                                    "Strict local loopback 127.0.0.1:$port only"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = isLanMode,
                            onCheckedChange = { voxViewModel.toggleLanMode(it) },
                            modifier = Modifier.testTag("vox_bridge_lan_switch")
                        )
                    }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "Browser Console URL",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = consoleUrl,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                modifier = Modifier.testTag("vox_bridge_console_url_text")
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "RFC-6455 WebSocket Endpoint",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = wsEndpoint,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                modifier = Modifier.testTag("vox_bridge_ws_url_text")
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("VoxBridge Console URL", consoleUrl))
                            },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("vox_copy_console_url_button")
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Copy URL")
                        }
                        OutlinedButton(
                            onClick = { voxViewModel.rotateBridgeToken() },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("vox_rotate_token_button")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Rotate Token")
                        }
                    }
                }
            }
        }
    }
}
