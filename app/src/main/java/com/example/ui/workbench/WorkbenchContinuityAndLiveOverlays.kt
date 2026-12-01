package com.example.ui.workbench

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.continuity.ContinuityAndClipboardManager
import com.example.continuity.E2eeClipboardDoc
import com.example.continuity.HandoffSessionDoc
import com.example.continuity.VoxBridgeContinuityCrypto
import com.example.data.db.AppDatabase
import com.example.live.GeminiLiveMultimodalEngine
import com.example.live.LiveStudioUiState
import com.example.nexus.data.NexusWorkspaceRepository
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.launch

@Composable
fun CrossDeviceContinuityBanner(
    handoffDoc: HandoffSessionDoc?,
    onResumeHandoff: (HandoffSessionDoc, String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val doc = handoffDoc ?: return
    val context = LocalContext.current
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag("continuity_handoff_banner"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
        tonalElevation = 4.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.SwapHoriz,
                contentDescription = "Cross-device session handoff",
                tint = MaterialTheme.colorScheme.primary
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Continue from ${doc.deviceLabel}",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val draftTag = if (doc.encryptedDraftB64.isNotBlank()) " • E2EE Draft" else ""
                Text(
                    text = "${doc.activeChatTitle.ifBlank { "Active Chat" }} • ${doc.activeAcousticSlot}$draftTag",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Button(
                onClick = {
                    val draft = ContinuityAndClipboardManager.decryptHandoffDraft(context, doc)
                    onResumeHandoff(doc, draft)
                },
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("continuity_handoff_resume_button")
            ) {
                Text("Resume")
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("continuity_handoff_dismiss_button")
            ) {
                Icon(Icons.Filled.Close, contentDescription = "Dismiss continuity banner")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun E2eeUniversalClipboardSheet(
    activeChatId: Long?,
    activeChatTitle: String,
    onInsertIntoComposer: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clips by ContinuityAndClipboardManager.clipboardItems.collectAsStateWithLifecycle()
    val statusMsg by ContinuityAndClipboardManager.statusMessage.collectAsStateWithLifecycle()
    val errMsg by ContinuityAndClipboardManager.continuityError.collectAsStateWithLifecycle()
    var clipDraft by remember { mutableStateOf("") }
    var passphraseInput by remember { mutableStateOf("") }
    var showPassphraseField by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("e2ee_clipboard_sheet")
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Filled.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Column {
                        Text(
                            text = "E2EE Universal Clipboard & Handoff",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "AES-256-GCM encrypted sync • Note 20 5G ↔ IdeaTab Gen 2",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                IconButton(
                    onClick = { showPassphraseField = !showPassphraseField },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(Icons.Filled.Key, contentDescription = "Configure shared Vault E2EE passphrase")
                }
            }

            if (showPassphraseField) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = passphraseInput,
                        onValueChange = { passphraseInput = it },
                        label = { Text("Shared VoxBridge Passphrase (optional)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalButton(
                        onClick = {
                            val uid = FirebaseAuth.getInstance().currentUser?.uid.orEmpty()
                            runCatching {
                                VoxBridgeContinuityCrypto.configureSharedPassphraseKey(context, uid, passphraseInput)
                                passphraseInput = ""
                                showPassphraseField = false
                                Toast.makeText(context, "Updated PBKDF2-SHA256 E2EE key", Toast.LENGTH_SHORT).show()
                            }.onFailure {
                                Toast.makeText(context, it.localizedMessage ?: "Passphrase too short", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Text("Apply Key")
                    }
                }
            }

            OutlinedTextField(
                value = clipDraft,
                onValueChange = { clipDraft = it },
                label = { Text("Encrypt snippet or draft to peer device…") },
                maxLines = 3,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("e2ee_clip_input")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        scope.launch {
                            ContinuityAndClipboardManager.pushEncryptedClip(context, clipDraft)
                                .onSuccess { clipDraft = "" }
                        }
                    },
                    enabled = clipDraft.isNotBlank(),
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .testTag("e2ee_push_clip_button")
                ) {
                    Icon(Icons.Filled.CloudUpload, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Push Encrypted Clip")
                }
                if (activeChatId != null && activeChatId > 0L) {
                    FilledTonalButton(
                        onClick = {
                            scope.launch {
                                ContinuityAndClipboardManager.publishLocalHandoff(
                                    context = context,
                                    activeChatId = activeChatId,
                                    activeChatTitle = activeChatTitle,
                                    draftPlainText = clipDraft
                                )
                            }
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("e2ee_publish_handoff_button")
                    ) {
                        Icon(Icons.Filled.SwapHoriz, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Handoff Chat")
                    }
                }
            }

            if (!statusMsg.isNullOrBlank() || !errMsg.isNullOrBlank()) {
                Text(
                    text = errMsg ?: statusMsg.orEmpty(),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (errMsg != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 280.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (clips.isEmpty()) {
                    item {
                        Text(
                            text = "No encrypted clipboard items yet. Push text, links, or code above to share across devices.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                    }
                }
                items(clips, key = { it.clipId }) { item ->
                    E2eeClipItemCard(
                        item = item,
                        onCopy = {
                            ContinuityAndClipboardManager.copyDecryptedClipToSystemClipboard(context, item)
                        },
                        onInsert = {
                            ContinuityAndClipboardManager.copyDecryptedClipToSystemClipboard(context, item)
                                .onSuccess { plain ->
                                    onInsertIntoComposer(plain)
                                    onDismiss()
                                }
                        },
                        onDelete = {
                            ContinuityAndClipboardManager.deleteClipAsync(context, item.clipId)
                        }
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun E2eeClipItemCard(
    item: E2eeClipboardDoc,
    onCopy: () -> Unit,
    onInsert: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.previewLabel,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${item.clipKind} • AES-256-GCM (${item.sourceHardwareKey})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onCopy, modifier = Modifier.minimumInteractiveComponentSize()) {
                Icon(Icons.Filled.ContentCopy, contentDescription = "Decrypt and copy clip")
            }
            IconButton(onClick = onInsert, modifier = Modifier.minimumInteractiveComponentSize()) {
                Icon(Icons.Filled.ContentPaste, contentDescription = "Decrypt and insert into chat")
            }
            IconButton(onClick = onDelete, modifier = Modifier.minimumInteractiveComponentSize()) {
                Icon(Icons.Filled.Delete, contentDescription = "Delete encrypted clip")
            }
        }
    }
}

@Composable
fun GeminiLiveVisionStudioModal(
    isOpen: Boolean,
    onRequestSpeechDictation: ((String) -> Unit) -> Unit,
    onClose: () -> Unit
) {
    if (!isOpen) return
    BackHandler(onBack = onClose)

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val uiState by GeminiLiveMultimodalEngine.uiState.collectAsStateWithLifecycle()
    val exchanges by GeminiLiveMultimodalEngine.exchanges.collectAsStateWithLifecycle()
    val isCameraEnabled by GeminiLiveMultimodalEngine.isCameraEnabled.collectAsStateWithLifecycle()

    var hasCamPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        hasCamPermission = grants[Manifest.permission.CAMERA] == true || hasCamPermission
        hasMicPermission = grants[Manifest.permission.RECORD_AUDIO] == true || hasMicPermission
    }

    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
    var promptText by remember { mutableStateOf("") }

    DisposableEffect(Unit) {
        GeminiLiveMultimodalEngine.startLiveSession(context)
        if (!hasCamPermission || !hasMicPermission) {
            permLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
        }
        onDispose {
            GeminiLiveMultimodalEngine.stopLiveSession(context)
        }
    }

    LaunchedEffect(hasCamPermission, isCameraEnabled, previewViewRef) {
        val pv = previewViewRef ?: return@LaunchedEffect
        if (!hasCamPermission || !isCameraEnabled) return@LaunchedEffect
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            runCatching {
                val provider = providerFuture.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(pv.surfaceProvider)
                }
                provider.unbindAll()
                provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview
                )
            }
        }, ContextCompat.getMainExecutor(context))
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .testTag("gemini_live_vision_studio_modal"),
        color = Color(0xFF070B14)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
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
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Filled.AutoAwesome, contentDescription = null, tint = Color(0xFF00E5FF))
                    Column {
                        Text(
                            text = "Gemini Live Voice & Vision Studio",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = Color.White
                        )
                        Text(
                            text = "gemini-3.8-flash • MicMutex Locked • Instant Barge-In",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF94A3B8)
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(
                        checked = isCameraEnabled,
                        onCheckedChange = { GeminiLiveMultimodalEngine.setCameraEnabled(it) },
                        modifier = Modifier.testTag("live_studio_camera_switch")
                    )
                    IconButton(
                        onClick = onClose,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("live_studio_close_button")
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = "Close Live Vision Studio", tint = Color.White)
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.45f)
                    .clip(RoundedCornerShape(20.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xFF0F172A), Color(0xFF1E293B))
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (hasCamPermission && isCameraEnabled) {
                    AndroidView(
                        factory = { ctx ->
                            PreviewView(ctx).apply {
                                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                                previewViewRef = this
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(16.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Videocam,
                            contentDescription = null,
                            tint = Color(0xFF38BDF8),
                            modifier = Modifier.size(36.dp)
                        )
                        Text(
                            text = if (!hasCamPermission) "Camera permission needed for live visual grounding"
                            else "Voice-only Live Mode (Camera paused)",
                            color = Color.White,
                            style = MaterialTheme.typography.bodyMedium
                        )
                        if (!hasCamPermission) {
                            OutlinedButton(
                                onClick = {
                                    permLauncher.launch(
                                        arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
                                    )
                                },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Text("Grant Camera & Mic")
                            }
                        }
                    }
                }
            }

            LiveStatusCard(uiState = uiState)

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.30f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(exchanges.takeLast(8), key = { it.id }) { turn ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF111827))
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                text = "You${if (turn.hasCameraFrame) " [Camera]" else ""}: ${turn.userPrompt}",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color(0xFF38BDF8)
                            )
                            Text(
                                text = turn.modelReply,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFE2E8F0)
                            )
                        }
                    }
                }
            }

            OutlinedTextField(
                value = promptText,
                onValueChange = { promptText = it },
                placeholder = { Text("Ask about camera view or speak live…") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("live_studio_prompt_input")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = {
                        GeminiLiveMultimodalEngine.triggerBargeIn()
                        onRequestSpeechDictation { spoken ->
                            val frame: Bitmap? = previewViewRef?.bitmap
                            GeminiLiveMultimodalEngine.submitLiveTurn(spoken, frame, speakAloud = true)
                        }
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("live_studio_speak_bargein_button")
                ) {
                    Icon(Icons.Filled.Mic, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("Speak / Barge-In")
                }

                OutlinedButton(
                    onClick = { GeminiLiveMultimodalEngine.triggerBargeIn() },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("live_studio_halt_tts_button")
                ) {
                    Icon(Icons.Filled.Stop, contentDescription = "Stop speaking")
                }

                FilledTonalButton(
                    onClick = {
                        val frame: Bitmap? = previewViewRef?.bitmap
                        scope.launch {
                            val db = AppDatabase.getInstance(context.applicationContext)
                            val repo = NexusWorkspaceRepository(context.applicationContext, db.nexusWorkspaceDao())
                            GeminiLiveMultimodalEngine.snapFrameToNexusNote(frame, promptText, repo)
                                .onSuccess { saved ->
                                    Toast.makeText(context, "Saved Nexus Note: ${saved.name}", Toast.LENGTH_SHORT).show()
                                }
                        }
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("live_studio_snap_nexus_button")
                ) {
                    Icon(Icons.Filled.Description, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("Snap Note")
                }

                Button(
                    onClick = {
                        val frame: Bitmap? = previewViewRef?.bitmap
                        GeminiLiveMultimodalEngine.submitLiveTurn(promptText, frame, speakAloud = true)
                        promptText = ""
                    },
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .testTag("live_studio_send_button")
                ) {
                    Icon(Icons.Filled.CameraAlt, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.Filled.Send, contentDescription = "Send live multimodal prompt")
                }
            }
        }
    }
}

@Composable
private fun LiveStatusCard(uiState: LiveStudioUiState) {
    val (badge, detail, tint) = when (uiState) {
        is LiveStudioUiState.Idle -> Triple("READY", "Tap Speak or Send to stream voice + camera.", Color(0xFF94A3B8))
        is LiveStudioUiState.Listening -> Triple(
            if (uiState.bargeInTriggered) "BARGE-IN ACTIVE" else "LISTENING",
            if (uiState.bargeInTriggered) "Halted TTS mid-sentence — listening to you now."
            else "Ready for live spoken or visual prompt.",
            Color(0xFF10B981)
        )
        is LiveStudioUiState.Thinking -> Triple("ANALYZING", uiState.promptPreview, Color(0xFFF59E0B))
        is LiveStudioUiState.Streaming -> Triple("STREAMING", uiState.partialReply, Color(0xFF00E5FF))
        is LiveStudioUiState.Speaking -> Triple("SPEAKING (BARGE-IN READY)", uiState.fullReply, Color(0xFFB388FF))
        is LiveStudioUiState.SnappedNoteSaved -> Triple("SAVED TO NEXUS", "${uiState.fileName} — ${uiState.summary}", Color(0xFF10B981))
        is LiveStudioUiState.Error -> Triple("LIVE ERROR", uiState.message, Color(0xFFEF4444))
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = Color(0xFF111827),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.55f))
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(text = badge, style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), color = tint)
            Text(text = detail, style = MaterialTheme.typography.bodySmall, color = Color.White, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}
