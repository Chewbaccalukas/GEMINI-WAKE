package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.firebase.FirestoreChatDoc
import com.example.data.firebase.FirestoreMessageDoc
import com.example.data.model.ChatSession
import com.example.ui.RestoredChatSnackbarEvent
import com.example.ui.components.GemiSecondaryBackButton
import com.example.ui.components.getIconForName
import com.example.ui.components.rememberAdaptiveTopBarExpandedHeight
import com.example.ui.components.showAudioGatedSnackbar
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloudBackupVaultScreen(
    cloudChats: List<FirestoreChatDoc>,
    cloudMessages: List<FirestoreMessageDoc>,
    localChats: List<ChatSession>,
    userEmail: String?,
    userDisplayName: String?,
    cloudSyncStatus: String,
    isCloudOperationInProgress: Boolean,
    cloudVaultStatusMessage: String?,
    onBack: () -> Unit,
    onSyncNow: () -> Unit,
    onSignOut: () -> Unit,
    onRestoreToDevice: (FirestoreChatDoc) -> Unit,
    onDeleteFromCloud: (FirestoreChatDoc) -> Unit,
    onSelectWakeTargetChat: (FirestoreChatDoc) -> Unit = {},
    restoredChatEvent: RestoredChatSnackbarEvent? = null,
    onConsumeRestoredChatEvent: () -> Unit = {},
    onOpenRestoredChatInIdleMode: (Long) -> Unit = {},
    isSignedIn: Boolean = !userEmail.isNullOrBlank() || !userDisplayName.isNullOrBlank(),
    onReauthenticate: (() -> Unit)? = null,
    onCreateSnapshot: (() -> Unit)? = null
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val footerScope = rememberCoroutineScope()

    LaunchedEffect(restoredChatEvent?.eventId) {
        val event = restoredChatEvent ?: return@LaunchedEffect
        val message = context.getString(R.string.restored_chat_snackbar_message, event.chatTitle)
        val actionLabel = context.getString(R.string.restored_chat_snackbar_action_open)
        onConsumeRestoredChatEvent()
        val result = snackbarHostState.showAudioGatedSnackbar(
            context = context,
            message = message,
            actionLabel = actionLabel,
            withDismissAction = true,
            duration = SnackbarDuration.Long,
            category = "CLOUD_RESTORE"
        )
        if (result == SnackbarResult.ActionPerformed) {
            onOpenRestoredChatInIdleMode(event.chatId)
        }
    }

    var chatPendingCloudDelete by remember { mutableStateOf<FirestoreChatDoc?>(null) }
    var showSignOutConfirmDialog by remember { mutableStateOf(false) }
    var showWakeTargetSelectorTab by rememberSaveable { mutableStateOf(false) }
    var wakeSelectorSearchQuery by rememberSaveable { mutableStateOf("") }
    var selectedBackupKey by rememberSaveable { mutableStateOf<String?>(null) }

    val selectedBackupDoc = remember(cloudChats, selectedBackupKey) {
        cloudChats.firstOrNull { doc ->
            doc.id.ifBlank { "cloud_chat_${doc.localChatId}" } == selectedBackupKey
        } ?: cloudChats.firstOrNull()
    }

    val dateFormatter = remember {
        SimpleDateFormat("MMM d, yyyy • h:mm a", Locale.getDefault())
    }

    if (showSignOutConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showSignOutConfirmDialog = false },
            modifier = Modifier.testTag("cloud_vault_confirm_sign_out_dialog"),
            title = {
                Text(
                    text = "Sign Out of Google Account?",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            },
            text = {
                Text(
                    text = "Cloud sync will pause until you sign back in. All local Room conversations, wake words, and device settings on this device will remain intact.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showSignOutConfirmDialog = false
                        onSignOut()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("cloud_vault_confirm_sign_out_button")
                ) {
                    Text("Sign Out")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showSignOutConfirmDialog = false },
                    modifier = Modifier.testTag("cloud_vault_cancel_sign_out_button")
                ) {
                    Text("Keep Signed In")
                }
            }
        )
    }

    val targetDoc = chatPendingCloudDelete
    if (targetDoc != null) {
        AlertDialog(
            onDismissRequest = { chatPendingCloudDelete = null },
            modifier = Modifier.testTag("confirm_delete_cloud_chat_dialog"),
            title = {
                Text(
                    text = "Delete Backup from Cloud?",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            },
            text = {
                Text(
                    text = "Permanently delete \"${targetDoc.title}\" and all its backed-up messages and wake words from Cloud Firestore? Any copy already restored on this device will remain untouched.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val docToDelete = targetDoc
                        chatPendingCloudDelete = null
                        onDeleteFromCloud(docToDelete)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("confirm_delete_cloud_chat_button")
                ) {
                    Text("Delete from Cloud")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { chatPendingCloudDelete = null },
                    modifier = Modifier.testTag("cancel_delete_cloud_chat_button")
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                expandedHeight = rememberAdaptiveTopBarExpandedHeight(),
                navigationIcon = {
                    GemiSecondaryBackButton(
                        onBack = onBack,
                        testTag = "cloud_vault_back_button",
                        contentDescription = "Back to Home",
                        hapticLabel = "Cloud Vault Back"
                    )
                },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CloudDone,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp)
                        )
                        Column {
                            Text(
                                text = "Cloud Backup & Restore",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = "${cloudChats.size} chat backup${if (cloudChats.size == 1) "" else "s"} in Firestore",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                actions = {
                    IconButton(
                        onClick = onSyncNow,
                        enabled = !isCloudOperationInProgress,
                        modifier = Modifier.testTag("cloud_vault_sync_now_button")
                    ) {
                        if (isCloudOperationInProgress) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Sync,
                                contentDescription = "Refresh Cloud Backups",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    if (isSignedIn || !userEmail.isNullOrBlank() || !userDisplayName.isNullOrBlank()) {
                        IconButton(
                            onClick = { showSignOutConfirmDialog = true },
                            modifier = Modifier.testTag("cloud_vault_sign_out_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Logout,
                                contentDescription = "Sign Out of Google Account",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.testTag("cloud_vault_snackbar_host")
                )
                Surface(
                    tonalElevation = 3.dp,
                    shadowElevation = 8.dp,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("cloud_vault_pinned_action_footer")
                ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (!showWakeTargetSelectorTab) {
                            val activeSelectionLabel = selectedBackupDoc?.let { doc ->
                                val title = doc.title.ifBlank { "Gemini Chat" }
                                "Selected Backup: \"$title\" (${cloudChats.size} available)"
                            } ?: "Local Haptic & Sync Snapshot Ready (No cloud chats yet)"
                            Text(
                                text = activeSelectionLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("cloud_vault_footer_selection_label")
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        val exportedJson = com.example.haptics.HapticLightPreferenceRepository
                                            .exportHapticVaultBackupJson(context)
                                        (onCreateSnapshot ?: onSyncNow).invoke()
                                        footerScope.launch {
                                            snackbarHostState.showAudioGatedSnackbar(
                                                context = context,
                                                message = "Snapshot saved (${exportedJson.length} B haptic vault) & cloud sync requested.",
                                                duration = SnackbarDuration.Short,
                                                category = "CLOUD_SNAPSHOT"
                                            )
                                        }
                                    },
                                    enabled = !isCloudOperationInProgress,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("cloud_vault_create_snapshot_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CloudUpload,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Create Snapshot",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                                    )
                                }

                                Button(
                                    onClick = {
                                        val targetChat = selectedBackupDoc
                                        if (targetChat != null) {
                                            onRestoreToDevice(targetChat)
                                        } else {
                                            val cachedJson = com.example.haptics.HapticLightPreferenceRepository
                                                .getCachedHapticVaultBackupJson(context)
                                            if (cachedJson != null) {
                                                val res = com.example.haptics.HapticLightPreferenceRepository
                                                    .restoreHapticVaultBackupJson(context, cachedJson)
                                                val msg = when (res) {
                                                    is com.example.haptics.HapticVaultRestoreResult.Success ->
                                                        "Restored Haptic Vault snapshot (${res.totalRhythmCount} rhythms)."
                                                    is com.example.haptics.HapticVaultRestoreResult.InvalidPayload ->
                                                        "Snapshot skipped: ${res.errorMessage}"
                                                }
                                                footerScope.launch {
                                                    snackbarHostState.showAudioGatedSnackbar(
                                                        context = context,
                                                        message = msg,
                                                        duration = SnackbarDuration.Short,
                                                        category = "CLOUD_RESTORE"
                                                    )
                                                }
                                            } else {
                                                onSyncNow()
                                            }
                                        }
                                    },
                                    enabled = !isCloudOperationInProgress,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("cloud_vault_pinned_restore_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CloudDownload,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Restore Backup",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                                    )
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedButton(
                                    onClick = { showWakeTargetSelectorTab = false },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("cloud_vault_footer_backups_tab_button")
                                ) {
                                    Text(
                                        text = "Backup & Restore",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                                    )
                                }
                                Button(
                                    onClick = onSyncNow,
                                    enabled = !isCloudOperationInProgress,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("cloud_vault_footer_sync_firestore_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Sync,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Sync Firestore",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            }
        }
    ) { innerPadding ->
        val accountAndTabsHeader: @Composable () -> Unit = {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .testTag("cloud_vault_account_card"),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                )
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = userDisplayName?.takeIf { it.isNotBlank() }
                                    ?: userEmail?.takeIf { it.isNotBlank() }
                                    ?: "Signed-In Cloud Account",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                            )
                            if (!userEmail.isNullOrBlank() && userDisplayName != null) {
                                Text(
                                    text = userEmail,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = cloudVaultStatusMessage?.takeIf { it.isNotBlank() } ?: cloudSyncStatus,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    val statusText = (cloudVaultStatusMessage?.takeIf { it.isNotBlank() } ?: cloudSyncStatus)
                    val needsNonDestructiveRecovery = !isSignedIn ||
                        statusText.contains("paused", ignoreCase = true) ||
                        statusText.contains("Sign in", ignoreCase = true) ||
                        statusText.contains("expired", ignoreCase = true)
                    if (needsNonDestructiveRecovery) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("cloud_vault_reauth_banner"),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(
                                onClick = onSyncNow,
                                enabled = !isCloudOperationInProgress,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("cloud_vault_retry_sync_button")
                            ) {
                                Text("Retry Sync", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (onReauthenticate != null) {
                                Button(
                                    onClick = onReauthenticate,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .testTag("cloud_vault_reauth_button")
                                ) {
                                    Text(
                                        text = if (isSignedIn) "Refresh Auth" else "Sign In",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // Mode Switcher: Cloud Backup Vault vs. Firestore Wake-Word Target Selector (Multi-Sync)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { showWakeTargetSelectorTab = false },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (!showWakeTargetSelectorTab) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                },
                                contentColor = if (!showWakeTargetSelectorTab) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("cloud_vault_tab_backups_button")
                        ) {
                            Text(
                                text = "Backup & Restore",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                            )
                        }
                        Button(
                            onClick = { showWakeTargetSelectorTab = true },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (showWakeTargetSelectorTab) {
                                    Color(0xFF10B981)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                },
                                contentColor = if (showWakeTargetSelectorTab) {
                                    Color.White
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("cloud_vault_tab_wake_selector_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Mic,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Wake-Word Selector",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                            )
                        }
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .padding(horizontal = 16.dp)
                .testTag("cloud_backup_vault_screen")
        ) {
            if (showWakeTargetSelectorTab) {
                FirestoreWakeChatSelectorContent(
                    cloudChats = cloudChats,
                    cloudMessages = cloudMessages,
                    localChats = localChats,
                    cloudSyncStatus = cloudSyncStatus,
                    isCloudOperationInProgress = isCloudOperationInProgress,
                    searchQuery = wakeSelectorSearchQuery,
                    onSearchQueryChange = { wakeSelectorSearchQuery = it },
                    onSelectWakeTargetChat = onSelectWakeTargetChat,
                    onOpenFirestoreChat = onRestoreToDevice,
                    onSyncNow = onSyncNow,
                    headerContent = accountAndTabsHeader,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                val activeLocalChat = remember(localChats) {
                    localChats.firstOrNull { !it.isDeleted }
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("cloud_vault_chats_list"),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item(key = "vault_account_card") {
                        accountAndTabsHeader()
                    }

                    item(key = "vault_haptic_bundle_card") {
                        HapticCloudVaultBundleCard(
                            snackbarHostState = snackbarHostState
                        )
                    }

                    item(key = "vault_e2ee_sync_card") {
                        com.example.ui.components.E2eeCompressedSyncCard(
                            activeChatId = activeLocalChat?.id,
                            activeChatTitle = activeLocalChat?.title.orEmpty()
                        )
                    }

                    if (cloudChats.isEmpty()) {
                        item(key = "vault_empty_state_card") {
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("cloud_vault_empty_card"),
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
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
                                        imageVector = Icons.Default.CloudDone,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(44.dp)
                                    )
                                    Text(
                                        text = "No Cloud Backups Found",
                                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                    )
                                    Text(
                                        text = "Persistent chats created on your device are automatically backed up to your private Cloud Firestore vault. Tap Refresh to check for new backups.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    OutlinedButton(
                                        onClick = onSyncNow,
                                        enabled = !isCloudOperationInProgress,
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Refresh Cloud Vault")
                                    }
                                }
                            }
                        }
                    } else {
                        item(key = "vault_chats_section_header") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Cloud Chat Snapshots (${cloudChats.size})",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Tap card to target Restore",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        items(
                            items = cloudChats,
                            key = { doc -> doc.id.ifBlank { "cloud_chat_${doc.localChatId}" } }
                        ) { cloudDoc ->
                            val resolvedSession = remember(cloudDoc) { cloudDoc.toChatSession() }
                            val targetLocalId = if (cloudDoc.localChatId > 0L) cloudDoc.localChatId else resolvedSession.id
                            val docKey = cloudDoc.id.ifBlank { "cloud_chat_${cloudDoc.localChatId}" }
                            val isSelectedForFooter = selectedBackupDoc?.let { sel ->
                                sel.id.ifBlank { "cloud_chat_${sel.localChatId}" } == docKey
                            } == true
                            val isOnDevice = remember(localChats, cloudDoc, targetLocalId) {
                                localChats.any { local ->
                                    (cloudDoc.id.isNotBlank() && local.remoteId == cloudDoc.id) ||
                                        (targetLocalId > 0L && local.id == targetLocalId)
                                }
                            }
                            val messageCount = remember(cloudMessages, targetLocalId) {
                                cloudMessages.count { it.localChatId == targetLocalId && it.content.isNotBlank() }
                            }
                            val accentColor = remember(cloudDoc.themeColorHex) {
                                try {
                                    Color(android.graphics.Color.parseColor(cloudDoc.themeColorHex.trim()))
                                } catch (_: Throwable) {
                                    Color(0xFF38BDF8)
                                }
                            }
                            val updatedTimeStr = remember(cloudDoc.updatedAt, cloudDoc.createdAt) {
                                val ts = cloudDoc.updatedAt?.toDate() ?: cloudDoc.createdAt?.toDate() ?: Date()
                                dateFormatter.format(ts)
                            }

                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selectedBackupKey = docKey }
                                    .testTag("cloud_backup_card_${cloudDoc.id.ifBlank { targetLocalId.toString() }}"),
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = if (isSelectedForFooter) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.22f)
                                    } else {
                                        MaterialTheme.colorScheme.surface
                                    }
                                ),
                                border = androidx.compose.foundation.BorderStroke(
                                    width = if (isSelectedForFooter) 1.5.dp else 1.dp,
                                    color = when {
                                        isSelectedForFooter -> MaterialTheme.colorScheme.primary
                                        isOnDevice -> Color(0xFF10B981).copy(alpha = 0.45f)
                                        else -> MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
                                    }
                                )
                            ) {
                                Column(modifier = Modifier.padding(16.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(42.dp)
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(accentColor.copy(alpha = 0.16f)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = getIconForName(cloudDoc.iconName),
                                                contentDescription = null,
                                                tint = accentColor,
                                                modifier = Modifier.size(22.dp)
                                            )
                                        }

                                        Spacer(modifier = Modifier.width(12.dp))

                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Text(
                                                    text = cloudDoc.title.ifBlank { "Gemini Chat" },
                                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false)
                                                )
                                                if (isOnDevice) {
                                                    Surface(
                                                        shape = RoundedCornerShape(6.dp),
                                                        color = Color(0xFF10B981).copy(alpha = 0.16f)
                                                    ) {
                                                        Row(
                                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                            verticalAlignment = Alignment.CenterVertically
                                                        ) {
                                                            Icon(
                                                                imageVector = Icons.Default.CheckCircle,
                                                                contentDescription = "Restored on device",
                                                                tint = Color(0xFF10B981),
                                                                modifier = Modifier.size(11.dp)
                                                            )
                                                            Spacer(modifier = Modifier.width(3.dp))
                                                            Text(
                                                                text = "On Device",
                                                                style = MaterialTheme.typography.labelSmall.copy(
                                                                    fontSize = 10.sp,
                                                                    fontWeight = FontWeight.Bold
                                                                ),
                                                                color = Color(0xFF10B981)
                                                            )
                                                        }
                                                    }
                                                }
                                            }

                                            Spacer(modifier = Modifier.height(4.dp))

                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Surface(
                                                    shape = RoundedCornerShape(6.dp),
                                                    color = MaterialTheme.colorScheme.surfaceVariant
                                                ) {
                                                    Row(
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Default.Mic,
                                                            contentDescription = null,
                                                            tint = MaterialTheme.colorScheme.primary,
                                                            modifier = Modifier.size(12.dp)
                                                        )
                                                        Spacer(modifier = Modifier.width(4.dp))
                                                        Text(
                                                            text = "\"${cloudDoc.wakeWord.ifBlank { "Hey Gemini" }}\"",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                    }
                                                }

                                                Text(
                                                    text = "$messageCount msg${if (messageCount == 1) "" else "s"} • $updatedTimeStr",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(14.dp))

                                    val isDefaultWakeTarget = cloudDoc.isDefaultWakeChat ||
                                        localChats.any { it.id == targetLocalId && it.isDefaultWakeChat }

                                    OutlinedButton(
                                        onClick = { onSelectWakeTargetChat(cloudDoc) },
                                        enabled = !isCloudOperationInProgress,
                                        border = androidx.compose.foundation.BorderStroke(
                                            1.dp,
                                            if (isDefaultWakeTarget) {
                                                Color(0xFF10B981)
                                            } else {
                                                MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                                            }
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("select_wake_target_from_vault_${cloudDoc.id.ifBlank { targetLocalId.toString() }}")
                                    ) {
                                        Icon(
                                            imageVector = if (isDefaultWakeTarget) {
                                                Icons.Default.CheckCircle
                                            } else {
                                                Icons.Default.Mic
                                            },
                                            contentDescription = null,
                                            tint = if (isDefaultWakeTarget) {
                                                Color(0xFF10B981)
                                            } else {
                                                MaterialTheme.colorScheme.primary
                                            },
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = if (isDefaultWakeTarget) {
                                                "Active Wake-Word Target (Multi-Synced)"
                                            } else {
                                                "Set to Open on Wake-Word (Multi-Sync)"
                                            },
                                            color = if (isDefaultWakeTarget) {
                                                Color(0xFF10B981)
                                            } else {
                                                MaterialTheme.colorScheme.primary
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(8.dp))

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Button(
                                            onClick = { onRestoreToDevice(cloudDoc) },
                                            enabled = !isCloudOperationInProgress,
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("restore_to_device_button_${cloudDoc.id.ifBlank { targetLocalId.toString() }}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.CloudDownload,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = "Restore to Device",
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                                            )
                                        }

                                        OutlinedButton(
                                            onClick = { chatPendingCloudDelete = cloudDoc },
                                            enabled = !isCloudOperationInProgress,
                                            colors = ButtonDefaults.outlinedButtonColors(
                                                contentColor = MaterialTheme.colorScheme.error
                                            ),
                                            border = androidx.compose.foundation.BorderStroke(
                                                1.dp,
                                                MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
                                            ),
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("delete_from_cloud_button_${cloudDoc.id.ifBlank { targetLocalId.toString() }}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.DeleteForever,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = "Delete from Cloud",
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun HapticCloudVaultBundleCard(
    snackbarHostState: SnackbarHostState? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val hapticConfig by com.example.haptics.HapticLightPreferenceRepository.configState.collectAsState()
    val routeHapticState by com.example.voice.AudioStateMediator.audioRouteHapticState.collectAsState()
    var statusText by remember { mutableStateOf("Ready • Idempotent Rhythm & Offset Vault Bundle") }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .testTag("cloud_vault_haptic_bundle_card"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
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
                        text = "Haptic Calibration & Rhythm Vault",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    val routeDeltaLabel = if (routeHapticState.routeDeltaMs >= 0) {
                        "+${routeHapticState.routeDeltaMs}ms"
                    } else {
                        "${routeHapticState.routeDeltaMs}ms"
                    }
                    Text(
                        text = "${hapticConfig.customRhythmLibrary.size} custom rhythms • ${hapticConfig.deviceHapticOffsetProfiles.size} device profiles • Route: ${routeHapticState.activeRouteKind.id} ($routeDeltaLabel)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("cloud_vault_haptic_bundle_summary_text")
                    )
                }
            }

            Text(
                text = statusText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("cloud_vault_haptic_bundle_status_text")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = {
                        val exportedJson = com.example.haptics.HapticLightPreferenceRepository.exportHapticVaultBackupJson(context)
                        val rhythmCount = hapticConfig.customRhythmLibrary.size
                        val profileCount = hapticConfig.deviceHapticOffsetProfiles.size
                        statusText = "Backed up $rhythmCount rhythms & $profileCount offset profiles (${exportedJson.length} bytes)"
                        if (snackbarHostState != null) {
                            scope.launch {
                                snackbarHostState.showAudioGatedSnackbar(
                                    context = context,
                                    message = statusText,
                                    duration = SnackbarDuration.Short,
                                    category = "HAPTIC_VAULT_BACKUP"
                                )
                            }
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("cloud_vault_backup_haptics_button")
                ) {
                    Text(
                        text = "Backup Haptics",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }

                Button(
                    onClick = {
                        val cachedJson = com.example.haptics.HapticLightPreferenceRepository.getCachedHapticVaultBackupJson(context)
                            ?: com.example.haptics.HapticLightPreferenceRepository.exportHapticVaultBackupJson(context)
                        when (val res = com.example.haptics.HapticLightPreferenceRepository.restoreHapticVaultBackupJson(context, cachedJson)) {
                            is com.example.haptics.HapticVaultRestoreResult.Success -> {
                                statusText = "Restored Haptics (${res.totalRhythmCount} rhythms • ${res.restoredNewRhythmCount} new, ${res.updatedExistingRhythmCount} updated)"
                            }
                            is com.example.haptics.HapticVaultRestoreResult.InvalidPayload -> {
                                statusText = "Restore skipped: ${res.errorMessage}"
                            }
                        }
                        if (snackbarHostState != null) {
                            scope.launch {
                                snackbarHostState.showAudioGatedSnackbar(
                                    context = context,
                                    message = statusText,
                                    duration = SnackbarDuration.Short,
                                    category = "HAPTIC_VAULT_RESTORE"
                                )
                            }
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("cloud_vault_restore_haptics_button")
                ) {
                    Text(
                        text = "Restore Haptics",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }
            }
        }
    }
}

