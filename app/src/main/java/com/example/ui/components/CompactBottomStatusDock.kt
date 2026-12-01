package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.haptics.HapticConstantKind
import com.example.haptics.HapticFeedbackManager
import com.example.util.NetworkConnectionState
import com.example.util.RoomFirestoreSyncState
import com.example.util.RoomFirestoreSyncStatusMonitor
import com.example.voice.AudioStateMediator
import com.example.voice.VoiceFsmGesture
import com.example.voice.VoiceGestureManager
import com.example.voice.VoiceSessionState
import kotlin.math.abs

private val ObsidianDockBg = Color(0xFF0A0D12)
private val ObsidianDockSurface = Color(0xFF111722)
private val ObsidianDockBorder = Color(0xFF1E293B)
private val ElectricCyanAccent = Color(0xFF00E5FF)
private val SignalEmeraldAccent = Color(0xFF10B981)
private val WarningAmberAccent = Color(0xFFF59E0B)

/**
 * Compact, unobtrusive horizontal status icon dock anchored at the bottom edge of
 * `HomeScreen` and `ChatDetailScreen` ONLY (omitted from `SettingsScreen` to keep Settings clean).
 *
 * Houses:
 * 1. Network status icon + live battery/power indicator dot,
 * 2. Interactive Mic / [VoiceSessionState] FSM button (`>= 48.dp`) wired to [VoiceGestureManager] +
 *    [HapticFeedbackManager] (tap = start/toggle/barge-in, long-press = open diagnostics, swipe = stop to IDLE),
 * 3. Interactive Firestore Sync status icon (`>= 48.dp`),
 * 4. Compact `Conv: IDLE` / `LISTENING` / `PROCESSING_TTS` badge.
 */
@Composable
fun CompactBottomStatusDock(
    networkState: NetworkConnectionState,
    onRefreshNetwork: () -> Unit,
    isListening: Boolean,
    isHandsFreeActive: Boolean,
    isSleepMode: Boolean,
    lowPowerMode: Boolean = false,
    audioRmsDb: Float = 0f,
    onStartOrToggleVoice: () -> Unit,
    onBargeInVoice: () -> Unit = onStartOrToggleVoice,
    onExplicitStopVoice: () -> Unit = {},
    onOpenVoiceDiagnostics: () -> Unit = {},
    onSyncNow: (() -> Unit)? = null,
    applyNavigationBarInsets: Boolean = true,
    fillMaxWidth: Boolean = true,
    testTagPrefix: String = "home",
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val view = LocalView.current
    val sessionState by AudioStateMediator.voiceSessionState.collectAsState()
    val syncSnapshot by RoomFirestoreSyncStatusMonitor.syncSnapshot.collectAsState()

    val effectiveFsmState = when {
        sessionState == VoiceSessionState.PROCESSING_TTS -> VoiceSessionState.PROCESSING_TTS
        sessionState == VoiceSessionState.LISTENING || (isListening && !isSleepMode && !lowPowerMode) ->
            VoiceSessionState.LISTENING
        else -> VoiceSessionState.IDLE
    }

    val batteryHealthy = !lowPowerMode && !syncSnapshot.isLowBatterySyncPaused && syncSnapshot.batteryPercent > 20
    val batteryDotColor = if (batteryHealthy && networkState != NetworkConnectionState.OFFLINE) {
        SignalEmeraldAccent
    } else {
        WarningAmberAccent
    }

    val micTint = when {
        lowPowerMode || isSleepMode -> Color(0xFF94A3B8)
        effectiveFsmState == VoiceSessionState.LISTENING -> SignalEmeraldAccent
        effectiveFsmState == VoiceSessionState.PROCESSING_TTS -> ElectricCyanAccent
        isHandsFreeActive -> ElectricCyanAccent
        else -> Color(0xFFCBD5E1)
    }

    val micIcon = when {
        lowPowerMode || isSleepMode -> Icons.Default.MicOff
        effectiveFsmState == VoiceSessionState.LISTENING -> Icons.Default.GraphicEq
        effectiveFsmState == VoiceSessionState.PROCESSING_TTS -> Icons.AutoMirrored.Filled.VolumeUp
        else -> Icons.Default.Mic
    }

    val micDesc = when (effectiveFsmState) {
        VoiceSessionState.LISTENING -> "Voice FSM Listening. Tap to toggle, swipe to stop, long-press for diagnostics"
        VoiceSessionState.PROCESSING_TTS -> "Voice FSM Speaking. Tap to barge in, swipe to stop"
        VoiceSessionState.IDLE -> "Voice FSM Idle. Tap to start listening, long-press for diagnostics"
    }

    val syncTint = when {
        !syncSnapshot.isNetworkConnected || syncSnapshot.isOfflineCacheMode -> Color(0xFF94A3B8)
        syncSnapshot.isCloudSyncInProgress -> ElectricCyanAccent
        syncSnapshot.hasRecentSyncError || syncSnapshot.syncState == RoomFirestoreSyncState.OUT_OF_SYNC || syncSnapshot.totalPendingCount > 0 ->
            WarningAmberAccent
        else -> SignalEmeraldAccent
    }

    val syncIcon = when {
        !syncSnapshot.isNetworkConnected || syncSnapshot.isOfflineCacheMode -> Icons.Default.WifiOff
        syncSnapshot.isCloudSyncInProgress || syncSnapshot.totalPendingCount > 0 -> Icons.Default.CloudSync
        else -> Icons.Default.CloudDone
    }

    val convLabel = when {
        lowPowerMode -> if (fillMaxWidth) "Conv: PAUSED" else "PAUSED"
        isSleepMode -> if (fillMaxWidth) "Conv: SLEEP" else "SLEEP"
        effectiveFsmState == VoiceSessionState.LISTENING ->
            if (fillMaxWidth) "Conv: LISTENING (${audioRmsDb.toInt()}dB)" else "LIVE"
        effectiveFsmState == VoiceSessionState.PROCESSING_TTS -> if (fillMaxWidth) "Conv: TTS" else "TTS"
        else -> if (fillMaxWidth) "Conv: IDLE" else "IDLE"
    }

    val convAccent = when {
        lowPowerMode || isSleepMode -> WarningAmberAccent
        effectiveFsmState == VoiceSessionState.LISTENING -> SignalEmeraldAccent
        effectiveFsmState == VoiceSessionState.PROCESSING_TTS -> ElectricCyanAccent
        isHandsFreeActive -> ElectricCyanAccent
        else -> Color(0xFF94A3B8)
    }

    var horizontalSwipeAccum by remember { mutableFloatStateOf(0f) }

    Surface(
        modifier = modifier
            .then(if (fillMaxWidth) Modifier.fillMaxWidth() else Modifier)
            .testTag("${testTagPrefix}_compact_bottom_status_dock"),
        color = ObsidianDockBg,
        border = BorderStroke(1.dp, ObsidianDockBorder),
        tonalElevation = 2.dp
    ) {
        Row(
            modifier = Modifier
                .then(if (fillMaxWidth) Modifier.fillMaxWidth() else Modifier)
                .then(if (applyNavigationBarInsets) Modifier.navigationBarsPadding().imePadding() else Modifier)
                .padding(horizontal = if (fillMaxWidth) 10.dp else 6.dp, vertical = 2.dp),
            horizontalArrangement = if (fillMaxWidth) Arrangement.SpaceBetween else Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // 1. Existing Network Status Icon + Live Battery/Network Health Dot
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.testTag("${testTagPrefix}_bottom_dock_network_battery_group")
                ) {
                    BottomBarNetworkStatusIcon(
                        networkState = networkState,
                        onRefreshNetwork = {
                            HapticFeedbackManager.triggerUiGestureTick(
                                context = context,
                                constantKind = HapticConstantKind.CLOCK_TICK,
                                triggerLabel = "Network Status Refresh",
                                view = view
                            )
                            onRefreshNetwork()
                        }
                    )
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(batteryDotColor)
                            .semantics {
                                contentDescription = "Battery ${syncSnapshot.batteryPercent}% health indicator"
                            }
                            .testTag("${testTagPrefix}_bottom_dock_battery_dot")
                    )
                }

                // 2. Mic / VoiceSessionState FSM Gesture Icon (>= 48.dp touch target)
                Box(
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .clip(CircleShape)
                        .background(ObsidianDockSurface)
                        .semantics {
                            contentDescription = micDesc
                            role = Role.Button
                        }
                        .pointerInput(effectiveFsmState, isHandsFreeActive, isSleepMode) {
                            detectTapGestures(
                                onTap = {
                                    HapticFeedbackManager.triggerVoiceGestureFeedback(
                                        context = context,
                                        gestureName = "Bottom Dock Voice FSM Tap",
                                        constantKind = HapticConstantKind.CONFIRM,
                                        view = view
                                    )
                                    VoiceGestureManager.handleVoiceFsmGesture(
                                        currentSessionState = effectiveFsmState,
                                        gesture = VoiceFsmGesture.TAP,
                                        isHandsFreeActive = isHandsFreeActive && !isSleepMode,
                                        onStartListening = onStartOrToggleVoice,
                                        onBargeInToListening = onBargeInVoice,
                                        onToggleWhileListening = onStartOrToggleVoice,
                                        onExplicitStopIdle = onExplicitStopVoice,
                                        onOpenDiagnostics = onOpenVoiceDiagnostics
                                    )
                                },
                                onLongPress = {
                                    HapticFeedbackManager.triggerVoiceGestureFeedback(
                                        context = context,
                                        gestureName = "Bottom Dock Voice Diagnostics Long-Press",
                                        constantKind = HapticConstantKind.CONTEXT_CLICK,
                                        view = view
                                    )
                                    VoiceGestureManager.handleVoiceFsmGesture(
                                        currentSessionState = effectiveFsmState,
                                        gesture = VoiceFsmGesture.LONG_PRESS,
                                        isHandsFreeActive = isHandsFreeActive,
                                        onStartListening = onStartOrToggleVoice,
                                        onBargeInToListening = onBargeInVoice,
                                        onExplicitStopIdle = onExplicitStopVoice,
                                        onOpenDiagnostics = onOpenVoiceDiagnostics
                                    )
                                }
                            )
                        }
                        .pointerInput(effectiveFsmState) {
                            detectHorizontalDragGestures(
                                onDragStart = { horizontalSwipeAccum = 0f },
                                onHorizontalDrag = { _, dragAmount ->
                                    if (dragAmount.isFinite()) {
                                        horizontalSwipeAccum += dragAmount
                                    }
                                },
                                onDragEnd = {
                                    if (abs(horizontalSwipeAccum) >= 36f) {
                                        HapticFeedbackManager.triggerVoiceGestureFeedback(
                                            context = context,
                                            gestureName = "Bottom Dock Voice Swipe Stop",
                                            constantKind = HapticConstantKind.TOGGLE_OFF,
                                            view = view
                                        )
                                        VoiceGestureManager.handleVoiceFsmGesture(
                                            currentSessionState = effectiveFsmState,
                                            gesture = VoiceFsmGesture.SWIPE_DISMISS,
                                            isHandsFreeActive = isHandsFreeActive,
                                            onStartListening = onStartOrToggleVoice,
                                            onBargeInToListening = onBargeInVoice,
                                            onExplicitStopIdle = onExplicitStopVoice,
                                            onOpenDiagnostics = onOpenVoiceDiagnostics
                                        )
                                    }
                                    horizontalSwipeAccum = 0f
                                }
                            )
                        }
                        .testTag("${testTagPrefix}_bottom_dock_voice_fsm_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = micIcon,
                        contentDescription = null,
                        tint = micTint,
                        modifier = Modifier.size(18.dp)
                    )
                }

                // 3. Firestore Sync Status Icon (>= 48.dp touch target)
                Box(
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .clip(CircleShape)
                        .background(ObsidianDockSurface)
                        .semantics {
                            contentDescription = "Firestore Sync: ${syncSnapshot.statusSummary}"
                            role = Role.Button
                        }
                        .pointerInput(onSyncNow) {
                            detectTapGestures(
                                onTap = {
                                    HapticFeedbackManager.triggerUiGestureTick(
                                        context = context,
                                        constantKind = HapticConstantKind.CLOCK_TICK,
                                        triggerLabel = "Bottom Dock Firestore Sync Check",
                                        view = view
                                    )
                                    onSyncNow?.invoke()
                                }
                            )
                        }
                        .testTag("${testTagPrefix}_bottom_dock_firestore_sync_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = syncIcon,
                        contentDescription = null,
                        tint = syncTint,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(6.dp))

            // 4. Compact Conv: IDLE / LISTENING / TTS Status Badge
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = ObsidianDockSurface,
                border = BorderStroke(1.dp, convAccent.copy(alpha = 0.45f)),
                modifier = Modifier.testTag("${testTagPrefix}_bottom_dock_conv_state_badge")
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
                            .background(convAccent)
                    )
                    Text(
                        text = convLabel,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.sp
                        ),
                        color = convAccent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
