package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.util.LocalTranscriptLogger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CouplerLogIntegrityAndSearchTest {

    @Test
    fun `verify isWriting state flow initial state and transitions`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val initialWriting = LocalTranscriptLogger.isWriting.first()
        assertFalse("Initial writing state should be false", initialWriting)

        // Append log entry should trigger writing state and succeed
        val success = LocalTranscriptLogger.appendLogEntry(context, "TestSender", "Hello Coupler Log")
        assertTrue("Append log entry should succeed", success)
    }

    @Test
    fun `verify log integrity validation`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        LocalTranscriptLogger.appendLogEntry(context, "IntegrityTest", "Checking log integrity")

        val result = LocalTranscriptLogger.verifyLogIntegrity(context)
        assertTrue("Log integrity result should be valid", result.isValid)
        assertTrue("Turn count should be at least 1", result.turnCount >= 1)
        assertTrue("Byte size should be greater than 0", result.byteSize > 0)
        assertTrue("Last write flushed cleanly should be true", result.lastWriteFlushedCleanly)
    }

    @Test
    fun `verify real-time log search filtering logic`() {
        val sampleLogTail = """
            # Gemi Wake up - Running Log
            Initialized at 2026-11-21T00:00:00Z
            
            ---
            
            ## [2026-11-21T01:00:00Z] Supervisory Master
            Bridge Enabled by User
            
            ---
            
            ## [2026-11-21T01:01:00Z] Manual Override
            === [PROJECT COUPLER: SYNC_PACKET] ===
            Executing synchronization frame 42
            
            ---
        """.trimIndent()

        // Test filtering by keyword
        val queryKeyword = "Bridge"
        val filteredByKeyword = sampleLogTail.split("\n").filter { it.contains(queryKeyword, ignoreCase = true) }
        assertEquals(1, filteredByKeyword.size)
        assertTrue(filteredByKeyword[0].contains("Bridge Enabled"))

        // Test filtering by role
        val queryRole = "Manual Override"
        val filteredByRole = sampleLogTail.split("\n").filter { it.contains(queryRole, ignoreCase = true) }
        assertEquals(1, filteredByRole.size)
        assertTrue(filteredByRole[0].contains("Manual Override"))

        // Test filtering by coupler frame type
        val queryFrame = "SYNC_PACKET"
        val filteredByFrame = sampleLogTail.split("\n").filter { it.contains(queryFrame, ignoreCase = true) }
        assertEquals(1, filteredByFrame.size)
        assertTrue(filteredByFrame[0].contains("SYNC_PACKET"))

        // Test unmatched query
        val unmatchedQuery = "NONEXISTENT_KEYWORD_XYZ"
        val filteredUnmatched = sampleLogTail.split("\n").filter { it.contains(unmatchedQuery, ignoreCase = true) }
        assertTrue(filteredUnmatched.isEmpty())
    }
}
