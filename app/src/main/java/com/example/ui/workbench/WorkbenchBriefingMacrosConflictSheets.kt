package com.example.ui.workbench

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.ViewSidebar
import androidx.compose.material.icons.filled.Workspaces
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.briefing.BriefingUiState
import com.example.briefing.GmailUnreadDigestItem
import com.example.briefing.WorkspaceBriefingService
import com.example.data.db.AppDatabase
import com.example.data.model.ChatSession
import com.example.nexus.data.NexusWorkspaceRepository
import com.example.ui.auth.GoogleAuthManager
import com.example.voice.TextToSpeechManager
import com.example.workbench.StagedSyncConflict
import com.example.workbench.SyncConflictResolverEngine
import com.example.workbench.VoiceMacroEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class IncomingWorkbenchSharePayload(
    val textOrUrl: String = "",
    val streamUris: List<Uri> = emptyList(),
    val mimeType: String = "text/plain"
)

object WorkbenchOverlayController {
    private val _isHubSheetOpen = MutableStateFlow(false)
    val isHubSheetOpen: StateFlow<Boolean> = _isHubSheetOpen.asStateFlow()

    private val _isLiveVisionOpen = MutableStateFlow(false)
    val isLiveVisionOpen: StateFlow<Boolean> = _isLiveVisionOpen.asStateFlow()

    private val _isBriefingOpen = MutableStateFlow(false)
    val isBriefingOpen: StateFlow<Boolean> = _isBriefingOpen.asStateFlow()

    private val _isClipboardOpen = MutableStateFlow(false)
    val isClipboardOpen: StateFlow<Boolean> = _isClipboardOpen.asStateFlow()

    private val _isMacrosAndConflictsOpen = MutableStateFlow(false)
    val isMacrosAndConflictsOpen: StateFlow<Boolean> = _isMacrosAndConflictsOpen.asStateFlow()

    private val _commandPaletteRagDefault = MutableStateFlow(false)
    val commandPaletteRagDefault: StateFlow<Boolean> = _commandPaletteRagDefault.asStateFlow()

    private val _pendingSharePayload = MutableStateFlow<IncomingWorkbenchSharePayload?>(null)
    val pendingSharePayload: StateFlow<IncomingWorkbenchSharePayload?> = _pendingSharePayload.asStateFlow()

    fun openHubSheet() { _isHubSheetOpen.value = true }
    fun closeHubSheet() { _isHubSheetOpen.value = false }
    fun openLiveVision() { _isHubSheetOpen.value = false; _isLiveVisionOpen.value = true }
    fun closeLiveVision() { _isLiveVisionOpen.value = false }
    fun openBriefing() { _isHubSheetOpen.value = false; _isBriefingOpen.value = true }
    fun closeBriefing() { _isBriefingOpen.value = false }
    fun openClipboard() { _isHubSheetOpen.value = false; _isClipboardOpen.value = true }
    fun closeClipboard() { _isClipboardOpen.value = false }
    fun openMacrosAndConflicts() { _isHubSheetOpen.value = false; _isMacrosAndConflictsOpen.value = true }
    fun closeMacrosAndConflicts() { _isMacrosAndConflictsOpen.value = false }
    fun setCommandPaletteRagDefault(rag: Boolean) { _commandPaletteRagDefault.value = rag }
    fun stageIncomingShare(payload: IncomingWorkbenchSharePayload?) { _pendingSharePayload.value = payload }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WorkbenchFivePillarSettingsCard(
    onOpenSpotlight: (Boolean) -> Unit,
    onOpenInkCanvas: () -> Unit,
    onToggleDualPane: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_workbench_five_pillar_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.40f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Filled.Workspaces, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column {
                    Text(
                        text = "Next-Gen Workbench Suite (Note 20 5G & IdeaTab Gen 2)",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "E2EE Handoff & Clipboard • Gemini Live Vision • S-Pen Ink & Ctrl+K • Calendar/Gmail Briefing & Hybrid RAG • Voice Macros",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = { WorkbenchOverlayController.openLiveVision() },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(Icons.Filled.Videocam, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("Live Vision")
                }
                FilledTonalButton(
                    onClick = { WorkbenchOverlayController.openBriefing() },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(Icons.Filled.CalendarMonth, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("Briefing")
                }
                FilledTonalButton(
                    onClick = { onOpenSpotlight(true) },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(Icons.Filled.Search, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("Semantic RAG")
                }
                FilledTonalButton(
                    onClick = onOpenInkCanvas,
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(Icons.Filled.Create, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("S-Pen Ink")
                }
                FilledTonalButton(
                    onClick = { WorkbenchOverlayController.openClipboard() },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(Icons.Filled.Lock, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("E2EE Clips")
                }
                FilledTonalButton(
                    onClick = { WorkbenchOverlayController.openMacrosAndConflicts() },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(Icons.Filled.PlaylistPlay, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("Macros & Merge")
                }
                OutlinedButton(
                    onClick = onToggleDualPane,
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(Icons.Filled.ViewSidebar, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("Dual-Pane Split")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun WorkbenchHubLauncherSheet(
    isOpen: Boolean,
    onOpenSpotlight: (Boolean) -> Unit,
    onOpenInkCanvas: () -> Unit,
    onToggleDualPane: () -> Unit,
    onDismiss: () -> Unit
) {
    if (!isOpen) return
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("workbench_hub_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            WorkbenchFivePillarSettingsCard(
                onOpenSpotlight = { rag ->
                    onDismiss()
                    onOpenSpotlight(rag)
                },
                onOpenInkCanvas = {
                    onDismiss()
                    onOpenInkCanvas()
                },
                onToggleDualPane = {
                    onDismiss()
                    onToggleDualPane()
                }
            )
            Spacer(Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspaceBriefingModalSheet(
    isOpen: Boolean,
    onDismiss: () -> Unit
) {
    if (!isOpen) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val briefingState by WorkspaceBriefingService.uiState.collectAsStateWithLifecycle()
    var replyTarget by remember { mutableStateOf<GmailUnreadDigestItem?>(null) }
    var replyDraftBody by remember { mutableStateOf("") }
    var followUpTitle by remember { mutableStateOf("") }

    val consentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) {
        scope.launch {
            val res = GoogleAuthManager.requestBriefingAuthorization(context)
            if (res != null && !res.accessToken.isNullOrBlank()) {
                WorkspaceBriefingService.generateAndSpeakBriefing(context, speakAloud = true)
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("workspace_briefing_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.CalendarMonth, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Column {
                        Text(
                            text = "Spoken Calendar & Gmail Briefing",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Live schedule + unread priority emails • OAuth 2.0",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(
                    onClick = { TextToSpeechManager.getActiveInstance()?.bargeInAndStop() },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(Icons.Filled.Stop, contentDescription = "Stop spoken briefing")
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        scope.launch {
                            val res = GoogleAuthManager.requestBriefingAuthorization(context)
                            if (res?.hasResolution() == true && res.pendingIntent != null) {
                                consentLauncher.launch(
                                    IntentSenderRequest.Builder(res.pendingIntent!!.intentSender).build()
                                )
                            } else {
                                WorkspaceBriefingService.generateAndSpeakBriefing(context, speakAloud = true)
                            }
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .testTag("briefing_generate_speak_button")
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Generate & Speak Briefing")
                }
            }

            when (val st = briefingState) {
                is BriefingUiState.Idle -> Text(
                    text = "Tap Generate & Speak Briefing to authorize Google Calendar + Gmail and hear your personalized agenda.",
                    style = MaterialTheme.typography.bodySmall
                )
                is BriefingUiState.Loading -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                is BriefingUiState.Error -> Text(
                    text = st.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                is BriefingUiState.Ready -> {
                    if (!st.lastActionBanner.isNullOrBlank()) {
                        Text(
                            text = st.lastActionBanner,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Text(
                            text = st.spokenDigest,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = followUpTitle,
                            onValueChange = { followUpTitle = it },
                            label = { Text("Quick 30m Calendar Follow-Up…") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        FilledTonalButton(
                            onClick = {
                                scope.launch {
                                    val tok = WorkspaceBriefingService.resolveAccessToken(context).orEmpty()
                                    WorkspaceBriefingService.scheduleCalendarFollowUp(
                                        accessToken = tok,
                                        title = followUpTitle,
                                        description = "Scheduled from Gemi Workbench Briefing"
                                    ).onSuccess { followUpTitle = "" }
                                }
                            },
                            enabled = followUpTitle.isNotBlank(),
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(Icons.Filled.Event, contentDescription = "Schedule Calendar follow-up")
                        }
                    }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(st.unreadEmails, key = { it.messageId }) { mail ->
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = mail.subject,
                                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = mail.fromHeader,
                                                style = MaterialTheme.typography.labelSmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        FilledTonalButton(
                                            onClick = { replyTarget = mail },
                                            modifier = Modifier.minimumInteractiveComponentSize()
                                        ) {
                                            Icon(Icons.Filled.Email, contentDescription = null)
                                            Spacer(Modifier.width(4.dp))
                                            Text("Draft")
                                        }
                                    }
                                    if (replyTarget?.messageId == mail.messageId) {
                                        Spacer(Modifier.height(6.dp))
                                        OutlinedTextField(
                                            value = replyDraftBody,
                                            onValueChange = { replyDraftBody = it },
                                            label = { Text("Reply draft body…") },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        Button(
                                            onClick = {
                                                scope.launch {
                                                    val tok = WorkspaceBriefingService.resolveAccessToken(context).orEmpty()
                                                    WorkspaceBriefingService.createGmailReplyDraft(
                                                        accessToken = tok,
                                                        toAddressOrHeader = mail.fromHeader,
                                                        subject = mail.subject,
                                                        bodyText = replyDraftBody,
                                                        threadId = mail.threadId
                                                    ).onSuccess {
                                                        replyTarget = null
                                                        replyDraftBody = ""
                                                        Toast.makeText(context, "Saved draft in Gmail!", Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                            },
                                            enabled = replyDraftBody.isNotBlank(),
                                            modifier = Modifier.minimumInteractiveComponentSize()
                                        ) {
                                            Text("Save Gmail Draft")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceMacrosAndConflictSheet(
    isOpen: Boolean,
    onDismiss: () -> Unit
) {
    if (!isOpen) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val macros by VoiceMacroEngine.macros.collectAsStateWithLifecycle()
    val macroProgress by VoiceMacroEngine.progress.collectAsStateWithLifecycle()
    val conflicts by SyncConflictResolverEngine.conflicts.collectAsStateWithLifecycle()
    val conflictError by SyncConflictResolverEngine.errorMessage.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        VoiceMacroEngine.loadMacros(context)
        SyncConflictResolverEngine.loadConflicts(context)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("macros_and_conflicts_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Chained Voice Macros & Sync Conflict AI Merge",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
            )
            macroProgress?.let { prog ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "${prog.macroTitle} (${prog.currentStepIndex}/${prog.totalSteps}) • ${prog.stepLabel}",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                        )
                        if (!prog.isFinished) {
                            LinearProgressIndicator(
                                progress = { prog.currentStepIndex.toFloat() / prog.totalSteps.coerceAtLeast(1).toFloat() },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else if (prog.outputSummary.isNotBlank()) {
                            Text(prog.outputSummary, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(macros, key = { it.id }) { macro ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(macro.title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold))
                                Text(
                                    text = "Say \"${macro.triggerPhrase}\" • ${macro.steps.size} steps",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Button(
                                onClick = { VoiceMacroEngine.runMacroAsync(context, macro.id, speakCompletion = true) },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("run_macro_${macro.id}")
                            ) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = null)
                                Spacer(Modifier.width(4.dp))
                                Text("Run")
                            }
                        }
                    }
                }

                if (conflicts.isNotEmpty()) {
                    item {
                        Text(
                            text = "Staged Multi-Device Sync Conflicts (${conflicts.size})",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                    items(conflicts, key = { it.conflictId }) { item ->
                        ConflictResolutionCard(
                            item = item,
                            onSmartMerge = {
                                scope.launch { SyncConflictResolverEngine.generateAiSmartMerge(context, item.conflictId) }
                            },
                            onAcceptText = { chosen ->
                                scope.launch { SyncConflictResolverEngine.applyConflictResolution(context, item.conflictId, chosen) }
                            }
                        )
                    }
                }
            }
            if (!conflictError.isNullOrBlank()) {
                Text(conflictError!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun ConflictResolutionCard(
    item: StagedSyncConflict,
    onSmartMerge: () -> Unit,
    onAcceptText: (String) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f))
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${item.title} (${item.localDeviceLabel} ↔ ${item.remoteDeviceLabel})", fontWeight = FontWeight.Bold)
            if (!item.aiMergedDraft.isNullOrBlank()) {
                Text(item.aiMergedDraft, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
                Button(onClick = { onAcceptText(item.aiMergedDraft) }, modifier = Modifier.minimumInteractiveComponentSize()) {
                    Text("Save AI Smart Merge")
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilledTonalButton(onClick = onSmartMerge, modifier = Modifier.minimumInteractiveComponentSize()) {
                    Icon(Icons.Filled.AutoAwesome, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("AI Smart Merge")
                }
                OutlinedButton(onClick = { onAcceptText(item.localText) }, modifier = Modifier.minimumInteractiveComponentSize()) {
                    Text("Keep Local")
                }
                OutlinedButton(onClick = { onAcceptText(item.remoteText) }, modifier = Modifier.minimumInteractiveComponentSize()) {
                    Text("Keep Cloud")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareToGemiRoutingSheet(
    payload: IncomingWorkbenchSharePayload?,
    chats: List<ChatSession>,
    onRouteToChat: (Long?, IncomingWorkbenchSharePayload) -> Unit,
    onDismiss: () -> Unit
) {
    val share = payload ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("share_to_gemi_routing_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Filled.Share, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column {
                    Text("Route Shared Content to Gemi", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                    Text(
                        text = "${share.mimeType} • ${share.streamUris.size} attachment(s)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (share.textOrUrl.isNotBlank()) {
                Text(share.textOrUrl, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        onRouteToChat(chats.firstOrNull()?.id, share)
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f).minimumInteractiveComponentSize()
                ) {
                    Text("Stage in Active Chat")
                }
                FilledTonalButton(
                    onClick = {
                        scope.launch {
                            val db = AppDatabase.getInstance(context.applicationContext)
                            val repo = NexusWorkspaceRepository(context.applicationContext, db.nexusWorkspaceDao())
                            val body = buildString {
                                if (share.textOrUrl.isNotBlank()) append(share.textOrUrl).append("\n\n")
                                share.streamUris.forEach { u -> append("- Shared Attachment URI: `").append(u).append("`\n") }
                            }
                            val saved = repo.saveWorkspaceFile(
                                name = "shared_capture_${System.currentTimeMillis() % 10000}.md",
                                format = "md",
                                content = body,
                                tagsCsv = "shared,inbox",
                                versionSummary = "Captured via Share-to-Gemi"
                            )
                            Toast.makeText(context, "Saved to Nexus: ${saved.name}", Toast.LENGTH_SHORT).show()
                            onDismiss()
                        }
                    },
                    modifier = Modifier.weight(1f).minimumInteractiveComponentSize()
                ) {
                    Icon(Icons.Filled.Description, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("Save Nexus Note")
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
