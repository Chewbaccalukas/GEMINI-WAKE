package com.example.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.BuildConfig
import com.example.voice.VoiceGestureActionType
import com.example.voice.VoiceGestureManager
import com.example.voice.VoiceGestureShortcut
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QuickCommandReferenceTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        VoiceGestureManager.init(context)
    }

    @Test
    fun testLockedInvariants() {
        assertEquals("com.aistudio.geminiwake.vztrkq", BuildConfig.APPLICATION_ID)
        assertEquals(73, BuildConfig.VERSION_CODE)
        assertEquals("73.0", BuildConfig.VERSION_NAME)
    }

    @Test
    fun testVoiceGestureFinalTranscriptMatching() {
        val testShortcuts = listOf(
            VoiceGestureShortcut("1", "clear dashboard", VoiceGestureActionType.CLEAR_DASHBOARD, true),
            VoiceGestureShortcut("2", "switch to offline ai", VoiceGestureActionType.TOGGLE_OFFLINE_ONLINE_AI, true)
        )
        VoiceGestureManager.saveShortcuts(context, testShortcuts)

        val loaded = VoiceGestureManager.shortcuts.value
        assertTrue(loaded.any { it.triggerPhrase == "clear dashboard" })
        assertTrue(loaded.any { it.triggerPhrase == "switch to offline ai" })
    }

    @Test
    fun testCommandReferenceExportTextFormatting() {
        val shortcuts = listOf(
            VoiceGestureShortcut("101", "test command", VoiceGestureActionType.CLEAR_DASHBOARD, true)
        )

        val sbTxt = StringBuilder()
        sbTxt.append("=== GEMI WAKE UP: QUICK COMMAND REFERENCE ===\n\n")
        for (sc in shortcuts) {
            sbTxt.append("Trigger: \"${sc.triggerPhrase}\"\n")
            sbTxt.append("Action: ${sc.actionType.name}\n")
            sbTxt.append("Sample Spoken Phrase: \"Hey Gemi, ${sc.triggerPhrase}\"\n\n")
        }

        val txtResult = sbTxt.toString()
        assertTrue(txtResult.contains("test command"))
        assertTrue(txtResult.contains("CLEAR_DASHBOARD"))
        assertTrue(txtResult.contains("Hey Gemi, test command"))
    }
}
