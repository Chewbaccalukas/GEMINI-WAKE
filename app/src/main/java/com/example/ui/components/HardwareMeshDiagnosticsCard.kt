package com.example.ui.components

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
import com.example.R
import com.example.mesh.CloudEnqueueState
import com.example.mesh.MeshCloudSyncRepository
import com.example.mesh.MeshCommandDispatcher
import com.example.mesh.MeshCommandType
import com.example.mesh.MeshContracts
import com.example.mesh.MeshEnvelope
import com.example.mesh.MeshNodeRole
import com.example.mesh.MeshPreferencesStore
import com.example.mesh.PeerSignatureTrust
import com.example.profile.HardwareTargetKey
import com.example.util.ClipboardHelper
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HardwareMeshDiagnosticsCard(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        MeshPreferencesStore.ensureInitialized(context)
        MeshCommandDispatcher.refreshPeerStatus(context)
        MeshCloudSyncRepository.startRealtimeObservers(context)
    }

    val hardwareKey = remember(context) {
        HardwareTargetKey.detectFromBuild(
            smallestScreenWidthDp = context.resources.configuration.smallestScreenWidthDp
        )
    }

    val storedWorkspaceId by MeshPreferencesStore.activeWorkspaceId.collectAsStateWithLifecycle()
    val cloudFallbackEnabled by MeshPreferencesStore.cloudFallbackEnabled.collectAsStateWithLifecycle()
    val peerStatus by MeshCommandDispatcher.peerStatus.collectAsStateWithLifecycle()
    val dispatchHistory by MeshCommandDispatcher.dispatchHistory.collectAsStateWithLifecycle()
    val lastAck by MeshCommandDispatcher.lastAck.collectAsStateWithLifecycle()
    val totalDispatched by MeshCommandDispatcher.totalDispatchedCount.collectAsStateWithLifecycle()
    val totalAckCount by MeshCommandDispatcher.totalAckCount.collectAsStateWithLifecycle()
    val spilloverCount by MeshCommandDispatcher.uriSpilloverCount.collectAsStateWithLifecycle()
    val dispatcherStatus by MeshCommandDispatcher.statusMessage.collectAsStateWithLifecycle()
    val incomingDeepLink by MeshCommandDispatcher.lastIncomingDeepLinkEnvelope.collectAsStateWithLifecycle()

    val cloudPresence by MeshCloudSyncRepository.peerPresence.collectAsStateWithLifecycle()
    val cloudTasks by MeshCloudSyncRepository.recentCloudTasks.collectAsStateWithLifecycle()
    val cloudSyncStatus by MeshCloudSyncRepository.lastCloudSyncStatus.collectAsStateWithLifecycle()

    var workspaceInput by remember(storedWorkspaceId) { mutableStateOf(storedWorkspaceId) }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_diagnostics_hardware_mesh_card"),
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
                        imageVector = Icons.Default.Share,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.mesh_diag_card_title),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = stringResource(R.string.mesh_diag_card_subtitle),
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
                        text = stringResource(R.string.mesh_diag_badge_capture_node),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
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
                        text = "Hardware: ${hardwareKey.name} (${hardwareKey.displayName})",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.primary
                    )
                    val quillSummary = when (peerStatus.obsidianQuillSignatureTrust) {
                        PeerSignatureTrust.SIGNATURE_MATCH -> "INSTALLED (SIG_MATCH)"
                        PeerSignatureTrust.SIGNATURE_MISMATCH -> "SIG_MISMATCH (CLOUD)"
                        PeerSignatureTrust.UNKNOWN -> "INSTALLED (SIG_UNKNOWN)"
                        PeerSignatureTrust.NOT_INSTALLED -> "CLOUD FALLBACK"
                    }
                    val tellinorSummary = when (peerStatus.tellinorSignatureTrust) {
                        PeerSignatureTrust.SIGNATURE_MATCH -> "INSTALLED (SIG_MATCH)"
                        PeerSignatureTrust.SIGNATURE_MISMATCH -> "SIG_MISMATCH"
                        PeerSignatureTrust.UNKNOWN -> "INSTALLED (SIG_UNKNOWN)"
                        PeerSignatureTrust.NOT_INSTALLED -> "STANDBY"
                    }
                    Text(
                        text = "MESH_IPC: ${if (peerStatus.meshPermissionDeclared) "GRANTED" else "SIGNATURE_DEFINED"} • Quill: $quillSummary • Tellinor: $tellinorSummary",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Dispatched: $totalDispatched • ACKs: $totalAckCount • URI Spillovers (>=64KB): $spilloverCount",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "IPC: $dispatcherStatus",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Cloud: $cloudSyncStatus",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            OutlinedTextField(
                value = workspaceInput,
                onValueChange = { workspaceInput = it },
                label = { Text(stringResource(R.string.mesh_diag_workspace_id_label)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("mesh_workspace_id_input")
            )

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        val saved = MeshPreferencesStore.setActiveWorkspaceId(context, workspaceInput)
                        workspaceInput = saved
                        scope.launch {
                            MeshCloudSyncRepository.publishCaptureNodePresence(
                                context = context,
                                isOnline = true,
                                workspaceIdOverride = saved
                            )
                        }
                        Toast.makeText(
                            context,
                            if (saved.isBlank()) "Switched mesh to Personal scope" else "Saved workspace ID: $saved",
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("mesh_save_workspace_button")
                ) {
                    Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.mesh_diag_save_workspace_button))
                }
                OutlinedButton(
                    onClick = {
                        workspaceInput = ""
                        MeshPreferencesStore.setActiveWorkspaceId(context, "")
                        scope.launch {
                            MeshCloudSyncRepository.publishCaptureNodePresence(
                                context = context,
                                isOnline = true,
                                workspaceIdOverride = ""
                            )
                        }
                        Toast.makeText(context, "Using Personal Firestore mesh scope", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("mesh_clear_workspace_button")
                ) {
                    Text(stringResource(R.string.mesh_diag_clear_workspace_button))
                }
                OutlinedButton(
                    onClick = {
                        val rawId = workspaceInput.trim().ifBlank { storedWorkspaceId.trim() }
                        val sanitizedId = MeshPreferencesStore.sanitizeWorkspaceId(rawId)
                        if (sanitizedId.isBlank()) {
                            Toast.makeText(context, "Set a Workspace ID first to copy", Toast.LENGTH_SHORT).show()
                        } else {
                            ClipboardHelper.copyPlainText(
                                context = context,
                                label = "Shared Workspace ID",
                                text = sanitizedId,
                                toastMessage = "Workspace ID copied: $sanitizedId"
                            )
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("mesh_copy_workspace_id_button")
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.mesh_diag_copy_workspace_id_button))
                }
                OutlinedButton(
                    onClick = {
                        val rawId = workspaceInput.trim().ifBlank { storedWorkspaceId.trim() }
                        val sanitizedId = MeshPreferencesStore.sanitizeWorkspaceId(rawId)
                        if (sanitizedId.isBlank()) {
                            Toast.makeText(context, "Set a Workspace ID first to share an invite link", Toast.LENGTH_SHORT).show()
                        } else {
                            val inviteUri = "${MeshContracts.SCHEME_GEMI_WAKE}://${MeshContracts.HOST_MESH}?workspaceId=$sanitizedId"
                            ClipboardHelper.copyPlainText(
                                context = context,
                                label = "Hardware Mesh Invite Link",
                                text = inviteUri,
                                toastMessage = "Invite link copied: $inviteUri"
                            )
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("mesh_copy_invite_link_button")
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.mesh_diag_copy_invite_link_button))
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.mesh_diag_cloud_fallback_title),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Text(
                        text = stringResource(R.string.mesh_diag_cloud_fallback_subtitle),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = cloudFallbackEnabled,
                    onCheckedChange = { enabled ->
                        MeshPreferencesStore.setCloudFallbackEnabled(context, enabled)
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("mesh_cloud_fallback_switch")
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = {
                        scope.launch {
                            val res = MeshCloudSyncRepository.publishCaptureNodePresence(
                                context = context,
                                isOnline = true,
                                lastCommandPrefix = "Diagnostics Heartbeat"
                            )
                            Toast.makeText(
                                context,
                                if (res.isSuccess) "CAPTURE_NODE heartbeat synced" else "Sign in with Google for cloud heartbeat",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("mesh_publish_heartbeat_button")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.mesh_diag_publish_heartbeat_button))
                }

                FilledTonalButton(
                    onClick = {
                        val env = MeshEnvelope(
                            commandType = MeshCommandType.STAGE_PROPOSAL,
                            sourcePackage = BuildConfig.APPLICATION_ID,
                            sourceNodeRole = MeshNodeRole.CAPTURE_NODE,
                            targetPackage = MeshContracts.PACKAGE_OBSIDIAN_QUILL,
                            hardwareKey = hardwareKey.name,
                            workspaceId = storedWorkspaceId,
                            title = "Mesh Diagnostics Ping (${hardwareKey.name})",
                            body = "Signature MESH_IPC diagnostic ping from CAPTURE_NODE",
                            commandPrefix = "Stage proposal"
                        )
                        val outcome = MeshCommandDispatcher.dispatchEnvelope(
                            context = context,
                            envelope = env,
                            targetPackages = listOf(MeshContracts.PACKAGE_OBSIDIAN_QUILL, MeshContracts.PACKAGE_TELLINOR)
                        )
                        Toast.makeText(context, outcome.confirmationMessage, Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("mesh_test_ping_button")
                ) {
                    Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.mesh_diag_send_ping_button))
                }

                OutlinedButton(
                    onClick = {
                        val env = MeshEnvelope(
                            commandType = MeshCommandType.CONTEXT_HANDOFF,
                            sourcePackage = BuildConfig.APPLICATION_ID,
                            sourceNodeRole = MeshNodeRole.CAPTURE_NODE,
                            targetPackage = MeshContracts.PACKAGE_OBSIDIAN_QUILL,
                            hardwareKey = hardwareKey.name,
                            workspaceId = storedWorkspaceId,
                            title = "Jump to Mesh Block (${hardwareKey.name})",
                            body = "Triggered obsidianquill://mesh deep-link verification",
                            commandPrefix = "Send to Tellinor/Quill"
                        )
                        MeshCommandDispatcher.launchObsidianQuillDeepLink(context, env)
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("mesh_open_deeplink_button")
                ) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.mesh_diag_open_quill_deeplink_button))
                }

                OutlinedButton(
                    onClick = {
                        val bulkBody = buildString(68_000) {
                            append("Large payload spillover probe (>64 KB) for ${hardwareKey.name}:\n")
                            repeat(1200) { idx ->
                                append("BlockSegment[$idx] :: CAPTURE_NODE -> EDITOR_NODE FileProvider MIME application/vnd.obsidianquill.block+json.\n")
                            }
                        }
                        val env = MeshEnvelope(
                            commandType = MeshCommandType.CONTEXT_HANDOFF,
                            sourcePackage = BuildConfig.APPLICATION_ID,
                            sourceNodeRole = MeshNodeRole.CAPTURE_NODE,
                            targetPackage = MeshContracts.PACKAGE_OBSIDIAN_QUILL,
                            hardwareKey = hardwareKey.name,
                            workspaceId = storedWorkspaceId,
                            title = "64KB Spillover Verification",
                            body = bulkBody,
                            commandPrefix = "Send to Quill"
                        )
                        val outcome = MeshCommandDispatcher.dispatchEnvelope(
                            context = context,
                            envelope = env,
                            targetPackages = listOf(MeshContracts.PACKAGE_OBSIDIAN_QUILL)
                        )
                        Toast.makeText(context, outcome.confirmationMessage, Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("mesh_test_spillover_button")
                ) {
                    Text(stringResource(R.string.mesh_diag_test_spillover_button))
                }
            }

            lastAck?.let { ack ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Latest MESH_RESULT ACK: ${ack.status}",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Text(
                            text = "task=${ack.taskId.ifBlank { "-" }} • doc=${ack.documentId.ifBlank { "-" }} • block=${ack.blockId.ifBlank { "-" }}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }

            incomingDeepLink?.let { deepEnv ->
                Text(
                    text = "Last obsidianquill://mesh handoff: ${deepEnv.title} (doc=${deepEnv.documentId ?: "-"}, block=${deepEnv.blockId ?: "-"})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            if (cloudPresence.isNotEmpty() || cloudTasks.isNotEmpty() || dispatchHistory.isNotEmpty()) {
                HorizontalDivider()
                Text(
                    text = "Live Telemetry • Presence: ${cloudPresence.size} • Cloud Tasks: ${cloudTasks.size} • Local Log: ${dispatchHistory.size}",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                dispatchHistory.take(3).forEach { rec ->
                    val ackTag = rec.ackResult?.status ?: "SENT"
                    val cloudTag = when (rec.cloudEnqueueState) {
                        CloudEnqueueState.NONE -> "LOCAL"
                        CloudEnqueueState.PENDING -> "CLOUD:PENDING"
                        CloudEnqueueState.ENQUEUED -> "CLOUD:OK"
                        CloudEnqueueState.FAILED -> "CLOUD:FAILED"
                    }
                    Text(
                        text = "• [${rec.transportMode}/$cloudTag] ${rec.commandPrefix} (${rec.payloadBytes}B) -> $ackTag",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                cloudTasks.take(3).forEach { task ->
                    Text(
                        text = "• [CLOUD:${task.status}] ${task.title}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Text(
                text = "Voice Prefixes: \"Log fault:\", \"Spec decision:\", \"Stage proposal\", \"Send to Tellinor/Quill\"",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
