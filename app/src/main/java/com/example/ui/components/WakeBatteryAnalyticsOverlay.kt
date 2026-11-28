package com.example.ui.components

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.analytics.LiveWakePowerSnapshot
import com.example.analytics.WakeBatteryAnalyticsDashboardState
import com.example.analytics.WakeSamplingBatteryAnalyticsManager
import com.example.analytics.WeeklyBatterySavingsSummary
import com.example.haptics.LightBorderSurfaceTarget
import com.example.util.AppSettingsManager
import java.util.Locale

/**
 * #1 Persistent Mini-Widget pinned on the Analytics Dashboard detailing live power draw
 * difference between Continuous High-Fidelity (`68.0 mA @ 16.67 Hz`) and Adaptive Background
 * sampling modes, with direct actions to open the Secondary Power Overlay (#7) or Download PDF Report (#8A).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PersistentWakeBatteryMiniWidget(
    livePower: LiveWakePowerSnapshot,
    onOpenOverlay: () -> Unit,
    onDownloadPdfReport: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hasActiveAlert = livePower.sixHourThresholdExceeded || livePower.dailyThresholdExceeded
    val accentColor = when {
        hasActiveAlert -> Color(0xFFEF4444)
        livePower.isAdaptivePaused -> Color(0xFF10B981)
        livePower.isAggressiveMode -> Color(0xFFF59E0B)
        else -> MaterialTheme.colorScheme.primary
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .gemiLightBorder(LightBorderSurfaceTarget.HOME_CARDS, 16.dp)
            .testTag("analytics_persistent_battery_mini_widget"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.2.dp, accentColor.copy(alpha = 0.45f)),
        tonalElevation = 4.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = if (hasActiveAlert) Icons.Default.Warning else Icons.Default.Bolt,
                        contentDescription = "Wake sampling battery power status",
                        tint = accentColor,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = "Live Wake Power • ${livePower.activeModeLabel}",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Hi-Fi ${String.format(Locale.US, "%.1f", livePower.highFidelityDrawMa)} mA vs Adaptive ${String.format(Locale.US, "%.1f", livePower.adaptiveDrawMa)} mA (${String.format(Locale.US, "%.2f", livePower.effectiveSamplingHz)} Hz)",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("analytics_mini_widget_delta_text")
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (hasActiveAlert) Color(0xFFEF4444).copy(alpha = 0.16f) else Color(0xFF10B981).copy(alpha = 0.16f)
                ) {
                    Text(
                        text = if (livePower.powerSavedMa > 0f) {
                            "-${String.format(Locale.US, "%.0f%%", livePower.powerSavedPct)} (${String.format(Locale.US, "%.1f", livePower.powerSavedMa)} mA)"
                        } else {
                            "0% saved"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        ),
                        color = if (hasActiveAlert) Color(0xFFB91C1C) else Color(0xFF047857),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    Text(
                        text = "6h: ${String.format(Locale.US, "%.2f%%", livePower.sixHourDrainPct)}/${String.format(Locale.US, "%.0f%%", livePower.sixHourThresholdPct)} • 24h: ${String.format(Locale.US, "%.2f%%", livePower.twentyFourHourDrainPct)}/${String.format(Locale.US, "%.0f%%", livePower.dailyThresholdPct)}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = if (hasActiveAlert) Color(0xFFEF4444) else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = onOpenOverlay,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("analytics_open_power_overlay_button")
                    ) {
                        Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Power Overlay", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold))
                    }
                    OutlinedButton(
                        onClick = onDownloadPdfReport,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("analytics_mini_download_report_button")
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Download Report", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold))
                    }
                }
            }
        }
    }
}

/**
 * #6, #2A, #6A Configurable 6-Hour Window & Max Daily Battery Drain Alert Threshold Card.
 */
@Composable
fun WakeBatteryThresholdAlertCard(
    livePower: LiveWakePowerSnapshot,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val anyExceeded = livePower.sixHourThresholdExceeded || livePower.dailyThresholdExceeded
    val alertAccent = if (anyExceeded) Color(0xFFEF4444) else MaterialTheme.colorScheme.primary

    Card(
        modifier = modifier
            .fillMaxWidth()
            .gemiLightBorder(LightBorderSurfaceTarget.HOME_CARDS, 18.dp)
            .testTag("analytics_battery_threshold_alert_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (anyExceeded) {
                Color(0xFFEF4444).copy(alpha = 0.08f)
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            }
        ),
        border = BorderStroke(1.dp, alertAccent.copy(alpha = 0.38f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = if (anyExceeded) Icons.Default.Warning else Icons.Default.NotificationsActive,
                        contentDescription = null,
                        tint = alertAccent
                    )
                    Column {
                        Text(
                            text = if (anyExceeded) "Wake Battery Threshold Exceeded" else "Battery Consumption Alert Thresholds",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = if (anyExceeded) Color(0xFFB91C1C) else MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (anyExceeded) {
                                "6h: ${String.format(Locale.US, "%.2f%%", livePower.sixHourDrainPct)} / ${String.format(Locale.US, "%.1f%%", livePower.sixHourThresholdPct)} • 24h: ${String.format(Locale.US, "%.2f%%", livePower.twentyFourHourDrainPct)} / ${String.format(Locale.US, "%.1f%%", livePower.dailyThresholdPct)}"
                            } else {
                                "Notifies automatically when 6-hour or daily wake sampling drain passes limits"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("analytics_threshold_status_banner")
                        )
                    }
                }
            }

            // 6-hour alert threshold (#6)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "6-Hour Window Alert Limit",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Text(
                        text = "${String.format(Locale.US, "%.1f%%", livePower.sixHourThresholdPct)} (Now: ${String.format(Locale.US, "%.2f%%", livePower.sixHourDrainPct)})",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = if (livePower.sixHourThresholdExceeded) Color(0xFFEF4444) else MaterialTheme.colorScheme.primary
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("analytics_six_hour_threshold_slider"),
                    contentAlignment = Alignment.Center
                ) {
                    Slider(
                        value = livePower.sixHourThresholdPct,
                        onValueChange = { pct ->
                            AppSettingsManager.setSixHourBatteryAlertThresholdPct(context, pct)
                        },
                        valueRange = AppSettingsManager.MIN_SIX_HOUR_BATTERY_ALERT_THRESHOLD_PCT..AppSettingsManager.MAX_SIX_HOUR_BATTERY_ALERT_THRESHOLD_PCT,
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                    )
                }
            }

            // Daily max drain threshold (#2A / #6A)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Max Daily Drain Alert Limit",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Text(
                        text = "${String.format(Locale.US, "%.1f%%", livePower.dailyThresholdPct)} (24h: ${String.format(Locale.US, "%.2f%%", livePower.twentyFourHourDrainPct)})",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = if (livePower.dailyThresholdExceeded) Color(0xFFEF4444) else MaterialTheme.colorScheme.primary
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("analytics_daily_threshold_slider"),
                    contentAlignment = Alignment.Center
                ) {
                    Slider(
                        value = livePower.dailyThresholdPct,
                        onValueChange = { pct ->
                            AppSettingsManager.setDailyBatteryDrainThresholdPct(context, pct)
                        },
                        valueRange = AppSettingsManager.MIN_DAILY_BATTERY_DRAIN_THRESHOLD_PCT..AppSettingsManager.MAX_DAILY_BATTERY_DRAIN_THRESHOLD_PCT,
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                    )
                }
            }

            FilledTonalButton(
                onClick = {
                    val refreshed = WakeSamplingBatteryAnalyticsManager.refreshLiveSnapshot(context, evaluateNotifications = true)
                    val msg = if (refreshed.sixHourThresholdExceeded || refreshed.dailyThresholdExceeded) {
                        "Threshold exceeded — battery alert notification dispatched"
                    } else {
                        "Wake battery usage is within configured limits"
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("analytics_evaluate_thresholds_button")
            ) {
                Icon(Icons.Default.NotificationsActive, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Check & Dispatch Alert Status")
            }
        }
    }
}

/**
 * #3 Weekly Summary Report identifying specific times of day where adaptive sampling
 * delivered the most significant battery savings.
 */
@Composable
fun WeeklyBatterySavingsSummaryCard(
    summary: WeeklyBatterySavingsSummary,
    onRefreshSummary: () -> Unit,
    modifier: Modifier = Modifier
) {
    val maxSavedPct = (summary.topSavingsTimeWindows.maxOfOrNull { it.savedBatteryPct } ?: 1f).coerceAtLeast(0.1f)

    Card(
        modifier = modifier
            .fillMaxWidth()
            .gemiLightBorder(LightBorderSurfaceTarget.HOME_CARDS, 18.dp)
            .testTag("analytics_weekly_battery_summary_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, Color(0xFF10B981).copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Weekly Adaptive Battery Savings Report",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "Best savings window: ${summary.bestTimeOfDayLabel}",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Color(0xFF047857),
                        modifier = Modifier.testTag("analytics_weekly_best_window_label")
                    )
                }
                OutlinedButton(
                    onClick = onRefreshSummary,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("analytics_generate_weekly_summary_button")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = "Regenerate Weekly Summary", modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Refresh", style = MaterialTheme.typography.labelSmall)
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = summary.summaryNarrative,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(10.dp)
                )
            }

            summary.topSavingsTimeWindows.forEach { bucket ->
                val progress = (bucket.savedBatteryPct / maxSavedPct).coerceIn(0f, 1f)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${bucket.windowLabel} (${bucket.hourRangeLabel})",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                        )
                        Text(
                            text = "+${String.format(Locale.US, "%.2f%%", bucket.savedBatteryPct)} (${String.format(Locale.US, "%.1f", bucket.savedMah)} mAh)",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = Color(0xFF047857)
                        )
                    }
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(RoundedCornerShape(999.dp)),
                        color = Color(0xFF10B981),
                        trackColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                }
            }
        }
    }
}

/**
 * #7, #8, #9, #1A, #4A, #5A Secondary Visualization Overlay hosted on AnalyticsDashboardScreen:
 * - #7 Recharts-styled 'Wake Word Sampling Frequency' vs. 'Battery Drain Rate'
 * - #8 7-Day Historical Consumption line chart with spike flags
 * - #1A 'Aggressive Background Sampling' toggle
 * - #4A Quick Pause/Resume Adaptive Background Sampling toggle
 * - #9, #5A, #7 PDF/JSON + 5-format log Copy / Share / Save buttons
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WakeBatteryOptimizationOverlayModal(
    dashboardState: WakeBatteryAnalyticsDashboardState,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val live = dashboardState.livePower

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.testTag("wake_battery_optimization_overlay")
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 840.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Power & Sampling Optimization Overlay",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "Mode: ${live.activeModeLabel} • ${String.format(Locale.US, "%.1f", live.adaptiveDrawMa)} mA (${String.format(Locale.US, "%.2f", live.effectiveSamplingHz)} Hz)",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("overlay_close_button")
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Close Power Optimization Overlay")
                    }
                }

                // #1A Aggressive Background Sampling & #4A Pause/Resume Adaptive Quick Toggles
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Aggressive Background Sampling",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = "Forces full 1/1 @ 60ms wake sampling in background for maximum sensitivity",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Switch(
                                checked = live.isAggressiveMode,
                                onCheckedChange = { enabled ->
                                    AppSettingsManager.setAggressiveBackgroundSamplingEnabled(context, enabled)
                                    WakeSamplingBatteryAnalyticsManager.recordIntervalSample(context = context, forceRecord = true)
                                    Toast.makeText(
                                        context,
                                        if (enabled) "Aggressive Background Sampling enabled" else "Aggressive Background Sampling disabled",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("overlay_aggressive_sampling_switch")
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Pause Adaptive Background Sampling",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = if (live.isAdaptivePaused) {
                                        "Background wake sampling paused (toggle off to resume immediately)"
                                    } else {
                                        "Quick-pause background wake sampling without opening full settings"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Switch(
                                checked = live.isAdaptivePaused,
                                onCheckedChange = { paused ->
                                    AppSettingsManager.setAdaptiveBackgroundSamplingPaused(context, paused)
                                    WakeSamplingBatteryAnalyticsManager.recordIntervalSample(context = context, forceRecord = true)
                                    Toast.makeText(
                                        context,
                                        if (paused) "Adaptive background wake sampling paused" else "Adaptive background wake sampling resumed",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("overlay_pause_adaptive_switch")
                            )
                        }
                    }
                }

                // #7 Recharts Frequency vs Drain Chart
                RechartsFrequencyVsDrainChartCard(
                    curvePoints = dashboardState.frequencyVsDrainCurve,
                    cardTestTag = "overlay_freq_vs_drain_chart"
                )

                // #8 Recharts 7-Day Historical Consumption Chart
                RechartsSevenDayBatteryTrendCard(
                    trendPoints = dashboardState.sevenDayTrend,
                    cardTestTag = "overlay_seven_day_trend_chart"
                )

                // #9, #5A, #7 PDF/JSON + 5-Format Log Export
                WakeBatteryLogExportCard(
                    dashboardState = dashboardState,
                    tagPrefix = "overlay_battery"
                )

                Button(
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("overlay_done_button")
                ) {
                    Text("Done")
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}
