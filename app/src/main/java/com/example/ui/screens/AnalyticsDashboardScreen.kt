package com.example.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DataObject
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.analytics.AnalyticsCategoryFilter
import com.example.analytics.AnalyticsDashboardSnapshot
import com.example.analytics.AnalyticsItemMetric
import com.example.analytics.AnalyticsTimeRange
import com.example.analytics.AnalyticsTrendPoint
import com.example.analytics.AnalyticsTriggerCategory
import com.example.analytics.AssistantEngagementMetrics
import com.example.analytics.WakeAndCommandAnalyticsManager
import com.example.analytics.WakeSamplingBatteryAnalyticsManager
import com.example.analytics.WakeWord30DayUsageSnapshot
import com.example.haptics.LightBorderSurfaceTarget
import com.example.ui.SessionStatisticsUiState
import com.example.ui.components.PersistentWakeBatteryMiniWidget
import com.example.ui.components.Recharts24hVsPreviousWeekBatteryCard
import com.example.ui.components.Recharts30DayWakeWordUsageCard
import com.example.ui.components.RechartsFrequencyVsDrainChartCard
import com.example.ui.components.RechartsSevenDayBatteryTrendCard
import com.example.ui.components.WakeBatteryLogExportCard
import com.example.ui.components.WakeBatteryOptimizationOverlayModal
import com.example.ui.components.WakeBatteryThresholdAlertCard
import com.example.ui.components.WeeklyBatterySavingsSummaryCard
import com.example.ui.components.gemiLightBorder
import com.example.ui.components.TopBarClockTrackerDrawerButton
import com.example.ui.components.TopBarLeftNavDrawerButton
import com.example.util.AppSettingsManager
import com.example.util.GemiReportFormat
import com.example.util.LatencyTelemetryTracker
import com.example.util.MultiFormatReportExporter
import com.example.voice.WakeWordVoiceService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * #2 Wake Word & Voice Command Analytics Dashboard Screen.
 * Renders native Jetpack Compose Canvas charts styled after Recharts (dashed gridlines,
 * rounded frequency bars, smooth Bezier success-rate overlay, interactive tap tooltips, legend),
 * with adaptive 2-pane layout on Lenovo IdeaTab Gen 2 (`>= 600.dp`) and single-column layout
 * on Galaxy Note 20 5G, plus Copy/Share/Save-As in JSON, MD, TXT, DOC, and PDF.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AnalyticsDashboardScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    sessionStatisticsState: SessionStatisticsUiState? = null,
    knownWakeWords: List<String> = emptyList()
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(context) {
        AppSettingsManager.ensureInitialized(context)
        WakeAndCommandAnalyticsManager.ensureInitialized(context)
        WakeSamplingBatteryAnalyticsManager.ensureInitialized(context)
    }

    val allEvents by WakeAndCommandAnalyticsManager.events.collectAsStateWithLifecycle()
    val recentCommands by WakeAndCommandAnalyticsManager.recent20Commands.collectAsStateWithLifecycle()
    val latencyMetrics by LatencyTelemetryTracker.metrics.collectAsStateWithLifecycle()
    val batteryIntervals by WakeSamplingBatteryAnalyticsManager.intervals.collectAsStateWithLifecycle()
    val livePowerSnapshot by WakeSamplingBatteryAnalyticsManager.liveSnapshot.collectAsStateWithLifecycle()
    val adaptiveMode by AppSettingsManager.adaptiveSamplingModeState.collectAsStateWithLifecycle()
    val adaptiveSensitivity by AppSettingsManager.adaptiveBackgroundSensitivityThresholdState.collectAsStateWithLifecycle()
    val aggressiveSampling by AppSettingsManager.aggressiveBackgroundSamplingEnabledState.collectAsStateWithLifecycle()
    val adaptivePaused by AppSettingsManager.adaptiveBackgroundSamplingPausedState.collectAsStateWithLifecycle()
    val sixHourThresh by AppSettingsManager.sixHourBatteryAlertThresholdPctState.collectAsStateWithLifecycle()
    val dailyThresh by AppSettingsManager.dailyBatteryDrainThresholdPctState.collectAsStateWithLifecycle()
    val softNotifEnabled by AppSettingsManager.softPowerThresholdNotificationEnabledState.collectAsStateWithLifecycle()
    val softNotifThresh by AppSettingsManager.softPowerNotificationThresholdPctState.collectAsStateWithLifecycle()
    val smartSaverThrottled by WakeWordVoiceService.smartBatterySaverActiveThrottle.collectAsStateWithLifecycle()
    val isAppInBackground by WakeWordVoiceService.isAppInBackground.collectAsStateWithLifecycle()
    val isScreenInteractive by WakeWordVoiceService.isDeviceScreenInteractive.collectAsStateWithLifecycle()

    var selectedTimeRangeName by rememberSaveable { mutableStateOf(AnalyticsTimeRange.LAST_30_DAYS.name) }
    var selectedCategoryName by rememberSaveable { mutableStateOf(AnalyticsCategoryFilter.ALL.name) }
    var selectedExportFormatName by rememberSaveable { mutableStateOf(GemiReportFormat.JSON.name) }
    var selectedBarIndex by remember { mutableStateOf<Int?>(null) }
    var showBatteryOptimizationOverlay by rememberSaveable { mutableStateOf(false) }
    var showWakeWordExportDialog by rememberSaveable { mutableStateOf(false) }
    var wakeWordExportSelectedPhraseKey by rememberSaveable { mutableStateOf<String?>(null) }
    var wakeWordExportFormatName by rememberSaveable { mutableStateOf(GemiReportFormat.JSON.name) }
    var pendingWakeWordSaveFormatName by rememberSaveable { mutableStateOf(GemiReportFormat.JSON.name) }
    var summaryRefreshTick by remember { mutableStateOf(0) }

    val timeRange = remember(selectedTimeRangeName) {
        AnalyticsTimeRange.entries.firstOrNull { it.name == selectedTimeRangeName } ?: AnalyticsTimeRange.LAST_30_DAYS
    }
    val categoryFilter = remember(selectedCategoryName) {
        AnalyticsCategoryFilter.entries.firstOrNull { it.name == selectedCategoryName } ?: AnalyticsCategoryFilter.ALL
    }
    val exportFormat = remember(selectedExportFormatName) {
        GemiReportFormat.entries.firstOrNull { it.name == selectedExportFormatName } ?: GemiReportFormat.JSON
    }

    val batteryDashboardState = remember(
        batteryIntervals,
        livePowerSnapshot,
        adaptiveMode,
        adaptiveSensitivity,
        aggressiveSampling,
        adaptivePaused,
        sixHourThresh,
        dailyThresh,
        softNotifEnabled,
        softNotifThresh,
        smartSaverThrottled,
        isAppInBackground,
        isScreenInteractive,
        summaryRefreshTick
    ) {
        WakeSamplingBatteryAnalyticsManager.buildDashboardState(context)
    }

    val batteryPdfReportDoc = remember(batteryDashboardState) {
        WakeSamplingBatteryAnalyticsManager.buildBatterySamplingReportDocument(batteryDashboardState)
    }
    val quickDownloadPdfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(GemiReportFormat.PDF.mimeType)
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    MultiFormatReportExporter.writeReportToUri(
                        context = context,
                        targetUri = uri,
                        format = GemiReportFormat.PDF,
                        document = batteryPdfReportDoc
                    )
                }
                MultiFormatReportExporter.showSaveResultToast(context, res)
            }
        }
    }

    val engagementMetrics = remember(sessionStatisticsState, latencyMetrics, allEvents) {
        val stats = sessionStatisticsState
        val keywordHits = allEvents.count { it.category == AnalyticsTriggerCategory.KEYWORD }
        val totalSessions = stats?.allTimeSessionsCount ?: 0
        val wakeSessions = stats?.allTimeWakeTriggeredSessionsCount ?: 0
        val sharePct = if (totalSessions > 0) (wakeSessions * 100f) / totalSessions else 0f
        val trackedMinutes = ((stats?.allTimeTrackedSeconds ?: 0L) / 60L).coerceAtLeast(0L)
        AssistantEngagementMetrics(
            totalSessions = totalSessions,
            wakeTriggeredSessions = wakeSessions,
            wakeSessionSharePct = sharePct,
            totalMessages = stats?.allTimeMessagesCount ?: 0,
            trackedMinutes = trackedMinutes,
            avgWakeDetectionMs = latencyMetrics.wakeDetectionLatencyMs,
            avgResponseTtftMs = latencyMetrics.geminiTtftMs,
            activeAudioRoute = latencyMetrics.activeAudioInputRoute,
            keywordHitCount = keywordHits,
            peakUsageSlot = stats?.peakHeatmapSlotLabel ?: "No peak slot yet"
        )
    }

    val snapshot: AnalyticsDashboardSnapshot = remember(allEvents, recentCommands, timeRange, categoryFilter, engagementMetrics) {
        WakeAndCommandAnalyticsManager.buildDashboardSnapshot(
            timeRange = timeRange,
            categoryFilter = categoryFilter,
            eventsOverride = allEvents,
            commandsOverride = recentCommands,
            engagementMetrics = engagementMetrics
        )
    }

    val keywordUsageSnapshot: AnalyticsDashboardSnapshot = remember(allEvents, recentCommands, timeRange, engagementMetrics) {
        WakeAndCommandAnalyticsManager.buildDashboardSnapshot(
            timeRange = timeRange,
            categoryFilter = AnalyticsCategoryFilter.KEYWORDS,
            eventsOverride = allEvents,
            commandsOverride = recentCommands,
            engagementMetrics = engagementMetrics
        )
    }

    val wakeWord30DaySnapshot = remember(allEvents, knownWakeWords) {
        WakeAndCommandAnalyticsManager.buildLast30DaysWakeWordUsageSnapshot(
            eventsOverride = allEvents,
            knownWakeWords = knownWakeWords
        )
    }

    val wakeWordExportFormats = remember {
        listOf(GemiReportFormat.JSON, GemiReportFormat.CSV, GemiReportFormat.PDF)
    }
    val wakeWordExportFormat = remember(wakeWordExportFormatName) {
        wakeWordExportFormats.firstOrNull { it.name == wakeWordExportFormatName } ?: GemiReportFormat.JSON
    }
    val wakeWordExportDoc = remember(wakeWord30DaySnapshot, wakeWordExportSelectedPhraseKey) {
        WakeAndCommandAnalyticsManager.buildWakeWordUsageReportDocument(
            wakeWord30DaySnapshot = wakeWord30DaySnapshot,
            selectedPhraseKey = wakeWordExportSelectedPhraseKey
        )
    }
    val wakeWordSaveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
        if (uri != null) {
            val fmt = wakeWordExportFormats.firstOrNull { it.name == pendingWakeWordSaveFormatName }
                ?: wakeWordExportFormat
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    MultiFormatReportExporter.writeReportToUri(
                        context = context,
                        targetUri = uri,
                        format = fmt,
                        document = wakeWordExportDoc
                    )
                }
                MultiFormatReportExporter.showSaveResultToast(context, res)
            }
        }
    }

    val reportDoc = remember(snapshot, wakeWord30DaySnapshot) {
        WakeAndCommandAnalyticsManager.buildAnalyticsReportDocument(
            snapshot = snapshot,
            wakeWord30DaySnapshot = wakeWord30DaySnapshot
        )
    }

    val saveLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(exportFormat.mimeType)
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    MultiFormatReportExporter.writeReportToUri(
                        context = context,
                        targetUri = uri,
                        format = exportFormat,
                        document = reportDoc
                    )
                }
                MultiFormatReportExporter.showSaveResultToast(context, res)
            }
        }
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .testTag("analytics_dashboard_screen"),
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Voice Analytics",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Frequency & success telemetry",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = {
                    val view = androidx.compose.ui.platform.LocalView.current
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TopBarLeftNavDrawerButton()
                        IconButton(
                            onClick = {
                                com.example.haptics.HapticFeedbackManager.triggerUiGestureTick(
                                    context = context,
                                    constantKind = com.example.haptics.HapticConstantKind.CLOCK_TICK,
                                    triggerLabel = "Analytics Back Navigation",
                                    view = view
                                )
                                onBack()
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("analytics_dashboard_back_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back from Analytics Dashboard"
                            )
                        }
                    }
                },
                actions = {
                    FilledTonalButton(
                        onClick = {
                            wakeWordExportSelectedPhraseKey = null
                            showWakeWordExportDialog = true
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .padding(end = 4.dp)
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("analytics_top_export_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = "Export Wake Word Usage Data",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Export",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1
                        )
                    }
                    TopBarClockTrackerDrawerButton()
                }
            )
        }
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val isCompactLandscape = com.example.ui.components.isCompactPhoneLandscape(maxWidth, maxHeight)
            val isTabletExpanded = com.example.ui.components.isTrueTabletViewport(maxWidth, maxHeight) ||
                (isCompactLandscape && maxWidth >= 700.dp)

            Column(modifier = Modifier.fillMaxSize()) {
                if (!isCompactLandscape) {
                    // #1 Persistent Live Wake Battery Mini-Widget pinned across scroll on spacious viewports
                    PersistentWakeBatteryMiniWidget(
                        livePower = batteryDashboardState.livePower,
                        onOpenOverlay = { showBatteryOptimizationOverlay = true },
                        onDownloadPdfReport = {
                            quickDownloadPdfLauncher.launch(
                                MultiFormatReportExporter.buildSuggestedFileName("gemi_wake_battery_report", GemiReportFormat.PDF)
                            )
                        },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .testTag("analytics_dashboard_list"),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                if (isCompactLandscape) {
                    item(key = "analytics_landscape_battery_widget") {
                        PersistentWakeBatteryMiniWidget(
                            livePower = batteryDashboardState.livePower,
                            onOpenOverlay = { showBatteryOptimizationOverlay = true },
                            onDownloadPdfReport = {
                                quickDownloadPdfLauncher.launch(
                                    MultiFormatReportExporter.buildSuggestedFileName("gemi_wake_battery_report", GemiReportFormat.PDF)
                                )
                            }
                        )
                    }
                }
                // Filter Bar
                item(key = "analytics_filters") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .gemiLightBorder(
                                surfaceTarget = LightBorderSurfaceTarget.HOME_CARDS,
                                cornerRadius = 16.dp
                            ),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                AnalyticsTimeRange.entries.forEach { range ->
                                    FilterChip(
                                        selected = timeRange == range,
                                        onClick = {
                                            selectedTimeRangeName = range.name
                                            selectedBarIndex = null
                                        },
                                        label = { Text(range.displayLabel) },
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("analytics_range_${range.name.lowercase(Locale.US)}")
                                    )
                                }
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                AnalyticsCategoryFilter.entries.forEach { filter ->
                                    FilterChip(
                                        selected = categoryFilter == filter,
                                        onClick = {
                                            selectedCategoryName = filter.name
                                            selectedBarIndex = null
                                        },
                                        label = { Text(filter.displayLabel) },
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("analytics_category_${filter.name.lowercase(Locale.US)}")
                                    )
                                }
                            }
                        }
                    }
                }

                // KPI Summary Cards
                item(key = "analytics_kpis") {
                    AnalyticsKpiRow(snapshot = snapshot)
                }

                // Responsive Chart Area (2-pane on Lenovo IdeaTab Gen 2, stacked on Note 20 5G)
                if (isTabletExpanded) {
                    item(key = "analytics_charts_tablet_row") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            RechartsFrequencyAndSuccessChartCard(
                                items = snapshot.items,
                                selectedBarIndex = selectedBarIndex,
                                onSelectBarIndex = { idx -> selectedBarIndex = idx },
                                modifier = Modifier.weight(1.35f)
                            )
                            RechartsTrendLineChartCard(
                                trendPoints = snapshot.trendPoints,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    item(key = "analytics_30d_wake_word_usage") {
                        Recharts30DayWakeWordUsageCard(
                            snapshot = wakeWord30DaySnapshot,
                            modifier = Modifier.fillMaxWidth(),
                            onOpenExport = { phraseKey ->
                                wakeWordExportSelectedPhraseKey = phraseKey
                                showWakeWordExportDialog = true
                            }
                        )
                    }
                    item(key = "analytics_keyword_engagement_tablet_row") {
                        RechartsKeywordAndEngagementChartCard(
                            snapshot = snapshot,
                            keywordItems = keywordUsageSnapshot.items,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                } else {
                    item(key = "analytics_main_chart") {
                        RechartsFrequencyAndSuccessChartCard(
                            items = snapshot.items,
                            selectedBarIndex = selectedBarIndex,
                            onSelectBarIndex = { idx -> selectedBarIndex = idx },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    item(key = "analytics_30d_wake_word_usage") {
                        Recharts30DayWakeWordUsageCard(
                            snapshot = wakeWord30DaySnapshot,
                            modifier = Modifier.fillMaxWidth(),
                            onOpenExport = { phraseKey ->
                                wakeWordExportSelectedPhraseKey = phraseKey
                                showWakeWordExportDialog = true
                            }
                        )
                    }
                    item(key = "analytics_trend_chart") {
                        RechartsTrendLineChartCard(
                            trendPoints = snapshot.trendPoints,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    item(key = "analytics_keyword_engagement_chart") {
                        RechartsKeywordAndEngagementChartCard(
                            snapshot = snapshot,
                            keywordItems = keywordUsageSnapshot.items,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                // Battery Sampling Overhaul: Alerts (#6/#2A/#6A), 7-Day & 24h vs Prev Week Recharts + Spikes (#8/#3A/#7A/#9A),
                // Weekly Time-of-Day Savings (#3), Frequency vs Drain (#7), & 5-Format/PDF/JSON Battery Log Export (#4/#7/#5A/#8A)
                item(key = "analytics_battery_thresholds") {
                    WakeBatteryThresholdAlertCard(
                        livePower = batteryDashboardState.livePower,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (isTabletExpanded) {
                    item(key = "analytics_battery_charts_tablet_row") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            RechartsSevenDayBatteryTrendCard(
                                trendPoints = batteryDashboardState.sevenDayTrend,
                                modifier = Modifier.weight(1f)
                            )
                            Recharts24hVsPreviousWeekBatteryCard(
                                comparisonPoints = batteryDashboardState.twentyFourHourComparison,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                } else {
                    item(key = "analytics_seven_day_battery_chart") {
                        RechartsSevenDayBatteryTrendCard(
                            trendPoints = batteryDashboardState.sevenDayTrend,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    item(key = "analytics_24h_vs_prev_week_chart") {
                        Recharts24hVsPreviousWeekBatteryCard(
                            comparisonPoints = batteryDashboardState.twentyFourHourComparison,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                item(key = "analytics_weekly_battery_summary") {
                    WeeklyBatterySavingsSummaryCard(
                        summary = batteryDashboardState.weeklySummary,
                        onRefreshSummary = {
                            WakeSamplingBatteryAnalyticsManager.refreshLiveSnapshot(context, evaluateNotifications = false)
                            summaryRefreshTick++
                            Toast.makeText(context, "Weekly battery savings summary updated", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                item(key = "analytics_freq_vs_drain_chart") {
                    RechartsFrequencyVsDrainChartCard(
                        curvePoints = batteryDashboardState.frequencyVsDrainCurve,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                item(key = "analytics_wake_battery_export_toolbar") {
                    WakeBatteryLogExportCard(
                        dashboardState = batteryDashboardState,
                        tagPrefix = "wake_battery",
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                // Multi-Format Export Card (.json, .md, .txt, .doc, .pdf)
                item(key = "analytics_export_toolbar") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .gemiLightBorder(
                                surfaceTarget = LightBorderSurfaceTarget.HOME_CARDS,
                                cornerRadius = 18.dp
                            )
                            .testTag("analytics_export_card"),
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
                                text = "Export & Debug Analytics Report",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                GemiReportFormat.entries.forEach { fmt ->
                                    FilterChip(
                                        selected = exportFormat == fmt,
                                        onClick = { selectedExportFormatName = fmt.name },
                                        label = { Text(".${fmt.extension}") },
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .minimumInteractiveComponentSize()
                                            .testTag("analytics_export_format_${fmt.extension}")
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
                                            format = exportFormat,
                                            document = reportDoc
                                        )
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("analytics_copy_button")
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
                                                    fileNamePrefix = "gemi_analytics",
                                                    format = exportFormat,
                                                    document = reportDoc,
                                                    subject = "Gemi Voice & Wake Analytics (${exportFormat.displayLabel})"
                                                )
                                            }
                                            res.onFailure { err ->
                                                Toast.makeText(
                                                    context,
                                                    "Share failed: ${err.localizedMessage}",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        }
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("analytics_share_button")
                                ) {
                                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Share")
                                }
                                FilledTonalButton(
                                    onClick = {
                                        val suggested = MultiFormatReportExporter.buildSuggestedFileName(
                                            prefix = "gemi_analytics",
                                            format = exportFormat
                                        )
                                        saveLauncher.launch(suggested)
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .defaultMinSize(minHeight = 48.dp)
                                        .minimumInteractiveComponentSize()
                                        .testTag("analytics_save_button")
                                ) {
                                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Save")
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    WakeAndCommandAnalyticsManager.clearAnalyticsEvents(context)
                                    selectedBarIndex = null
                                    Toast.makeText(context, "Analytics events cleared", Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("analytics_clear_button")
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Reset Analytics Counters")
                            }
                        }
                    }
                }

                // Detailed Breakdown Rows
                item(key = "analytics_breakdown_header") {
                    Text(
                        text = "Phrase & Command Breakdown (${snapshot.items.size})",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                if (snapshot.items.isEmpty()) {
                    item(key = "analytics_empty_state") {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("analytics_empty_state")
                        ) {
                            Text(
                                text = "Trigger a wake word or run a voice command to populate live Recharts-style frequency and success rate analytics.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    }
                } else {
                    items(snapshot.items, key = { "${it.category.name}_${it.label}" }) { item ->
                        AnalyticsBreakdownRow(item = item)
                    }
                }
            }
            }

            if (showBatteryOptimizationOverlay) {
                WakeBatteryOptimizationOverlayModal(
                    dashboardState = batteryDashboardState,
                    onDismiss = { showBatteryOptimizationOverlay = false }
                )
            }

            if (showWakeWordExportDialog) {
                WakeWordUsageExportDialog(
                    wakeWord30DaySnapshot = wakeWord30DaySnapshot,
                    selectedPhraseKey = wakeWordExportSelectedPhraseKey,
                    selectedFormat = wakeWordExportFormat,
                    formats = wakeWordExportFormats,
                    onSelectFormat = { fmt -> wakeWordExportFormatName = fmt.name },
                    onSaveToFile = {
                        pendingWakeWordSaveFormatName = wakeWordExportFormat.name
                        val suggested = MultiFormatReportExporter.buildSuggestedFileName(
                            prefix = "gemi_wake_word_usage",
                            format = wakeWordExportFormat
                        )
                        wakeWordSaveLauncher.launch(suggested)
                    },
                    onShareFile = {
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                MultiFormatReportExporter.shareReportFile(
                                    context = context,
                                    fileNamePrefix = "gemi_wake_word_usage",
                                    format = wakeWordExportFormat,
                                    document = wakeWordExportDoc,
                                    subject = "Gemi 30-Day Wake Word Usage (${wakeWordExportFormat.displayLabel})"
                                )
                            }
                            res.onFailure { err ->
                                Toast.makeText(
                                    context,
                                    "Share failed: ${err.localizedMessage}",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    },
                    onCopy = {
                        MultiFormatReportExporter.copyReportToClipboard(
                            context = context,
                            format = wakeWordExportFormat,
                            document = wakeWordExportDoc
                        )
                    },
                    onDismiss = { showWakeWordExportDialog = false }
                )
            }
        }
    }
}

@Composable
private fun AnalyticsKpiRow(snapshot: AnalyticsDashboardSnapshot) {
    val eng = snapshot.engagementMetrics
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AnalyticsKpiTile(
                title = "Total Triggers",
                value = "${snapshot.totalAttempts}",
                subtitle = "${snapshot.totalSuccesses} succeeded",
                modifier = Modifier.weight(1f),
                testTag = "analytics_kpi_total"
            )
            AnalyticsKpiTile(
                title = "Success Rate",
                value = String.format(Locale.US, "%.1f%%", snapshot.overallSuccessRatePct),
                subtitle = "${snapshot.timeRange.displayLabel} window",
                modifier = Modifier.weight(1f),
                testTag = "analytics_kpi_success"
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AnalyticsKpiTile(
                title = "Top Wake Word",
                value = snapshot.topWakePhrase,
                subtitle = "${snapshot.wakeWordEventCount} wake triggers",
                modifier = Modifier.weight(1f),
                testTag = "analytics_kpi_top_wake"
            )
            AnalyticsKpiTile(
                title = "Top Voice Command",
                value = snapshot.topCommand,
                subtitle = "${snapshot.commandEventCount} commands",
                modifier = Modifier.weight(1f),
                testTag = "analytics_kpi_top_command"
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AnalyticsKpiTile(
                title = "Top Keyword",
                value = snapshot.topKeyword,
                subtitle = "${snapshot.keywordEventCount} keyword triggers",
                modifier = Modifier.weight(1f),
                testTag = "analytics_kpi_top_keyword"
            )
            AnalyticsKpiTile(
                title = "Engagement",
                value = "${eng.totalSessions} sess • ${eng.totalMessages} msgs",
                subtitle = "${String.format(Locale.US, "%.0f%%", eng.wakeSessionSharePct)} wake • ${eng.trackedMinutes}m active",
                modifier = Modifier.weight(1f),
                testTag = "analytics_kpi_engagement"
            )
        }
    }
}

@Composable
private fun AnalyticsKpiTile(
    title: String,
    value: String,
    subtitle: String,
    testTag: String,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.testTag(testTag),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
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
                text = value,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Recharts-inspired Compose Canvas Bar + Smooth Line Dual-Series Chart:
 * - Dashed horizontal gridlines (`CartesianGrid` strokeDasharray style)
 * - Rounded top-corner Frequency Bars (`attempts`)
 * - Smooth cubic Bezier Success Rate % overlay line (`#10B981` emerald / `#F59E0B` amber nodes)
 * - Interactive tap tooltip inspecting individual wake phrases or commands
 */
@Composable
private fun RechartsFrequencyAndSuccessChartCard(
    items: List<AnalyticsItemMetric>,
    selectedBarIndex: Int?,
    onSelectBarIndex: (Int?) -> Unit,
    modifier: Modifier = Modifier
) {
    val chartItems = remember(items) { items.take(8) }
    val primaryBarColor = MaterialTheme.colorScheme.primary
    val primaryBarSoft = MaterialTheme.colorScheme.primaryContainer
    val lineColor = Color(0xFF10B981)
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    val selectedIdx = selectedBarIndex?.takeIf { it in chartItems.indices }

    Card(
        modifier = modifier.testTag("recharts_frequency_success_chart_card"),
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
                        text = "Trigger Frequency vs. Success Rate %",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "Tap any bar to inspect phrase hit count & reliability",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    LegendDot(color = primaryBarColor, label = "Freq")
                    LegendDot(color = lineColor, label = "Rate%")
                }
            }

            if (chartItems.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(170.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No trigger frequency data in range",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                val maxAttempts = (chartItems.maxOfOrNull { it.attempts } ?: 1).coerceAtLeast(1)

                Box(modifier = Modifier.fillMaxWidth()) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(190.dp)
                            .pointerInput(chartItems) {
                                detectTapGestures { offset ->
                                    if (chartItems.isEmpty() || size.width <= 0) return@detectTapGestures
                                    val slotW = size.width.toFloat() / chartItems.size
                                    val tapped = (offset.x / slotW).toInt().coerceIn(0, chartItems.lastIndex)
                                    onSelectBarIndex(if (selectedIdx == tapped) null else tapped)
                                }
                            }
                            .testTag("recharts_composed_canvas")
                    ) {
                        val w = size.width
                        val h = size.height
                        if (w <= 4f || h <= 4f) return@Canvas
                        val topPad = 14.dp.toPx()
                        val bottomPad = 10.dp.toPx()
                        val plotH = (h - topPad - bottomPad).coerceAtLeast(10f)

                        // Recharts dashed CartesianGrid lines (0%, 25%, 50%, 75%, 100%)
                        val dashEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                        for (g in 0..4) {
                            val gy = topPad + (plotH * g / 4f)
                            drawLine(
                                color = gridColor,
                                start = Offset(0f, gy),
                                end = Offset(w, gy),
                                strokeWidth = 1.dp.toPx(),
                                pathEffect = dashEffect
                            )
                        }

                        val slotW = w / chartItems.size
                        val barW = (slotW * 0.50f).coerceIn(14f, 44.dp.toPx())
                        val linePoints = mutableListOf<Offset>()

                        chartItems.forEachIndexed { idx, item ->
                            val cx = (idx + 0.5f) * slotW
                            val ratio = (item.attempts.toFloat() / maxAttempts.toFloat()).coerceIn(0f, 1f)
                            val barH = (plotH * ratio).coerceAtLeast(4.dp.toPx())
                            val barTop = topPad + (plotH - barH)
                            val isSelected = selectedIdx == idx

                            if (isSelected) {
                                drawRoundRect(
                                    color = primaryBarSoft.copy(alpha = 0.35f),
                                    topLeft = Offset(idx * slotW + 2f, topPad),
                                    size = Size(slotW - 4f, plotH),
                                    cornerRadius = CornerRadius(10.dp.toPx(), 10.dp.toPx())
                                )
                            }

                            drawRoundRect(
                                brush = Brush.verticalGradient(
                                    listOf(
                                        primaryBarColor,
                                        primaryBarColor.copy(alpha = if (isSelected) 0.92f else 0.70f)
                                    )
                                ),
                                topLeft = Offset(cx - barW / 2f, barTop),
                                size = Size(barW, barH),
                                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
                            )

                            val rateY = topPad + plotH * (1f - (item.successRatePct / 100f).coerceIn(0f, 1f))
                            linePoints.add(Offset(cx, rateY))
                        }

                        // Smooth Recharts monotone-style cubic curve for Success Rate %
                        if (linePoints.size >= 2) {
                            val curve = Path().apply {
                                moveTo(linePoints.first().x, linePoints.first().y)
                                for (i in 0 until linePoints.lastIndex) {
                                    val p0 = linePoints[i]
                                    val p1 = linePoints[i + 1]
                                    val midX = (p0.x + p1.x) / 2f
                                    cubicTo(midX, p0.y, midX, p1.y, p1.x, p1.y)
                                }
                            }
                            drawPath(
                                path = curve,
                                color = lineColor,
                                style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                            )
                        }

                        linePoints.forEachIndexed { idx, pt ->
                            val isSel = selectedIdx == idx
                            drawCircle(
                                color = Color.White,
                                radius = if (isSel) 6.dp.toPx() else 4.dp.toPx(),
                                center = pt
                            )
                            drawCircle(
                                color = lineColor,
                                radius = if (isSel) 4.2.dp.toPx() else 2.8.dp.toPx(),
                                center = pt
                            )
                        }
                    }
                }

                // X-Axis compact labels
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    chartItems.forEach { item ->
                        Text(
                            text = item.shortLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                // Interactive Tooltip Box
                val inspected = selectedIdx?.let { chartItems.getOrNull(it) }
                if (inspected != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("recharts_active_tooltip")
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
                                    text = "${inspected.label} (${inspected.category.label})",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                                )
                                Text(
                                    text = "Attempts: ${inspected.attempts} • Succeeded: ${inspected.successes} • Failed: ${inspected.failures}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = String.format(Locale.US, "%.1f%%", inspected.successRatePct),
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.ExtraBold
                                ),
                                color = lineColor
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RechartsTrendLineChartCard(
    trendPoints: List<AnalyticsTrendPoint>,
    modifier: Modifier = Modifier
) {
    val accent = MaterialTheme.colorScheme.secondary
    val fillStart = accent.copy(alpha = 0.30f)
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)

    Card(
        modifier = modifier.testTag("recharts_trend_chart_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.25f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Daily Success Rate Trend",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
            )
            if (trendPoints.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No daily trend buckets yet",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(150.dp)
                        .testTag("recharts_trend_canvas")
                ) {
                    val w = size.width
                    val h = size.height
                    if (w <= 4f || h <= 4f) return@Canvas
                    val pad = 12.dp.toPx()
                    val plotH = (h - pad * 2f).coerceAtLeast(8f)
                    val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
                    for (g in 0..2) {
                        val y = pad + plotH * g / 2f
                        drawLine(gridColor, Offset(0f, y), Offset(w, y), 1.dp.toPx(), pathEffect = dash)
                    }

                    val pts = trendPoints.mapIndexed { idx, pt ->
                        val x = if (trendPoints.size == 1) w / 2f else (idx.toFloat() / (trendPoints.size - 1)) * w
                        val y = pad + plotH * (1f - (pt.successRatePct / 100f).coerceIn(0f, 1f))
                        Offset(x, y)
                    }

                    if (pts.size >= 2) {
                        val linePath = Path().apply {
                            moveTo(pts.first().x, pts.first().y)
                            for (i in 0 until pts.lastIndex) {
                                val p0 = pts[i]
                                val p1 = pts[i + 1]
                                val mx = (p0.x + p1.x) / 2f
                                cubicTo(mx, p0.y, mx, p1.y, p1.x, p1.y)
                            }
                        }
                        val areaPath = Path().apply {
                            addPath(linePath)
                            lineTo(pts.last().x, pad + plotH)
                            lineTo(pts.first().x, pad + plotH)
                            close()
                        }
                        drawPath(
                            path = areaPath,
                            brush = Brush.verticalGradient(listOf(fillStart, Color.Transparent))
                        )
                        drawPath(
                            path = linePath,
                            color = accent,
                            style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                        )
                    }
                    pts.forEach { pt ->
                        drawCircle(color = Color.White, radius = 4.dp.toPx(), center = pt)
                        drawCircle(color = accent, radius = 2.6.dp.toPx(), center = pt)
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    trendPoints.forEach { pt ->
                        Text(
                            text = pt.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RechartsKeywordAndEngagementChartCard(
    snapshot: AnalyticsDashboardSnapshot,
    keywordItems: List<AnalyticsItemMetric>,
    modifier: Modifier = Modifier
) {
    val eng = snapshot.engagementMetrics
    val topKeywords = remember(keywordItems) { keywordItems.take(5) }
    val maxKeywordHits = (topKeywords.maxOfOrNull { it.attempts } ?: 1).coerceAtLeast(1)
    val keywordBarColor = Color(0xFFF59E0B)
    val wakeColor = MaterialTheme.colorScheme.primary
    val commandColor = Color(0xFF10B981)
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)

    Card(
        modifier = modifier.testTag("recharts_keyword_engagement_chart_card"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(1.dp, keywordBarColor.copy(alpha = 0.30f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Keyword Usage & Assistant Engagement",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        text = "Keyword trigger frequency paired with session & latency telemetry",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LegendDot(color = wakeColor, label = "Wake")
                    LegendDot(color = keywordBarColor, label = "Keyword")
                    LegendDot(color = commandColor, label = "Cmd")
                }
            }

            // Recharts-styled stacked activity mix bar (Wake vs Keyword vs Command)
            val mixTotal = (snapshot.wakeWordEventCount + snapshot.keywordEventCount + snapshot.commandEventCount).coerceAtLeast(1)
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(14.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .testTag("recharts_trigger_mix_bar")
            ) {
                val w = size.width
                val h = size.height
                drawRoundRect(color = gridColor.copy(alpha = 0.25f), size = size, cornerRadius = CornerRadius(h / 2f, h / 2f))
                val wakeW = w * (snapshot.wakeWordEventCount.toFloat() / mixTotal.toFloat())
                val keyW = w * (snapshot.keywordEventCount.toFloat() / mixTotal.toFloat())
                val cmdW = (w - wakeW - keyW).coerceAtLeast(0f)
                if (wakeW > 0f) drawRect(color = wakeColor, topLeft = Offset(0f, 0f), size = Size(wakeW, h))
                if (keyW > 0f) drawRect(color = keywordBarColor, topLeft = Offset(wakeW, 0f), size = Size(keyW, h))
                if (cmdW > 0f) drawRect(color = commandColor, topLeft = Offset(wakeW + keyW, 0f), size = Size(cmdW, h))
            }

            if (topKeywords.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "No keyword usage events recorded in this window yet. Say a configured Keyword Dictionary phrase to chart usage.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    topKeywords.forEach { kw ->
                        val ratio = (kw.attempts.toFloat() / maxKeywordHits.toFloat()).coerceIn(0.06f, 1f)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = kw.label,
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "${kw.attempts} hits (${String.format(Locale.US, "%.0f%%", kw.successRatePct)})",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = keywordBarColor
                                )
                            }
                            Canvas(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(10.dp)
                            ) {
                                drawRoundRect(
                                    color = gridColor.copy(alpha = 0.25f),
                                    size = size,
                                    cornerRadius = CornerRadius(size.height / 2f, size.height / 2f)
                                )
                                drawRoundRect(
                                    brush = Brush.horizontalGradient(
                                        listOf(keywordBarColor.copy(alpha = 0.80f), keywordBarColor)
                                    ),
                                    size = Size(size.width * ratio, size.height),
                                    cornerRadius = CornerRadius(size.height / 2f, size.height / 2f)
                                )
                            }
                        }
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("analytics_engagement_summary_panel")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Sessions: ${eng.totalSessions} total • ${eng.wakeTriggeredSessions} wake-triggered (${String.format(Locale.US, "%.1f%%", eng.wakeSessionSharePct)})",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Text(
                        text = "Messages: ${eng.totalMessages} • Active Time: ${eng.trackedMinutes}m • Peak: ${eng.peakUsageSlot}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Route: ${eng.activeAudioRoute} • Wake Latency: ${eng.avgWakeDetectionMs?.let { "${it}ms" } ?: "n/a"} • Gemini TTFT: ${eng.avgResponseTtftMs?.let { "${it}ms" } ?: "n/a"}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

@Composable
private fun LegendDot(color: Color, label: String) {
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
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun AnalyticsBreakdownRow(item: AnalyticsItemMetric) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("analytics_item_row")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.label,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${item.category.label} • ${item.attempts} attempts (${item.successes} succeeded)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = if (item.successRatePct >= 75f) {
                    Color(0xFF10B981).copy(alpha = 0.16f)
                } else {
                    MaterialTheme.colorScheme.tertiaryContainer
                }
            ) {
                Text(
                    text = String.format(Locale.US, "%.1f%%", item.successRatePct),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold
                    ),
                    color = if (item.successRatePct >= 75f) Color(0xFF047857) else MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WakeWordUsageExportDialog(
    wakeWord30DaySnapshot: WakeWord30DayUsageSnapshot,
    selectedPhraseKey: String?,
    selectedFormat: GemiReportFormat,
    formats: List<GemiReportFormat>,
    onSelectFormat: (GemiReportFormat) -> Unit,
    onSaveToFile: () -> Unit,
    onShareFile: () -> Unit,
    onCopy: () -> Unit,
    onDismiss: () -> Unit
) {
    val activePhraseLabel = remember(wakeWord30DaySnapshot, selectedPhraseKey) {
        val clean = selectedPhraseKey?.trim()?.lowercase(Locale.US)
        wakeWord30DaySnapshot.series.firstOrNull { it.normalizedKey == clean }?.phrase ?: "All Wake Words"
    }
    val formatDescription = when (selectedFormat) {
        GemiReportFormat.JSON -> "Structured JSON with 30-day totals, success rates, and daily timeline counts."
        GemiReportFormat.CSV -> "Spreadsheet-ready CSV table with wake-word summaries and daily hit counts."
        GemiReportFormat.PDF -> "Formatted printable PDF report of specific wake-word frequency and reliability."
        else -> "Structured wake-word analytics report."
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier
            .widthIn(max = 520.dp)
            .testTag("wake_word_export_dialog"),
        icon = {
            Icon(
                imageVector = Icons.Default.Download,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        },
        title = {
            Text(
                text = "Export Wake Word Usage",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Scope: $activePhraseLabel (Last ${wakeWord30DaySnapshot.windowDays} Days)",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${wakeWord30DaySnapshot.totalWakeHits30d} wake hits • ${wakeWord30DaySnapshot.activeWakeWordsCount} active phrases • Peak ${wakeWord30DaySnapshot.peakDayLabel}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("wake_word_export_summary")
                        )
                    }
                }

                Text(
                    text = "Select Export Format",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    formats.forEach { fmt ->
                        val icon = when (fmt) {
                            GemiReportFormat.JSON -> Icons.Default.DataObject
                            GemiReportFormat.CSV -> Icons.Default.TableChart
                            else -> Icons.Default.Description
                        }
                        FilterChip(
                            selected = selectedFormat == fmt,
                            onClick = { onSelectFormat(fmt) },
                            leadingIcon = {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = {
                                Text(
                                    text = fmt.displayLabel,
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                                )
                            },
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("wake_word_export_format_${fmt.extension}")
                        )
                    }
                }

                Text(
                    text = formatDescription,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onSaveToFile,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("wake_word_export_save_button")
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Save", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onShareFile,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("wake_word_export_share_button")
                    ) {
                        Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Share", maxLines = 1)
                    }
                }

                OutlinedButton(
                    onClick = onCopy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("wake_word_export_copy_button")
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Copy ${selectedFormat.displayLabel} to Clipboard")
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("wake_word_export_close_button")
            ) {
                Text("Close")
            }
        }
    )
}
