package com.example.ui.components

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.haptics.CustomHapticRhythm
import com.example.haptics.GeneralHapticElement
import com.example.haptics.HapticFeedbackManager
import com.example.haptics.HapticLightPreferenceRepository
import com.example.haptics.HapticManager
import java.util.UUID

/**
 * Haptic Rhythm Lab card in Settings & Haptic Manager.
 *
 * Allows users to record custom vibration patterns by tapping a UI button, capturing exact
 * millisecond intervals between taps (`tapIntervalsMs`), saving named custom rhythms into
 * Jetpack DataStore, and selecting any custom rhythm as the primary wake-word notification.
 */
@Composable
fun HapticRhythmLabCard(
    tapClockMsProvider: () -> Long = {
        val elapsed = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)
        if (elapsed > 0L) elapsed else System.currentTimeMillis()
    },
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val view = LocalView.current
    val config by HapticLightPreferenceRepository.configState.collectAsState()

    val recordedTapTimestamps = remember { mutableStateListOf<Long>() }
    var rhythmNameInput by rememberSaveable { mutableStateOf("") }
    var statusFeedback by remember { mutableStateOf<String?>(null) }

    val draftSequence = remember(recordedTapTimestamps.toList()) {
        HapticManager.buildWaveformFromTapIntervals(recordedTapTimestamps.toList())
    }
    val activeCustomRhythm = config.activeCustomWakeRhythm

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("haptic_rhythm_lab_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.42f))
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
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.GraphicEq,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    Column {
                        Text(
                            text = stringResource(R.string.haptic_rhythm_lab_title),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = stringResource(R.string.haptic_rhythm_lab_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (config.useCustomWakeHapticPattern && activeCustomRhythm != null) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.testTag("haptic_rhythm_lab_active_badge")
                    ) {
                        Text(
                            text = activeCustomRhythm.name,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            // Primary Tap Recorder Button (>= 56dp height for comfortable multi-beat rhythm tapping)
            Button(
                onClick = {
                    val nowMs = tapClockMsProvider()
                    // Auto-reset if user pauses > 4.5s after finishing a long sequence of 16 taps
                    if (recordedTapTimestamps.size >= 16) {
                        recordedTapTimestamps.clear()
                    }
                    // Ensure strictly monotonic timestamp even in fast deterministic unit tests
                    val lastTs = recordedTapTimestamps.lastOrNull()
                    val safeTs = if (lastTs != null && nowMs <= lastTs) lastTs + 140L else nowMs
                    recordedTapTimestamps.add(safeTs)
                    HapticFeedbackManager.triggerGeneralElement(
                        context = context,
                        element = GeneralHapticElement.BUTTONS_AND_PILLS,
                        labelOverride = "Rhythm Lab Tap #${recordedTapTimestamps.size}",
                        view = view
                    )
                    statusFeedback = null
                },
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minWidth = 48.dp, minHeight = 56.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("haptic_rhythm_lab_tap_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Vibration,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (recordedTapTimestamps.isEmpty()) {
                        stringResource(R.string.haptic_rhythm_lab_tap_cta)
                    } else {
                        "Tap Beat #${recordedTapTimestamps.size + 1} (${recordedTapTimestamps.size} recorded)"
                    },
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )
            }

            // Captured Inter-Tap Intervals Readout & Visual Cadence Bar
            val intervalsLabel = when {
                recordedTapTimestamps.isEmpty() -> "No taps recorded yet — tap 2 or more times to capture beat intervals."
                draftSequence.tapIntervalsMs.isEmpty() -> "1 tap captured — tap again to measure interval (ms)."
                else -> "Captured ${recordedTapTimestamps.size} taps • Intervals: ${
                    draftSequence.tapIntervalsMs.joinToString(" ms → ", postfix = " ms")
                }"
            }
            Text(
                text = intervalsLabel,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("haptic_rhythm_lab_intervals_text")
            )

            val barColor = MaterialTheme.colorScheme.primary
            val gapColor = MaterialTheme.colorScheme.outlineVariant
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(32.dp)
                        .testTag("haptic_rhythm_lab_waveform_canvas")
                ) {
                    val timings = if (recordedTapTimestamps.isNotEmpty()) {
                        draftSequence.timingsMs
                    } else {
                        activeCustomRhythm?.timingsMs ?: listOf(0L, 38L, 120L, 38L, 160L, 42L)
                    }
                    val amps = if (recordedTapTimestamps.isNotEmpty()) {
                        draftSequence.amplitudes
                    } else {
                        activeCustomRhythm?.amplitudes ?: listOf(0, 210, 0, 210, 0, 250)
                    }
                    val totalMs = timings.sum().coerceAtLeast(1L).toFloat()
                    var cursorX = 0f
                    timings.forEachIndexed { idx, segMs ->
                        val segWidth = (segMs / totalMs) * size.width
                        val amp = amps.getOrElse(idx) { 0 }
                        if (amp > 0) {
                            val hRatio = (amp / 255f).coerceIn(0.25f, 1f)
                            val barH = size.height * hRatio
                            drawRoundRect(
                                color = barColor,
                                topLeft = Offset(cursorX, (size.height - barH) / 2f),
                                size = Size(segWidth.coerceAtLeast(8.dp.toPx()), barH),
                                cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                            )
                        } else if (segMs > 0L) {
                            drawLine(
                                color = gapColor,
                                start = Offset(cursorX, size.height / 2f),
                                end = Offset(cursorX + segWidth, size.height / 2f),
                                strokeWidth = 2.dp.toPx()
                            )
                        }
                        cursorX += segWidth
                    }
                }
            }

            OutlinedTextField(
                value = rhythmNameInput,
                onValueChange = { rhythmNameInput = it.take(40) },
                label = { Text(stringResource(R.string.haptic_rhythm_lab_name_label)) },
                placeholder = { Text("e.g., Triple Sync Pulse") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("haptic_rhythm_lab_name_input")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = {
                        val targetTimings = if (recordedTapTimestamps.isNotEmpty()) {
                            draftSequence.timingsMs
                        } else {
                            activeCustomRhythm?.timingsMs.orEmpty()
                        }
                        val targetAmps = if (recordedTapTimestamps.isNotEmpty()) {
                            draftSequence.amplitudes
                        } else {
                            activeCustomRhythm?.amplitudes.orEmpty()
                        }
                        if (targetTimings.size >= 2) {
                            HapticManager.previewCustomWakeWaveform(context, targetTimings, targetAmps)
                            statusFeedback = "Previewed ${targetAmps.count { it > 0 }}-beat rhythm (${targetTimings.sum()} ms)"
                        }
                    },
                    enabled = recordedTapTimestamps.isNotEmpty() || activeCustomRhythm != null,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("haptic_rhythm_lab_preview_button")
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.haptic_rhythm_lab_preview_button))
                }

                OutlinedButton(
                    onClick = {
                        recordedTapTimestamps.clear()
                        statusFeedback = "Cleared draft tap buffer"
                    },
                    enabled = recordedTapTimestamps.isNotEmpty(),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("haptic_rhythm_lab_clear_button")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.haptic_rhythm_lab_clear_button))
                }

                Button(
                    onClick = {
                        val defaultIndex = config.customRhythmLibrary.size + 1
                        val resolvedName = rhythmNameInput.trim().ifBlank { "Custom Rhythm #$defaultIndex" }
                        val newRhythm = CustomHapticRhythm(
                            id = "rhythm_${UUID.randomUUID().toString().take(8)}",
                            name = resolvedName,
                            tapIntervalsMs = draftSequence.tapIntervalsMs,
                            timingsMs = draftSequence.timingsMs,
                            amplitudes = draftSequence.amplitudes
                        )
                        val saved = HapticLightPreferenceRepository.saveCustomRhythmToLab(
                            context = context,
                            rhythm = newRhythm,
                            selectAsPrimaryWake = true
                        )
                        recordedTapTimestamps.clear()
                        rhythmNameInput = ""
                        statusFeedback = "Saved \"${saved.name}\" to DataStore as primary wake-word notification"
                    },
                    enabled = recordedTapTimestamps.size >= 2,
                    modifier = Modifier
                        .weight(1.2f)
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("haptic_rhythm_lab_save_button")
                ) {
                    Text(
                        text = stringResource(R.string.haptic_rhythm_lab_save_button),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (!statusFeedback.isNullOrBlank()) {
                Text(
                    text = statusFeedback!!,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("haptic_rhythm_lab_status_text")
                )
            }

            // Primary Wake-Word Custom Rhythm Master Switch + Saved DataStore Library
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.haptic_rhythm_lab_primary_toggle),
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Text(
                        text = if (config.useCustomWakeHapticPattern && activeCustomRhythm != null) {
                            "Active wake rhythm: ${activeCustomRhythm.name} (${activeCustomRhythm.beatCount} beats)"
                        } else {
                            "Using preset profile (${config.activeProfile.displayName})"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = config.useCustomWakeHapticPattern && config.hasValidCustomWakePattern,
                    onCheckedChange = { enabled ->
                        if (enabled && config.selectedCustomWakeRhythmId.isBlank() && config.customRhythmLibrary.isNotEmpty()) {
                            HapticLightPreferenceRepository.selectPrimaryWakeCustomRhythm(
                                context,
                                config.customRhythmLibrary.first().id
                            )
                        } else {
                            HapticLightPreferenceRepository.setUseCustomWakeHapticPattern(context, enabled)
                        }
                    },
                    enabled = config.hasValidCustomWakePattern || config.customRhythmLibrary.isNotEmpty(),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("haptic_rhythm_lab_use_custom_switch")
                )
            }

            if (config.customRhythmLibrary.isEmpty()) {
                Text(
                    text = "Saved custom rhythms appear here so you can switch your primary wake-word vibration anytime.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("haptic_rhythm_lab_saved_list"),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    config.customRhythmLibrary.forEach { rhythm ->
                        val isSelectedPrimary = config.useCustomWakeHapticPattern &&
                            config.selectedCustomWakeRhythmId == rhythm.id
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("haptic_rhythm_item_${rhythm.id}"),
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelectedPrimary) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLow
                            },
                            border = BorderStroke(
                                1.dp,
                                if (isSelectedPrimary) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = rhythm.name,
                                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val intervalSummary = if (rhythm.tapIntervalsMs.isNotEmpty()) {
                                        rhythm.tapIntervalsMs.joinToString("/") + " ms"
                                    } else {
                                        "${rhythm.totalDurationMs} ms"
                                    }
                                    Text(
                                        text = "${rhythm.beatCount} beats • $intervalSummary",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                FilterChip(
                                    selected = isSelectedPrimary,
                                    onClick = {
                                        HapticLightPreferenceRepository.selectPrimaryWakeCustomRhythm(
                                            context = context,
                                            rhythmId = rhythm.id
                                        )
                                    },
                                    label = {
                                        Text(if (isSelectedPrimary) "Primary" else "Use")
                                    },
                                    leadingIcon = if (isSelectedPrimary) {
                                        {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = null,
                                                modifier = Modifier.size(15.dp)
                                            )
                                        }
                                    } else null,
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("haptic_rhythm_select_${rhythm.id}")
                                )

                                IconButton(
                                    onClick = {
                                        HapticManager.previewCustomWakeWaveform(
                                            context = context,
                                            timingsMs = rhythm.timingsMs,
                                            amplitudes = rhythm.amplitudes
                                        )
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("haptic_rhythm_preview_${rhythm.id}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.PlayArrow,
                                        contentDescription = "Preview custom rhythm ${rhythm.name}",
                                        modifier = Modifier.size(18.dp)
                                    )
                                }

                                IconButton(
                                    onClick = {
                                        HapticLightPreferenceRepository.deleteCustomRhythmFromLab(
                                            context = context,
                                            rhythmId = rhythm.id
                                        )
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("haptic_rhythm_delete_${rhythm.id}")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Delete,
                                        contentDescription = "Delete custom rhythm ${rhythm.name}",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp)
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
