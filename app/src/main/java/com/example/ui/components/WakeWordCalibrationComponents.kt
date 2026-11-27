package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.voice.AmbientNoiseClassification
import com.example.voice.AmbientNoiseProfile
import com.example.voice.CalibrationRecommendation
import com.example.voice.ClipCalibrationResult
import com.example.voice.InterferenceLevel
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Step 1 card for capturing and inspecting the 3-second quiet ambient noise baseline.
 */
@Composable
fun CalibrationBaselineCard(
    baseline: AmbientNoiseProfile?,
    isCapturingBaseline: Boolean,
    captureProgress: Float,
    liveRmsDb: Float,
    isAnyRecordingActive: Boolean,
    onMeasureBaseline: () -> Unit,
    modifier: Modifier = Modifier
) {
    val badgeColor = when (baseline?.classification) {
        AmbientNoiseClassification.QUIET -> MaterialTheme.colorScheme.primary
        AmbientNoiseClassification.MODERATE -> MaterialTheme.colorScheme.tertiary
        AmbientNoiseClassification.INTERFERING -> MaterialTheme.colorScheme.error
        null -> MaterialTheme.colorScheme.outline
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("calibration_step1_baseline_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        ),
        border = BorderStroke(
            1.dp,
            if (baseline?.isInterfering == true) {
                MaterialTheme.colorScheme.error.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
            }
        )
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
                        imageVector = Icons.Default.GraphicEq,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.wake_calibration_step1_title),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                }
                if (baseline != null) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = badgeColor.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.45f))
                    ) {
                        Text(
                            text = baseline.classification.displayLabel,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = badgeColor,
                            modifier = Modifier
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                                .testTag("calibration_baseline_classification_badge")
                        )
                    }
                }
            }

            Text(
                text = stringResource(R.string.wake_calibration_step1_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (isCapturingBaseline) {
                VoiceWaveformVisualizer(
                    isListening = true,
                    audioRmsDb = liveRmsDb,
                    modifier = Modifier.fillMaxWidth()
                )
                LinearProgressIndicator(
                    progress = { captureProgress.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .testTag("calibration_baseline_progress_bar")
                )
            }

            if (baseline != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = String.format(
                                Locale.US,
                                "Mean Noise Floor: %.1f dB  •  Peak: %.1f dB  •  ZCR: %d%%",
                                baseline.meanNoiseDb,
                                baseline.peakNoiseDb,
                                (baseline.noiseZcr * 100f).roundToInt()
                            ),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = badgeColor,
                            modifier = Modifier.testTag("calibration_baseline_metrics_text")
                        )
                        Text(
                            text = baseline.diagnosticHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Button(
                onClick = onMeasureBaseline,
                enabled = isCapturingBaseline || !isAnyRecordingActive,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("calibration_measure_baseline_button")
            ) {
                Icon(
                    imageVector = if (isCapturingBaseline) Icons.Default.Stop else Icons.Default.Mic,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isCapturingBaseline) {
                        stringResource(R.string.wake_calibration_measuring)
                    } else if (baseline != null) {
                        "Re-Measure Room Noise (3s)"
                    } else {
                        stringResource(R.string.wake_calibration_measure_baseline)
                    }
                )
            }
        }
    }
}

/**
 * Individual clip recording & confidence slot card used in Step 2 (3 wake-word clips).
 */
@Composable
fun CalibrationClipSlotCard(
    slotIndex: Int,
    phrase: String,
    result: ClipCalibrationResult?,
    isRecordingThisSlot: Boolean,
    isPlayingThisSlot: Boolean,
    baselineMeasured: Boolean,
    isAnyOtherRecordingActive: Boolean,
    onRecordOrStop: () -> Unit,
    onTogglePlayback: () -> Unit,
    modifier: Modifier = Modifier
) {
    val confidencePct = ((result?.clipConfidence ?: 0f) * 100f).roundToInt()
    val statusColor = when {
        result == null -> MaterialTheme.colorScheme.onSurfaceVariant
        result.isNoiseInterfering || result.clippingDetected -> MaterialTheme.colorScheme.error
        result.clipConfidence >= 0.78f -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.tertiary
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = 1.dp,
            color = if (isRecordingThisSlot) {
                MaterialTheme.colorScheme.primary
            } else if (result != null) {
                statusColor.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
            }
        ),
        modifier = modifier
            .fillMaxWidth()
            .testTag("calibration_clip_slot_$slotIndex")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Clip ${slotIndex + 1} of 3 · \"$phrase\"",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = when {
                            isRecordingThisSlot -> "Speak \"$phrase\" clearly now… (tap Stop when done)"
                            result != null -> String.format(
                                Locale.US,
                                "Confidence %d%% • SNR +%.1f dB • %dms • %s",
                                confidencePct,
                                result.snrDb,
                                result.durationMs,
                                result.statusLabel
                            )
                            baselineMeasured -> "Ready to record wake phrase"
                            else -> "Complete Step 1 noise baseline first"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                        modifier = Modifier.testTag("calibration_clip_status_$slotIndex")
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (result != null && result.wavFilePath.isNotBlank() && !isRecordingThisSlot) {
                        IconButton(
                            onClick = onTogglePlayback,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("calibration_clip_play_button_$slotIndex")
                        ) {
                            Icon(
                                imageVector = if (isPlayingThisSlot) Icons.Default.Stop else Icons.Default.PlayArrow,
                                contentDescription = if (isPlayingThisSlot) "Stop clip playback" else "Play recorded clip",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    FilledTonalButton(
                        onClick = onRecordOrStop,
                        enabled = baselineMeasured && !isAnyOtherRecordingActive,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("calibration_clip_record_button_$slotIndex")
                    ) {
                        Icon(
                            imageVector = when {
                                isRecordingThisSlot -> Icons.Default.Stop
                                result != null -> Icons.Default.Refresh
                                else -> Icons.Default.Mic
                            },
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = when {
                                isRecordingThisSlot -> "Stop"
                                result != null -> "Retake"
                                else -> "Record"
                            },
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }
        }
    }
}

/**
 * Summary verdict card presenting an animated arc confidence gauge, ambient interference
 * verdict banner, current vs. recommended threshold comparison, and one-tap Apply CTA.
 */
@Composable
fun CalibrationSummaryCard(
    recommendation: CalibrationRecommendation,
    currentSensitivity: Float,
    currentAmbientOffsetDb: Float,
    isApplied: Boolean,
    onApplyRecommendation: () -> Unit,
    modifier: Modifier = Modifier
) {
    val verdictColor = when (recommendation.interferenceLevel) {
        InterferenceLevel.NONE -> MaterialTheme.colorScheme.primary
        InterferenceLevel.MODERATE -> MaterialTheme.colorScheme.tertiary
        InterferenceLevel.SEVERE -> MaterialTheme.colorScheme.error
    }
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val confidencePct = (recommendation.overallConfidence * 100f).roundToInt()

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("calibration_summary_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.24f)
        ),
        border = BorderStroke(1.dp, verdictColor.copy(alpha = 0.50f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier.size(84.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Canvas(modifier = Modifier.size(84.dp)) {
                        val strokePx = 9.dp.toPx()
                        val inset = strokePx / 2f
                        val arcSize = Size(size.width - strokePx, size.height - strokePx)
                        drawArc(
                            color = trackColor,
                            startAngle = -90f,
                            sweepAngle = 360f,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = strokePx, cap = StrokeCap.Round)
                        )
                        drawArc(
                            color = verdictColor,
                            startAngle = -90f,
                            sweepAngle = 360f * recommendation.overallConfidence.coerceIn(0f, 1f),
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = strokePx, cap = StrokeCap.Round)
                        )
                    }
                    Text(
                        text = "$confidencePct%",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                        color = verdictColor,
                        modifier = Modifier.testTag("calibration_overall_confidence_text")
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Confidence Score · \"${recommendation.phrase}\"",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = String.format(
                            Locale.US,
                            "Average SNR: +%.1f dB · %s",
                            recommendation.averageSnrDb,
                            recommendation.interferenceLevel.displayLabel
                        ),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = verdictColor
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = verdictColor.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, verdictColor.copy(alpha = 0.35f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("calibration_interference_verdict_banner")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = if (recommendation.isNoiseInterfering) {
                            Icons.Default.Warning
                        } else {
                            Icons.Default.CheckCircle
                        },
                        contentDescription = null,
                        tint = verdictColor
                    )
                    Text(
                        text = recommendation.interferenceSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Sensitivity Threshold",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "${(currentSensitivity * 100).roundToInt()}% → ${(recommendation.recommendedSensitivity * 100).roundToInt()}%",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Ambient Noise Offset",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "+${currentAmbientOffsetDb.roundToInt()} dB → +${recommendation.recommendedAmbientOffsetDb.roundToInt()} dB",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            }

            Text(
                text = "Recommended Environment Preset: ${recommendation.recommendedEnvironmentPreset.displayLabel}",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (isApplied) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("calibration_applied_confirmation_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            text = stringResource(R.string.wake_calibration_applied_badge),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            } else {
                Button(
                    onClick = onApplyRecommendation,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("calibration_apply_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.wake_calibration_apply_button))
                }
            }
        }
    }
}
