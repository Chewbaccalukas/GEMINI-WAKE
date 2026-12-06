package com.example.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.voice.AudioStateMediator

/**
 * Collapsible S-Pen Quick Actions Dock Bar tailored for the Samsung Galaxy Note 20 5G (`SM-N981U`, `412 × 915 dp`).
 *
 * Guardrails enforced:
 * 1. Respects [cleanMainScreenModeEnabled] (auto-hides when Clean Main Screen Mode is active unless [forceVisibleInCleanMode] is true).
 * 2. Applies [imePadding] when [applyImePadding] is true and enforces horizontal edge-rail clearance (`start/end = 36.dp` when
 *    [clearEdgeRailAndFloatingInput] is true) so the collapsed pill and expanded bar never collide with `UnifiedDockableEdgeRail`
 *    or `FloatingMovableChatInput`.
 * 3. Uses [horizontalScroll] when expanded so all 4 S-Pen actions + collapse control maintain `>= 48.dp` touch targets on a
 *    `412dp` portrait viewport without clipping or vertical wrapping.
 */
@Composable
fun CollapsibleSPenQuickActionsDockBar(
    enabled: Boolean,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onStylusDictate: () -> Unit,
    onClipToNexus: () -> Unit,
    onStylusBargeIn: () -> Unit,
    onInsertQuickStamp: () -> Unit,
    cleanMainScreenModeEnabled: Boolean = false,
    forceVisibleInCleanMode: Boolean = false,
    isFloatingComposerActive: Boolean = false,
    clearEdgeRailAndFloatingInput: Boolean = true,
    applyImePadding: Boolean = false,
    tagPrefix: String = "chat",
    modifier: Modifier = Modifier
) {
    if (!enabled) return
    if (cleanMainScreenModeEnabled && !forceVisibleInCleanMode) return

    val horizontalClearance = if (clearEdgeRailAndFloatingInput) 36.dp else 8.dp
    val bottomClearance = if (isFloatingComposerActive) 8.dp else 2.dp
    val rootModifier = modifier
        .fillMaxWidth()
        .then(if (applyImePadding) Modifier.imePadding() else Modifier)
        .padding(
            start = horizontalClearance,
            end = horizontalClearance,
            top = 2.dp,
            bottom = bottomClearance
        )
        .testTag("${tagPrefix}_spen_quick_actions_dock_container")

    AnimatedContent(
        targetState = expanded,
        transitionSpec = {
            fadeIn(animationSpec = spring()) togetherWith fadeOut(animationSpec = spring())
        },
        label = "spen_dock_bar_transition",
        modifier = rootModifier
    ) { isExpanded ->
        if (!isExpanded) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Start,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    onClick = { onExpandedChange(true) },
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 132.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("spen_quick_actions_collapsed_pill")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = "Expand S-Pen Quick Actions Dock",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "S-Pen Actions",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1
                        )
                        Icon(
                            imageVector = Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        } else {
            val scrollState = rememberScrollState()
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("spen_quick_actions_expanded_bar")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(scrollState)
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                        .testTag("spen_quick_actions_scroll_row"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalButton(
                        onClick = onStylusDictate,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 116.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("spen_action_stylus_dictate_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Mic,
                            contentDescription = "Stylus Dictate",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Stylus Dictate",
                            maxLines = 1,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                        )
                    }

                    FilledTonalButton(
                        onClick = onClipToNexus,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 116.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("spen_action_clip_to_nexus_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentPaste,
                            contentDescription = "Clip to Nexus Workspace",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Clip to Nexus",
                            maxLines = 1,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                        )
                    }

                    OutlinedButton(
                        onClick = onStylusBargeIn,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 116.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("spen_action_stylus_barge_in_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.RecordVoiceOver,
                            contentDescription = "Stylus Barge-In",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Barge-In",
                            maxLines = 1,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                        )
                    }

                    OutlinedButton(
                        onClick = onInsertQuickStamp,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 116.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("spen_action_quick_stamp_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Schedule,
                            contentDescription = "Insert S-Pen Timestamp Note",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Quick Stamp",
                            maxLines = 1,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                        )
                    }

                    IconButton(
                        onClick = { onExpandedChange(false) },
                        modifier = Modifier
                            .size(48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("spen_quick_actions_collapse_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.ExpandLess,
                            contentDescription = "Collapse S-Pen Quick Actions Dock",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

/**
 * Ultra-slim Far-Field Desk-Stand Ambient Radar status strip (`38.dp` height) docked neatly
 * across the top of the chat viewport on tablets and landscape consoles (e.g. Lenovo IdeaTab Gen 2).
 *
 * Compactly displays:
 * - Animated mini radar status dot/pulse
 * - Active route & acoustic slot summary (e.g., `"BUILTIN • AUTO_QUIET"`)
 * - Compact live RMS dB readout
 * - Compact text buttons to Pause/Resume the radar and trigger Barge-In without obstructing chat.
 */
@Composable
fun DeskStandAmbientRadarDock(
    visible: Boolean,
    isHandsFreeRadarActive: Boolean,
    isEngineListening: Boolean,
    audioRmsDb: Float,
    activeAcousticSlot: String,
    activeWakePhrase: String,
    onToggleRadar: () -> Unit,
    onInstantBargeIn: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!visible) return

    val routeHapticState by AudioStateMediator.audioRouteHapticState.collectAsState()
    val clampedRms = if (audioRmsDb.isFinite()) audioRmsDb.coerceIn(-65f, 0f) else -60f
    val radarDotColor = when {
        isHandsFreeRadarActive && isEngineListening -> Color(0xFF10B981)
        isHandsFreeRadarActive -> Color(0xFFF59E0B)
        else -> MaterialTheme.colorScheme.outline
    }

    val shortRouteLabel = when (routeHapticState.activeRouteKind) {
        com.example.voice.AudioRouteHapticKind.BUILTIN_MIC -> "BUILTIN"
        com.example.voice.AudioRouteHapticKind.WIRED_HEADSET -> "WIRED"
        com.example.voice.AudioRouteHapticKind.USB_AUDIO -> "USB"
        com.example.voice.AudioRouteHapticKind.BLUETOOTH_AUDIO -> "BLUETOOTH"
    }
    val slotLabel = activeAcousticSlot.ifBlank { "AUTO_QUIET" }
    val routeSummaryText = "$shortRouteLabel • $slotLabel"

    val rmsNormalized = ((clampedRms + 65f) / 65f).coerceIn(0f, 1f)
    val pulseTargetAlpha = when {
        !isHandsFreeRadarActive -> 0f
        isEngineListening -> 0.22f + (rmsNormalized * 0.28f)
        else -> 0.16f
    }
    val pulseAlpha by animateFloatAsState(
        targetValue = pulseTargetAlpha,
        animationSpec = androidx.compose.animation.core.tween(durationMillis = 220),
        label = "desk_stand_radar_pulse_alpha"
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
                .testTag("desk_stand_ambient_radar_dock"),
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
            border = BorderStroke(1.dp, radarDotColor.copy(alpha = 0.45f)),
            tonalElevation = 1.dp
        ) {
            Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Mini radar status dot with subtle live pulse halo
            Box(
                modifier = Modifier
                    .size(16.dp)
                    .testTag("desk_stand_radar_pulse_dot"),
                contentAlignment = Alignment.Center
            ) {
                if (isHandsFreeRadarActive) {
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(radarDotColor.copy(alpha = pulseAlpha))
                    )
                }
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(radarDotColor)
                )
            }

            // Active route + acoustic slot summary (e.g., "BUILTIN • AUTO_QUIET")
            Text(
                text = routeSummaryText,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .testTag("desk_stand_wake_and_route_text")
            )

            // Compact acoustic slot & RMS dB readout badges
            Text(
                text = String.format(java.util.Locale.US, "%.0fdB", clampedRms),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                    fontSize = 11.sp
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.testTag("desk_stand_rms_db_badge")
            )

            // Compact text button to toggle/pause the radar
            androidx.compose.material3.TextButton(
                onClick = onToggleRadar,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier
                    .height(32.dp)
                    .defaultMinSize(minWidth = 48.dp, minHeight = 32.dp)
                    .testTag("desk_stand_toggle_radar_button")
            ) {
                Text(
                    text = if (isHandsFreeRadarActive) "Pause" else "Resume",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    ),
                    color = if (isHandsFreeRadarActive) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1
                )
            }

            // Compact 1-tap Barge-In text action
            androidx.compose.material3.TextButton(
                onClick = onInstantBargeIn,
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                modifier = Modifier
                    .height(32.dp)
                    .defaultMinSize(minWidth = 48.dp, minHeight = 32.dp)
                    .testTag("desk_stand_instant_barge_in_button")
            ) {
                Text(
                    text = "Barge-In",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 11.sp
                    ),
                    color = MaterialTheme.colorScheme.secondary,
                    maxLines = 1
                )
            }
        }
    }
    }
}
