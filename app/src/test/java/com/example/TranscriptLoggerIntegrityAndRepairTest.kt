package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.util.LocalTranscriptLogger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TranscriptLoggerIntegrityAndRepairTest {

    @Test
    fun `test hourly write buckets calculation`() {
        val buckets = LocalTranscriptLogger.getHourlyWriteBuckets()
        assertEquals(12, buckets.size)
        assertTrue(buckets.all { it >= 0 })
    }

    @Test
    fun `test log append and integrity verification`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appended = LocalTranscriptLogger.appendLogEntry(context, "TestUser", "Hello coupler telemetry test")
        assertTrue("Log entry should append successfully", appended)

        val integrity = LocalTranscriptLogger.verifyLogIntegrity(context)
        assertTrue("Log integrity should be valid after appending", integrity.isValid)
        assertTrue("Turn count should be at least 1", integrity.turnCount > 0)
        assertTrue("Byte size should be > 0", integrity.byteSize > 0)
    }

    @Test
    fun `test log repair structure flow`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        LocalTranscriptLogger.appendLogEntry(context, "RepairUser", "Testing repair flow === [PROJECT COUPLER: test] ===")

        val repairResult = LocalTranscriptLogger.repairLogStructure(context)
        assertTrue("Repair structure should result in valid log integrity", repairResult.isValid)
    }

    @Test
    fun `test export full archive zip`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        LocalTranscriptLogger.appendLogEntry(context, "ZipUser", "Testing archive zip export")
        
        val zipUri = LocalTranscriptLogger.exportFullArchiveZip(context)
        assertNotNull("Exported archive ZIP URI should not be null", zipUri)
    }
}
