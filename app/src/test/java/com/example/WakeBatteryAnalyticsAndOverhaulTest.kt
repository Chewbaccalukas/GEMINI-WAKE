package com.example

import android.Manifest
import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.analytics.WakeAndCommandAnalyticsManager
import com.example.analytics.WakeSamplingBatteryAnalyticsManager
import com.example.ui.components.AdaptiveSamplingSettingsCard
import com.example.ui.diagnostics.UiRoutingDiagnosticScanner
import com.example.ui.screens.AnalyticsDashboardScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AdaptiveSamplingMode
import com.example.util.AppSettingsManager
import com.example.util.GemiReportFormat
import com.example.util.MultiFormatReportExporter
import com.example.util.ReplyNotificationHelper
import com.example.voice.BatterySaverMonitorWorker
import com.example.voice.WakeWordVoiceService
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class WakeBatteryAnalyticsAndOverhaulTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WakeSamplingBatteryAnalyticsManager.resetForTests()
        WakeSamplingBatteryAnalyticsManager.clearHistory(context)
        WakeAndCommandAnalyticsManager.resetForTests()
        WakeAndCommandAnalyticsManager.clearAnalyticsEvents(context)
        BatterySaverMonitorWorker.resetTestingOverrides()
        ReplyNotificationHelper.resetWakeBatteryAlertThrottleForTests()
        AppSettingsManager.setAdaptiveSamplingMode(context, AdaptiveSamplingMode.BALANCED_ADAPTIVE)
        AppSettingsManager.setAdaptiveBackgroundSensitivityThreshold(
            context,
            AppSettingsManager.DEFAULT_ADAPTIVE_BACKGROUND_SENSITIVITY_THRESHOLD
        )
        AppSettingsManager.setSmartBatterySaverEnabled(context, false)
        AppSettingsManager.setAggressiveBackgroundSamplingEnabled(context, false)
        AppSettingsManager.setAdaptiveBackgroundSamplingPaused(context, false)
        AppSettingsManager.setSixHourBatteryAlertThresholdPct(
            context,
            AppSettingsManager.DEFAULT_SIX_HOUR_BATTERY_ALERT_THRESHOLD_PCT
        )
        AppSettingsManager.setDailyBatteryDrainThresholdPct(
            context,
            AppSettingsManager.DEFAULT_DAILY_BATTERY_DRAIN_THRESHOLD_PCT
        )
        AppSettingsManager.setSoftPowerThresholdNotificationEnabled(context, true)
        AppSettingsManager.setSoftPowerNotificationThresholdPct(
            context,
            AppSettingsManager.DEFAULT_SOFT_POWER_NOTIFICATION_THRESHOLD_PCT
        )
        WakeWordVoiceService.setAppInBackground(false)
        WakeWordVoiceService.setDeviceScreenInteractiveState(true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        BatterySaverMonitorWorker.resetTestingOverrides()
        ReplyNotificationHelper.resetWakeBatteryAlertThrottleForTests()
        WakeSamplingBatteryAnalyticsManager.resetForTests()
        WakeSamplingBatteryAnalyticsManager.clearHistory(context)
        WakeWordVoiceService.setAppInBackground(false)
        WakeWordVoiceService.setDeviceScreenInteractiveState(true)
        AppSettingsManager.setSmartBatterySaverEnabled(context, false)
        AppSettingsManager.setAggressiveBackgroundSamplingEnabled(context, false)
        AppSettingsManager.setAdaptiveBackgroundSamplingPaused(context, false)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    // -------------------------------------------------------------------------
    // #2 Sensitivity Threshold, #5 Smart Battery Saver (<20%), #1A Aggressive, #4A Pause/Resume
    // -------------------------------------------------------------------------

    @Test
    fun adaptiveSensitivityAndModeOverrides_driveWakeServiceStridePollingAndRmsGate() {
        WakeWordVoiceService.setAppInBackground(true)
        WakeWordVoiceService.setDeviceScreenInteractiveState(true)
        AppSettingsManager.setAdaptiveSamplingMode(context, AdaptiveSamplingMode.BALANCED_ADAPTIVE)

        // #2 Sensitivity slider changes boost RMS threshold
        AppSettingsManager.setAdaptiveBackgroundSensitivityThreshold(context, 0.25f)
        val batteryBiasRms = WakeWordVoiceService.resolveEffectiveSpeechEnergyBoostThresholdRms(0.25f)
        AppSettingsManager.setAdaptiveBackgroundSensitivityThreshold(context, 0.95f)
        val responsiveRms = WakeWordVoiceService.resolveEffectiveSpeechEnergyBoostThresholdRms(0.95f)
        assertTrue(batteryBiasRms > responsiveRms)
        assertEquals(0.95f, AppSettingsManager.adaptiveBackgroundSensitivityThresholdState.value, 0.001f)

        // #1A Aggressive Background Sampling forces 1/1 @ 60ms even when backgrounded
        AppSettingsManager.setAggressiveBackgroundSamplingEnabled(context, true)
        assertEquals(1, WakeWordVoiceService.activePcmAnalysisStride.value)
        assertEquals(60L, WakeWordVoiceService.activeWakeWordPollingIntervalMs.value)

        // #4A Quick Pause overrides background polling to paused sentinel
        AppSettingsManager.setAdaptiveBackgroundSamplingPaused(context, true)
        assertEquals(Int.MAX_VALUE, WakeWordVoiceService.activePcmAnalysisStride.value)
        assertEquals(
            WakeWordVoiceService.PAUSED_ADAPTIVE_BACKGROUND_POLLING_INTERVAL_MS,
            WakeWordVoiceService.activeWakeWordPollingIntervalMs.value
        )
    }

    @Test
    fun smartBatterySaver_throttlesBelow20PercentAndEmitsUiToastEvent() = runBlocking {
        WakeWordVoiceService.setAppInBackground(true)
        AppSettingsManager.setSmartBatterySaverEnabled(context, true)
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 18
        BatterySaverMonitorWorker.isChargingOverrideForTesting = false
        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = false

        val deferredToast = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            kotlinx.coroutines.withTimeout(5_000L) {
                BatterySaverMonitorWorker.smartBatterySaverToastEvent.first()
            }
        }
        val state = BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)

        assertTrue(state.isSmartBatterySaverEnabled)
        assertTrue(state.isSmartBatterySaverThrottled)
        assertEquals(WakeWordVoiceService.SMART_BATTERY_SAVER_STRIDE, WakeWordVoiceService.activePcmAnalysisStride.value)
        assertEquals(
            WakeWordVoiceService.SMART_BATTERY_SAVER_POLLING_INTERVAL_MS,
            WakeWordVoiceService.activeWakeWordPollingIntervalMs.value
        )

        val toastMsg = deferredToast.await()
        assertTrue(toastMsg.contains("18%"))
        assertTrue(toastMsg.contains("20%"))
    }

    // -------------------------------------------------------------------------
    // #1 Power Delta, #3 Weekly Time-of-Day Savings, #6/#2A/#6A/#1B Alerts, #7/#8/#7A/#9A Charts & #4 Exports
    // -------------------------------------------------------------------------

    @Test
    fun batteryAnalyticsManager_computesPowerDeltaWeeklySavingsSpikesAlertsAnd5Exports() {
        val app = context as Application
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        // Foreground vs. Balanced background power comparison (#1)
        WakeWordVoiceService.setAppInBackground(true)
        AppSettingsManager.setAdaptiveSamplingMode(context, AdaptiveSamplingMode.ULTRA_BATTERY_SAVER)
        val liveSaved = WakeSamplingBatteryAnalyticsManager.computeCurrentPowerProfile(context)
        assertTrue(liveSaved.highFidelityDrawMa > liveSaved.adaptiveDrawMa)
        assertTrue(liveSaved.powerSavedMa > 25f)
        assertTrue(liveSaved.powerSavedPct > 40f)

        val nowCal = Calendar.getInstance().apply {
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val nowMs = nowCal.timeInMillis

        // Record Late Night (02:00) heavy adaptive savings & Morning spike in last 24h
        val lateNightTs = Calendar.getInstance().apply {
            timeInMillis = nowMs
            add(Calendar.DAY_OF_YEAR, -1)
            set(Calendar.HOUR_OF_DAY, 2)
        }.timeInMillis
        val morningSpikeTs = nowMs - 2L * 60L * 60L * 1000L

        for (i in 0 until 6) {
            WakeSamplingBatteryAnalyticsManager.recordIntervalSample(
                context = context,
                timestampMs = lateNightTs + i * 20L * 60_000L,
                intervalDurationHours = 1.0f,
                modeNameOverride = "Ultra Battery Saver",
                samplingFrequencyHzOverride = 2.22f,
                actualAdaptivePowerMaOverride = 12.0f,
                isSpikeOverride = false,
                forceRecord = true
            )
        }
        // High power spike in last 6h window exceeding thresholds
        for (i in 0 until 4) {
            WakeSamplingBatteryAnalyticsManager.recordIntervalSample(
                context = context,
                timestampMs = morningSpikeTs + i * 20L * 60_000L,
                intervalDurationHours = 1.5f,
                modeNameOverride = "Aggressive High-Fidelity",
                samplingFrequencyHzOverride = 16.67f,
                actualAdaptivePowerMaOverride = 72.0f,
                isSpikeOverride = true,
                spikeReasonOverride = "High-fidelity background burst",
                forceRecord = true
            )
        }

        // Low configurable thresholds so 6h (#6), daily (#2A/#6A), and soft (#1B) triggers fire
        AppSettingsManager.setSixHourBatteryAlertThresholdPct(context, 2.0f)
        AppSettingsManager.setDailyBatteryDrainThresholdPct(context, 4.0f)
        AppSettingsManager.setSoftPowerThresholdNotificationEnabled(context, true)
        AppSettingsManager.setSoftPowerNotificationThresholdPct(context, 3.0f)

        val refreshed = WakeSamplingBatteryAnalyticsManager.refreshLiveSnapshot(context, evaluateNotifications = true)
        assertTrue(refreshed.sixHourThresholdExceeded)
        assertTrue(refreshed.dailyThresholdExceeded)
        assertTrue(refreshed.softPowerThresholdExceeded)
        assertTrue(refreshed.spikeCountLast24h >= 1)
        assertNotNull(ReplyNotificationHelper.lastDispatchedWakeBatteryAlertSummary)

        val dashState = WakeSamplingBatteryAnalyticsManager.buildDashboardState(context, nowMs = nowMs)
        // #3 Weekly Summary best time of day should highlight Late Night
        assertTrue(dashState.weeklySummary.bestTimeOfDayLabel.contains("Late Night"))
        assertTrue(dashState.weeklySummary.totalWeeklySavedPct > 0f)
        assertTrue(dashState.weeklySummary.topSavingsTimeWindows.size == 4)
        // #7 Curve includes baseline + live operating point
        assertTrue(dashState.frequencyVsDrainCurve.any { it.isCurrentOperatingPoint })
        // #8 / #3A 7-day trend & #7A / #9A 24h vs previous week comparison with spikes
        assertEquals(7, dashState.sevenDayTrend.size)
        assertEquals(12, dashState.twentyFourHourComparison.size)
        assertTrue(dashState.twentyFourHourComparison.any { it.isSpike })

        // #4, #7, #9, #5A, #8A Multi-format export across JSON, MD, TXT, DOC, PDF
        val reportDoc = WakeSamplingBatteryAnalyticsManager.buildBatterySamplingReportDocument(dashState)
        for (fmt in listOf(GemiReportFormat.JSON, GemiReportFormat.MD, GemiReportFormat.TXT, GemiReportFormat.DOC)) {
            val content = ByteArrayOutputStream().also {
                MultiFormatReportExporter.writeReportToStream(it, fmt, reportDoc)
            }.toString(Charsets.UTF_8.name())
            assertTrue("Expected Weekly Summary in ${fmt.extension}", content.contains("Late Night"))
            assertTrue("Expected Frequency Curve in ${fmt.extension}", content.contains("16.67"))
        }
        val pdfBytes = MultiFormatReportExporter.writePdfBytes(reportDoc)
        assertTrue(pdfBytes.size > 120)
        assertTrue(String(pdfBytes.take(5).toByteArray(), Charsets.US_ASCII).startsWith("%PDF-"))
    }

    // -------------------------------------------------------------------------
    // Compose UI Tests: Phone (Galaxy Note 20 5G) & Tablet (Lenovo IdeaTab Gen 2)
    // -------------------------------------------------------------------------

    @Test
    fun adaptiveSamplingSettingsCard_displaysSensitivitySliderSmartSaverAndSoftAlertWith48dpTargets() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    AdaptiveSamplingSettingsCard()
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("adaptive_sampling_sensitivity_slider")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("adaptive_sampling_sensitivity_value")
            .performScrollTo()
            .assertIsDisplayed()

        composeTestRule.onNodeWithTag("adaptive_sampling_smart_battery_saver_switch")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()
        assertTrue(AppSettingsManager.smartBatterySaverEnabledState.value)

        composeTestRule.onNodeWithTag("adaptive_sampling_soft_threshold_switch")
            .performScrollTo()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()
        assertFalse(AppSettingsManager.softPowerThresholdNotificationEnabledState.value)
    }

    @Test
    fun analyticsDashboard_displaysPersistentMiniWidgetAndSecondaryOptimizationOverlay() {
        WakeSamplingBatteryAnalyticsManager.recordIntervalSample(
            context = context,
            intervalDurationHours = 2.0f,
            modeNameOverride = "Balanced Adaptive",
            samplingFrequencyHzOverride = 4.55f,
            actualAdaptivePowerMaOverride = 24.5f,
            isSpikeOverride = true,
            spikeReasonOverride = "Test power spike",
            forceRecord = true
        )

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                AnalyticsDashboardScreen(onBack = {})
            }
        }
        composeTestRule.waitForIdle()

        // #1 Persistent mini-widget visible before any scrolling + >= 48dp quick actions
        composeTestRule.onNodeWithTag("analytics_persistent_battery_mini_widget").assertIsDisplayed()
        composeTestRule.onNodeWithTag("analytics_mini_widget_delta_text").assertIsDisplayed()
        composeTestRule.onNodeWithTag("analytics_mini_download_report_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Scroll through main dashboard cards: Threshold alerts, 7-day trend, 24h vs prev week, weekly summary, log export
        composeTestRule.onNodeWithTag("analytics_dashboard_list")
            .performScrollToNode(hasTestTag("analytics_battery_threshold_alert_card"))
        composeTestRule.onNodeWithTag("analytics_battery_threshold_alert_card").assertIsDisplayed()

        composeTestRule.onNodeWithTag("analytics_dashboard_list")
            .performScrollToNode(hasTestTag("analytics_weekly_battery_summary_card"))
        composeTestRule.onNodeWithTag("analytics_weekly_battery_summary_card").assertIsDisplayed()

        composeTestRule.onNodeWithTag("analytics_dashboard_list")
            .performScrollToNode(hasTestTag("wake_battery_export_card"))
        composeTestRule.onNodeWithTag("wake_battery_export_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("wake_battery_download_pdf_report_button").assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("wake_battery_export_json_button").assertHeightIsAtLeast(48.dp)

        // Open Secondary Visualization Overlay (#7, #8, #9, #1A, #4A)
        composeTestRule.onNodeWithTag("analytics_open_power_overlay_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("wake_battery_optimization_overlay").assertIsDisplayed()
        composeTestRule.onNodeWithTag("overlay_aggressive_sampling_switch")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()
        assertTrue(AppSettingsManager.aggressiveBackgroundSamplingEnabledState.value)

        composeTestRule.onNodeWithTag("overlay_pause_adaptive_switch")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()
        assertTrue(AppSettingsManager.adaptiveBackgroundSamplingPausedState.value)

        composeTestRule.onNodeWithTag("overlay_freq_vs_drain_chart").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("overlay_seven_day_trend_chart").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("overlay_battery_export_card").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-mdpi")
    fun analyticsDashboard_tabletSideBySideBatteryChartsAndAuditPass() {
        WakeSamplingBatteryAnalyticsManager.recordIntervalSample(
            context = context,
            intervalDurationHours = 1.0f,
            actualAdaptivePowerMaOverride = 20.0f,
            isSpikeOverride = false,
            forceRecord = true
        )

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                Box(modifier = Modifier.width(800.dp)) {
                    AnalyticsDashboardScreen(onBack = {})
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("analytics_persistent_battery_mini_widget").assertIsDisplayed()
        composeTestRule.onNodeWithTag("analytics_dashboard_list")
            .performScrollToNode(hasTestTag("recharts_seven_day_battery_trend_card"))
        composeTestRule.onNodeWithTag("recharts_seven_day_battery_trend_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("recharts_24h_vs_prev_week_card").assertIsDisplayed()

        val report = UiRoutingDiagnosticScanner.runFullAudit(activeScreen = Screen.AnalyticsDashboard)
        assertTrue(report.allPassed)
    }
}
