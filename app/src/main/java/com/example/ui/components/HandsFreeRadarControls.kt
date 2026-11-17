package com.example.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.outlined.MicNone
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.MainViewModel

/**
 * Computes a normalized `0f..1f` audio-reactive boost factor from live microphone [audioRmsDb]
 * when [isActivelyListening] is true.
 */
fun calculateNormalizedRadarRmsBoost(
    audioRmsDb: Float,
    isActivelyListening: Boolean
): Float {
    if (!isActivelyListening || audioRmsDb.isNaN()) return 0f
    // Typical speech RMS ranges from -2 dB (quiet room) up to 45+ dB (close speech)
    return ((audioRmsDb + 2f) / 42f).coerceIn(0f, 1f)
}

/**
 * Computes `(ringScale, ringAlpha)` for a fluid concentric radar ripple wave at [waveProgress] (`0f..1f`)
 * combined with an audio-reactive [rmsBoost] (`0f..1f`).
 */
fun calculateRadarRippleRingScaleAndAlpha(
    waveProgress: Float,
    rmsBoost: Float
): Pair<Float, Float> {
    val clampedProgress = waveProgress.coerceIn(0f, 1f)
    val clampedBoost = rmsBoost.coerceIn(0f, 1f)
    val maxScale = 1.85f + (0.55f * clampedBoost)
    val ringScale = 1.0f + (maxScale - 1.0f) * clampedProgress
    val baseAlpha = 0.42f + (0.36f * clampedBoost)
    val ringAlpha = ((1.0f - clampedProgress) * baseAlpha).coerceIn(0f, 0.85f)
    return ringScale to ringAlpha
}

/**
 * Runtime RECORD_AUDIO permission gate for Hands-Free Radar toggles in ChatDetailScreen
 * and GeminiControlSheet. Requests Manifest.permission.RECORD_AUDIO first before enabling
 * passive wake-word listening, while allowing instant turn-off without prompting.
 */
@Composable
fun rememberHandsFreeToggleAction(
    isHandsFreeModeEnabled: Boolean,
    onSetHandsFreeModeEnabled: (Boolean) -> Unit
): (Boolean) -> Unit {
    val context = LocalContext.current
    val latestSetter by rememberUpdatedState(onSetHandsFreeModeEnabled)

    val recordAudioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            latestSetter(true)
        } else {
            Toast.makeText(
                context,
                "Microphone permission is required for Hands-Free Radar",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    return { targetEnabled ->
        if (!targetEnabled) {
            latestSetter(false)
        } else {
            val hasMicPermission = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED

            if (hasMicPermission) {
                latestSetter(true)
            } else {
                recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }
}

/**
 * Hands-Free Radar Switch Row with built-in RECORD_AUDIO permission request gate.
 */
@Composable
fun HandsFreeRadarSwitchRow(
    isHandsFreeModeEnabled: Boolean,
    onSetHandsFreeModeEnabled: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    switchTestTag: String = "control_sheet_hands_free_switch"
) {
    val requestHandsFreeToggle = rememberHandsFreeToggleAction(
        isHandsFreeModeEnabled = isHandsFreeModeEnabled,
        onSetHandsFreeModeEnabled = onSetHandsFreeModeEnabled
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag("hands_free_radar_switch_row"),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Hearing,
                contentDescription = null,
                tint = if (isHandsFreeModeEnabled) {
                    Color(0xFF10B981)
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(22.dp)
            )
            Column {
                Text(
                    text = "Hands-Free Radar",
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
                )
                Text(
                    text = if (isHandsFreeModeEnabled) {
                        "Passive wake-word listener active"
                    } else {
                        "Auto-resume wake-word listening after replies"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Switch(
            checked = isHandsFreeModeEnabled,
            onCheckedChange = { wantEnabled -> requestHandsFreeToggle(wantEnabled) },
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag(switchTestTag)
        )
    }
}

/**
 * ViewModel-bound overload for HandsFreeRadarSwitchRow.
 */
@Composable
fun HandsFreeRadarSwitchRow(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier
) {
    val isHandsFreeModeEnabled by viewModel.isHandsFreeModeEnabled.collectAsStateWithLifecycle()
    HandsFreeRadarSwitchRow(
        isHandsFreeModeEnabled = isHandsFreeModeEnabled,
        onSetHandsFreeModeEnabled = { enabled -> viewModel.setHandsFreeModeEnabled(enabled) },
        modifier = modifier,
        switchTestTag = "hands_free_radar_switch"
    )
}

/**
 * Compact TopAppBar Hands-Free Radar IconButton + Persistent Pulsing Status Pill.
 */
@Composable
fun HandsFreeRadarTopBarControls(
    isHandsFreeModeEnabled: Boolean,
    onSetHandsFreeModeEnabled: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    isActivelyListeningForWakeWord: Boolean = isHandsFreeModeEnabled,
    audioRmsDb: Float = 0f
) {
    val requestHandsFreeToggle = rememberHandsFreeToggleAction(
        isHandsFreeModeEnabled = isHandsFreeModeEnabled,
        onSetHandsFreeModeEnabled = onSetHandsFreeModeEnabled
    )

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        HandsFreeRadarStatusPill(
            isHandsFreeModeEnabled = isHandsFreeModeEnabled,
            isActivelyListeningForWakeWord = isActivelyListeningForWakeWord,
            audioRmsDb = audioRmsDb,
            onClick = { requestHandsFreeToggle(false) }
        )

        IconButton(
            onClick = { requestHandsFreeToggle(!isHandsFreeModeEnabled) },
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("hands_free_radar_icon_button")
        ) {
            Icon(
                imageVector = if (isHandsFreeModeEnabled) Icons.Default.Mic else Icons.Outlined.MicNone,
                contentDescription = if (isHandsFreeModeEnabled) {
                    "Disable Hands-Free Radar"
                } else {
                    "Enable Hands-Free Radar"
                },
                tint = if (isHandsFreeModeEnabled) {
                    Color(0xFF10B981)
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
    }
}

/**
 * Persistent, non-intrusive pulsing green mic status pill displayed in the top bar
 * whenever Hands-Free Radar is active. Includes a subtle, fluid concentric ripple
 * animation around the indicator with an audio-reactive intensity boost when actively
 * listening for the wake word.
 */
@Composable
fun HandsFreeRadarStatusPill(
    isHandsFreeModeEnabled: Boolean,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    isActivelyListeningForWakeWord: Boolean = isHandsFreeModeEnabled,
    audioRmsDb: Float = 0f
) {
    AnimatedVisibility(
        visible = isHandsFreeModeEnabled,
        enter = fadeIn(tween(200)) + scaleIn(tween(200), initialScale = 0.9f),
        exit = fadeOut(tween(180)) + scaleOut(tween(180), targetScale = 0.9f),
        modifier = modifier
    ) {
        val rawRmsBoost = remember(audioRmsDb, isActivelyListeningForWakeWord) {
            calculateNormalizedRadarRmsBoost(
                audioRmsDb = audioRmsDb,
                isActivelyListening = isActivelyListeningForWakeWord
            )
        }
        val smoothedRmsBoost by animateFloatAsState(
            targetValue = rawRmsBoost,
            animationSpec = tween(durationMillis = 110, easing = FastOutSlowInEasing),
            label = "radar_rms_boost"
        )

        val infiniteTransition = rememberInfiniteTransition(label = "hands_free_radar_pulse")
        val pulseAlpha by infiniteTransition.animateFloat(
            initialValue = 0.50f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "radar_pulse_alpha"
        )
        val pulseScale by infiniteTransition.animateFloat(
            initialValue = 0.92f,
            targetValue = 1.14f + (smoothedRmsBoost * 0.16f),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "radar_pulse_scale"
        )
        val ripplePhase by infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1800, easing = LinearOutSlowInEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "radar_fluid_ripple_phase"
        )
        val secondaryRipplePhase by infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1800, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "radar_fluid_ripple_phase_2"
        )

        val radarEmerald = Color(0xFF10B981)
        val (wave1Scale, wave1Alpha) = calculateRadarRippleRingScaleAndAlpha(
            waveProgress = ripplePhase,
            rmsBoost = smoothedRmsBoost
        )
        val staggeredWave2Progress = (secondaryRipplePhase + 0.5f) % 1.0f
        val (wave2Scale, wave2Alpha) = calculateRadarRippleRingScaleAndAlpha(
            waveProgress = staggeredWave2Progress,
            rmsBoost = smoothedRmsBoost
        )

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 3.dp, vertical = 2.dp)
        ) {
            if (isActivelyListeningForWakeWord) {
                // Subtle outer halo ripple around the pill border
                Canvas(
                    modifier = Modifier
                        .matchParentSize()
                        .testTag("hands_free_radar_outer_halo_canvas")
                ) {
                    val expandPx = (2.5.dp.toPx() + 4.dp.toPx() * smoothedRmsBoost) * ripplePhase
                    val haloAlpha = ((1f - ripplePhase) * (0.26f + 0.28f * smoothedRmsBoost)).coerceIn(0f, 0.6f)
                    val topLeft = Offset(-expandPx, -expandPx)
                    val haloSize = Size(size.width + expandPx * 2f, size.height + expandPx * 2f)
                    drawRoundRect(
                        color = radarEmerald.copy(alpha = haloAlpha),
                        topLeft = topLeft,
                        size = haloSize,
                        cornerRadius = CornerRadius(haloSize.height / 2f, haloSize.height / 2f),
                        style = Stroke(width = (1.1f + 0.7f * smoothedRmsBoost).dp.toPx())
                    )
                }
            }

            Surface(
                onClick = { onClick?.invoke() },
                enabled = onClick != null,
                shape = RoundedCornerShape(50),
                color = radarEmerald.copy(alpha = 0.14f + smoothedRmsBoost * 0.10f),
                border = BorderStroke(
                    width = 1.dp,
                    color = radarEmerald.copy(alpha = (0.45f + smoothedRmsBoost * 0.40f).coerceIn(0.45f, 0.95f))
                ),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("hands_free_radar_active_pill")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.size(18.dp)
                    ) {
                        if (isActivelyListeningForWakeWord) {
                            Canvas(
                                modifier = Modifier
                                    .size(18.dp)
                                    .testTag("hands_free_radar_ripple_canvas")
                            ) {
                                val baseRadius = size.minDimension * 0.28f
                                val strokeWidthPx = (1.25f + 0.65f * smoothedRmsBoost).dp.toPx()

                                // Primary fluid expanding ripple wave
                                drawCircle(
                                    color = radarEmerald.copy(alpha = wave1Alpha),
                                    radius = baseRadius * wave1Scale,
                                    center = center,
                                    style = Stroke(width = strokeWidthPx)
                                )
                                // Phase-staggered secondary fluid ripple wave
                                drawCircle(
                                    color = radarEmerald.copy(alpha = wave2Alpha * 0.85f),
                                    radius = baseRadius * wave2Scale,
                                    center = center,
                                    style = Stroke(width = strokeWidthPx * 0.85f)
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .size(13.dp)
                                .scale(pulseScale)
                                .alpha(pulseAlpha * (0.32f + smoothedRmsBoost * 0.22f))
                                .clip(CircleShape)
                                .background(radarEmerald)
                        )
                        Icon(
                            imageVector = Icons.Default.Mic,
                            contentDescription = "Passive wake-word listener active",
                            tint = radarEmerald,
                            modifier = Modifier
                                .size(12.dp)
                                .alpha(pulseAlpha)
                        )
                    }
                    Text(
                        text = "Radar ON",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = radarEmerald
                    )
                }
            }
        }
    }
}
