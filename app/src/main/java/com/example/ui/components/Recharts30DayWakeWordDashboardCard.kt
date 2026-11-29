package com.example.ui.components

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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.analytics.WakeWord30DayUsageSnapshot
import com.example.analytics.WakeWordAnalyticsGranularity
import com.example.analytics.WakeWordSeriesMeta
import com.example.haptics.LightBorderSurfaceTarget
import java.util.Locale
import kotlin.math.roundToInt

enum class Recharts30DayWakeChartMode(val label: String) {
    STACKED_BARS("Stacked Bars"),
    TREND_LINES("Trend Lines")
}

private val RechartsWakeSeriesPalette = listOf(
    Color(0xFF38BDF8), // Cyan Blue
    Color(0xFF10B981), // Emerald
    Color(0xFFF59E0B), // Amber
    Color(0xFF8B5CF6), // Violet
    Color(0xFFF43F5E), // Rose
    Color(0xFF14B8A6)  // Teal
)

/**
 * Recharts-styled 30-day analytics dashboard card displaying daily usage frequency
 * for specific wake words over the last 30 days.
 *
 * Features:
 * - Dashed Recharts CartesianGrid, dynamic YAxis ticks, and 30-day XAxis labels
 * - Interactive switcher between **Stacked Bars** and **Trend Lines** (monotone Bezier curves)
 * - Specific wake-word FilterChips (`All Wake Words` or isolate any single wake phrase)
 * - Tap-on-day & step-by-day Recharts interactive tooltip showing per-wake-word counts
 * - Ranked 30-day wake-word frequency breakdown with share % and peak day telemetry
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Recharts30DayWakeWordUsageCard(
    snapshot: WakeWord30DayUsageSnapshot,
    modifier: Modifier = Modifier,
    onOpenExport: ((selectedPhraseKey: String?) -> Unit)? = null
) {
    var chartModeName by rememberSaveable { mutableStateOf(Recharts30DayWakeChartMode.STACKED_BARS.name) }
    var granularityName by rememberSaveable { mutableStateOf(WakeWordAnalyticsGranularity.DAILY.name) }
    var selectedWakeKey by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedDayIndex by rememberSaveable {
        mutableStateOf((snapshot.dailyPoints.lastIndex).coerceAtLeast(0))
    }
    var selectedWeekIndex by rememberSaveable {
        mutableStateOf((snapshot.weeklyPoints.lastIndex).coerceAtLeast(0))
    }

    val chartMode = remember(chartModeName) {
        Recharts30DayWakeChartMode.entries.firstOrNull { it.name == chartModeName }
            ?: Recharts30DayWakeChartMode.STACKED_BARS
    }
    val granularity = remember(granularityName) {
        WakeWordAnalyticsGranularity.entries.firstOrNull { it.name == granularityName }
            ?: WakeWordAnalyticsGranularity.DAILY
    }

    // Resolve active color palette (first series uses theme primary for seamless palette harmony)
    val primaryColor = MaterialTheme.colorScheme.primary
    val seriesColors = remember(primaryColor, snapshot.series) {
        snapshot.series.associate { meta ->
            val color = if (meta.colorIndex == 0) {
                primaryColor
            } else {
                RechartsWakeSeriesPalette[meta.colorIndex % RechartsWakeSeriesPalette.size]
            }
            meta.normalizedKey to color
        }
    }

    // Ensure selectedWakeKey stays valid if series changes
    val activeWakeKey = remember(selectedWakeKey, snapshot.series) {
        selectedWakeKey?.takeIf { key -> snapshot.series.any { it.normalizedKey == key } }
    }

    val visibleSeries: List<WakeWordSeriesMeta> = remember(snapshot.series, activeWakeKey) {
        if (activeWakeKey != null) {
            snapshot.series.filter { it.normalizedKey == activeWakeKey }
        } else {
            snapshot.series.take(6)
        }
    }

    val visibleKeys = remember(visibleSeries) {
        visibleSeries.map { it.normalizedKey }.toSet()
    }

    data class PlotBucketPoint(
        val shortLabel: String,
        val detailLabel: String,
        val totalHits: Int,
        val countsByNormalizedPhrase: Map<String, Int>
    )

    val plotBuckets = remember(snapshot.dailyPoints, snapshot.weeklyPoints, granularity) {
        if (granularity == WakeWordAnalyticsGranularity.WEEKLY && snapshot.weeklyPoints.isNotEmpty()) {
            snapshot.weeklyPoints.map { wk ->
                PlotBucketPoint(
                    shortLabel = wk.weekLabel,
                    detailLabel = wk.rangeLabel,
                    totalHits = wk.totalHits,
                    countsByNormalizedPhrase = wk.countsByNormalizedPhrase
                )
            }
        } else {
            snapshot.dailyPoints.map { pt ->
                PlotBucketPoint(
                    shortLabel = pt.shortLabel,
                    detailLabel = pt.dateLabel,
                    totalHits = pt.totalHits,
                    countsByNormalizedPhrase = pt.countsByNormalizedPhrase
                )
            }
        }
    }

    val bucketCountsForVisible = remember(plotBuckets, activeWakeKey, visibleKeys) {
        plotBuckets.map { pt ->
            if (activeWakeKey != null) {
                pt.countsByNormalizedPhrase[activeWakeKey] ?: 0
            } else if (visibleKeys.isEmpty()) {
                pt.totalHits
            } else {
                pt.countsByNormalizedPhrase
                    .filterKeys { it in visibleKeys }
                    .values
                    .sum()
            }
        }
    }

    val activeTotalHits = remember(bucketCountsForVisible) { bucketCountsForVisible.sum() }
    val activeMaxBucketHits = remember(bucketCountsForVisible, plotBuckets, visibleSeries, chartMode) {
        val rawMax = when (chartMode) {
            Recharts30DayWakeChartMode.STACKED_BARS -> bucketCountsForVisible.maxOrNull() ?: 0
            Recharts30DayWakeChartMode.TREND_LINES -> {
                plotBuckets.maxOfOrNull { pt ->
                    visibleSeries.maxOfOrNull { s -> pt.countsByNormalizedPhrase[s.normalizedKey] ?: 0 } ?: 0
                } ?: 0
            }
        }
        rawMax.coerceAtLeast(4)
    }

    val activeSeriesMeta = remember(snapshot.series, activeWakeKey) {
        activeWakeKey?.let { key -> snapshot.series.firstOrNull { it.normalizedKey == key } }
    }

    val safeBucketIndex = if (granularity == WakeWordAnalyticsGranularity.WEEKLY && snapshot.weeklyPoints.isNotEmpty()) {
        selectedWeekIndex.coerceIn(0, (plotBuckets.size - 1).coerceAtLeast(0))
    } else {
        selectedDayIndex.coerceIn(0, (plotBuckets.size - 1).coerceAtLeast(0))
    }
    val inspectedBucket = plotBuckets.getOrNull(safeBucketIndex)
    val peakBucketIdx = remember(bucketCountsForVisible) {
        bucketCountsForVisible.indices.maxByOrNull { bucketCountsForVisible[it] } ?: 0
    }
    val peakWeekMetaLabel = plotBuckets.getOrNull(peakBucketIdx)?.shortLabel ?: snapshot.peakWeekLabel
    val peakWeekMetaHits = bucketCountsForVisible.getOrNull(peakBucketIdx) ?: snapshot.peakWeekHits

    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.50f)
    val cursorHighlightColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)

    Card(
        modifier = modifier
            .fillMaxWidth()
            .gemiLightBorder(
                surfaceTarget = LightBorderSurfaceTarget.HOME_CARDS,
                cornerRadius = 18.dp
            )
            .testTag("recharts_30d_wake_word_usage_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.28f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.RecordVoiceOver,
                            contentDescription = "30-Day Specific Wake Word Analytics",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "30-Day Specific Wake Word Usage",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (granularity == WakeWordAnalyticsGranularity.WEEKLY) {
                                "Recharts weekly activation trends (30D) • Tap any week or phrase"
                            } else {
                                "Recharts 30-day daily frequency • Tap any day or phrase"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.78f)
                ) {
                    Text(
                        text = "$activeTotalHits / 30D",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        ),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                            .testTag("recharts_30d_wake_total_badge")
                    )
                }
            }

            // Summary KPI Row (30D Hits, Top/Selected Wake Word, Peak Day/Week)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val weekCount = plotBuckets.size.coerceAtLeast(1)
                Wake30DayMiniStatTile(
                    label = if (activeSeriesMeta != null) "Phrase Hits" else "30D Wake Hits",
                    value = "$activeTotalHits",
                    subtext = if (granularity == WakeWordAnalyticsGranularity.WEEKLY) {
                        String.format(Locale.US, "%.1f / wk avg", activeTotalHits.toFloat() / weekCount.toFloat())
                    } else {
                        String.format(Locale.US, "%.1f / day avg", activeTotalHits / 30f)
                    },
                    modifier = Modifier.weight(1f),
                    testTag = "wake_30d_kpi_hits"
                )
                Wake30DayMiniStatTile(
                    label = if (activeSeriesMeta != null) "Success Rate" else "Top Wake Word",
                    value = if (activeSeriesMeta != null) {
                        String.format(Locale.US, "%.0f%%", activeSeriesMeta.successRatePct)
                    } else {
                        snapshot.topWakeWord
                    },
                    subtext = if (activeSeriesMeta != null) {
                        "${activeSeriesMeta.activeDaysCount}/30 active days"
                    } else {
                        "${snapshot.activeWakeWordsCount} active phrases"
                    },
                    modifier = Modifier.weight(1f),
                    testTag = "wake_30d_kpi_top"
                )
                Wake30DayMiniStatTile(
                    label = if (granularity == WakeWordAnalyticsGranularity.WEEKLY) "Peak Week" else "Peak Day",
                    value = if (granularity == WakeWordAnalyticsGranularity.WEEKLY) {
                        peakWeekMetaLabel
                    } else {
                        activeSeriesMeta?.peakDayLabel ?: snapshot.peakDayLabel
                    },
                    subtext = if (granularity == WakeWordAnalyticsGranularity.WEEKLY) {
                        "$peakWeekMetaHits hits"
                    } else {
                        "${activeSeriesMeta?.peakDayHits ?: snapshot.peakDayHits} hits"
                    },
                    modifier = Modifier.weight(1f),
                    testTag = "wake_30d_kpi_peak"
                )
            }

            // Granularity (Daily vs Weekly) + Chart Mode Switcher (Stacked Bars vs Trend Lines) + Export Action
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                WakeWordAnalyticsGranularity.entries.forEach { grain ->
                    val isGrainSelected = granularity == grain
                    FilterChip(
                        selected = isGrainSelected,
                        onClick = { granularityName = grain.name },
                        label = {
                            Text(
                                text = grain.displayLabel,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = if (isGrainSelected) FontWeight.Bold else FontWeight.Medium
                                )
                            )
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("wake_30d_granularity_${grain.name.lowercase(Locale.US)}")
                    )
                }

                Recharts30DayWakeChartMode.entries.forEach { mode ->
                    val isSelected = chartMode == mode
                    FilterChip(
                        selected = isSelected,
                        onClick = { chartModeName = mode.name },
                        label = {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                )
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = if (mode == Recharts30DayWakeChartMode.STACKED_BARS) {
                                    Icons.Default.BarChart
                                } else {
                                    Icons.Default.Timeline
                                },
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("wake_30d_mode_${mode.name.lowercase(Locale.US)}")
                    )
                }

                if (onOpenExport != null) {
                    FilledTonalButton(
                        onClick = { onOpenExport(activeWakeKey) },
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("wake_30d_export_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Export",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                }
            }

            // Specific Wake Word Filter Chips
            if (snapshot.series.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.testTag("wake_30d_phrase_filter_row")
                ) {
                    FilterChip(
                        selected = activeWakeKey == null,
                        onClick = { selectedWakeKey = null },
                        label = { Text("All Wake Words (${snapshot.totalWakeHits30d})") },
                        leadingIcon = if (activeWakeKey == null) {
                            {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        } else null,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("wake_30d_filter_all")
                    )

                    snapshot.series.forEach { meta ->
                        val isSelected = activeWakeKey == meta.normalizedKey
                        val seriesColor = seriesColors[meta.normalizedKey] ?: primaryColor
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                selectedWakeKey = if (isSelected) null else meta.normalizedKey
                            },
                            label = {
                                Text(
                                    text = "${meta.phrase} (${meta.totalHits30d})",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            leadingIcon = {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(seriesColor)
                                )
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("wake_30d_filter_phrase_${meta.normalizedKey.replace(" ", "_")}")
                        )
                    }
                }
            }

            // Recharts 30-Day Plot Area
            if (snapshot.totalWakeHits30d == 0) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("wake_30d_empty_state")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.RecordVoiceOver,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp)
                        )
                        Text(
                            text = "No wake-word triggers in the last 30 days",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = "Say \"Hey Gemi\" or any custom chat wake phrase to chart 30-day usage frequency here.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 8.dp, end = 10.dp, top = 10.dp, bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(190.dp),
                            verticalAlignment = Alignment.Bottom
                        ) {
                            // YAxis tick column
                            Column(
                                modifier = Modifier
                                    .width(26.dp)
                                    .fillMaxHeight()
                                    .padding(top = 8.dp, bottom = 8.dp),
                                verticalArrangement = Arrangement.SpaceBetween,
                                horizontalAlignment = Alignment.End
                            ) {
                                Text(
                                    text = activeMaxBucketHits.toString(),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 9.sp,
                                        fontFamily = FontFamily.Monospace
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = (activeMaxBucketHits / 2).toString(),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 9.sp,
                                        fontFamily = FontFamily.Monospace
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "0",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontSize = 9.sp,
                                        fontFamily = FontFamily.Monospace
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            Spacer(modifier = Modifier.width(6.dp))

                            // Interactive Daily / Weekly Recharts Canvas
                            val bucketCount = plotBuckets.size.coerceAtLeast(1)
                            Canvas(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .semantics {
                                        contentDescription = "Recharts ${granularity.displayLabel.lowercase(Locale.US)} wake word usage chart showing $activeTotalHits triggers"
                                    }
                                    .pointerInput(plotBuckets, visibleSeries, chartMode, granularity) {
                                        detectTapGestures { offset ->
                                            if (size.width <= 0) return@detectTapGestures
                                            val padX = 6.dp.toPx()
                                            val plotW = (size.width - padX * 2f).coerceAtLeast(10f)
                                            val relX = ((offset.x - padX) / plotW).coerceIn(0f, 0.9999f)
                                            val tappedIdx = (relX * bucketCount).toInt().coerceIn(0, bucketCount - 1)
                                            if (granularity == WakeWordAnalyticsGranularity.WEEKLY) {
                                                selectedWeekIndex = tappedIdx
                                            } else {
                                                selectedDayIndex = tappedIdx
                                            }
                                        }
                                    }
                                    .testTag("recharts_30d_wake_canvas")
                            ) {
                                val w = size.width
                                val h = size.height
                                if (w <= 8f || h <= 8f) return@Canvas
                                val padX = 6.dp.toPx()
                                val padY = 10.dp.toPx()
                                val plotW = (w - padX * 2f).coerceAtLeast(10f)
                                val plotH = (h - padY * 2f).coerceAtLeast(10f)
                                val dashEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)

                                // CartesianGrid dashed horizontal lines
                                val gridRows = 4
                                for (r in 0..gridRows) {
                                    val gy = padY + (plotH / gridRows) * r
                                    drawLine(
                                        color = gridColor,
                                        start = Offset(padX, gy),
                                        end = Offset(padX + plotW, gy),
                                        strokeWidth = 1.dp.toPx(),
                                        pathEffect = if (r == gridRows) null else dashEffect
                                    )
                                }

                                val slotW = plotW / bucketCount.toFloat()

                                // Highlight cursor column for inspected bucket
                                val cursorLeft = padX + safeBucketIndex * slotW
                                drawRoundRect(
                                    color = cursorHighlightColor,
                                    topLeft = Offset(cursorLeft, padY),
                                    size = Size(slotW.coerceAtLeast(4f), plotH),
                                    cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                                )

                                if (chartMode == Recharts30DayWakeChartMode.STACKED_BARS) {
                                    val barW = if (granularity == WakeWordAnalyticsGranularity.WEEKLY) {
                                        (slotW * 0.56f).coerceIn(10.dp.toPx(), 32.dp.toPx())
                                    } else {
                                        (slotW * 0.66f).coerceIn(3.dp.toPx(), 14.dp.toPx())
                                    }
                                    plotBuckets.forEachIndexed { idx, pt ->
                                        val cx = padX + (idx + 0.5f) * slotW
                                        var currentBottomY = padY + plotH
                                        val activeSlices = visibleSeries.mapNotNull { meta ->
                                            val count = pt.countsByNormalizedPhrase[meta.normalizedKey] ?: 0
                                            if (count > 0) meta to count else null
                                        }
                                        activeSlices.forEachIndexed { sliceIdx, (meta, count) ->
                                            val segH = ((count.toFloat() / activeMaxBucketHits.toFloat()) * plotH)
                                                .coerceAtLeast(3.dp.toPx())
                                            val segTop = (currentBottomY - segH).coerceAtLeast(padY)
                                            val actualH = (currentBottomY - segTop).coerceAtLeast(1f)
                                            val color = seriesColors[meta.normalizedKey] ?: primaryColor
                                            val isTopSlice = sliceIdx == activeSlices.lastIndex
                                            val corner = if (isTopSlice) CornerRadius(3.dp.toPx(), 3.dp.toPx()) else CornerRadius.Zero
                                            drawRoundRect(
                                                color = if (idx == safeBucketIndex) color else color.copy(alpha = 0.86f),
                                                topLeft = Offset(cx - barW / 2f, segTop),
                                                size = Size(barW, actualH),
                                                cornerRadius = corner
                                            )
                                            currentBottomY = segTop
                                        }
                                    }
                                } else {
                                    // Recharts Trend Lines (smooth monotone cubic curves per wake word)
                                    visibleSeries.forEach { meta ->
                                        val color = seriesColors[meta.normalizedKey] ?: primaryColor
                                        val points = plotBuckets.mapIndexed { idx, pt ->
                                            val count = pt.countsByNormalizedPhrase[meta.normalizedKey] ?: 0
                                            val x = padX + (idx + 0.5f) * slotW
                                            val y = padY + plotH * (1f - (count.toFloat() / activeMaxBucketHits.toFloat()).coerceIn(0f, 1f))
                                            Offset(x, y) to count
                                        }

                                        if (points.size >= 2) {
                                            val linePath = Path().apply {
                                                moveTo(points.first().first.x, points.first().first.y)
                                                for (i in 0 until points.lastIndex) {
                                                    val p0 = points[i].first
                                                    val p1 = points[i + 1].first
                                                    val midX = (p0.x + p1.x) / 2f
                                                    cubicTo(midX, p0.y, midX, p1.y, p1.x, p1.y)
                                                }
                                            }
                                            if (visibleSeries.size == 1) {
                                                val areaPath = Path().apply {
                                                    addPath(linePath)
                                                    lineTo(points.last().first.x, padY + plotH)
                                                    lineTo(points.first().first.x, padY + plotH)
                                                    close()
                                                }
                                                drawPath(
                                                    path = areaPath,
                                                    brush = Brush.verticalGradient(
                                                        listOf(color.copy(alpha = 0.26f), Color.Transparent)
                                                    )
                                                )
                                            }
                                            drawPath(
                                                path = linePath,
                                                color = color,
                                                style = Stroke(
                                                    width = 2.3.dp.toPx(),
                                                    cap = StrokeCap.Round,
                                                    join = StrokeJoin.Round
                                                )
                                            )
                                        }

                                        points.forEachIndexed { idx, (pt, count) ->
                                            if (count > 0 || idx == safeBucketIndex) {
                                                val isSel = idx == safeBucketIndex
                                                drawCircle(
                                                    color = Color.White,
                                                    radius = if (isSel) 5.dp.toPx() else 3.2.dp.toPx(),
                                                    center = pt
                                                )
                                                drawCircle(
                                                    color = color,
                                                    radius = if (isSel) 3.6.dp.toPx() else 2.2.dp.toPx(),
                                                    center = pt
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Sparse XAxis ticks across 30 days or all weekly buckets
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 32.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            val tickIndices = remember(plotBuckets, granularity) {
                                if (granularity == WakeWordAnalyticsGranularity.DAILY && plotBuckets.size >= 30) {
                                    listOf(0, 9, 19, 29)
                                } else {
                                    plotBuckets.indices.toList()
                                }
                            }
                            tickIndices.forEach { idx ->
                                val pt = plotBuckets.getOrNull(idx)
                                if (pt != null) {
                                    Text(
                                        text = pt.shortLabel,
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                        color = if (idx == safeBucketIndex) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        fontWeight = if (idx == safeBucketIndex) FontWeight.Bold else FontWeight.Normal,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }

                // Interactive Recharts Tooltip Card for Inspected Day / Week (with >=48dp prev/next steppers)
                if (inspectedBucket != null) {
                    val bucketVisiblePairs = visibleSeries.mapNotNull { meta ->
                        val count = inspectedBucket.countsByNormalizedPhrase[meta.normalizedKey] ?: 0
                        if (count > 0 || activeWakeKey != null) meta to count else null
                    }
                    val inspectedBucketTotal = bucketCountsForVisible.getOrElse(safeBucketIndex) { 0 }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.42f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("recharts_30d_wake_tooltip")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            IconButton(
                                onClick = {
                                    val prevIdx = (safeBucketIndex - 1).coerceAtLeast(0)
                                    if (granularity == WakeWordAnalyticsGranularity.WEEKLY) {
                                        selectedWeekIndex = prevIdx
                                    } else {
                                        selectedDayIndex = prevIdx
                                    }
                                },
                                enabled = safeBucketIndex > 0,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("wake_30d_prev_day_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                    contentDescription = "Inspect previous interval"
                                )
                            }

                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "${inspectedBucket.shortLabel} (${inspectedBucket.detailLabel}) • $inspectedBucketTotal wake hits",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val breakdownText = if (bucketVisiblePairs.isEmpty()) {
                                    if (granularity == WakeWordAnalyticsGranularity.WEEKLY) {
                                        "No wake triggers recorded during this week"
                                    } else {
                                        "No wake triggers recorded on this day"
                                    }
                                } else {
                                    bucketVisiblePairs.joinToString(" • ") { (meta, count) ->
                                        "${meta.phrase}: $count"
                                    }
                                }
                                Text(
                                    text = breakdownText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            IconButton(
                                onClick = {
                                    val nextIdx = (safeBucketIndex + 1).coerceAtMost(plotBuckets.lastIndex.coerceAtLeast(0))
                                    if (granularity == WakeWordAnalyticsGranularity.WEEKLY) {
                                        selectedWeekIndex = nextIdx
                                    } else {
                                        selectedDayIndex = nextIdx
                                    }
                                },
                                enabled = safeBucketIndex < plotBuckets.lastIndex,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("wake_30d_next_day_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = "Inspect next interval"
                                )
                            }
                        }
                    }
                }
            }

            // Ranked Specific Wake Word 30-Day Breakdown List
            if (snapshot.series.isNotEmpty()) {
                val maxSeriesHits = (snapshot.series.maxOfOrNull { it.totalHits30d } ?: 1).coerceAtLeast(1)
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.testTag("wake_30d_series_breakdown_list")
                ) {
                    Text(
                        text = "Specific Wake Word Breakdown (30D)",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    snapshot.series.forEach { meta ->
                        val color = seriesColors[meta.normalizedKey] ?: primaryColor
                        val barFraction = if (meta.totalHits30d > 0) {
                            (meta.totalHits30d.toFloat() / maxSeriesHits.toFloat()).coerceIn(0.06f, 1f)
                        } else {
                            0f
                        }
                        val isFocused = activeWakeKey == null || activeWakeKey == meta.normalizedKey
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("wake_30d_series_row_${meta.normalizedKey.replace(" ", "_")}"),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(9.dp)
                                            .clip(CircleShape)
                                            .background(if (isFocused) color else color.copy(alpha = 0.35f))
                                    )
                                    Text(
                                        text = meta.phrase,
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = if (isFocused) {
                                            MaterialTheme.colorScheme.onSurface
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = "${meta.totalHits30d} hits (${meta.sharePct.roundToInt()}%) • Peak ${meta.peakDayLabel}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = if (meta.totalHits30d > 0) color else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                            Canvas(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                            ) {
                                drawRoundRect(
                                    color = gridColor.copy(alpha = 0.25f),
                                    size = size,
                                    cornerRadius = CornerRadius(size.height / 2f, size.height / 2f)
                                )
                                if (barFraction > 0f) {
                                    drawRoundRect(
                                        color = if (isFocused) color else color.copy(alpha = 0.35f),
                                        size = Size(size.width * barFraction, size.height),
                                        cornerRadius = CornerRadius(size.height / 2f, size.height / 2f)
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

@Composable
private fun Wake30DayMiniStatTile(
    label: String,
    value: String,
    subtext: String,
    testTag: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.testTag(testTag),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtext,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
