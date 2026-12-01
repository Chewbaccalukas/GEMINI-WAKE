package com.example.ui.components

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.profile.AcousticProfileSlot
import com.example.profile.AcousticProfileVaultManager
import com.example.profile.AcousticVaultDefaults
import com.example.profile.HardwareProfileOptimizerAndSyncManager
import com.example.profile.LiveAcousticTelemetrySnapshot
import com.example.profile.ModeTaggedDiagnosticEntry
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Unified 4-Slot Acoustic Profile Vault, Confidence-Gated Silent Auto-Swap Toggle,
 * Read-Only Live Reactive RMS & Threshold Gauge, and Mode-Tagged Phrase Diagnostics Panel.
 *
 * Strictly read-only on audio hardware: ZERO `AudioRecord` instances are ever created here.
 * All interactive elements enforce `>= 48.dp` touch targets across Samsung Galaxy Note 20 5G
 * (`412 × 915 dp`) and Lenovo IdeaTab Gen 2 (`800 × 1280 dp`).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UnifiedAcousticCalibrationPanel(
    configuredWakePhrases: List<String> = listOf("Gemi", "Hey Gemini"),
    isVoicePipelineBusy: () -> Boolean = { false },
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(context) {
        AcousticProfileVaultManager.ensureInitialized(context)
    }

    val vault by AcousticProfileVaultManager.activeVault.collectAsState()
    val telemetry by AcousticProfileVaultManager.liveTelemetry.collectAsState()
    val diagnosticEntries by AcousticProfileVaultManager.diagnosticEntries.collectAsState()
    val phraseStatsMap by AcousticProfileVaultManager.phraseUsageStats.collectAsState()
    val isCalibrating by HardwareProfileOptimizerAndSyncManager.isRunningCalibration.collectAsState()

    var pendingPromoteTarget by remember { mutableStateOf<AcousticProfileSlot?>(null) }

    val (topUsedPhrases, leastUsedPhrases) = remember(phraseStatsMap, configuredWakePhrases) {
        AcousticProfileVaultManager.computeTopAndLeastUsedPhrases(configuredWakePhrases)
    }

    if (pendingPromoteTarget != null) {
        val targetSlot = pendingPromoteTarget!!
        AlertDialog(
            onDismissRequest = { pendingPromoteTarget = null },
            modifier = Modifier.testTag("acoustic_dev_promote_confirm_dialog"),
            title = { Text(stringResource(R.string.acoustic_dev_promote_dialog_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.acoustic_dev_promote_dialog_body,
                        targetSlot.displayName,
                        vault.hardwareKey.displayName
                    )
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        AcousticProfileVaultManager.promoteDeveloperToAutoSlot(context, targetSlot)
                        Toast.makeText(
                            context,
                            "Promoted Developer config to ${targetSlot.displayName}",
                            Toast.LENGTH_SHORT
                        ).show()
                        pendingPromoteTarget = null
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("acoustic_dev_promote_confirm_button")
                ) {
                    Text(stringResource(R.string.acoustic_dev_promote_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingPromoteTarget = null },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("acoustic_dev_promote_cancel_button")
                ) {
                    Text(stringResource(R.string.device_profile_offline_cancel))
                }
            }
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("unified_acoustic_calibration_panel"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("acoustic_vault_selector_card"),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            ),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.28f))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(
                                text = stringResource(R.string.acoustic_vault_card_title),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = "${vault.hardwareKey.displayName} • ${telemetry.activeZone.label}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.testTag("acoustic_active_slot_badge")
                    ) {
                        Text(
                            text = vault.activeSlot.shortBadge,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.acoustic_vault_card_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // 4-Slot Mode Selector Pills (>= 48.dp touch targets)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AcousticProfileSlot.entries.forEach { slot ->
                        val selected = vault.activeSlot == slot
                        val slotConfPct = (vault.configFor(slot).calibrationConfidence * 100f).roundToInt()
                        FilterChip(
                            selected = selected,
                            onClick = {
                                AcousticProfileVaultManager.selectAcousticSlot(context, slot)
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = when {
                                        slot.isImmutableBaseline -> Icons.Default.Lock
                                        slotConfPct >= 75 -> Icons.Default.CheckCircle
                                        else -> Icons.Default.GraphicEq
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = {
                                Text(
                                    text = if (slot == AcousticProfileSlot.AUTO_QUIET || slot == AcousticProfileSlot.AUTO_NOISY) {
                                        "${slot.displayName} ($slotConfPct%)"
                                    } else {
                                        slot.displayName
                                    }
                                )
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("acoustic_slot_pill_${slot.name.lowercase(Locale.US)}")
                        )
                    }
                }

                if (telemetry.isSensitivityRescueActive) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("acoustic_sensitivity_rescue_badge")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.GraphicEq,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = stringResource(R.string.acoustic_rescue_active_badge),
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                    }
                }

                HorizontalDivider()

                // Confidence-Gated Silent Auto-Swap Toggle
                val quietPct = (vault.autoQuietSlot.calibrationConfidence * 100f).roundToInt()
                val noisyPct = (vault.autoNoisySlot.calibrationConfidence * 100f).roundToInt()
                val dualVerified = vault.isDualAutoConfidenceVerified()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.acoustic_silent_auto_swap_title),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                        )
                        Text(
                            text = when {
                                !vault.silentAutoSwapEnabled -> stringResource(R.string.acoustic_silent_auto_swap_disabled_sub)
                                dualVerified -> stringResource(R.string.acoustic_silent_auto_swap_verified_sub, quietPct, noisyPct)
                                else -> stringResource(R.string.acoustic_silent_auto_swap_pending_sub, quietPct, noisyPct)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (dualVerified && vault.silentAutoSwapEnabled) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                    Switch(
                        checked = vault.silentAutoSwapEnabled,
                        onCheckedChange = { enabled ->
                            AcousticProfileVaultManager.setSilentAutoSwapEnabled(
                                context = context,
                                enabled = enabled,
                                activateImmediateBandSlotIfVerified = enabled
                            )
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("acoustic_silent_auto_swap_switch")
                    )
                }

                // Active Slot Detail / Developer Sandbox
                val activeCfg = vault.configFor(vault.activeSlot)
                when (vault.activeSlot) {
                    AcousticProfileSlot.GENERAL -> {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("acoustic_general_immutable_badge")
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = stringResource(R.string.acoustic_general_immutable_notice) +
                                        " (Sens ${(activeCfg.wakeSensitivity * 100).roundToInt()}% • Gate ${"%.1f".format(activeCfg.rmsNoiseGateDb)} dBFS)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                        }
                    }

                    AcousticProfileSlot.AUTO_QUIET,
                    AcousticProfileSlot.AUTO_NOISY -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${vault.activeSlot.displayName}: Sens ${(telemetry.effectiveSensitivity * 100).roundToInt()}% • SNR +${"%.1f".format(activeCfg.snrDeltaDb)} dB • Gate ${"%.1f".format(telemetry.effectiveNoiseGateDbfs)} dBFS",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium)
                                )
                                Text(
                                    text = vault.activeSlot.subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            FilledTonalButton(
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
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("acoustic_calibrate_band_button")
                            ) {
                                Text(stringResource(R.string.acoustic_calibrate_band_button))
                            }
                        }
                    }

                    AcousticProfileSlot.DEVELOPER -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                                .padding(12.dp)
                                .testTag("acoustic_developer_sandbox_section"),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.acoustic_dev_sandbox_title),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = "Wake Sensitivity: ${(activeCfg.wakeSensitivity * 100).roundToInt()}% (Isolated to Developer)",
                                style = MaterialTheme.typography.labelMedium
                            )
                            Slider(
                                value = activeCfg.wakeSensitivity,
                                onValueChange = { next ->
                                    AcousticProfileVaultManager.updateDeveloperSlotParameters(
                                        context = context,
                                        wakeSensitivity = next
                                    )
                                    val mappedThreshold = next.coerceIn(0.50f, 0.98f)
                                    if (com.example.util.WakeWordDataStoreManager.wakeSensitivityConfigState.value.aiAutoEnabled) {
                                        scope.launch {
                                            com.example.util.WakeWordDataStoreManager.applySensitivitySliderChange(
                                                context = context,
                                                sliderValue = mappedThreshold,
                                                isDeveloperSlotActive = true
                                            )
                                        }
                                    }
                                },
                                valueRange = 0.40f..0.95f,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("acoustic_dev_sensitivity_slider")
                            )
                            Text(
                                text = "SNR Delta Gate: +${"%.1f".format(activeCfg.snrDeltaDb)} dB • Noise Gate: ${"%.1f".format(activeCfg.rmsNoiseGateDb)} dBFS",
                                style = MaterialTheme.typography.labelMedium
                            )
                            Slider(
                                value = activeCfg.snrDeltaDb,
                                onValueChange = { nextSnr ->
                                    AcousticProfileVaultManager.updateDeveloperSlotParameters(
                                        context = context,
                                        snrDeltaDb = nextSnr
                                    )
                                },
                                valueRange = 4.0f..22.0f,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("acoustic_dev_snr_slider")
                            )

                            Text(
                                text = stringResource(R.string.acoustic_dev_clone_label),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf(
                                    AcousticProfileSlot.GENERAL,
                                    AcousticProfileSlot.AUTO_QUIET,
                                    AcousticProfileSlot.AUTO_NOISY
                                ).forEach { templateSlot ->
                                    AssistChip(
                                        onClick = {
                                            AcousticProfileVaultManager.cloneTemplateIntoDeveloper(context, templateSlot)
                                            Toast.makeText(
                                                context,
                                                "Cloned ${templateSlot.displayName} into Developer sandbox",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Default.ContentCopy,
                                                contentDescription = null,
                                                modifier = Modifier.size(15.dp)
                                            )
                                        },
                                        label = { Text(templateSlot.displayName) },
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("acoustic_dev_clone_${templateSlot.name.lowercase(Locale.US)}")
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { pendingPromoteTarget = AcousticProfileSlot.AUTO_QUIET },
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("acoustic_dev_promote_quiet_button")
                                ) {
                                    Icon(Icons.Default.FileUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.acoustic_dev_promote_quiet_button), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                OutlinedButton(
                                    onClick = { pendingPromoteTarget = AcousticProfileSlot.AUTO_NOISY },
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("acoustic_dev_promote_noisy_button")
                                ) {
                                    Icon(Icons.Default.FileUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.acoustic_dev_promote_noisy_button), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }

                HorizontalDivider()

                // Live Read-Only Reactive RMS & Threshold Gauge (Singleton Observer Only)
                ReadOnlyReactiveRmsThresholdGauge(telemetry = telemetry)
            }
        }

        // Mode-Tagged Phrase Usage & Near-Miss Diagnostic Ring Buffer Card
        ModeTaggedPhraseDiagnosticsCard(
            topUsedPhrases = topUsedPhrases.map {
                "${it.phrase} (${it.totalTriggers}x • ${(it.rollingConfidenceAvg * 100).roundToInt()}%)"
            },
            leastUsedHints = leastUsedPhrases.map { st ->
                val hint = if (st.nearMissCount80To95 > 0) {
                    "${st.nearMissCount80To95} near-miss(es) 80–95%"
                } else {
                    "${st.totalTriggers} triggers"
                }
                "${st.phrase} • $hint"
            },
            recentEntries = diagnosticEntries.take(6)
        )
    }
}

@Composable
private fun ReadOnlyReactiveRmsThresholdGauge(
    telemetry: LiveAcousticTelemetrySnapshot
) {
    val gaugeDesc = stringResource(R.string.acoustic_live_gauge_desc)
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val deadbandColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.24f)
    val floorColor = MaterialTheme.colorScheme.secondary
    val voicePeakColor = MaterialTheme.colorScheme.primary
    val thresholdTickColor = MaterialTheme.colorScheme.error

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.acoustic_live_gauge_title),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
            )
            Text(
                text = "P20 Floor ${"%.1f".format(telemetry.rollingP20AmbientEqDb)} dB • Peak ${"%.1f".format(telemetry.peakVoiceEqDb)} dB",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(34.dp)
                .semantics { contentDescription = gaugeDesc }
                .testTag("acoustic_live_rms_threshold_gauge")
        ) {
            val minDb = 20f
            val maxDb = 80f
            fun norm(db: Float): Float = ((db - minDb) / (maxDb - minDb)).coerceIn(0f, 1f)

            drawRoundRect(
                color = trackColor,
                size = Size(size.width, size.height),
                cornerRadius = CornerRadius(12f, 12f)
            )

            // 38–42 dB Hysteresis Deadband shading
            val dbStartX = norm(AcousticVaultDefaults.QUIET_UPPER_BOUND_EQ_DB) * size.width
            val dbEndX = norm(AcousticVaultDefaults.NOISY_LOWER_BOUND_EQ_DB) * size.width
            drawRect(
                color = deadbandColor,
                topLeft = Offset(dbStartX, 0f),
                size = Size((dbEndX - dbStartX).coerceAtLeast(4f), size.height)
            )

            // Rolling P20 ambient floor bar
            val floorW = norm(telemetry.rollingP20AmbientEqDb) * size.width
            drawRoundRect(
                color = floorColor.copy(alpha = 0.55f),
                size = Size(floorW, size.height * 0.52f),
                topLeft = Offset(0f, size.height * 0.24f),
                cornerRadius = CornerRadius(8f, 8f)
            )

            // Peak voice input RMS bar
            val peakW = norm(telemetry.peakVoiceEqDb) * size.width
            drawRoundRect(
                color = voicePeakColor.copy(alpha = 0.78f),
                size = Size(peakW, size.height * 0.28f),
                topLeft = Offset(0f, size.height * 0.36f),
                cornerRadius = CornerRadius(6f, 6f)
            )

            // Active trigger threshold marker mapped onto 20..80 dB gauge
            val triggerEqDb = (26f + telemetry.effectiveSensitivity * 44f).coerceIn(minDb, maxDb)
            val thrX = norm(triggerEqDb) * size.width
            drawLine(
                color = thresholdTickColor,
                start = Offset(thrX, 2f),
                end = Offset(thrX, size.height - 2f),
                strokeWidth = 4f
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("20 dB Quiet", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("38–42 dB Deadband", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
            Text("72+ dB Noisy", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ModeTaggedPhraseDiagnosticsCard(
    topUsedPhrases: List<String>,
    leastUsedHints: List<String>,
    recentEntries: List<ModeTaggedDiagnosticEntry>
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("acoustic_mode_diagnostics_card"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Analytics, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(
                        text = stringResource(R.string.acoustic_diagnostics_title),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = stringResource(R.string.acoustic_diagnostics_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (topUsedPhrases.isEmpty() && recentEntries.isEmpty()) {
                Text(
                    text = stringResource(R.string.acoustic_diagnostics_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.acoustic_diagnostics_top_header),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary
                        )
                        topUsedPhrases.take(3).forEach { line ->
                            Text(text = "• $line", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.acoustic_diagnostics_least_header),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.tertiary
                        )
                        leastUsedHints.take(3).forEach { line ->
                            Text(text = "• $line", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            if (recentEntries.isNotEmpty()) {
                HorizontalDivider()
                recentEntries.forEach { entry ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = if (entry.eventType.name.contains("TRIGGER")) Icons.Default.CheckCircle else Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "[${entry.activeSlot.shortBadge} • ${entry.eventType.badge}] ${entry.detail}",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
