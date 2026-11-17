package com.example.ui.components

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Flare
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.util.DazzlerWaveIntensity
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * Cyber-AMOLED Specular Palette Constants for the Chat Response Dazzler Pulse Ring:
 * - Pure Black (`#000000`) AMOLED micro-contrast perimeter bed
 * - Electric Cyan (`#00E5FF`)
 * - Neon Violet (`#B388FF`)
 * - Soft White-Gold Specular Glint (`#FFF8E1`) at the wave crest
 */
val CyberAmoledBlack = Color(0xFF000000)
val CyberElectricCyan = Color(0xFF00E5FF)
val CyberNeonViolet = Color(0xFFB388FF)
val CyberSpecularWhiteGold = Color(0xFFFFF8E1)

const val CHAT_DAZZLER_COMPLETION_WAVE_DURATION_MS = 1400L

enum class ChatResponseDazzlerPhase {
    IDLE,
    STREAMING,
    COMPLETION_WAVE
}

val ChatResponseDazzlerPhaseKey = SemanticsPropertyKey<String>("ChatResponseDazzlerPhase")
var SemanticsPropertyReceiver.chatResponseDazzlerPhase by ChatResponseDazzlerPhaseKey

val ChatResponseDazzlerReducedMotionKey = SemanticsPropertyKey<Boolean>("ChatResponseDazzlerReducedMotion")
var SemanticsPropertyReceiver.chatResponseDazzlerReducedMotion by ChatResponseDazzlerReducedMotionKey

val ChatResponseDazzlerIntensityKey = SemanticsPropertyKey<String>("ChatResponseDazzlerIntensity")
var SemanticsPropertyReceiver.chatResponseDazzlerIntensity by ChatResponseDazzlerIntensityKey

val ChatResponseDazzlerCornerRadiusPxKey = SemanticsPropertyKey<Float>("ChatResponseDazzlerCornerRadiusPx")
var SemanticsPropertyReceiver.chatResponseDazzlerCornerRadiusPx by ChatResponseDazzlerCornerRadiusPxKey

/**
 * Evaluates whether Android's system reduced-motion / remove-animations accessibility setting
 * (`ValueAnimator.getDurationScale() == 0f`) is currently active, with an optional override
 * for deterministic JVM Robolectric verification.
 */
fun isSystemReducedMotionActive(reducedMotionOverride: Boolean? = null): Boolean {
    if (reducedMotionOverride != null) return reducedMotionOverride
    return runCatching { ValueAnimator.getDurationScale() == 0f }.getOrDefault(false)
}

/**
 * Computes the adaptive viewport-matched corner radius in pixels for a given container [Size],
 * scaling cleanly across Samsung Galaxy Note 20 5G portrait (`412x915dp`), multi-window split-screen,
 * and Lenovo IdeaTab Gen 2 landscape (`1280x800dp` / `800x1280dp`) with zero overflow.
 */
fun resolveViewportMatchedCornerRadiusPx(
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    maxCornerPx: Float,
    minCornerPx: Float
): Float {
    val minDim = min(viewportWidthPx, viewportHeightPx)
    if (minDim <= 0f) return 0f
    return min(maxCornerPx, minDim * 0.045f)
        .coerceAtLeast(min(minCornerPx, minDim * 0.25f))
}

/**
 * Non-blocking, zero-layout-shift message viewport container that frames the active chat message
 * window with a subtle Cyber-AMOLED Specular wave-animation pulse ring:
 * - Illuminates smoothly while `isGenerating || streamingText != null` ([ChatResponseDazzlerPhase.STREAMING]).
 * - Transitions into a single graceful ~1.4s completion wave ([ChatResponseDazzlerPhase.COMPLETION_WAVE])
 *   when an active model reply finishes in the current session, never firing on initial chat load
 *   or older-history pagination.
 * - Honors Android reduced-motion settings (`ValueAnimator.getDurationScale() == 0f`) by rendering a
 *   clean static subtle perimeter glow during streaming without continuous rotation or post-reply motion.
 * - Clips strictly inside the message viewport bounds (`Modifier.clipToBounds()`) so zero pixels ever
 *   overlap the top bar, collapsible banners, or bottom composer.
 */
@Composable
fun ChatResponseDazzlerViewportBox(
    chatId: Long,
    isGenerating: Boolean,
    streamingText: String?,
    latestAssistantMessageId: Long? = null,
    isLoadingOlder: Boolean = false,
    enabled: Boolean = true,
    intensity: DazzlerWaveIntensity = DazzlerWaveIntensity.SUBTLE,
    reducedMotionOverride: Boolean? = null,
    hapticEnabled: Boolean = false,
    isQuietMode: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val context = LocalContext.current
    val isReducedMotion = isSystemReducedMotionActive(reducedMotionOverride)
    val isActivelyStreaming = isGenerating || streamingText != null

    var wasStreamingInSession by remember(chatId) { mutableStateOf(isActivelyStreaming) }
    var baselineAssistantMsgId by remember(chatId) { mutableLongStateOf(latestAssistantMessageId ?: -1L) }
    var hasInitializedBaseline by remember(chatId) { mutableStateOf(false) }
    var isCompletionWaveActive by remember(chatId) { mutableStateOf(false) }
    var completionWaveTriggerSeq by remember(chatId) { mutableLongStateOf(0L) }
    val completionProgress = remember(chatId) { Animatable(0f) }

    // Disable active completion wave immediately if user toggles dazzler off or enables reduced motion
    LaunchedEffect(enabled, isReducedMotion) {
        if (!enabled || isReducedMotion) {
            isCompletionWaveActive = false
            completionProgress.snapTo(0f)
        }
    }

    // Track active -> finished streaming edge scoped strictly to this chatId
    LaunchedEffect(chatId, isActivelyStreaming, enabled, isReducedMotion) {
        if (!enabled) {
            wasStreamingInSession = false
            isCompletionWaveActive = false
            return@LaunchedEffect
        }
        if (isActivelyStreaming) {
            wasStreamingInSession = true
            isCompletionWaveActive = false
        } else if (wasStreamingInSession) {
            wasStreamingInSession = false
            if (!isReducedMotion) {
                isCompletionWaveActive = true
                completionWaveTriggerSeq += 1L
            } else {
                isCompletionWaveActive = false
            }
        }
    }

    // Also catch ultra-fast non-streaming model turns arriving while chatId is already open
    // (ignoring initial chat entry and older-history keyset pagination)
    LaunchedEffect(chatId, latestAssistantMessageId, isLoadingOlder) {
        val currentId = latestAssistantMessageId ?: -1L
        if (!hasInitializedBaseline) {
            baselineAssistantMsgId = currentId
            hasInitializedBaseline = true
            return@LaunchedEffect
        }
        if (isLoadingOlder) {
            if (currentId > baselineAssistantMsgId) {
                baselineAssistantMsgId = currentId
            }
            return@LaunchedEffect
        }
        if (currentId > baselineAssistantMsgId && baselineAssistantMsgId >= -1L) {
            val previousBaseline = baselineAssistantMsgId
            baselineAssistantMsgId = currentId
            if (enabled && !isReducedMotion && !isActivelyStreaming && !isCompletionWaveActive && previousBaseline != currentId) {
                isCompletionWaveActive = true
                completionWaveTriggerSeq += 1L
            }
        }
    }

    // Drive single-shot 1,400ms completion wave progress (0f -> 1f) and settle cleanly back to IDLE
    LaunchedEffect(chatId, completionWaveTriggerSeq) {
        if (completionWaveTriggerSeq <= 0L || !isCompletionWaveActive) return@LaunchedEffect
        if (isReducedMotion || !enabled) {
            isCompletionWaveActive = false
            return@LaunchedEffect
        }
        completionProgress.snapTo(0f)
        completionProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = CHAT_DAZZLER_COMPLETION_WAVE_DURATION_MS.toInt(),
                easing = FastOutSlowInEasing
            )
        )
        isCompletionWaveActive = false
        completionProgress.snapTo(0f)
    }

    val effectivePhase = when {
        !enabled -> ChatResponseDazzlerPhase.IDLE
        isActivelyStreaming -> ChatResponseDazzlerPhase.STREAMING
        isCompletionWaveActive && !isReducedMotion -> ChatResponseDazzlerPhase.COMPLETION_WAVE
        else -> ChatResponseDazzlerPhase.IDLE
    }

    // Subtle low-frequency tactile pulse synced to the 1,600ms wave crest while streaming
    LaunchedEffect(chatId, effectivePhase, hapticEnabled, isReducedMotion, isQuietMode, intensity) {
        if (effectivePhase == ChatResponseDazzlerPhase.STREAMING &&
            hapticEnabled &&
            !isReducedMotion &&
            !isQuietMode
        ) {
            delay(400L)
            while (true) {
                com.example.voice.AudioCommandSanitizer.playDazzlerCrestHaptic(
                    context = context,
                    intensity = intensity,
                    isReducedMotion = isReducedMotion,
                    isQuietMode = isQuietMode
                )
                delay(1600L)
            }
        }
    }

    Box(
        modifier = modifier.clipToBounds()
    ) {
        content()

        if (effectivePhase != ChatResponseDazzlerPhase.IDLE) {
            CyberAmoledPerimeterRingCanvas(
                phase = effectivePhase,
                intensity = intensity,
                isReducedMotion = isReducedMotion,
                completionProgress = completionProgress.value,
                modifier = Modifier
                    .matchParentSize()
                    .testTag("chat_response_dazzler_pulse_ring")
            )
        }
    }
}

/**
 * Pure non-interactive DrawScope canvas rendering the Cyber-AMOLED Specular perimeter pulse ring
 * strictly inside its parent viewport bounds.
 */
@Composable
fun CyberAmoledPerimeterRingCanvas(
    phase: ChatResponseDazzlerPhase,
    intensity: DazzlerWaveIntensity,
    isReducedMotion: Boolean,
    completionProgress: Float = 0f,
    modifier: Modifier = Modifier
) {
    if (phase == ChatResponseDazzlerPhase.IDLE) return

    // Only compose InfiniteTransition when standard motion is allowed
    val sweepAngleDeg: Float
    val waveOscillation: Float
    if (isReducedMotion) {
        sweepAngleDeg = 38f
        waveOscillation = 0.5f
    } else {
        val infiniteTransition = rememberInfiniteTransition(label = "cyber_amoled_chat_dazzler")
        val animatedAngle by infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2800, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "cyber_dazzler_sweep_angle"
        )
        val animatedWavePhase by infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1600, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "cyber_dazzler_wave_phase"
        )
        sweepAngleDeg = if (phase == ChatResponseDazzlerPhase.COMPLETION_WAVE) {
            (animatedAngle + completionProgress * 160f) % 360f
        } else {
            animatedAngle
        }
        waveOscillation = 0.5f + 0.5f * sin(animatedWavePhase)
    }

    val streamingDesc = stringResource(R.string.chat_dazzler_ring_streaming_desc)
    val completionDesc = stringResource(R.string.chat_dazzler_ring_completion_desc)
    val reducedDesc = stringResource(R.string.chat_dazzler_ring_reduced_motion_desc)
    val accessibilityDesc = when {
        isReducedMotion -> reducedDesc
        phase == ChatResponseDazzlerPhase.COMPLETION_WAVE -> completionDesc
        else -> streamingDesc
    }

    val density = LocalDensity.current
    val maxCornerPx = with(density) { 14.dp.toPx() }
    val minCornerPx = with(density) { 6.dp.toPx() }
    var measuredSize by remember { mutableStateOf(IntSize.Zero) }

    Canvas(
        modifier = modifier
            .clipToBounds()
            .onSizeChanged { measuredSize = it }
            .semantics {
                val currentSize = measuredSize
                contentDescription = accessibilityDesc
                chatResponseDazzlerPhase = phase.name
                chatResponseDazzlerReducedMotion = isReducedMotion
                chatResponseDazzlerIntensity = intensity.name
                chatResponseDazzlerCornerRadiusPx = resolveViewportMatchedCornerRadiusPx(
                    viewportWidthPx = currentSize.width.toFloat(),
                    viewportHeightPx = currentSize.height.toFloat(),
                    maxCornerPx = maxCornerPx,
                    minCornerPx = minCornerPx
                )
            }
    ) {
        val w = size.width
        val h = size.height
        if (w <= 4f || h <= 4f) return@Canvas

        val viewportCornerPx = resolveViewportMatchedCornerRadiusPx(
            viewportWidthPx = w,
            viewportHeightPx = h,
            maxCornerPx = 14.dp.toPx(),
            minCornerPx = 6.dp.toPx()
        )

        val viewportClipPath = Path().apply {
            addRoundRect(
                RoundRect(
                    rect = Rect(offset = Offset.Zero, size = Size(w, h)),
                    cornerRadius = CornerRadius(viewportCornerPx, viewportCornerPx)
                )
            )
        }

        // Envelope alpha scales subtly during STREAMING and tapers smoothly to 0f across COMPLETION_WAVE
        val completionFade = if (phase == ChatResponseDazzlerPhase.COMPLETION_WAVE) {
            val crestBoost = sin(completionProgress * PI.toFloat()) * 0.22f
            ((1f - completionProgress).coerceIn(0f, 1f) + crestBoost).coerceIn(0f, 1.15f)
        } else {
            1f
        }
        val scalar = intensity.alphaMultiplier * completionFade
        val outerMarginPx = 1.dp.toPx()

        clipPath(viewportClipPath) {
            // 1. Pure Black (#000000) AMOLED micro-contrast perimeter bed strictly inset inside viewport
            val amoledBedStrokePx = (intensity.coreStrokeDp + 1.4f).dp.toPx()
            val bedInset = outerMarginPx + amoledBedStrokePx * 0.5f
            val bedW = (w - bedInset * 2f).coerceAtLeast(1f)
            val bedH = (h - bedInset * 2f).coerceAtLeast(1f)
            val bedCorner = (viewportCornerPx - bedInset * 0.5f).coerceAtLeast(2f)

            drawRoundRect(
                color = CyberAmoledBlack.copy(alpha = (0.64f * completionFade).coerceIn(0f, 0.82f)),
                topLeft = Offset(bedInset, bedInset),
                size = Size(bedW, bedH),
                cornerRadius = CornerRadius(bedCorner, bedCorner),
                style = Stroke(width = amoledBedStrokePx)
            )

            // 2. Subtle inward-feathered Cyber-AMOLED wave halo (axis-aligned across portrait & tablet viewports)
            val completionRippleExpansion = if (phase == ChatResponseDazzlerPhase.COMPLETION_WAVE) {
                1f + 0.45f * completionProgress
            } else {
                0.85f + 0.30f * waveOscillation
            }
            val haloStrokePx = intensity.haloWidthDp.dp.toPx() * completionRippleExpansion
            val haloInset = outerMarginPx + haloStrokePx * 0.5f
            val haloW = (w - haloInset * 2f).coerceAtLeast(1f)
            val haloH = (h - haloInset * 2f).coerceAtLeast(1f)
            val haloCorner = (viewportCornerPx - haloInset * 0.45f).coerceAtLeast(2f)

            val haloCyanAlpha = (0.14f * scalar).coerceIn(0f, 0.34f)
            val haloVioletAlpha = (0.13f * scalar).coerceIn(0f, 0.32f)
            val haloCrestAlpha = (0.18f * scalar).coerceIn(0f, 0.40f)

            if (isReducedMotion) {
                // Static subtle perimeter glow — zero angular rotation
                drawRoundRect(
                    brush = Brush.sweepGradient(
                        0.00f to CyberElectricCyan.copy(alpha = haloCyanAlpha * 0.85f),
                        0.35f to CyberNeonViolet.copy(alpha = haloVioletAlpha * 0.85f),
                        0.68f to CyberSpecularWhiteGold.copy(alpha = haloCrestAlpha * 0.70f),
                        1.00f to CyberElectricCyan.copy(alpha = haloCyanAlpha * 0.85f),
                        center = center
                    ),
                    topLeft = Offset(haloInset, haloInset),
                    size = Size(haloW, haloH),
                    cornerRadius = CornerRadius(haloCorner, haloCorner),
                    style = Stroke(width = haloStrokePx)
                )
            } else {
                drawRoundRect(
                    brush = buildRotatedCyberSweepBrush(
                        center = center,
                        angleDegrees = sweepAngleDeg,
                        cyanAlpha = haloCyanAlpha,
                        violetAlpha = haloVioletAlpha,
                        crestGoldAlpha = haloCrestAlpha
                    ),
                    topLeft = Offset(haloInset, haloInset),
                    size = Size(haloW, haloH),
                    cornerRadius = CornerRadius(haloCorner, haloCorner),
                    style = Stroke(width = haloStrokePx)
                )
            }

            // 3. Crisp Cyber-AMOLED Specular Perimeter Pulse Ring (#00E5FF -> #B388FF -> #FFF8E1 crest)
            val coreStrokePx = intensity.coreStrokeDp.dp.toPx() *
                if (isReducedMotion) 1f else (0.92f + 0.16f * waveOscillation)
            val coreInset = outerMarginPx + coreStrokePx * 0.5f
            val coreW = (w - coreInset * 2f).coerceAtLeast(1f)
            val coreH = (h - coreInset * 2f).coerceAtLeast(1f)
            val coreCorner = (viewportCornerPx - coreInset * 0.5f).coerceAtLeast(2f)

            val cyanAlpha = (0.58f * scalar).coerceIn(0f, 0.92f)
            val violetAlpha = (0.54f * scalar).coerceIn(0f, 0.88f)
            val crestGoldAlpha = (0.82f * scalar).coerceIn(0f, 0.98f)

            if (isReducedMotion) {
                drawRoundRect(
                    brush = Brush.sweepGradient(
                        0.00f to CyberElectricCyan.copy(alpha = cyanAlpha * 0.72f),
                        0.35f to CyberNeonViolet.copy(alpha = violetAlpha * 0.72f),
                        0.70f to CyberSpecularWhiteGold.copy(alpha = crestGoldAlpha * 0.58f),
                        1.00f to CyberElectricCyan.copy(alpha = cyanAlpha * 0.72f),
                        center = center
                    ),
                    topLeft = Offset(coreInset, coreInset),
                    size = Size(coreW, coreH),
                    cornerRadius = CornerRadius(coreCorner, coreCorner),
                    style = Stroke(width = coreStrokePx)
                )
            } else {
                drawRoundRect(
                    brush = buildRotatedCyberSweepBrush(
                        center = center,
                        angleDegrees = sweepAngleDeg,
                        cyanAlpha = cyanAlpha,
                        violetAlpha = violetAlpha,
                        crestGoldAlpha = crestGoldAlpha
                    ),
                    topLeft = Offset(coreInset, coreInset),
                    size = Size(coreW, coreH),
                    cornerRadius = CornerRadius(coreCorner, coreCorner),
                    style = Stroke(width = coreStrokePx)
                )
            }
        }
    }
}

/**
 * Builds a phase-rotated `Brush.sweepGradient` so the `#00E5FF -> #B388FF -> #FFF8E1` wave crest
 * glides smoothly 360° around an axis-aligned rectangular or tablet viewport without tilting the
 * rectangle's corners!
 */
internal fun buildRotatedCyberSweepBrush(
    center: Offset,
    angleDegrees: Float,
    cyanAlpha: Float,
    violetAlpha: Float,
    crestGoldAlpha: Float
): Brush {
    val phaseShift = ((angleDegrees % 360f) + 360f) % 360f / 360f
    val baseStops = listOf(
        0.00f to CyberElectricCyan.copy(alpha = cyanAlpha * 0.52f),
        0.25f to CyberNeonViolet.copy(alpha = violetAlpha * 0.85f),
        0.50f to CyberElectricCyan.copy(alpha = cyanAlpha * 0.72f),
        0.74f to CyberNeonViolet.copy(alpha = violetAlpha),
        0.88f to CyberSpecularWhiteGold.copy(alpha = crestGoldAlpha),
        0.95f to CyberElectricCyan.copy(alpha = cyanAlpha)
    )

    val shifted = baseStops.map { (pos, color) ->
        val wrapped = (pos + phaseShift) % 1.0f
        wrapped to color
    }.sortedBy { it.first }

    // Seamlessly wrap 0.0f and 1.0f boundary color stops so there is never a hard seam at 0 rad
    val first = shifted.first()
    val last = shifted.last()
    val span = (1.0f - last.first) + first.first
    val boundaryColor = if (span > 0.0001f) {
        val t = (1.0f - last.first) / span
        lerpCyberColor(last.second, first.second, t)
    } else {
        first.second
    }

    val fullStops = buildList {
        add(0.0f to boundaryColor)
        shifted.forEach { (p, c) ->
            if (p > 0.001f && p < 0.999f) {
                add(p to c)
            }
        }
        add(1.0f to boundaryColor)
    }

    return Brush.sweepGradient(
        colorStops = fullStops.toTypedArray(),
        center = center
    )
}

private fun lerpCyberColor(start: Color, stop: Color, fraction: Float): Color {
    val t = fraction.coerceIn(0f, 1f)
    return Color(
        red = start.red + (stop.red - start.red) * t,
        green = start.green + (stop.green - start.green) * t,
        blue = start.blue + (stop.blue - start.blue) * t,
        alpha = start.alpha + (stop.alpha - start.alpha) * t
    )
}

/**
 * Settings card under `UI & Display` allowing users to enable/disable the Cyber-AMOLED Chat
 * Response Dazzler Pulse Ring (enabled by default), customize its subtlety (`Subtle`, `Balanced`,
 * `Vivid`), and trigger a live inline preview wave.
 */
@Composable
fun ChatResponseDazzlerSettingsCard(
    enabled: Boolean,
    selectedIntensity: DazzlerWaveIntensity,
    onToggleEnabled: (Boolean) -> Unit,
    onSelectIntensity: (DazzlerWaveIntensity) -> Unit,
    hapticEnabled: Boolean = com.example.util.AppSettingsManager.DEFAULT_CHAT_RESPONSE_DAZZLER_HAPTIC_ENABLED,
    onToggleHapticEnabled: (Boolean) -> Unit = {},
    reducedMotionOverride: Boolean? = null,
    modifier: Modifier = Modifier
) {
    var previewStreamingActive by remember { mutableStateOf(false) }
    var previewRunCount by remember { mutableLongStateOf(0L) }

    LaunchedEffect(previewRunCount) {
        if (previewRunCount <= 0L) return@LaunchedEffect
        previewStreamingActive = true
        delay(1500L)
        previewStreamingActive = false
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_chat_response_dazzler_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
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
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = CyberElectricCyan
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.settings_chat_dazzler_title),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = stringResource(R.string.settings_chat_dazzler_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = enabled,
                    onCheckedChange = onToggleEnabled,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("settings_chat_response_dazzler_switch")
                )
            }

            // Independent tactile low-frequency wave-crest haptic toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_chat_response_dazzler_haptic_row"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_chat_dazzler_haptic_title),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Text(
                        text = stringResource(R.string.settings_chat_dazzler_haptic_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = hapticEnabled,
                    onCheckedChange = onToggleHapticEnabled,
                    enabled = enabled,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("settings_chat_response_dazzler_haptic_switch")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DazzlerWaveIntensity.entries.forEach { preset ->
                    val isSelected = selectedIntensity == preset
                    val chipTag = when (preset) {
                        DazzlerWaveIntensity.SUBTLE -> "settings_dazzler_intensity_subtle"
                        DazzlerWaveIntensity.BALANCED -> "settings_dazzler_intensity_balanced"
                        DazzlerWaveIntensity.VIVID -> "settings_dazzler_intensity_vivid"
                    }
                    FilterChip(
                        selected = isSelected,
                        onClick = { onSelectIntensity(preset) },
                        enabled = enabled,
                        label = {
                            Text(
                                text = preset.displayLabel,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag(chipTag)
                    )
                }
            }

            // Live Cyber-AMOLED mini-viewport preview surface
            ChatResponseDazzlerViewportBox(
                chatId = -999L,
                isGenerating = previewStreamingActive,
                streamingText = if (previewStreamingActive) "Previewing Cyber-AMOLED wave…" else null,
                enabled = enabled,
                intensity = selectedIntensity,
                reducedMotionOverride = reducedMotionOverride,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(CyberAmoledBlack)
                    .testTag("settings_chat_dazzler_preview_box")
            ) {
                Row(
                    modifier = Modifier
                        .matchParentSize()
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (!enabled) {
                            "Perimeter Dazzler Disabled"
                        } else if (previewStreamingActive) {
                            "Cyber-AMOLED Wave Active (#00E5FF • #B388FF • #FFF8E1)"
                        } else {
                            "Mode: ${selectedIntensity.displayLabel} — ${selectedIntensity.description}"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFE2E8F0),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("settings_chat_dazzler_status_text")
                    )
                }
            }

            OutlinedButton(
                onClick = {
                    if (!enabled) {
                        onToggleEnabled(true)
                    }
                    previewRunCount += 1L
                },
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.primary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("settings_preview_chat_dazzler_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Flare,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (previewStreamingActive) {
                        stringResource(R.string.settings_chat_dazzler_preview_active_button)
                    } else {
                        stringResource(R.string.settings_chat_dazzler_preview_button)
                    },
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}
