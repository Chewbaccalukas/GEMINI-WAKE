package com.example.ui.components

import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Vibration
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
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.haptics.HapticLightConfig
import com.example.haptics.HapticLightPreferenceRepository
import com.example.haptics.HapticManager
import com.example.haptics.HapticProfilePreset
import com.example.voice.AudioStateMediator
import kotlin.math.roundToInt

/**
 * Unified Haptic Calibration, Event Toggles, Profile Selector, Latency Sync & Custom Tap-and-Hold Rhythm Pad.
 *
 * Consolidates:
 * - DataStore toggles for `Wake Word Detected` vs `System Error` haptics
 * - Device motor capability readout (Samsung Galaxy Note 20 5G `SM-N981U` LRA vs Lenovo IdeaTab Gen 2)
 * - Haptic Profile selector (`Subtle`, `Standard`, `Sharp`, `Extended`)
 * - Voice Activation Haptic Intensity slider (`VibrationEffect` amplitude scaling)
 * - Haptic Latency Calibration offset slider (`-50 ms` .. `+150 ms`) synced via [AudioStateMediator]
 * - Confidence tier previews (`Partial Match` vs `Confirmed Trigger`)
 * - Interactive Tap-and-Hold Custom Rhythm Pad with live tactile preview and save
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HapticCalibrationAndRhythmPadCard(
    includeIntensitySlider: Boolean = true,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val config by HapticLightPreferenceRepository.configState.collectAsState()
    val motorProfile = remember(context) { HapticManager.resolveDeviceMotorProfile(context) }

    val recordedHoldsMs = remember { mutableStateListOf<Long>() }
    val recordedGapsMs = remember { mutableStateListOf<Long>() }
    var isPadPressed by remember { mutableStateOf(false) }
    var lastReleaseElapsedMs by remember { mutableLongStateOf(0L) }

    val draftWaveform = remember(recordedHoldsMs.size, recordedGapsMs.size, config.customWakeTimingsMs) {
        if (recordedHoldsMs.isNotEmpty()) {
            HapticManager.buildCustomWaveformFromTapHolds(
                holdDurationsMs = recordedHoldsMs.toList(),
                gapDurationsMs = recordedGapsMs.toList()
            )
        } else if (config.hasValidCustomWakePattern) {
            config.customWakeTimingsMs to config.customWakeAmplitudes
        } else {
            emptyList<Long>() to emptyList<Int>()
        }
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("haptic_calibration_and_rhythm_pad_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header + Device Motor Capability Badge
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
                    Icon(
                        imageVector = Icons.Default.Vibration,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column {
                        Text(
                            text = "Voice Haptic Calibration & Rhythm Studio",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Motor: ${motorProfile.displayLabel}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("haptic_device_motor_badge")
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Text(
                        text = config.activeProfile.displayName,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

            // 1. Dedicated DataStore Toggles: Wake Word Detected vs System Error
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Wake Word Detected Haptics",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Text(
                        text = "Confidence-tiered pulse (partial tick vs confirmed signature)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = config.wakeWordDetectedHapticEnabled,
                    onCheckedChange = { enabled ->
                        HapticLightPreferenceRepository.setWakeWordDetectedHapticEnabled(context, enabled)
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("haptic_wake_detected_switch")
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "System Error Haptics",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Text(
                        text = "Distinct warning pulse when recognition or mic handoff errors occur",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = config.systemErrorHapticEnabled,
                    onCheckedChange = { enabled ->
                        HapticLightPreferenceRepository.setSystemErrorHapticEnabled(context, enabled)
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("haptic_system_error_switch")
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

            // 2. Haptic Profile Selector (Subtle, Standard, Sharp, Extended)
            Text(
                text = "Haptic Profile Selector",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                HapticProfilePreset.entries.forEach { preset ->
                    FilterChip(
                        selected = config.activeProfile == preset,
                        onClick = {
                            HapticLightPreferenceRepository.selectHapticProfile(context, preset.id)
                            HapticManager.triggerWakeWordConfidenceHaptic(
                                context = context,
                                matchedPhrase = preset.displayName,
                                confidenceScore = 0.95f,
                                threshold = 0.75f
                            )
                        },
                        label = { Text(preset.displayName) },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("haptic_profile_chip_${preset.id}")
                    )
                }
            }
            Text(
                text = config.activeProfile.subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Confidence Tier Differentiation Previews
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = {
                        HapticManager.triggerWakeWordConfidenceHaptic(
                            context = context,
                            matchedPhrase = "Partial Match Demo",
                            confidenceScore = 0.68f,
                            threshold = 0.78f
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("haptic_preview_partial_match_btn")
                ) {
                    Text("Feel Partial Match", style = MaterialTheme.typography.labelMedium)
                }
                FilledTonalButton(
                    onClick = {
                        HapticManager.triggerWakeWordConfidenceHaptic(
                            context = context,
                            matchedPhrase = "Confirmed Trigger Demo",
                            confidenceScore = 0.96f,
                            threshold = 0.78f
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("haptic_preview_confirmed_trigger_btn")
                ) {
                    Text("Feel Confirmed", style = MaterialTheme.typography.labelMedium)
                }
            }

            // 3. Optional Single Synced Voice Activation Haptic Intensity Slider
            if (includeIntensitySlider) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Voice Haptic Intensity (VibrationEffect)",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "${(config.effectiveVibrationIntensity * 100f).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = config.effectiveVibrationIntensity.coerceIn(
                        HapticLightConfig.MIN_SLIDER_VALUE,
                        HapticLightConfig.MAX_SLIDER_VALUE
                    ),
                    onValueChange = { next ->
                        if (!config.vibrationIntensityEnabled) {
                            HapticLightPreferenceRepository.setVibrationIntensityEnabled(context, true)
                        }
                        HapticLightPreferenceRepository.setVibrationIntensity(context, next)
                    },
                    onValueChangeFinished = {
                        HapticManager.triggerWakeWordConfidenceHaptic(
                            context = context,
                            matchedPhrase = "Intensity Preview",
                            confidenceScore = 0.95f,
                            threshold = 0.75f
                        )
                    },
                    valueRange = HapticLightConfig.MIN_SLIDER_VALUE..HapticLightConfig.MAX_SLIDER_VALUE,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .semantics { contentDescription = "Voice Haptic Intensity Slider" }
                        .testTag("haptic_voice_intensity_slider")
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

            // 4. Haptic Latency Calibration (-50 ms .. +150 ms)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Haptic Latency Calibration",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                    )
                }
                val sign = if (config.hapticAudioSyncOffsetMs > 0) "+" else ""
                Text(
                    text = "${sign}${config.hapticAudioSyncOffsetMs} ms",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("haptic_latency_offset_value")
                )
            }
            Text(
                text = "Offsets vibration initiation relative to audio feedback start so LRA/ERM response aligns cleanly under load.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Slider(
                value = config.hapticAudioSyncOffsetMs.toFloat(),
                onValueChange = { raw ->
                    HapticLightPreferenceRepository.setHapticAudioSyncOffsetMs(context, raw.roundToInt())
                },
                valueRange = HapticLightConfig.MIN_AUDIO_SYNC_OFFSET_MS.toFloat()..HapticLightConfig.MAX_AUDIO_SYNC_OFFSET_MS.toFloat(),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .semantics { contentDescription = "Haptic Latency Offset Slider" }
                    .testTag("haptic_latency_offset_slider")
            )
            OutlinedButton(
                onClick = {
                    AudioStateMediator.dispatchSyncedWakeWordHaptic(
                        context = context,
                        matchedPhrase = "Audio+Haptic Sync Test",
                        confidenceScore = 0.96f,
                        threshold = 0.75f
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("haptic_test_sync_offset_button")
            ) {
                Icon(Icons.Default.GraphicEq, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Test Synced Pulse (${config.hapticAudioSyncOffsetMs} ms offset)")
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

            // 5. Interactive Tap-and-Hold Custom Rhythm Pad
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Custom Wake Rhythm Pad",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = if (config.useCustomWakeHapticPattern && config.hasValidCustomWakePattern) {
                            "Custom recorded rhythm active for Wake Word Detected"
                        } else {
                            "Tap & hold pad below to compose a custom vibration signature"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = config.useCustomWakeHapticPattern && config.hasValidCustomWakePattern,
                    onCheckedChange = { enabled ->
                        HapticLightPreferenceRepository.setUseCustomWakeHapticPattern(context, enabled)
                    },
                    enabled = config.hasValidCustomWakePattern,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("haptic_use_custom_wake_pattern_switch")
                )
            }

            val padBg = if (isPadPressed) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHighest
            }
            val padBorder = if (isPadPressed) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(92.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(padBg)
                    .border(1.5.dp, padBorder, RoundedCornerShape(14.dp))
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            val downAt = SystemClock.elapsedRealtime()
                            isPadPressed = true
                            if (recordedHoldsMs.isNotEmpty() && lastReleaseElapsedMs > 0L) {
                                val gap = (downAt - lastReleaseElapsedMs).coerceIn(20L, 750L)
                                recordedGapsMs.add(gap)
                            }
                            HapticManager.previewCustomWakeWaveform(
                                context = context,
                                timingsMs = listOf(0L, 28L),
                                amplitudes = listOf(0, 180)
                            )
                            waitForUpOrCancellation()
                            val upAt = SystemClock.elapsedRealtime()
                            isPadPressed = false
                            lastReleaseElapsedMs = upAt
                            val holdDuration = (upAt - downAt).coerceIn(22L, 620L)
                            if (recordedHoldsMs.size >= 8) {
                                recordedHoldsMs.clear()
                                recordedGapsMs.clear()
                            }
                            recordedHoldsMs.add(holdDuration)
                        }
                    }
                    .semantics { contentDescription = "Tap and hold custom haptic rhythm pad" }
                    .testTag("custom_haptic_rhythm_pad"),
                contentAlignment = Alignment.Center
            ) {
                val (timingsPreview, ampsPreview) = draftWaveform
                if (ampsPreview.isNotEmpty()) {
                    val barColor = MaterialTheme.colorScheme.primary
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp, vertical = 14.dp)
                    ) {
                        val activePulses = timingsPreview.indices.filter { it % 2 == 1 }
                        if (activePulses.isNotEmpty()) {
                            val slotWidth = size.width / activePulses.size.coerceAtLeast(1)
                            activePulses.forEachIndexed { idx, pulseIdx ->
                                val durNorm = (timingsPreview[pulseIdx].toFloat() / 500f).coerceIn(0.2f, 1f)
                                val ampNorm = (ampsPreview[pulseIdx].toFloat() / 255f).coerceIn(0.25f, 1f)
                                val barW = (slotWidth * 0.65f * durNorm).coerceAtLeast(10.dp.toPx())
                                val barH = size.height * ampNorm
                                drawRoundRect(
                                    color = barColor,
                                    topLeft = Offset(
                                        x = idx * slotWidth + (slotWidth - barW) / 2f,
                                        y = size.height - barH
                                    ),
                                    size = Size(barW, barH),
                                    cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
                                )
                            }
                        }
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Vibration,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = if (recordedHoldsMs.isEmpty()) {
                            "Tap & Hold Here to Record Rhythm (up to 8 beats)"
                        } else {
                            "Recorded ${recordedHoldsMs.size} beats (${draftWaveform.first.sum()} ms)"
                        },
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        val (timings, amps) = draftWaveform
                        if (timings.size >= 2) {
                            HapticManager.previewCustomWakeWaveform(context, timings, amps)
                        }
                    },
                    enabled = draftWaveform.first.size >= 2,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("haptic_custom_rhythm_preview_btn")
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Preview")
                }
                OutlinedButton(
                    onClick = {
                        recordedHoldsMs.clear()
                        recordedGapsMs.clear()
                        lastReleaseElapsedMs = 0L
                    },
                    enabled = recordedHoldsMs.isNotEmpty(),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("haptic_custom_rhythm_clear_btn")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Reset Recorded Rhythm", modifier = Modifier.size(16.dp))
                }
                Button(
                    onClick = {
                        val (timings, amps) = draftWaveform
                        if (timings.size >= 2) {
                            HapticLightPreferenceRepository.saveCustomWakeWaveform(
                                context = context,
                                timingsMs = timings,
                                amplitudes = amps,
                                enableCustomPattern = true
                            )
                            HapticManager.previewCustomWakeWaveform(context, timings, amps)
                            Toast.makeText(
                                context,
                                "Saved custom wake haptic pattern (${recordedHoldsMs.size.coerceAtLeast(1)} beats)!",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    enabled = draftWaveform.first.size >= 2,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("haptic_custom_rhythm_save_btn")
                ) {
                    Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Save")
                }
            }
        }
    }
}
