package com.example.voxbridge.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.voxbridge.data.DailyProductivityBar
import com.example.voxbridge.data.ProductivitySummary
import kotlin.math.roundToInt

/**
 * Native Jetpack Compose `Canvas` Completion Donut Ring + 7-Day Productivity Stacked Bar Chart.
 * Uses `DrawScope.size` dynamically (never hardcoded pixel dimensions) and enforces
 * `totalTasks == 0 -> completionRate = 0f` (`0%`) with zero `NaN` division risk.
 */
@Composable
fun VoxProductivityAnalyticsCard(
    summary: ProductivitySummary,
    modifier: Modifier = Modifier
) {
    val safeRate = if (summary.totalTasks == 0 || summary.completionRate.isNaN()) {
        0f
    } else {
        summary.completionRate.coerceIn(0f, 1f)
    }
    val animatedRate by animateFloatAsState(
        targetValue = safeRate,
        animationSpec = tween(durationMillis = 450),
        label = "vox_completion_donut_sweep"
    )
    val completedColor = Color(0xFF10B981)
    val pendingColor = MaterialTheme.colorScheme.primary
    val trackColor = MaterialTheme.colorScheme.surfaceVariant

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("vox_productivity_analytics_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Completion Donut Ring
                Box(
                    modifier = Modifier
                        .size(104.dp)
                        .testTag("vox_completion_donut_canvas")
                        .semantics {
                            contentDescription =
                                "Task completion donut ring ${(safeRate * 100f).roundToInt()} percent"
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val strokePx = 11.dp.toPx()
                        val diameter = size.minDimension - strokePx
                        val topLeft = Offset(
                            (size.width - diameter) / 2f,
                            (size.height - diameter) / 2f
                        )
                        val arcSize = Size(diameter, diameter)
                        drawArc(
                            color = trackColor,
                            startAngle = -90f,
                            sweepAngle = 360f,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(width = strokePx, cap = StrokeCap.Round)
                        )
                        if (animatedRate > 0f) {
                            drawArc(
                                color = completedColor,
                                startAngle = -90f,
                                sweepAngle = 360f * animatedRate,
                                useCenter = false,
                                topLeft = topLeft,
                                size = arcSize,
                                style = Stroke(width = strokePx, cap = StrokeCap.Round)
                            )
                        }
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "${(safeRate * 100f).roundToInt()}%",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                            modifier = Modifier.testTag("vox_completion_rate_text")
                        )
                        Text(
                            text = "${summary.completedTasks}/${summary.totalTasks}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "7-Day Workspace Velocity",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = if (summary.totalTasks == 0) {
                            "No tasks logged yet — create a task or run two-way Google Tasks sync."
                        } else {
                            "${summary.completedTasks} completed • ${summary.pendingTasks} active across Room v29 & Google Tasks"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        LegendDot(label = "Done", color = completedColor)
                        LegendDot(label = "Open", color = pendingColor)
                    }
                }
            }

            // 7-Day Productivity Stacked Bar Chart
            VoxSevenDayBarChart(
                bars = summary.sevenDayBars,
                completedColor = completedColor,
                pendingColor = pendingColor
            )
        }
    }
}

@Composable
private fun LegendDot(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun VoxSevenDayBarChart(
    bars: List<DailyProductivityBar>,
    completedColor: Color,
    pendingColor: Color
) {
    val maxDayTotal = (bars.maxOfOrNull { it.totalCount } ?: 0).coerceAtLeast(1)
    val emptySlotColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vox_seven_day_bar_chart")
            .semantics {
                contentDescription = "Seven day task productivity stacked bar chart"
            }
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(108.dp)
        ) {
            if (bars.isEmpty()) return@Canvas
            val count = bars.size
            val slotWidth = size.width / count.toFloat()
            val barWidth = (slotWidth * 0.48f).coerceAtLeast(8.dp.toPx())
            val corner = CornerRadius(6.dp.toPx(), 6.dp.toPx())

            bars.forEachIndexed { idx, bar ->
                val left = idx * slotWidth + (slotWidth - barWidth) / 2f
                if (bar.totalCount == 0) {
                    val minH = 6.dp.toPx()
                    drawRoundRect(
                        color = emptySlotColor,
                        topLeft = Offset(left, size.height - minH),
                        size = Size(barWidth, minH),
                        cornerRadius = corner
                    )
                } else {
                    val totalRatio = bar.totalCount.toFloat() / maxDayTotal.toFloat()
                    val totalH = (size.height * totalRatio).coerceAtLeast(10.dp.toPx())
                    val completedH = if (bar.completedCount > 0) {
                        totalH * (bar.completedCount.toFloat() / bar.totalCount.toFloat())
                    } else {
                        0f
                    }
                    val pendingH = (totalH - completedH).coerceAtLeast(0f)

                    if (pendingH > 0f) {
                        drawRoundRect(
                            color = pendingColor,
                            topLeft = Offset(left, size.height - totalH),
                            size = Size(barWidth, pendingH),
                            cornerRadius = corner
                        )
                    }
                    if (completedH > 0f) {
                        drawRoundRect(
                            color = completedColor,
                            topLeft = Offset(left, size.height - completedH),
                            size = Size(barWidth, completedH),
                            cornerRadius = corner
                        )
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceAround
        ) {
            bars.forEach { bar ->
                Text(
                    text = bar.dayLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
