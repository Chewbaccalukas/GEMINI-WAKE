package com.example.ui.components

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.analytics.DailyBatteryTrendPoint
import com.example.analytics.FrequencyVsDrainPoint
import com.example.analytics.HourlyBatteryComparisonPoint
import com.example.analytics.WakeBatteryAnalyticsDashboardState
import com.example.analytics.WakeSamplingBatteryAnalyticsManager
import com.example.haptics.LightBorderSurfaceTarget
import com.example.util.GemiReportFormat
import com.example.util.MultiFormatReportExporter
import com.example.util.StructuredReportDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
internal fun BatteryChartLegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

/**
 * #7 Recharts-styled secondary chart plotting 'Wake Word Sampling Frequency (Hz)'
 * vs. 'Battery Drain Rate (%/hr)' across sampling profiles, highlighting the live active mode.
 */
@Composable
fun RechartsFrequencyVsDrainChartCard(
    curvePoints: List<FrequencyVsDrainPoint>,
    modifier: Modifier = Modifier,
    cardTestTag: String = "recharts_freq_vs_drain_card"
) {
    val lineColor = MaterialTheme.colorScheme.primary
    val activePointColor = Color(0xFF10B981)
    val optimalZoneColor = Color(0xFF10B981).copy(alpha = 0.11f)
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.50f)
    var selectedIdx by remember { mutableStateOf<Int?>(null) }
    val validIdx = selectedIdx?.takeIf { it in curvePoints.indices }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .gemiLightBorder(LightBorderSurfaceTarget.HOME_CARDS, 18.dp)
            .testTag(cardTestTag),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f))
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
                        text = "Sampling Frequency vs. Battery Drain Rate",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "Recharts-styled Hz vs. %/hr optimization curve • Tap points to inspect",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BatteryChartLegendDot(lineColor, "Curve")
                    BatteryChartLegendDot(activePointColor, "Active")
                }
            }

            if (curvePoints.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(150.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Sampling curve initializing...",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                val maxHz = (curvePoints.maxOfOrNull { it.samplingFrequencyHz } ?: 16.67f).coerceAtLeast(16.67f)
                val maxDrain = (curvePoints.maxOfOrNull { it.batteryDrainRatePctPerHour } ?: 1.8f).coerceAtLeast(1.8f)

                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(175.dp)
                        .pointerInput(curvePoints) {
                            detectTapGestures { tap ->
                                if (curvePoints.isEmpty() || size.width <= 0) return@detectTapGestures
                                val padX = 14.dp.toPx()
                                val plotW = (size.width - padX * 2f).coerceAtLeast(10f)
                                val nearest = curvePoints.indices.minByOrNull { idx ->
                                    val px = padX + (curvePoints[idx].samplingFrequencyHz / maxHz).coerceIn(0f, 1f) * plotW
                                    kotlin.math.abs(tap.x - px)
                                }
                                selectedIdx = if (nearest == selectedIdx) null else nearest
                            }
                        }
                        .testTag("${cardTestTag}_canvas")
                ) {
                    val w = size.width
                    val h = size.height
                    if (w <= 8f || h <= 8f) return@Canvas
                    val pad = 14.dp.toPx()
                    val plotW = (w - pad * 2f).coerceAtLeast(10f)
                    val plotH = (h - pad * 2f).coerceAtLeast(10f)
                    val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)

                    // Optimal low-drain zone (1 Hz - 6 Hz)
                    val optLeft = pad + (1.0f / maxHz) * plotW
                    val optRight = pad + (6.0f / maxHz).coerceAtMost(1f) * plotW
                    drawRoundRect(
                        color = optimalZoneColor,
                        topLeft = Offset(optLeft, pad),
                        size = Size((optRight - optLeft).coerceAtLeast(8f), plotH),
                        cornerRadius = CornerRadius(8.dp.toPx(), 8.dp.toPx())
                    )

                    for (g in 0..3) {
                        val gy = pad + plotH * g / 3f
                        drawLine(gridColor, Offset(pad, gy), Offset(w - pad, gy), 1.dp.toPx(), pathEffect = dash)
                    }

                    val pts = curvePoints.map { pt ->
                        val x = pad + (pt.samplingFrequencyHz / maxHz).coerceIn(0f, 1f) * plotW
                        val y = pad + plotH * (1f - (pt.batteryDrainRatePctPerHour / maxDrain).coerceIn(0f, 1f))
                        Offset(x, y)
                    }

                    if (pts.size >= 2) {
                        val path = Path().apply {
                            moveTo(pts.first().x, pts.first().y)
                            for (i in 0 until pts.lastIndex) {
                                val p0 = pts[i]
                                val p1 = pts[i + 1]
                                val mx = (p0.x + p1.x) / 2f
                                cubicTo(mx, p0.y, mx, p1.y, p1.x, p1.y)
                            }
                        }
                        val area = Path().apply {
                            addPath(path)
                            lineTo(pts.last().x, pad + plotH)
                            lineTo(pts.first().x, pad + plotH)
                            close()
                        }
                        drawPath(
                            path = area,
                            brush = Brush.verticalGradient(listOf(lineColor.copy(alpha = 0.24f), Color.Transparent))
                        )
                        drawPath(
                            path = path,
                            color = lineColor,
                            style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                        )
                    }

                    pts.forEachIndexed { idx, offset ->
                        val pt = curvePoints[idx]
                        val isCurrent = pt.isCurrentOperatingPoint
                        val isSel = validIdx == idx
                        val nodeColor = if (isCurrent) activePointColor else lineColor
                        if (isCurrent) {
                            drawCircle(
                                color = activePointColor.copy(alpha = 0.25f),
                                radius = 10.dp.toPx(),
                                center = offset
                            )
                        }
                        drawCircle(
                            color = Color.White,
                            radius = if (isCurrent || isSel) 6.dp.toPx() else 4.dp.toPx(),
                            center = offset
                        )
                        drawCircle(
                            color = nodeColor,
                            radius = if (isCurrent || isSel) 4.4.dp.toPx() else 2.8.dp.toPx(),
                            center = offset
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("0 Hz (Paused)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Optimal Band (1–6 Hz)", style = MaterialTheme.typography.labelSmall, color = activePointColor)
                    Text("16.7 Hz (Full)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                val inspected = validIdx?.let { curvePoints.getOrNull(it) }
                    ?: curvePoints.firstOrNull { it.isCurrentOperatingPoint }
                if (inspected != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, activePointColor.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("${cardTestTag}_tooltip")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (inspected.isCurrentOperatingPoint) "Current Operating Point (${inspected.modeTag})" else "${inspected.label} (${inspected.modeTag})",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = "${String.format(Locale.US, "%.2f", inspected.samplingFrequencyHz)} Hz • ${String.format(Locale.US, "%.1f", inspected.powerDrawMa)} mA",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = "${String.format(Locale.US, "%.2f", inspected.batteryDrainRatePctPerHour)}%/hr",
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.ExtraBold
                                ),
                                color = activePointColor
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * #8 & #3A Recharts-styled 7-Day Historical Line Chart with #9A Battery Spike Highlights.
 */
@Composable
fun RechartsSevenDayBatteryTrendCard(
    trendPoints: List<DailyBatteryTrendPoint>,
    modifier: Modifier = Modifier,
    cardTestTag: String = "recharts_seven_day_battery_trend_card"
) {
    val currentColor = MaterialTheme.colorScheme.primary
    val prevWeekColor = MaterialTheme.colorScheme.tertiary
    val spikeHighlightColor = Color(0xFFEF4444)
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.50f)
    var selectedDayIdx by remember { mutableStateOf<Int?>(null) }
    val validIdx = selectedDayIdx?.takeIf { it in trendPoints.indices }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .gemiLightBorder(LightBorderSurfaceTarget.HOME_CARDS, 18.dp)
            .testTag(cardTestTag),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.28f))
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
                        text = "7-Day Wake Battery Impact & Spikes",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "Daily wake sampling drain (%) with highlighted power spike days",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BatteryChartLegendDot(currentColor, "7d")
                    BatteryChartLegendDot(prevWeekColor, "Prev")
                    BatteryChartLegendDot(spikeHighlightColor, "Spike")
                }
            }

            if (trendPoints.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(150.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No 7-day wake sampling telemetry recorded yet",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                val maxDrain = trendPoints.maxOfOrNull {
                    maxOf(it.currentWeekDrainPct, it.previousWeekDrainPct, 1f)
                }?.coerceAtLeast(1f) ?: 1f

                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(168.dp)
                        .pointerInput(trendPoints) {
                            detectTapGestures { offset ->
                                if (trendPoints.isEmpty() || size.width <= 0) return@detectTapGestures
                                val slotW = size.width.toFloat() / trendPoints.size
                                val tapped = (offset.x / slotW).toInt().coerceIn(0, trendPoints.lastIndex)
                                selectedDayIdx = if (validIdx == tapped) null else tapped
                            }
                        }
                        .testTag("${cardTestTag}_canvas")
                ) {
                    val w = size.width
                    val h = size.height
                    if (w <= 8f || h <= 8f) return@Canvas
                    val pad = 14.dp.toPx()
                    val plotH = (h - pad * 2f).coerceAtLeast(8f)
                    val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
                    for (g in 0..3) {
                        val gy = pad + plotH * g / 3f
                        drawLine(gridColor, Offset(0f, gy), Offset(w, gy), 1.dp.toPx(), pathEffect = dash)
                    }

                    val slotW = w / trendPoints.size
                    val currPts = mutableListOf<Offset>()
                    val prevPts = mutableListOf<Offset>()

                    trendPoints.forEachIndexed { idx, day ->
                        val cx = (idx + 0.5f) * slotW
                        if (day.hasSpike) {
                            drawRoundRect(
                                color = spikeHighlightColor.copy(alpha = 0.14f),
                                topLeft = Offset(idx * slotW + 2f, pad),
                                size = Size((slotW - 4f).coerceAtLeast(6f), plotH),
                                cornerRadius = CornerRadius(8.dp.toPx(), 8.dp.toPx())
                            )
                        }
                        val cy = pad + plotH * (1f - (day.currentWeekDrainPct / maxDrain).coerceIn(0f, 1f))
                        val py = pad + plotH * (1f - (day.previousWeekDrainPct / maxDrain).coerceIn(0f, 1f))
                        currPts.add(Offset(cx, cy))
                        prevPts.add(Offset(cx, py))
                    }

                    if (prevPts.size >= 2) {
                        val prevPath = Path().apply {
                            moveTo(prevPts.first().x, prevPts.first().y)
                            for (i in 0 until prevPts.lastIndex) {
                                val p0 = prevPts[i]
                                val p1 = prevPts[i + 1]
                                val mx = (p0.x + p1.x) / 2f
                                cubicTo(mx, p0.y, mx, p1.y, p1.x, p1.y)
                            }
                        }
                        drawPath(
                            path = prevPath,
                            color = prevWeekColor.copy(alpha = 0.72f),
                            style = Stroke(width = 2.dp.toPx(), pathEffect = dash, cap = StrokeCap.Round)
                        )
                    }

                    if (currPts.size >= 2) {
                        val currPath = Path().apply {
                            moveTo(currPts.first().x, currPts.first().y)
                            for (i in 0 until currPts.lastIndex) {
                                val p0 = currPts[i]
                                val p1 = currPts[i + 1]
                                val mx = (p0.x + p1.x) / 2f
                                cubicTo(mx, p0.y, mx, p1.y, p1.x, p1.y)
                            }
                        }
                        val area = Path().apply {
                            addPath(currPath)
                            lineTo(currPts.last().x, pad + plotH)
                            lineTo(currPts.first().x, pad + plotH)
                            close()
                        }
                        drawPath(
                            path = area,
                            brush = Brush.verticalGradient(listOf(currentColor.copy(alpha = 0.25f), Color.Transparent))
                        )
                        drawPath(
                            path = currPath,
                            color = currentColor,
                            style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                        )
                    }

                    currPts.forEachIndexed { idx, pt ->
                        val isSpike = trendPoints[idx].hasSpike
                        val isSel = validIdx == idx
                        if (isSpike) {
                            drawCircle(color = spikeHighlightColor.copy(alpha = 0.25f), radius = 9.dp.toPx(), center = pt)
                        }
                        drawCircle(color = Color.White, radius = if (isSpike || isSel) 5.5.dp.toPx() else 3.8.dp.toPx(), center = pt)
                        drawCircle(
                            color = if (isSpike) spikeHighlightColor else currentColor,
                            radius = if (isSpike || isSel) 4.dp.toPx() else 2.6.dp.toPx(),
                            center = pt
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    trendPoints.forEach { day ->
                        Text(
                            text = if (day.hasSpike) "${day.dayLabel}!" else day.dayLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (day.hasSpike) spikeHighlightColor else MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                val inspected = validIdx?.let { trendPoints.getOrNull(it) }
                    ?: trendPoints.lastOrNull { it.hasSpike }
                if (inspected != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(
                            1.dp,
                            if (inspected.hasSpike) spikeHighlightColor.copy(alpha = 0.55f) else currentColor.copy(alpha = 0.4f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("${cardTestTag}_tooltip")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "${inspected.dayLabel}: ${String.format(Locale.US, "%.2f%%", inspected.currentWeekDrainPct)} drain (Prev week: ${String.format(Locale.US, "%.2f%%", inspected.previousWeekDrainPct)})",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = if (inspected.hasSpike) "Spike flagged: ${inspected.spikeLabel}" else "Saved ${String.format(Locale.US, "%.2f%%", inspected.savedBatteryPct)} vs. continuous high-fidelity sampling",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (inspected.hasSpike) spikeHighlightColor else Color(0xFF10B981)
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * #7A & #9A Recharts-styled 24-Hour vs. Previous Week Average comparison line chart
 * with highlighted battery spike intervals.
 */
@Composable
fun Recharts24hVsPreviousWeekBatteryCard(
    comparisonPoints: List<HourlyBatteryComparisonPoint>,
    modifier: Modifier = Modifier
) {
    val last24Color = MaterialTheme.colorScheme.primary
    val prevWeekAvgColor = Color(0xFF06B6D4)
    val spikeBandColor = Color(0xFFF59E0B)
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.50f)
    var selectedSlotIdx by remember { mutableStateOf<Int?>(null) }
    val validIdx = selectedSlotIdx?.takeIf { it in comparisonPoints.indices }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .gemiLightBorder(LightBorderSurfaceTarget.HOME_CARDS, 18.dp)
            .testTag("recharts_24h_vs_prev_week_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, prevWeekAvgColor.copy(alpha = 0.30f))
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
                        text = "Last 24h vs. Previous Week Pattern",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "2-hour intervals comparing recent drain against previous week baseline",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BatteryChartLegendDot(last24Color, "24h")
                    BatteryChartLegendDot(prevWeekAvgColor, "Prev Wk")
                    BatteryChartLegendDot(spikeBandColor, "Spike")
                }
            }

            if (comparisonPoints.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Collecting 24h wake sampling intervals...",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                val maxVal = comparisonPoints.maxOfOrNull {
                    maxOf(it.last24HoursDrainPct, it.previousWeekAvgDrainPct, 0.5f)
                }?.coerceAtLeast(0.5f) ?: 0.5f

                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(165.dp)
                        .pointerInput(comparisonPoints) {
                            detectTapGestures { offset ->
                                if (comparisonPoints.isEmpty() || size.width <= 0) return@detectTapGestures
                                val slotW = size.width.toFloat() / comparisonPoints.size
                                val tapped = (offset.x / slotW).toInt().coerceIn(0, comparisonPoints.lastIndex)
                                selectedSlotIdx = if (validIdx == tapped) null else tapped
                            }
                        }
                        .testTag("recharts_24h_vs_prev_week_canvas")
                ) {
                    val w = size.width
                    val h = size.height
                    if (w <= 8f || h <= 8f) return@Canvas
                    val pad = 12.dp.toPx()
                    val plotH = (h - pad * 2f).coerceAtLeast(8f)
                    val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
                    for (g in 0..2) {
                        val gy = pad + plotH * g / 2f
                        drawLine(gridColor, Offset(0f, gy), Offset(w, gy), 1.dp.toPx(), pathEffect = dash)
                    }

                    val slotW = w / comparisonPoints.size
                    val recentPts = mutableListOf<Offset>()
                    val prevPts = mutableListOf<Offset>()

                    comparisonPoints.forEachIndexed { idx, pt ->
                        val cx = (idx + 0.5f) * slotW
                        if (pt.isSpike) {
                            drawRoundRect(
                                color = spikeBandColor.copy(alpha = 0.16f),
                                topLeft = Offset(idx * slotW + 1f, pad),
                                size = Size((slotW - 2f).coerceAtLeast(4f), plotH),
                                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
                            )
                        }
                        recentPts.add(Offset(cx, pad + plotH * (1f - (pt.last24HoursDrainPct / maxVal).coerceIn(0f, 1f))))
                        prevPts.add(Offset(cx, pad + plotH * (1f - (pt.previousWeekAvgDrainPct / maxVal).coerceIn(0f, 1f))))
                    }

                    if (prevPts.size >= 2) {
                        val prevPath = Path().apply {
                            moveTo(prevPts.first().x, prevPts.first().y)
                            for (i in 0 until prevPts.lastIndex) {
                                val p0 = prevPts[i]
                                val p1 = prevPts[i + 1]
                                val mx = (p0.x + p1.x) / 2f
                                cubicTo(mx, p0.y, mx, p1.y, p1.x, p1.y)
                            }
                        }
                        drawPath(
                            path = prevPath,
                            color = prevWeekAvgColor,
                            style = Stroke(width = 2.dp.toPx(), pathEffect = dash, cap = StrokeCap.Round)
                        )
                    }

                    if (recentPts.size >= 2) {
                        val currPath = Path().apply {
                            moveTo(recentPts.first().x, recentPts.first().y)
                            for (i in 0 until recentPts.lastIndex) {
                                val p0 = recentPts[i]
                                val p1 = recentPts[i + 1]
                                val mx = (p0.x + p1.x) / 2f
                                cubicTo(mx, p0.y, mx, p1.y, p1.x, p1.y)
                            }
                        }
                        drawPath(
                            path = currPath,
                            color = last24Color,
                            style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                        )
                    }

                    recentPts.forEachIndexed { idx, offset ->
                        val isSpike = comparisonPoints[idx].isSpike
                        val isSel = validIdx == idx
                        drawCircle(color = Color.White, radius = if (isSpike || isSel) 5.dp.toPx() else 3.2.dp.toPx(), center = offset)
                        drawCircle(
                            color = if (isSpike) spikeBandColor else last24Color,
                            radius = if (isSpike || isSel) 3.6.dp.toPx() else 2.2.dp.toPx(),
                            center = offset
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    comparisonPoints.filterIndexed { index, _ -> index % 2 == 0 }.forEach { pt ->
                        Text(
                            text = pt.hourLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (pt.isSpike) spikeBandColor else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }

                val spikes = comparisonPoints.filter { it.isSpike }
                val inspected = validIdx?.let { comparisonPoints.getOrNull(it) } ?: spikes.firstOrNull()
                if (inspected != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, if (inspected.isSpike) spikeBandColor.copy(alpha = 0.5f) else last24Color.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("recharts_24h_spike_callout")
                    ) {
                        Text(
                            text = if (inspected.isSpike) {
                                "Spike @ ${inspected.hourLabel}: ${String.format(Locale.US, "%.2f%%", inspected.last24HoursDrainPct)} — ${inspected.spikeNote}"
                            } else {
                                "${inspected.hourLabel}: 24h=${String.format(Locale.US, "%.2f%%", inspected.last24HoursDrainPct)} vs. Prev Week=${String.format(Locale.US, "%.2f%%", inspected.previousWeekAvgDrainPct)}"
                            },
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = if (inspected.isSpike) spikeBandColor else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * #4, #7, #9, #5A, #8A Log Export/Copy/Share/Save Card supporting JSON, MD, TXT, DOC, and PDF
 * plus quick 'Download Report (PDF)' and 'Export JSON' action buttons.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WakeBatteryLogExportCard(
    dashboardState: WakeBatteryAnalyticsDashboardState,
    modifier: Modifier = Modifier,
    tagPrefix: String = "wake_battery"
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedFormatName by rememberSaveable(tagPrefix) { mutableStateOf(GemiReportFormat.PDF.name) }
    val selectedFormat = remember(selectedFormatName) {
        GemiReportFormat.entries.firstOrNull { it.name == selectedFormatName } ?: GemiReportFormat.PDF
    }
    val reportDoc: StructuredReportDocument = remember(dashboardState) {
        WakeSamplingBatteryAnalyticsManager.buildBatterySamplingReportDocument(dashboardState)
    }

    var pendingQuickFormatName by rememberSaveable(tagPrefix) { mutableStateOf(GemiReportFormat.PDF.name) }
    val saveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
        if (uri != null) {
            val fmt = GemiReportFormat.entries.firstOrNull { it.name == pendingQuickFormatName } ?: selectedFormat
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    MultiFormatReportExporter.writeReportToUri(
                        context = context,
                        targetUri = uri,
                        format = fmt,
                        document = reportDoc
                    )
                }
                MultiFormatReportExporter.showSaveResultToast(context, res)
            }
        }
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .gemiLightBorder(LightBorderSurfaceTarget.HOME_CARDS, 18.dp)
            .testTag("${tagPrefix}_export_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Battery & Sampling Log Export (JSON / MD / TXT / DOC / PDF)",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
            )

            // Quick PDF ("Download Report") & JSON Export Buttons (#9, #5A, #8A)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = {
                        pendingQuickFormatName = GemiReportFormat.PDF.name
                        selectedFormatName = GemiReportFormat.PDF.name
                        saveLauncher.launch(
                            MultiFormatReportExporter.buildSuggestedFileName("gemi_wake_battery_report", GemiReportFormat.PDF)
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("${tagPrefix}_download_pdf_report_button")
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Download Report (PDF)")
                }
                OutlinedButton(
                    onClick = {
                        pendingQuickFormatName = GemiReportFormat.JSON.name
                        selectedFormatName = GemiReportFormat.JSON.name
                        saveLauncher.launch(
                            MultiFormatReportExporter.buildSuggestedFileName("gemi_wake_battery_stats", GemiReportFormat.JSON)
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("${tagPrefix}_export_json_button")
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Export JSON")
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                GemiReportFormat.entries.forEach { fmt ->
                    FilterChip(
                        selected = selectedFormat == fmt,
                        onClick = {
                            selectedFormatName = fmt.name
                            pendingQuickFormatName = fmt.name
                        },
                        label = { Text(".${fmt.extension}") },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("${tagPrefix}_export_format_${fmt.extension}")
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = {
                        MultiFormatReportExporter.copyReportToClipboard(
                            context = context,
                            format = selectedFormat,
                            document = reportDoc
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("${tagPrefix}_copy_button")
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Copy")
                }
                FilledTonalButton(
                    onClick = {
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                MultiFormatReportExporter.shareReportFile(
                                    context = context,
                                    fileNamePrefix = "gemi_wake_battery_log",
                                    format = selectedFormat,
                                    document = reportDoc,
                                    subject = "Gemi Wake Battery Log (${selectedFormat.displayLabel})"
                                )
                            }
                            res.onFailure { err ->
                                Toast.makeText(context, "Share failed: ${err.localizedMessage}", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("${tagPrefix}_share_button")
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Share")
                }
                FilledTonalButton(
                    onClick = {
                        pendingQuickFormatName = selectedFormat.name
                        saveLauncher.launch(
                            MultiFormatReportExporter.buildSuggestedFileName("gemi_wake_battery_log", selectedFormat)
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("${tagPrefix}_save_button")
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Save")
                }
            }
        }
    }
}
