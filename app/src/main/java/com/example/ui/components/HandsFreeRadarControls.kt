package com.example.ui.components

import com.example.ui.*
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
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.outlined.MicNone
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.MainViewModel
import com.example.ui.theme.LocalGemiExtendedColors
import com.example.util.AppSettingsManager
import kotlin.math.roundToInt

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
            } else if (isRecordAudioPermanentlyDenied(context)) {
                openAppPermissionSettings(context)
            } else {
                AppSettingsManager.markRecordAudioPermissionRequested(context)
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
    switchTestTag: String = "control_sheet_hands_free_switch",
    isActivelyListening: Boolean = isHandsFreeModeEnabled
) {
    val requestHandsFreeToggle = rememberHandsFreeToggleAction(
        isHandsFreeModeEnabled = isHandsFreeModeEnabled,
        onSetHandsFreeModeEnabled = onSetHandsFreeModeEnabled
    )
    val reconnectingAmber = Color(0xFFF59E0B)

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
                tint = when {
                    isHandsFreeModeEnabled && isActivelyListening -> Color(0xFF10B981)
                    isHandsFreeModeEnabled -> reconnectingAmber
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(22.dp)
            )
            Column {
                Text(
                    text = "Hands-Free Radar",
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
                )
                Text(
                    text = when {
                        isHandsFreeModeEnabled && isActivelyListening -> "Passive wake-word listener active"
                        isHandsFreeModeEnabled -> "Reconnecting / Paused — engine standby"
                        else -> "Auto-resume wake-word listening after replies"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isHandsFreeModeEnabled && !isActivelyListening) {
                        reconnectingAmber
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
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
    val isPassiveEngineActivelyListening by viewModel.isPassiveEngineActivelyListening.collectAsStateWithLifecycle()
    HandsFreeRadarSwitchRow(
        isHandsFreeModeEnabled = isHandsFreeModeEnabled,
        onSetHandsFreeModeEnabled = { enabled -> viewModel.setHandsFreeModeEnabled(enabled) },
        modifier = modifier,
        switchTestTag = "hands_free_radar_switch",
        isActivelyListening = isPassiveEngineActivelyListening
    )
}

/**
 * Compact TopAppBar Hands-Free Radar IconButton + Persistent Pulsing Status Pill.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HandsFreeRadarTopBarControls(
    isHandsFreeModeEnabled: Boolean,
    onSetHandsFreeModeEnabled: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    isActivelyListeningForWakeWord: Boolean = isHandsFreeModeEnabled,
    audioRmsDb: Float = 0f
) {
    val extendedColors = LocalGemiExtendedColors.current
    val requestHandsFreeToggle = rememberHandsFreeToggleAction(
        isHandsFreeModeEnabled = isHandsFreeModeEnabled,
        onSetHandsFreeModeEnabled = onSetHandsFreeModeEnabled
    )
    val micPermController = rememberPrimaryMicPermissionController(
        onGrantedTap = { onSetHandsFreeModeEnabled(!isHandsFreeModeEnabled) }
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

        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .clip(CircleShape)
                .combinedClickable(
                    onClick = {
                        if (isHandsFreeModeEnabled) {
                            requestHandsFreeToggle(false)
                        } else {
                            micPermController.onMicTap()
                        }
                    },
                    onLongClick = { micPermController.onMicLongPress() }
                )
                .testTag("hands_free_radar_icon_button")
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
                    .border(
                        width = 1.5.dp,
                        color = when {
                            isHandsFreeModeEnabled && isActivelyListeningForWakeWord -> Color(0xFF10B981)
                            isHandsFreeModeEnabled -> Color(0xFFF59E0B)
                            else -> extendedColors.micHighlightRing
                        },
                        shape = CircleShape
                    )
            ) {
                Icon(
                    imageVector = if (isHandsFreeModeEnabled) Icons.Default.Mic else Icons.Outlined.MicNone,
                    contentDescription = if (isHandsFreeModeEnabled) {
                        "Disable Hands-Free Radar"
                    } else if (!micPermController.isMicPermissionGranted) {
                        "Grant Microphone Permission"
                    } else {
                        "Enable Hands-Free Radar"
                    },
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(18.dp)
                )
            }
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
        val reconnectingAmber = Color(0xFFF59E0B)
        val statusColor = if (isActivelyListeningForWakeWord) radarEmerald else reconnectingAmber
        val effectivePulseAlpha = if (isActivelyListeningForWakeWord) pulseAlpha else 0.92f
        val effectivePulseScale = if (isActivelyListeningForWakeWord) pulseScale else 1.0f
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
                color = statusColor.copy(alpha = if (isActivelyListeningForWakeWord) 0.14f + smoothedRmsBoost * 0.10f else 0.14f),
                border = BorderStroke(
                    width = 1.dp,
                    color = statusColor.copy(
                        alpha = if (isActivelyListeningForWakeWord) {
                            (0.45f + smoothedRmsBoost * 0.40f).coerceIn(0.45f, 0.95f)
                        } else {
                            0.72f
                        }
                    )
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
                                .scale(effectivePulseScale)
                                .alpha(effectivePulseAlpha * (0.32f + smoothedRmsBoost * 0.22f))
                                .clip(CircleShape)
                                .background(statusColor)
                        )
                        Icon(
                            imageVector = if (isActivelyListeningForWakeWord) Icons.Default.Mic else Icons.Default.MicOff,
                            contentDescription = if (isActivelyListeningForWakeWord) {
                                "Passive wake-word listener active"
                            } else {
                                "Hands-Free Radar reconnecting or paused"
                            },
                            tint = statusColor,
                            modifier = Modifier
                                .size(12.dp)
                                .alpha(effectivePulseAlpha)
                        )
                    }
                    Text(
                        text = if (isActivelyListeningForWakeWord) "Radar ON" else "Radar Paused",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = statusColor
                    )
                }
            }
        }
    }
}

/**
 * Computes strictly clamped pixel [IntOffset] for the movable Hands-Free Pill within safe system bar,
 * display cutout, navigation bar, and IME soft-keyboard bounds.
 */
fun computeClampedHandsFreePillOffset(
    normX: Float,
    normY: Float,
    containerWidthPx: Int,
    containerHeightPx: Int,
    pillWidthPx: Int,
    pillHeightPx: Int,
    safeLeftPx: Int,
    safeTopPx: Int,
    safeRightPx: Int,
    safeBottomPx: Int
): IntOffset {
    val usableMinX = safeLeftPx.coerceAtLeast(0)
    val usableMaxX = (containerWidthPx - safeRightPx - pillWidthPx).coerceAtLeast(usableMinX)
    val usableMinY = safeTopPx.coerceAtLeast(0)
    val usableMaxY = (containerHeightPx - safeBottomPx - pillHeightPx).coerceAtLeast(usableMinY)

    val clampedNormX = if (normX.isNaN()) AppSettingsManager.DEFAULT_HANDS_FREE_PILL_NORM_X else normX.coerceIn(0f, 1f)
    val clampedNormY = if (normY.isNaN()) AppSettingsManager.DEFAULT_HANDS_FREE_PILL_NORM_Y else normY.coerceIn(0f, 1f)

    val targetX = (usableMinX + clampedNormX * (usableMaxX - usableMinX))
        .roundToInt()
        .coerceIn(usableMinX, usableMaxX)
    val targetY = (usableMinY + clampedNormY * (usableMaxY - usableMinY))
        .roundToInt()
        .coerceIn(usableMinY, usableMaxY)
    return IntOffset(targetX, targetY)
}

/**
 * Converts a dragged pixel coordinate `(pixelX, pixelY)` back into normalized `(xFraction, yFraction)`
 * in `0f..1f` within the safe usable bounds.
 */
fun computeNormalizedHandsFreePillOffset(
    pixelX: Float,
    pixelY: Float,
    containerWidthPx: Int,
    containerHeightPx: Int,
    pillWidthPx: Int,
    pillHeightPx: Int,
    safeLeftPx: Int,
    safeTopPx: Int,
    safeRightPx: Int,
    safeBottomPx: Int
): Pair<Float, Float> {
    val usableMinX = safeLeftPx.coerceAtLeast(0).toFloat()
    val usableMaxX = (containerWidthPx - safeRightPx - pillWidthPx).coerceAtLeast(safeLeftPx.coerceAtLeast(0)).toFloat()
    val usableMinY = safeTopPx.coerceAtLeast(0).toFloat()
    val usableMaxY = (containerHeightPx - safeBottomPx - pillHeightPx).coerceAtLeast(safeTopPx.coerceAtLeast(0)).toFloat()

    val spanX = (usableMaxX - usableMinX)
    val spanY = (usableMaxY - usableMinY)

    val normX = if (spanX > 1f) {
        ((pixelX.coerceIn(usableMinX, usableMaxX) - usableMinX) / spanX).coerceIn(0f, 1f)
    } else {
        AppSettingsManager.DEFAULT_HANDS_FREE_PILL_NORM_X
    }
    val normY = if (spanY > 1f) {
        ((pixelY.coerceIn(usableMinY, usableMaxY) - usableMinY) / spanY).coerceIn(0f, 1f)
    } else {
        AppSettingsManager.DEFAULT_HANDS_FREE_PILL_NORM_Y
    }
    return normX to normY
}

/**
 * Unified movable / draggable floating Hands-Free Pill across Chat and Home screens.
 * - Freely draggable anywhere on screen (`Modifier.pointerInput` + `detectDragGestures` + `Modifier.offset { IntOffset(...) }`)
 *   so it never blocks chat text, memory banners, or bottom composer controls on Samsung Galaxy Note 20 5G (`w412dp`)
 *   or Lenovo IdeaTab Gen 2 (`w800dp`).
 * - Clamps coordinates strictly within `WindowInsets.safeDrawing` (status bar, cutouts, navigation bar, and IME keyboard).
 * - Defaults cleanly to `(0.50f, 0.25f)` neatly below the `7 / 100 turns` memory banner, with persisted `(xFraction, yFraction)`
 *   in `AppSettingsManager` DataStore / SharedPreferences (zero Room `v29` schema changes).
 * - Includes a `>= 48.dp` drag-grip handle supporting double-tap and long-press reset to snap back to default position,
 *   plus a `>= 48.dp` Hands-Free toggle button.
 */
@Composable
fun MovableHandsFreePillOverlay(
    visible: Boolean,
    isActivelyListening: Boolean,
    isHandsFreeEnabled: Boolean,
    activeWakePhrase: String,
    audioRmsDb: Float = 0f,
    lastHeardText: String = "",
    onToggleHandsFree: (Boolean) -> Unit,
    onOpenWakeSettings: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    if (!visible) return

    val context = LocalContext.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val safeDrawing = WindowInsets.safeDrawing

    LaunchedEffect(context) {
        AppSettingsManager.ensureInitialized(context)
    }

    val persistedNormX by AppSettingsManager.handsFreePillNormX.collectAsStateWithLifecycle()
    val persistedNormY by AppSettingsManager.handsFreePillNormY.collectAsStateWithLifecycle()
    val dataStoreOffset by AppSettingsManager
        .observeHandsFreePillNormalizedOffset(context)
        .collectAsStateWithLifecycle(initialValue = persistedNormX to persistedNormY)

    var liveNormX by remember { mutableFloatStateOf(persistedNormX) }
    var liveNormY by remember { mutableFloatStateOf(persistedNormY) }
    var isDragging by remember { mutableStateOf(false) }

    LaunchedEffect(persistedNormX, persistedNormY, dataStoreOffset, isDragging) {
        if (!isDragging) {
            liveNormX = persistedNormX
            liveNormY = persistedNormY
        }
    }

    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var pillSize by remember { mutableStateOf(IntSize.Zero) }

    val edgeMarginPx = with(density) { 8.dp.roundToPx() }
    val safeLeftPx = safeDrawing.getLeft(density, layoutDirection) + edgeMarginPx
    val safeTopPx = safeDrawing.getTop(density) + edgeMarginPx
    val safeRightPx = safeDrawing.getRight(density, layoutDirection) + edgeMarginPx
    val safeBottomPx = safeDrawing.getBottom(density) + edgeMarginPx

    val clampedOffset = computeClampedHandsFreePillOffset(
        normX = liveNormX,
        normY = liveNormY,
        containerWidthPx = containerSize.width,
        containerHeightPx = containerSize.height,
        pillWidthPx = pillSize.width,
        pillHeightPx = pillSize.height,
        safeLeftPx = safeLeftPx,
        safeTopPx = safeTopPx,
        safeRightPx = safeRightPx,
        safeBottomPx = safeBottomPx
    )

    val latestContainerSize by rememberUpdatedState(containerSize)
    val latestPillSize by rememberUpdatedState(pillSize)
    val latestSafeLeftPx by rememberUpdatedState(safeLeftPx)
    val latestSafeTopPx by rememberUpdatedState(safeTopPx)
    val latestSafeRightPx by rememberUpdatedState(safeRightPx)
    val latestSafeBottomPx by rememberUpdatedState(safeBottomPx)

    val resetToDefaultPosition = {
        isDragging = false
        liveNormX = AppSettingsManager.DEFAULT_HANDS_FREE_PILL_NORM_X
        liveNormY = AppSettingsManager.DEFAULT_HANDS_FREE_PILL_NORM_Y
        AppSettingsManager.resetHandsFreePillNormalizedOffset(context)
    }

    val applyDragDelta: (Float, Float) -> Unit = { dx, dy ->
        val currentOffset = computeClampedHandsFreePillOffset(
            normX = liveNormX,
            normY = liveNormY,
            containerWidthPx = latestContainerSize.width,
            containerHeightPx = latestContainerSize.height,
            pillWidthPx = latestPillSize.width,
            pillHeightPx = latestPillSize.height,
            safeLeftPx = latestSafeLeftPx,
            safeTopPx = latestSafeTopPx,
            safeRightPx = latestSafeRightPx,
            safeBottomPx = latestSafeBottomPx
        )
        val (updatedNormX, updatedNormY) = computeNormalizedHandsFreePillOffset(
            pixelX = currentOffset.x + dx,
            pixelY = currentOffset.y + dy,
            containerWidthPx = latestContainerSize.width,
            containerHeightPx = latestContainerSize.height,
            pillWidthPx = latestPillSize.width,
            pillHeightPx = latestPillSize.height,
            safeLeftPx = latestSafeLeftPx,
            safeTopPx = latestSafeTopPx,
            safeRightPx = latestSafeRightPx,
            safeBottomPx = latestSafeBottomPx
        )
        liveNormX = updatedNormX
        liveNormY = updatedNormY
    }

    val persistCurrentDrag = {
        isDragging = false
        AppSettingsManager.setHandsFreePillNormalizedOffset(context, liveNormX, liveNormY)
    }

    val requestHandsFreeToggle = rememberHandsFreeToggleAction(
        isHandsFreeModeEnabled = isHandsFreeEnabled,
        onSetHandsFreeModeEnabled = onToggleHandsFree
    )

    val infiniteTransition = rememberInfiniteTransition(label = "movable_hands_free_pill_pulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.60f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "movable_pill_pulse_scale"
    )
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.58f,
        targetValue = 0.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "movable_pill_pulse_alpha"
    )
    val borderGlowAlpha by infiniteTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.78f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "movable_pill_border_glow"
    )

    val safeRmsDb = if (audioRmsDb.isNaN() || audioRmsDb.isInfinite()) 0f else audioRmsDb
    val displayPhrase = activeWakePhrase.trim().ifBlank { "Hey Gemini" }
    val isReconnectingOrPaused = isHandsFreeEnabled && !isActivelyListening
    val statusLabel = when {
        !isHandsFreeEnabled && !isActivelyListening -> "Hands-Free paused"
        isReconnectingOrPaused -> "Reconnecting / Paused"
        lastHeardText.isNotBlank() -> "Heard: \"${lastHeardText.trim()}\""
        else -> "Listening for \"$displayPhrase\""
    }
    val radarEmerald = Color(0xFF10B981)
    val reconnectingAmber = Color(0xFFF59E0B)
    val accentCyan = Color(0xFF38BDF8)

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { containerSize = it }
            .testTag("movable_hands_free_pill_container")
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
            tonalElevation = 6.dp,
            shadowElevation = 6.dp,
            border = BorderStroke(
                width = 1.2.dp,
                color = when {
                    isActivelyListening -> accentCyan.copy(alpha = borderGlowAlpha)
                    isReconnectingOrPaused -> reconnectingAmber.copy(alpha = 0.72f)
                    else -> MaterialTheme.colorScheme.outlineVariant
                }
            ),
            modifier = Modifier
                .offset { clampedOffset }
                .onSizeChanged { pillSize = it }
                .defaultMinSize(minHeight = 48.dp)
                .widthIn(max = 340.dp)
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { isDragging = true },
                        onDragEnd = { persistCurrentDrag() },
                        onDragCancel = { persistCurrentDrag() },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            applyDragDelta(dragAmount.x, dragAmount.y)
                        }
                    )
                }
                .testTag("movable_hands_free_pill")
        ) {
            Row(
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // >= 48dp Drag Grip Handle + Double-Tap / Long-Press Reset to Default Position
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .semantics {
                            contentDescription = "Drag Hands-Free Pill or double-tap to reset position"
                        }
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onDoubleTap = { resetToDefaultPosition() },
                                onLongPress = { resetToDefaultPosition() },
                                onTap = { onOpenWakeSettings?.invoke() }
                            )
                        }
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = { isDragging = true },
                                onDragEnd = { persistCurrentDrag() },
                                onDragCancel = { persistCurrentDrag() },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    applyDragDelta(dragAmount.x, dragAmount.y)
                                }
                            )
                        }
                        .testTag("movable_hands_free_pill_drag_grip")
                ) {
                    Icon(
                        imageVector = Icons.Default.DragIndicator,
                        contentDescription = "Drag Hands-Free Pill or double-tap to reset position",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }

                // Pulsing Sonar Beacon + Mini Waveform + Wake Status Label
                Row(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .clip(RoundedCornerShape(16.dp))
                        .pointerInput(onOpenWakeSettings) {
                            detectTapGestures(
                                onDoubleTap = { resetToDefaultPosition() },
                                onTap = { onOpenWakeSettings?.invoke() }
                            )
                        }
                        .padding(end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(14.dp)
                            .testTag("active_wake_word_pulse_dot"),
                        contentAlignment = Alignment.Center
                    ) {
                        Canvas(modifier = Modifier.size(14.dp)) {
                            if (size.minDimension <= 1f) return@Canvas
                            if (isActivelyListening) {
                                drawCircle(
                                    color = accentCyan.copy(alpha = pulseAlpha),
                                    radius = (size.minDimension / 2f) * pulseScale
                                )
                            }
                            drawCircle(
                                color = when {
                                    isActivelyListening -> radarEmerald
                                    isReconnectingOrPaused -> reconnectingAmber
                                    else -> Color.Gray
                                },
                                radius = size.minDimension * 0.30f
                            )
                        }
                    }

                    VoiceWaveformVisualizer(
                        isListening = isActivelyListening,
                        audioRmsDb = safeRmsDb,
                        barCount = 6,
                        height = 14.dp,
                        modifier = Modifier.width(28.dp)
                    )

                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.sp
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("active_wake_word_overlay_label")
                    )
                }

                // >= 48dp Hands-Free Toggle Button
                IconButton(
                    onClick = { requestHandsFreeToggle(!isHandsFreeEnabled) },
                    modifier = Modifier
                        .size(48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("movable_hands_free_pill_toggle_button")
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    isActivelyListening -> radarEmerald.copy(alpha = 0.20f)
                                    isReconnectingOrPaused -> reconnectingAmber.copy(alpha = 0.18f)
                                    else -> MaterialTheme.colorScheme.surfaceVariant
                                }
                            )
                            .border(
                                width = 1.dp,
                                color = when {
                                    isActivelyListening -> radarEmerald
                                    isReconnectingOrPaused -> reconnectingAmber
                                    else -> MaterialTheme.colorScheme.outlineVariant
                                },
                                shape = CircleShape
                            )
                    ) {
                        Icon(
                            imageVector = if (isHandsFreeEnabled) Icons.Default.Mic else Icons.Default.MicOff,
                            contentDescription = when {
                                isActivelyListening -> "Pause Hands-Free listening"
                                isReconnectingOrPaused -> "Hands-Free reconnecting — tap to turn off"
                                else -> "Enable Hands-Free listening"
                            },
                            tint = when {
                                isActivelyListening -> radarEmerald
                                isReconnectingOrPaused -> reconnectingAmber
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

