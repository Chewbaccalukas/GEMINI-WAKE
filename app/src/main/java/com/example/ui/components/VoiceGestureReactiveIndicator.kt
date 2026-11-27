package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.voice.VoiceGestureManager
import com.example.voice.VoiceGestureVisualState

@Composable
fun VoiceGestureReactiveIndicator(
    modifier: Modifier = Modifier,
    testTag: String = "voice_gesture_reactive_indicator"
) {
    val visualState by VoiceGestureManager.visualState.collectAsState()
    val isTriggered = visualState is VoiceGestureVisualState.Triggered
    val triggeredState = visualState as? VoiceGestureVisualState.Triggered

    val scaleAnim by animateFloatAsState(
        targetValue = if (isTriggered) 1.05f else 0.95f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "voice_gesture_scale"
    )

    val obsidianBg = Color(0xFF0A0A0C)
    val accentCyan = Color(0xFF38BDF8)
    val neonGreen = Color(0xFF10B981)

    AnimatedVisibility(
        visible = isTriggered && triggeredState != null,
        enter = fadeIn(spring()) + scaleIn(initialScale = 0.8f, animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy)),
        exit = fadeOut(spring()) + scaleOut(targetScale = 0.9f, animationSpec = spring()),
        modifier = modifier
    ) {
        if (triggeredState != null) {
            val shortcut = triggeredState.shortcut
            val actionNameDisplay = shortcut.actionType.name.replace("_", " ").lowercase().replaceFirstChar { it.uppercase() }
            val labelText = "\"${shortcut.triggerPhrase}\" → $actionNameDisplay"
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = obsidianBg,
                border = BorderStroke(1.5.dp, accentCyan.copy(alpha = 0.85f)),
                shadowElevation = 6.dp,
                modifier = Modifier
                    .scale(scaleAnim)
                    .testTag(testTag)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(neonGreen),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(4.dp)
                                .clip(CircleShape)
                                .background(Color.White)
                        )
                    }
                    Icon(
                        imageVector = Icons.Default.Bolt,
                        contentDescription = null,
                        tint = accentCyan,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = labelText,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp
                        ),
                        color = Color.White
                    )
                }
            }
        }
    }
}
