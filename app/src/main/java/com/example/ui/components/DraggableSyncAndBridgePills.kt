package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.bridge.RelayServerState
import com.example.coupler.ChromeBridgeSocketManager
import com.example.coupler.ChromeBridgeState
import com.example.util.AppSettingsManager
import com.example.util.BridgeAndSyncTelemetrySnapshot
import com.example.util.BridgeAndSyncTelemetryTracker
import com.example.util.RoomFirestoreSyncStatusMonitor
import com.example.util.SyncErrorAndFlushCoordinator
import androidx.compose.foundation.layout.height
import com.example.util.WebSocketHealthStatus
import com.example.voice.AdaptiveSyncBatteryTier
import com.example.voice.BatterySaverMonitorWorker
import com.example.voice.NavigationGateTimeoutPolicy
import com.example.voice.WakeAndKeywordCloudSyncEngine
import kotlinx.coroutines.delay
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Computes a strictly clamped [IntOffset] within [WindowInsets.safeDrawing] so draggable
 * status pills stay accessible on Samsung Galaxy Note 20 5G (SM-N981U, 412x915dp) and
 * Lenovo IdeaTab Gen 2 (800x1280dp) without clipping under cutouts, nav bars, or IME.
 */
fun computeClampedOverlayPillOffset(
    normX: Float,
    normY: Float,
    defaultNormX: Float,
    defaultNormY: Float,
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

    val safeNormX = if (normX.isNaN()) defaultNormX else normX.coerceIn(0f, 1f)
    val safeNormY = if (normY.isNaN()) defaultNormY else normY.coerceIn(0f, 1f)

    val targetX = (usableMinX + safeNormX * (usableMaxX - usableMinX))
        .roundToInt()
        .coerceIn(usableMinX, usableMaxX)
    val targetY = (usableMinY + safeNormY * (usableMaxY - usableMinY))
        .roundToInt()
        .coerceIn(usableMinY, usableMaxY)
    return IntOffset(targetX, targetY)
}

/**
 * Converts dragged pixel coordinates back to normalized `(0f..1f)` coordinates inside safe bounds.
 */
fun computeNormalizedOverlayPillOffset(
    pixelX: Float,
    pixelY: Float,
    defaultNormX: Float,
    defaultNormY: Float,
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
    val usableMaxX = (containerWidthPx - safeRightPx - pillWidthPx)
        .coerceAtLeast(safeLeftPx.coerceAtLeast(0))
        .toFloat()
    val usableMinY = safeTopPx.coerceAtLeast(0).toFloat()
    val usableMaxY = (containerHeightPx - safeBottomPx - pillHeightPx)
        .coerceAtLeast(safeTopPx.coerceAtLeast(0))
        .toFloat()

    val spanX = usableMaxX - usableMinX
    val spanY = usableMaxY - usableMinY

    val normX = if (spanX > 1f) {
        ((pixelX.coerceIn(usableMinX, usableMaxX) - usableMinX) / spanX).coerceIn(0f, 1f)
    } else {
        defaultNormX
    }
    val normY = if (spanY > 1f) {
        ((pixelY.coerceIn(usableMinY, usableMaxY) - usableMinY) / spanY).coerceIn(0f, 1f)
    } else {
        defaultNormY
    }
    return normX to normY
}

/**
 * Resolves the effective real-time WebSocket Bridge health status from ChromeBridgeSocketManager,
 * LocalSyncRelayServer, and BridgeAndSyncTelemetryTracker.
 */
fun resolveEffectiveWebSocketHealthStatus(
    bridgeState: ChromeBridgeState,
    relayServerState: RelayServerState?,
    telemetrySnapshot: BridgeAndSyncTelemetrySnapshot
): Pair<WebSocketHealthStatus, Int> {
    val totalActiveClients = maxOf(
        bridgeState.activeWebSocketClientsCount,
        relayServerState?.connectedClientsCount ?: 0,
        if (telemetrySnapshot.wsHealthStatus == WebSocketHealthStatus.CONNECTED) {
            telemetrySnapshot.activeBrowserClientsCount.coerceAtLeast(1)
        } else {
            0
        }
    )

    val status = when {
        totalActiveClients > 0 -> WebSocketHealthStatus.CONNECTED
        telemetrySnapshot.wsHealthStatus == WebSocketHealthStatus.CLIENT_DISCONNECTED ||
            bridgeState.wsHealthStatus == WebSocketHealthStatus.CLIENT_DISCONNECTED -> WebSocketHealthStatus.CLIENT_DISCONNECTED
        bridgeState.isRunning || relayServerState?.isRunning == true -> WebSocketHealthStatus.STANDBY_LISTENING
        else -> WebSocketHealthStatus.OFFLINE_ERROR
    }
    return status to totalActiveClients
}

/**
 * Persistent, freely draggable combined Status Capsule visually distinguishing:
 * - **Left Zone (Voice Activity Chip)**: Dedicated exclusively to tap/long-press (`detectTapGestures`)
 *   with ZERO drag modifiers (Guard 2) — single tap cancels pending 1.5s confirmation or toggles
 *   listening (`Listening` <-> `Paused`), long-press opens Voice Diagnostics.
 * - **Right Zone (Sync Chip & Drag Grip)**: Dedicated to `detectDragGestures`, Sync Online/Offline
 *   toggle, and double-tap/long-click position reset within [WindowInsets.safeDrawing].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DraggableSyncStatusBarPill(
    isOfflineLocalOnlyMode: Boolean,
    pendingQueuedCount: Int = 0,
    onToggleSyncMode: () -> Unit,
    visible: Boolean = true,
    activityState: com.example.voice.VoiceActivityIndicatorState = com.example.voice.VoiceActivityIndicatorState(),
    gateState: com.example.navigation.GateState? = null,
    onToggleActivityListening: (() -> Unit)? = null,
    onCancelPendingConfirmation: (() -> Unit)? = null,
    onOpenVoiceDiagnostics: (() -> Unit)? = null,
    onBargeInAndResumeListening: (() -> Unit)? = null,
    onExplicitStopHandsFree: (() -> Unit)? = null,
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

    val persistedNormX by AppSettingsManager.syncStatusPillNormX.collectAsStateWithLifecycle()
    val persistedNormY by AppSettingsManager.syncStatusPillNormY.collectAsStateWithLifecycle()

    var liveNormX by remember { mutableFloatStateOf(persistedNormX) }
    var liveNormY by remember { mutableFloatStateOf(persistedNormY) }
    var isDragging by remember { mutableStateOf(false) }

    LaunchedEffect(persistedNormX, persistedNormY, isDragging) {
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

    val clampedOffset = computeClampedOverlayPillOffset(
        normX = liveNormX,
        normY = liveNormY,
        defaultNormX = AppSettingsManager.DEFAULT_SYNC_STATUS_PILL_NORM_X,
        defaultNormY = AppSettingsManager.DEFAULT_SYNC_STATUS_PILL_NORM_Y,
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

    val applyDragDelta: (Float, Float) -> Unit = { dx, dy ->
        val currentOffset = computeClampedOverlayPillOffset(
            normX = liveNormX,
            normY = liveNormY,
            defaultNormX = AppSettingsManager.DEFAULT_SYNC_STATUS_PILL_NORM_X,
            defaultNormY = AppSettingsManager.DEFAULT_SYNC_STATUS_PILL_NORM_Y,
            containerWidthPx = latestContainerSize.width,
            containerHeightPx = latestContainerSize.height,
            pillWidthPx = latestPillSize.width,
            pillHeightPx = latestPillSize.height,
            safeLeftPx = latestSafeLeftPx,
            safeTopPx = latestSafeTopPx,
            safeRightPx = latestSafeRightPx,
            safeBottomPx = latestSafeBottomPx
        )
        val (nextX, nextY) = computeNormalizedOverlayPillOffset(
            pixelX = currentOffset.x + dx,
            pixelY = currentOffset.y + dy,
            defaultNormX = AppSettingsManager.DEFAULT_SYNC_STATUS_PILL_NORM_X,
            defaultNormY = AppSettingsManager.DEFAULT_SYNC_STATUS_PILL_NORM_Y,
            containerWidthPx = latestContainerSize.width,
            containerHeightPx = latestContainerSize.height,
            pillWidthPx = latestPillSize.width,
            pillHeightPx = latestPillSize.height,
            safeLeftPx = latestSafeLeftPx,
            safeTopPx = latestSafeTopPx,
            safeRightPx = latestSafeRightPx,
            safeBottomPx = latestSafeBottomPx
        )
        liveNormX = nextX
        liveNormY = nextY
    }

    val onlineColor = Color(0xFF10B981) // Emerald
    val offlineColor = Color(0xFFF59E0B) // Amber
    val activeAccent by animateColorAsState(
        targetValue = if (isOfflineLocalOnlyMode) offlineColor else onlineColor,
        animationSpec = tween(durationMillis = 250),
        label = "sync_status_pill_color"
    )

    val visualActivityInput = if (gateState?.isActive == true && activityState.pendingConfirmation == null) {
        activityState.copy(
            phase = com.example.voice.VoiceActivityPhase.PROCESSING,
            sessionState = com.example.voice.VoiceSessionState.PROCESSING_TTS
        )
    } else {
        activityState
    }
    val activityVisual = resolveVoiceActivityVisualSpec(visualActivityInput)
    val activityColor by animateColorAsState(
        targetValue = activityVisual.color,
        animationSpec = tween(durationMillis = 250),
        label = "voice_activity_pill_color"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "sync_pill_pulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 0.9f,
        targetValue = 1.48f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "sync_pill_dot_scale"
    )
    val rotationDeg by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "activity_icon_spin"
    )

    val modeTitle = if (isOfflineLocalOnlyMode) {
        stringResource(R.string.sync_pill_offline_label)
    } else {
        stringResource(R.string.sync_pill_online_label)
    }
    val modeSub = if (isOfflineLocalOnlyMode) {
        if (pendingQueuedCount > 0) {
            "${stringResource(R.string.sync_pill_offline_sub)} ($pendingQueuedCount)"
        } else {
            stringResource(R.string.sync_pill_offline_sub)
        }
    } else {
        stringResource(R.string.sync_pill_online_sub)
    }

    val activeGateState = gateState?.takeIf { it.isActive }
    val pendingConfirmation = activityState.pendingConfirmation
    val hasActiveGate = activeGateState != null || pendingConfirmation != null
    val isDestructivePending = activeGateState?.isDestructive
        ?: (pendingConfirmation?.timeoutPolicy == NavigationGateTimeoutPolicy.REQUIRE_CONFIRMATION_OR_CANCEL_ON_TIMEOUT)
    val effectiveRemainingMs = activeGateState?.remainingMs ?: pendingConfirmation?.remainingMs
    val effectiveTargetLabel = activeGateState?.targetLabel?.takeIf { it.isNotBlank() }
        ?: pendingConfirmation?.targetLabel.orEmpty()
    val effectiveProgress = activeGateState?.progress?.coerceIn(0.0f, 1.0f)
        ?: pendingConfirmation?.progressFraction
        ?: 0.0f
    val remainingSecsText = effectiveRemainingMs?.let {
        String.format(java.util.Locale.US, "%.1fs", (it.coerceAtLeast(0L) / 1000f))
    }.orEmpty()
    val effectiveSessionState = visualActivityInput.sessionState

    val latestHasPendingConfirm by rememberUpdatedState(hasActiveGate)
    val latestOnCancelConfirm by rememberUpdatedState(onCancelPendingConfirmation)
    val latestOnToggleActivity by rememberUpdatedState(onToggleActivityListening)
    val latestOnOpenDiagnostics by rememberUpdatedState(onOpenVoiceDiagnostics)
    val latestEffectiveSessionState by rememberUpdatedState(effectiveSessionState)
    val latestOnBargeIn by rememberUpdatedState(onBargeInAndResumeListening)
    val latestOnExplicitStop by rememberUpdatedState(onExplicitStopHandsFree)

    val handleActivityZoneTap: () -> Unit = {
        if (latestHasPendingConfirm) {
            latestOnCancelConfirm?.invoke()
        } else if (latestEffectiveSessionState == com.example.voice.VoiceSessionState.PROCESSING_TTS && latestOnBargeIn != null) {
            latestOnBargeIn?.invoke()
        } else {
            latestOnToggleActivity?.invoke()
        }
    }
    val activityLabel = when {
        hasActiveGate && isDestructivePending ->
            stringResource(R.string.activity_pill_confirm_cancel_label, remainingSecsText)
        hasActiveGate ->
            stringResource(R.string.activity_pill_cancel_label, remainingSecsText)
        effectiveSessionState == com.example.voice.VoiceSessionState.LISTENING ->
            stringResource(R.string.activity_pill_listening)
        effectiveSessionState == com.example.voice.VoiceSessionState.PROCESSING_TTS ->
            stringResource(R.string.activity_pill_processing)
        !activityState.isNetworkConnected ->
            stringResource(R.string.activity_pill_error_offline)
        else -> stringResource(R.string.activity_pill_paused)
    }
    val activitySub = if (hasActiveGate) {
        effectiveTargetLabel
    } else {
        activityState.statusDetail.ifBlank { effectiveSessionState.description }
    }
    val activityCd = if (hasActiveGate) {
        val cancelCd = stringResource(R.string.activity_pill_cancel_confirm_cd, effectiveTargetLabel)
        val countdownCd = stringResource(R.string.activity_pill_countdown_cd, remainingSecsText)
        "$cancelCd. $countdownCd"
    } else {
        stringResource(R.string.activity_pill_tap_cd, effectiveSessionState.displayLabel)
    }

    val chatThemeColors = com.example.ui.theme.LocalChatThemeColors.current
    val pillContainerColor by animateColorAsState(
        targetValue = chatThemeColors.statusPillContainer,
        animationSpec = tween(durationMillis = com.example.ui.theme.THEME_COLOR_TRANSITION_MS),
        label = "sync_pill_theme_container"
    )
    val pillBorderAccent by animateColorAsState(
        targetValue = if (effectiveSessionState == com.example.voice.VoiceSessionState.IDLE && !hasActiveGate) {
            chatThemeColors.statusPillBorder
        } else {
            activityColor
        },
        animationSpec = tween(durationMillis = com.example.ui.theme.THEME_COLOR_TRANSITION_MS),
        label = "sync_pill_theme_border"
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { containerSize = it }
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = pillContainerColor,
            border = BorderStroke(
                width = if (isDragging) 1.8.dp else 1.2.dp,
                color = pillBorderAccent.copy(alpha = if (isDragging) 0.95f else 0.80f)
            ),
            shadowElevation = if (isDragging) 10.dp else 4.dp,
            modifier = Modifier
                .offset { clampedOffset }
                .onSizeChanged { pillSize = it }
                .gemiLightBorder(
                    surfaceTarget = com.example.haptics.LightBorderSurfaceTarget.STATUS_PILLS,
                    cornerRadius = 999.dp
                )
                .testTag("persistent_draggable_sync_status_pill")
        ) {
            Row(
                modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // Guard 2 LEFT ZONE: Tap/long-press and swipe-dismiss kept in separate pointerInput blocks (zero drag-reposition modifiers)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(999.dp))
                        .background(activityColor.copy(alpha = 0.16f))
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onTap = { handleActivityZoneTap() },
                                onLongPress = { latestOnOpenDiagnostics?.invoke() }
                            )
                        }
                        .pointerInput(Unit) {
                            val swipeThresholdPx = with(this) { 36.dp.toPx() }
                            var dragX = 0f
                            var dragY = 0f
                            detectDragGestures(
                                onDragStart = {
                                    dragX = 0f
                                    dragY = 0f
                                },
                                onDragEnd = {
                                    if (!latestHasPendingConfirm &&
                                        hypot(dragX.toDouble(), dragY.toDouble()) >= swipeThresholdPx
                                    ) {
                                        val explicitStop = latestOnExplicitStop
                                        if (explicitStop != null) {
                                            explicitStop.invoke()
                                        } else if (latestEffectiveSessionState != com.example.voice.VoiceSessionState.IDLE) {
                                            latestOnToggleActivity?.invoke()
                                        }
                                    }
                                    dragX = 0f
                                    dragY = 0f
                                },
                                onDragCancel = {
                                    dragX = 0f
                                    dragY = 0f
                                },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    dragX += dragAmount.x
                                    dragY += dragAmount.y
                                }
                            )
                        }
                        .semantics(mergeDescendants = true) {
                            role = Role.Button
                            contentDescription = activityCd
                            onClick(label = activityCd) {
                                handleActivityZoneTap()
                                true
                            }
                            onLongClick(label = "Open voice diagnostics") {
                                latestOnOpenDiagnostics?.invoke()
                                true
                            }
                        }
                        .testTag("voice_activity_pill_zone")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(12.dp)) {
                            if (activityVisual.shouldPulse) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .scale(pulseScale)
                                        .clip(CircleShape)
                                        .background(activityColor.copy(alpha = 0.30f))
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(activityColor)
                            )
                        }
                        Icon(
                            imageVector = activityVisual.icon,
                            contentDescription = null,
                            tint = activityColor,
                            modifier = Modifier
                                .size(14.dp)
                                .then(if (activityVisual.shouldRotateIcon) Modifier.rotate(rotationDeg) else Modifier)
                        )
                        Column(verticalArrangement = Arrangement.Center) {
                            Text(
                                text = activityLabel,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp
                                ),
                                color = activityColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("voice_activity_pill_label")
                            )
                            Text(
                                text = activitySub,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Medium
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 112.dp)
                            )
                            if (hasActiveGate) {
                                LinearProgressIndicator(
                                    progress = { effectiveProgress },
                                    color = activityColor,
                                    trackColor = activityColor.copy(alpha = 0.22f),
                                    modifier = Modifier
                                        .width(96.dp)
                                        .padding(top = 3.dp)
                                        .height(3.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .testTag("voice_activity_pill_countdown_progress")
                                )
                            }
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .size(width = 1.dp, height = 24.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                )

                // Guard 2 RIGHT ZONE: Sync Chip & Drag Grip dedicated to drag + double-tap reset + sync toggle
                Row(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = { isDragging = true },
                                onDragEnd = {
                                    isDragging = false
                                    AppSettingsManager.setSyncStatusPillNormalizedOffset(context, liveNormX, liveNormY)
                                },
                                onDragCancel = {
                                    isDragging = false
                                    AppSettingsManager.setSyncStatusPillNormalizedOffset(context, liveNormX, liveNormY)
                                },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    applyDragDelta(dragAmount.x, dragAmount.y)
                                }
                            )
                        }
                        .testTag("sync_status_pill_right_drag_zone"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    val toggleCd = stringResource(R.string.sync_pill_toggle_cd)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(999.dp))
                            .background(activeAccent.copy(alpha = 0.14f))
                            .clickable { onToggleSyncMode() }
                            .semantics { contentDescription = "$toggleCd: $modeTitle ($modeSub)" }
                            .testTag("sync_status_pill_toggle_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = if (isOfflineLocalOnlyMode) Icons.Default.CloudUpload else Icons.Default.CloudDone,
                                contentDescription = null,
                                tint = activeAccent,
                                modifier = Modifier.size(14.dp)
                            )
                            Column(verticalArrangement = Arrangement.Center) {
                                Text(
                                    text = modeTitle,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.sp
                                    ),
                                    color = activeAccent,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("sync_status_pill_mode_label")
                                )
                                Text(
                                    text = modeSub,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Medium
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    val dragCd = stringResource(R.string.sync_pill_drag_cd)
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .clip(CircleShape)
                            .combinedClickable(
                                onClick = {},
                                onDoubleClick = {
                                    isDragging = false
                                    liveNormX = AppSettingsManager.DEFAULT_SYNC_STATUS_PILL_NORM_X
                                    liveNormY = AppSettingsManager.DEFAULT_SYNC_STATUS_PILL_NORM_Y
                                    AppSettingsManager.resetSyncStatusPillNormalizedOffset(context)
                                },
                                onLongClick = {
                                    isDragging = false
                                    liveNormX = AppSettingsManager.DEFAULT_SYNC_STATUS_PILL_NORM_X
                                    liveNormY = AppSettingsManager.DEFAULT_SYNC_STATUS_PILL_NORM_Y
                                    AppSettingsManager.resetSyncStatusPillNormalizedOffset(context)
                                }
                            )
                            .semantics { contentDescription = dragCd }
                            .testTag("sync_status_pill_drag_handle"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.DragIndicator,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Small draggable status indicator pill positioned near the bottom bar that explicitly
 * tracks the real-time health of the Chrome WebSocket Bridge, changing state visually and
 * textually when browser clients connect or disconnect.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DraggableChromeBridgeHealthPill(
    relayServerState: RelayServerState? = null,
    onOpenDiagnostics: () -> Unit = {},
    visible: Boolean = true,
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

    val bridgeState by ChromeBridgeSocketManager.bridgeState.collectAsStateWithLifecycle()
    val telemetryState by BridgeAndSyncTelemetryTracker.telemetryState.collectAsStateWithLifecycle()

    val (healthStatus, activeClients) = resolveEffectiveWebSocketHealthStatus(
        bridgeState = bridgeState,
        relayServerState = relayServerState,
        telemetrySnapshot = telemetryState
    )

    val persistedNormX by AppSettingsManager.wsBridgePillNormX.collectAsStateWithLifecycle()
    val persistedNormY by AppSettingsManager.wsBridgePillNormY.collectAsStateWithLifecycle()

    var liveNormX by remember { mutableFloatStateOf(persistedNormX) }
    var liveNormY by remember { mutableFloatStateOf(persistedNormY) }
    var isDragging by remember { mutableStateOf(false) }
    var showDetailReadout by remember { mutableStateOf(false) }

    LaunchedEffect(persistedNormX, persistedNormY, isDragging) {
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

    val clampedOffset = computeClampedOverlayPillOffset(
        normX = liveNormX,
        normY = liveNormY,
        defaultNormX = AppSettingsManager.DEFAULT_WS_BRIDGE_PILL_NORM_X,
        defaultNormY = AppSettingsManager.DEFAULT_WS_BRIDGE_PILL_NORM_Y,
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

    val applyDragDelta: (Float, Float) -> Unit = { dx, dy ->
        val currentOffset = computeClampedOverlayPillOffset(
            normX = liveNormX,
            normY = liveNormY,
            defaultNormX = AppSettingsManager.DEFAULT_WS_BRIDGE_PILL_NORM_X,
            defaultNormY = AppSettingsManager.DEFAULT_WS_BRIDGE_PILL_NORM_Y,
            containerWidthPx = latestContainerSize.width,
            containerHeightPx = latestContainerSize.height,
            pillWidthPx = latestPillSize.width,
            pillHeightPx = latestPillSize.height,
            safeLeftPx = latestSafeLeftPx,
            safeTopPx = latestSafeTopPx,
            safeRightPx = latestSafeRightPx,
            safeBottomPx = latestSafeBottomPx
        )
        val (nextX, nextY) = computeNormalizedOverlayPillOffset(
            pixelX = currentOffset.x + dx,
            pixelY = currentOffset.y + dy,
            defaultNormX = AppSettingsManager.DEFAULT_WS_BRIDGE_PILL_NORM_X,
            defaultNormY = AppSettingsManager.DEFAULT_WS_BRIDGE_PILL_NORM_Y,
            containerWidthPx = latestContainerSize.width,
            containerHeightPx = latestContainerSize.height,
            pillWidthPx = latestPillSize.width,
            pillHeightPx = latestPillSize.height,
            safeLeftPx = latestSafeLeftPx,
            safeTopPx = latestSafeTopPx,
            safeRightPx = latestSafeRightPx,
            safeBottomPx = latestSafeBottomPx
        )
        liveNormX = nextX
        liveNormY = nextY
    }

    val statusColor by animateColorAsState(
        targetValue = when (healthStatus) {
            WebSocketHealthStatus.CONNECTED -> Color(0xFF10B981)
            WebSocketHealthStatus.STANDBY_LISTENING -> Color(0xFF38BDF8)
            WebSocketHealthStatus.CLIENT_DISCONNECTED -> Color(0xFFF97316)
            WebSocketHealthStatus.OFFLINE_ERROR -> Color(0xFFEF4444)
        },
        animationSpec = tween(250),
        label = "ws_bridge_pill_color"
    )

    val statusIcon = when (healthStatus) {
        WebSocketHealthStatus.CONNECTED -> Icons.Default.Sync
        WebSocketHealthStatus.STANDBY_LISTENING -> Icons.Default.Wifi
        WebSocketHealthStatus.CLIENT_DISCONNECTED -> Icons.Default.ErrorOutline
        WebSocketHealthStatus.OFFLINE_ERROR -> Icons.Default.WifiOff
    }

    val statusLabel = when (healthStatus) {
        WebSocketHealthStatus.CONNECTED -> "${stringResource(R.string.ws_bridge_pill_connected)} ($activeClients)"
        WebSocketHealthStatus.STANDBY_LISTENING -> stringResource(R.string.ws_bridge_pill_standby)
        WebSocketHealthStatus.CLIENT_DISCONNECTED -> stringResource(R.string.ws_bridge_pill_disconnected)
        WebSocketHealthStatus.OFFLINE_ERROR -> stringResource(R.string.ws_bridge_pill_offline)
    }

    val latencyReadoutMs = maxOf(bridgeState.lastLatencyMs, telemetryState.latestBridgeLatencyMs)

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { containerSize = it }
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.93f),
            border = BorderStroke(
                width = if (isDragging) 1.7.dp else 1.dp,
                color = statusColor.copy(alpha = if (isDragging) 0.95f else 0.65f)
            ),
            shadowElevation = if (isDragging) 9.dp else 4.dp,
            modifier = Modifier
                .offset { clampedOffset }
                .onSizeChanged { pillSize = it }
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { isDragging = true },
                        onDragEnd = {
                            isDragging = false
                            AppSettingsManager.setWsBridgePillNormalizedOffset(context, liveNormX, liveNormY)
                        },
                        onDragCancel = {
                            isDragging = false
                            AppSettingsManager.setWsBridgePillNormalizedOffset(context, liveNormX, liveNormY)
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            applyDragDelta(dragAmount.x, dragAmount.y)
                        }
                    )
                }
                .testTag("draggable_chrome_ws_bridge_pill")
        ) {
            Row(
                modifier = Modifier.padding(start = 4.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                val dragCd = stringResource(R.string.ws_bridge_pill_drag_cd)
                Box(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .clip(CircleShape)
                        .combinedClickable(
                            onClick = {},
                            onDoubleClick = {
                                isDragging = false
                                liveNormX = AppSettingsManager.DEFAULT_WS_BRIDGE_PILL_NORM_X
                                liveNormY = AppSettingsManager.DEFAULT_WS_BRIDGE_PILL_NORM_Y
                                AppSettingsManager.resetWsBridgePillNormalizedOffset(context)
                            },
                            onLongClick = {
                                isDragging = false
                                liveNormX = AppSettingsManager.DEFAULT_WS_BRIDGE_PILL_NORM_X
                                liveNormY = AppSettingsManager.DEFAULT_WS_BRIDGE_PILL_NORM_Y
                                AppSettingsManager.resetWsBridgePillNormalizedOffset(context)
                            }
                        )
                        .semantics { contentDescription = dragCd }
                        .testTag("ws_bridge_pill_drag_handle"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.DragIndicator,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(15.dp)
                    )
                }

                Row(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(999.dp))
                        .background(statusColor.copy(alpha = 0.14f))
                        .combinedClickable(
                            onClick = { showDetailReadout = !showDetailReadout },
                            onLongClick = { onOpenDiagnostics() }
                        )
                        .padding(horizontal = 9.dp, vertical = 6.dp)
                        .testTag("ws_bridge_pill_status_chip"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Icon(
                        imageVector = statusIcon,
                        contentDescription = "Chrome WebSocket Bridge health: $statusLabel",
                        tint = statusColor,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp
                        ),
                        color = statusColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("ws_bridge_pill_status_text")
                    )
                    AnimatedVisibility(visible = showDetailReadout) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "• :${bridgeState.boundPort.takeIf { it > 0 } ?: 8765} (${latencyReadoutMs}ms)",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Compact, freely draggable floating recovery pill for **Adaptive Sync**, **Force Reset / Sync**,
 * and **Auto-Reset Error Correction** on Home and Chat screens.
 *
 * Includes:
 * - Drag handle (`adaptive_sync_pill_drag_handle`) with double-tap / long-press position reset.
 * - Live battery tier / error status badge (`adaptive_sync_pill_status_badge`).
 * - 1-tap **Force Sync** button (`adaptive_sync_pill_force_sync_button`) that clears stale errors,
 *   resets any stale manual override, and runs [SyncErrorAndFlushCoordinator.triggerManualFlushAndSync].
 * - 1-tap **Clear** errors button (`adaptive_sync_pill_clear_errors_button`) that clears sync,
 *   auth, and queued failure states via [SyncErrorAndFlushCoordinator.clearAllErrorsEverywhere].
 * - **Close (`X`)** dismiss button (`adaptive_sync_pill_dismiss_button`) persisted in
 *   [AppSettingsManager.adaptiveSyncResetPillEnabled].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DraggableAdaptiveSyncResetPill(
    visible: Boolean = true,
    onOpenAdaptiveSyncSettings: (() -> Unit)? = null,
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

    val batteryUiState by BatterySaverMonitorWorker.batterySaverUiState.collectAsStateWithLifecycle()
    val syncSnapshot by RoomFirestoreSyncStatusMonitor.syncSnapshot.collectAsStateWithLifecycle()
    val telemetry by BridgeAndSyncTelemetryTracker.telemetryState.collectAsStateWithLifecycle()
    val wakeSync by WakeAndKeywordCloudSyncEngine.syncStatus.collectAsStateWithLifecycle()

    val persistedNormX by AppSettingsManager.adaptiveSyncResetPillNormX.collectAsStateWithLifecycle()
    val persistedNormY by AppSettingsManager.adaptiveSyncResetPillNormY.collectAsStateWithLifecycle()

    var liveNormX by remember { mutableFloatStateOf(persistedNormX) }
    var liveNormY by remember { mutableFloatStateOf(persistedNormY) }
    var isDragging by remember { mutableStateOf(false) }
    var transientBadgeNotice by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(persistedNormX, persistedNormY, isDragging) {
        if (!isDragging) {
            liveNormX = persistedNormX
            liveNormY = persistedNormY
        }
    }

    LaunchedEffect(transientBadgeNotice) {
        if (transientBadgeNotice != null) {
            delay(2200L)
            transientBadgeNotice = null
        }
    }

    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var pillSize by remember { mutableStateOf(IntSize.Zero) }

    val edgeMarginPx = with(density) { 8.dp.roundToPx() }
    val safeLeftPx = safeDrawing.getLeft(density, layoutDirection) + edgeMarginPx
    val safeTopPx = safeDrawing.getTop(density) + edgeMarginPx
    val safeRightPx = safeDrawing.getRight(density, layoutDirection) + edgeMarginPx
    val safeBottomPx = safeDrawing.getBottom(density) + edgeMarginPx

    val clampedOffset = computeClampedOverlayPillOffset(
        normX = liveNormX,
        normY = liveNormY,
        defaultNormX = AppSettingsManager.DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_X,
        defaultNormY = AppSettingsManager.DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_Y,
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

    val applyDragDelta: (Float, Float) -> Unit = { dx, dy ->
        val currentOffset = computeClampedOverlayPillOffset(
            normX = liveNormX,
            normY = liveNormY,
            defaultNormX = AppSettingsManager.DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_X,
            defaultNormY = AppSettingsManager.DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_Y,
            containerWidthPx = latestContainerSize.width,
            containerHeightPx = latestContainerSize.height,
            pillWidthPx = latestPillSize.width,
            pillHeightPx = latestPillSize.height,
            safeLeftPx = latestSafeLeftPx,
            safeTopPx = latestSafeTopPx,
            safeRightPx = latestSafeRightPx,
            safeBottomPx = latestSafeBottomPx
        )
        val (nextX, nextY) = computeNormalizedOverlayPillOffset(
            pixelX = currentOffset.x + dx,
            pixelY = currentOffset.y + dy,
            defaultNormX = AppSettingsManager.DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_X,
            defaultNormY = AppSettingsManager.DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_Y,
            containerWidthPx = latestContainerSize.width,
            containerHeightPx = latestContainerSize.height,
            pillWidthPx = latestPillSize.width,
            pillHeightPx = latestPillSize.height,
            safeLeftPx = latestSafeLeftPx,
            safeTopPx = latestSafeTopPx,
            safeRightPx = latestSafeRightPx,
            safeBottomPx = latestSafeBottomPx
        )
        liveNormX = nextX
        liveNormY = nextY
    }

    val hasActiveSyncError = syncSnapshot.hasRecentSyncError ||
        !telemetry.lastFirestoreSyncSuccess ||
        !wakeSync.lastError.isNullOrBlank()
    val tier = batteryUiState.adaptiveSyncTier
    val baseTierColor = when {
        hasActiveSyncError -> Color(0xFFEF4444)
        tier == AdaptiveSyncBatteryTier.GREEN_ABOVE_50 -> Color(0xFF10B981)
        tier == AdaptiveSyncBatteryTier.HEALTHY_34_TO_50 -> Color(0xFF14B8A6)
        tier == AdaptiveSyncBatteryTier.ORANGE_LOW_POWER_33 -> Color(0xFFF59E0B)
        else -> Color(0xFFEF4444)
    }
    val accentColor by animateColorAsState(
        targetValue = baseTierColor,
        animationSpec = tween(250),
        label = "adaptive_sync_reset_pill_color"
    )

    val statusText = when {
        transientBadgeNotice != null -> transientBadgeNotice!!
        hasActiveSyncError -> "Err"
        syncSnapshot.totalPendingCount > 0 -> "${batteryUiState.batteryPercent}%•${syncSnapshot.totalPendingCount}"
        else -> "${batteryUiState.batteryPercent}%"
    }

    val dragCd = stringResource(R.string.adaptive_sync_pill_drag_cd)
    val forceSyncLabel = stringResource(R.string.adaptive_sync_pill_force_sync_label)
    val forceSyncCd = stringResource(R.string.adaptive_sync_pill_force_sync_cd)
    val clearLabel = stringResource(R.string.adaptive_sync_pill_clear_label)
    val clearCd = stringResource(R.string.adaptive_sync_pill_clear_cd)
    val dismissCd = stringResource(R.string.adaptive_sync_pill_dismiss_cd)

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { containerSize = it }
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
            border = BorderStroke(
                width = if (isDragging) 1.7.dp else 1.1.dp,
                color = accentColor.copy(alpha = if (isDragging) 0.95f else 0.70f)
            ),
            shadowElevation = if (isDragging) 10.dp else 4.dp,
            modifier = Modifier
                .offset { clampedOffset }
                .onSizeChanged { pillSize = it }
                .gemiLightBorder(
                    surfaceTarget = com.example.haptics.LightBorderSurfaceTarget.STATUS_PILLS,
                    cornerRadius = 999.dp
                )
                .testTag("draggable_adaptive_sync_reset_pill")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 2.dp, vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                // Drag Handle (with double-tap / long-click position reset)
                Box(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .clip(CircleShape)
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = { isDragging = true },
                                onDragEnd = {
                                    isDragging = false
                                    AppSettingsManager.setAdaptiveSyncResetPillNormalizedOffset(
                                        context,
                                        liveNormX,
                                        liveNormY
                                    )
                                },
                                onDragCancel = {
                                    isDragging = false
                                    AppSettingsManager.setAdaptiveSyncResetPillNormalizedOffset(
                                        context,
                                        liveNormX,
                                        liveNormY
                                    )
                                },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    applyDragDelta(dragAmount.x, dragAmount.y)
                                }
                            )
                        }
                        .combinedClickable(
                            onClick = {},
                            onDoubleClick = {
                                isDragging = false
                                liveNormX = AppSettingsManager.DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_X
                                liveNormY = AppSettingsManager.DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_Y
                                AppSettingsManager.resetAdaptiveSyncResetPillNormalizedOffset(context)
                                transientBadgeNotice = "Reset Pos"
                            },
                            onLongClick = {
                                isDragging = false
                                liveNormX = AppSettingsManager.DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_X
                                liveNormY = AppSettingsManager.DEFAULT_ADAPTIVE_SYNC_RESET_PILL_NORM_Y
                                AppSettingsManager.resetAdaptiveSyncResetPillNormalizedOffset(context)
                                transientBadgeNotice = "Reset Pos"
                            }
                        )
                        .semantics { contentDescription = dragCd }
                        .testTag("adaptive_sync_pill_drag_handle"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.DragIndicator,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }

                // Compact Status Badge (tap to open Adaptive Sync Settings if wired)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(999.dp))
                        .then(
                            if (onOpenAdaptiveSyncSettings != null) {
                                Modifier.clickable { onOpenAdaptiveSyncSettings() }
                            } else {
                                Modifier
                            }
                        )
                        .semantics {
                            contentDescription = "Adaptive Sync status $statusText"
                        }
                        .testTag("adaptive_sync_pill_status_badge")
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(accentColor.copy(alpha = 0.14f))
                            .padding(horizontal = 7.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(accentColor)
                        )
                        Icon(
                            imageVector = if (hasActiveSyncError) Icons.Default.ErrorOutline else Icons.Default.Bolt,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp
                            ),
                            color = accentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("adaptive_sync_pill_status_text")
                        )
                    }
                }

                // 1-Tap Force Reset / Force Sync Button
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(999.dp))
                        .clickable {
                            if (batteryUiState.isManualLowBatterySyncOverride) {
                                BatterySaverMonitorWorker.resetManualSyncOverride(
                                    context = context,
                                    reason = "adaptive_sync_floating_pill_reset"
                                )
                            }
                            SyncErrorAndFlushCoordinator.clearAllErrorsEverywhere(
                                context = context,
                                triggerFlushAfterReset = false,
                                reason = "adaptive_sync_floating_pill_force_sync"
                            )
                            val flushRes = SyncErrorAndFlushCoordinator.triggerManualFlushAndSync(
                                context = context,
                                source = "adaptive_sync_floating_pill"
                            )
                            com.example.haptics.HapticFeedbackManager.triggerUiGestureTick(
                                context = context,
                                constantKind = com.example.haptics.HapticConstantKind.CONFIRM,
                                triggerLabel = "Adaptive Sync Floating Pill Force Sync"
                            )
                            transientBadgeNotice = "Synced"
                            Toast.makeText(context, flushRes.noticeMessage, Toast.LENGTH_SHORT).show()
                        }
                        .semantics { contentDescription = forceSyncCd }
                        .testTag("adaptive_sync_pill_force_sync_button")
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Sync,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = forceSyncLabel,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp
                            ),
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1
                        )
                    }
                }

                // 1-Tap Clear Errors Button
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(999.dp))
                        .clickable {
                            SyncErrorAndFlushCoordinator.clearAllErrorsEverywhere(
                                context = context,
                                triggerFlushAfterReset = false,
                                reason = "adaptive_sync_floating_pill_clear"
                            )
                            com.example.haptics.HapticFeedbackManager.triggerUiGestureTick(
                                context = context,
                                constantKind = com.example.haptics.HapticConstantKind.CLOCK_TICK,
                                triggerLabel = "Adaptive Sync Floating Pill Clear Errors"
                            )
                            transientBadgeNotice = "Cleared"
                            Toast.makeText(
                                context,
                                "Sync, auth, and transient UI errors cleared.",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        .semantics { contentDescription = clearCd }
                        .testTag("adaptive_sync_pill_clear_errors_button")
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(
                                if (hasActiveSyncError) {
                                    MaterialTheme.colorScheme.error.copy(alpha = 0.16f)
                                } else {
                                    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
                                }
                            )
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            tint = if (hasActiveSyncError) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = clearLabel,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp
                            ),
                            color = if (hasActiveSyncError) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                            maxLines = 1
                        )
                    }
                }

                // Close (X) Dismiss Button
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .clip(CircleShape)
                        .clickable {
                            AppSettingsManager.setAdaptiveSyncResetPillEnabled(context, false)
                            com.example.haptics.HapticFeedbackManager.triggerUiGestureTick(
                                context = context,
                                constantKind = com.example.haptics.HapticConstantKind.TOGGLE_OFF,
                                triggerLabel = "Adaptive Sync Floating Pill Dismissed"
                            )
                        }
                        .semantics { contentDescription = dismissCd }
                        .testTag("adaptive_sync_pill_dismiss_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }
    }
}

/**
 * Compact top-bar restore chip shown on Home and Chat screens when [DraggableAdaptiveSyncResetPill]
 * has been dismissed, allowing 1-tap re-enablement.
 */
@Composable
fun AdaptiveSyncPillRestoreChip(
    visible: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    testTag: String = "adaptive_sync_pill_restore_chip"
) {
    if (!visible) return
    val restoreLabel = stringResource(R.string.adaptive_sync_pill_restore_chip_label)
    val restoreCd = stringResource(R.string.adaptive_sync_pill_restore_chip_cd)

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = restoreCd
            }
            .testTag(testTag)
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Sync,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = restoreLabel,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp
                    ),
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1
                )
            }
        }
    }
}
