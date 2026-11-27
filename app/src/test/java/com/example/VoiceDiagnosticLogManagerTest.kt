package com.example

import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.example.util.VoiceDiagnosticLogManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class VoiceDiagnosticLogManagerTest {

    private val context: android.content.Context
        get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        VoiceDiagnosticLogManager.resetCountersAndLog(context)
    }

    @Test
    fun testErrorCountersIncrementAndReset() {
        assertEquals(0, VoiceDiagnosticLogManager.getBusyCount())
        assertEquals(0, VoiceDiagnosticLogManager.getNoMatchCount())

        VoiceDiagnosticLogManager.logEvent(context, "ERROR_RECOGNIZER_BUSY", "Test busy error 8")
        VoiceDiagnosticLogManager.logEvent(context, "ERROR_NO_MATCH", "Test no match error 7")

        assertEquals(1, VoiceDiagnosticLogManager.getBusyCount())
        assertEquals(1, VoiceDiagnosticLogManager.getNoMatchCount())

        VoiceDiagnosticLogManager.resetCountersAndLog(context)

        assertEquals(0, VoiceDiagnosticLogManager.getBusyCount())
        assertEquals(0, VoiceDiagnosticLogManager.getNoMatchCount())
    }

    @Test
    fun testBuildFormattedReportHeadersAndCounts() {
        VoiceDiagnosticLogManager.logEvent(context, "ERROR_RECOGNIZER_BUSY", "Busy test event")
        
        val report = VoiceDiagnosticLogManager.buildFormattedReport(context)

        assertTrue(report.contains("=== GEMI WAKE VOICE DIAGNOSTIC REPORT ==="))
        assertTrue(report.contains("Device Model:"))
        assertTrue(report.contains("Android SDK:"))
        assertTrue(report.contains("App Version:"))
        assertTrue(report.contains("ERROR_RECOGNIZER_BUSY (8) Count: 1"))
        assertTrue(report.contains("ERROR_NO_MATCH (7) Count: 0"))
        assertTrue(report.contains("Busy test event"))
    }
}
