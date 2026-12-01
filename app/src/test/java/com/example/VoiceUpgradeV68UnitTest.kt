package com.example

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.example.analytics.AnalyticsTriggerCategory
import com.example.analytics.AnalyticsTriggerEvent
import com.example.analytics.WakeAndCommandAnalyticsManager
import com.example.analytics.WakeWordAnalyticsGranularity
import com.example.data.model.ChatSession
import com.example.util.AppSettingsManager
import com.example.util.GeminiProcessingMode
import com.example.util.ListeningWaveformTheme
import com.example.voice.BatterySaverMonitorWorker
import com.example.voice.SyncThrottleTier
import com.example.voice.VoiceGestureActionType
import com.example.voice.VoiceGestureManager
import com.example.voice.VoiceGestureShortcut
import com.example.voice.VoiceRoutingOutcome
import com.example.voice.WakeWordRoutingEngine
import com.example.voice.WakeWordVoiceService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VoiceUpgradeV68UnitTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
        VoiceGestureManager.init(context)
        WakeWordVoiceService.setSleepMode(false)
        WakeWordVoiceService.setIntentionallyPaused(false)
        WakeAndCommandAnalyticsManager.resetForTests()
    }

    @After
    fun tearDown() {
        WakeWordVoiceService.setSleepMode(false)
        WakeWordVoiceService.setIntentionallyPaused(false)
        AppSettingsManager.setGeminiProcessingMode(context, GeminiProcessingMode.ONLINE)
        AppSettingsManager.setTtsSpeechPitch(context, 1.0f)
        WakeAndCommandAnalyticsManager.resetForTests()
    }

    @Test
    fun `analytics snapshot builds daily and weekly wake word activation trends`() {
        val nowMs = 1_764_000_000_000L
        val oneDayMs = 86_400_000L
        val events = listOf(
            AnalyticsTriggerEvent(
                phraseOrCommand = "Hey Gemini",
                category = AnalyticsTriggerCategory.WAKE_WORD,
                success = true,
                timestampMs = nowMs
            ),
            AnalyticsTriggerEvent(
                phraseOrCommand = "Hey Gemini",
                category = AnalyticsTriggerCategory.WAKE_WORD,
                success = true,
                timestampMs = nowMs - oneDayMs
            ),
            AnalyticsTriggerEvent(
                phraseOrCommand = "Hey Nebula",
                category = AnalyticsTriggerCategory.WAKE_WORD,
                success = true,
                timestampMs = nowMs - (8L * oneDayMs)
            ),
            AnalyticsTriggerEvent(
                phraseOrCommand = "Hey Gemini",
                category = AnalyticsTriggerCategory.WAKE_WORD,
                success = true,
                timestampMs = nowMs - (16L * oneDayMs)
            )
        )

        val snapshot = WakeAndCommandAnalyticsManager.buildLast30DaysWakeWordUsageSnapshot(
            nowMs = nowMs,
            eventsOverride = events,
            knownWakeWords = listOf("Hey Gemini", "Hey Nebula")
        )

        assertEquals(30, snapshot.dailyPoints.size)
        assertTrue(snapshot.weeklyPoints.isNotEmpty())
        assertEquals(4, snapshot.totalWakeHits30d)
        assertEquals(4, snapshot.weeklyPoints.sumOf { it.totalHits })
        assertTrue(snapshot.peakWeekHits >= 2)
        assertEquals("Daily", WakeWordAnalyticsGranularity.DAILY.displayLabel)
        assertEquals("Weekly", WakeWordAnalyticsGranularity.WEEKLY.displayLabel)
    }

    @Test
    fun `listening waveform styles append modern classic and minimalist choices after original six`() {
        val themes = ListeningWaveformTheme.entries
        assertEquals(9, themes.size)
        assertEquals(ListeningWaveformTheme.MODERN_PULSE, themes[6])
        assertEquals(ListeningWaveformTheme.CLASSIC_WAVE, themes[7])
        assertEquals(ListeningWaveformTheme.MINIMALIST_GLOW, themes[8])

        AppSettingsManager.setListeningWaveformTheme(context, ListeningWaveformTheme.MINIMALIST_GLOW)
        assertEquals(ListeningWaveformTheme.MINIMALIST_GLOW, AppSettingsManager.listeningWaveformThemeState.value)
        assertEquals(ListeningWaveformTheme.CLASSIC_WAVE, ListeningWaveformTheme.fromName("classic"))
        assertEquals(ListeningWaveformTheme.MODERN_PULSE, ListeningWaveformTheme.fromName("Modern Pulse"))
    }

    @Test
    fun `tts pitch slider clamps range and speaking haptics plus tutorial flags persist`() {
        AppSettingsManager.setTtsSpeechPitch(context, 0.2f)
        assertEquals(0.5f, AppSettingsManager.getTtsSpeechPitch(context), 0.001f)

        AppSettingsManager.setTtsSpeechPitch(context, 3.0f)
        assertEquals(2.0f, AppSettingsManager.getTtsSpeechPitch(context), 0.001f)

        AppSettingsManager.setTtsSpeechPitch(context, 1.45f)
        assertEquals(1.45f, AppSettingsManager.getTtsSpeechPitch(context), 0.001f)

        AppSettingsManager.setAssistantSpeakingHapticEnabled(context, false)
        assertFalse(AppSettingsManager.isAssistantSpeakingHapticEnabled(context))
        AppSettingsManager.setAssistantSpeakingHapticEnabled(context, true)
        assertTrue(AppSettingsManager.isAssistantSpeakingHapticEnabled(context))

        AppSettingsManager.setVoiceGestureTutorialCompleted(context, false)
        assertFalse(AppSettingsManager.hasCompletedVoiceGestureTutorial(context))
        AppSettingsManager.setVoiceGestureTutorialCompleted(context, true)
        assertTrue(AppSettingsManager.hasCompletedVoiceGestureTutorial(context))
    }

    @Test
    fun `battery observer throttles background sync below configurable user threshold`() {
        val normalTier = BatterySaverMonitorWorker.resolveSyncThrottleTier(
            batteryPercent = 48,
            isCharging = false,
            isSystemPowerSaveMode = false,
            throttleEnabled = true,
            userThresholdPercent = 35
        )
        assertEquals(SyncThrottleTier.NORMAL_15M, normalTier)

        val throttledTier = BatterySaverMonitorWorker.resolveSyncThrottleTier(
            batteryPercent = 30,
            isCharging = false,
            isSystemPowerSaveMode = false,
            throttleEnabled = true,
            userThresholdPercent = 35
        )
        assertEquals(SyncThrottleTier.THROTTLED_60M, throttledTier)

        val chargingNormalTier = BatterySaverMonitorWorker.resolveSyncThrottleTier(
            batteryPercent = 22,
            isCharging = true,
            isSystemPowerSaveMode = false,
            throttleEnabled = true,
            userThresholdPercent = 35
        )
        assertEquals(SyncThrottleTier.NORMAL_15M, chargingNormalTier)

        val conservationTier = BatterySaverMonitorWorker.resolveSyncThrottleTier(
            batteryPercent = 12,
            isCharging = false,
            isSystemPowerSaveMode = false,
            throttleEnabled = true,
            userThresholdPercent = 35
        )
        assertEquals(SyncThrottleTier.DEEP_CONSERVATION_120M, conservationTier)

        val updatedState = BatterySaverMonitorWorker.setBackgroundSyncThrottleSettings(
            context = context,
            enabled = true,
            thresholdPercent = 40
        )
        assertTrue(updatedState.backgroundSyncThrottleEnabled)
        assertEquals(40, updatedState.syncBatteryThresholdPercent)
    }

    @Test
    fun `offline processing toggle keeps local keyword detection active offline`() {
        AppSettingsManager.setGeminiProcessingMode(context, GeminiProcessingMode.ONLINE)
        assertFalse(WakeWordVoiceService.isOfflineLocalKeywordDetectionActive(context))

        AppSettingsManager.setGeminiProcessingMode(context, GeminiProcessingMode.OFFLINE)
        assertTrue(WakeWordVoiceService.isOfflineLocalKeywordDetectionActive(context))

        WakeWordVoiceService.setSleepMode(true)
        assertFalse(WakeWordVoiceService.isOfflineLocalKeywordDetectionActive(context))

        WakeWordVoiceService.setSleepMode(false)
        assertTrue(WakeWordVoiceService.isOfflineLocalKeywordDetectionActive(context))
    }

    @Test
    fun `custom chat voice shortcut routes post wake recognition directly to chat and starts dictation`() {
        val workChat = ChatSession(
            id = 42L,
            title = "Work Sprint",
            wakeWord = "hey gemi",
            isDefaultWakeChat = false
        )
        val generalChat = ChatSession(
            id = 1L,
            title = "General Assistant",
            wakeWord = "hey gemini",
            isDefaultWakeChat = true
        )

        VoiceGestureManager.setMasterEnabled(context, true)
        VoiceGestureManager.saveShortcuts(
            context,
            listOf(
                VoiceGestureShortcut(
                    id = "sc_work",
                    triggerPhrase = "work sprint",
                    actionType = VoiceGestureActionType.OPEN_CHAT_AND_DICTATE,
                    isEnabled = true,
                    targetChatId = 42L,
                    targetChatTitle = "Work Sprint"
                )
            )
        )

        var navigatedChatId = -1L
        var navigatedQuery: String? = "UNSET"
        var startedDictation = false

        val directDictateResult = WakeWordRoutingEngine.parseAndNavigateChatIntentFromWake(
            context = context,
            rawTranscript = "Hey Gemi work sprint",
            matchedWakePhrase = "Hey Gemi",
            chats = listOf(generalChat, workChat),
            isAppForegrounded = true,
            onForegroundNavigate = { chat, query, dictate ->
                navigatedChatId = chat.id
                navigatedQuery = query
                startedDictation = dictate
            }
        )

        assertEquals(42L, directDictateResult.targetChat?.id)
        assertEquals("sc_work", directDictateResult.matchedShortcut?.id)
        assertTrue(directDictateResult.startImmediateDictation)
        assertNull(directDictateResult.remainingQuery)
        assertTrue(directDictateResult.intentDispatched)
        assertEquals(42L, navigatedChatId)
        assertNull(navigatedQuery)
        assertTrue(startedDictation)

        val trailingQueryResult = WakeWordRoutingEngine.parseAndNavigateChatIntentFromWake(
            context = context,
            rawTranscript = "Hey Gemi work sprint summarize release blockers",
            matchedWakePhrase = "Hey Gemi",
            chats = listOf(generalChat, workChat),
            isAppForegrounded = true,
            onForegroundNavigate = { _, _, _ -> }
        )

        assertEquals(42L, trailingQueryResult.targetChat?.id)
        assertFalse(trailingQueryResult.startImmediateDictation)
        assertEquals("summarize release blockers", trailingQueryResult.remainingQuery)
    }

    @Test
    fun `wake trigger log entry and simulation retrigger verify handoff cleanly`() {
        val logEntry = WakeWordRoutingEngine.recordVoiceInteraction(
            context = context,
            detectedWakePhrase = "Hey Nebula",
            rawTranscript = "Hey Nebula open notes",
            followUpQuery = "open notes",
            routingOutcome = VoiceRoutingOutcome.ROUTED_TO_CHAT,
            targetChatId = 7L,
            targetChatTitle = "Project Notes"
        )
        assertEquals("Hey Nebula", logEntry.detectedWakePhrase)

        val simReport = WakeWordVoiceService.simulateWakeWordDetectionFlow(
            context = context,
            wakePhraseOverride = logEntry.detectedWakePhrase,
            simulatedFollowUpQuery = logEntry.followUpQuery,
            dispatchToDetectionCallbacks = false
        )
        assertNotNull(simReport)
        assertTrue(simReport.processingAndMatchingPassed)
        assertTrue(simReport.synchronousMicHandoffVerified)
    }

    @Test
    fun `play store v68 release metadata and manifest permissions remain compliant`() {
        assertEquals(71, BuildConfig.VERSION_CODE)
        assertEquals("71.0", BuildConfig.VERSION_NAME)
        assertEquals("com.aistudio.geminiwake.vztrkq", BuildConfig.APPLICATION_ID)
        assertEquals("Gemi", context.getString(R.string.app_name))
        assertTrue("Play Store targetSdk must be >= 36", context.applicationInfo.targetSdkVersion >= 36)

        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        )
        val requested = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertFalse(requested.contains("com.google.android.gms.permission.AD_ID"))
        assertFalse(requested.contains("android.permission.READ_EXTERNAL_STORAGE"))
        assertFalse(requested.contains("android.permission.WRITE_EXTERNAL_STORAGE"))
        assertFalse(requested.contains("android.permission.READ_MEDIA_IMAGES"))
        assertFalse(requested.contains("android.permission.READ_MEDIA_VIDEO"))
    }
}
