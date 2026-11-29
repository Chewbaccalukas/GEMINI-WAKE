package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.haptics.HapticFeedbackManager
import com.example.haptics.HapticLightConfig
import com.example.haptics.HapticLightPreferenceRepository
import com.example.haptics.HapticManager
import com.example.haptics.LightBorderSurfaceTarget
import com.example.voice.AudioStateMediator
import com.example.voice.VoiceActivityState

val GemiLightBorderActiveKey = SemanticsPropertyKey<Boolean>("GemiLightBorderActive")
var SemanticsPropertyReceiver.gemiLightBorderActive by GemiLightBorderActiveKey

val GemiLightBorderColorHexKey = SemanticsPropertyKey<String>("GemiLightBorderColorHex")
var SemanticsPropertyReceiver.gemiLightBorderColorHex by GemiLightBorderColorHexKey

val GemiLightBorderBrightnessKey = SemanticsPropertyKey<Float>("GemiLightBorderBrightness")
var SemanticsPropertyReceiver.gemiLightBorderBrightness by GemiLightBorderBrightnessKey

val GemiLightBorderPulsingKey = SemanticsPropertyKey<Boolean>("GemiLightBorderPulsing")
var SemanticsPropertyReceiver.gemiLightBorderPulsing by GemiLightBorderPulsingKey

/**
 * Non-intrusive, zero-layout-shift luminous border & subtle voice-capture halo for Gemi UI surfaces.
 *
 * Renders strictly in Compose drawing phases ([drawBehind] + [drawWithContent]) so element
 * measurements, bounds, paddings, and >= 48.dp touch targets never shift by a single pixel.
 *
 * Synchronizes border glow brightness and halo spread with [HapticManager.liveHapticMagnitude]
 * whenever wake-word detection or tactile feedback fires.
 */
fun Modifier.gemiLightBorder(
    surfaceTarget: LightBorderSurfaceTarget,
    cornerRadius: Dp = 16.dp,
    strokeWidth: Dp = 1.5.dp,
    isCircle: Boolean = false,
    accentOverride: Color? = null,
    configOverride: HapticLightConfig? = null,
    voiceStateOverride: VoiceActivityState? = null
): Modifier = composed {
    val persistedConfig by HapticLightPreferenceRepository.configState.collectAsState()
    val liveVoiceState by AudioStateMediator.voiceActivityState.collectAsState()
    val livePulse by HapticFeedbackManager.activeLightPulse.collectAsState()
    val rawHapticMag by HapticManager.liveHapticMagnitude.collectAsState()
    val syncedHapticMag by animateFloatAsState(
        targetValue = rawHapticMag.coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 400f),
        label = "gemi_border_haptic_sync_${surfaceTarget.id}"
    )

    val config = configOverride ?: persistedConfig
    val voiceState = voiceStateOverride ?: liveVoiceState
    val borderEnabled = config.isLightBorderActiveFor(surfaceTarget)

    if (!borderEnabled) {
        this.semantics {
            gemiLightBorderActive = false
            gemiLightBorderColorHex = config.activeLightColor.colorHex
            gemiLightBorderBrightness = 0f
            gemiLightBorderPulsing = false
        }
    } else {
        val targetColor = accentOverride ?: config.activeLightColor.color
        val animatedColor by animateColorAsState(
            targetValue = targetColor,
            animationSpec = tween(durationMillis = 260),
            label = "gemi_light_border_color_${surfaceTarget.id}"
        )

        val isVoiceCaptureActive = voiceState == VoiceActivityState.LISTENING ||
            voiceState == VoiceActivityState.DICTATING
        val isPulsing = (config.lightBorderPulseOnVoice && isVoiceCaptureActive) || syncedHapticMag > 0.05f
        val brightness = (config.effectiveLightBrightness + syncedHapticMag * 0.28f).coerceIn(0.15f, 1.0f)

        val basePulseFraction = if (config.lightBorderPulseOnVoice && isVoiceCaptureActive) {
            val infiniteTransition = rememberInfiniteTransition(
                label = "gemi_light_border_pulse_${surfaceTarget.id}"
            )
            val animatedPulse by infiniteTransition.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "gemi_light_border_pulse_fraction"
            )
            animatedPulse
        } else if (livePulse.isPulsing && livePulse.brightness > 0f) {
            0.35f
        } else {
            0f
        }
        val pulseFraction = maxOf(basePulseFraction, syncedHapticMag)

        val edgeAlpha = ((0.38f + 0.44f * brightness) + (0.18f * pulseFraction)).coerceIn(0.15f, 0.98f)
        val haloAlpha = ((0.12f + 0.18f * brightness) + (0.20f * pulseFraction)).coerceIn(0.05f, 0.54f)

        this
            .semantics {
                gemiLightBorderActive = true
                gemiLightBorderColorHex = config.activeLightColor.colorHex
                gemiLightBorderBrightness = brightness
                gemiLightBorderPulsing = isPulsing
            }
            .drawBehind {
                val haloSpreadPx = (3.5.dp + (3.2.dp * pulseFraction)).toPx()
                if (size.width <= 0f || size.height <= 0f) return@drawBehind
                val haloBrush = Brush.linearGradient(
                    colors = listOf(
                        animatedColor.copy(alpha = haloAlpha),
                        animatedColor.copy(alpha = haloAlpha * 0.55f),
                        animatedColor.copy(alpha = haloAlpha)
                    )
                )
                if (isCircle) {
                    val radius = (size.minDimension * 0.5f) + haloSpreadPx * 0.5f
                    drawCircle(
                        brush = haloBrush,
                        radius = radius,
                        center = center,
                        style = Stroke(width = haloSpreadPx)
                    )
                } else {
                    val cornerPx = cornerRadius.toPx()
                    drawRoundRect(
                        brush = haloBrush,
                        topLeft = Offset(-haloSpreadPx * 0.35f, -haloSpreadPx * 0.35f),
                        size = Size(
                            width = size.width + haloSpreadPx * 0.70f,
                            height = size.height + haloSpreadPx * 0.70f
                        ),
                        cornerRadius = CornerRadius(cornerPx + haloSpreadPx * 0.35f, cornerPx + haloSpreadPx * 0.35f),
                        style = Stroke(width = haloSpreadPx * 0.85f)
                    )
                }
            }
            .drawWithContent {
                drawContent()
                if (size.width <= 0f || size.height <= 0f) return@drawWithContent
                val strokePx = (strokeWidth + (0.8.dp * syncedHapticMag)).toPx()
                val halfStroke = strokePx * 0.5f
                val borderBrush = Brush.linearGradient(
                    colors = listOf(
                        animatedColor.copy(alpha = edgeAlpha),
                        Color.White.copy(alpha = edgeAlpha * (0.28f + 0.24f * pulseFraction)),
                        animatedColor.copy(alpha = edgeAlpha * 0.88f)
                    )
                )
                if (isCircle) {
                    val radius = (size.minDimension * 0.5f - halfStroke).coerceAtLeast(1f)
                    drawCircle(
                        brush = borderBrush,
                        radius = radius,
                        center = center,
                        style = Stroke(width = strokePx)
                    )
                } else {
                    val cornerPx = (cornerRadius.toPx() - halfStroke).coerceAtLeast(0f)
                    drawRoundRect(
                        brush = borderBrush,
                        topLeft = Offset(halfStroke, halfStroke),
                        size = Size(
                            width = (size.width - strokePx).coerceAtLeast(1f),
                            height = (size.height - strokePx).coerceAtLeast(1f)
                        ),
                        cornerRadius = CornerRadius(cornerPx, cornerPx),
                        style = Stroke(width = strokePx)
                    )
                }
            }
    }
}

@Composable
fun rememberGemiLightBorderColor(
    surfaceTarget: LightBorderSurfaceTarget
): Color? {
    val config by HapticLightPreferenceRepository.configState.collectAsState()
    if (!config.isLightBorderActiveFor(surfaceTarget)) return null
    val animated by animateColorAsState(
        targetValue = config.activeLightColor.color,
        animationSpec = tween(durationMillis = 260),
        label = "gemi_border_tint_${surfaceTarget.id}"
    )
    return animated.copy(alpha = (0.45f + 0.50f * config.effectiveLightBrightness).coerceIn(0.25f, 0.96f))
}
