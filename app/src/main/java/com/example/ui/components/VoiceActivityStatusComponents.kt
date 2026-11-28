package com.example.ui.components

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.voice.AudioStateMediator
import com.example.voice.InAppVisualAlertEvent
import com.example.voice.NavigationGateTimeoutPolicy
import com.example.voice.VoiceActivityIndicatorState
import com.example.voice.VoiceActivityPhase

data class VoiceActivityVisualSpec(
    val color: Color,
    val icon: ImageVector,
    val shouldPulse: Boolean,
    val shouldRotateIcon: Boolean
)

fun resolveVoiceActivityVisualSpec(
    state: VoiceActivityIndicatorState
): VoiceActivityVisualSpec {
    val pending = state.pendingConfirmation
    if (pending != null) {
        val isDestructive =
            pending.timeoutPolicy == NavigationGateTimeoutPolicy.REQUIRE_CONFIRMATION_OR_CANCEL_ON_TIMEOUT
        return VoiceActivityVisualSpec(
            color = if (isDestructive) Color(0xFFF59E0B) else Color(0xFF0EA5E9),
            icon = Icons.Default.Close,
            shouldPulse = true,
            shouldRotateIcon = false
        )
    }
    return when (state.phase) {
        VoiceActivityPhase.LISTENING -> VoiceActivityVisualSpec(
            color = Color(0xFF10B981), // Vivid Emerald
            icon = Icons.Default.GraphicEq,
            shouldPulse = true,
            shouldRotateIcon = false
        )
        VoiceActivityPhase.PROCESSING -> VoiceActivityVisualSpec(
            color = Color(0xFF38BDF8), // Electric Cyan
            icon = Icons.Default.Sync,
            shouldPulse = true,
            shouldRotateIcon = true
        )
        VoiceActivityPhase.RECONNECTING -> VoiceActivityVisualSpec(
            color = Color(0xFFF59E0B), // Vivid Amber
            icon = Icons.Default.Sync,
            shouldPulse = true,
            shouldRotateIcon = true
        )
        VoiceActivityPhase.PAUSED -> VoiceActivityVisualSpec(
            color = Color(0xFF94A3B8), // Muted Slate
            icon = Icons.Default.MicOff,
            shouldPulse = false,
            shouldRotateIcon = false
        )
        VoiceActivityPhase.ERROR_OFFLINE -> VoiceActivityVisualSpec(
            color = Color(0xFFEF4444), // Coral Red
            icon = if (!state.isNetworkConnected) Icons.Default.WifiOff else Icons.Default.ErrorOutline,
            shouldPulse = true,
            shouldRotateIcon = false
        )
    }
}

/**
 * Displays a Snackbar routed through [AudioStateMediator.dispatchInAppAlert] so that whenever
 * `VoiceActivityState != IDLE`, feedback stays strictly visual/haptic-only without triggering
 * audible chimes or transient audio-focus requests.
 */
suspend fun SnackbarHostState.showAudioGatedSnackbar(
    context: Context? = null,
    message: String,
    actionLabel: String? = null,
    withDismissAction: Boolean = false,
    duration: SnackbarDuration = if (actionLabel == null) SnackbarDuration.Short else SnackbarDuration.Indefinite,
    category: String = "SNACKBAR"
): SnackbarResult {
    AudioStateMediator.dispatchInAppAlert(
        context = context,
        title = category,
        message = message,
        category = category,
        emitGlobalBanner = false
    )
    return showSnackbar(
        message = message,
        actionLabel = actionLabel,
        withDismissAction = withDismissAction,
        duration = duration
    )
}

/**
 * Compact, AMOLED-crisp M3 top banner presenting visual/haptic-only in-app alerts when the mic
 * pipeline is active (`VoiceActivityState != IDLE`) or notifying when Hands-Free mic capture
 * is paused for user-initiated audio playback.
 */
@Composable
fun AudioGatedInAppVisualBanner(
    alert: InAppVisualAlertEvent?,
    isHandsFreePausedForPlayback: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val visible = alert != null || isHandsFreePausedForPlayback
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(180)) + slideInVertically { -it / 2 },
        exit = fadeOut(tween(160)) + slideOutVertically { -it / 2 },
        modifier = modifier
    ) {
        val isPlaybackPauseOnly = alert == null && isHandsFreePausedForPlayback
        val containerColor = if (isPlaybackPauseOnly) {
            MaterialTheme.colorScheme.tertiaryContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        }
        val contentColor = if (isPlaybackPauseOnly) {
            MaterialTheme.colorScheme.onTertiaryContainer
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        }
        val accentColor = if (isPlaybackPauseOnly) {
            MaterialTheme.colorScheme.tertiary
        } else {
            MaterialTheme.colorScheme.primary
        }

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = containerColor.copy(alpha = 0.96f),
            border = BorderStroke(1.dp, accentColor.copy(alpha = 0.65f)),
            shadowElevation = 6.dp,
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .testTag("audio_gated_in_app_banner")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = accentColor.copy(alpha = 0.16f),
                    modifier = Modifier.size(32.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = when {
                                isPlaybackPauseOnly -> Icons.Default.VolumeUp
                                alert?.visualHapticOnly == true -> Icons.Default.NotificationsOff
                                else -> Icons.Default.GraphicEq
                            },
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    val badgeLabel = when {
                        isHandsFreePausedForPlayback ->
                            stringResource(R.string.audio_gated_mic_paused_playback_badge)
                        alert?.visualHapticOnly == true ->
                            stringResource(R.string.audio_gated_visual_haptic_badge)
                        else -> alert?.title.orEmpty()
                    }
                    if (badgeLabel.isNotBlank()) {
                        Text(
                            text = badgeLabel,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = accentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("audio_gated_banner_badge")
                        )
                    }
                    val bodyText = when {
                        alert != null -> if (alert.title.isNotBlank() && alert.title != badgeLabel) {
                            "${alert.title}: ${alert.message}"
                        } else {
                            alert.message
                        }
                        else -> "Microphone will resume automatically when playback finishes."
                    }
                    Text(
                        text = bodyText,
                        style = MaterialTheme.typography.bodySmall,
                        color = contentColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("audio_gated_banner_message")
                    )
                }

                if (alert != null) {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("audio_gated_banner_dismiss_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.audio_gated_banner_dismiss_cd),
                            tint = contentColor
                        )
                    }
                }
            }
        }
    }
}

/**
 * Compact, vivid, animated Activity indicator embedded inline in Top Status Bars
 * (Home, Settings, WakeWordSettings) and the Chat Window header (`ChatDetailScreen`),
 * mirroring the same real-time state, color transitions, and 1.5s cancel confirmation
 * as [DraggableSyncStatusBarPill].
 */
@Composable
fun TopBarVoiceActivityBadge(
    activityState: VoiceActivityIndicatorState,
    onToggleListening: () -> Unit,
    onCancelPendingConfirmation: () -> Unit = {},
    onOpenVoiceDiagnostics: () -> Unit = {},
    modifier: Modifier = Modifier,
    testTag: String = "top_bar_voice_activity_badge"
) {
    val visual = resolveVoiceActivityVisualSpec(activityState)
    val animatedColor by animateColorAsState(
        targetValue = visual.color,
        animationSpec = tween(durationMillis = 250),
        label = "top_bar_voice_activity_color"
    )
    val infiniteTransition = rememberInfiniteTransition(label = "top_bar_voice_activity_anim")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 0.9f,
        targetValue = 1.5f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (activityState.phase == VoiceActivityPhase.RECONNECTING) 750 else 1200,
                easing = LinearEasing
            ),
            repeatMode = RepeatMode.Reverse
        ),
        label = "top_bar_voice_activity_pulse"
    )
    val rotationDeg by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "top_bar_voice_activity_spin"
    )

    val pendingConfirm = activityState.pendingConfirmation
    val latestOnToggle by rememberUpdatedState(onToggleListening)
    val latestOnCancel by rememberUpdatedState(onCancelPendingConfirmation)
    val latestOnDiagnostics by rememberUpdatedState(onOpenVoiceDiagnostics)
    val latestHasPending by rememberUpdatedState(pendingConfirm != null)

    val handleTap: () -> Unit = {
        if (latestHasPending) {
            latestOnCancel()
        } else {
            latestOnToggle()
        }
    }

    val cdText = if (pendingConfirm != null) {
        stringResource(R.string.activity_pill_cancel_confirm_cd, pendingConfirm.targetLabel)
    } else {
        stringResource(R.string.activity_pill_tap_cd, activityState.phase.label)
    }

    val labelText = when {
        pendingConfirm != null -> {
            if (pendingConfirm.timeoutPolicy == NavigationGateTimeoutPolicy.REQUIRE_CONFIRMATION_OR_CANCEL_ON_TIMEOUT) {
                "Confirm/Cancel: ${pendingConfirm.targetLabel}"
            } else {
                "Cancel: ${pendingConfirm.targetLabel}"
            }
        }
        activityState.phase == VoiceActivityPhase.LISTENING -> stringResource(R.string.activity_pill_listening)
        activityState.phase == VoiceActivityPhase.PAUSED -> stringResource(R.string.activity_pill_paused)
        activityState.phase == VoiceActivityPhase.PROCESSING -> stringResource(R.string.activity_pill_processing)
        activityState.phase == VoiceActivityPhase.RECONNECTING -> stringResource(R.string.activity_pill_reconnecting)
        else -> stringResource(R.string.activity_pill_error_offline)
    }

    Surface(
        shape = RoundedCornerShape(999.dp),
        color = animatedColor.copy(alpha = 0.16f),
        border = BorderStroke(1.dp, animatedColor.copy(alpha = 0.72f)),
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(999.dp))
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { handleTap() },
                    onLongPress = { latestOnDiagnostics() }
                )
            }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = cdText
                onClick(label = cdText) {
                    handleTap()
                    true
                }
                onLongClick(label = "Open voice diagnostics") {
                    latestOnDiagnostics()
                    true
                }
            }
            .testTag(testTag)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalArrangement = Arrangement.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(11.dp)) {
                    if (visual.shouldPulse) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .scale(pulseScale)
                                .clip(CircleShape)
                                .background(animatedColor.copy(alpha = 0.30f))
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(6.5.dp)
                            .clip(CircleShape)
                            .background(animatedColor)
                    )
                }
                Icon(
                    imageVector = visual.icon,
                    contentDescription = null,
                    tint = animatedColor,
                    modifier = Modifier
                        .size(13.dp)
                        .then(if (visual.shouldRotateIcon) Modifier.rotate(rotationDeg) else Modifier)
                )
                Text(
                    text = "Activity: $labelText",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp
                    ),
                    color = animatedColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .widthIn(max = 175.dp)
                        .testTag("${testTag}_label")
                )
            }
            if (pendingConfirm != null) {
                LinearProgressIndicator(
                    progress = { pendingConfirm.progressFraction },
                    color = animatedColor,
                    trackColor = animatedColor.copy(alpha = 0.22f),
                    modifier = Modifier
                        .widthIn(max = 150.dp)
                        .fillMaxWidth()
                        .padding(top = 2.dp)
                        .height(2.dp)
                        .clip(RoundedCornerShape(999.dp))
                )
            }
        }
    }
}
