package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Flare
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.util.CriticalDazzleAlertState
import com.example.util.NotificationDeliveryMode

/**
 * High-contrast AMOLED Screen Edge Dazzle border overlay for the Samsung Galaxy Note 20 5G (`SM-N981U`).
 *
 * Illuminates the perimeter of the viewport in all notification modes (`Audible`, `Vibration`, `Silent`)
 * when a critical task, alarm, or variable goal threshold triggers, while keeping the center of the
 * screen non-blocking and presenting a `>= 48.dp` accessible tap-to-dismiss pill at the top.
 */
@Composable
fun CriticalScreenEdgeDazzleOverlay(
    alertState: CriticalDazzleAlertState?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (alertState == null) return

    val infiniteTransition = rememberInfiniteTransition(label = "critical_amoled_dazzle")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.58f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 650, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "dazzle_pulse_alpha"
    )
    val sweepProgress by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "dazzle_sweep_progress"
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("critical_screen_edge_dazzle_overlay")
            .semantics {
                contentDescription = "Critical screen edge dazzle alert: ${alertState.title}"
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) return@Canvas

            val outerStroke = 8.dp.toPx()
            val innerGlowStroke = 18.dp.toPx()
            val cornerRadiusPx = 28.dp.toPx()

            val neonCyan = Color(0xFF00F0FF).copy(alpha = pulseAlpha)
            val neonMagenta = Color(0xFFFF2E93).copy(alpha = pulseAlpha)
            val neonAmber = Color(0xFFFFB800).copy(alpha = pulseAlpha)

            val dynamicSweepCenter = Offset(
                x = w * sweepProgress,
                y = h * (1f - sweepProgress)
            )
            val borderBrush = Brush.linearGradient(
                colors = listOf(neonCyan, neonMagenta, neonAmber, neonCyan),
                start = Offset(0f, 0f),
                end = Offset(
                    x = (dynamicSweepCenter.x + w * 0.35f).coerceAtLeast(1f),
                    y = (dynamicSweepCenter.y + h * 0.35f).coerceAtLeast(1f)
                )
            )

            // Soft inner AMOLED halo
            drawRoundRect(
                brush = Brush.linearGradient(
                    colors = listOf(
                        neonCyan.copy(alpha = pulseAlpha * 0.28f),
                        neonMagenta.copy(alpha = pulseAlpha * 0.28f),
                        neonAmber.copy(alpha = pulseAlpha * 0.28f)
                    )
                ),
                topLeft = Offset(innerGlowStroke / 2f, innerGlowStroke / 2f),
                size = Size(
                    (w - innerGlowStroke).coerceAtLeast(1f),
                    (h - innerGlowStroke).coerceAtLeast(1f)
                ),
                cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx),
                style = Stroke(width = innerGlowStroke)
            )

            // Crisp high-contrast perimeter dazzle border
            drawRoundRect(
                brush = borderBrush,
                topLeft = Offset(outerStroke / 2f, outerStroke / 2f),
                size = Size(
                    (w - outerStroke).coerceAtLeast(1f),
                    (h - outerStroke).coerceAtLeast(1f)
                ),
                cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx),
                style = Stroke(width = outerStroke)
            )
        }

        // Accessible >= 48.dp Tap-to-Dismiss Pill at top center
        Surface(
            onClick = onDismiss,
            shape = RoundedCornerShape(999.dp),
            color = Color(0xFF0B101B).copy(alpha = 0.96f),
            contentColor = Color.White,
            border = BorderStroke(1.5.dp, Color(0xFF00F0FF)),
            shadowElevation = 12.dp,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 12.dp, start = 16.dp, end = 16.dp)
                .widthIn(max = 396.dp)
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .minimumInteractiveComponentSize()
                .testTag("critical_dazzle_dismiss_pill")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Flare,
                    contentDescription = null,
                    tint = Color(0xFF00F0FF),
                    modifier = Modifier.size(20.dp)
                )
                Column(modifier = Modifier.weight(1f, fill = false)) {
                    Text(
                        text = alertState.title,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("critical_dazzle_title_text")
                    )
                    Text(
                        text = "${alertState.subtitle} • Tap to dismiss",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFBAE6FD),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.critical_dazzle_dismiss_label),
                    tint = Color(0xFFFCA5A5),
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

/**
 * Settings card toggling Notification Delivery Mode (`Audible`, `Vibration`, `Silent`) and
 * previewing the Critical Screen Edge Dazzle AMOLED alert.
 */
@Composable
fun NotificationModeAndDazzleSettingsCard(
    selectedMode: NotificationDeliveryMode,
    onSelectMode: (NotificationDeliveryMode) -> Unit,
    onTriggerTestDazzle: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("settings_notification_mode_and_dazzle_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = when (selectedMode) {
                        NotificationDeliveryMode.AUDIBLE -> Icons.Default.NotificationsActive
                        NotificationDeliveryMode.VIBRATION -> Icons.Default.Vibration
                        NotificationDeliveryMode.SILENT -> Icons.Default.NotificationsOff
                    },
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_notif_dazzle_title),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = stringResource(R.string.settings_notif_dazzle_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                NotificationDeliveryMode.entries.forEach { mode ->
                    val isSelected = selectedMode == mode
                    val tag = when (mode) {
                        NotificationDeliveryMode.AUDIBLE -> "settings_notif_mode_audible"
                        NotificationDeliveryMode.VIBRATION -> "settings_notif_mode_vibration"
                        NotificationDeliveryMode.SILENT -> "settings_notif_mode_silent"
                    }
                    FilterChip(
                        selected = isSelected,
                        onClick = { onSelectMode(mode) },
                        label = {
                            Text(
                                text = mode.displayLabel,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = when (mode) {
                                    NotificationDeliveryMode.AUDIBLE -> Icons.Default.NotificationsActive
                                    NotificationDeliveryMode.VIBRATION -> Icons.Default.Vibration
                                    NotificationDeliveryMode.SILENT -> Icons.Default.NotificationsOff
                                },
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            selectedLeadingIconColor = MaterialTheme.colorScheme.primary
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag(tag)
                    )
                }
            }

            Text(
                text = "Active Mode: ${selectedMode.displayLabel} — ${selectedMode.description}. Critical Edge Dazzle remains active across all 3 modes.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("settings_notif_mode_status_text")
            )

            OutlinedButton(
                onClick = onTriggerTestDazzle,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.primary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("settings_test_critical_dazzle_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Flare,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.critical_dazzle_test_button),
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}
