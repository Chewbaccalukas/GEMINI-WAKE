package com.example.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * Semantics key exposed for deterministic Robolectric verification of the wake-word
 * listening ambient glow ring without mutating layout bounds or sibling trees.
 */
val WakeWordAmbientGlowActiveKey = SemanticsPropertyKey<Boolean>("WakeWordAmbientGlowActive")
var SemanticsPropertyReceiver.wakeWordAmbientGlowActive by WakeWordAmbientGlowActiveKey

/**
 * Draws a subtle, zero-layout-shift pulsing dazzler ambient glow ring behind a composer
 * microphone button whenever Gemi is actively listening for the wake word.
 *
 * Uses [Modifier.drawBehind] exclusively so existing button dimensions, paddings, and
 * 48dp touch targets never shift by even a single pixel.
 */
fun Modifier.wakeWordListeningAmbientGlow(
    enabled: Boolean,
    accentColor: Color
): Modifier = composed {
    if (!enabled) {
        this.semantics { wakeWordAmbientGlowActive = false }
    } else {
        val transition = rememberInfiniteTransition(label = "wake_word_mic_ambient_dazzler")
        val pulse by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2200, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "wake_mic_glow_pulse"
        )
        val shimmerAngle by transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 5400, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "wake_mic_dazzler_angle"
        )

        this
            .semantics { wakeWordAmbientGlowActive = true }
            .drawBehind {
                val baseRadius = size.minDimension * 0.5f
                if (baseRadius <= 0f) return@drawBehind
                val haloRadius = baseRadius * (1.14f + 0.24f * pulse)
                val ringRadius = baseRadius * (1.05f + 0.10f * pulse)

                // 1. Soft breathing radial ambient aura
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            accentColor.copy(alpha = 0.26f + 0.16f * pulse),
                            accentColor.copy(alpha = 0.10f + 0.08f * pulse),
                            Color.Transparent
                        ),
                        center = center,
                        radius = haloRadius
                    ),
                    radius = haloRadius,
                    center = center
                )

                // 2. Subtle luminous breathing ring
                drawCircle(
                    color = accentColor.copy(alpha = 0.34f + 0.34f * pulse),
                    radius = ringRadius,
                    center = center,
                    style = Stroke(width = 1.35.dp.toPx())
                )

                // 3. Rotating dazzler specular glint along the ring
                rotate(degrees = shimmerAngle, pivot = center) {
                    drawCircle(
                        brush = Brush.sweepGradient(
                            0.00f to Color.Transparent,
                            0.10f to accentColor.copy(alpha = 0.55f + 0.25f * pulse),
                            0.18f to Color.White.copy(alpha = 0.42f + 0.22f * pulse),
                            0.26f to accentColor.copy(alpha = 0.30f),
                            0.40f to Color.Transparent,
                            1.00f to Color.Transparent,
                            center = center
                        ),
                        radius = ringRadius,
                        center = center,
                        style = Stroke(width = 1.75.dp.toPx())
                    )
                    val glintOffset = Offset(center.x + ringRadius, center.y)
                    drawCircle(
                        color = Color.White.copy(alpha = 0.52f + 0.30f * pulse),
                        radius = 1.6.dp.toPx(),
                        center = glintOffset
                    )
                }
            }
    }
}
