package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.voice.LiveTtsSentimentHapticUiState
import com.example.voice.MessageSentimentHapticEngine
import com.example.voice.SentimentBand

/**
 * Resolves high-contrast semantic accent color for each [SentimentBand] across light, dark,
 * and Cyber-AMOLED themes on the Samsung Galaxy Note 20 5G and Lenovo IdeaTab Gen 2.
 */
@Composable
fun resolveSentimentAccentColor(band: SentimentBand): Color {
    return when (band) {
        SentimentBand.STRONG_POSITIVE -> Color(0xFF10B981) // Emerald
        SentimentBand.MILD_POSITIVE -> Color(0xFF38BDF8)   // Sky Cyan
        SentimentBand.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
        SentimentBand.MILD_NEGATIVE -> Color(0xFFF59E0B)   // Amber Caution
        SentimentBand.STRONG_NEGATIVE -> Color(0xFFEF4444) // Crimson Urgent
    }
}

/**
 * Compact inline visual indicator badge displayed on incoming assistant chat messages
 * (`ChatMessageBubble` and `ChatMessageRow`). Shows the message's sentiment polarity/score,
 * a 3-bar tactile haptic intensity gauge, and pulses live whenever the neural TTS engine
 * is actively speaking and vibrating for this message.
 */
@Composable
fun ChatMessageSentimentHapticPill(
    messageId: Long,
    content: String,
    modifier: Modifier = Modifier,
    isSpeakingOverride: Boolean? = null
) {
    if (content.isBlank()) return

    val liveTtsState by MessageSentimentHapticEngine.liveTtsHapticState.collectAsStateWithLifecycle()
    val sentiment = remember(content) {
        MessageSentimentHapticEngine.analyzeSentiment(content)
    }

    val isSpeakingThisMessage = isSpeakingOverride ?: (
        liveTtsState.isActive &&
            messageId > 0L &&
            liveTtsState.messageId == messageId
    )
    val effectiveSentiment = if (isSpeakingThisMessage) liveTtsState.sentiment else sentiment
    val accent = resolveSentimentAccentColor(effectiveSentiment.band)

    val pulseScale = if (isSpeakingThisMessage) {
        val infiniteTransition = rememberInfiniteTransition(label = "tts_sentiment_pill_pulse")
        val animated by infiniteTransition.animateFloat(
            initialValue = 0.96f,
            targetValue = 1.06f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 480),
                repeatMode = RepeatMode.Reverse
            ),
            label = "pill_scale"
        )
        animated
    } else {
        1.0f
    }

    Surface(
        shape = RoundedCornerShape(999.dp),
        color = accent.copy(alpha = if (isSpeakingThisMessage) 0.22f else 0.12f),
        border = BorderStroke(
            width = if (isSpeakingThisMessage) 1.2.dp else 0.75.dp,
            color = accent.copy(alpha = if (isSpeakingThisMessage) 0.78f else 0.40f)
        ),
        modifier = modifier
            .scale(pulseScale)
            .semantics(mergeDescendants = true) {
                contentDescription = buildString {
                    append("Sentiment ")
                    append(effectiveSentiment.band.displayLabel)
                    append(" score ")
                    append(effectiveSentiment.formattedScore)
                    append(", haptic intensity ")
                    append(effectiveSentiment.amplitudePercent)
                    append(" percent")
                    if (isSpeakingThisMessage) {
                        append(", neural TTS haptic active")
                    }
                }
            }
            .testTag("chat_message_sentiment_indicator_$messageId")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (isSpeakingThisMessage) {
                Icon(
                    imageVector = Icons.Default.Vibration,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier
                        .size(11.dp)
                        .testTag("chat_message_sentiment_active_tts_icon_$messageId")
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(accent)
                )
            }

            Text(
                text = effectiveSentiment.shortBadgeText,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("chat_message_sentiment_label_$messageId")
            )

            // 3-bar mini haptic intensity meter (bars 1..3 light up based on amplitude 0..255)
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(1.5.dp),
                modifier = Modifier.testTag("chat_message_haptic_bars_$messageId")
            ) {
                val activeBars = effectiveSentiment.hapticLevelBars
                val barHeights = listOf(4.dp, 6.dp, 8.dp)
                barHeights.forEachIndexed { idx, h ->
                    val lit = idx < activeBars
                    Box(
                        modifier = Modifier
                            .width(2.dp)
                            .height(h)
                            .clip(RoundedCornerShape(1.dp))
                            .background(
                                if (lit) accent else accent.copy(alpha = 0.24f)
                            )
                    )
                }
            }
        }
    }
}

/**
 * Live HUD banner displayed inside the chat interface whenever the neural Text-to-Speech engine
 * (`Gemini Orion` or `System Neural TTS`) is actively speaking and triggering sentiment-scaled
 * haptic feedback patterns.
 */
@Composable
fun ChatLiveTtsSentimentBanner(
    modifier: Modifier = Modifier,
    stateOverride: LiveTtsSentimentHapticUiState? = null
) {
    val liveState by MessageSentimentHapticEngine.liveTtsHapticState.collectAsStateWithLifecycle()
    val state = stateOverride ?: liveState

    AnimatedVisibility(
        visible = state.isActive,
        enter = fadeIn(animationSpec = tween(180)),
        exit = fadeOut(animationSpec = tween(220)),
        modifier = modifier.fillMaxWidth()
    ) {
        val sentiment = state.sentiment
        val accent = resolveSentimentAccentColor(sentiment.band)
        val infiniteTransition = rememberInfiniteTransition(label = "live_tts_haptic_wave")
        val wavePhase by infiniteTransition.animateFloat(
            initialValue = 0.45f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 360),
                repeatMode = RepeatMode.Reverse
            ),
            label = "wave_phase"
        )

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = accent.copy(alpha = 0.14f),
            border = BorderStroke(1.dp, accent.copy(alpha = 0.58f)),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp)
                .testTag("chat_live_tts_sentiment_banner")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.GraphicEq,
                        contentDescription = "Active neural TTS sentiment haptics",
                        tint = accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${state.engineSource.ifBlank { "Neural TTS" }} • ${sentiment.band.hapticDescriptor}",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("chat_live_tts_sentiment_title")
                        )
                        Text(
                            text = "Sentiment ${sentiment.formattedScore} (${sentiment.band.displayLabel}) • Haptic Intensity ${sentiment.amplitudePercent}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("chat_live_tts_sentiment_detail")
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                // Live 4-bar amplitude visualizer scaled by sentiment intensity
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.5.dp),
                    modifier = Modifier.testTag("chat_live_tts_haptic_wave_bars")
                ) {
                    val baseMultipliers = listOf(0.55f, 0.90f, 1.0f, 0.70f)
                    val intensityFactor = sentiment.intensity.coerceIn(0.25f, 1.0f)
                    baseMultipliers.forEachIndexed { idx, mult ->
                        val dynamicFraction = if (idx % 2 == 0) wavePhase else (1.45f - wavePhase)
                        val barDp = (6f + 12f * mult * intensityFactor * dynamicFraction).dp
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(barDp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(accent)
                        )
                    }
                }
            }
        }
    }
}
