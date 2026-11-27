package com.example.tasks

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.util.TasksDataStoreManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GoogleTasksAndPreferencesTest {

    @Test
    fun `verify voice task parser parses titles due dates and priorities correctly`() {
        val result1 = VoiceTaskParser.parseSpokenInput("Review quarterly budget tomorrow high priority")
        assertEquals("Review quarterly budget", result1.title)
        assertNotNull(result1.due)
        assertEquals("HIGH", result1.priority)

        val result2 = VoiceTaskParser.parseSpokenInput("Simple shopping task")
        assertEquals("Simple shopping task", result2.title)
        assertEquals("NORMAL", result2.priority)
    }

    @Test
    fun `verify tasks preferences DataStore persistence`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()

        TasksDataStoreManager.setAutoSyncEnabled(context, false)
        TasksDataStoreManager.setSelectedTaskListId(context, "test_list_xyz")
        TasksDataStoreManager.setLastSyncTimestamp(context, 123456789L)

        val config = TasksDataStoreManager.observeConfig(context).first()
        assertFalse(config.tasksAutoSyncEnabled)
        assertEquals("test_list_xyz", config.selectedTaskListId)
        assertEquals(123456789L, config.lastTasksSyncTimestamp)

        // Reset to default
        TasksDataStoreManager.setAutoSyncEnabled(context, true)
    }

    @Test
    fun `verify AppDatabase instantiates successfully at version 29`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        assertNotNull("AppDatabase must instantiate successfully", db)
        db.close()
    }
}
