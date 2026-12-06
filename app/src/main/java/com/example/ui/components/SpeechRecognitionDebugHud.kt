package com.example.ui.components

import com.example.ui.*
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.MainViewModel
import com.example.util.AppSettingsManager
import com.example.util.LatencyDebugMetrics
import com.example.voice.SpeechRecognitionCoordinator.SpeechLoopUiState
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

/**
 * Maps [SpeechLoopUiState] to distinct visual styling (background, border, foreground, and icon)
 * so developers and users can immediately distinguish between 'Passive Listening', 'Dictating',
 * 'Processing', and 'Paused / Idle'.
 */
internal data class SpeechLoopStateVisuals(
    val containerColor: Color,
    val borderColor: Color,
    val contentColor: Color,
    val dotColor: Color,
    val icon: ImageVector
)

@Composable
internal fun rememberSpeechLoopStateVisuals(state: SpeechLoopUiState): SpeechLoopStateVisuals {
    return when (state) {
        SpeechLoopUiState.PASSIVE_LISTENING -> SpeechLoopStateVisuals(
            containerColor = Color(0xFF064E3B).copy(alpha = 0.92f),
            borderColor = Color(0xFF10B981),
            contentColor = Color(0xFFD1FAE5),
            dotColor = Color(0xFF34D399),
            icon = Icons.Default.Hearing
        )
        SpeechLoopUiState.DICTATING -> SpeechLoopStateVisuals(
            containerColor = Color(0xFF7F1D1D).copy(alpha = 0.94f),
            borderColor = Color(0xFFF87171),
            contentColor = Color(0xFFFEE2E2),
            dotColor = Color(0xFFEF4444),
            icon = Icons.Default.Mic
        )
        SpeechLoopUiState.PROCESSING -> SpeechLoopStateVisuals(
            containerColor = Color(0xFF78350F).copy(alpha = 0.94f),
            borderColor = Color(0xFFFBBF24),
            contentColor = Color(0xFFFEF3C7),
            dotColor = Color(0xFFF59E0B),
            icon = Icons.Default.AutoAwesome
        )
        SpeechLoopUiState.PAUSED_CONTENTION -> SpeechLoopStateVisuals(
            containerColor = Color(0xFF451A03).copy(alpha = 0.92f),
            borderColor = Color(0xFFF59E0B),
            contentColor = Color(0xFFFEF3C7),
            dotColor = Color(0xFFFBBF24),
            icon = Icons.Default.MicOff
        )
        SpeechLoopUiState.PAUSED_OR_IDLE -> SpeechLoopStateVisuals(
            containerColor = Color(0xFF1E293B).copy(alpha = 0.90f),
            borderColor = Color(0xFF64748B),
            contentColor = Color(0xFFE2E8F0),
            dotColor = Color(0xFF94A3B8),
            icon = Icons.Default.MicOff
        )
    }
}

/**
 * Isolated visual status indicator pill that differentiates between
 * 'Passive Listening', 'Dictating', 'Processing', and 'Paused / Idle'.
 *
 * Collects [loopStateFlow] inside its own composable scope so parent screens do not recompose.
 */
@Composable
fun SpeechRecognitionStatusPill(
    loopStateFlow: StateFlow<SpeechLoopUiState>,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val loopState by loopStateFlow.collectAsStateWithLifecycle()
    val visuals = rememberSpeechLoopStateVisuals(loopState)

    Surface(
        color = visuals.containerColor,
        shape = RoundedCornerShape(50),
        modifier = modifier
            .wrapContentSize()
            .border(1.dp, visuals.borderColor, RoundedCornerShape(50))
            .then(
                if (onClick != null) {
                    Modifier.clickable(onClick = onClick)
                } else {
                    Modifier
                }
            )
            .semantics {
                contentDescription = "Speech Recognition State: ${loopState.label}"
            }
            .testTag("speech_recognition_status_pill")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(visuals.dotColor)
            )
            Icon(
                imageVector = visuals.icon,
                contentDescription = null,
                tint = visuals.contentColor,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = loopState.label,
                color = visuals.contentColor,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 11.sp
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("speech_recognition_status_label")
            )
        }
    }
}

/**
 * Floating, collapsible on-screen debug HUD overlay for [com.example.voice.SpeechRecognitionCoordinator].
 *
 * Architectural Guarantees:
 * 1. **Recomposition Isolation**: Reads `viewModel.speechDebugHudState` and `viewModel.isSpeechDebugHudExpanded`
 *    internally inside its own isolated composable scope so `MainActivity`'s root content and child
 *    screens never recompose on speech coordinator transitions. Unthrottled live RMS is omitted.
 * 2. **Touch Passthrough**: Uses `Modifier.wrapContentSize()` on its container when collapsed/floating
 *    so it never intercepts touch events or back gestures intended for the underlying chat UI.
 * 3. **Fixed Ring Buffer**: Displays the 5 most recent transitions from the coordinator's fixed-size
 *    `ArrayDeque(5)` ring buffer, alongside rate-limiter bypass status, counters, and a Copy button.
 */
@Composable
fun SpeechRecognitionDebugHudOverlay(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier
) {
    val hudState by viewModel.speechDebugHudState.collectAsStateWithLifecycle()
    val latencyMetrics by viewModel.latencyMetrics.collectAsStateWithLifecycle()
    val isExpanded by viewModel.isSpeechDebugHudExpanded.collectAsStateWithLifecycle()
    val savedNormX by AppSettingsManager.silentDebugHudNormX.collectAsStateWithLifecycle()
    val savedNormY by AppSettingsManager.silentDebugHudNormY.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var localNormX by remember(savedNormX) { mutableFloatStateOf(savedNormX.coerceIn(0f, 1f)) }
    var localNormY by remember(savedNormY) { mutableFloatStateOf(savedNormY.coerceIn(0f, 1f)) }
    var hudSize by remember { mutableStateOf(IntSize.Zero) }

    val visuals = rememberSpeechLoopStateVisuals(hudState.loopState)
    val isBtRoute = latencyMetrics.activeAudioInputRoute == LatencyDebugMetrics.ROUTE_BT
    val routeBadgeBg = if (isBtRoute) Color(0xFF0284C7) else Color(0xFF334155)
    val routeBadgeFg = if (isBtRoute) Color(0xFFE0F2FE) else Color(0xFFE2E8F0)

    // BoxWithConstraints carries zero pointer modifiers so touches outside the floating HUD pass straight through.
    BoxWithConstraints(
        modifier = modifier.fillMaxSize()
    ) {
        val maxDragX = (constraints.maxWidth - hudSize.width).coerceAtLeast(0).toFloat()
        val maxDragY = (constraints.maxHeight - hudSize.height).coerceAtLeast(0).toFloat()
        val pixelOffsetX = (localNormX.coerceIn(0f, 1f) * maxDragX).coerceIn(0f, maxDragX)
        val pixelOffsetY = (localNormY.coerceIn(0f, 1f) * maxDragY).coerceIn(0f, maxDragY)

        Box(
            modifier = Modifier
                .wrapContentSize()
                .onSizeChanged { hudSize = it }
                .offset { IntOffset(pixelOffsetX.roundToInt(), pixelOffsetY.roundToInt()) }
                .pointerInput(maxDragX, maxDragY) {
                    detectDragGestures(
                        onDrag = { change, dragAmount ->
                            change.consume()
                            if (maxDragX > 0f) {
                                localNormX = ((localNormX * maxDragX + dragAmount.x) / maxDragX).coerceIn(0f, 1f)
                            }
                            if (maxDragY > 0f) {
                                localNormY = ((localNormY * maxDragY + dragAmount.y) / maxDragY).coerceIn(0f, 1f)
                            }
                        },
                        onDragEnd = {
                            AppSettingsManager.setSilentDebugHudNormalizedPosition(context, localNormX, localNormY)
                        },
                        onDragCancel = {
                            AppSettingsManager.setSilentDebugHudNormalizedPosition(context, localNormX, localNormY)
                        }
                    )
                }
                .testTag("speech_debug_hud_overlay")
        ) {
            Surface(
                color = Color(0xFF0F172A).copy(alpha = 0.94f),
                shape = RoundedCornerShape(14.dp),
                shadowElevation = 6.dp,
                modifier = Modifier
                    .wrapContentSize()
                    .animateContentSize(
                        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing)
                    )
                    .widthIn(max = if (isExpanded) 356.dp else 292.dp)
                    .border(1.dp, visuals.borderColor.copy(alpha = 0.85f), RoundedCornerShape(14.dp))
            ) {
                Column(
                    modifier = Modifier
                        .wrapContentSize()
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    // Header / Collapsed Pill Row
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .wrapContentSize()
                            .clickable { viewModel.toggleSpeechDebugHudExpanded() }
                            .semantics {
                                contentDescription =
                                    "Speech & Latency HUD: ${hudState.loopState.label}, route ${latencyMetrics.activeAudioInputRoute}. Tap to ${if (isExpanded) "collapse" else "expand"}."
                            }
                            .testTag("speech_debug_hud_toggle_row")
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(visuals.dotColor)
                        )
                        Icon(
                            imageVector = visuals.icon,
                            contentDescription = null,
                            tint = visuals.contentColor,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = hudState.loopState.label,
                            color = visuals.contentColor,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .testTag("speech_debug_hud_state_text")
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(routeBadgeBg)
                                .padding(horizontal = 4.dp, vertical = 1.dp)
                                .semantics(mergeDescendants = true) {}
                                .testTag("speech_debug_hud_audio_route_badge")
                        ) {
                            Text(
                                text = latencyMetrics.activeAudioInputRoute,
                                color = routeBadgeFg,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 9.sp
                                ),
                                maxLines = 1
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.BugReport,
                            contentDescription = null,
                            tint = Color(0xFF94A3B8),
                            modifier = Modifier.size(12.dp)
                        )
                        Icon(
                            imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (isExpanded) "Collapse Debug HUD" else "Expand Debug HUD",
                            tint = Color(0xFFCBD5E1),
                            modifier = Modifier.size(16.dp)
                        )
                    }

                // Expanded Diagnostic Details with Smooth Fade & Scale Transition Animation
                AnimatedVisibility(
                    visible = isExpanded,
                    enter = fadeIn(
                        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing)
                    ) + scaleIn(
                        initialScale = 0.92f,
                        transformOrigin = TransformOrigin(0.5f, 0f),
                        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing)
                    ) + expandVertically(
                        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing)
                    ),
                    exit = fadeOut(
                        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing)
                    ) + scaleOut(
                        targetScale = 0.92f,
                        transformOrigin = TransformOrigin(0.5f, 0f),
                        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing)
                    ) + shrinkVertically(
                        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing)
                    )
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp)
                            .testTag("speech_debug_hud_expanded_content")
                    ) {
                        // Rate-Limiter Bypass Status Badge
                        val bypassColor = if (hudState.isRateLimiterBypassed) {
                            Color(0xFF34D399)
                        } else if (hudState.lastRateLimitBypassStatus.startsWith("RATE_LIMITED")) {
                            Color(0xFFF87171)
                        } else {
                            Color(0xFF93C5FD)
                        }
                        Text(
                            text = "Rate-Limit: ${hudState.lastRateLimitBypassStatus}",
                            color = bypassColor,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 10.sp
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("speech_debug_hud_bypass_text")
                        )

                        // Counters & Hardware Mutex Flags Row
                        Text(
                            text = "Idle:${hudState.consecutiveIdleTimeouts} | Trans:${hudState.consecutiveTransientErrors} | Err:${hudState.totalErrors} | Rec:${hudState.recognizerRecreationCount}",
                            color = Color(0xFFCBD5E1),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("speech_debug_hud_counters_text")
                        )

                        Text(
                            text = "FSM:${hudState.voiceSessionState.name} | FocusMutex:${hudState.isExclusiveAudioFocusHeld} | Mic:${hudState.isListening}",
                            color = Color(0xFF94A3B8),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.5.sp
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )

                        Text(
                            text = "Silence:${hudState.anchoredPartialFloorMs}/${hudState.anchoredPossiblyCompleteSilenceMs}/${hudState.anchoredCompleteSilenceMs}ms [${hudState.anchoredSilenceStateLabel}]",
                            color = Color(0xFF67E8F9),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.5.sp
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("speech_debug_hud_silence_thresholds_text")
                        )

                        // Unified Latency Telemetry Section (Wake Delay + Audio Route + Gemini API Streaming)
                        val wakeLatencyLabel = latencyMetrics.wakeDetectionLatencyMs?.let { "${it}ms" } ?: "--"
                        val actualDelayLabel = latencyMetrics.wakeToStreamActualMs?.let { "${it}ms" } ?: "--"
                        Text(
                            text = "Wake:$wakeLatencyLabel | Delay:${latencyMetrics.wakeToStreamDelayConfiguredMs}ms/$actualDelayLabel [${latencyMetrics.activeAudioInputRoute}]",
                            color = Color(0xFF38BDF8),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 9.5.sp
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("speech_debug_hud_wake_latency_text")
                        )
                        val ttftLabel = latencyMetrics.geminiTtftMs?.let { "${it}ms" } ?: "--"
                        val avgChunkLabel = latencyMetrics.geminiAvgChunkIntervalMs?.let { "${it}ms" } ?: "--"
                        val lastChunkLabel = latencyMetrics.geminiLastChunkIntervalMs?.let { "${it}ms" } ?: "--"
                        val totalStreamLabel = latencyMetrics.geminiTotalStreamMs?.let { "${it}ms" } ?: "--"
                        val modelLabel = latencyMetrics.activeModelName.ifBlank { "gemini" }
                        Text(
                            text = "$modelLabel | TTFT:$ttftLabel | Chk:$avgChunkLabel/$lastChunkLabel | Tot:$totalStreamLabel (${latencyMetrics.geminiChunkCount})",
                            color = Color(0xFFA7F3D0),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.5.sp
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("speech_debug_hud_latency_summary")
                        )

                        Spacer(modifier = Modifier.height(2.dp))

                        // Last 5 Transition Logs from Fixed Ring Buffer
                        Text(
                            text = "Last 5 Transitions (Ring Buffer):",
                            color = Color(0xFFE2E8F0),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 10.sp
                            )
                        )

                        Column(
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF020617).copy(alpha = 0.85f))
                                .padding(6.dp)
                                .testTag("speech_debug_hud_transitions_list")
                        ) {
                            if (hudState.recentTransitions.isEmpty()) {
                                Text(
                                    text = "No transitions recorded yet",
                                    color = Color(0xFF64748B),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 9.5.sp
                                    )
                                )
                            } else {
                                hudState.recentTransitions.forEachIndexed { index, transitionLine ->
                                    Text(
                                        text = "${index + 1}. $transitionLine",
                                        color = Color(0xFFBAE6FD),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 9.sp,
                                            lineHeight = 11.sp
                                        ),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        // Action Buttons Row (Copy All Logs & Clear)
                        Row(
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 2.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xFF1E293B))
                                    .clickable {
                                        viewModel.copyDebugHudLogsToClipboard(context)
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                    .semantics {
                                        contentDescription = "Copy All Logs"
                                    }
                                    .testTag("speech_debug_hud_copy_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ContentCopy,
                                    contentDescription = "Copy All Debug HUD Logs",
                                    tint = Color(0xFF38BDF8),
                                    modifier = Modifier.size(12.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "Copy All Logs",
                                    color = Color(0xFF38BDF8),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 10.sp
                                    ),
                                    modifier = Modifier.testTag("speech_debug_hud_copy_all_logs_label")
                                )
                            }

                            Spacer(modifier = Modifier.width(8.dp))

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xFF1E293B))
                                    .clickable {
                                        viewModel.clearDiagnosticTraceLogs()
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                    .testTag("speech_debug_hud_clear_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.DeleteSweep,
                                    contentDescription = "Clear Debug HUD Logs",
                                    tint = Color(0xFFFCA5A5),
                                    modifier = Modifier.size(12.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "Clear",
                                    color = Color(0xFFFCA5A5),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 10.sp
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
        }
    }
}
