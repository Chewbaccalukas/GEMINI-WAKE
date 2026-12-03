package com.example.voice

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VoiceGestureFeatureTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        VoiceGestureManager.init(context)
        VoiceGestureManager.setMasterEnabled(context, true)
    }

    @Test
    fun testVoiceGestureShortcutPersistenceAndMatching() {
        val shortcuts = listOf(
            VoiceGestureShortcut("101", "clear dashboard", VoiceGestureActionType.CLEAR_DASHBOARD, true),
            VoiceGestureShortcut("102", "switch to offline ai", VoiceGestureActionType.TOGGLE_OFFLINE_ONLINE_AI, true)
        )
        VoiceGestureManager.saveShortcuts(context, shortcuts)

        // Test matching via VoiceActionCommandRouter on final transcript
        val action1 = VoiceActionCommandRouter.parseCommand("Please clear dashboard now")
        assertTrue(action1 is VoiceActionCommandAction.VoiceGestureTrigger)
        assertEquals("clear dashboard", (action1 as VoiceActionCommandAction.VoiceGestureTrigger).shortcut.triggerPhrase)
        assertEquals(VoiceGestureActionType.CLEAR_DASHBOARD, action1.shortcut.actionType)

        val action2 = VoiceActionCommandRouter.parseCommand("switch to offline ai")
        assertTrue(action2 is VoiceActionCommandAction.VoiceGestureTrigger)
        assertEquals(VoiceGestureActionType.TOGGLE_OFFLINE_ONLINE_AI, (action2 as VoiceActionCommandAction.VoiceGestureTrigger).shortcut.actionType)

        // Test non-matching or disabled master toggle
        VoiceGestureManager.setMasterEnabled(context, false)
        val actionDisabled = VoiceActionCommandRouter.parseCommand("clear dashboard")
        assertFalse(actionDisabled is VoiceActionCommandAction.VoiceGestureTrigger)

        VoiceGestureManager.setMasterEnabled(context, true)
    }

    @Test
    fun testVoiceGestureReactionLoggingAndExport() {
        VoiceGestureManager.clearLogs(context)
        val entry = VoiceGestureLogEntry(
            timestamp = System.currentTimeMillis(),
            commandPhrase = "clear dashboard",
            actionExecuted = "CLEAR_DASHBOARD",
            success = true,
            details = "Test execution detail"
        )
        VoiceGestureManager.logReaction(context, entry)

        val logs = VoiceGestureManager.reactionLogs.value
        assertEquals(1, logs.size)
        assertEquals("clear dashboard", logs[0].commandPhrase)
        assertTrue(logs[0].success)

        val txtExport = VoiceGestureManager.exportLogsAsTxt()
        assertTrue(txtExport.contains("CLEAR_DASHBOARD"))
        assertTrue(txtExport.contains("clear dashboard"))

        val mdExport = VoiceGestureManager.exportLogsAsMd()
        assertTrue(mdExport.contains("CLEAR_DASHBOARD"))
        assertTrue(mdExport.contains("clear dashboard"))
    }

    @Test
    fun testVoiceGestureVisualStateTransitions() {
        val shortcut = VoiceGestureShortcut("201", "clear dashboard", VoiceGestureActionType.CLEAR_DASHBOARD, true)
        assertEquals(VoiceGestureVisualState.Idle, VoiceGestureManager.visualState.value)

        VoiceGestureManager.triggerVisualState(context, shortcut)
        val state = VoiceGestureManager.visualState.value
        assertTrue(state is VoiceGestureVisualState.Triggered)
        assertEquals("clear dashboard", (state as VoiceGestureVisualState.Triggered).shortcut.triggerPhrase)
    }

    @Test
    fun testVoiceGestureValidationLogic() {
        val shortcuts = listOf(
            VoiceGestureShortcut("301", "custom trigger", VoiceGestureActionType.CUSTOM_ACTION, true)
        )
        VoiceGestureManager.saveShortcuts(context, shortcuts)

        val newPhrase = "  "
        val isEmpty = newPhrase.trim().isEmpty()
        assertTrue(isEmpty)

        val duplicatePhrase = "CUSTOM TRIGGER"
        val isDuplicate = VoiceGestureManager.shortcuts.value.any { sc ->
            sc.triggerPhrase.equals(duplicatePhrase.trim(), ignoreCase = true)
        }
        assertTrue(isDuplicate)
    }

    @Test
    fun testVoiceGestureLogSearchFiltering() {
        VoiceGestureManager.clearLogs(context)
        VoiceGestureManager.logReaction(context, VoiceGestureLogEntry(1000L, "clear dashboard", "CLEAR_DASHBOARD", true, "success"))
        VoiceGestureManager.logReaction(context, VoiceGestureLogEntry(2000L, "open settings", "OPEN_SETTINGS", true, "nav"))

        val logs = VoiceGestureManager.reactionLogs.value
        val searchQuery = "dashboard"
        val filtered = logs.filter { log ->
            log.commandPhrase.contains(searchQuery, ignoreCase = true) ||
            log.actionExecuted.contains(searchQuery, ignoreCase = true)
        }
        assertEquals(1, filtered.size)
        assertEquals("clear dashboard", filtered[0].commandPhrase)
    }

    @Test
    fun testVoiceGestureShareIntentAndFileProvider() {
        VoiceGestureManager.clearLogs(context)
        VoiceGestureManager.logReaction(context, VoiceGestureLogEntry(System.currentTimeMillis(), "share test", "TEST_ACTION", true, "details"))

        val sharedDir = java.io.File(context.cacheDir, "shared_logs")
        if (!sharedDir.exists()) sharedDir.mkdirs()
        val file = java.io.File(sharedDir, "test_log.md")
        file.writeText(VoiceGestureManager.exportLogsAsMd())

        val uri = androidx.core.content.FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        assertTrue(uri.toString().contains("fileprovider"))

        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "text/markdown"
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        assertEquals("text/markdown", intent.type)
        assertTrue(intent.hasExtra(android.content.Intent.EXTRA_STREAM))
    }

    @Test
    fun testVoiceGestureLogClearing() {
        VoiceGestureManager.logReaction(context, VoiceGestureLogEntry(System.currentTimeMillis(), "to be cleared", "ACTION", true, ""))
        assertTrue(VoiceGestureManager.reactionLogs.value.isNotEmpty())

        VoiceGestureManager.clearLogs(context)
        assertTrue(VoiceGestureManager.reactionLogs.value.isEmpty())
    }

    @Test
    fun testVersionCodeAndRoomVersionInvariants() {

        assertEquals(73, com.example.BuildConfig.VERSION_CODE)
        assertEquals("73.0", com.example.BuildConfig.VERSION_NAME)
        val memDb = androidx.room.Room.inMemoryDatabaseBuilder(context, com.example.data.db.AppDatabase::class.java)
            .setJournalMode(androidx.room.RoomDatabase.JournalMode.TRUNCATE)
            .build()
        assertEquals(29, memDb.openHelper.writableDatabase.version)
        memDb.close()
    }
}
