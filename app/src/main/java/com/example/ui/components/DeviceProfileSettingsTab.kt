package com.example.ui.components

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Flare
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.profile.DeviceProfileEnvelope
import com.example.profile.HardwareProfileOptimizerAndSyncManager
import com.example.profile.HardwareTargetKey
import com.example.profile.PrimaryInputIntent
import com.example.profile.ProfileVerificationState
import com.example.profile.RoomAcousticsIntent
import com.example.profile.SyncCheckupStatus
import com.example.profile.UsagePostureIntent
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToLong

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun V581AutonomousTuningOptInCard(
    envelope: DeviceProfileEnvelope,
    onEnableSmartTuning: (UsagePostureIntent, PrimaryInputIntent, RoomAcousticsIntent) -> Unit,
    onKeepManualOnly: () -> Unit,
    isStartupSetupComplete: Boolean = true,
    modifier: Modifier = Modifier
) {
    // Timer-free startup gate: never auto-dismiss or race ahead of permissions / login setup
    if (envelope.hasShownV581OptInCard || !isStartupSetupComplete) return
    var selectedPosture by remember(envelope.usagePosture) { mutableStateOf(envelope.usagePosture) }
    var selectedInput by remember(envelope.primaryInputMode) { mutableStateOf(envelope.primaryInputMode) }
    var selectedRoom by remember(envelope.roomAcousticsIntent) { mutableStateOf(envelope.roomAcousticsIntent) }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("v581_autonomous_opt_in_card"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Flare, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.device_profile_optin_title),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                )
            }
            Text(
                text = stringResource(R.string.device_profile_optin_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                UsagePostureIntent.entries.forEach { posture ->
                    FilterChip(
                        selected = selectedPosture == posture,
                        onClick = { selectedPosture = posture },
                        label = { Text(posture.label) },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("optin_posture_${posture.name.lowercase(Locale.US)}")
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                RoomAcousticsIntent.entries.forEach { room ->
                    FilterChip(
                        selected = selectedRoom == room,
                        onClick = { selectedRoom = room },
                        label = { Text(room.label) },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("optin_room_${room.name.lowercase(Locale.US)}")
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = { onEnableSmartTuning(selectedPosture, selectedInput, selectedRoom) },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("optin_enable_smart_tuning_button")
                ) {
                    Text(stringResource(R.string.device_profile_optin_enable))
                }
                OutlinedButton(
                    onClick = onKeepManualOnly,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("optin_keep_manual_button")
                ) {
                    Text(stringResource(R.string.device_profile_optin_manual))
                }
            }
        }
    }
}

@Composable
fun HardwareProfileProbationAndSyncBanner(
    envelope: DeviceProfileEnvelope,
    syncStatus: SyncCheckupStatus,
    syncMessage: String,
    isMicPausedRequiresForeground: Boolean,
    onRollBackProbation: () -> Unit,
    onRefreshSignIn: () -> Unit,
    onRetrySyncCheckup: () -> Unit,
    onResumeMicFromForeground: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isProbation = envelope.status == ProfileVerificationState.PROBATION
    val isAuthStale = syncStatus == SyncCheckupStatus.AUTH_SESSION_STALE
    val isSyncDegraded = syncStatus == SyncCheckupStatus.SYNC_DEGRADED
    var showProbationBanner by remember { mutableStateOf(false) }

    LaunchedEffect(isProbation, envelope.probationVoiceTurnsCompleted) {
        if (isProbation) {
            showProbationBanner = true
            kotlinx.coroutines.delay(4500L)
            showProbationBanner = false
        } else {
            showProbationBanner = false
        }
    }

    val bannerVisible = (isProbation && showProbationBanner) ||
        isAuthStale ||
        isSyncDegraded ||
        isMicPausedRequiresForeground

    androidx.compose.animation.AnimatedVisibility(
        visible = bannerVisible,
        enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.expandVertically(),
        exit = androidx.compose.animation.fadeOut() + androidx.compose.animation.shrinkVertically(),
        modifier = modifier
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .testTag("hardware_profile_probation_sync_banner"),
            shape = RoundedCornerShape(14.dp),
            color = if (isAuthStale) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.tertiaryContainer
            },
            tonalElevation = 3.dp
        ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = when {
                    isAuthStale -> Icons.Default.VpnKey
                    isSyncDegraded -> Icons.Default.WifiOff
                    else -> Icons.Default.Shield
                },
                contentDescription = null,
                tint = if (isAuthStale) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onTertiaryContainer
            )
            Column(modifier = Modifier.weight(1f)) {
                val headline = when {
                    isAuthStale -> "Sign-In Session Expired (AUTH_SESSION_STALE)"
                    isMicPausedRequiresForeground -> "Microphone Paused in Background (Android 14+)"
                    isProbation -> "Acoustic Tuning in Probation (${envelope.probationVoiceTurnsCompleted}/5 turns)"
                    else -> "Cloud Profile Sync Degraded (SYNC_DEGRADED)"
                }
                Text(
                    text = headline,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )
                Text(
                    text = if (isProbation) envelope.lastChangeSummary else syncMessage,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2
                )
            }
            if (isAuthStale) {
                FilledTonalButton(
                    onClick = onRefreshSignIn,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("banner_refresh_sign_in_button")
                ) {
                    Text(stringResource(R.string.device_profile_refresh_signin_button))
                }
            } else if (isMicPausedRequiresForeground) {
                FilledTonalButton(
                    onClick = onResumeMicFromForeground,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("banner_resume_mic_button")
                ) {
                    Text(stringResource(R.string.device_profile_resume_mic_button))
                }
            } else if (isProbation) {
                FilledTonalButton(
                    onClick = onRollBackProbation,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("banner_probation_rollback_button")
                ) {
                    Text(stringResource(R.string.device_profile_rollback_button))
                }
            } else if (isSyncDegraded) {
                FilledTonalButton(
                    onClick = onRetrySyncCheckup,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("banner_retry_sync_button")
                ) {
                    Text(stringResource(R.string.device_profile_retry_sync_button))
                }
            }
        }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceProfileSettingsTabContent(
    isVoicePipelineBusy: () -> Boolean = { false },
    onRequestInteractiveSignInRefresh: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val envelope by HardwareProfileOptimizerAndSyncManager.activeEnvelope.collectAsState()
    val syncStatus by HardwareProfileOptimizerAndSyncManager.syncCheckupStatus.collectAsState()
    val syncMessage by HardwareProfileOptimizerAndSyncManager.lastSyncCheckupMessage.collectAsState()
    val pendingOfflinePrompt by HardwareProfileOptimizerAndSyncManager.pendingOfflineApplyPrompt.collectAsState()
    val livePosture by HardwareProfileOptimizerAndSyncManager.livePostureState.collectAsState()
    val isCalibrating by HardwareProfileOptimizerAndSyncManager.isRunningCalibration.collectAsState()
    val isCheckingSync by HardwareProfileOptimizerAndSyncManager.isRunningSyncCheckup.collectAsState()

    var draftRmsGateDb by remember(envelope.activeParameters.rmsNoiseGateDb) {
        mutableFloatStateOf(envelope.activeParameters.rmsNoiseGateDb)
    }
    var draftSilenceMs by remember(envelope.activeParameters.silenceThresholdMs) {
        mutableFloatStateOf(envelope.activeParameters.silenceThresholdMs.coerceAtLeast(1500L).toFloat())
    }
    var draftWakeSens by remember(envelope.activeParameters.wakeSensitivityThreshold) {
        mutableFloatStateOf(envelope.activeParameters.wakeSensitivityThreshold)
    }

    LaunchedEffect(Unit) {
        HardwareProfileOptimizerAndSyncManager.ensureInitialized(context)
    }

    if (pendingOfflinePrompt != null) {
        AlertDialog(
            onDismissRequest = { HardwareProfileOptimizerAndSyncManager.cancelOfflineLocalApply() },
            title = { Text(stringResource(R.string.device_profile_offline_dialog_title)) },
            text = { Text(pendingOfflinePrompt?.reasonMessage ?: stringResource(R.string.device_profile_offline_dialog_message)) },
            confirmButton = {
                Button(
                    onClick = { HardwareProfileOptimizerAndSyncManager.confirmOfflineLocalApply(context) },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("device_profile_offline_apply_local_button")
                ) {
                    Text(stringResource(R.string.device_profile_offline_apply_local))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { HardwareProfileOptimizerAndSyncManager.cancelOfflineLocalApply() },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("device_profile_offline_cancel_button")
                ) {
                    Text(stringResource(R.string.device_profile_offline_cancel))
                }
            }
        )
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("settings_device_profile_tab_content"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(key = "device_profile_target_and_sync_card") {
            Card(
                modifier = Modifier.fillMaxWidth().testTag("device_profile_target_card"),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Memory, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.device_profile_header_title),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = "${envelope.hardwareKey.displayName} • ${syncStatus.badgeLabel}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    Text(
                        text = "Live Posture: ${if (livePosture.isLandscape) "Landscape" else "Portrait"} • sw${livePosture.smallestScreenWidthDp}dp" +
                            if (livePosture.hasHardwareKeyboard) " • Docked Keyboard" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = envelope.manualHardwareOverride == null,
                            onClick = { HardwareProfileOptimizerAndSyncManager.selectHardwareTarget(context, null) },
                            label = { Text("Auto Detect") },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("device_target_chip_auto")
                        )
                        HardwareTargetKey.entries.forEach { target ->
                            FilterChip(
                                selected = envelope.manualHardwareOverride == target,
                                onClick = { HardwareProfileOptimizerAndSyncManager.selectHardwareTarget(context, target) },
                                label = { Text(target.displayName) },
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("device_target_chip_${target.name.lowercase(Locale.US)}")
                            )
                        }
                    }
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            imageVector = if (syncStatus == SyncCheckupStatus.SYNC_VERIFIED) Icons.Default.CloudDone else Icons.Default.WifiOff,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = syncMessage,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f).testTag("device_profile_sync_status_text")
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = {
                                scope.launch {
                                    val r = HardwareProfileOptimizerAndSyncManager.runInstallOrLoginSyncCheckup(context, forceIdTokenRefresh = true)
                                    Toast.makeText(context, r.detailMessage, Toast.LENGTH_SHORT).show()
                                }
                            },
                            enabled = !isCheckingSync,
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("device_profile_run_sync_checkup_button")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.device_profile_sync_checkup_button))
                        }
                        if (syncStatus == SyncCheckupStatus.AUTH_SESSION_STALE) {
                            Button(
                                onClick = onRequestInteractiveSignInRefresh,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("device_profile_refresh_sign_in_button")
                            ) {
                                Text(stringResource(R.string.device_profile_refresh_signin_button))
                            }
                        }
                    }
                }
            }
        }

        item(key = "device_profile_autonomous_and_lkg_card") {
            Card(
                modifier = Modifier.fillMaxWidth().testTag("device_profile_lkg_watchdog_card"),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Autonomous Tuning & LKG Watchdog",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = "State: ${envelope.status.name} • Turns: ${envelope.probationVoiceTurnsCompleted}/5 • Blacklisted: ${envelope.blacklistedDeltas.size}/20",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = envelope.autonomousTuningEnabled,
                            onCheckedChange = { enabled ->
                                HardwareProfileOptimizerAndSyncManager.setAutonomousTuningAndIntents(context, enabled = enabled)
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("device_profile_autonomous_switch")
                        )
                    }
                    Text(
                        text = envelope.lastChangeSummary,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Button(
                        onClick = {
                            scope.launch {
                                val res = HardwareProfileOptimizerAndSyncManager.runAiDiagnosticCalibrationNow(
                                    context = context,
                                    isVoicePipelineBusy = isVoicePipelineBusy
                                )
                                Toast.makeText(context, res.summary, Toast.LENGTH_SHORT).show()
                            }
                        },
                        enabled = !isCalibrating,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("device_profile_run_ai_calibration_button")
                    ) {
                        Icon(Icons.Default.GraphicEq, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.device_profile_run_ai_calibration_button))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { HardwareProfileOptimizerAndSyncManager.rollbackActiveProbationNow(context) },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("device_profile_rollback_lkg_button")
                        ) {
                            Icon(Icons.Default.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.device_profile_rollback_lkg_button))
                        }
                        OutlinedButton(
                            onClick = { HardwareProfileOptimizerAndSyncManager.resetCalibrationHistoryAndBlacklist(context) },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("device_profile_reset_history_button")
                        ) {
                            Icon(Icons.Default.History, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.device_profile_reset_history_button))
                        }
                    }
                }
            }
        }

        item(key = "device_profile_unified_acoustic_vault_panel") {
            UnifiedAcousticCalibrationPanel(
                isVoicePipelineBusy = isVoicePipelineBusy
            )
        }

        item(key = "device_profile_parameters_card") {
            Card(
                modifier = Modifier.fillMaxWidth().testTag("device_profile_parameters_card"),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "Per-Device Acoustic & Posture Controls (${envelope.hardwareKey.name})",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = String.format(Locale.US, "RMS Noise Gate: %.1f dBFS", draftRmsGateDb),
                        style = MaterialTheme.typography.labelMedium
                    )
                    Slider(
                        value = draftRmsGateDb,
                        onValueChange = { draftRmsGateDb = it },
                        onValueChangeFinished = {
                            scope.launch {
                                HardwareProfileOptimizerAndSyncManager.proposeProfileParameterUpdate(
                                    context = context,
                                    proposedParameters = envelope.activeParameters.copy(rmsNoiseGateDb = draftRmsGateDb),
                                    changeSummary = String.format(Locale.US, "Manual RMS gate %.1f dB", draftRmsGateDb),
                                    isAutonomousUpdate = false
                                )
                            }
                        },
                        valueRange = -65f..-18f,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("device_profile_rms_slider")
                    )

                    Text(
                        text = "Dictation Silence Window: ${draftSilenceMs.roundToLong()} ms (min 1500 ms)",
                        style = MaterialTheme.typography.labelMedium
                    )
                    Slider(
                        value = draftSilenceMs,
                        onValueChange = { draftSilenceMs = it.coerceIn(1500f, 15000f) },
                        onValueChangeFinished = {
                            val clampedMs = draftSilenceMs.roundToLong().coerceIn(1500L, 15000L)
                            scope.launch {
                                HardwareProfileOptimizerAndSyncManager.proposeProfileParameterUpdate(
                                    context = context,
                                    proposedParameters = envelope.activeParameters.copy(silenceThresholdMs = clampedMs),
                                    changeSummary = "Manual silence window ${clampedMs}ms",
                                    isAutonomousUpdate = false
                                )
                            }
                        },
                        valueRange = 1500f..15000f,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("device_profile_silence_slider")
                    )

                    Text(
                        text = String.format(Locale.US, "Wake Sensitivity: %.0f%%", draftWakeSens * 100f),
                        style = MaterialTheme.typography.labelMedium
                    )
                    Slider(
                        value = draftWakeSens,
                        onValueChange = { draftWakeSens = it.coerceIn(0.50f, 0.98f) },
                        onValueChangeFinished = {
                            scope.launch {
                                HardwareProfileOptimizerAndSyncManager.proposeProfileParameterUpdate(
                                    context = context,
                                    proposedParameters = envelope.activeParameters.copy(wakeSensitivityThreshold = draftWakeSens),
                                    changeSummary = String.format(Locale.US, "Manual wake sensitivity %.0f%%", draftWakeSens * 100f),
                                    isAutonomousUpdate = false
                                )
                            }
                        },
                        valueRange = 0.50f..0.98f,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("device_profile_wake_sensitivity_slider")
                    )

                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("Prefer Built-In Microphone Array", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = envelope.activeParameters.preferBuiltInMic,
                            onCheckedChange = { checked ->
                                scope.launch {
                                    HardwareProfileOptimizerAndSyncManager.proposeProfileParameterUpdate(
                                        context = context,
                                        proposedParameters = envelope.activeParameters.copy(preferBuiltInMic = checked),
                                        changeSummary = "Prefer built-in mic = $checked",
                                        isAutonomousUpdate = false
                                    )
                                }
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("device_profile_prefer_builtin_mic_switch")
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("Landscape Two-Pane Layout (IdeaTab / Wide)", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = envelope.activeParameters.enableLandscapeTwoPane,
                            onCheckedChange = { checked ->
                                scope.launch {
                                    HardwareProfileOptimizerAndSyncManager.proposeProfileParameterUpdate(
                                        context = context,
                                        proposedParameters = envelope.activeParameters.copy(enableLandscapeTwoPane = checked),
                                        changeSummary = "Landscape two-pane = $checked",
                                        isAutonomousUpdate = false
                                    )
                                }
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("device_profile_two_pane_switch")
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("S-Pen / Stylus Quick Voice Actions (Note 20)", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = envelope.activeParameters.enableSPenQuickActions,
                            onCheckedChange = { checked ->
                                scope.launch {
                                    HardwareProfileOptimizerAndSyncManager.proposeProfileParameterUpdate(
                                        context = context,
                                        proposedParameters = envelope.activeParameters.copy(enableSPenQuickActions = checked),
                                        changeSummary = "S-Pen quick actions = $checked",
                                        isAutonomousUpdate = false
                                    )
                                }
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("device_profile_spen_switch")
                        )
                    }
                }
            }
        }
    }
}
