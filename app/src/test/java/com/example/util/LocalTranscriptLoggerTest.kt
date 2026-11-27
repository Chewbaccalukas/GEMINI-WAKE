package com.example.util

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class LocalTranscriptLoggerTest {

    @Test
    fun testDepthPresetValues() {
        assertEquals("50 Turns", LocalTranscriptLogger.DepthPreset.TURNS_50.label)
        assertEquals(50, LocalTranscriptLogger.DepthPreset.TURNS_50.maxTurns)
        assertEquals(-1, LocalTranscriptLogger.DepthPreset.FULL.maxTurns)
    }

    @Test
    fun testLoggerAndTailLoading() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val success = LocalTranscriptLogger.appendLogEntry(context, "TestUser", "Hello running log test")
        val tail = LocalTranscriptLogger.loadTranscriptTail(context, LocalTranscriptLogger.DepthPreset.TURNS_50)
        assertNotNull(tail)
    }

    @Test
    fun testAnalyticsAndBackupPruningMethods() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val weeklyBuckets = LocalTranscriptLogger.getWeeklyIntegrityBuckets()
        assertEquals(4, weeklyBuckets.size)

        val repairedCount = LocalTranscriptLogger.getAutoRepairedCount()
        assert(repairedCount >= 0)

        val preview = LocalTranscriptLogger.getArchivePreviewInfo(context)
        assertNotNull(preview)
        assertNotNull(preview.fileNames)

        val result = LocalTranscriptLogger.pruneOrphanedBackups(context, 30)
        assert(result.deletedCount >= 0)
        assert(result.bytesReclaimed >= 0L)
    }
}
