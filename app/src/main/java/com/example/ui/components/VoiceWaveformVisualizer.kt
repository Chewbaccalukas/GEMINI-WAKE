package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColor
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.util.AppSettingsManager
import com.example.util.ListeningWaveformTheme
import kotlin.math.cos
import kotlin.math.sin

/**
 * Multi-theme animated audio waveform canvas that uses spring-based physics (`spring()`)
 * to react fluidly and organically in real-time to fluctuating [audioRmsDb] amplitudes
 * when [isListening] is true, supporting 6 user-selectable [ListeningWaveformTheme] styles.
 */
@Composable
fun VoiceWaveformVisualizer(
    isListening: Boolean,
    audioRmsDb: Float,
    modifier: Modifier = Modifier,
    barCount: Int = 24,
    height: Dp = 56.dp,
    themeOverride: ListeningWaveformTheme? = null
) {
    val context = LocalContext.current
    val persistedTheme by AppSettingsManager.listeningWaveformThemeState.collectAsStateWithLifecycle()
    val activeTheme = themeOverride ?: persistedTheme
    LaunchedEffect(context) {
        AppSettingsManager.ensureInitialized(context)
    }

    val safeRmsDb = if (audioRmsDb.isNaN() || audioRmsDb.isInfinite()) 0f else audioRmsDb
    val infiniteTransition = rememberInfiniteTransition(label = "wave_ambient")
    val phase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 6.283185f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "phase"
    )

    // Primary spring-physics amplitude tracker (bouncy, responsive attack & organic decay)
    val springRms by animateFloatAsState(
        targetValue = if (isListening) safeRmsDb.coerceIn(0f, 10f) else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioLowBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "spring_rms_primary"
    )

    // Secondary trailing spring envelope for fluid harmonic ripple across outer bands
    val trailingSpringRms = remember { Animatable(0f) }
    LaunchedEffect(safeRmsDb, isListening) {
        val target = if (isListening) safeRmsDb.coerceIn(0f, 10f) else 0f
        trailingSpringRms.animateTo(
            targetValue = target,
            animationSpec = spring(
                dampingRatio = 0.58f,
                stiffness = 260f
            )
        )
    }

    val primaryColor = MaterialTheme.colorScheme.primary
    val secondaryColor = MaterialTheme.colorScheme.secondary
    val tertiaryColor = MaterialTheme.colorScheme.tertiary
    val outlineColor = MaterialTheme.colorScheme.outline
    val rmsPeakTickColor = com.example.ui.theme.LocalGemiExtendedColors.current.rmsPeakTick

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .testTag("voice_waveform_canvas")
    ) {
        val canvasWidth = size.width
        val canvasHeight = size.height
        if (canvasWidth <= 1f || canvasHeight <= 1f) return@Canvas
        val safeBars = barCount.coerceAtLeast(3)
        val centerY = canvasHeight / 2f
        val trailingVal = trailingSpringRms.value

        when (activeTheme) {
            ListeningWaveformTheme.HARMONIC_BARS -> {
                val maxBarW = maxOf(1f, minOf(10f, canvasWidth / safeBars))
                val minBarW = minOf(2.5f, maxBarW)
                val barWidth = (canvasWidth / (safeBars * 1.65f)).coerceIn(minBarW, maxBarW)
                val gap = if (safeBars > 1) {
                    ((canvasWidth - (safeBars * barWidth)) / (safeBars - 1)).coerceAtLeast(1.5f)
                } else {
                    0f
                }
                val activeGradient = Brush.verticalGradient(
                    colors = listOf(rmsPeakTickColor, primaryColor, rmsPeakTickColor)
                )
                val listeningAmbientGradient = Brush.verticalGradient(
                    colors = listOf(primaryColor.copy(alpha = 0.88f), secondaryColor.copy(alpha = 0.76f))
                )
                val idleGradient = Brush.verticalGradient(
                    colors = listOf(outlineColor.copy(alpha = 0.65f), outlineColor.copy(alpha = 0.45f))
                )
                val peakTickHeight = 2.2.dp.toPx().coerceAtMost(canvasHeight * 0.16f)
                val peakTickOffset = 2.5.dp.toPx()

                for (i in 0 until safeBars) {
                    val normalizedIndex = i.toFloat() / safeBars
                    val centerEnvelope = 0.52f + 0.48f * sin(normalizedIndex * 3.14159f)
                    val wave = sin(phase + (normalizedIndex * 5.2f))
                    val secondaryHarmonic = cos(phase * 1.5f - (normalizedIndex * 8.0f))
                    val combinedWave = ((wave * 0.7f + secondaryHarmonic * 0.3f) + 1f) / 2f

                    val currentHeight = if (isListening) {
                        val blendedRms = (springRms * centerEnvelope) + (trailingVal * (1f - centerEnvelope * 0.5f))
                        val rmsFactor = (blendedRms / 10f).coerceIn(0f, 1.15f)
                        val subtleListeningFloor = canvasHeight * (0.20f + 0.16f * combinedWave * centerEnvelope)
                        val dynamicVoiceSurge = (canvasHeight * 0.72f) * rmsFactor * (0.45f + 0.55f * combinedWave) * centerEnvelope
                        val minH = minOf(4f, canvasHeight)
                        val maxH = maxOf(minH, canvasHeight)
                        (subtleListeningFloor + dynamicVoiceSurge).coerceIn(minH, maxH)
                    } else {
                        val targetIdleMax = (canvasHeight * 0.28f).coerceAtLeast(1f)
                        val minH = minOf(3f, targetIdleMax)
                        val maxH = maxOf(minH, targetIdleMax)
                        (canvasHeight * 0.14f * combinedWave + minH).coerceIn(minH, maxH)
                    }

                    val x = i * (barWidth + gap)
                    val top = centerY - (currentHeight / 2f)
                    val barBrush = when {
                        isListening && springRms > 0.35f -> activeGradient
                        isListening -> listeningAmbientGradient
                        else -> idleGradient
                    }
                    drawRoundRect(
                        brush = barBrush,
                        topLeft = Offset(x, top),
                        size = Size(barWidth, currentHeight),
                        cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
                    )
                    if (isListening && (springRms > 0.15f || centerEnvelope > 0.75f)) {
                        val tickY = (top - peakTickOffset - peakTickHeight).coerceAtLeast(0f)
                        drawRoundRect(
                            color = rmsPeakTickColor.copy(alpha = if (springRms > 0.35f) 0.95f else 0.62f),
                            topLeft = Offset(x, tickY),
                            size = Size(barWidth, peakTickHeight),
                            cornerRadius = CornerRadius(peakTickHeight / 2f, peakTickHeight / 2f)
                        )
                    }
                }
            }

            ListeningWaveformTheme.NEON_PULSE_WAVE -> {
                val energy = if (isListening) (0.24f + (springRms / 10f) * 0.72f).coerceIn(0.20f, 0.95f) else 0.10f
                val stepCount = (safeBars * 2).coerceAtLeast(20)
                val primaryPath = Path()
                val echoPath = Path()
                for (step in 0..stepCount) {
                    val t = step.toFloat() / stepCount
                    val x = t * canvasWidth
                    val env = sin(t * 3.14159f)
                    val yPrimary = centerY + (canvasHeight * 0.44f * energy * env * sin(phase * 1.4f + t * 9.5f))
                    val yEcho = centerY + (canvasHeight * 0.36f * energy * env * cos(phase * 1.1f - t * 7.2f))
                    if (step == 0) {
                        primaryPath.moveTo(x, yPrimary)
                        echoPath.moveTo(x, yEcho)
                    } else {
                        primaryPath.lineTo(x, yPrimary)
                        echoPath.lineTo(x, yEcho)
                    }
                }
                val glowStroke = maxOf(3f, minOf(6.5f, canvasHeight * 0.12f))
                val coreStroke = maxOf(1.6f, glowStroke * 0.48f)
                val neonBrush = Brush.horizontalGradient(listOf(primaryColor, rmsPeakTickColor, secondaryColor))
                drawPath(
                    path = primaryPath,
                    color = primaryColor.copy(alpha = if (isListening) 0.25f else 0.12f),
                    style = Stroke(width = glowStroke * 1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
                drawPath(
                    path = echoPath,
                    color = secondaryColor.copy(alpha = if (isListening) 0.65f else 0.30f),
                    style = Stroke(width = coreStroke * 0.9f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
                drawPath(
                    path = primaryPath,
                    brush = neonBrush,
                    style = Stroke(width = coreStroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
            }

            ListeningWaveformTheme.SIGNAL_LINE -> {
                val energy = if (isListening) (0.18f + ((springRms * 0.72f + trailingVal * 0.28f) / 10f) * 0.76f).coerceIn(0.16f, 0.96f) else 0.06f
                val stepCount = (safeBars * 3).coerceAtLeast(32)
                val linePath = Path()
                for (step in 0..stepCount) {
                    val t = step.toFloat() / stepCount
                    val x = t * canvasWidth
                    val envelope = sin(t * 3.14159f)
                    val carrier = sin(phase * 1.6f + t * 11.5f) * 0.65f +
                        cos(phase * 0.9f - t * 17.0f) * 0.35f
                    val y = centerY + (canvasHeight * 0.43f * energy * envelope * carrier)
                    if (step == 0) {
                        linePath.moveTo(x, y)
                    } else {
                        linePath.lineTo(x, y)
                    }
                }
                val strokeW = maxOf(1.8f, minOf(3.8f, canvasHeight * 0.08f))
                // Subtle baseline guide
                drawLine(
                    color = (if (isListening) primaryColor else outlineColor).copy(alpha = 0.22f),
                    start = Offset(0f, centerY),
                    end = Offset(canvasWidth, centerY),
                    strokeWidth = 1.dp.toPx().coerceAtMost(2f)
                )
                // Soft outer trace halo
                drawPath(
                    path = linePath,
                    color = primaryColor.copy(alpha = if (isListening) 0.28f else 0.12f),
                    style = Stroke(width = strokeW * 2.4f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
                // Crisp primary signal line
                drawPath(
                    path = linePath,
                    brush = Brush.horizontalGradient(
                        listOf(
                            secondaryColor.copy(alpha = if (isListening) 0.92f else 0.45f),
                            if (isListening) rmsPeakTickColor else primaryColor.copy(alpha = 0.55f),
                            primaryColor.copy(alpha = if (isListening) 0.95f else 0.45f)
                        )
                    ),
                    style = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
            }

            ListeningWaveformTheme.AURORA_RIBBON -> {
                val energy = if (isListening) (0.28f + ((springRms * 0.65f + trailingVal * 0.35f) / 10f) * 0.68f).coerceIn(0.24f, 0.96f) else 0.12f
                val stepCount = (safeBars * 2).coerceAtLeast(22)
                val upperPoints = ArrayList<Offset>(stepCount + 1)
                val lowerPoints = ArrayList<Offset>(stepCount + 1)
                for (step in 0..stepCount) {
                    val t = step.toFloat() / stepCount
                    val x = t * canvasWidth
                    val env = 0.28f + 0.72f * sin(t * 3.14159f)
                    val spread = canvasHeight * 0.44f * energy * env *
                        (0.62f + 0.38f * sin(phase * 1.2f + t * 7.8f) * cos(phase * 0.7f - t * 4.1f))
                    val offsetShift = canvasHeight * 0.08f * sin(phase + t * 5.0f)
                    upperPoints.add(Offset(x, (centerY - spread + offsetShift).coerceIn(1f, canvasHeight - 1f)))
                    lowerPoints.add(Offset(x, (centerY + spread + offsetShift).coerceIn(1f, canvasHeight - 1f)))
                }
                val ribbonPath = Path().apply {
                    moveTo(upperPoints.first().x, upperPoints.first().y)
                    for (i in 1 until upperPoints.size) {
                        lineTo(upperPoints[i].x, upperPoints[i].y)
                    }
                    for (i in lowerPoints.indices.reversed()) {
                        lineTo(lowerPoints[i].x, lowerPoints[i].y)
                    }
                    close()
                }
                drawPath(
                    path = ribbonPath,
                    brush = Brush.horizontalGradient(
                        listOf(
                            secondaryColor.copy(alpha = if (isListening) 0.50f else 0.22f),
                            primaryColor.copy(alpha = if (isListening) 0.62f else 0.28f),
                            tertiaryColor.copy(alpha = if (isListening) 0.50f else 0.22f)
                        )
                    )
                )
                drawLine(
                    brush = Brush.horizontalGradient(listOf(secondaryColor, rmsPeakTickColor, primaryColor)),
                    start = Offset(0f, centerY),
                    end = Offset(canvasWidth, centerY),
                    strokeWidth = 1.4.dp.toPx().coerceAtMost(canvasHeight * 0.14f)
                )
            }

            ListeningWaveformTheme.SPECTRUM_DOTS -> {
                val colCount = safeBars.coerceIn(6, 28)
                val stepX = canvasWidth / colCount
                val dotRadius = minOf(stepX * 0.28f, canvasHeight * 0.12f).coerceAtLeast(1.4f)
                val rowLevels = if (canvasHeight >= 36.dp.toPx()) 5 else 3
                for (c in 0 until colCount) {
                    val t = c.toFloat() / (colCount - 1).coerceAtLeast(1)
                    val env = 0.45f + 0.55f * sin(t * 3.14159f)
                    val harmonic = ((sin(phase * 1.3f + t * 6.5f) + 1f) / 2f)
                    val amp = if (isListening) {
                        ((0.28f + (springRms / 10f) * 0.72f) * (0.45f + 0.55f * harmonic) * env).coerceIn(0.18f, 1f)
                    } else {
                        0.18f + 0.12f * harmonic
                    }
                    val activeHalfRows = (amp * rowLevels).toInt().coerceIn(0, rowLevels)
                    val cx = (c + 0.5f) * stepX
                    drawCircle(
                        color = if (isListening) primaryColor else outlineColor.copy(alpha = 0.55f),
                        radius = dotRadius,
                        center = Offset(cx, centerY)
                    )
                    val maxSpan = (canvasHeight / 2f) - dotRadius * 1.4f
                    val rowStep = if (rowLevels > 0) maxSpan / rowLevels else 0f
                    for (r in 1..activeHalfRows) {
                        val color = when {
                            !isListening -> outlineColor.copy(alpha = 0.35f)
                            r == rowLevels -> rmsPeakTickColor
                            r >= rowLevels - 1 -> secondaryColor
                            else -> primaryColor.copy(alpha = 0.85f)
                        }
                        val dy = r * rowStep
                        drawCircle(color = color, radius = dotRadius * 0.88f, center = Offset(cx, centerY - dy))
                        drawCircle(color = color, radius = dotRadius * 0.88f, center = Offset(cx, centerY + dy))
                    }
                }
            }

            ListeningWaveformTheme.TACTICAL_SONAR -> {
                val energy = if (isListening) (0.25f + (springRms / 10f) * 0.75f).coerceIn(0.25f, 1f) else 0.15f
                val maxR = (minOf(canvasWidth, canvasHeight) / 2f).coerceAtLeast(3f)
                val center = Offset(canvasWidth / 2f, centerY)
                // Horizontal baseline radar axis
                drawLine(
                    color = (if (isListening) primaryColor else outlineColor).copy(alpha = 0.32f),
                    start = Offset(0f, centerY),
                    end = Offset(canvasWidth, centerY),
                    strokeWidth = 1.dp.toPx().coerceAtMost(2.5f)
                )
                // Concentric expanding sonar rings
                val ringCount = 3
                for (r in 0 until ringCount) {
                    val norm = ((phase / 6.283185f) + (r.toFloat() / ringCount)) % 1f
                    val radius = (maxR * (0.28f + 0.72f * norm) * (0.75f + 0.35f * energy)).coerceAtLeast(1f)
                    val alpha = if (isListening) (1f - norm) * 0.78f else (1f - norm) * 0.25f
                    drawCircle(
                        color = (if (r % 2 == 0) primaryColor else secondaryColor).copy(alpha = alpha),
                        radius = radius,
                        center = center,
                        style = Stroke(width = 1.6.dp.toPx().coerceAtMost(3f))
                    )
                }
                // Flanking symmetric telemetry ticks
                val flankCount = (safeBars / 2).coerceIn(3, 12)
                val flankStartOffset = maxR * 1.15f
                val flankSpan = ((canvasWidth / 2f) - flankStartOffset).coerceAtLeast(0f)
                if (flankSpan > 4f) {
                    val step = flankSpan / flankCount
                    for (i in 0 until flankCount) {
                        val pulse = ((sin(phase * 1.4f - i * 0.7f) + 1f) / 2f)
                        val tickH = canvasHeight * energy * (0.22f + 0.52f * pulse) * (1f - i.toFloat() / (flankCount + 1))
                        val dx = flankStartOffset + (i + 0.4f) * step
                        val strokeW = maxOf(1.5f, step * 0.42f)
                        val tickColor = if (isListening && pulse > 0.72f) rmsPeakTickColor else primaryColor.copy(alpha = 0.75f)
                        drawLine(
                            color = if (isListening) tickColor else outlineColor.copy(alpha = 0.4f),
                            start = Offset(canvasWidth / 2f - dx, centerY - tickH / 2f),
                            end = Offset(canvasWidth / 2f - dx, centerY + tickH / 2f),
                            strokeWidth = strokeW
                        )
                        drawLine(
                            color = if (isListening) tickColor else outlineColor.copy(alpha = 0.4f),
                            start = Offset(canvasWidth / 2f + dx, centerY - tickH / 2f),
                            end = Offset(canvasWidth / 2f + dx, centerY + tickH / 2f),
                            strokeWidth = strokeW
                        )
                    }
                }
                // Core active signal dot
                drawCircle(
                    color = if (isListening) rmsPeakTickColor else outlineColor,
                    radius = (maxR * (0.22f + 0.14f * energy)).coerceAtLeast(2f),
                    center = center
                )
            }

            ListeningWaveformTheme.MODERN_PULSE -> {
                val energy = if (isListening) (0.28f + (springRms / 10f) * 0.72f).coerceIn(0.24f, 1f) else 0.14f
                val center = Offset(canvasWidth / 2f, centerY)
                val maxRadius = (minOf(canvasWidth, canvasHeight) * 0.48f).coerceAtLeast(4f)
                // Soft concentric pulse halos
                for (ring in 0..2) {
                    val cycle = ((phase / 6.283185f) + ring * 0.33f) % 1f
                    val ringR = maxRadius * (0.35f + 0.65f * cycle) * (0.78f + 0.25f * energy)
                    val ringColor = if (ring % 2 == 0) primaryColor else secondaryColor
                    drawCircle(
                        color = ringColor.copy(alpha = if (isListening) (1f - cycle) * 0.65f else (1f - cycle) * 0.22f),
                        radius = ringR,
                        center = center,
                        style = Stroke(width = (2.2.dp.toPx() * (1f - cycle * 0.4f)).coerceAtLeast(1f))
                    )
                }
                // Symmetrical modern pulse wings
                val wingSpan = ((canvasWidth / 2f) - maxRadius * 1.15f).coerceAtLeast(0f)
                if (wingSpan > 6f) {
                    val segs = (safeBars / 2).coerceIn(3, 10)
                    val segStep = wingSpan / segs
                    for (i in 0 until segs) {
                        val pulseAmp = ((sin(phase * 1.8f - i * 0.8f) + 1f) / 2f)
                        val barH = (canvasHeight * (0.18f + 0.68f * energy * pulseAmp) * (1f - i.toFloat() / (segs + 1)))
                            .coerceIn(2.dp.toPx(), canvasHeight * 0.92f)
                        val barW = (segStep * 0.45f).coerceIn(2f, 6.dp.toPx())
                        val dx = maxRadius * 1.15f + i * segStep + segStep * 0.25f
                        val tint = if (isListening && pulseAmp > 0.7f) rmsPeakTickColor else primaryColor.copy(alpha = if (isListening) 0.85f else 0.35f)
                        drawRoundRect(
                            color = tint,
                            topLeft = Offset(canvasWidth / 2f - dx - barW / 2f, centerY - barH / 2f),
                            size = Size(barW, barH),
                            cornerRadius = CornerRadius(barW / 2f, barW / 2f)
                        )
                        drawRoundRect(
                            color = tint,
                            topLeft = Offset(canvasWidth / 2f + dx - barW / 2f, centerY - barH / 2f),
                            size = Size(barW, barH),
                            cornerRadius = CornerRadius(barW / 2f, barW / 2f)
                        )
                    }
                }
                // Luminous central core orb
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            if (isListening) rmsPeakTickColor else outlineColor.copy(alpha = 0.6f),
                            primaryColor.copy(alpha = if (isListening) 0.35f else 0.12f),
                            Color.Transparent
                        ),
                        center = center,
                        radius = maxRadius * 0.75f
                    ),
                    radius = maxRadius * 0.75f,
                    center = center
                )
            }

            ListeningWaveformTheme.CLASSIC_WAVE -> {
                val energy = if (isListening) (0.22f + (springRms / 10f) * 0.78f).coerceIn(0.20f, 1f) else 0.10f
                val stepCount = (safeBars * 3).coerceAtLeast(28)
                val primaryWave = Path()
                val harmonicWave = Path()
                for (step in 0..stepCount) {
                    val t = step.toFloat() / stepCount
                    val x = t * canvasWidth
                    val env = sin(t * 3.14159f)
                    val yMain = centerY + canvasHeight * 0.42f * energy * env * sin(phase * 1.6f + t * 12.566f)
                    val yHarmonic = centerY + canvasHeight * 0.28f * energy * env * sin(phase * 1.15f + t * 8.4f + 1.2f)
                    if (step == 0) {
                        primaryWave.moveTo(x, yMain)
                        harmonicWave.moveTo(x, yHarmonic)
                    } else {
                        primaryWave.lineTo(x, yMain)
                        harmonicWave.lineTo(x, yHarmonic)
                    }
                }
                drawLine(
                    color = outlineColor.copy(alpha = 0.28f),
                    start = Offset(0f, centerY),
                    end = Offset(canvasWidth, centerY),
                    strokeWidth = 1.dp.toPx()
                )
                drawPath(
                    path = harmonicWave,
                    color = (if (isListening) secondaryColor else outlineColor).copy(alpha = 0.50f),
                    style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
                drawPath(
                    path = primaryWave,
                    color = if (isListening) primaryColor else outlineColor.copy(alpha = 0.65f),
                    style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
            }

            ListeningWaveformTheme.MINIMALIST_GLOW -> {
                val energy = if (isListening) (0.26f + (springRms / 10f) * 0.74f).coerceIn(0.24f, 1f) else 0.14f
                val breath = ((sin(phase * 1.25f) + 1f) / 2f)
                val pillWidth = (canvasWidth * (0.48f + 0.42f * energy * (0.7f + 0.3f * breath))).coerceAtLeast(16.dp.toPx())
                val pillHeight = (canvasHeight * (0.22f + 0.32f * energy)).coerceIn(4.dp.toPx(), canvasHeight * 0.72f)
                val leftX = (canvasWidth - pillWidth) / 2f
                val auraR = (pillWidth * 0.55f).coerceAtLeast(12.dp.toPx())
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            (if (isListening) primaryColor else outlineColor).copy(alpha = if (isListening) 0.28f + 0.18f * energy else 0.10f),
                            Color.Transparent
                        ),
                        center = Offset(canvasWidth / 2f, centerY),
                        radius = auraR
                    ),
                    radius = auraR,
                    center = Offset(canvasWidth / 2f, centerY)
                )
                drawRoundRect(
                    brush = Brush.horizontalGradient(
                        colors = if (isListening) {
                            listOf(
                                primaryColor.copy(alpha = 0.35f),
                                rmsPeakTickColor.copy(alpha = 0.95f),
                                secondaryColor.copy(alpha = 0.85f),
                                primaryColor.copy(alpha = 0.35f)
                            )
                        } else {
                            listOf(outlineColor.copy(alpha = 0.30f), outlineColor.copy(alpha = 0.55f), outlineColor.copy(alpha = 0.30f))
                        }
                    ),
                    topLeft = Offset(leftX, centerY - pillHeight / 2f),
                    size = Size(pillWidth, pillHeight),
                    cornerRadius = CornerRadius(pillHeight / 2f, pillHeight / 2f)
                )
            }
        }
    }
}

/**
 * Compact, subtle spring-physics animated waveform pill designed for headers and top status bars.
 * Reacts fluidly in real-time to [audioRmsDb] whenever [SpeechRecognizer] is actively listening for the wake word.
 */
@Composable
fun SubtleWakeWordWaveformPill(
    isListening: Boolean,
    audioRmsDb: Float,
    modifier: Modifier = Modifier,
    label: String? = null,
    barCount: Int = 9,
    waveformWidth: Dp = 44.dp,
    waveformHeight: Dp = 16.dp
) {
    val borderColor = if (isListening) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
    } else {
        MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
    }
    val containerColor = if (isListening) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.32f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    }

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(containerColor)
            .border(1.dp, borderColor, RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 3.dp)
            .testTag("wake_word_waveform_pill"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(
                    if (isListening) Color(0xFF38BDF8)
                    else MaterialTheme.colorScheme.outline
                )
        )
        VoiceWaveformVisualizer(
            isListening = isListening,
            audioRmsDb = audioRmsDb,
            barCount = barCount,
            height = waveformHeight,
            modifier = Modifier.width(waveformWidth)
        )
        if (!label.isNullOrBlank()) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 10.sp
                ),
                color = if (isListening) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Top status banner that appears when [SpeechRecognizer] is actively listening for a wake word,
 * displaying the spring-physics animated waveform visualizer, active wake phrase hint, and live transcript preview.
 */
@Composable
fun WakeWordListeningStatusBanner(
    isListening: Boolean,
    audioRmsDb: Float,
    activeWakePhrase: String = "Hey Gemini",
    lastHeardText: String = "",
    totalVoiceCommands: Int = 0,
    modifier: Modifier = Modifier
) {
    val safeRmsDb = if (audioRmsDb.isNaN() || audioRmsDb.isInfinite()) 0f else audioRmsDb
    AnimatedVisibility(
        visible = isListening,
        enter = fadeIn(tween(180)) + expandVertically(tween(180)),
        exit = fadeOut(tween(150)) + shrinkVertically(tween(150))
    ) {
        Surface(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 3.dp)
                .testTag("wake_word_top_status_banner"),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
            tonalElevation = 2.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    SubtleWakeWordWaveformPill(
                        isListening = isListening,
                        audioRmsDb = safeRmsDb,
                        barCount = 11,
                        waveformWidth = 52.dp,
                        waveformHeight = 16.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (lastHeardText.isNotBlank()) {
                            "Heard: \"$lastHeardText\""
                        } else {
                            "Listening for \"$activeWakePhrase\" or \"Hey Jimmy\"..."
                        },
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (totalVoiceCommands > 0) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "$totalVoiceCommands voice cmd${if (totalVoiceCommands == 1) "" else "s"}",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp
                        ),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("banner_total_voice_commands")
                    )
                }
            }
        }
    }
}

/**
 * Subtle animated visual indicator and floating overlay pill that displays when the app is
 * actively listening for the user's customizable wake word.
 *
 * Features a continuous pulsing sonar aura around an active microphone status beacon, a
 * spring-physics mini waveform reactive to [audioRmsDb], and the currently configured
 * [activeWakePhrase] from DataStore/SharedPreferences.
 */
@Deprecated("Retired from live UI in Phase A in favor of CompactBottomStatusDock; retained for legacy test compatibility.")
@Composable
fun ActiveWakeWordListeningOverlay(
    isActivelyListening: Boolean,
    activeWakePhrase: String,
    audioRmsDb: Float = 0f,
    lastHeardText: String = "",
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "wake_overlay_pulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.65f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulse_scale"
    )
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.60f,
        targetValue = 0.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulse_alpha"
    )
    val borderGlowAlpha by infiniteTransition.animateFloat(
        initialValue = 0.30f,
        targetValue = 0.70f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "border_glow_alpha"
    )

    val safeRmsDb = if (audioRmsDb.isNaN() || audioRmsDb.isInfinite()) 0f else audioRmsDb
    AnimatedVisibility(
        visible = isActivelyListening,
        enter = fadeIn(tween(180)) + expandVertically(tween(180)),
        exit = fadeOut(tween(180)) + shrinkVertically(tween(180)),
        modifier = modifier
    ) {
        val displayPhrase = activeWakePhrase.trim().ifBlank { "Hey Gemini" }
        val statusLabel = if (lastHeardText.isNotBlank()) {
            "Heard: \"${lastHeardText.trim()}\""
        } else {
            "Listening for \"$displayPhrase\""
        }

        Surface(
            onClick = { onClick?.invoke() },
            enabled = onClick != null,
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.90f),
            tonalElevation = 4.dp,
            shadowElevation = 3.dp,
            border = androidx.compose.foundation.BorderStroke(
                width = 1.dp,
                color = Color(0xFF38BDF8).copy(alpha = borderGlowAlpha)
            ),
            modifier = Modifier
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .testTag("active_wake_word_listening_overlay")
        ) {
            Row(
                modifier = Modifier
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Pulsing sonar beacon
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .testTag("active_wake_word_pulse_dot"),
                    contentAlignment = Alignment.Center
                ) {
                    Canvas(modifier = Modifier.size(14.dp)) {
                        if (size.minDimension <= 1f) return@Canvas
                        drawCircle(
                            color = Color(0xFF38BDF8).copy(alpha = pulseAlpha),
                            radius = (size.minDimension / 2f) * pulseScale
                        )
                        drawCircle(
                            color = Color(0xFF10B981),
                            radius = size.minDimension * 0.28f
                        )
                    }
                }

                // Live spring-physics mini waveform
                VoiceWaveformVisualizer(
                    isListening = isActivelyListening,
                    audioRmsDb = safeRmsDb,
                    barCount = 7,
                    height = 14.dp,
                    modifier = Modifier.width(32.dp)
                )

                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 11.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("active_wake_word_overlay_label")
                )
            }
        }
    }
}

/**
 * Animated visual indicator in the UI that displays a dual-ring concentric sonar animation,
 * a dynamically scaled microphone icon, and a real-time audio waveform equalizer when the
 * microphone is active and listening for the wake word.
 */
@Composable
fun MicrophoneWakeWordListeningIndicator(
    isMicrophoneActiveAndListening: Boolean,
    activeWakePhrase: String = "Hey Gemini",
    audioRmsDb: Float = 0f,
    lastHeardText: String = "",
    hideWhenInactive: Boolean = true,
    onToggleMicrophone: (() -> Unit)? = null,
    testTag: String = "microphone_wake_word_listening_indicator",
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "mic_wake_indicator_transition")

    // Primary outer concentric ripple ring
    val primaryRippleProgress by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "primary_ripple_progress"
    )

    // Secondary staggered concentric ripple ring
    val secondaryRippleProgress by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, delayMillis = 750, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "secondary_ripple_progress"
    )

    val safeRmsDb = if (audioRmsDb.isNaN() || audioRmsDb.isInfinite()) 0f else audioRmsDb
    // Breathing microphone icon scale modulated by live audioRmsDb energy
    val normalizedRms = remember(isMicrophoneActiveAndListening, safeRmsDb) {
        if (!isMicrophoneActiveAndListening) 0f else ((safeRmsDb + 2f) / 12f).coerceIn(0.05f, 1f)
    }
    val smoothedRms by animateFloatAsState(
        targetValue = normalizedRms,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioLowBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "mic_indicator_rms"
    )
    val ambientBreathing by infiniteTransition.animateFloat(
        initialValue = 0.96f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "mic_ambient_breathing"
    )

    val shouldShow = isMicrophoneActiveAndListening || !hideWhenInactive

    AnimatedVisibility(
        visible = shouldShow,
        enter = fadeIn(tween(180)) + expandVertically(tween(180)),
        exit = fadeOut(tween(180)) + shrinkVertically(tween(180)),
        modifier = modifier
    ) {
        val displayPhrase = activeWakePhrase.trim().ifBlank { "Hey Gemini" }
        val activeColor = Color(0xFF10B981)
        val accentCyan = Color(0xFF38BDF8)

        Surface(
            onClick = { onToggleMicrophone?.invoke() },
            enabled = onToggleMicrophone != null,
            shape = RoundedCornerShape(16.dp),
            color = if (isMicrophoneActiveAndListening) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
            },
            border = androidx.compose.foundation.BorderStroke(
                width = 1.dp,
                color = if (isMicrophoneActiveAndListening) {
                    activeColor.copy(alpha = 0.55f + smoothedRms * 0.35f)
                } else {
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                }
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .testTag(testTag)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    // Animated dual-ring concentric sonar + Microphone icon
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .testTag("${testTag}_ripple_box"),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isMicrophoneActiveAndListening) {
                            Canvas(
                                modifier = Modifier
                                    .size(34.dp)
                                    .testTag("${testTag}_ripple_canvas")
                            ) {
                                val maxRadius = size.minDimension / 2f
                                val r1 = maxRadius * (0.45f + 0.55f * primaryRippleProgress)
                                val a1 = (1f - primaryRippleProgress) * (0.55f + smoothedRms * 0.30f)
                                drawCircle(
                                    color = activeColor.copy(alpha = a1.coerceIn(0f, 1f)),
                                    radius = r1,
                                    style = Stroke(width = 2.dp.toPx())
                                )

                                val r2 = maxRadius * (0.45f + 0.55f * secondaryRippleProgress)
                                val a2 = (1f - secondaryRippleProgress) * (0.45f + smoothedRms * 0.25f)
                                drawCircle(
                                    color = accentCyan.copy(alpha = a2.coerceIn(0f, 1f)),
                                    radius = r2,
                                    style = Stroke(width = 1.5.dp.toPx())
                                )
                            }
                        }

                        val iconScale = if (isMicrophoneActiveAndListening) {
                            ambientBreathing + (smoothedRms * 0.18f)
                        } else {
                            1f
                        }

                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .scale(iconScale)
                                .clip(CircleShape)
                                .background(
                                    if (isMicrophoneActiveAndListening) {
                                        Brush.linearGradient(listOf(activeColor, accentCyan))
                                    } else {
                                        Brush.linearGradient(
                                            listOf(
                                                MaterialTheme.colorScheme.outline,
                                                MaterialTheme.colorScheme.outlineVariant
                                            )
                                        )
                                    }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isMicrophoneActiveAndListening) Icons.Default.Mic else Icons.Default.MicOff,
                                contentDescription = if (isMicrophoneActiveAndListening) {
                                    "Microphone active and listening for wake word"
                                } else {
                                    "Microphone inactive"
                                },
                                tint = Color.White,
                                modifier = Modifier
                                    .size(14.dp)
                                    .testTag("${testTag}_icon")
                            )
                        }
                    }

                    androidx.compose.foundation.layout.Column(
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = if (isMicrophoneActiveAndListening) {
                                "Microphone Active • Listening for \"$displayPhrase\""
                            } else {
                                "Microphone Standby • Wake Word Paused"
                            },
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = if (isMicrophoneActiveAndListening) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("${testTag}_label")
                        )
                        Text(
                            text = when {
                                !isMicrophoneActiveAndListening -> "Tap to enable hands-free wake-word listening"
                                lastHeardText.isNotBlank() -> "Heard: \"${lastHeardText.trim()}\""
                                else -> "Say \"$displayPhrase\" to trigger the Gemini assistant"
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            color = if (isMicrophoneActiveAndListening) {
                                activeColor
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("${testTag}_subtext")
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                // Live animated multi-bar waveform equalizer
                VoiceWaveformVisualizer(
                    isListening = isMicrophoneActiveAndListening,
                    audioRmsDb = audioRmsDb,
                    barCount = 9,
                    height = 22.dp,
                    modifier = Modifier
                        .width(48.dp)
                        .testTag("${testTag}_waveform")
                )
            }
        }
    }
}

/**
 * Visual pulse animation that triggers on the screen when the app is actively listening for the
 * wake word to provide immediate feedback to the user.
 *
 * Renders a multi-ring expanding sonar pulse and top-edge ambient aura modulated in real time by
 * [audioRmsDb] whenever [isActivelyListening] is `true`.
 */
@Composable
fun WakeWordScreenPulseAnimation(
    isActivelyListening: Boolean,
    activeWakePhrase: String = "Hey Gemini",
    audioRmsDb: Float = 0f,
    pollingIntervalMs: Long = 60L,
    testTag: String = "wake_word_screen_pulse_animation",
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "screen_pulse_transition")
    val wave1 by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "screen_pulse_wave_1"
    )
    val wave2 by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, delayMillis = 530, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "screen_pulse_wave_2"
    )
    val wave3 by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, delayMillis = 1060, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "screen_pulse_wave_3"
    )
    val edgeGlowAlpha by infiniteTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.72f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 950, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "screen_pulse_edge_glow"
    )

    val safeRmsDb = if (audioRmsDb.isNaN() || audioRmsDb.isInfinite()) 0f else audioRmsDb
    val rmsBoost by animateFloatAsState(
        targetValue = if (isActivelyListening) (safeRmsDb / 10f).coerceIn(0f, 1f) else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioLowBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "screen_pulse_rms_boost"
    )

    AnimatedVisibility(
        visible = isActivelyListening,
        enter = fadeIn(tween(180)) + expandVertically(tween(180)),
        exit = fadeOut(tween(180)) + shrinkVertically(tween(180)),
        modifier = modifier
    ) {
        val displayPhrase = activeWakePhrase.trim().ifBlank { "Hey Gemini" }
        val emerald = Color(0xFF10B981)
        val cyan = Color(0xFF38BDF8)

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(
                            emerald.copy(alpha = 0.14f + 0.10f * edgeGlowAlpha),
                            cyan.copy(alpha = 0.18f + 0.12f * rmsBoost),
                            emerald.copy(alpha = 0.14f + 0.10f * edgeGlowAlpha)
                        )
                    )
                )
                .border(
                    width = 1.dp,
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            emerald.copy(alpha = edgeGlowAlpha),
                            cyan.copy(alpha = (edgeGlowAlpha + 0.15f).coerceAtMost(1f)),
                            emerald.copy(alpha = edgeGlowAlpha)
                        )
                    ),
                    shape = RoundedCornerShape(14.dp)
                )
                .padding(horizontal = 12.dp, vertical = 7.dp)
                .testTag(testTag)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .testTag("${testTag}_canvas_box"),
                        contentAlignment = Alignment.Center
                    ) {
                        Canvas(
                            modifier = Modifier
                                .size(28.dp)
                                .testTag("${testTag}_canvas")
                        ) {
                            val maxRadius = (size.minDimension / 2f) * (1f + rmsBoost * 0.2f)
                            listOf(wave1 to emerald, wave2 to cyan, wave3 to emerald).forEach { (progress, ringColor) ->
                                val radius = maxRadius * (0.30f + 0.70f * progress)
                                val alpha = ((1f - progress) * (0.65f + 0.25f * rmsBoost)).coerceIn(0f, 1f)
                                drawCircle(
                                    color = ringColor.copy(alpha = alpha),
                                    radius = radius,
                                    style = Stroke(width = 1.8.dp.toPx())
                                )
                            }
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colors = listOf(
                                        Color(0xFFA7F3D0),
                                        emerald
                                    )
                                ),
                                radius = size.minDimension * (0.20f + 0.06f * rmsBoost)
                            )
                        }
                    }

                    androidx.compose.foundation.layout.Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Screen Pulse Active • Listening for \"$displayPhrase\"",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("${testTag}_label")
                        )
                        Text(
                            text = "Immediate visual feedback • ${pollingIntervalMs}ms wake-word polling cadence",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            color = emerald,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("${testTag}_subtext")
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    VoiceWaveformVisualizer(
                        isListening = isActivelyListening,
                        audioRmsDb = safeRmsDb,
                        barCount = 10,
                        height = 16.dp,
                        modifier = Modifier
                            .width(44.dp)
                            .testTag("${testTag}_waveform")
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = emerald.copy(alpha = 0.16f),
                        border = androidx.compose.foundation.BorderStroke(1.dp, emerald.copy(alpha = 0.45f))
                    ) {
                        Text(
                            text = "LIVE PULSE",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 9.sp
                            ),
                            color = emerald,
                            modifier = Modifier
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                                .testTag("${testTag}_badge")
                        )
                    }
                }
            }
        }
    }
}

/**
 * Custom status widget with a subtle glowing animation that indicates the wake word listener and
 * notification icon are active and listening, while also displaying the current wake-word polling
 * cadence (`60ms` active vs `450ms` screen-off battery saver).
 */
@Composable
fun WakeWordGlowingStatusWidget(
    isActivelyListening: Boolean,
    activeWakePhrase: String = "Hey Gemini",
    screenOffBatterySaverEnabled: Boolean = false,
    pollingIntervalMs: Long = 60L,
    hideWhenInactive: Boolean = false,
    onToggleBatterySaver: (() -> Unit)? = null,
    testTag: String = "wake_word_glowing_status_widget",
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "glowing_widget_transition")
    val glowAlpha by infiniteTransition.animateFloat(
        initialValue = 0.28f,
        targetValue = 0.85f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1250, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "widget_glow_alpha"
    )
    val haloScale by infiniteTransition.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.24f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1250, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "widget_halo_scale"
    )

    val shouldDisplay = isActivelyListening || !hideWhenInactive
    AnimatedVisibility(
        visible = shouldDisplay,
        enter = fadeIn(tween(160)) + expandVertically(tween(160)),
        exit = fadeOut(tween(160)) + shrinkVertically(tween(160)),
        modifier = modifier
    ) {
        val displayPhrase = activeWakePhrase.trim().ifBlank { "Hey Gemini" }
        val emerald = Color(0xFF10B981)
        val cyan = Color(0xFF38BDF8)

        Surface(
            onClick = { onToggleBatterySaver?.invoke() },
            enabled = onToggleBatterySaver != null,
            shape = RoundedCornerShape(14.dp),
            color = if (isActivelyListening) {
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.30f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.40f)
            },
            border = androidx.compose.foundation.BorderStroke(
                width = 1.dp,
                color = if (isActivelyListening) {
                    emerald.copy(alpha = glowAlpha.coerceIn(0.30f, 0.85f))
                } else {
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                }
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(testTag)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .testTag("${testTag}_halo"),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isActivelyListening) {
                            Canvas(modifier = Modifier.size(30.dp)) {
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        colors = listOf(
                                            emerald.copy(alpha = glowAlpha * 0.70f),
                                            cyan.copy(alpha = glowAlpha * 0.35f),
                                            Color.Transparent
                                        )
                                    ),
                                    radius = (size.minDimension / 2f) * haloScale
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isActivelyListening) {
                                        Brush.linearGradient(listOf(emerald, cyan))
                                    } else {
                                        Brush.linearGradient(
                                            listOf(
                                                MaterialTheme.colorScheme.outline,
                                                MaterialTheme.colorScheme.outlineVariant
                                            )
                                        )
                                    }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isActivelyListening) Icons.Default.Mic else Icons.Default.MicOff,
                                contentDescription = if (isActivelyListening) {
                                    "Glowing wake word listener active"
                                } else {
                                    "Wake word listener standby"
                                },
                                tint = Color.White,
                                modifier = Modifier
                                    .size(12.dp)
                                    .testTag("${testTag}_icon")
                            )
                        }
                    }

                    androidx.compose.foundation.layout.Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isActivelyListening) {
                                "Glowing Listener Active • \"$displayPhrase\""
                            } else {
                                "Wake Listener Standby"
                            },
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("${testTag}_label")
                        )
                        Text(
                            text = if (screenOffBatterySaverEnabled) {
                                "Notification icon glowing • Screen-Off Battery Saver enabled (450ms off / ${pollingIntervalMs}ms now)"
                            } else {
                                "Notification icon glowing • Full-speed ${pollingIntervalMs}ms wake polling"
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            color = if (isActivelyListening) emerald else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("${testTag}_subtext")
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (screenOffBatterySaverEnabled) {
                        cyan.copy(alpha = 0.16f)
                    } else {
                        emerald.copy(alpha = 0.15f)
                    }
                ) {
                    Text(
                        text = if (screenOffBatterySaverEnabled) {
                            "SAVER 450ms"
                        } else {
                            "${pollingIntervalMs}ms POLL"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp
                        ),
                        color = if (screenOffBatterySaverEnabled) cyan else emerald,
                        modifier = Modifier
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                            .testTag("${testTag}_polling_badge")
                    )
                }
            }
        }
    }
}

/**
 * A subtle, non-intrusive floating visual indicator (pulse or color shift) that confirms
 * the app wake word is responding and makes it reactive to voice wake word activation.
 * Not constant — appears and pulses only when actively reacting to voice input or wake activation.
 */
@Composable
fun SubtleWakeWordRespondingIndicator(
    isActivelyListening: Boolean,
    audioRmsDb: Float = 0f,
    isWakeWordResponding: Boolean = false,
    testTag: String = "subtle_wake_word_responding_indicator",
    modifier: Modifier = Modifier
) {
    val isResponding = isActivelyListening && (audioRmsDb > 1.8f || isWakeWordResponding)
    val infiniteTransition = rememberInfiniteTransition(label = "subtle_responding_pulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.85f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 750, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "subtle_pulse_alpha"
    )
    val colorShift by infiniteTransition.animateColor(
        initialValue = Color(0xFF10B981), // Emerald
        targetValue = Color(0xFF38BDF8),  // Cyan
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "subtle_color_shift"
    )

    AnimatedVisibility(
        visible = isResponding,
        enter = fadeIn(tween(140)) + scaleIn(initialScale = 0.85f, animationSpec = tween(140)),
        exit = fadeOut(tween(180)) + scaleOut(targetScale = 0.9f, animationSpec = tween(180)),
        modifier = modifier
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = colorShift.copy(alpha = 0.16f),
            border = BorderStroke(1.dp, colorShift.copy(alpha = pulseAlpha)),
            shadowElevation = 3.dp,
            modifier = Modifier.testTag(testTag)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(colorShift)
                )
                Text(
                    text = "Wake Responding",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp
                    ),
                    color = colorShift
                )
            }
        }
    }
}



