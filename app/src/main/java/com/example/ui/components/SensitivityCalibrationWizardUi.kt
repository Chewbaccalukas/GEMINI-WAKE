package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.voice.SensitivityCalibrationWizardState
import com.example.voice.SensitivityWizardStep
import kotlin.math.roundToInt

/**
 * Dismissible unconfigured card rendered in Home & Settings when
 * `hasCompletedSensitivityWizard == false && sensitivityWizardDismissed == false`.
 */
@Composable
fun SensitivityCalibrationWizardCard(
    tagPrefix: String,
    onStartWizard: () -> Unit,
    onDismissCard: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("${tagPrefix}_sensitivity_wizard_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.sensitivity_wizard_card_title),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = stringResource(R.string.sensitivity_wizard_card_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = onDismissCard,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("${tagPrefix}_sensitivity_wizard_dismiss_button")
                ) {
                    Text(stringResource(R.string.sensitivity_wizard_dismiss_button))
                }
                Button(
                    onClick = onStartWizard,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("${tagPrefix}_sensitivity_wizard_start_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.sensitivity_wizard_start_button),
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

/**
 * Guided 3-second quiet & noisy room Sensitivity Calibration Wizard modal dialog.
 * Adapts cleanly across Samsung Galaxy Note 20 5G (`412dp`) and Lenovo IdeaTab Gen 2 (`800dp`).
 */
@Composable
fun SensitivityCalibrationWizardDialog(
    state: SensitivityCalibrationWizardState,
    onBeginFromIntro: () -> Unit,
    onStartStepCountdown: () -> Unit,
    onSkipStep: () -> Unit,
    onRerunWizard: () -> Unit,
    onDismissClose: () -> Unit
) {
    if (!state.isDialogOpen || state.currentStep == SensitivityWizardStep.IDLE) return

    Dialog(
        onDismissRequest = onDismissClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            contentAlignment = Alignment.Center
        ) {
            val isTabletLayout = maxWidth >= 600.dp
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp)
                    .testTag("sensitivity_wizard_dialog")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    // Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Tune,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Column {
                                Text(
                                    text = stringResource(R.string.sensitivity_wizard_title),
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = "${state.hardwareTarget.displayName} • Acoustic Baseline",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        IconButton(
                            onClick = onDismissClose,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("sensitivity_wizard_close_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.sensitivity_wizard_close_cd)
                            )
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    when (state.currentStep) {
                        SensitivityWizardStep.INTRO -> {
                            Text(
                                text = stringResource(R.string.sensitivity_wizard_subtitle),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = "1. 3s Quiet Room Floor Check",
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                                    )
                                    Text(
                                        text = "2. 3s Active / Noisy Room Guard Check",
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                                    )
                                    Text(
                                        text = "3. AI Baseline + Slider Bias Offset Auto-Setup",
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                            ) {
                                TextButton(
                                    onClick = onDismissClose,
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("sensitivity_wizard_later_button")
                                ) {
                                    Text(stringResource(R.string.sensitivity_wizard_dismiss_button))
                                }
                                Button(
                                    onClick = onBeginFromIntro,
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("sensitivity_wizard_begin_intro_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Mic,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.sensitivity_wizard_begin_sample_button))
                                }
                            }
                        }

                        SensitivityWizardStep.QUIET_TEST,
                        SensitivityWizardStep.NOISY_TEST -> {
                            val isQuiet = state.currentStep == SensitivityWizardStep.QUIET_TEST
                            val accentColor = if (isQuiet) Color(0xFF38BDF8) else Color(0xFFF59E0B)

                            Text(
                                text = stringResource(
                                    if (isQuiet) R.string.sensitivity_wizard_quiet_title
                                    else R.string.sensitivity_wizard_noisy_title
                                ),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = accentColor,
                                modifier = Modifier.testTag("sensitivity_wizard_step_title")
                            )
                            Text(
                                text = stringResource(
                                    if (isQuiet) R.string.sensitivity_wizard_quiet_desc
                                    else R.string.sensitivity_wizard_noisy_desc
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = accentColor.copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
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
                                            Icon(
                                                imageVector = if (isQuiet) Icons.Default.GraphicEq else Icons.Default.VolumeUp,
                                                contentDescription = null,
                                                tint = accentColor
                                            )
                                            Text(
                                                text = "${state.secondsRemaining}s remaining",
                                                style = MaterialTheme.typography.titleMedium.copy(
                                                    fontWeight = FontWeight.Bold,
                                                    fontFeatureSettings = "tnum"
                                                ),
                                                modifier = Modifier.testTag("sensitivity_wizard_countdown_text")
                                            )
                                        }
                                        Text(
                                            text = "${state.liveRmsDbfs.roundToInt()} dBFS",
                                            style = MaterialTheme.typography.labelLarge.copy(
                                                fontWeight = FontWeight.Bold,
                                                fontFeatureSettings = "tnum"
                                            ),
                                            color = accentColor,
                                            modifier = Modifier.testTag("sensitivity_wizard_dbfs_text")
                                        )
                                    }

                                    LinearProgressIndicator(
                                        progress = { state.progressFraction.coerceIn(0f, 1f) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(8.dp)
                                            .clip(RoundedCornerShape(999.dp)),
                                        color = accentColor
                                    )

                                    val meterFill = ((state.liveRmsDbfs + 85f) / 65f).coerceIn(0.04f, 1f)
                                    LinearProgressIndicator(
                                        progress = { meterFill },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(6.dp)
                                            .clip(RoundedCornerShape(999.dp)),
                                        color = MaterialTheme.colorScheme.primary
                                    )

                                    if (state.micStatusNote.isNotBlank()) {
                                        Text(
                                            text = state.micStatusNote,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedButton(
                                    onClick = onSkipStep,
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("sensitivity_wizard_skip_button")
                                ) {
                                    Text(stringResource(R.string.sensitivity_wizard_skip_button))
                                }

                                Button(
                                    onClick = onStartStepCountdown,
                                    enabled = !state.isSamplingActive,
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("sensitivity_wizard_begin_step_button")
                                ) {
                                    if (state.isSamplingActive) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "Sampling ${state.secondsRemaining}s…",
                                            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum")
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.Mic,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(stringResource(R.string.sensitivity_wizard_begin_sample_button))
                                    }
                                }
                            }
                        }

                        SensitivityWizardStep.ANALYZING -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(40.dp))
                                Text(
                                    text = stringResource(R.string.sensitivity_wizard_analyzing_title),
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = stringResource(R.string.sensitivity_wizard_analyzing_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        SensitivityWizardStep.COMPLETE -> {
                            val basePct = (state.computedBaselineThreshold * 100f).roundToInt()
                            val biasPct = (state.computedBiasOffset * 100f).roundToInt()
                            val effPct = (state.computedEffectiveThreshold * 100f).roundToInt()
                            val biasPrefix = if (biasPct >= 0) "+" else ""

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = Color(0xFF10B981)
                                )
                                Text(
                                    text = stringResource(R.string.sensitivity_wizard_complete_title),
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = Color(0xFF10B981)
                                )
                            }

                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .semantics(mergeDescendants = true) {}
                                    .testTag("sensitivity_wizard_result_summary")
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (isTabletLayout) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            WizardMetricTile(
                                                label = "Quiet Floor",
                                                value = "${(state.quietFloorDbfs ?: -62f).roundToInt()} dBFS",
                                                modifier = Modifier.weight(1f)
                                            )
                                            WizardMetricTile(
                                                label = "Noisy Floor",
                                                value = "${(state.noisyFloorDbfs ?: -38f).roundToInt()} dBFS",
                                                modifier = Modifier.weight(1f)
                                            )
                                            WizardMetricTile(
                                                label = "AI Baseline",
                                                value = "$basePct%",
                                                modifier = Modifier.weight(1f)
                                            )
                                            WizardMetricTile(
                                                label = "Slider Bias",
                                                value = "$biasPrefix$biasPct%",
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                    } else {
                                        Text(
                                            text = "Quiet ${(state.quietFloorDbfs ?: -62f).roundToInt()} dBFS • Noisy ${(state.noisyFloorDbfs ?: -38f).roundToInt()} dBFS",
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontWeight = FontWeight.SemiBold,
                                                fontFeatureSettings = "tnum"
                                            )
                                        )
                                        Text(
                                            text = "AI Baseline $basePct% $biasPrefix$biasPct% bias = $effPct% effective",
                                            style = MaterialTheme.typography.labelLarge.copy(
                                                fontWeight = FontWeight.Bold,
                                                fontFeatureSettings = "tnum"
                                            ),
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }

                                    if (state.aiReasoning.isNotBlank()) {
                                        Text(
                                            text = state.aiReasoning,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                            ) {
                                OutlinedButton(
                                    onClick = onRerunWizard,
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("sensitivity_wizard_rerun_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(stringResource(R.string.sensitivity_wizard_rerun_button))
                                }
                                Button(
                                    onClick = onDismissClose,
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("sensitivity_wizard_done_button")
                                ) {
                                    Text(stringResource(R.string.sensitivity_wizard_apply_done_button))
                                }
                            }
                        }

                        SensitivityWizardStep.IDLE -> Unit
                    }
                }
            }
        }
    }
}

@Composable
private fun WizardMetricTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = FontWeight.Bold,
                    fontFeatureSettings = "tnum"
                ),
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}
