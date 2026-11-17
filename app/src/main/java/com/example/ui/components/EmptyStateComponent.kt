package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.voice.PermissionGuard

/**
 * Reusable EmptyStateComponent displaying a friendly "No Chats Found" message and a primary
 * "Create New Chat" button to navigate to the chat creation flow.
 *
 * Used in the main chat list whenever the database is empty and triggered by navigation/routing
 * logic when the chat list is empty or a requested chat ID is null, invalid, or missing.
 */
@Composable
fun EmptyStateComponent(
    title: String = "No Chats Found",
    message: String = "You don't have any active chat sessions yet. Create a new Gemini chat with a custom wake word to get started.",
    primaryButtonLabel: String = "Create New Chat",
    onCreateNewChat: () -> Unit,
    onOpenImportDialog: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("empty_state_component"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.85f)
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 28.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(64.dp)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Hearing,
                        contentDescription = "No Chats Found",
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(32.dp)
                    )
                }
            }

            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag("empty_state_title")
            )

            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag("empty_state_message")
            )

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onCreateNewChat,
                    modifier = Modifier.testTag("empty_state_create_new_chat_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "Create New Chat"
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(primaryButtonLabel)
                }

                if (onOpenImportDialog != null) {
                    OutlinedButton(
                        onClick = onOpenImportDialog,
                        modifier = Modifier.testTag("empty_import_chat_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = "Import Chat"
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Import Chat")
                    }
                }
            }
        }
    }
}

/**
 * Alias Composable `EmptyStateView` wrapping [EmptyStateComponent] so callers referencing
 * either `EmptyStateView` or `EmptyStateComponent` render the unified "No Chats Found" UI
 * with the "Create New Chat" button.
 */
@Composable
fun EmptyStateView(
    title: String = "No Chats Found",
    message: String = "You don't have any active chat sessions yet. Create a new Gemini chat with a custom wake word to get started.",
    onCreateNewChat: () -> Unit,
    onOpenImportDialog: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    EmptyStateComponent(
        title = title,
        message = message,
        primaryButtonLabel = "Create New Chat",
        onCreateNewChat = onCreateNewChat,
        onOpenImportDialog = onOpenImportDialog,
        modifier = modifier.testTag("empty_state_view")
    )
}

/**
 * In-app Permission Request Rationale Dialog displayed when [PermissionGuard] blocks wake-word
 * service startup, audio capture, or intent routing due to missing `RECORD_AUDIO` or
 * `POST_NOTIFICATIONS` permissions.
 */
@Composable
fun PermissionGateRequestDialog(
    missingPermissions: List<String>,
    onGrantPermissions: () -> Unit,
    onDismiss: () -> Unit
) {
    val readableLabels = PermissionGuard.formatMissingPermissionLabels(
        missingPermissions.ifEmpty {
            listOf(android.Manifest.permission.RECORD_AUDIO)
        }
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("permission_gate_request_dialog"),
        icon = {
            Icon(
                imageVector = Icons.Default.Mic,
                contentDescription = "Permissions Required",
                tint = MaterialTheme.colorScheme.primary
            )
        },
        title = {
            Text(
                text = "Permissions Required for Voice Wake",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "To activate the wake-word voice service and route hands-free voice commands without interruption, please grant the following permissions (Location is required for background stability and audio routing):",
                    style = MaterialTheme.typography.bodyMedium
                )
                readableLabels.forEach { label ->
                    Text(
                        text = "• $label",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onGrantPermissions,
                modifier = Modifier.testTag("permission_gate_grant_button")
            ) {
                Text("Grant Permissions")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("permission_gate_dismiss_button")
            ) {
                Text("Not Now")
            }
        }
    )
}

/**
 * Non-blocking warning banner displayed when [PermissionGuard.checkBatteryOptimization] detects
 * that system battery savers or battery optimizations are restricting background wake-word listening.
 */
@Composable
fun BatteryOptimizationWarningBanner(
    statusSummary: String,
    onOpenBatterySettings: () -> Unit,
    onShowDetailsDialog: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("battery_optimization_warning_banner"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Hearing,
                    contentDescription = "Battery Optimization Warning",
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = "Background Wake Listening Restricted by Battery Saver",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
            Text(
                text = statusSummary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (onShowDetailsDialog != null) {
                    TextButton(
                        onClick = onShowDetailsDialog,
                        modifier = Modifier.testTag("battery_warning_details_button")
                    ) {
                        Text("Details")
                    }
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("battery_warning_dismiss_button")
                ) {
                    Text("Dismiss")
                }
                Button(
                    onClick = onOpenBatterySettings,
                    modifier = Modifier.testTag("battery_warning_settings_button")
                ) {
                    Text("Battery Settings")
                }
            }
        }
    }
}

/**
 * In-app alert dialog displayed when [PermissionGuard] detects that system battery savers or
 * app battery optimizations are restricting background wake-word listening.
 */
@Composable
fun BatteryOptimizationAlertDialog(
    status: com.example.voice.BatteryOptimizationStatus,
    onOpenBatterySettings: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("battery_optimization_alert_dialog"),
        icon = {
            Icon(
                imageVector = Icons.Default.Hearing,
                contentDescription = "Battery Optimization Alert",
                tint = MaterialTheme.colorScheme.tertiary
            )
        },
        title = {
            Text(
                text = "Battery Optimization Restricting Wake Word",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = status.statusSummary,
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = "• Exempting this app from Battery Optimization (setting Battery to 'Unrestricted') prevents Android Doze and Samsung One UI sleeping-app restrictions from suspending background wake-word detection when the screen is off.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onOpenBatterySettings,
                modifier = Modifier.testTag("battery_dialog_open_settings_button")
            ) {
                Text("Battery Settings")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("battery_dialog_dismiss_button")
            ) {
                Text("Later")
            }
        }
    )
}

