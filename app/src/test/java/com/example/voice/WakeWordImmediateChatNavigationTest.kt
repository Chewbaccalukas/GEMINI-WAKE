package com.example.voice

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.example.Screen
import com.example.data.db.AppDatabase
import com.example.data.model.ChatSession
import com.example.data.model.TriggerType
import com.example.data.model.WakeWord
import com.example.ui.*
import com.example.ui.MainViewModel
import com.example.ui.components.GlobalDrawerController
import com.example.util.AppSettingsManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class WakeWordImmediateChatNavigationTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        AppDatabase.clearInstanceForTesting()
        AppSettingsManager.ensureInitialized(app)
        GlobalDrawerController.resetForTesting()
        Shadows.shadowOf(app).grantPermissions(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.POST_NOTIFICATIONS
        )
        WakeWordVoiceService.isMainActivityInForeground = true
        WakeWordVoiceService.isWindowFocusedGlobal = true
    }

    @After
    fun tearDown() {
        GlobalDrawerController.resetForTesting()
        WakeWordVoiceService.cancelWakeWordReadyCueNotification(app)
        WakeWordVoiceService.isMainActivityInForeground = true
        WakeWordVoiceService.isWindowFocusedGlobal = true
        AppDatabase.clearInstanceForTesting()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private suspend fun awaitCondition(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            delay(25L)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun foregroundWakeWord_switchesFromHomeAndChatToMatchedSession_dismissesDrawer_andStartsListening() = runBlocking {
        val db = AppDatabase.getDatabase(app)
        val chatDao = db.chatDao()
        val wakeWordDao = db.wakeWordDao()

        val defaultChatId = chatDao.insertChat(
            ChatSession(
                title = "General Gemini",
                wakeWord = "Hey Gemini",
                isDefaultWakeChat = true,
                greetingMessage = "Should not block immediate voice listening"
            )
        )
        val nebulaChatId = chatDao.insertChat(
            ChatSession(
                title = "Nebula Research",
                wakeWord = "Hey Nebula",
                isDefaultWakeChat = false,
                greetingMessage = "Welcome to Nebula Research"
            )
        )
        val studioCodeChatId = chatDao.insertChat(
            ChatSession(
                title = "Quantum Firmware",
                wakeWord = "Hey Gemini",
                isDefaultWakeChat = false
            )
        )
        wakeWordDao.insert(
            WakeWord(
                phrase = "Quantum Mode",
                triggerType = TriggerType.CHAT,
                chatId = null,
                targetChatId = studioCodeChatId,
                chatTitle = "Quantum Firmware",
                isEnabled = true
            )
        )

        val viewModel = MainViewModel(app)
        try {
            viewModel.onAppForegrounded()
            viewModel.onWindowFocusChanged(true)
            awaitCondition { viewModel.allChats.value.any { it.id == nebulaChatId } }

            // 1. From Home with Left Side Drawer open -> speaking "Hey Nebula" closes drawer, opens Nebula chat, and starts voice listening
            viewModel.navigateToScreen(Screen.Home)
            GlobalDrawerController.openLeftNavDrawer()
            assertTrue(GlobalDrawerController.isLeftNavDrawerOpen.value)

            viewModel.wakeWordManager.onKeywordHit(
                keyword = "Hey Nebula",
                initialQuery = "",
                targetChatIdOverride = nebulaChatId
            )

            awaitCondition { viewModel.currentScreen.value == Screen.Chat(nebulaChatId) }
            assertEquals(Screen.Chat(nebulaChatId), viewModel.currentScreen.value)
            assertFalse("Left drawer must auto-close on wake navigation", GlobalDrawerController.isLeftNavDrawerOpen.value)
            assertTrue(
                "Standalone wake word must immediately start in-chat voice listening without TTS delay",
                viewModel.isInChatDictationActive.value
            )

            // 2. While already inside Nebula chat -> speaking "Quantum Mode" (via effectiveTargetChatId) switches immediately to Quantum Firmware chat
            val matchViaTargetChatId = WakeWordDetectionResult(
                wakeWord = WakeWord(
                    phrase = "Quantum Mode",
                    triggerType = TriggerType.CHAT,
                    chatId = null,
                    targetChatId = studioCodeChatId,
                    chatTitle = "Quantum Firmware"
                ),
                matchedPhrase = "Quantum Mode",
                followUpQuery = null,
                rawTranscript = "Quantum Mode"
            )
            WakeWordVoiceService.onWakeWordDetectedCallback?.invoke(matchViaTargetChatId)

            awaitCondition { viewModel.currentScreen.value == Screen.Chat(studioCodeChatId) }
            assertEquals(
                "Wake word linked via targetChatId must switch from Chat A to Chat B immediately",
                Screen.Chat(studioCodeChatId),
                viewModel.currentScreen.value
            )
            assertTrue(viewModel.isInChatDictationActive.value)
            assertTrue(defaultChatId > 0L)
        } finally {
            viewModel.cleanShutdown(null)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun foregroundWakeWord_doesNotOverrideSettingsOrWakeWordStudio() = runBlocking {
        val db = AppDatabase.getDatabase(app)
        val targetChatId = db.chatDao().insertChat(
            ChatSession(
                title = "Note 20 Assistant",
                wakeWord = "Hey Note",
                isDefaultWakeChat = true
            )
        )

        val viewModel = MainViewModel(app)
        try {
            viewModel.onAppForegrounded()
            viewModel.onWindowFocusChanged(true)
            awaitCondition { viewModel.allChats.value.any { it.id == targetChatId } }

            // 1. Settings screen must remain untouched on ambient wake word
            viewModel.navigateToScreen(Screen.Settings)
            assertEquals(Screen.Settings, viewModel.currentScreen.value)
            viewModel.wakeWordManager.onKeywordHit(
                keyword = "Hey Note",
                initialQuery = "",
                targetChatIdOverride = targetChatId
            )
            delay(150L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(
                "Settings screen must NOT be overridden by ambient wake word",
                Screen.Settings,
                viewModel.currentScreen.value
            )
            assertEquals(targetChatId, viewModel.wakeReadyVisualCue.value?.chatId)

            // 2. WakeWordStudio screen must remain untouched on ambient wake word
            viewModel.navigateToScreen(Screen.WakeWordStudio)
            assertEquals(Screen.WakeWordStudio, viewModel.currentScreen.value)
            viewModel.wakeWordManager.onKeywordHit(
                keyword = "Hey Note",
                initialQuery = "",
                targetChatIdOverride = targetChatId
            )
            delay(150L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(
                "WakeWordStudio screen must NOT be overridden by ambient wake word",
                Screen.WakeWordStudio,
                viewModel.currentScreen.value
            )
        } finally {
            viewModel.cleanShutdown(null)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun unlinkedOrDeletedTargetChat_fallsBackToDefaultActiveChat_andBackgroundHeadsUpAutoCancelsOnArrival() = runBlocking {
        val db = AppDatabase.getDatabase(app)
        val fallbackChatId = db.chatDao().insertChat(
            ChatSession(
                title = "Fallback Workspace",
                wakeWord = "Hey Gemini",
                isDefaultWakeChat = true
            )
        )
        val deletedChatId = db.chatDao().insertChat(
            ChatSession(
                title = "Deleted Legacy Session",
                wakeWord = "Old Phrase",
                isDefaultWakeChat = false,
                isDeleted = true
            )
        )

        val viewModel = MainViewModel(app)
        try {
            awaitCondition { viewModel.allChats.value.any { it.id == fallbackChatId } }

            // 1. Post high-importance heads-up fallback notification as if minimized on Note 20 5G
            val bgResult = WakeWordDetectionResult(
                wakeWord = WakeWord(
                    phrase = "Old Phrase",
                    triggerType = TriggerType.CHAT,
                    chatId = null,
                    targetChatId = deletedChatId,
                    chatTitle = "Deleted Legacy Session"
                ),
                matchedPhrase = "Old Phrase",
                followUpQuery = null,
                rawTranscript = "Old Phrase"
            )
            val launchIntent = WakeWordVoiceService.createChatLaunchIntent(app, bgResult)
            assertEquals(deletedChatId, launchIntent.getLongExtra(WakeWordVoiceService.EXTRA_WAKE_TARGET_CHAT_ID, -1L))
            assertTrue(launchIntent.getBooleanExtra(WakeWordVoiceService.EXTRA_WAKE_AUTO_START_LISTENING, false))

            WakeWordVoiceService.postWakeWordReadyCueNotification(app, bgResult)
            val notificationManager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val shadowNotificationManager = Shadows.shadowOf(notificationManager)
            val postedHeadsUp = shadowNotificationManager.getNotification(WakeWordVoiceService.NOTIFICATION_ID_WAKE_READY)
            assertNotNull("Background wake must post heads-up fallback notification", postedHeadsUp)
            assertEquals(
                NotificationCompat.CATEGORY_CALL,
                postedHeadsUp.category
            )

            // 2. Arrive in MainActivity with deleted targetChatId -> routes to fallbackChatId, cancels heads-up notification, starts listening
            val resolvedSession = viewModel.handleIncomingBackgroundWakeIntent(
                matchedPhrase = "Old Phrase",
                explicitTargetChatId = deletedChatId,
                initialQuery = null,
                autoStartListening = true
            )
            assertNotNull(resolvedSession)
            assertEquals(
                "Deleted target chat must fall back to active default/contextual chat",
                fallbackChatId,
                resolvedSession?.id
            )
            assertEquals(Screen.Chat(fallbackChatId), viewModel.currentScreen.value)
            assertTrue(
                "Background wake intent arrival with standalone phrase must start voice listening immediately",
                viewModel.isInChatDictationActive.value
            )
            val remainingNotification = shadowNotificationManager.getNotification(WakeWordVoiceService.NOTIFICATION_ID_WAKE_READY)
            assertEquals(
                "Heads-up fallback notification must auto-cancel upon opening target chat",
                null,
                remainingNotification
            )
        } finally {
            viewModel.cleanShutdown(null)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
