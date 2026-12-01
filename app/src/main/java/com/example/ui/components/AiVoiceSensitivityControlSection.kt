package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.voice.SensitivityCalibrationWizardEngine
import com.example.R
import com.example.profile.AcousticProfileSlot
import com.example.voice.AiTuningStatus
import com.example.voice.SensitivityControlMode
import com.example.voice.WakeSensitivityAiTuner
import com.example.voice.WakeSensitivityConfig
import com.example.voice.WakeSensitivityLevel
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Reusable synchronized sensitivity threshold slider + AI integration toggle section shared
 * between General Settings ([com.example.ui.screens.SettingsScreen]) and Wake Word Settings
 * ([com.example.ui.screens.WakeWordSettingsScreen]).
 *
 * Strictly governs single-engine SpeechRecognizer VAD / speech-onset confidence thresholds without
 * creating any `AudioRecord` or standalone wake-word detector loops.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiVoiceSensitivityControlSection(
    tagPrefix: String,
    sliderTestTag: String,
    config: WakeSensitivityConfig,
    activeAcousticSlot: AcousticProfileSlot,
    onToggleAiAuto: (Boolean) -> Unit,
    onSliderValueChange: (Float) -> Unit,
    onSelectPreset: (WakeSensitivityLevel) -> Unit,
    onResetBias: () -> Unit,
    onTuneWithAiNow: () -> Unit,
    presetTagPrefix: String? = null,
    onLaunchCalibrationWizard: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val isDeveloperSlot = activeAcousticSlot == AcousticProfileSlot.DEVELOPER
    val controlMode = config.resolveControlMode(isDeveloperSlot)
    val effectiveThreshold = config.resolveEffectiveThreshold(isDeveloperSlot)
    val activePreset = remember(effectiveThreshold) {
        WakeSensitivityLevel.fromSensitivity(effectiveThreshold)
    }

    val sliderRange = if (controlMode == SensitivityControlMode.AI_AUTO_BIAS) {
        WakeSensitivityAiTuner.MIN_BIAS_OFFSET..WakeSensitivityAiTuner.MAX_BIAS_OFFSET
    } else {
        WakeSensitivityAiTuner.MIN_SENSITIVITY..WakeSensitivityAiTuner.MAX_SENSITIVITY
    }

    val authoritativeSliderValue = when (controlMode) {
        SensitivityControlMode.AI_AUTO_BIAS -> config.aiBiasOffset.coerceIn(
            WakeSensitivityAiTuner.MIN_BIAS_OFFSET,
            WakeSensitivityAiTuner.MAX_BIAS_OFFSET
        )
        SensitivityControlMode.MANUAL,
        SensitivityControlMode.DEVELOPER_OVERRIDE -> config.manualThreshold.coerceIn(
            WakeSensitivityAiTuner.MIN_SENSITIVITY,
            WakeSensitivityAiTuner.MAX_SENSITIVITY
        )
    }

    var localSliderPosition by remember(controlMode) {
        mutableFloatStateOf(authoritativeSliderValue)
    }
    LaunchedEffect(authoritativeSliderValue, controlMode) {
        if (abs(localSliderPosition - authoritativeSliderValue) > 0.002f) {
            localSliderPosition = authoritativeSliderValue
        }
    }

    val switchContentDesc = stringResource(R.string.wake_sensitivity_ai_switch_cd)
    val sliderTitle = stringResource(R.string.wake_sensitivity_slider_title)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("${tagPrefix}_sensitivity_section"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. AI Auto-Adjust Toggle Row (>= 48.dp touch target)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("${tagPrefix}_ai_auto_toggle_row"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.AutoAwesome,
                contentDescription = null,
                tint = if (config.aiAutoEnabled && !isDeveloperSlot) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.wake_sensitivity_ai_auto_title),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )
                Text(
                    text = when (controlMode) {
                        SensitivityControlMode.DEVELOPER_OVERRIDE ->
                            stringResource(R.string.wake_sensitivity_ai_dev_override_subtitle)
                        SensitivityControlMode.AI_AUTO_BIAS ->
                            stringResource(R.string.wake_sensitivity_ai_auto_on_subtitle)
                        SensitivityControlMode.MANUAL ->
                            stringResource(R.string.wake_sensitivity_ai_auto_off_subtitle)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = config.aiAutoEnabled,
                onCheckedChange = onToggleAiAuto,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .semantics { contentDescription = switchContentDesc }
                    .testTag("${tagPrefix}_ai_auto_switch")
            )
        }

        // 2. AI Calibration Status / Reasoning / Offline-Held Banner
        val showStatusBanner = config.aiAutoEnabled ||
            config.tuningStatus != AiTuningStatus.IDLE ||
            config.lastReasoningSummary.isNotBlank() ||
            config.lastFailureMessage != null
        AnimatedVisibility(
            visible = showStatusBanner,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            val isHeldWarning = config.tuningStatus == AiTuningStatus.OFFLINE_HELD ||
                config.tuningStatus == AiTuningStatus.ERROR_HELD
            val bannerContainer = when {
                isHeldWarning -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f)
                config.tuningStatus == AiTuningStatus.AI_APPLIED -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
            }
            val bannerContent = when {
                isHeldWarning -> MaterialTheme.colorScheme.onTertiaryContainer
                config.tuningStatus == AiTuningStatus.AI_APPLIED -> MaterialTheme.colorScheme.onPrimaryContainer
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = bannerContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("${tagPrefix}_ai_status_banner")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            when (config.tuningStatus) {
                                AiTuningStatus.TUNING -> {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp
                                    )
                                }
                                AiTuningStatus.OFFLINE_HELD -> {
                                    Icon(
                                        imageVector = Icons.Default.ErrorOutline,
                                        contentDescription = null,
                                        tint = bannerContent,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                AiTuningStatus.ERROR_HELD -> {
                                    Icon(
                                        imageVector = Icons.Default.Warning,
                                        contentDescription = null,
                                        tint = bannerContent,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                else -> {
                                    Icon(
                                        imageVector = Icons.Default.Tune,
                                        contentDescription = null,
                                        tint = bannerContent,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                            Text(
                                text = config.tuningStatus.badgeLabel,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = bannerContent,
                                modifier = Modifier.testTag("${tagPrefix}_ai_status_badge")
                            )
                        }

                        if (config.aiAutoEnabled && config.tuningStatus != AiTuningStatus.TUNING) {
                            TextButton(
                                onClick = onTuneWithAiNow,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("${tagPrefix}_ai_recalibrate_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = stringResource(R.string.wake_sensitivity_recalibrate_button),
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                                )
                            }
                        }
                    }

                    val reasoningLine = config.lastFailureMessage?.takeIf { it.isNotBlank() }
                        ?: config.lastReasoningSummary.takeIf { it.isNotBlank() }
                    if (reasoningLine != null) {
                        Text(
                            text = reasoningLine,
                            style = MaterialTheme.typography.bodySmall,
                            color = bannerContent,
                            modifier = Modifier.testTag("${tagPrefix}_ai_reasoning_text")
                        )
                    }
                }
            }
        }

        // 3. Presets Row (when enabled, e.g., WakeWordSettingsScreen)
        if (presetTagPrefix != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                WakeSensitivityLevel.entries.forEach { preset ->
                    val isSelected = activePreset == preset
                    OutlinedButton(
                        onClick = {
                            if (controlMode == SensitivityControlMode.AI_AUTO_BIAS) {
                                val targetBias = (preset.sensitivityValue - config.lastWorkingCalibratedThreshold)
                                    .coerceIn(
                                        WakeSensitivityAiTuner.MIN_BIAS_OFFSET,
                                        WakeSensitivityAiTuner.MAX_BIAS_OFFSET
                                    )
                                localSliderPosition = targetBias
                                onSliderValueChange(targetBias)
                            } else {
                                localSliderPosition = preset.sensitivityValue.coerceIn(
                                    WakeSensitivityAiTuner.MIN_SENSITIVITY,
                                    WakeSensitivityAiTuner.MAX_SENSITIVITY
                                )
                                onSelectPreset(preset)
                            }
                        },
                        colors = if (isSelected) {
                            ButtonDefaults.outlinedButtonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        } else {
                            ButtonDefaults.outlinedButtonColors()
                        },
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("$presetTagPrefix${preset.name.lowercase(Locale.US)}")
                    ) {
                        Text(
                            text = "${preset.label} (${(preset.sensitivityValue * 100).roundToInt()}%)",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // 4. Mode Readout & Equation Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = sliderTitle,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = when (controlMode) {
                        SensitivityControlMode.DEVELOPER_OVERRIDE -> MaterialTheme.colorScheme.secondaryContainer
                        SensitivityControlMode.AI_AUTO_BIAS -> MaterialTheme.colorScheme.primaryContainer
                        SensitivityControlMode.MANUAL -> MaterialTheme.colorScheme.surfaceVariant
                    },
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .semantics(mergeDescendants = true) {}
                        .testTag("${tagPrefix}_mode_badge")
                ) {
                    Text(
                        text = when (controlMode) {
                            SensitivityControlMode.MANUAL -> stringResource(R.string.wake_sensitivity_mode_manual)
                            SensitivityControlMode.AI_AUTO_BIAS -> stringResource(R.string.wake_sensitivity_mode_ai_bias)
                            SensitivityControlMode.DEVELOPER_OVERRIDE -> stringResource(R.string.wake_sensitivity_mode_dev_override)
                        },
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "${(effectiveThreshold * 100f).roundToInt()}% (${activePreset.label})",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("${tagPrefix}_effective_value_text")
            )
        }

        if (controlMode == SensitivityControlMode.AI_AUTO_BIAS) {
            val basePct = (config.lastWorkingCalibratedThreshold * 100f).roundToInt()
            val biasPct = (localSliderPosition * 100f).roundToInt()
            val biasPrefix = if (biasPct >= 0) "+" else ""
            val effPct = (effectiveThreshold * 100f).roundToInt()
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "AI $basePct% $biasPrefix$biasPct% bias = $effPct% effective",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("${tagPrefix}_bias_equation_text")
                )
                if (abs(localSliderPosition) >= 0.005f) {
                    TextButton(
                        onClick = {
                            localSliderPosition = 0f
                            onResetBias()
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("${tagPrefix}_reset_bias_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.wake_sensitivity_reset_bias_button),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }
        }

        // 5. Mode-Aware Sensitivity / Bias Slider
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("${sliderTestTag}_container"),
                contentAlignment = Alignment.Center
            ) {
                Slider(
                    value = localSliderPosition.coerceIn(sliderRange.start, sliderRange.endInclusive),
                    onValueChange = { next ->
                        localSliderPosition = next
                        onSliderValueChange(next)
                    },
                    valueRange = sliderRange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .minimumInteractiveComponentSize()
                        .semantics { contentDescription = sliderTitle }
                        .testTag(sliderTestTag)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (controlMode == SensitivityControlMode.AI_AUTO_BIAS) {
                        stringResource(R.string.wake_sensitivity_balance_responsive_bias)
                    } else {
                        stringResource(R.string.wake_sensitivity_balance_responsive_manual)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = if (controlMode == SensitivityControlMode.AI_AUTO_BIAS) {
                        stringResource(R.string.wake_sensitivity_balance_strict_bias)
                    } else {
                        stringResource(R.string.wake_sensitivity_balance_strict_manual)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Text(
            text = activePreset.description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        OutlinedButton(
            onClick = {
                if (onLaunchCalibrationWizard != null) {
                    onLaunchCalibrationWizard()
                } else {
                    SensitivityCalibrationWizardEngine.openWizard(context)
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .minimumInteractiveComponentSize()
                .testTag("${tagPrefix}_run_calibration_wizard_button")
        ) {
            Icon(
                imageVector = Icons.Default.Tune,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.sensitivity_wizard_retrigger_button),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
            )
        }
    }
}
