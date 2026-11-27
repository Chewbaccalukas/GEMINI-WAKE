package com.example.ui.components

import android.widget.Toast
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.bridge.RelayServerState
import com.example.coupler.ChromeBridgeSocketManager
import com.example.util.AppSettingsManager
import com.example.util.BridgeAndSyncTelemetryTracker
import com.example.util.DiagnosticMinuteBucket
import com.example.util.PacketVerificationState
import com.example.util.SixtyMinuteBridgeDiagnosticsSummary
import com.example.util.WebSocketHealthStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

enum class DiagnosticsMetricFocus(val label: String, val tag: String) {
    OVERVIEW("Overview", "diagnostics_60m_filter_overview"),
    LATENCY("Bridge Latency", "diagnostics_60m_filter_latency"),
    STABILITY("WS Stability", "diagnostics_60m_filter_stability"),
    FIRESTORE("Firestore Perf", "diagnostics_60m_filter_firestore")
}

private fun evalCubicBezier(p0: Offset, p1: Offset, p2: Offset, p3: Offset, t: Float): Offset {
    val u = 1f - t
    val tt = t * t
    val uu = u * u
    val uuu = uu * u
    val ttt = tt * t
    return Offset(
        x = uuu * p0.x + 3f * uu * t * p1.x + 3f * u * tt * p2.x + ttt * p3.x,
        y = uuu * p0.y + 3f * uu * t * p1.y + 3f * u * tt * p2.y + ttt * p3.y
    )
}

/**
 * Animated D3-style native Compose node-link sync-status indicator inside the Settings UI.
 * Displays live data packets moving along curved force-style Bezier links between the
 * Chrome WebSocket Bridge node, the Checksum Verification Gate, and Cloud Firestore.
 */
@Composable
fun AnimatedBridgeFirestorePacketFlowCard(
    relayServerState: RelayServerState? = null,
    isOfflineLocalOnlyMode: Boolean? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val bridgeState by ChromeBridgeSocketManager.bridgeState.collectAsStateWithLifecycle()
    val telemetryState by BridgeAndSyncTelemetryTracker.telemetryState.collectAsStateWithLifecycle()
    val globalOfflineMode by AppSettingsManager.offlineQuestQueueingEnabled.collectAsStateWithLifecycle()
    val effectiveOfflineMode = isOfflineLocalOnlyMode ?: globalOfflineMode

    val (wsStatus, activeClients) = resolveEffectiveWebSocketHealthStatus(
        bridgeState = bridgeState,
        relayServerState = relayServerState,
        telemetrySnapshot = telemetryState
    )

    val infiniteTransition = rememberInfiniteTransition(label = "d3_packet_flow_anim")
    val flowPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "packet_flow_phase"
    )
    val harmonicDrift by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "node_harmonic_drift"
    )

    var lastProbeResultLabel by remember { mutableStateOf<String?>(null) }

    val emeraldColor = Color(0xFF10B981)
    val cyanColor = Color(0xFF38BDF8)
    val amberColor = Color(0xFFF59E0B)
    val coralColor = Color(0xFFF97316)
    val redColor = Color(0xFFEF4444)
    val violetColor = Color(0xFFA855F7)

    val bridgeNodeColor = when (wsStatus) {
        WebSocketHealthStatus.CONNECTED -> emeraldColor
        WebSocketHealthStatus.STANDBY_LISTENING -> cyanColor
        WebSocketHealthStatus.CLIENT_DISCONNECTED -> coralColor
        WebSocketHealthStatus.OFFLINE_ERROR -> redColor
    }
    val firestoreNodeColor = if (effectiveOfflineMode) amberColor else emeraldColor
    val surfaceLineColor = MaterialTheme.colorScheme.outlineVariant

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_animated_packet_flow_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, bridgeNodeColor.copy(alpha = 0.45f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Shield,
                        contentDescription = null,
                        tint = bridgeNodeColor
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.settings_packet_flow_title),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = stringResource(R.string.settings_packet_flow_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = (if (effectiveOfflineMode) amberColor else emeraldColor).copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, (if (effectiveOfflineMode) amberColor else emeraldColor).copy(alpha = 0.55f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = if (effectiveOfflineMode) Icons.Default.CloudUpload else Icons.Default.CloudDone,
                            contentDescription = null,
                            tint = if (effectiveOfflineMode) amberColor else emeraldColor,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = if (effectiveOfflineMode) "LOCAL QUEUE" else "LIVE VERIFIED",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp
                            ),
                            color = if (effectiveOfflineMode) amberColor else emeraldColor
                        )
                    }
                }
            }

            // Native Compose D3-style Force / Node-Link Live Packet Flow Canvas
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(152.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                val flowDesc = "Live packet verification flow between Chrome WebSocket Bridge (${wsStatus.shortLabel}) and Cloud Firestore (${if (effectiveOfflineMode) "Offline local queue" else "Online synced"})"
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp)
                        .semantics { contentDescription = flowDesc }
                        .testTag("settings_packet_flow_canvas")
                ) {
                    val w = size.width
                    val h = size.height
                    val centerY = h * 0.46f

                    val bridgePos = Offset(
                        x = w * 0.14f,
                        y = centerY + sin(harmonicDrift.toDouble()).toFloat() * 3.5f
                    )
                    val verifierPos = Offset(
                        x = w * 0.50f,
                        y = centerY + cos((harmonicDrift * 1.15f).toDouble()).toFloat() * 3.0f
                    )
                    val firestorePos = Offset(
                        x = w * 0.86f,
                        y = centerY + sin((harmonicDrift + 1.4f).toDouble()).toFloat() * 3.5f
                    )

                    val arcLift = h * 0.24f
                    val upCtrl1 = Offset((bridgePos.x + verifierPos.x) * 0.5f, centerY - arcLift)
                    val upCtrl2 = Offset((verifierPos.x + firestorePos.x) * 0.5f, centerY - arcLift)
                    val downCtrl1 = Offset((firestorePos.x + verifierPos.x) * 0.5f, centerY + arcLift)
                    val downCtrl2 = Offset((verifierPos.x + bridgePos.x) * 0.5f, centerY + arcLift)

                    val railStroke = Stroke(
                        width = 2.5f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), phase = -flowPhase * 36f)
                    )

                    val uplinkPath1 = Path().apply {
                        moveTo(bridgePos.x, bridgePos.y)
                        cubicTo(upCtrl1.x, upCtrl1.y, upCtrl1.x, upCtrl1.y, verifierPos.x, verifierPos.y)
                    }
                    val uplinkPath2 = Path().apply {
                        moveTo(verifierPos.x, verifierPos.y)
                        cubicTo(upCtrl2.x, upCtrl2.y, upCtrl2.x, upCtrl2.y, firestorePos.x, firestorePos.y)
                    }
                    val downlinkPath1 = Path().apply {
                        moveTo(firestorePos.x, firestorePos.y)
                        cubicTo(downCtrl1.x, downCtrl1.y, downCtrl1.x, downCtrl1.y, verifierPos.x, verifierPos.y)
                    }
                    val downlinkPath2 = Path().apply {
                        moveTo(verifierPos.x, verifierPos.y)
                        cubicTo(downCtrl2.x, downCtrl2.y, downCtrl2.x, downCtrl2.y, bridgePos.x, bridgePos.y)
                    }

                    drawPath(uplinkPath1, color = bridgeNodeColor.copy(alpha = 0.50f), style = railStroke)
                    drawPath(
                        uplinkPath2,
                        color = (if (effectiveOfflineMode) amberColor else emeraldColor).copy(alpha = if (effectiveOfflineMode) 0.28f else 0.55f),
                        style = railStroke
                    )
                    drawPath(
                        downlinkPath1,
                        color = violetColor.copy(alpha = if (effectiveOfflineMode) 0.20f else 0.45f),
                        style = railStroke
                    )
                    drawPath(downlinkPath2, color = cyanColor.copy(alpha = 0.45f), style = railStroke)

                    val recentEvents = telemetryState.recentPacketEvents
                    val activeParticleCount = if (wsStatus == WebSocketHealthStatus.OFFLINE_ERROR) 1 else 4
                    for (i in 0 until activeParticleCount) {
                        val stagger = (flowPhase + i * (1f / activeParticleCount)) % 1f
                        val eventAtSlot = recentEvents.getOrNull(recentEvents.lastIndex - i)
                        val isOfflineQueuedSlot = effectiveOfflineMode ||
                            eventAtSlot?.verificationState == PacketVerificationState.QUEUED_OFFLINE

                        val p1 = evalCubicBezier(bridgePos, upCtrl1, upCtrl1, verifierPos, stagger)
                        drawCircle(color = cyanColor.copy(alpha = 0.28f), radius = 12f, center = p1)
                        drawCircle(color = cyanColor, radius = 5.5f, center = p1)

                        if (!isOfflineQueuedSlot) {
                            val p2 = evalCubicBezier(verifierPos, upCtrl2, upCtrl2, firestorePos, stagger)
                            drawCircle(color = emeraldColor.copy(alpha = 0.30f), radius = 12.5f, center = p2)
                            drawCircle(color = emeraldColor, radius = 6f, center = p2)
                        } else {
                            val orbitAngle = stagger * (2.0 * PI).toFloat()
                            val queuedDot = Offset(
                                x = verifierPos.x + cos(orbitAngle.toDouble()).toFloat() * 24f,
                                y = verifierPos.y + sin(orbitAngle.toDouble()).toFloat() * 24f
                            )
                            drawCircle(color = amberColor, radius = 4.5f, center = queuedDot)
                        }

                        if (!effectiveOfflineMode && wsStatus != WebSocketHealthStatus.OFFLINE_ERROR && i % 2 == 0) {
                            val ackProgress = (stagger + 0.5f) % 1f
                            val ackPt = if (ackProgress < 0.5f) {
                                evalCubicBezier(firestorePos, downCtrl1, downCtrl1, verifierPos, ackProgress * 2f)
                            } else {
                                evalCubicBezier(verifierPos, downCtrl2, downCtrl2, bridgePos, (ackProgress - 0.5f) * 2f)
                            }
                            drawCircle(color = violetColor.copy(alpha = 0.26f), radius = 10f, center = ackPt)
                            drawCircle(color = violetColor, radius = 4.5f, center = ackPt)
                        }
                    }

                    val nodeRadius = 22f
                    val verifierPulse = 24f + sin((flowPhase * 2.0 * PI).toDouble()).toFloat() * 4.5f

                    drawCircle(color = bridgeNodeColor.copy(alpha = 0.20f), radius = nodeRadius + 10f, center = bridgePos)
                    drawCircle(color = bridgeNodeColor, radius = nodeRadius, center = bridgePos)
                    drawCircle(color = Color.White.copy(alpha = 0.9f), radius = 8f, center = bridgePos)

                    val verifierColor = if (effectiveOfflineMode) amberColor else cyanColor
                    drawCircle(color = verifierColor.copy(alpha = 0.22f), radius = verifierPulse + 8f, center = verifierPos)
                    drawCircle(color = verifierColor, radius = nodeRadius + 2f, center = verifierPos)
                    drawCircle(color = Color.White.copy(alpha = 0.92f), radius = 8.5f, center = verifierPos)

                    drawCircle(color = firestoreNodeColor.copy(alpha = 0.20f), radius = nodeRadius + 10f, center = firestorePos)
                    drawCircle(color = firestoreNodeColor, radius = nodeRadius, center = firestorePos)
                    drawCircle(color = Color.White.copy(alpha = 0.9f), radius = 8f, center = firestorePos)

                    drawLine(
                        color = surfaceLineColor.copy(alpha = 0.35f),
                        start = Offset(w * 0.06f, h * 0.84f),
                        end = Offset(w * 0.94f, h * 0.84f),
                        strokeWidth = 1.5f
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Chrome WS ($activeClients)",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = bridgeNodeColor,
                        maxLines = 1
                    )
                    Text(
                        text = "SHA Verifier (#${telemetryState.lastChecksumHex})",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Monospace
                        ),
                        color = if (effectiveOfflineMode) amberColor else cyanColor,
                        maxLines = 1
                    )
                    Text(
                        text = if (effectiveOfflineMode) "Firestore (Paused)" else "Firestore Sync",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = firestoreNodeColor,
                        maxLines = 1
                    )
                }
            }

            val latestEvent = telemetryState.recentPacketEvents.lastOrNull()
            Text(
                text = buildString {
                    append("Verified: ${telemetryState.totalVerifiedPackets} pkts")
                    append(" • Bridge: ${wsStatus.shortLabel}")
                    append(" • Latency: ${maxOf(bridgeState.lastLatencyMs, telemetryState.latestBridgeLatencyMs)}ms")
                    if (latestEvent != null) {
                        append(" • Last: ${latestEvent.packetType}")
                    }
                },
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("settings_packet_flow_status_text")
            )

            if (!lastProbeResultLabel.isNullOrBlank()) {
                Text(
                    text = lastProbeResultLabel!!,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary
                )
            }

            FilledTonalButton(
                onClick = {
                    scope.launch {
                        val elapsedMs = withContext(Dispatchers.IO) {
                            ChromeBridgeSocketManager.runSelfDiagnosticProbe(context)
                        }
                        lastProbeResultLabel = if (elapsedMs >= 0L) {
                            "Verification packet probe passed (${elapsedMs}ms) • Checksum #${BridgeAndSyncTelemetryTracker.telemetryState.value.lastChecksumHex}"
                        } else {
                            "Bridge probe failed — local loopback port unavailable"
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("settings_packet_flow_test_button")
            ) {
                Icon(Icons.Default.Analytics, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.settings_packet_flow_test_button))
            }
        }
    }
}

/**
 * 60-Minute Graphical Diagnostics Dashboard for Settings -> Diagnostics.
 * Provides visual time-series charts and KPI readouts over the rolling 60-minute window for:
 * 1. Chrome Bridge Latency (ms)
 * 2. WebSocket Stability (% uptime & disconnect events)
 * 3. Firestore Sync Performance (latency ms & verified vs queued ops)
 */
@Composable
fun SixtyMinuteBridgeAndFirestoreDiagnosticsCard(
    summaryOverride: SixtyMinuteBridgeDiagnosticsSummary? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val telemetryState by BridgeAndSyncTelemetryTracker.telemetryState.collectAsStateWithLifecycle()
    val summary = summaryOverride ?: telemetryState.sixtyMinuteSummary

    var selectedFocus by remember { mutableStateOf(DiagnosticsMetricFocus.OVERVIEW) }
    var probeFeedback by remember { mutableStateOf<String?>(null) }
    var copyDiagnosticsFeedback by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        if (summaryOverride == null) {
            BridgeAndSyncTelemetryTracker.refreshSummary()
        }
    }

    val cyanColor = Color(0xFF38BDF8)
    val emeraldColor = Color(0xFF10B981)
    val coralColor = Color(0xFFF97316)
    val redColor = Color(0xFFEF4444)
    val violetColor = Color(0xFFA855F7)
    val amberColor = Color(0xFFF59E0B)

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("diagnostics_60m_bridge_dashboard_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.42f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Analytics,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.diagnostics_60m_bridge_dashboard_title),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = stringResource(R.string.diagnostics_60m_bridge_dashboard_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                val copyDiagnosticsCd = stringResource(R.string.diagnostics_60m_copy_cd)
                FilledTonalButton(
                    onClick = {
                        if (summaryOverride == null) {
                            BridgeAndSyncTelemetryTracker.refreshSummary()
                        }
                        val copiedJson = BridgeAndSyncTelemetryTracker.copySixtyMinuteDiagnosticsJsonToClipboard(
                            context = context,
                            summaryOverride = summaryOverride
                        )
                        copyDiagnosticsFeedback = if (copiedJson != null) {
                            "Copied 60m JSON (${copiedJson.length} chars • ${summary.bridgeSampleCount} bridge, ${summary.totalFirestoreOps} sync)"
                        } else {
                            "Unable to access system clipboard"
                        }
                        Toast.makeText(
                            context,
                            if (copiedJson != null) {
                                "60m connection & sync diagnostics JSON copied!"
                            } else {
                                "Unable to copy diagnostics JSON."
                            },
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .semantics { contentDescription = copyDiagnosticsCd }
                        .testTag("diagnostics_60m_copy_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.diagnostics_60m_copy_button),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DiagnosticsMetricFocus.entries.forEach { focus ->
                    FilterChip(
                        selected = selectedFocus == focus,
                        onClick = { selectedFocus = focus },
                        label = { Text(focus.label) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag(focus.tag)
                    )
                }
            }

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val useCompactColumn = maxWidth < 300.dp
                if (useCompactColumn) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DiagnosticsKpiBox(
                            title = "Chrome Bridge",
                            primaryValue = "${summary.avgChromeBridgeLatencyMs} ms",
                            secondaryValue = "P95 ${summary.p95ChromeBridgeLatencyMs}ms • ${summary.bridgeSampleCount} reqs",
                            accentColor = cyanColor,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("diagnostics_60m_bridge_latency_kpi")
                        )
                        DiagnosticsKpiBox(
                            title = "WS Stability",
                            primaryValue = String.format(Locale.US, "%.1f%%", summary.wsStabilityPercent),
                            secondaryValue = "${summary.wsDisconnectCount} disconnects",
                            accentColor = if (summary.wsDisconnectCount > 0) coralColor else emeraldColor,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("diagnostics_60m_ws_stability_kpi")
                        )
                        DiagnosticsKpiBox(
                            title = "Firestore Perf",
                            primaryValue = "${summary.avgFirestoreSyncLatencyMs} ms",
                            secondaryValue = String.format(
                                Locale.US,
                                "%.0f%% ok • %d ops",
                                summary.firestoreSuccessRatePercent,
                                summary.totalFirestoreOps
                            ),
                            accentColor = violetColor,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("diagnostics_60m_firestore_perf_kpi")
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DiagnosticsKpiBox(
                            title = "Chrome Bridge",
                            primaryValue = "${summary.avgChromeBridgeLatencyMs} ms",
                            secondaryValue = "P95 ${summary.p95ChromeBridgeLatencyMs}ms • ${summary.bridgeSampleCount} reqs",
                            accentColor = cyanColor,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("diagnostics_60m_bridge_latency_kpi")
                        )
                        DiagnosticsKpiBox(
                            title = "WS Stability",
                            primaryValue = String.format(Locale.US, "%.1f%%", summary.wsStabilityPercent),
                            secondaryValue = "${summary.wsDisconnectCount} disconnects",
                            accentColor = if (summary.wsDisconnectCount > 0) coralColor else emeraldColor,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("diagnostics_60m_ws_stability_kpi")
                        )
                        DiagnosticsKpiBox(
                            title = "Firestore Perf",
                            primaryValue = "${summary.avgFirestoreSyncLatencyMs} ms",
                            secondaryValue = String.format(
                                Locale.US,
                                "%.0f%% ok • %d ops",
                                summary.firestoreSuccessRatePercent,
                                summary.totalFirestoreOps
                            ),
                            accentColor = violetColor,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("diagnostics_60m_firestore_perf_kpi")
                        )
                    }
                }
            }

            if (selectedFocus == DiagnosticsMetricFocus.OVERVIEW ||
                selectedFocus == DiagnosticsMetricFocus.LATENCY ||
                selectedFocus == DiagnosticsMetricFocus.FIRESTORE
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Latency Trend (Last 60m)",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (selectedFocus != DiagnosticsMetricFocus.FIRESTORE) {
                                    LegendDotLabel(color = cyanColor, label = "Bridge")
                                }
                                if (selectedFocus != DiagnosticsMetricFocus.LATENCY) {
                                    LegendDotLabel(color = violetColor, label = "Firestore")
                                }
                            }
                        }

                        SixtyMinuteLatencyChartCanvas(
                            buckets = summary.buckets,
                            showBridgeSeries = selectedFocus != DiagnosticsMetricFocus.FIRESTORE,
                            showFirestoreSeries = selectedFocus != DiagnosticsMetricFocus.LATENCY,
                            bridgeColor = cyanColor,
                            firestoreColor = violetColor,
                            gridColor = MaterialTheme.colorScheme.outlineVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(116.dp)
                                .testTag("diagnostics_60m_latency_chart_canvas")
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("-60m", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("-30m", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("Now", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            if (selectedFocus == DiagnosticsMetricFocus.OVERVIEW ||
                selectedFocus == DiagnosticsMetricFocus.STABILITY
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "WebSocket Connection Stability (60m)",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                LegendDotLabel(color = emeraldColor, label = "Healthy")
                                LegendDotLabel(color = coralColor, label = "Drop")
                            }
                        }

                        SixtyMinuteWsStabilityCanvas(
                            buckets = summary.buckets,
                            healthyColor = emeraldColor,
                            disconnectColor = coralColor,
                            offlineColor = redColor,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(56.dp)
                                .testTag("diagnostics_60m_ws_stability_chart_canvas")
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Connects: ${summary.wsConnectCount} • Disconnects: ${summary.wsDisconnectCount}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = String.format(Locale.US, "%.1f%% Uptime", summary.wsStabilityPercent),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = if (summary.wsDisconnectCount > 0) coralColor else emeraldColor
                            )
                        }
                    }
                }
            }

            if (selectedFocus == DiagnosticsMetricFocus.OVERVIEW ||
                selectedFocus == DiagnosticsMetricFocus.FIRESTORE
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Firestore Sync Performance & Queue (60m)",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                LegendDotLabel(color = emeraldColor, label = "Synced")
                                LegendDotLabel(color = amberColor, label = "Queued/Err")
                            }
                        }

                        SixtyMinuteFirestoreThroughputCanvas(
                            buckets = summary.buckets,
                            syncedColor = emeraldColor,
                            queuedColor = amberColor,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(64.dp)
                                .testTag("diagnostics_60m_firestore_chart_canvas")
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Total Ops: ${summary.totalFirestoreOps} • Queued Offline: ${summary.offlineQueuedOps}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "P95 ${summary.p95FirestoreSyncLatencyMs}ms",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = violetColor
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            if (!copyDiagnosticsFeedback.isNullOrBlank()) {
                Text(
                    text = copyDiagnosticsFeedback!!,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("diagnostics_60m_copy_status_text")
                )
            }

            if (!probeFeedback.isNullOrBlank()) {
                Text(
                    text = probeFeedback!!,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary
                )
            }

            Button(
                onClick = {
                    scope.launch {
                        val ms = withContext(Dispatchers.IO) {
                            ChromeBridgeSocketManager.runSelfDiagnosticProbe(context)
                        }
                        BridgeAndSyncTelemetryTracker.refreshSummary()
                        probeFeedback = if (ms >= 0L) {
                            "Live probe completed (${ms}ms) • Updated 60m diagnostics graphs"
                        } else {
                            "Bridge probe recorded offline status"
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("diagnostics_60m_run_probe_button")
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.diagnostics_60m_probe_button))
            }
        }
    }
}

@Composable
private fun DiagnosticsKpiBox(
    title: String,
    primaryValue: String,
    secondaryValue: String,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = accentColor.copy(alpha = 0.11f),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f)),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = primaryValue,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                ),
                color = accentColor,
                maxLines = 1
            )
            Text(
                text = secondaryValue,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun LegendDotLabel(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SixtyMinuteLatencyChartCanvas(
    buckets: List<DiagnosticMinuteBucket>,
    showBridgeSeries: Boolean,
    showFirestoreSeries: Boolean,
    bridgeColor: Color,
    firestoreColor: Color,
    gridColor: Color,
    modifier: Modifier = Modifier
) {
    val maxLatency = remember(buckets, showBridgeSeries, showFirestoreSeries) {
        val bridgeMax = if (showBridgeSeries) buckets.maxOfOrNull { it.avgBridgeLatencyMs } ?: 0f else 0f
        val fsMax = if (showFirestoreSeries) buckets.maxOfOrNull { it.avgFirestoreLatencyMs } ?: 0f else 0f
        max(20f, max(bridgeMax, fsMax) * 1.15f)
    }

    Canvas(
        modifier = modifier.semantics {
            contentDescription = "60 minute latency line chart for Chrome Bridge and Firestore sync"
        }
    ) {
        val w = size.width
        val h = size.height
        val padTop = 8f
        val padBottom = 6f
        val chartH = (h - padTop - padBottom).coerceAtLeast(1f)

        listOf(0.25f, 0.50f, 0.75f, 1.0f).forEach { frac ->
            val y = padTop + chartH * (1f - frac)
            drawLine(
                color = gridColor.copy(alpha = 0.30f),
                start = Offset(0f, y),
                end = Offset(w, y),
                strokeWidth = 1f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
            )
        }

        if (buckets.isEmpty()) return@Canvas
        val count = buckets.size
        val stepX = if (count > 1) w / (count - 1).toFloat() else w

        fun drawSeries(values: List<Float>, lineColor: Color) {
            val linePath = Path()
            val areaPath = Path()
            var started = false
            var lastX = 0f
            values.forEachIndexed { idx, value ->
                val x = idx * stepX
                val normalized = (value / maxLatency).coerceIn(0f, 1f)
                val y = padTop + chartH * (1f - normalized)
                if (!started) {
                    linePath.moveTo(x, y)
                    areaPath.moveTo(x, padTop + chartH)
                    areaPath.lineTo(x, y)
                    started = true
                } else {
                    linePath.lineTo(x, y)
                    areaPath.lineTo(x, y)
                }
                lastX = x
                if (value > 0f) {
                    drawCircle(color = lineColor, radius = 2.8f, center = Offset(x, y))
                }
            }
            areaPath.lineTo(lastX, padTop + chartH)
            areaPath.close()

            drawPath(
                path = areaPath,
                brush = Brush.verticalGradient(
                    colors = listOf(lineColor.copy(alpha = 0.25f), Color.Transparent),
                    startY = padTop,
                    endY = padTop + chartH
                )
            )
            drawPath(
                path = linePath,
                color = lineColor,
                style = Stroke(width = 3f, cap = StrokeCap.Round)
            )
        }

        if (showFirestoreSeries) {
            drawSeries(buckets.map { it.avgFirestoreLatencyMs }, firestoreColor)
        }
        if (showBridgeSeries) {
            drawSeries(buckets.map { it.avgBridgeLatencyMs }, bridgeColor)
        }
    }
}

@Composable
private fun SixtyMinuteWsStabilityCanvas(
    buckets: List<DiagnosticMinuteBucket>,
    healthyColor: Color,
    disconnectColor: Color,
    offlineColor: Color,
    modifier: Modifier = Modifier
) {
    Canvas(
        modifier = modifier.semantics {
            contentDescription = "60 minute WebSocket stability bar chart"
        }
    ) {
        if (buckets.isEmpty()) return@Canvas
        val count = buckets.size
        val slotW = size.width / count.toFloat()
        val barW = (slotW * 0.72f).coerceAtLeast(2f)
        val gapX = (slotW - barW) * 0.5f
        val h = size.height

        buckets.forEachIndexed { idx, bucket ->
            val stabilityFrac = (bucket.wsStabilityPercent / 100f).coerceIn(0.08f, 1f)
            val barH = h * stabilityFrac
            val topY = h - barH
            val barColor = when {
                bucket.wsStabilityPercent < 55f -> offlineColor
                bucket.disconnectCount > 0 || bucket.wsStabilityPercent < 99f -> disconnectColor
                else -> healthyColor
            }
            drawRoundRect(
                color = barColor,
                topLeft = Offset(idx * slotW + gapX, topY),
                size = Size(barW, barH),
                cornerRadius = CornerRadius(3f, 3f)
            )
        }
    }
}

@Composable
private fun SixtyMinuteFirestoreThroughputCanvas(
    buckets: List<DiagnosticMinuteBucket>,
    syncedColor: Color,
    queuedColor: Color,
    modifier: Modifier = Modifier
) {
    val maxOps = remember(buckets) {
        max(1, buckets.maxOfOrNull { it.firestoreOpsCount } ?: 1)
    }
    Canvas(
        modifier = modifier.semantics {
            contentDescription = "60 minute Firestore sync throughput and queued operations bar chart"
        }
    ) {
        if (buckets.isEmpty()) return@Canvas
        val count = buckets.size
        val slotW = size.width / count.toFloat()
        val barW = (slotW * 0.72f).coerceAtLeast(2f)
        val gapX = (slotW - barW) * 0.5f
        val h = size.height

        buckets.forEachIndexed { idx, bucket ->
            val totalOps = bucket.firestoreOpsCount
            val x = idx * slotW + gapX
            if (totalOps <= 0) {
                drawRoundRect(
                    color = syncedColor.copy(alpha = 0.14f),
                    topLeft = Offset(x, h - 3f),
                    size = Size(barW, 3f),
                    cornerRadius = CornerRadius(2f, 2f)
                )
            } else {
                val totalH = (totalOps.toFloat() / maxOps.toFloat()).coerceIn(0.15f, 1f) * h
                val syncedFrac = bucket.firestoreSuccessCount.toFloat() / totalOps.toFloat()
                val syncedH = totalH * syncedFrac
                val queuedH = (totalH - syncedH).coerceAtLeast(0f)
                if (syncedH > 0f) {
                    drawRoundRect(
                        color = syncedColor,
                        topLeft = Offset(x, h - syncedH),
                        size = Size(barW, syncedH),
                        cornerRadius = CornerRadius(2.5f, 2.5f)
                    )
                }
                if (queuedH > 0f) {
                    drawRoundRect(
                        color = queuedColor,
                        topLeft = Offset(x, h - totalH),
                        size = Size(barW, queuedH),
                        cornerRadius = CornerRadius(2.5f, 2.5f)
                    )
                }
            }
        }
    }
}
