package com.example.ui.components

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.haptics.HapticLightPreferenceRepository
import com.example.haptics.HapticManager
import com.example.ui.diagnostics.AllDiagnosticLogsAssembler
import com.example.ui.diagnostics.DiagnosticBundleFormat
import com.example.voice.AudioStateMediator
import com.example.voice.WakeWordLogEntry
import com.example.voice.WakeWordRoutingEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Unified Copy / Share / Save-As card exporting ALL diagnostic logs in selectable TXT, MD, or JSON format.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AllDiagnosticLogsExportCard(
    wakeWordLogs: List<WakeWordLogEntry> = emptyList(),
    onBuildSessionReport: (() -> String)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedFormat by rememberSaveable { mutableStateOf(DiagnosticBundleFormat.MD) }
    var pendingSaveBundleText by remember { mutableStateOf("") }
    var statusNotice by remember { mutableStateOf<String?>(null) }

    val saveDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
        if (uri != null) {
            val payload = pendingSaveBundleText
            scope.launch(Dispatchers.IO) {
                val ok = AllDiagnosticLogsAssembler.writeAllLogsToUri(context, uri, payload)
                withContext(Dispatchers.Main) {
                    val msg = if (ok) {
                        "Saved unified ${selectedFormat.label} diagnostic bundle (${payload.length} chars)"
                    } else {
                        "Could not write diagnostic bundle to selected location"
                    }
                    statusNotice = msg
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("all_diagnostic_logs_export_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.30f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Unified All-Diagnostic-Logs Bundle (TXT / MD / JSON)",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
            )
            Text(
                text = "Combines SpeechRecognizer mutex traces, AudioFocus telemetry, wake-word routing, haptic waveforms & micro-stutters, battery throttling, and ZIP import streams in one export.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                DiagnosticBundleFormat.entries.forEach { fmt ->
                    FilterChip(
                        selected = selectedFormat == fmt,
                        onClick = { selectedFormat = fmt },
                        label = { Text("${fmt.label} (.${fmt.extension})") },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("diag_format_chip_${fmt.name}")
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        scope.launch(Dispatchers.Default) {
                            val extra = runCatching { onBuildSessionReport?.invoke() }.getOrNull()
                            val bundle = AllDiagnosticLogsAssembler.assembleAllLogsBundle(
                                context = context,
                                format = selectedFormat,
                                wakeWordLogs = wakeWordLogs,
                                extraGeneralReportText = extra
                            )
                            withContext(Dispatchers.Main) {
                                AllDiagnosticLogsAssembler.copyAllLogsToClipboard(context, bundle)
                                val msg = "Copied all diagnostic logs (${selectedFormat.label}, ${bundle.length} chars)"
                                statusNotice = msg
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("diag_copy_all_btn")
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Copy All")
                }

                FilledTonalButton(
                    onClick = {
                        scope.launch(Dispatchers.Default) {
                            val extra = runCatching { onBuildSessionReport?.invoke() }.getOrNull()
                            val bundle = AllDiagnosticLogsAssembler.assembleAllLogsBundle(
                                context = context,
                                format = selectedFormat,
                                wakeWordLogs = wakeWordLogs,
                                extraGeneralReportText = extra
                            )
                            withContext(Dispatchers.Main) {
                                pendingSaveBundleText = bundle
                                saveDocumentLauncher.launch(
                                    AllDiagnosticLogsAssembler.buildSuggestedFileName(selectedFormat)
                                )
                            }
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("diag_save_as_btn")
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Save As")
                }

                OutlinedButton(
                    onClick = {
                        scope.launch(Dispatchers.Default) {
                            val extra = runCatching { onBuildSessionReport?.invoke() }.getOrNull()
                            val bundle = AllDiagnosticLogsAssembler.assembleAllLogsBundle(
                                context = context,
                                format = selectedFormat,
                                wakeWordLogs = wakeWordLogs,
                                extraGeneralReportText = extra
                            )
                            withContext(Dispatchers.Main) {
                                AllDiagnosticLogsAssembler.shareAllLogsBundle(context, selectedFormat, bundle)
                                statusNotice = "Opened share sheet (${selectedFormat.label})"
                            }
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("diag_share_all_btn")
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Share")
                }
            }

            if (!statusNotice.isNullOrBlank()) {
                Text(
                    text = statusNotice!!,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("diag_all_logs_status_text")
                )
            }
        }
    }
}

/**
 * Real-time visualization of haptic trigger waveforms overlaid with initiation timestamps,
 * micro-stutter detection, audio state-machine durations, and toggleable In-App HUD overlay.
 */
@Composable
fun HapticWaveformAndTimelineCard(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val config by HapticLightPreferenceRepository.configState.collectAsState()
    val liveMagnitude by HapticManager.liveHapticMagnitude.collectAsState()
    val timeline by HapticManager.recentStateTimeline.collectAsState()
    val waveforms by HapticManager.recentTriggerWaveforms.collectAsState()
    val latestWaveform = waveforms.firstOrNull()
    val sdf = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("haptic_waveform_and_timeline_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.4f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.GraphicEq,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column {
                        Text(
                            text = "Haptic Trigger Waveform & Micro-Stutter Scope",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Toggle floating in-app HUD overlay for live wake & haptic drops",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Switch(
                    checked = config.diagnosticHudOverlayEnabled,
                    onCheckedChange = { enabled ->
                        HapticLightPreferenceRepository.setDiagnosticHudOverlayEnabled(context, enabled)
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("diag_hud_overlay_switch")
                )
            }

            // Live Vibration Magnitude Meter
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Live Motor Magnitude:",
                    style = MaterialTheme.typography.labelSmall
                )
                LinearProgressIndicator(
                    progress = { liveMagnitude.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .weight(1f)
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
                Text(
                    text = "${(liveMagnitude * 100f).roundToInt()}%",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary
                )
            }

            // Trigger Waveform + Initiation Timestamp Overlay Canvas
            val waveColor = MaterialTheme.colorScheme.primary
            val markerColor = if (latestWaveform?.microStutterDetected == true || latestWaveform?.signalDropped == true) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.tertiary
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(96.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(10.dp)
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(76.dp)
                        .testTag("haptic_trigger_waveform_canvas")
                ) {
                    val samples = latestWaveform?.waveformEnvelope?.takeIf { it.isNotEmpty() }
                        ?: listOf(0.08f, 0.12f, 0.22f, 0.58f, 0.82f, 0.64f, 0.30f, 0.14f)
                    val path = Path()
                    val midY = size.height * 0.5f
                    val stepX = size.width / (samples.size - 1).coerceAtLeast(1)
                    samples.forEachIndexed { idx, amp ->
                        val x = idx * stepX
                        val y = midY - (amp.coerceIn(0f, 1f) * midY * 0.85f)
                        if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    drawPath(
                        path = path,
                        color = waveColor,
                        style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
                    )
                    // Haptic initiation vertical marker
                    val markerX = size.width * 0.62f
                    drawLine(
                        color = markerColor,
                        start = Offset(markerX, 0f),
                        end = Offset(markerX, size.height),
                        strokeWidth = 2.dp.toPx()
                    )
                }

                if (latestWaveform != null) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "${latestWaveform.triggerLabel} • @${sdf.format(Date(latestWaveform.hapticInitiatedTimestampMs))} (${latestWaveform.hapticDurationMs}ms)",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (latestWaveform.microStutterDetected || latestWaveform.signalDropped) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.Warning,
                                    contentDescription = "Micro-stutter or dropped haptic signal",
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(3.dp))
                                Text(
                                    text = if (latestWaveform.signalDropped) "DROPPED" else "STUTTER",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                } else {
                    Text(
                        text = "Trigger a wake word or tap Preview to capture live audio+haptic alignment waveform",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }
            }

            // Recent State-Machine Relative Duration Timeline
            if (timeline.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                Text(
                    text = "Recent Haptic Events vs Audio State Machine",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                )
                timeline.take(4).forEach { sample ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "[${sample.stateMachinePhase}] ${sample.eventType}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = if (sample.hardwareDelivered) {
                                "${sample.durationMs}ms (Δ${sample.actualMicroStutterDeltaMs}ms)"
                            } else {
                                "Suppressed (${sample.droppedSignalReason ?: "off"})"
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = if (sample.hardwareDelivered) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.error
                            }
                        )
                    }
                }
            }
        }
    }
}

/**
 * Displays the last 10 detected voice commands and their routed target chat destinations.
 */
@Composable
fun LastTenVoiceCommandsSummaryCard(
    modifier: Modifier = Modifier
) {
    val history by WakeWordRoutingEngine.voiceInteractionHistory.collectAsState()
    val lastTen = remember(history) { history.take(10) }
    val sdf = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("last_ten_voice_commands_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.History,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column {
                    Text(
                        text = "Last 10 Detected Voice Commands & Chat Routes",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "${lastTen.size} / 10 recent wake-word & keyword-to-chat activations",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (lastTen.isEmpty()) {
                Text(
                    text = "No voice commands detected in this session yet. Speak any configured wake phrase to route directly to its linked chat.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                lastTen.forEachIndexed { idx, entry ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${idx + 1}. \"${entry.rawTranscript.ifBlank { entry.detectedWakePhrase }}\"",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${sdf.format(Date(entry.timestampEpochMs))} • ${(entry.confidenceScore * 100f).roundToInt()}% conf → ${entry.targetChatTitle ?: entry.routingDetail}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Computes viewport-safe pixel offsets for the draggable [InAppHapticAudioDiagnosticHud] across
 * Samsung Galaxy Note 20 5G (`412×915dp` compact) and Lenovo IdeaTab Gen 2 (`800×1280dp` wide).
 */
fun computeClampedHapticHudOffsetPx(
    normX: Float,
    normY: Float,
    containerWidthPx: Int,
    containerHeightPx: Int,
    hudWidthPx: Int,
    hudHeightPx: Int,
    safeMarginHorizontalPx: Int = 16,
    safeMarginTopPx: Int = 24,
    safeMarginBottomPx: Int = 24
): androidx.compose.ui.unit.IntOffset {
    val safeNormX = if (normX.isFinite()) normX.coerceIn(0f, 1f) else 0.50f
    val safeNormY = if (normY.isFinite()) normY.coerceIn(0f, 1f) else 0.08f
    val minX = safeMarginHorizontalPx.coerceAtLeast(0)
    val maxX = (containerWidthPx - hudWidthPx - safeMarginHorizontalPx).coerceAtLeast(minX)
    val minY = safeMarginTopPx.coerceAtLeast(0)
    val maxY = (containerHeightPx - hudHeightPx - safeMarginBottomPx).coerceAtLeast(minY)
    val resolvedX = (minX + (maxX - minX) * safeNormX).roundToInt().coerceIn(minX, maxX)
    val resolvedY = (minY + (maxY - minY) * safeNormY).roundToInt().coerceIn(minY, maxY)
    return androidx.compose.ui.unit.IntOffset(resolvedX, resolvedY)
}

/**
 * Persistent, toggleable, draggable, collapsible in-app HUD overlay visualizing:
 * 1. Real-time Haptic Intensity (`0–100%`)
 * 2. Real-time Audio Recognition Confidence (`0–100%` vs active wake threshold)
 * 3. Inline 'Debug Mode' toggle displaying raw sensor timestamps (`elapsedRealtimeNanos` & `ms`)
 *    and synchronization skew (`Δ ms`) between audio capture and haptic actuation.
 */
@Deprecated("Retired from live floating HUD overlay in Phase A; retained for legacy test compatibility.")
@Composable
fun InAppHapticAudioDiagnosticHud(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val config by HapticLightPreferenceRepository.configState.collectAsState()
    if (!config.diagnosticHudOverlayEnabled) return

    val liveMagnitude by HapticManager.liveHapticMagnitude.collectAsState()
    val timeline by HapticManager.recentStateTimeline.collectAsState()
    val spotterTelemetry by com.example.voice.LocalKeywordSpotterEngine.telemetryState.collectAsState()
    val micOwner by AudioStateMediator.micOwner.collectAsState()
    val voiceSessionState by AudioStateMediator.voiceSessionState.collectAsState()
    val hwEffects by AudioStateMediator.hardwareEffectsStatus.collectAsState()

    val swDp = context.resources?.configuration?.smallestScreenWidthDp ?: 412
    val hwTarget = remember(swDp) {
        com.example.profile.HardwareTargetKey.detectFromBuild(smallestScreenWidthDp = swDp)
    }
    val effectiveOffsetMs = config.resolveEffectiveWakeOffsetMs(hwTarget.name)
    val latestSample = timeline.firstOrNull()
    val audioConfidence = (
        if (spotterTelemetry.combinedSpotterConfidence > 0.001f) {
            spotterTelemetry.combinedSpotterConfidence
        } else {
            latestSample?.confidenceScore ?: 0f
        }
    ).coerceIn(0f, 1f)
    val audioThreshold = spotterTelemetry.sensitivityThreshold.coerceIn(0.40f, 0.99f)
    val isAudioAboveThreshold = spotterTelemetry.isAboveThreshold || (audioConfidence >= audioThreshold)
    val hapticPercent = (liveMagnitude.coerceIn(0f, 1f) * 100f).roundToInt()
    val confidencePercent = (audioConfidence * 100f).roundToInt()
    val thresholdPercent = (audioThreshold * 100f).roundToInt()

    var dragNormX by remember(config.hudNormX) { mutableStateOf(config.hudNormX) }
    var dragNormY by remember(config.hudNormY) { mutableStateOf(config.hudNormY) }
    var measuredHudSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize(320, 140)) }
    val density = androidx.compose.ui.platform.LocalDensity.current

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
    ) {
        val containerWidthPx = with(density) { maxWidth.roundToPx() }.coerceAtLeast(320)
        val containerHeightPx = with(density) {
            if (maxHeight != androidx.compose.ui.unit.Dp.Unspecified && maxHeight.value.isFinite() && maxHeight.value > 180f) {
                maxHeight.roundToPx()
            } else {
                760.dp.roundToPx()
            }
        }
        val marginHPx = with(density) { 12.dp.roundToPx() }
        val marginTopPx = with(density) { 8.dp.roundToPx() }
        val marginBottomPx = with(density) { 16.dp.roundToPx() }

        val hudOffset = computeClampedHapticHudOffsetPx(
            normX = dragNormX,
            normY = dragNormY,
            containerWidthPx = containerWidthPx,
            containerHeightPx = containerHeightPx,
            hudWidthPx = measuredHudSize.width.coerceAtLeast(180),
            hudHeightPx = measuredHudSize.height.coerceAtLeast(56),
            safeMarginHorizontalPx = marginHPx,
            safeMarginTopPx = marginTopPx,
            safeMarginBottomPx = marginBottomPx
        )

        Surface(
            modifier = Modifier
                .offset { hudOffset }
                .widthIn(min = 240.dp, max = if (swDp >= 600) 440.dp else 388.dp)
                .onSizeChanged { measuredHudSize = it }
                .testTag("in_app_haptic_audio_hud_overlay"),
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.94f),
            border = BorderStroke(
                width = 1.dp,
                color = if (spotterTelemetry.isAboveThreshold) {
                    MaterialTheme.colorScheme.inversePrimary
                } else {
                    MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.24f)
                }
            ),
            tonalElevation = 8.dp,
            shadowElevation = 6.dp
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Header Row: Drag Handle + Compact Pill Summary + Collapse/Expand + Close
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .hudDragAndResetGestures(
                                containerWidthPx = containerWidthPx,
                                containerHeightPx = containerHeightPx,
                                onDragFractionDelta = { dxNorm, dyNorm ->
                                    dragNormX = (dragNormX + dxNorm).coerceIn(0f, 1f)
                                    dragNormY = (dragNormY + dyNorm).coerceIn(0f, 1f)
                                },
                                onDragEndPersist = {
                                    HapticLightPreferenceRepository.setHudNormalizedPosition(
                                        context = context,
                                        normX = dragNormX,
                                        normY = dragNormY
                                    )
                                },
                                onDoubleTapReset = {
                                    dragNormX = com.example.haptics.HapticLightConfig.DEFAULT_HUD_NORM_X
                                    dragNormY = com.example.haptics.HapticLightConfig.DEFAULT_HUD_NORM_Y
                                    HapticLightPreferenceRepository.resetHudNormalizedPosition(context)
                                }
                            )
                            .testTag("haptic_hud_drag_handle"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(
                                    if (liveMagnitude > 0.05f || spotterTelemetry.isAboveThreshold) {
                                        MaterialTheme.colorScheme.inversePrimary
                                    } else {
                                        MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.55f)
                                    }
                                )
                        )
                        Icon(
                            imageVector = Icons.Default.Vibration,
                            contentDescription = androidx.compose.ui.res.stringResource(com.example.R.string.haptic_hud_drag_cd),
                            tint = MaterialTheme.colorScheme.inverseOnSurface,
                            modifier = Modifier.size(15.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Haptic $hapticPercent% • Conf $confidencePercent%",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = MaterialTheme.colorScheme.inverseOnSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "FSM=${voiceSessionState.name} • Mic=${micOwner.name} • AEC=${if (hwEffects.aecActive) "ON" else "OFF"} • NS=${if (hwEffects.nsActive) "ON" else "OFF"} • Offset=${effectiveOffsetMs}ms",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.76f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    IconButton(
                        onClick = {
                            HapticLightPreferenceRepository.setHudExpanded(context, !config.hudExpanded)
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("haptic_hud_expand_toggle_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.GraphicEq,
                            contentDescription = if (config.hudExpanded) {
                                androidx.compose.ui.res.stringResource(com.example.R.string.haptic_hud_collapse_cd)
                            } else {
                                androidx.compose.ui.res.stringResource(com.example.R.string.haptic_hud_expand_cd)
                            },
                            tint = if (config.hudExpanded) {
                                MaterialTheme.colorScheme.inversePrimary
                            } else {
                                MaterialTheme.colorScheme.inverseOnSurface
                            },
                            modifier = Modifier.size(17.dp)
                        )
                    }

                    IconButton(
                        onClick = {
                            HapticLightPreferenceRepository.setDiagnosticHudOverlayEnabled(context, false)
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("in_app_haptic_hud_close_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = androidx.compose.ui.res.stringResource(com.example.R.string.haptic_hud_close_cd),
                            tint = MaterialTheme.colorScheme.inverseOnSurface,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                if (config.hudExpanded) {
                    // 1. Real-Time Haptic Intensity Meter
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Haptic Intensity",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.88f)
                            )
                            Text(
                                text = "$hapticPercent%",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = MaterialTheme.colorScheme.inversePrimary,
                                modifier = Modifier.testTag("haptic_hud_intensity_value")
                            )
                        }
                        LinearProgressIndicator(
                            progress = { liveMagnitude.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .testTag("haptic_hud_intensity_bar"),
                            color = MaterialTheme.colorScheme.inversePrimary,
                            trackColor = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.22f)
                        )
                    }

                    // 2. Real-Time Audio Recognition Confidence Meter
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Audio Confidence (thr $thresholdPercent%)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.88f)
                            )
                            Text(
                                text = "$confidencePercent%",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = if (spotterTelemetry.isAboveThreshold) {
                                    MaterialTheme.colorScheme.inversePrimary
                                } else {
                                    MaterialTheme.colorScheme.inverseOnSurface
                                },
                                modifier = Modifier.testTag("haptic_hud_audio_confidence_value")
                            )
                        }
                        LinearProgressIndicator(
                            progress = { audioConfidence },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .testTag("haptic_hud_audio_confidence_bar"),
                            color = if (spotterTelemetry.isAboveThreshold) {
                                MaterialTheme.colorScheme.inversePrimary
                            } else {
                                MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.75f)
                            },
                            trackColor = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.22f)
                        )
                    }

                    // 3. Inline Debug Mode Toggle
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = androidx.compose.ui.res.stringResource(com.example.R.string.haptic_hud_debug_mode_label),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.inverseOnSurface,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = config.hudDebugModeEnabled,
                            onCheckedChange = { enabled ->
                                HapticLightPreferenceRepository.setHudDebugModeEnabled(context, enabled)
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("haptic_hud_debug_mode_switch")
                        )
                    }

                    // 4. Raw Sensor Timestamps & Sync Skew Debug Panel
                    if (config.hudDebugModeEnabled) {
                        val audioNanos = latestSample?.audioSensorElapsedNanos?.takeIf { it > 0L }
                            ?: spotterTelemetry.sensorTimestampElapsedNanos
                        val hapticNanos = latestSample?.hapticSensorElapsedNanos ?: 0L
                        val audioEpochMs = latestSample?.audioTriggerAtMs ?: spotterTelemetry.timestampEpochMs
                        val hapticEpochMs = latestSample?.hapticInitiatedAtMs ?: 0L
                        val syncSkewMs = latestSample?.sensorSyncSkewMs ?: 0.0
                        val skewFormatted = String.format(Locale.US, "%+.2f ms", syncSkewMs)
                        val isHighSkew = kotlin.math.abs(syncSkewMs) > 45.0

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.14f))
                                .padding(8.dp)
                                .testTag("haptic_hud_raw_timestamps_panel"),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = "AUDIO_NS:  $audioNanos ns (@${audioEpochMs}ms)",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.inverseOnSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("haptic_hud_audio_sensor_ts_text")
                            )
                            Text(
                                text = "HAPTIC_NS: $hapticNanos ns (@${hapticEpochMs}ms)",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.inverseOnSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("haptic_hud_motor_sensor_ts_text")
                            )
                            Text(
                                text = "SYNC_SKEW: $skewFormatted (Offset ${effectiveOffsetMs}ms • ${hwTarget.name})",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = if (isHighSkew) {
                                    MaterialTheme.colorScheme.errorContainer
                                } else {
                                    MaterialTheme.colorScheme.inversePrimary
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("haptic_hud_sync_skew_text")
                            )
                        }
                    }

                    val recent = timeline.take(2)
                    if (recent.isEmpty()) {
                        Text(
                            text = "Listening for wake triggers & haptic dispatches...",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.8f)
                        )
                    } else {
                        recent.forEach { ev ->
                            val statusTag = if (ev.hardwareDelivered) {
                                "OK ${ev.durationMs}ms Δ${ev.actualMicroStutterDeltaMs}ms"
                            } else {
                                "DROP(${ev.droppedSignalReason ?: "muted"})"
                            }
                            Text(
                                text = "• ${ev.eventType} [${ev.stateMachinePhase}] → $statusTag",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.inverseOnSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun Modifier.hudDragAndResetGestures(
    containerWidthPx: Int,
    containerHeightPx: Int,
    onDragFractionDelta: (Float, Float) -> Unit,
    onDragEndPersist: () -> Unit,
    onDoubleTapReset: () -> Unit
): Modifier = pointerInput(containerWidthPx, containerHeightPx) {
    detectTapGestures(
        onDoubleTap = { onDoubleTapReset() }
    )
}.pointerInput(containerWidthPx, containerHeightPx) {
    detectDragGestures(
        onDragEnd = { onDragEndPersist() },
        onDragCancel = { onDragEndPersist() },
        onDrag = { change, dragAmount ->
            change.consume()
            val dxNorm = dragAmount.x / containerWidthPx.coerceAtLeast(1).toFloat()
            val dyNorm = dragAmount.y / containerHeightPx.coerceAtLeast(1).toFloat()
            onDragFractionDelta(dxNorm, dyNorm)
        }
    )
}

