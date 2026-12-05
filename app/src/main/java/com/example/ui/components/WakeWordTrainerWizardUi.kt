package com.example.ui.components

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.R
import com.example.ui.theme.LocalGemiExtendedColors
import com.example.voice.TrainerTakeSlotState
import com.example.voice.WakeWordCalibrationEngine
import com.example.voice.WakeWordTrainerCoordinator
import com.example.voice.WakeWordTrainerState
import com.example.voice.WakeWordTrainerStep
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Adds a high-contrast 2.dp focus ring for D-pad / keyboard navigation (Anbernic RG353V)
 * without altering touch layout geometry.
 */
private fun Modifier.trainerDpadFocusBorder(
    shape: RoundedCornerShape = RoundedCornerShape(14.dp)
): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val borderColor = if (focused) MaterialTheme.colorScheme.primary else Color.Transparent
    this
        .onFocusChanged { focused = it.isFocused || it.hasFocus }
        .border(width = 2.dp, color = borderColor, shape = shape)
}

/**
 * Lifecycle-aware host mounted at the root Activity layer so any add/edit wake-word flow
 * can open the 3-Take Wake-Word Trainer wizard seamlessly with full cleanup on ON_PAUSE/ON_STOP.
 */
@Composable
fun WakeWordTrainerWizardDialogHost(
    state: WakeWordTrainerState,
    onApplyComplete: (() -> Unit)? = null
) {
    if (!state.isOpen) return

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        WakeWordTrainerCoordinator.onMicPermissionResult(context, granted)
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                WakeWordTrainerCoordinator.onLifecyclePauseOrStop(context, reason = event.name)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    WakeWordTrainerWizardDialog(
        state = state,
        onRequestMicPermission = {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        },
        onStartBaselineCheck = {
            WakeWordTrainerCoordinator.startQuietBaselineCapture(context)
        },
        onSkipBaselineToTakes = {
            WakeWordTrainerCoordinator.skipBaselineToTakes(context)
        },
        onStartTake = { slotIdx ->
            WakeWordTrainerCoordinator.startTakeCapture(context, slotIdx)
        },
        onStopTake = {
            WakeWordTrainerCoordinator.stopTakeCapture(context)
        },
        onPlayTakePreview = { slotIdx ->
            WakeWordTrainerCoordinator.playTakePreview(context, slotIdx)
        },
        onRetakeSlot = { slotIdx ->
            WakeWordTrainerCoordinator.selectSlotForRetake(slotIdx)
            WakeWordTrainerCoordinator.startTakeCapture(context, slotIdx)
        },
        onSelectTakeSlot = { slotIdx ->
            WakeWordTrainerCoordinator.selectSlotForRetake(slotIdx)
        },
        onApplyAndFinish = {
            WakeWordTrainerCoordinator.applyAndCommitCalibration(context) {
                onApplyComplete?.invoke()
            }
        },
        onSkipAndClose = {
            WakeWordTrainerCoordinator.skipOrCancelTrainer(context)
        }
    )
}

/**
 * Adaptive Material 3 Wake-Word Trainer Wizard supporting:
 * - Compact handheld phones (Samsung Galaxy Note 20 5G, ~412dp portrait)
 * - Compact 4:3 handhelds with D-pad navigation (Anbernic RG353V, ~640x480dp)
 * - Medium/Expanded tablets (Lenovo IdeaTab Gen 2, Amazon Fire HD 10 11th Gen, >=600dp)
 */
@Composable
fun WakeWordTrainerWizardDialog(
    state: WakeWordTrainerState,
    onRequestMicPermission: () -> Unit,
    onStartBaselineCheck: () -> Unit,
    onSkipBaselineToTakes: () -> Unit,
    onStartTake: (Int) -> Unit,
    onStopTake: () -> Unit,
    onPlayTakePreview: (Int) -> Unit,
    onRetakeSlot: (Int) -> Unit,
    onSelectTakeSlot: (Int) -> Unit,
    onApplyAndFinish: () -> Unit,
    onSkipAndClose: () -> Unit
) {
    if (!state.isOpen) return

    val extendedColors = LocalGemiExtendedColors.current

    Dialog(
        onDismissRequest = onSkipAndClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            val isWideStudio = maxWidth >= 600.dp
            val isCompactViewport = maxHeight < 540.dp

            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp,
                border = BorderStroke(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = if (isWideStudio) 760.dp else 540.dp)
                    .testTag("wake_trainer_dialog")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(if (isCompactViewport) 14.dp else 20.dp),
                    verticalArrangement = Arrangement.spacedBy(if (isCompactViewport) 10.dp else 14.dp)
                ) {
                    // Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Hearing,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Column {
                                Text(
                                    text = stringResource(R.string.wake_trainer_title),
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = stringResource(R.string.wake_trainer_subtitle_format, state.phrase),
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = extendedColors.wakeWordHighlight,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (!state.chatTitle.isNullOrBlank()) {
                                    Text(
                                        text = "Linked chat: ${state.chatTitle}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        IconButton(
                            onClick = onSkipAndClose,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .trainerDpadFocusBorder(RoundedCornerShape(24.dp))
                                .testTag("trainer_close_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.wake_trainer_close_cd)
                            )
                        }
                    }

                    // 3-Take Progress Strip
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        state.slots.forEach { slot ->
                            val isActive = state.step == WakeWordTrainerStep.TAKE_CAPTURE &&
                                state.activeTakeIndex == slot.slotIndex
                            val bg by animateColorAsState(
                                targetValue = when {
                                    slot.hasQualityFailure -> MaterialTheme.colorScheme.errorContainer
                                    slot.isOutlier -> MaterialTheme.colorScheme.tertiaryContainer
                                    slot.isRecorded -> MaterialTheme.colorScheme.primaryContainer
                                    isActive -> MaterialTheme.colorScheme.secondaryContainer
                                    else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                                },
                                animationSpec = tween(220),
                                label = "stepPillBg"
                            )
                            Surface(
                                onClick = {
                                    if (!state.isCapturing && state.step != WakeWordTrainerStep.QUIET_BASELINE) {
                                        onSelectTakeSlot(slot.slotIndex)
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                color = bg,
                                border = BorderStroke(
                                    width = if (isActive) 2.dp else 1.dp,
                                    color = if (isActive) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                                    }
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .trainerDpadFocusBorder(RoundedCornerShape(12.dp))
                                    .testTag("trainer_step_pill_${slot.slotIndex}")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = when {
                                            slot.hasQualityFailure || slot.isOutlier -> Icons.Default.Warning
                                            slot.isRecorded -> Icons.Default.CheckCircle
                                            else -> Icons.Default.Mic
                                        },
                                        contentDescription = null,
                                        tint = when {
                                            slot.hasQualityFailure -> MaterialTheme.colorScheme.error
                                            slot.isOutlier -> MaterialTheme.colorScheme.tertiary
                                            slot.isRecorded -> MaterialTheme.colorScheme.primary
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Take ${slot.slotIndex + 1}",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }

                    // Body: Adaptive single-column or two-pane studio split
                    if (isWideStudio) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Column(
                                modifier = Modifier.weight(1.05f),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                TrainerCaptureConsoleCard(
                                    state = state,
                                    isCompactViewport = isCompactViewport,
                                    onRequestMicPermission = onRequestMicPermission,
                                    onStartBaselineCheck = onStartBaselineCheck,
                                    onSkipBaselineToTakes = onSkipBaselineToTakes,
                                    onStartTake = onStartTake,
                                    onStopTake = onStopTake
                                )
                                TrainerStatusAndWarningsSection(state = state)
                            }
                            Column(
                                modifier = Modifier.weight(0.95f),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                TrainerTakesListAndResults(
                                    state = state,
                                    onPlayTakePreview = onPlayTakePreview,
                                    onRetakeSlot = onRetakeSlot
                                )
                            }
                        }
                    } else {
                        TrainerCaptureConsoleCard(
                            state = state,
                            isCompactViewport = isCompactViewport,
                            onRequestMicPermission = onRequestMicPermission,
                            onStartBaselineCheck = onStartBaselineCheck,
                            onSkipBaselineToTakes = onSkipBaselineToTakes,
                            onStartTake = onStartTake,
                            onStopTake = onStopTake
                        )
                        TrainerStatusAndWarningsSection(state = state)
                        TrainerTakesListAndResults(
                            state = state,
                            onPlayTakePreview = onPlayTakePreview,
                            onRetakeSlot = onRetakeSlot
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    // Footer: Skip + Apply & Finish
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            onClick = onSkipAndClose,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .trainerDpadFocusBorder(RoundedCornerShape(12.dp))
                                .testTag("trainer_skip_button")
                        ) {
                            Text(
                                text = stringResource(R.string.wake_trainer_skip_button),
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        Button(
                            onClick = onApplyAndFinish,
                            enabled = state.canApplyCalibration,
                            modifier = Modifier
                                .defaultMinSize(minWidth = 148.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .trainerDpadFocusBorder(RoundedCornerShape(12.dp))
                                .testTag("trainer_apply_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.wake_trainer_apply_button),
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrainerCaptureConsoleCard(
    state: WakeWordTrainerState,
    isCompactViewport: Boolean,
    onRequestMicPermission: () -> Unit,
    onStartBaselineCheck: () -> Unit,
    onSkipBaselineToTakes: () -> Unit,
    onStartTake: (Int) -> Unit,
    onStopTake: () -> Unit
) {
    val extendedColors = LocalGemiExtendedColors.current
    val isBaselineStep = state.step == WakeWordTrainerStep.QUIET_BASELINE

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(
            width = 1.dp,
            color = if (state.isCapturing) {
                MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
            } else {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
            }
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(if (isCompactViewport) 12.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = when {
                        state.micPermissionRequired -> "Microphone Access Required"
                        isBaselineStep -> "Step 1 (Optional): 2s Room Noise Check"
                        state.hasAllThreeTakes && !state.allTakesFailed && state.outlierSlotIndex == null ->
                            "All 3 Takes Complete"
                        state.hasAllThreeTakes -> "Review & Retake Flagged Slots"
                        else -> "Speak \"${state.phrase}\" • Take ${state.activeTakeIndex + 1} of 3"
                    },
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    modifier = Modifier.weight(1f)
                )

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        text = if (state.isCapturing) {
                            "${state.liveRmsDb.roundToInt()} dB"
                        } else if (state.baselineProfile != null) {
                            "Floor ${state.baselineProfile.meanNoiseDb.roundToInt()} dB"
                        } else {
                            "16 kHz DSP"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            Text(
                text = state.statusMessage.ifBlank {
                    "Record your wake phrase 3 times so Gemi tunes sensitivity & ambient offset cleanly."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Live Waveform Visualizer Canvas
            val barColor = if (state.isCapturing) {
                MaterialTheme.colorScheme.primary
            } else {
                extendedColors.rmsPeakTick.copy(alpha = 0.7f)
            }
            val trackColor = MaterialTheme.colorScheme.surfaceVariant
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isCompactViewport) 38.dp else 48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(trackColor.copy(alpha = 0.55f))
            ) {
                val samples = state.waveformHistory
                val barCount = 28
                val slotWidth = size.width / barCount
                val barW = (slotWidth * 0.58f).coerceAtLeast(3f)
                for (i in 0 until barCount) {
                    val sampleDb = if (i < samples.size) samples[i] else 8f
                    val norm = ((sampleDb - 5f) / 70f).coerceIn(0.10f, 1f)
                    val barH = size.height * norm
                    val left = (i * slotWidth) + ((slotWidth - barW) / 2f)
                    val top = (size.height - barH) / 2f
                    drawRoundRect(
                        color = barColor,
                        topLeft = Offset(left, top),
                        size = Size(barW, barH),
                        cornerRadius = CornerRadius(4f, 4f)
                    )
                }
            }

            if (state.isCapturing) {
                LinearProgressIndicator(
                    progress = { state.captureProgress.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                )
            }

            // Action controls
            if (state.micPermissionRequired) {
                Button(
                    onClick = onRequestMicPermission,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .trainerDpadFocusBorder(RoundedCornerShape(12.dp))
                        .testTag("trainer_grant_mic_button")
                ) {
                    Icon(Icons.Default.Mic, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.wake_trainer_grant_mic_button))
                }
            } else if (isBaselineStep) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onStartBaselineCheck,
                        enabled = !state.isCapturing,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .trainerDpadFocusBorder(RoundedCornerShape(12.dp))
                            .testTag("trainer_measure_baseline_button")
                    ) {
                        Icon(Icons.Default.GraphicEq, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (state.isCapturing) "Sampling…" else stringResource(R.string.wake_trainer_measure_baseline_button),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    OutlinedButton(
                        onClick = onSkipBaselineToTakes,
                        enabled = !state.isCapturing,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 96.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .trainerDpadFocusBorder(RoundedCornerShape(12.dp))
                            .testTag("trainer_skip_baseline_button")
                    ) {
                        Text(stringResource(R.string.wake_trainer_skip_baseline_button))
                    }
                }
            } else if (state.isCapturing) {
                Button(
                    onClick = onStopTake,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .trainerDpadFocusBorder(RoundedCornerShape(12.dp))
                        .testTag("trainer_stop_take_button")
                ) {
                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "${stringResource(R.string.wake_trainer_stop_take_button)} (${
                            String.format(Locale.US, "%.1fs", state.captureElapsedMs / 1000.0)
                        })",
                        fontWeight = FontWeight.Bold
                    )
                }
            } else {
                Button(
                    onClick = { onStartTake(state.activeTakeIndex) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .trainerDpadFocusBorder(RoundedCornerShape(12.dp))
                        .testTag("trainer_record_take_button")
                ) {
                    Icon(Icons.Default.Mic, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.wake_trainer_record_take_format, state.activeTakeIndex + 1),
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun TrainerStatusAndWarningsSection(state: WakeWordTrainerState) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.allTakesFailed) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("trainer_all_failed_warning")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = state.errorMessage
                            ?: "All 3 recordings failed quality checks. Retake flagged takes or tap Skip to keep default sensitivity.",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        } else if (!state.errorMessage.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = state.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        if (!state.outlierWarningMessage.isNullOrBlank() && state.outlierSlotIndex != null) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.tertiaryContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("trainer_outlier_warning_banner")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = state.outlierWarningMessage,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
            }
        }
    }
}

@Composable
private fun TrainerTakesListAndResults(
    state: WakeWordTrainerState,
    onPlayTakePreview: (Int) -> Unit,
    onRetakeSlot: (Int) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        state.slots.forEach { slot ->
            TrainerTakeSlotCard(
                slot = slot,
                isBestClip = state.bestClipIndex == slot.slotIndex,
                isPlaying = state.currentlyPlayingSlot == slot.slotIndex,
                isCapturingAny = state.isCapturing,
                onPlayToggle = { onPlayTakePreview(slot.slotIndex) },
                onRetake = { onRetakeSlot(slot.slotIndex) }
            )
        }

        val rec = state.recommendation
        if (rec != null && state.hasAllThreeTakes) {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (state.allTakesFailed) {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                    } else {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    }
                ),
                border = BorderStroke(
                    width = 1.dp,
                    color = if (state.allTakesFailed) {
                        MaterialTheme.colorScheme.outlineVariant
                    } else {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                    }
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("trainer_recommendation_summary_card")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Tune,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Calibrated Profile",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                            )
                        }
                        Text(
                            text = "${(rec.overallConfidence * 100f).roundToInt()}% Match",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MetricPill(
                            label = "Sensitivity",
                            value = "${(state.previousSensitivity * 100f).roundToInt()}% -> ${(rec.recommendedSensitivity * 100f).roundToInt()}%",
                            modifier = Modifier.weight(1f)
                        )
                        MetricPill(
                            label = "Noise Offset",
                            value = "+${rec.recommendedAmbientOffsetDb.roundToInt()} dB",
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Text(
                        text = rec.interferenceSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun TrainerTakeSlotCard(
    slot: TrainerTakeSlotState,
    isBestClip: Boolean,
    isPlaying: Boolean,
    isCapturingAny: Boolean,
    onPlayToggle: () -> Unit,
    onRetake: () -> Unit
) {
    val clip = slot.clipResult
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = when {
                slot.hasQualityFailure -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
                slot.isOutlier -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.45f)
                isBestClip -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                else -> MaterialTheme.colorScheme.surface
            }
        ),
        border = BorderStroke(
            width = if (slot.hasQualityFailure || slot.isOutlier || isBestClip) 1.5.dp else 1.dp,
            color = when {
                slot.hasQualityFailure -> MaterialTheme.colorScheme.error
                slot.isOutlier -> MaterialTheme.colorScheme.tertiary
                isBestClip -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            }
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("trainer_take_card_${slot.slotIndex}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Take #${slot.slotIndex + 1}",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                    )
                    if (isBestClip && !slot.hasQualityFailure) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("trainer_best_clip_badge_${slot.slotIndex}")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Star,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(11.dp)
                                )
                                Text(
                                    text = stringResource(R.string.wake_trainer_best_clip_label),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                            }
                        }
                    }
                    if (slot.hasQualityFailure) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.testTag("trainer_failed_badge_${slot.slotIndex}")
                        ) {
                            Text(
                                text = stringResource(R.string.wake_trainer_failed_label),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onError,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    } else if (slot.isOutlier) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.testTag("trainer_outlier_badge_${slot.slotIndex}")
                        ) {
                            Text(
                                text = stringResource(R.string.wake_trainer_outlier_label),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onTertiary,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                Text(
                    text = when {
                        !slot.isRecorded || clip == null -> "Not recorded yet"
                        slot.hasQualityFailure -> slot.qualityFailureReason ?: clip.statusLabel
                        else -> "${clip.statusLabel} • +${clip.snrDb.roundToInt()} dB SNR • ${clip.durationMs} ms"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (slot.hasQualityFailure) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (slot.isRecorded) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onPlayToggle,
                        enabled = !isCapturingAny,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .trainerDpadFocusBorder(RoundedCornerShape(24.dp))
                            .testTag("trainer_play_take_${slot.slotIndex}")
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Stop else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying) {
                                stringResource(R.string.wake_trainer_stop_preview_cd, slot.slotIndex + 1)
                            } else {
                                stringResource(R.string.wake_trainer_play_take_cd, slot.slotIndex + 1)
                            },
                            tint = if (isPlaying) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                        )
                    }

                    OutlinedButton(
                        onClick = onRetake,
                        enabled = !isCapturingAny,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 64.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .trainerDpadFocusBorder(RoundedCornerShape(12.dp))
                            .testTag("trainer_retake_take_${slot.slotIndex}")
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.wake_trainer_retake_button),
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricPill(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
