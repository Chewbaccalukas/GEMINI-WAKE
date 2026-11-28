package com.example.nexus.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.ui.res.stringResource
import com.example.R
import com.example.nexus.data.TaskAndNoteEntity
import com.example.security.VaultSessionManager
import com.example.ui.auth.AuthViewModel
import com.example.ui.auth.GoogleAuthManager
import com.example.util.AppSettingsManager
import com.example.voice.AudioRouteTarget
import com.example.voice.SpeechRecognitionCoordinator
import com.google.android.gms.auth.api.signin.GoogleSignIn
import kotlinx.coroutines.launch

@Composable
fun NexusFilesEditorTabContent(
    nexusViewModel: NexusWorkspaceViewModel,
    speechCoordinator: SpeechRecognitionCoordinator?,
    onLaunchSafOpen: () -> Unit,
    onLaunchSafCreateDocument: (String, String) -> Unit
) {
    val files by nexusViewModel.workspaceFiles.collectAsStateWithLifecycle()
    val selectedId by nexusViewModel.selectedFileId.collectAsStateWithLifecycle()
    val editorTitle by nexusViewModel.editorTitle.collectAsStateWithLifecycle()
    val editorContent by nexusViewModel.editorContent.collectAsStateWithLifecycle()
    val versions by nexusViewModel.activeFileVersions.collectAsStateWithLifecycle()
    val activeRoute = speechCoordinator?.activeAudioRouteTarget?.collectAsStateWithLifecycle()?.value
        ?: AudioRouteTarget.MAIN_CHAT
    val isDictatingEditor = (speechCoordinator?.isDictating?.collectAsStateWithLifecycle()?.value == true) &&
        activeRoute == AudioRouteTarget.NEXUS_FILE_EDITOR
    val waveform by (speechCoordinator?.waveformHistory?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(emptyList()) })
    val isWorkspacePdfExportInProgress by nexusViewModel.isWorkspacePdfExportInProgress.collectAsStateWithLifecycle()
    var showVersions by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Horizontal quick-select file strip + New + SAF Open
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AssistChip(
                onClick = { nexusViewModel.startNewFile() },
                label = { Text("New") },
                leadingIcon = { Icon(Icons.Default.Add, contentDescription = "New workspace file", modifier = Modifier.size(16.dp)) },
                modifier = Modifier.testTag("nexus_new_file_chip")
            )
            AssistChip(
                onClick = onLaunchSafOpen,
                label = { Text("Open SAF") },
                leadingIcon = { Icon(Icons.Default.FolderOpen, contentDescription = "Open document via SAF", modifier = Modifier.size(16.dp)) },
                modifier = Modifier.testTag("nexus_open_saf_chip")
            )
            files.forEach { file ->
                FilterChip(
                    selected = file.id == selectedId,
                    onClick = { nexusViewModel.selectFile(file) },
                    label = {
                        Text(
                            text = file.name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    leadingIcon = if (file.isPinned) {
                        { Icon(Icons.Default.PushPin, contentDescription = "Pinned", modifier = Modifier.size(14.dp)) }
                    } else null,
                    modifier = Modifier.testTag("nexus_file_chip_${file.id}")
                )
            }
        }

        // Title + Voice Dictation + Save + Pin + Versions
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedTextField(
                value = editorTitle,
                onValueChange = nexusViewModel::updateEditorTitle,
                singleLine = true,
                label = { Text("File name") },
                modifier = Modifier
                    .weight(1f)
                    .testTag("nexus_editor_title_input")
            )
            IconButton(
                onClick = {
                    if (speechCoordinator != null) {
                        if (isDictatingEditor) {
                            speechCoordinator.stopRoutedDictation()
                        } else {
                            speechCoordinator.startRoutedDictation(
                                target = AudioRouteTarget.NEXUS_FILE_EDITOR,
                                onFinal = { spoken -> nexusViewModel.appendDictatedTextToEditor(spoken) }
                            )
                        }
                    }
                },
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("nexus_editor_voice_dictate_button")
            ) {
                Icon(
                    imageVector = if (isDictatingEditor) Icons.Default.Stop else Icons.Default.Mic,
                    contentDescription = if (isDictatingEditor) "Stop File Editor Dictation" else "Dictate into File Editor",
                    tint = if (isDictatingEditor) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
                )
            }
            IconButton(
                onClick = { nexusViewModel.saveActiveEditorFile() },
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("nexus_editor_save_button")
            ) {
                Icon(Icons.Default.Save, contentDescription = "Save file & snapshot")
            }
            IconButton(
                onClick = { showVersions = !showVersions },
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("nexus_editor_versions_button")
            ) {
                Icon(Icons.Default.History, contentDescription = "Toggle version snapshots")
            }
        }

        if (isDictatingEditor && waveform.isNotEmpty()) {
            LiveCoordinatorWaveformStrip(waveform = waveform, label = "Dictating -> File Editor")
        }

        if (showVersions && versions.isNotEmpty()) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 120.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                LazyColumn(contentPadding = PaddingValues(8.dp)) {
                    items(versions, key = { it.versionId }) { ver ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "v${ver.versionNumber} • ${ver.summary}",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = { nexusViewModel.restoreVersion(ver) },
                                modifier = Modifier.testTag("nexus_restore_version_${ver.versionNumber}")
                            ) {
                                Text("Restore")
                            }
                        }
                    }
                }
            }
        }

        OutlinedTextField(
            value = editorContent,
            onValueChange = nexusViewModel::updateEditorContent,
            label = { Text("Workspace Editor (.md, .csv, .json, .txt, .docx)") },
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .testTag("nexus_editor_content_input")
        )

        // Export & Cloud Queue action bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilledTonalButton(
                onClick = { nexusViewModel.openChatExportDialog() },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("nexus_files_export_chat_button")
            ) {
                Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.nexus_export_chat_button))
            }
            OutlinedButton(
                onClick = {
                    nexusViewModel.stageExportCurrentFileAsPdfAsync { suggested ->
                        onLaunchSafCreateDocument("application/pdf", suggested)
                    }
                },
                enabled = !isWorkspacePdfExportInProgress,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("nexus_export_pdf_button")
            ) {
                if (isWorkspacePdfExportInProgress) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .size(16.dp)
                            .testTag("nexus_export_pdf_button_spinner"),
                        strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text("Export A4 PDF")
            }
            OutlinedButton(
                onClick = {
                    val suggested = nexusViewModel.stageExportCurrentFileAsDocx()
                    onLaunchSafCreateDocument(
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                        suggested
                    )
                },
                modifier = Modifier.testTag("nexus_export_docx_button")
            ) {
                Text("Export .DOCX")
            }
            OutlinedButton(
                onClick = { nexusViewModel.queueActiveFileToDrive() },
                modifier = Modifier.testTag("nexus_queue_drive_button")
            ) {
                Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Drive v3")
            }
            OutlinedButton(
                onClick = { nexusViewModel.queueActiveFileToGoogleDocsAst() },
                modifier = Modifier.testTag("nexus_queue_docs_button")
            ) {
                Icon(Icons.Default.Description, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Docs AST")
            }
            if (selectedId != null) {
                IconButton(
                    onClick = { selectedId?.let { nexusViewModel.togglePinFile(it) } },
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Icon(Icons.Default.PushPin, contentDescription = "Toggle pin file")
                }
                IconButton(
                    onClick = { selectedId?.let { nexusViewModel.deleteFile(it) } },
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Icon(Icons.Default.Delete, contentDescription = "Delete file")
                }
            }
        }
    }
}

@Composable
fun NexusConverterTabContent(nexusViewModel: NexusWorkspaceViewModel) {
    val input by nexusViewModel.converterInput.collectAsStateWithLifecycle()
    val output by nexusViewModel.converterOutput.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            AssistChip(
                onClick = { nexusViewModel.loadActiveFileIntoConverter() },
                label = { Text("Load Active File") },
                modifier = Modifier.testTag("nexus_converter_load_active")
            )
            AssistChip(
                onClick = { nexusViewModel.runConversion("CSV_TO_JSON") },
                label = { Text("CSV -> JSON") },
                modifier = Modifier.testTag("nexus_converter_csv_to_json")
            )
            AssistChip(
                onClick = { nexusViewModel.runConversion("JSON_TO_CSV") },
                label = { Text("JSON -> CSV") },
                modifier = Modifier.testTag("nexus_converter_json_to_csv")
            )
            AssistChip(
                onClick = { nexusViewModel.runConversion("CSV_TO_MD") },
                label = { Text("CSV -> MD Table") },
                modifier = Modifier.testTag("nexus_converter_csv_to_md")
            )
        }

        OutlinedTextField(
            value = input,
            onValueChange = nexusViewModel::updateConverterInput,
            label = { Text("Source Payload (RFC-4180 CSV / JSON)") },
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .testTag("nexus_converter_input")
        )

        OutlinedTextField(
            value = output,
            onValueChange = {},
            readOnly = true,
            label = { Text("Converted Output") },
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .testTag("nexus_converter_output")
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { nexusViewModel.saveConvertedOutputAsFile("json") },
                enabled = output.isNotBlank(),
                modifier = Modifier.testTag("nexus_save_converted_json")
            ) { Text("Save .JSON") }
            OutlinedButton(
                onClick = { nexusViewModel.saveConvertedOutputAsFile("csv") },
                enabled = output.isNotBlank(),
                modifier = Modifier.testTag("nexus_save_converted_csv")
            ) { Text("Save .CSV") }
            OutlinedButton(
                onClick = { nexusViewModel.saveConvertedOutputAsFile("md") },
                enabled = output.isNotBlank(),
                modifier = Modifier.testTag("nexus_save_converted_md")
            ) { Text("Save .MD") }
        }
    }
}

@Composable
fun NexusTasksAndVaultTabContent(
    nexusViewModel: NexusWorkspaceViewModel,
    speechCoordinator: SpeechRecognitionCoordinator?
) {
    val context = LocalContext.current
    val items by nexusViewModel.tasksAndNotes.collectAsStateWithLifecycle()
    val draftTitle by nexusViewModel.vaultDraftTitle.collectAsStateWithLifecycle()
    val draftBody by nexusViewModel.vaultDraftBody.collectAsStateWithLifecycle()
    val isVaultUnlocked by VaultSessionManager.isVaultUnlocked.collectAsStateWithLifecycle()
    val requireVaultLock by AppSettingsManager.requireVaultLock.collectAsStateWithLifecycle()
    val activeRoute = speechCoordinator?.activeAudioRouteTarget?.collectAsStateWithLifecycle()?.value
        ?: AudioRouteTarget.MAIN_CHAT
    val isDictatingVault = (speechCoordinator?.isDictating?.collectAsStateWithLifecycle()?.value == true) &&
        activeRoute == AudioRouteTarget.NEXUS_VAULT_NOTE
    var pinCodeInput by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Vault Security Posture Header
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        imageVector = if (isVaultUnlocked) Icons.Default.LockOpen else Icons.Default.Lock,
                        contentDescription = null,
                        tint = if (isVaultUnlocked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    )
                    Column {
                        Text(
                            text = if (isVaultUnlocked) "AES-256-GCM Hardware Vault Ready" else "Hardware Vault Locked",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (requireVaultLock) "Optional Lock Active (Note 20 Biometric / PIN / TOTP)" else "Zero-Lockout Active (Optional lock in Settings)",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                if (requireVaultLock && isVaultUnlocked) {
                    TextButton(
                        onClick = { VaultSessionManager.lockVaultNow() },
                        modifier = Modifier.testTag("nexus_lock_vault_now_button")
                    ) { Text("Lock") }
                }
            }
        }

        if (requireVaultLock && !isVaultUnlocked) {
            VaultUnlockControlsCard(
                pinCodeInput = pinCodeInput,
                onPinCodeChange = { pinCodeInput = it },
                onUnlocked = {
                    pinCodeInput = ""
                    nexusViewModel.postStatus("Hardware Vault unlocked")
                },
                onError = { msg -> nexusViewModel.postStatus(msg) }
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(
                    value = draftTitle,
                    onValueChange = nexusViewModel::updateVaultDraftTitle,
                    singleLine = true,
                    label = { Text("Task or Encrypted Vault Note title") },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("nexus_vault_title_input")
                )
                IconButton(
                    onClick = {
                        if (speechCoordinator != null) {
                            if (isDictatingVault) {
                                speechCoordinator.stopRoutedDictation()
                            } else {
                                speechCoordinator.startRoutedDictation(
                                    target = AudioRouteTarget.NEXUS_VAULT_NOTE,
                                    onFinal = { spoken -> nexusViewModel.appendDictatedTextToVaultDraft(spoken) }
                                )
                            }
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("nexus_vault_voice_dictate_button")
                ) {
                    Icon(
                        imageVector = if (isDictatingVault) Icons.Default.Stop else Icons.Default.Mic,
                        contentDescription = "Dictate into Vault Note",
                        tint = if (isDictatingVault) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
                    )
                }
            }

            OutlinedTextField(
                value = draftBody,
                onValueChange = nexusViewModel::updateVaultDraftBody,
                maxLines = 3,
                label = { Text("Details or secret note body (AES-256-GCM at rest)") },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("nexus_vault_body_input")
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { nexusViewModel.saveEncryptedVaultNote() },
                    modifier = Modifier.testTag("nexus_save_encrypted_note_button")
                ) {
                    Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Encrypt Note")
                }
                OutlinedButton(
                    onClick = { nexusViewModel.addQuickTask(draftTitle) },
                    modifier = Modifier.testTag("nexus_add_task_button")
                ) {
                    Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Add Task")
                }
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(items, key = { it.itemId }) { item ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (item.itemType == TaskAndNoteEntity.TYPE_TASK) {
                                Checkbox(
                                    checked = item.isCompleted,
                                    onCheckedChange = { nexusViewModel.toggleTaskDone(item.itemId) }
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = "Encrypted Vault Note",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                val preview = remember(item, isVaultUnlocked) {
                                    nexusViewModel.decryptNotePreview(item)
                                }
                                if (preview.isNotBlank()) {
                                    Text(
                                        text = preview,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            IconButton(
                                onClick = { nexusViewModel.deleteTaskOrNote(item.itemId) },
                                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = "Delete item")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
fun NexusSyncAndDiagnosticsTabContent(
    nexusViewModel: NexusWorkspaceViewModel,
    onLaunchSafCreateDocument: (String, String) -> Unit,
    authViewModel: AuthViewModel = viewModel()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val authState by GoogleAuthManager.authUiState.collectAsStateWithLifecycle()
    val vmUser by authViewModel.currentUser.collectAsStateWithLifecycle()
    val accountName by authViewModel.googleAccountName.collectAsStateWithLifecycle()
    val accountEmail by authViewModel.googleAccountEmail.collectAsStateWithLifecycle()
    val isDriveAuthorized by authViewModel.isDriveScopeAuthorized.collectAsStateWithLifecycle()
    val pendingOps by nexusViewModel.pendingSyncOps.collectAsStateWithLifecycle()
    val logs by nexusViewModel.diagnosticLogs.collectAsStateWithLifecycle()
    val recentThreads by nexusViewModel.recentThreadMessages.collectAsStateWithLifecycle()
    val focusedThreadId by nexusViewModel.focusedSyncThreadId.collectAsStateWithLifecycle()

    val googleDriveSignInLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(result.data)
        authViewModel.handleGoogleSignInResult(
            context = context,
            completedTask = task,
            onSuccess = {
                nexusViewModel.postStatus("Signed in with Google Drive scope — [WM-02] cloud sync active")
                nexusViewModel.triggerSyncNow()
            },
            onError = { err ->
                nexusViewModel.postStatus(err.localizedMessage ?: "Google Drive Sign-In failed")
            }
        )
    }

    val workspaceConsentSenderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { _ ->
        authViewModel.syncDriveFileAccessToken(context) { token ->
            if (!token.isNullOrBlank()) {
                nexusViewModel.postStatus("Drive file scope authorized & Workspace token synced")
            }
        }
    }

    val effectiveUser = vmUser ?: authState.currentUser
    val effectiveEmail = accountEmail ?: effectiveUser?.email
    val effectiveName = accountName ?: effectiveUser?.displayName

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Optional Google Account & Workspace Cloud Sync Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = when {
                        !effectiveName.isNullOrBlank() && !effectiveEmail.isNullOrBlank() ->
                            "Signed in: $effectiveName ($effectiveEmail)"
                        effectiveEmail != null -> "Signed in: $effectiveEmail"
                        else -> "Offline-First Mode (Not signed in)"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (isDriveAuthorized) {
                        "Google Drive (`drive.file`) token synced & ready. [WM-02] outbox syncs to Cloud Firestore, Drive v3, and Docs v1 AST."
                    } else {
                        "Local Room works 100% offline. Sign in with Google anytime to sync [WM-02] outbox to Cloud Firestore, Drive v3, and Docs v1 AST."
                    },
                    style = MaterialTheme.typography.bodySmall
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (effectiveUser == null) {
                        Button(
                            onClick = {
                                authViewModel.signInWithCredentialManager(
                                    context = context,
                                    syncDriveToken = true,
                                    onSuccess = {
                                        nexusViewModel.postStatus("Signed in to Google — [WM-02] cloud sync active")
                                        nexusViewModel.triggerSyncNow()
                                    },
                                    onError = { err ->
                                        nexusViewModel.postStatus(err)
                                        runCatching {
                                            googleDriveSignInLauncher.launch(
                                                authViewModel.getGoogleSignInClient(context).signInIntent
                                            )
                                        }
                                    }
                                )
                            },
                            modifier = Modifier.testTag("nexus_google_sign_in_button")
                        ) {
                            Text("Sign in with Google")
                        }
                    } else {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    val res = GoogleAuthManager.requestWorkspaceReadWriteAuthorization(context)
                                    if (res != null && !res.accessToken.isNullOrBlank() && !res.hasResolution()) {
                                        nexusViewModel.postStatus("Drive & Docs read/write scopes authorized")
                                    } else if (res?.hasResolution() == true && res.pendingIntent != null) {
                                        runCatching {
                                            workspaceConsentSenderLauncher.launch(
                                                IntentSenderRequest.Builder(res.pendingIntent!!.intentSender).build()
                                            )
                                        }.onFailure {
                                            nexusViewModel.postStatus("Workspace authorization requested")
                                        }
                                    } else {
                                        runCatching {
                                            googleDriveSignInLauncher.launch(
                                                authViewModel.getGoogleSignInClient(context).signInIntent
                                            )
                                        }.onFailure {
                                            nexusViewModel.postStatus("Workspace authorization requested")
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.testTag("nexus_authorize_workspace_button")
                        ) {
                            Text(if (isDriveAuthorized) "Drive & Docs Ready" else "Authorize Drive & Docs")
                        }
                        TextButton(
                            onClick = {
                                authViewModel.signOut(context) {
                                    nexusViewModel.postStatus("Signed out — local Room preserved")
                                }
                            },
                            modifier = Modifier.testTag("nexus_google_sign_out_button")
                        ) {
                            Text("Sign Out")
                        }
                    }
                    OutlinedButton(
                        onClick = { nexusViewModel.triggerSyncNow() },
                        modifier = Modifier.testTag("nexus_trigger_wm02_sync_button")
                    ) {
                        Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Sync Now (${pendingOps.size})")
                    }
                }
            }
        }

        if (recentThreads.isNotEmpty() || !focusedThreadId.isNullOrBlank()) {
            val threadGroups = remember(recentThreads) {
                recentThreads.groupBy { msg ->
                    msg.threadId.trim().ifBlank { msg.channel.trim().ifBlank { "multi_gemini_sync" } }
                }
            }
            val activeThreadKey = focusedThreadId?.takeIf { threadGroups.containsKey(it) || recentThreads.isEmpty() }
                ?: threadGroups.keys.firstOrNull()
            val displayedTurns = remember(recentThreads, activeThreadKey) {
                if (activeThreadKey == null) {
                    recentThreads.take(5)
                } else {
                    (threadGroups[activeThreadKey] ?: emptyList()).sortedByDescending { it.timestampMs }.take(5)
                }
            }

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("nexus_sync_threads_card"),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.nexus_sync_threads_card_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                    if (threadGroups.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            threadGroups.forEach { (threadKey, turns) ->
                                val label = turns.firstOrNull()?.channel?.ifBlank { threadKey } ?: threadKey
                                FilterChip(
                                    selected = threadKey == activeThreadKey,
                                    onClick = { nexusViewModel.setFocusedSyncThread(threadKey) },
                                    label = {
                                        Text(
                                            text = "$label (${turns.size})",
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    modifier = Modifier.testTag("nexus_sync_thread_chip_$threadKey")
                                )
                            }
                        }
                    }
                    if (displayedTurns.isEmpty()) {
                        Text(
                            text = stringResource(R.string.nexus_sync_threads_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        displayedTurns.forEach { turn ->
                            Text(
                                text = "[${turn.role}] ${turn.content}",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // Diagnostic Export Controls
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = {
                    nexusViewModel.stageExportDiagnostics("pdf") { name ->
                        onLaunchSafCreateDocument("application/pdf", name)
                    }
                },
                modifier = Modifier.testTag("nexus_export_diag_pdf")
            ) { Text("Export Logs PDF") }
            OutlinedButton(
                onClick = {
                    nexusViewModel.stageExportDiagnostics("csv") { name ->
                        onLaunchSafCreateDocument("text/csv", name)
                    }
                },
                modifier = Modifier.testTag("nexus_export_diag_csv")
            ) { Text("Export Logs CSV") }
            OutlinedButton(
                onClick = {
                    nexusViewModel.stageExportDiagnostics("json") { name ->
                        onLaunchSafCreateDocument("application/json", name)
                    }
                },
                modifier = Modifier.testTag("nexus_export_diag_json")
            ) { Text("Export Logs JSON") }
        }

        HorizontalDivider()

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items(logs, key = { it.logId }) { log ->
                Text(
                    text = "[${log.level}] ${log.subsystem}/${log.eventTag}: ${log.message}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                )
            }
        }
    }
}

@Composable
fun VaultUnlockControlsCard(
    pinCodeInput: String,
    onPinCodeChange: (String) -> Unit,
    onUnlocked: () -> Unit,
    onError: (String) -> Unit
) {
    val context = LocalContext.current
    val fragmentActivity = remember(context) {
        var cur: Context? = context
        var found: FragmentActivity? = null
        while (cur is android.content.ContextWrapper) {
            if (cur is FragmentActivity) {
                found = cur
                break
            }
            cur = cur.baseContext
        }
        found
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vault_unlock_controls_card"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Unlock Gemi Hardware Vault",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            OutlinedTextField(
                value = pinCodeInput,
                onValueChange = onPinCodeChange,
                singleLine = true,
                label = { Text("Enter Vault PIN or 6-digit RFC 6238 TOTP") },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("vault_unlock_code_input")
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        val okPin = VaultSessionManager.verifyPinAndUnlock(context, pinCodeInput)
                        val okTotp = if (!okPin) {
                            VaultSessionManager.verifyEnrolledTotpAndUnlock(context, pinCodeInput)
                        } else true
                        if (okPin || okTotp) {
                            onUnlocked()
                        } else {
                            onError("Invalid PIN or TOTP code.")
                        }
                    },
                    modifier = Modifier.testTag("vault_unlock_verify_button")
                ) {
                    Text("Verify PIN / TOTP")
                }
                if (fragmentActivity != null) {
                    OutlinedButton(
                        onClick = {
                            VaultSessionManager.authenticateWithBiometrics(
                                activity = fragmentActivity,
                                onSuccess = onUnlocked,
                                onError = onError
                            )
                        },
                        modifier = Modifier.testTag("vault_unlock_biometric_button")
                    ) {
                        Text("Note 20 Biometric")
                    }
                }
            }
        }
    }
}

@Composable
fun LiveCoordinatorWaveformStrip(
    waveform: List<Float>,
    label: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.tertiary)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(end = 4.dp)
        )
        Row(
            modifier = Modifier
                .weight(1f)
                .height(18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            waveform.takeLast(24).forEach { bar ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height((4.dp + (14.dp * bar.coerceIn(0.05f, 1f))))
                        .clip(RoundedCornerShape(2.dp))
                        .background(MaterialTheme.colorScheme.primary)
                )
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
fun GemiAccountAndHardwareVaultSettingsCard(
    authViewModel: AuthViewModel = viewModel()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val authState by GoogleAuthManager.authUiState.collectAsStateWithLifecycle()
    val vmUser by authViewModel.currentUser.collectAsStateWithLifecycle()
    val accountName by authViewModel.googleAccountName.collectAsStateWithLifecycle()
    val accountEmail by authViewModel.googleAccountEmail.collectAsStateWithLifecycle()
    val isDriveAuthorized by authViewModel.isDriveScopeAuthorized.collectAsStateWithLifecycle()
    val requireStartupLock by AppSettingsManager.requireStartupLock.collectAsStateWithLifecycle()
    val requireVaultLock by AppSettingsManager.requireVaultLock.collectAsStateWithLifecycle()
    var newPinText by remember { mutableStateOf("") }
    var enrolledTotpSecret by remember { mutableStateOf(VaultSessionManager.getEnrolledTotpSecret(context)) }
    var feedback by remember { mutableStateOf<String?>(null) }

    val settingsGoogleDriveSignInLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(result.data)
        authViewModel.handleGoogleSignInResult(
            context = context,
            completedTask = task,
            onSuccess = {
                feedback = "Signed in with Google & Drive scope"
            },
            onError = { err ->
                feedback = err.localizedMessage ?: "Google Sign-In failed"
            }
        )
    }

    val settingsWorkspaceConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { _ ->
        authViewModel.syncDriveFileAccessToken(context) { token ->
            feedback = if (!token.isNullOrBlank()) {
                "Google Drive (`drive.file`) access token synced"
            } else {
                "Drive authorization updated"
            }
        }
    }

    val effectiveUser = vmUser ?: authState.currentUser
    val effectiveEmail = accountEmail ?: effectiveUser?.email
    val effectiveName = accountName ?: effectiveUser?.displayName

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_gemi_vault_and_account_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Gemi Cloud Account & Optional Hardware Vault",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
            )
            Text(
                text = when {
                    !effectiveName.isNullOrBlank() && !effectiveEmail.isNullOrBlank() ->
                        "Google Account: $effectiveName ($effectiveEmail)" +
                            if (isDriveAuthorized) " • Drive Ready" else ""
                    effectiveEmail != null ->
                        "Google Account: $effectiveEmail" +
                            if (isDriveAuthorized) " • Drive Ready" else ""
                    else -> "Offline-First Active — Sign in optionally for Firestore, Drive v3 & Docs AST sync"
                },
                style = MaterialTheme.typography.bodySmall
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (effectiveUser == null) {
                    Button(
                        onClick = {
                            authViewModel.signInWithCredentialManager(
                                context = context,
                                syncDriveToken = true,
                                onSuccess = { feedback = "Signed in with Google" },
                                onError = { err ->
                                    feedback = err
                                    runCatching {
                                        settingsGoogleDriveSignInLauncher.launch(
                                            authViewModel.getGoogleSignInClient(context).signInIntent
                                        )
                                    }
                                }
                            )
                        },
                        modifier = Modifier.testTag("settings_google_sign_in_button")
                    ) { Text("Sign in with Google") }
                } else {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val res = GoogleAuthManager.requestWorkspaceReadWriteAuthorization(context)
                                if (res != null && !res.accessToken.isNullOrBlank() && !res.hasResolution()) {
                                    feedback = "Authorized Drive & Docs scopes"
                                } else if (res?.hasResolution() == true && res.pendingIntent != null) {
                                    runCatching {
                                        settingsWorkspaceConsentLauncher.launch(
                                            IntentSenderRequest.Builder(res.pendingIntent!!.intentSender).build()
                                        )
                                    }.onFailure {
                                        feedback = "Requested Drive & Docs scopes"
                                    }
                                } else {
                                    runCatching {
                                        settingsGoogleDriveSignInLauncher.launch(
                                            authViewModel.getGoogleSignInClient(context).signInIntent
                                        )
                                    }.onFailure {
                                        feedback = "Requested Drive & Docs scopes"
                                    }
                                }
                            }
                        },
                        modifier = Modifier.testTag("settings_authorize_drive_docs_button")
                    ) { Text(if (isDriveAuthorized) "Drive/Docs Connected" else "Authorize Drive/Docs") }
                    TextButton(
                        onClick = {
                            authViewModel.signOut(context) {
                                feedback = "Signed out (local Room preserved)"
                            }
                        },
                        modifier = Modifier.testTag("settings_google_sign_out_button")
                    ) { Text("Sign Out") }
                }
            }

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Optional Vault Lock (Biometric / PIN / TOTP)", style = MaterialTheme.typography.bodyMedium)
                    Text("Protects AES-256-GCM Vault notes while keeping chat & wake words unlocked", style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = requireVaultLock,
                    onCheckedChange = { enabled ->
                        if (enabled && !VaultSessionManager.hasConfiguredPin(context) && enrolledTotpSecret == null) {
                            feedback = "Configure a Vault PIN or TOTP below before enabling lock."
                        } else {
                            AppSettingsManager.setRequireVaultLock(context, enabled)
                        }
                    },
                    modifier = Modifier.testTag("settings_require_vault_lock_switch")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Optional App Startup Lock", style = MaterialTheme.typography.bodyMedium)
                    Text("Off by default for Zero-Lockout boot on Galaxy Note 20 5G", style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = requireStartupLock,
                    onCheckedChange = { enabled ->
                        if (enabled && !VaultSessionManager.hasConfiguredPin(context) && enrolledTotpSecret == null) {
                            feedback = "Set a PIN or TOTP first so you always have a fallback unlock."
                        } else {
                            AppSettingsManager.setRequireStartupLock(context, enabled)
                        }
                    },
                    modifier = Modifier.testTag("settings_require_startup_lock_switch")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = newPinText,
                    onValueChange = { newPinText = it },
                    singleLine = true,
                    label = { Text("Configure PBKDF2 PIN (4+ chars)") },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("settings_vault_pin_input")
                )
                OutlinedButton(
                    onClick = {
                        runCatching {
                            VaultSessionManager.configurePin(context, newPinText)
                            newPinText = ""
                            feedback = "Saved PBKDF2-HMAC-SHA256 (120k iter) PIN"
                        }.onFailure { e -> feedback = e.localizedMessage }
                    },
                    modifier = Modifier.testTag("settings_save_vault_pin_button")
                ) { Text("Save PIN") }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        val secret = VaultSessionManager.enrollTotpSecret(context)
                        enrolledTotpSecret = secret
                        com.example.util.ClipboardHelper.copyPlainText(
                            context = context,
                            label = "Gemi TOTP Secret",
                            text = secret,
                            toastMessage = "Copied TOTP Base32 secret to clipboard"
                        )
                        feedback = "Enrolled RFC 6238 TOTP Secret: $secret"
                    },
                    modifier = Modifier.testTag("settings_enroll_totp_button")
                ) {
                    Text(if (enrolledTotpSecret == null) "Generate RFC 6238 TOTP" else "Rotate TOTP Secret")
                }
                if (enrolledTotpSecret != null) {
                    TextButton(
                        onClick = {
                            VaultSessionManager.disableTotp(context)
                            enrolledTotpSecret = null
                            feedback = "Disabled TOTP"
                        }
                    ) { Text("Disable TOTP") }
                }
            }

            if (!feedback.isNullOrBlank()) {
                Text(
                    text = feedback.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

/**
 * Hardware-Vault-only Settings card (`SettingsScreen.kt`) preserving Startup Lock, Vault Lock,
 * PBKDF2 PIN, and RFC 6238 TOTP configuration in Settings after Google Sign-In was relocated
 * into the Left Main Navigation Side Panel beside Quit / Exit.
 */
@Composable
fun GemiHardwareVaultSettingsCard(
    onOpenAccountSidePanel: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val requireStartupLock by AppSettingsManager.requireStartupLock.collectAsStateWithLifecycle()
    val requireVaultLock by AppSettingsManager.requireVaultLock.collectAsStateWithLifecycle()
    var newPinText by remember { mutableStateOf("") }
    var enrolledTotpSecret by remember { mutableStateOf(VaultSessionManager.getEnrolledTotpSecret(context)) }
    var feedback by remember { mutableStateOf<String?>(null) }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_gemi_hardware_vault_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Optional Hardware Vault Security (PIN & TOTP)",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
            )
            Text(
                text = "Google Account Sign-In & Sign-Out now live in the Left Main Side Panel beside Quit / Exit.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (onOpenAccountSidePanel != null) {
                OutlinedButton(
                    onClick = onOpenAccountSidePanel,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("settings_open_left_account_panel_button")
                ) {
                    Text("Open Account & Navigation Panel")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Optional Vault Lock (Biometric / PIN / TOTP)", style = MaterialTheme.typography.bodyMedium)
                    Text("Protects AES-256-GCM Vault notes while keeping chat & wake words unlocked", style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = requireVaultLock,
                    onCheckedChange = { enabled ->
                        if (enabled && !VaultSessionManager.hasConfiguredPin(context) && enrolledTotpSecret == null) {
                            feedback = "Configure a Vault PIN or TOTP below before enabling lock."
                        } else {
                            AppSettingsManager.setRequireVaultLock(context, enabled)
                        }
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("settings_require_vault_lock_switch")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Optional App Startup Lock", style = MaterialTheme.typography.bodyMedium)
                    Text("Off by default for Zero-Lockout boot on Galaxy Note 20 5G", style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = requireStartupLock,
                    onCheckedChange = { enabled ->
                        if (enabled && !VaultSessionManager.hasConfiguredPin(context) && enrolledTotpSecret == null) {
                            feedback = "Set a PIN or TOTP first so you always have a fallback unlock."
                        } else {
                            AppSettingsManager.setRequireStartupLock(context, enabled)
                        }
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("settings_require_startup_lock_switch")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = newPinText,
                    onValueChange = { newPinText = it },
                    singleLine = true,
                    label = { Text("Configure PBKDF2 PIN (4+ chars)") },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("settings_vault_pin_input")
                )
                OutlinedButton(
                    onClick = {
                        runCatching {
                            VaultSessionManager.configurePin(context, newPinText)
                            newPinText = ""
                            feedback = "Saved PBKDF2-HMAC-SHA256 (120k iter) PIN"
                        }.onFailure { e -> feedback = e.localizedMessage }
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("settings_save_vault_pin_button")
                ) { Text("Save PIN") }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        val secret = VaultSessionManager.enrollTotpSecret(context)
                        enrolledTotpSecret = secret
                        com.example.util.ClipboardHelper.copyPlainText(
                            context = context,
                            label = "Gemi TOTP Secret",
                            text = secret,
                            toastMessage = "Copied TOTP Base32 secret to clipboard"
                        )
                        feedback = "Enrolled RFC 6238 TOTP Secret: $secret"
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("settings_enroll_totp_button")
                ) {
                    Text(if (enrolledTotpSecret == null) "Generate RFC 6238 TOTP" else "Rotate TOTP Secret")
                }
                if (enrolledTotpSecret != null) {
                    TextButton(
                        onClick = {
                            VaultSessionManager.disableTotp(context)
                            enrolledTotpSecret = null
                            feedback = "Disabled TOTP"
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                    ) { Text("Disable TOTP") }
                }
            }

            if (!feedback.isNullOrBlank()) {
                Text(
                    text = feedback.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

