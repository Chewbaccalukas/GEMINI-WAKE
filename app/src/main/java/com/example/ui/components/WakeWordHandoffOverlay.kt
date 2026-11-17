package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R

/**
 * Live lifecycle milestones for custom and built-in wake-word detection and microphone handoff
 * on the Samsung Galaxy Note 20 5G (`SM-N981U`).
 */
enum class WakeHandoffStage(val stepIndex: Int) {
    /** Stage 1: Custom or configured wake phrase acoustically/phonetically matched. */
    DETECTED(1),

    /** Stage 2: Releasing background spotter `AudioRecord` lock and routing into target chat. */
    ROUTING_HANDOFF(2),

    /** Stage 3A: In-chat `SpeechRecognizer` ready (`onReadyForSpeech`) — auto-hides shortly after. */
    MIC_READY(3),

    /** Stage 3B: One-breath spoken follow-up prompt extracted and dispatched to Gemini. */
    DISPATCHING_QUERY(3),

    /** Calibration match inside protected `Settings` or `Wake Word Studio` without screen hijacking. */
    CALIBRATION_ONLY(2)
}

/**
 * Immutable UI snapshot driving the global AMOLED Wake-Word Handoff visual indicator.
 */
data class WakeHandoffVisualState(
    val eventId: Long,
    val matchedPhrase: String,
    val isCustomWakeWord: Boolean,
    val targetChatId: Long,
    val targetChatTitle: String,
    val stage: WakeHandoffStage,
    val detectedInBackground: Boolean = false,
    val followUpQuery: String? = null,
    val startedAtMs: Long = System.currentTimeMillis()
)

/**
 * Global Dynamic AMOLED 2X Wake-Word Detection & Handoff Indicator tailored for the
 * Samsung Galaxy Note 20 5G (`SM-N981U`, `412x915dp` viewport):
 *
 * 1. **Non-Blocking AMOLED Edge Pulse**: Draws a luminous electric-cyan / violet / emerald
 *    perimeter glow along the curved screen border (`fillMaxSize` Canvas with touch pass-through).
 * 2. **Inset-Safe Floating Top Pill**: Slides down cleanly below the Infinity-O status bar cutout,
 *    displaying the `CUSTOM WAKE` badge, matched phrase, target chat session, and live 3-step
 *    handoff stage (`Detected` -> `Releasing Spotter & Routing` -> `Mic Open — Speak Now`).
 * 3. **Accessible Controls**: Includes a `>= 48.dp` dismiss button and, when triggered inside
 *    protected calibration screens (`Settings` / `Wake Word Studio`), an `"Open Chat"` quick action.
 */
@Composable
fun WakeWordHandoffOverlay(
    handoffState: WakeHandoffVisualState?,
    liveRmsDb: Float = 0f,
    onDismiss: () -> Unit,
    onOpenTargetChat: ((Long) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = handoffState != null,
        enter = fadeIn(animationSpec = tween(160)) + slideInVertically(
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMediumLow
            ),
            initialOffsetY = { -it / 2 }
        ),
        exit = fadeOut(animationSpec = tween(220)) + slideOutVertically(
            animationSpec = tween(220, easing = FastOutSlowInEasing),
            targetOffsetY = { -it / 2 }
        ),
        modifier = modifier.fillMaxSize()
    ) {
        val state = handoffState ?: return@AnimatedVisibility

        val infiniteTransition = rememberInfiniteTransition(label = "wake_handoff_amoled_pulse")
        val pulseAlpha by infiniteTransition.animateFloat(
            initialValue = 0.48f,
            targetValue = 0.96f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 520, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "wake_handoff_pulse_alpha"
        )
        val sweepPhase by infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1600, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "wake_handoff_sweep_phase"
        )

        val primaryAccent = when (state.stage) {
            WakeHandoffStage.DETECTED -> Color(0xFF00F0FF)
            WakeHandoffStage.ROUTING_HANDOFF -> Color(0xFF38BDF8)
            WakeHandoffStage.MIC_READY,
            WakeHandoffStage.DISPATCHING_QUERY -> Color(0xFF10B981)
            WakeHandoffStage.CALIBRATION_ONLY -> Color(0xFFA855F7)
        }
        val secondaryAccent = when (state.stage) {
            WakeHandoffStage.DETECTED -> Color(0xFFA855F7)
            WakeHandoffStage.ROUTING_HANDOFF -> Color(0xFFA855F7)
            WakeHandoffStage.MIC_READY,
            WakeHandoffStage.DISPATCHING_QUERY -> Color(0xFF00F0FF)
            WakeHandoffStage.CALIBRATION_ONLY -> Color(0xFF38BDF8)
        }

        val stageText = when (state.stage) {
            WakeHandoffStage.DETECTED -> stringResource(R.string.wake_handoff_stage_detected)
            WakeHandoffStage.ROUTING_HANDOFF -> stringResource(R.string.wake_handoff_stage_routing)
            WakeHandoffStage.MIC_READY -> stringResource(R.string.wake_handoff_stage_mic_ready)
            WakeHandoffStage.DISPATCHING_QUERY -> stringResource(R.string.wake_handoff_stage_dispatching)
            WakeHandoffStage.CALIBRATION_ONLY -> stringResource(R.string.wake_handoff_stage_calibration)
        }

        val badgeLabel = if (state.isCustomWakeWord) {
            stringResource(R.string.wake_handoff_custom_badge)
        } else {
            stringResource(R.string.wake_handoff_builtin_badge)
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .testTag("wake_word_handoff_overlay")
                .semantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = "Wake word ${state.matchedPhrase} detected. $stageText"
                }
        ) {
            // Non-blocking Dynamic AMOLED 2X perimeter edge pulse (touch pass-through)
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("wake_handoff_edge_pulse_canvas")
            ) {
                val w = size.width
                val h = size.height
                if (w <= 0f || h <= 0f) return@Canvas

                val outerStroke = 4.5.dp.toPx()
                val innerHaloStroke = 14.dp.toPx()
                val cornerRadiusPx = 28.dp.toPx()

                val c1 = primaryAccent.copy(alpha = pulseAlpha)
                val c2 = secondaryAccent.copy(alpha = pulseAlpha * 0.88f)

                val sweepStart = Offset(w * sweepPhase, h * (1f - sweepPhase) * 0.4f)
                val sweepEnd = Offset(
                    x = (sweepStart.x + w * 0.45f).coerceAtLeast(1f),
                    y = (sweepStart.y + h * 0.55f).coerceAtLeast(1f)
                )

                drawRoundRect(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            c1.copy(alpha = pulseAlpha * 0.22f),
                            c2.copy(alpha = pulseAlpha * 0.22f),
                            c1.copy(alpha = pulseAlpha * 0.22f)
                        ),
                        start = sweepStart,
                        end = sweepEnd
                    ),
                    topLeft = Offset(innerHaloStroke / 2f, innerHaloStroke / 2f),
                    size = Size(
                        (w - innerHaloStroke).coerceAtLeast(1f),
                        (h - innerHaloStroke).coerceAtLeast(1f)
                    ),
                    cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx),
                    style = Stroke(width = innerHaloStroke)
                )

                drawRoundRect(
                    brush = Brush.linearGradient(
                        colors = listOf(c1, c2, c1),
                        start = sweepStart,
                        end = sweepEnd
                    ),
                    topLeft = Offset(outerStroke / 2f, outerStroke / 2f),
                    size = Size(
                        (w - outerStroke).coerceAtLeast(1f),
                        (h - outerStroke).coerceAtLeast(1f)
                    ),
                    cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx),
                    style = Stroke(width = outerStroke)
                )
            }

            // Inset-safe floating top pill below the Note 20 5G Infinity-O camera cutout
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = Color(0xFF0B101B).copy(alpha = 0.94f),
                contentColor = Color.White,
                border = BorderStroke(1.5.dp, primaryAccent.copy(alpha = 0.9f)),
                shadowElevation = 14.dp,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 10.dp, start = 12.dp, end = 12.dp)
                    .widthIn(max = 396.dp)
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 56.dp)
                    .testTag("wake_handoff_floating_pill")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // Pulsing radar / mic status orb
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(primaryAccent.copy(alpha = 0.18f)),
                        contentAlignment = Alignment.Center
                    ) {
                        val stageIcon = when (state.stage) {
                            WakeHandoffStage.DETECTED -> Icons.Default.RecordVoiceOver
                            WakeHandoffStage.ROUTING_HANDOFF -> Icons.Default.GraphicEq
                            WakeHandoffStage.MIC_READY -> Icons.Default.Mic
                            WakeHandoffStage.DISPATCHING_QUERY -> Icons.Default.CheckCircle
                            WakeHandoffStage.CALIBRATION_ONLY -> Icons.Default.RecordVoiceOver
                        }
                        Icon(
                            imageVector = stageIcon,
                            contentDescription = null,
                            tint = primaryAccent,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = primaryAccent.copy(alpha = 0.20f)
                            ) {
                                Text(
                                    text = badgeLabel,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        letterSpacing = 0.5.sp
                                    ),
                                    color = primaryAccent,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                        .testTag("wake_handoff_badge_text")
                                )
                            }
                            Text(
                                text = "\"${state.matchedPhrase}\"",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .testTag("wake_handoff_phrase_text")
                            )
                            if (state.targetChatTitle.isNotBlank()) {
                                Text(
                                    text = "→ ${state.targetChatTitle}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFFBAE6FD),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("wake_handoff_target_chat_text")
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stageText,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = primaryAccent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .testTag("wake_handoff_stage_text")
                            )

                            // 3-step live handoff progress indicator + live RMS micro-meter
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                val normalizedRmsBoost = (liveRmsDb / 10f).coerceIn(0f, 1f)
                                for (step in 1..3) {
                                    val active = step <= state.stage.stepIndex
                                    val stepColor = if (active) {
                                        primaryAccent.copy(alpha = (0.75f + 0.25f * normalizedRmsBoost).coerceIn(0.75f, 1f))
                                    } else {
                                        Color.White.copy(alpha = 0.22f)
                                    }
                                    Box(
                                        modifier = Modifier
                                            .width(if (step == state.stage.stepIndex) 18.dp else 10.dp)
                                            .height(4.dp)
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(stepColor)
                                    )
                                }
                            }
                        }
                    }

                    if (state.stage == WakeHandoffStage.CALIBRATION_ONLY &&
                        state.targetChatId > 0L &&
                        onOpenTargetChat != null
                    ) {
                        FilledTonalButton(
                            onClick = { onOpenTargetChat(state.targetChatId) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = primaryAccent.copy(alpha = 0.24f),
                                contentColor = Color.White
                            ),
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("wake_handoff_open_chat_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Chat,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.wake_handoff_open_chat_cta),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("wake_handoff_dismiss_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.wake_handoff_overlay_dismiss_desc),
                            tint = Color(0xFFCBD5E1),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}
