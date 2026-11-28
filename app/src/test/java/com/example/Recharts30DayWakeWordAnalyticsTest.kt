package com.example

import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.analytics.AnalyticsCategoryFilter
import com.example.analytics.AnalyticsTimeRange
import com.example.analytics.AnalyticsTriggerCategory
import com.example.analytics.AnalyticsTriggerEvent
import com.example.analytics.WakeAndCommandAnalyticsManager
import com.example.ui.screens.AnalyticsDashboardScreen
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.GemiReportFormat
import com.example.util.MultiFormatReportExporter
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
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
class Recharts30DayWakeWordAnalyticsTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WakeAndCommandAnalyticsManager.resetForTests()
        WakeAndCommandAnalyticsManager.clearAnalyticsEvents(context)
        WakeAndCommandAnalyticsManager.clearRecentCommandHistory(context)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        WakeAndCommandAnalyticsManager.resetForTests()
        WakeAndCommandAnalyticsManager.clearAnalyticsEvents(context)
        WakeAndCommandAnalyticsManager.clearRecentCommandHistory(context)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun buildLast30DaysWakeWordUsageSnapshot_buckets30DaysExcludesStaleAndIncludesKnownPhrases() {
        val nowCal = Calendar.getInstance().apply {
            set(2026, Calendar.NOVEMBER, 28, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val nowMs = nowCal.timeInMillis
        val oneDayMs = 86_400_000L

        val events = listOf(
            // Today: 2x Hey Gemi, 1x Work Gemini
            AnalyticsTriggerEvent(
                phraseOrCommand = "Hey Gemi",
                category = AnalyticsTriggerCategory.WAKE_WORD,
                success = true,
                timestampMs = nowMs - 1_000L
            ),
            AnalyticsTriggerEvent(
                phraseOrCommand = "hey gemi",
                category = AnalyticsTriggerCategory.WAKE_WORD,
                success = false,
                timestampMs = nowMs - 2_000L
            ),
            AnalyticsTriggerEvent(
                phraseOrCommand = "Work Gemini",
                category = AnalyticsTriggerCategory.WAKE_WORD,
                success = true,
                timestampMs = nowMs - 3_000L
            ),
            // 10 days ago: 3x Work Gemini
            AnalyticsTriggerEvent(
                phraseOrCommand = "Work Gemini",
                category = AnalyticsTriggerCategory.WAKE_WORD,
                success = true,
                timestampMs = nowMs - 10L * oneDayMs
            ),
            AnalyticsTriggerEvent(
                phraseOrCommand = "Work Gemini",
                category = AnalyticsTriggerCategory.WAKE_WORD,
                success = true,
                timestampMs = nowMs - 10L * oneDayMs + 500L
            ),
            AnalyticsTriggerEvent(
                phraseOrCommand = "Work Gemini",
                category = AnalyticsTriggerCategory.WAKE_WORD,
                success = true,
                timestampMs = nowMs - 10L * oneDayMs + 1000L
            ),
            // 29 days ago (oldest included day in 30-day window): 1x Hey Gemi
            AnalyticsTriggerEvent(
                phraseOrCommand = "Hey Gemi",
                category = AnalyticsTriggerCategory.WAKE_WORD,
                success = true,
                timestampMs = nowMs - 29L * oneDayMs
            ),
            // 35 days ago (outside 30-day window -> must be excluded)
            AnalyticsTriggerEvent(
                phraseOrCommand = "Expired Wake",
                category = AnalyticsTriggerCategory.WAKE_WORD,
                success = true,
                timestampMs = nowMs - 35L * oneDayMs
            ),
            // Non-wake command event -> must be ignored by wake word 30D snapshot
            AnalyticsTriggerEvent(
                phraseOrCommand = "Open Settings",
                category = AnalyticsTriggerCategory.COMMAND,
                success = true,
                timestampMs = nowMs - 500L
            )
        )

        val snapshot30d = WakeAndCommandAnalyticsManager.buildLast30DaysWakeWordUsageSnapshot(
            nowMs = nowMs,
            eventsOverride = events,
            knownWakeWords = listOf("Hey Gemi", "Code Review")
        )

        assertEquals(30, snapshot30d.dailyPoints.size)
        assertEquals(7, snapshot30d.totalWakeHits30d)
        assertEquals(2, snapshot30d.activeWakeWordsCount)
        assertEquals("Work Gemini", snapshot30d.topWakeWord)

        // Oldest day (index 0, 29 days ago) has 1 Hey Gemi
        assertEquals(1, snapshot30d.dailyPoints.first().totalHits)
        assertEquals(1, snapshot30d.dailyPoints.first().countsByNormalizedPhrase["hey gemi"])

        // 10 days ago (index 19) has 3 Work Gemini
        assertEquals(3, snapshot30d.dailyPoints[19].totalHits)
        assertEquals(3, snapshot30d.dailyPoints[19].countsByNormalizedPhrase["work gemini"])

        // Today (index 29) has 3 total (2 Hey Gemi + 1 Work Gemini)
        assertEquals(3, snapshot30d.dailyPoints.last().totalHits)
        assertEquals("Today", snapshot30d.dailyPoints.last().shortLabel)

        // Known unused wake word ("Code Review") is present with 0 hits
        val codeReviewSeries = snapshot30d.series.first { it.normalizedKey == "code review" }
        assertEquals(0, codeReviewSeries.totalHits30d)

        // Stale wake word ("Expired Wake") excluded
        assertTrue(snapshot30d.series.none { it.normalizedKey == "expired wake" })

        // Verify 5-format export includes 30-day specific wake word usage
        val mainSnapshot = WakeAndCommandAnalyticsManager.buildDashboardSnapshot(
            timeRange = AnalyticsTimeRange.LAST_30_DAYS,
            categoryFilter = AnalyticsCategoryFilter.ALL,
            nowMs = nowMs,
            eventsOverride = events
        )
        val doc = WakeAndCommandAnalyticsManager.buildAnalyticsReportDocument(
            snapshot = mainSnapshot,
            wakeWord30DaySnapshot = snapshot30d
        )
        for (fmt in listOf(GemiReportFormat.JSON, GemiReportFormat.MD, GemiReportFormat.TXT, GemiReportFormat.DOC)) {
            val out = ByteArrayOutputStream().also {
                MultiFormatReportExporter.writeReportToStream(it, fmt, doc)
            }.toString(Charsets.UTF_8.name())
            assertTrue("Expected Work Gemini in ${fmt.extension}", out.contains("Work Gemini"))
            assertTrue("Expected 30-day section in ${fmt.extension}", out.contains("30"))
        }
        assertTrue(MultiFormatReportExporter.writePdfBytes(doc).size > 150)
    }

    @Test
    fun analyticsDashboardScreen_displays30DayRechartsCardFiltersAndChartModeToggle() {
        val nowMs = System.currentTimeMillis()
        val oneDayMs = 86_400_000L
        WakeAndCommandAnalyticsManager.recordWakeAttempt(
            context = context,
            phrase = "Hey Gemi",
            success = true,
            timestampMs = nowMs - 2_000L
        )
        WakeAndCommandAnalyticsManager.recordWakeAttempt(
            context = context,
            phrase = "Hey Gemi",
            success = true,
            timestampMs = nowMs - 5L * oneDayMs
        )
        WakeAndCommandAnalyticsManager.recordWakeAttempt(
            context = context,
            phrase = "Code Assist",
            success = true,
            timestampMs = nowMs - 1L * oneDayMs
        )

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                AnalyticsDashboardScreen(
                    onBack = {},
                    knownWakeWords = listOf("Hey Gemi", "Code Assist", "Night Watch")
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("analytics_dashboard_list")
            .performScrollToNode(hasTestTag("recharts_30d_wake_word_usage_card"))
        composeTestRule.onNodeWithTag("recharts_30d_wake_word_usage_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("recharts_30d_wake_total_badge")
            .assertIsDisplayed()
            .assert(hasText("3 / 30D"))

        // Verify >= 48dp touch targets on mode toggles, phrase filter chips, and day steppers
        composeTestRule.onNodeWithTag("wake_30d_mode_stacked_bars").assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("wake_30d_mode_trend_lines")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("wake_30d_filter_all").assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("wake_30d_filter_phrase_hey_gemi")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()

        // After filtering to "Hey Gemi" (2 hits in 30D), badge updates to 2 / 30D
        composeTestRule.onNodeWithTag("recharts_30d_wake_total_badge")
            .assert(hasText("2 / 30D"))

        // Step backward one day in interactive tooltip
        composeTestRule.onNodeWithTag("wake_30d_prev_day_button")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("recharts_30d_wake_tooltip").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w800dp-h1280dp-mdpi")
    fun analyticsDashboardScreen_renders30DayWakeCardOnTabletAndEmptyState() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                Box(modifier = Modifier.width(800.dp)) {
                    AnalyticsDashboardScreen(
                        onBack = {},
                        knownWakeWords = listOf("Hey Gemi")
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("analytics_dashboard_list")
            .performScrollToNode(hasTestTag("recharts_30d_wake_word_usage_card"))
        composeTestRule.onNodeWithTag("recharts_30d_wake_word_usage_card").assertIsDisplayed()
        composeTestRule.onNodeWithTag("wake_30d_empty_state")
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasText("No wake-word triggers in the last 30 days")))
    }

    @Test
    fun buildWakeWordUsageReportDocument_exportsValidJsonCsvAndPdf() {
        val nowMs = System.currentTimeMillis()
        val oneDayMs = 86_400_000L
        val events = listOf(
            AnalyticsTriggerEvent(
                phraseOrCommand = "Hey Gemi",
                category = AnalyticsTriggerCategory.WAKE_WORD,
                success = true,
                timestampMs = nowMs - 1_000L
            ),
            AnalyticsTriggerEvent(
                phraseOrCommand = "Gemi, Focus Mode",
                category = AnalyticsTriggerCategory.WAKE_WORD,
                success = true,
                timestampMs = nowMs - 2L * oneDayMs
            )
        )
        val snap30d = WakeAndCommandAnalyticsManager.buildLast30DaysWakeWordUsageSnapshot(
            nowMs = nowMs,
            eventsOverride = events,
            knownWakeWords = listOf("Hey Gemi", "Gemi, Focus Mode")
        )

        val doc = WakeAndCommandAnalyticsManager.buildWakeWordUsageReportDocument(snap30d)

        val jsonOut = ByteArrayOutputStream().also {
            MultiFormatReportExporter.writeReportToStream(it, GemiReportFormat.JSON, doc)
        }.toString(Charsets.UTF_8.name())
        val parsedJson = JSONObject(jsonOut)
        assertEquals("GemiWakeWordUsage30DayReport", parsedJson.getString("reportType"))
        assertEquals(2, parsedJson.getInt("totalWakeHits30d"))
        assertEquals(30, parsedJson.getJSONArray("dailyTimeline").length())

        val csvOut = ByteArrayOutputStream().also {
            MultiFormatReportExporter.writeReportToStream(it, GemiReportFormat.CSV, doc)
        }.toString(Charsets.UTF_8.name())
        assertTrue(csvOut.startsWith("record_type,date,date_label,wake_word,hits"))
        assertTrue(csvOut.contains("\"Gemi, Focus Mode\""))
        assertTrue(csvOut.contains("daily_total"))

        val pdfOut = ByteArrayOutputStream().also {
            MultiFormatReportExporter.writeReportToStream(it, GemiReportFormat.PDF, doc)
        }.toByteArray()
        assertTrue(pdfOut.size > 150)
        assertEquals("%PDF-", String(pdfOut, 0, 5, Charsets.US_ASCII))
    }

    @Test
    fun analyticsDashboardScreen_exportButtonOpensDialogWithJsonCsvAndPdfOptions() {
        val nowMs = System.currentTimeMillis()
        WakeAndCommandAnalyticsManager.recordWakeAttempt(
            context = context,
            phrase = "Hey Gemi",
            success = true,
            timestampMs = nowMs - 2_000L
        )
        WakeAndCommandAnalyticsManager.recordWakeAttempt(
            context = context,
            phrase = "Work Gemini",
            success = true,
            timestampMs = nowMs - 86_400_000L
        )

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                AnalyticsDashboardScreen(
                    onBack = {},
                    knownWakeWords = listOf("Hey Gemi", "Work Gemini")
                )
            }
        }
        composeTestRule.waitForIdle()

        // Verify TopBar Export button meets >= 48dp target and opens JSON/CSV/PDF modal
        composeTestRule.onNodeWithTag("analytics_top_export_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("wake_word_export_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("wake_word_export_format_json").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("wake_word_export_format_csv").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("wake_word_export_format_pdf").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("wake_word_export_save_button").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("wake_word_export_share_button").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("wake_word_export_copy_button").assertIsDisplayed().assertHeightIsAtLeast(48.dp)

        // Select CSV and copy to clipboard
        composeTestRule.onNodeWithTag("wake_word_export_format_csv").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("wake_word_export_copy_button").performClick()
        composeTestRule.waitForIdle()

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clipText = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        assertTrue(clipText.contains("record_type,date,date_label,wake_word"))
        assertTrue(clipText.contains("Hey Gemi"))

        // Close dialog and verify the card-level Export button also opens it
        composeTestRule.onNodeWithTag("wake_word_export_close_button").assertHeightIsAtLeast(48.dp).performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("analytics_dashboard_list")
            .performScrollToNode(hasTestTag("wake_30d_export_button"))
        composeTestRule.onNodeWithTag("wake_30d_export_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("wake_word_export_dialog").assertIsDisplayed()
    }
}
