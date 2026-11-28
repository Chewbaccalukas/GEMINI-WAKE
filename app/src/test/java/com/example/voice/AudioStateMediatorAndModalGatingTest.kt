package com.example.voice

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.game.AdventureEngine
import com.example.studio.reddit.RedditReplyWatcherManager
import com.example.studio.reddit.WatchedRedditPost
import com.example.tracker.OfflineTrackerAuditLogger
import com.example.tracker.ProgrammableTrackerManager
import com.example.tracker.ScheduledTaskCategory
import com.example.tracker.ScheduledTaskEntity
import com.example.tracker.TrackerDatabase
import com.example.tracker.VoiceTrackerConfirmationState
import com.example.ui.components.AudioGatedInAppVisualBanner
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.NotificationDeliveryMode
import com.example.util.ReplyNotificationHelper
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class AudioStateMediatorAndModalGatingTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context
    private lateinit var inMemoryTrackerDb: TrackerDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AudioStateMediator.resetForTest()
        AppSettingsManager.ensureInitialized(context)
        AppSettingsManager.setNotificationDeliveryMode(context, NotificationDeliveryMode.AUDIBLE)
        AppSettingsManager.setQuietModeEnabled(context, false)

        ProgrammableTrackerManager.resetForTesting()
        TrackerDatabase.clearInstanceForTesting()
        inMemoryTrackerDb = TrackerDatabase.buildInMemory(context, allowMainThreadQueries = true)
        ProgrammableTrackerManager.ensureInitialized(context, databaseOverride = inMemoryTrackerDb)
        OfflineTrackerAuditLogger.clearLog(context)
    }

    @After
    fun tearDown() {
        AudioStateMediator.resetForTest()
        ProgrammableTrackerManager.resetForTesting()
        if (::inMemoryTrackerDb.isInitialized) {
            inMemoryTrackerDb.close()
        }
        TrackerDatabase.clearInstanceForTesting()
        OfflineTrackerAuditLogger.clearLog(context)
        AppSettingsManager.setNotificationDeliveryMode(context, NotificationDeliveryMode.AUDIBLE)
    }

    @Test
    fun globalAudioGating_defersSuppressedCues_andConsolidatesSingleChimeAfter300msIdleSettle() {
        val schedulerDispatcher = StandardTestDispatcher()
        var nowMs = 1_000L
        val consolidatedBatches = mutableListOf<List<DeferredAudibleAlert>>()
        AudioStateMediator.configureForTest(
            dispatcher = schedulerDispatcher,
            clockMs = { nowMs },
            onConsolidatedChime = { batch -> consolidatedBatches += batch }
        )

        val activeStates = listOf(
            VoiceActivityState.LISTENING,
            VoiceActivityState.DICTATING,
            VoiceActivityState.PROCESSING,
            VoiceActivityState.RECONNECTING
        )

        var directExecutions = 0
        for (state in activeStates) {
            nowMs += 250L
            AudioStateMediator.updateVoiceActivityState(state, "test_${state.name}")
            assertTrue("State $state must gate audible feedback", AudioStateMediator.shouldSuppressAudibleFeedback())
            assertTrue(AudioStateMediator.disciplineState.value.isVisualHapticOnlyMode)
            assertEquals(
                NotificationDeliveryMode.VIBRATION,
                AudioStateMediator.resolveEffectiveNotificationDeliveryMode(NotificationDeliveryMode.AUDIBLE)
            )
            assertEquals(
                NotificationDeliveryMode.SILENT,
                AudioStateMediator.resolveEffectiveNotificationDeliveryMode(NotificationDeliveryMode.SILENT)
            )

            val played = AudioStateMediator.dispatchSystemCue(
                context = context,
                category = "TEST_${state.name}",
                summary = "Cue during ${state.name}",
                emitVisualBanner = true
            ) {
                directExecutions++
            }
            assertFalse("Audible cue must be suppressed during $state", played)
            assertTrue(AudioStateMediator.inAppVisualAlert.value?.visualHapticOnly == true)
        }

        assertEquals(0, directExecutions)
        assertEquals(activeStates.size, AudioStateMediator.disciplineState.value.suppressedAudibleCount)
        assertEquals(activeStates.size, AudioStateMediator.getDeferredQueueSnapshot().size)

        // Transition back to IDLE: immediate settle is still silent while 300ms buffer counts down
        AudioStateMediator.updateVoiceActivityState(VoiceActivityState.IDLE, "test_return_idle")
        assertFalse(AudioStateMediator.shouldSuppressAudibleFeedback())
        assertFalse(AudioStateMediator.disciplineState.value.isVisualHapticOnlyMode)

        schedulerDispatcher.scheduler.advanceTimeBy(AudioStateMediator.POST_TTS_SETTLE_BUFFER_MS - 1L)
        schedulerDispatcher.scheduler.runCurrent()
        assertEquals("No chime may play before 300ms settle completes", 0, consolidatedBatches.size)

        // Completing >= 300ms at IDLE flushes all 4 deferred cues into ONE single consolidated chime
        nowMs += AudioStateMediator.POST_TTS_SETTLE_BUFFER_MS
        schedulerDispatcher.scheduler.advanceTimeBy(2L)
        schedulerDispatcher.scheduler.runCurrent()
        assertEquals(1, consolidatedBatches.size)
        assertEquals(activeStates.size, consolidatedBatches.first().size)
        assertEquals(1, AudioStateMediator.disciplineState.value.consolidatedChimeCount)
        assertEquals(0, AudioStateMediator.getDeferredQueueSnapshot().size)

        // Subsequent IDLE cue plays normally without deferral
        val playedWhileIdle = AudioStateMediator.dispatchSystemCue(
            context = context,
            category = "TEST_IDLE",
            summary = "Cue while IDLE"
        ) {
            directExecutions++
        }
        assertTrue(playedWhileIdle)
        assertEquals(1, directExecutions)
    }

    @Test
    fun deferredAudibleQueue_cancelsFlushOnSpeechResumeBefore300ms_andDiscardsExpiredOver60s() {
        val schedulerDispatcher = StandardTestDispatcher()
        var nowMs = 10_000L
        val consolidatedBatches = mutableListOf<List<DeferredAudibleAlert>>()
        AudioStateMediator.configureForTest(
            dispatcher = schedulerDispatcher,
            clockMs = { nowMs },
            onConsolidatedChime = { batch -> consolidatedBatches += batch }
        )

        // Enqueue an old alert and a fresh alert
        AudioStateMediator.updateVoiceActivityState(VoiceActivityState.DICTATING, "dictate_start")
        AudioStateMediator.dispatchInAppAlert(
            context = context,
            title = "Old Alert",
            message = "Should expire after 60s",
            category = "OLD",
            audibleChime = {}
        )

        // Return to IDLE, then resume LISTENING at 200ms (< 300ms settle buffer) -> MUST cancel flush!
        AudioStateMediator.updateVoiceActivityState(VoiceActivityState.IDLE, "brief_pause")
        schedulerDispatcher.scheduler.advanceTimeBy(200L)
        schedulerDispatcher.scheduler.runCurrent()
        AudioStateMediator.updateVoiceActivityState(VoiceActivityState.LISTENING, "user_resumed_early")
        schedulerDispatcher.scheduler.advanceTimeBy(500L)
        schedulerDispatcher.scheduler.runCurrent()
        assertEquals("Resuming voice activity <300ms must cancel pending chime", 0, consolidatedBatches.size)
        assertEquals(1, AudioStateMediator.getDeferredQueueSnapshot().size)

        // Advance clock by 61 seconds (> 60s TTL) and enqueue one fresh alert
        nowMs += AudioStateMediator.DEFERRED_ALERT_TTL_MS + 1_000L
        AudioStateMediator.dispatchSystemCue(
            context = context,
            category = "FRESH",
            summary = "Fresh valid cue"
        ) {}

        // Now settle at IDLE >= 300ms -> expired alert discarded, fresh alert triggers 1 consolidated chime
        AudioStateMediator.updateVoiceActivityState(VoiceActivityState.IDLE, "final_idle")
        nowMs += AudioStateMediator.POST_TTS_SETTLE_BUFFER_MS
        schedulerDispatcher.scheduler.advanceTimeBy(AudioStateMediator.POST_TTS_SETTLE_BUFFER_MS + 10L)
        schedulerDispatcher.scheduler.runCurrent()

        assertEquals(1, consolidatedBatches.size)
        assertEquals(listOf("FRESH"), consolidatedBatches.single().map { it.category })
        assertEquals(1, AudioStateMediator.disciplineState.value.expiredDeferredCount)
        assertEquals(1, AudioStateMediator.disciplineState.value.consolidatedChimeCount)
    }

    @Test
    fun notificationsAndAdventureCues_gateChannelsAndSuppressSoundWhenVoiceStateNotIdle() {
        Shadows.shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNotificationManager = Shadows.shadowOf(notificationManager)

        // 1. ReplyNotificationHelper while LISTENING -> uses SILENT_GATED_CHANNEL_ID & suppresses audio
        AudioStateMediator.updateVoiceActivityState(VoiceActivityState.LISTENING, "test_notif_listening")
        val postedGated = ReplyNotificationHelper.notifyModelReplyIfBackgroundedOrScreenOff(
            context = context,
            notifySettingEnabled = true,
            isAppInForeground = false,
            chatId = 101L,
            chatTitle = "Workbench",
            replyText = "Diagnostic complete"
        )
        assertTrue(postedGated)
        val replyNotif = shadowNotificationManager.allNotifications.firstOrNull { notif ->
            notif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.contains("Diagnostic complete") == true
        }
        assertNotNull("Expected gated reply notification to be posted", replyNotif)
        assertEquals(ReplyNotificationHelper.SILENT_GATED_CHANNEL_ID, replyNotif!!.channelId)
        assertNull("Audio-gated notification must not attach audible sound", replyNotif.sound)
        assertEquals(0, replyNotif.defaults and Notification.DEFAULT_SOUND)

        // 2. RedditReplyWatcherManager while DICTATING -> uses SILENT_GATED_NOTIFICATION_CHANNEL_ID
        AudioStateMediator.updateVoiceActivityState(VoiceActivityState.DICTATING, "test_reddit_dictating")
        val watchedPost = WatchedRedditPost(
            id = "post_1",
            postUrl = "https://www.reddit.com/r/Android/comments/abc123/test/",
            jsonUrl = "https://www.reddit.com/r/Android/comments/abc123/test/.json",
            title = "Gemi Build Notes",
            subreddit = "Android",
            lastKnownCommentCount = 12
        )
        val postedReddit = RedditReplyWatcherManager.notifyNewReplies(context, watchedPost, 3)
        assertTrue(postedReddit)
        val redditNotif = shadowNotificationManager.allNotifications.firstOrNull { notif ->
            notif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.contains("Gemi Build Notes") == true
        }
        assertNotNull("Expected gated Reddit notification to be posted", redditNotif)
        assertEquals(RedditReplyWatcherManager.SILENT_GATED_NOTIFICATION_CHANNEL_ID, redditNotif!!.channelId)
        assertNull(redditNotif.sound)

        // 3. Adventure cues suppress chimes during PROCESSING
        val suppressedBefore = AudioStateMediator.disciplineState.value.suppressedAudibleCount
        AudioStateMediator.updateVoiceActivityState(VoiceActivityState.PROCESSING, "test_adventure_processing")
        AdventureEngine.playQuestAddedFeedback(context)
        AdventureEngine.playQuestCompletedFeedback(context)
        assertEquals(suppressedBefore + 2, AudioStateMediator.disciplineState.value.suppressedAudibleCount)

        // 4. ReplyNotificationHelper while IDLE -> restores normal CHANNEL_ID
        AudioStateMediator.updateVoiceActivityState(VoiceActivityState.IDLE, "test_notif_idle")
        val postedIdle = ReplyNotificationHelper.notifyModelReplyIfBackgroundedOrScreenOff(
            context = context,
            notifySettingEnabled = true,
            isAppInForeground = false,
            chatId = 102L,
            chatTitle = "Workbench",
            replyText = "Idle audible notification"
        )
        assertTrue(postedIdle)
        val idleNotif = shadowNotificationManager.allNotifications.firstOrNull { notif ->
            notif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.contains("Idle audible notification") == true
        }
        assertNotNull("Expected IDLE reply notification to be posted", idleNotif)
        assertEquals(ReplyNotificationHelper.CHANNEL_ID, idleNotif!!.channelId)
    }

    @Test
    fun snippetAudioPlayer_pausesHandsFreeFirst_andGuaranteesMicResumeOnErrorCompletionAndException() {
        var handsFreeActive = true
        val events = mutableListOf<String>()

        AudioStateMediator.registerHandsFreePlaybackHooks(
            isHandsFreeActive = { handsFreeActive },
            onPauseForPlayback = { reason ->
                handsFreeActive = false
                events += "PAUSE:$reason"
            },
            onResumeAfterPlayback = { reason ->
                handsFreeActive = true
                events += "RESUME:$reason"
            }
        )
        AudioStateMediator.updateVoiceActivityState(VoiceActivityState.LISTENING, "test_hands_free_on")

        val testScope = TestScope(UnconfinedTestDispatcher())
        val player = SnippetAudioPlayer(scope = testScope, playbackLeaseCoordinator = AudioStateMediator)

        // Case A: MediaPlayer prepare() throws IOException -> try/finally MUST resume Hands-Free mic immediately!
        val corruptM4a = File(context.cacheDir, "corrupt_test_snippet.m4a").apply {
            writeBytes(byteArrayOf(0x01, 0x02, 0x03, 0x04))
        }
        player.mediaPlayerFactoryForTest = { FakeMediaPlayer(throwOnPrepare = true) }
        player.play(corruptM4a)

        assertTrue("Hands-Free mic must resume when prepare() throws", handsFreeActive)
        assertFalse(AudioStateMediator.disciplineState.value.isHandsFreePausedForUserPlayback)
        assertNull(AudioStateMediator.disciplineState.value.activePlaybackLeaseToken)
        assertTrue(events.any { it.startsWith("PAUSE:") })
        assertTrue(events.any { it.startsWith("RESUME:") })

        // Case B: MediaPlayer starts, pauses Hands-Free first, then OnErrorListener fires -> MUST resume mic!
        events.clear()
        val fakeErrorPlayer = FakeMediaPlayer(throwOnPrepare = false)
        player.mediaPlayerFactoryForTest = { fakeErrorPlayer }
        player.play(corruptM4a)

        assertFalse("Hands-Free mic must be paused BEFORE/DURING active playback", handsFreeActive)
        assertTrue(AudioStateMediator.disciplineState.value.isHandsFreePausedForUserPlayback)
        assertNotNull(AudioStateMediator.disciplineState.value.activePlaybackLeaseToken)

        fakeErrorPlayer.triggerError(MediaPlayer.MEDIA_ERROR_SERVER_DIED, -1004)
        assertTrue("Hands-Free mic must resume via OnErrorListener", handsFreeActive)
        assertFalse(AudioStateMediator.disciplineState.value.isHandsFreePausedForUserPlayback)
        assertNull(AudioStateMediator.disciplineState.value.activePlaybackLeaseToken)

        // Case C: MediaPlayer starts, then OnCompletionListener fires -> MUST resume mic!
        val fakeCompletePlayer = FakeMediaPlayer(throwOnPrepare = false)
        player.mediaPlayerFactoryForTest = { fakeCompletePlayer }
        player.play(corruptM4a)
        assertFalse(handsFreeActive)

        fakeCompletePlayer.triggerCompletion()
        assertTrue("Hands-Free mic must resume via OnCompletionListener", handsFreeActive)
        assertFalse(AudioStateMediator.disciplineState.value.isHandsFreePausedForUserPlayback)

        // Case D: Missing/empty file never leaves Hands-Free stuck paused
        val missingFile = File(context.cacheDir, "does_not_exist_snippet.m4a")
        missingFile.delete()
        player.play(missingFile)
        assertTrue(handsFreeActive)
        assertFalse(AudioStateMediator.disciplineState.value.isHandsFreePausedForUserPlayback)

        // Case E: Active PCM playback stopped mid-flight via stop() releases lease immediately
        player.playPcmOrWavBytes(ByteArray(3200) { 1 }, label = "pcm_stop_test")
        player.stop()
        assertTrue(handsFreeActive)
        assertFalse(AudioStateMediator.disciplineState.value.isHandsFreePausedForUserPlayback)

        player.release()
        corruptM4a.delete()
    }

    @Test
    fun commandUtteranceFilter_andTrackerModalGating_requireWakePrefixOrExactStandalone_andBlockDictation() {
        // 1. Direct CommandUtteranceFilter matrix
        assertTrue(
            CommandUtteranceFilter.evaluateModalCommand(
                rawTranscript = "Confirm",
                voiceActivityState = VoiceActivityState.LISTENING
            ) is ModalUtteranceFilterResult.QualifiedConfirm
        )
        assertTrue(
            CommandUtteranceFilter.evaluateModalCommand(
                rawTranscript = "Hey Gemini, confirm",
                voiceActivityState = VoiceActivityState.LISTENING
            ) is ModalUtteranceFilterResult.QualifiedConfirm
        )
        assertTrue(
            CommandUtteranceFilter.evaluateModalCommand(
                rawTranscript = "Cancel",
                voiceActivityState = VoiceActivityState.IDLE
            ) is ModalUtteranceFilterResult.QualifiedCancel
        )
        assertTrue(
            CommandUtteranceFilter.evaluateModalCommand(
                rawTranscript = "Hey Gemi, cancel it",
                voiceActivityState = VoiceActivityState.LISTENING
            ) is ModalUtteranceFilterResult.QualifiedCancel
        )

        // Blocked during DICTATING even for exact or wake-prefixed commands
        assertTrue(
            CommandUtteranceFilter.evaluateModalCommand(
                rawTranscript = "Confirm",
                voiceActivityState = VoiceActivityState.DICTATING
            ) is ModalUtteranceFilterResult.BlockedDuringDictation
        )
        assertTrue(
            CommandUtteranceFilter.evaluateModalCommand(
                rawTranscript = "Hey Gemini, cancel",
                voiceActivityState = VoiceActivityState.DICTATING
            ) is ModalUtteranceFilterResult.BlockedDuringDictation
        )

        // Rejects conversational speech containing modal keywords at token index >= 1 as ConversationalBleed
        val lateConfirm = CommandUtteranceFilter.evaluateModalCommand(
            rawTranscript = "I think we should confirm later",
            voiceActivityState = VoiceActivityState.LISTENING
        )
        assertTrue(lateConfirm is ModalUtteranceFilterResult.RejectedConversational)
        assertTrue(
            (lateConfirm as ModalUtteranceFilterResult.RejectedConversational).shapeResult is UtteranceShapeResult.ConversationalBleed
        )

        val longSentence = CommandUtteranceFilter.evaluateModalCommand(
            rawTranscript = "Yes I think we should confirm that meeting tomorrow",
            voiceActivityState = VoiceActivityState.LISTENING
        )
        assertTrue(longSentence is ModalUtteranceFilterResult.RejectedConversational)
        assertTrue(
            (longSentence as ModalUtteranceFilterResult.RejectedConversational).shapeResult is UtteranceShapeResult.ConversationalBleed
        )

        assertTrue(
            CommandUtteranceFilter.evaluateModalCommand(
                rawTranscript = "Do not confirm yet",
                voiceActivityState = VoiceActivityState.LISTENING
            ) is ModalUtteranceFilterResult.RejectedConversational
        )

        // UtteranceShapeFilter direct index-0 checks with optional wake prefix
        val wakeProceed = UtteranceShapeFilter.evaluateModalUtterance(
            rawTranscript = "Hey Gemini proceed",
            isFinal = true,
            voiceActivityState = VoiceActivityState.LISTENING
        )
        assertTrue(wakeProceed.isQualified)
        assertTrue(wakeProceed.hadWakePrefix)
        assertEquals(GateControlIntentType.CONFIRM, wakeProceed.intent)

        val bleedCheck = UtteranceShapeFilter.evaluateModalUtterance(
            rawTranscript = "I think we should confirm later",
            isFinal = true,
            voiceActivityState = VoiceActivityState.LISTENING
        )
        assertFalse(bleedCheck.isQualified)
        assertTrue(bleedCheck.shapeResult is UtteranceShapeResult.ConversationalBleed)
        assertEquals(4, bleedCheck.shapeResult.keywordIndex)

        // 2. End-to-end ProgrammableTrackerManager modal banner isolation
        val pending = VoiceTrackerConfirmationState(
            matchedWakePhrase = "Hydration",
            summaryTitle = "Schedule: Water Check",
            summaryDetail = "Test schedule confirmation",
            proposedSchedule = ScheduledTaskEntity(
                title = "Water Check",
                category = ScheduledTaskCategory.REMINDER,
                triggerAtEpochMs = System.currentTimeMillis() + 60_000L
            )
        )
        ProgrammableTrackerManager.stageConfirmation(pending)
        assertTrue(AudioStateMediator.isIsolatedModalActive())

        // Dictation transcript must NOT confirm or dismiss the modal
        assertFalse(
            ProgrammableTrackerManager.evaluateSpokenUtteranceForConfirmationOrTracking(
                context = context,
                rawTranscript = "Confirm",
                voiceActivityState = VoiceActivityState.DICTATING
            )
        )
        assertNotNull(ProgrammableTrackerManager.pendingVoiceConfirmation.value)

        // Conversational LISTENING transcript must NOT confirm or dismiss the modal
        assertFalse(
            ProgrammableTrackerManager.evaluateSpokenUtteranceForConfirmationOrTracking(
                context = context,
                rawTranscript = "yes please go ahead and confirm this later",
                voiceActivityState = VoiceActivityState.LISTENING
            )
        )
        assertNotNull(ProgrammableTrackerManager.pendingVoiceConfirmation.value)

        // Wake-prefixed exact cancel dismisses modal cleanly
        assertTrue(
            ProgrammableTrackerManager.evaluateSpokenUtteranceForConfirmationOrTracking(
                context = context,
                rawTranscript = "Hey Gemini, cancel",
                voiceActivityState = VoiceActivityState.LISTENING
            )
        )
        assertNull(ProgrammableTrackerManager.pendingVoiceConfirmation.value)
        assertFalse(AudioStateMediator.isIsolatedModalActive())
    }

    @Test
    fun audioGatedInAppVisualBanner_rendersVisualHapticBadgeAndAccessible48dpDismiss() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        var dismissed = false

        val alertEvent = InAppVisualAlertEvent(
            id = 42L,
            title = "REPLY_NOTIFICATION",
            message = "Gemini replied silently while mic is listening",
            category = "REPLY_NOTIFICATION",
            visualHapticOnly = true
        )

        activity.setContent {
            GeminiWakeTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    AudioGatedInAppVisualBanner(
                        alert = alertEvent,
                        isHandsFreePausedForPlayback = false,
                        onDismiss = { dismissed = true }
                    )
                }
            }
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        composeTestRule.onNodeWithTag("audio_gated_in_app_banner").assertIsDisplayed()
        composeTestRule.onNodeWithTag("audio_gated_banner_badge").assertTextContains("Visual/Haptic Only", substring = true)
        composeTestRule.onNodeWithTag("audio_gated_banner_message").assertTextContains("Gemini replied silently", substring = true)
        composeTestRule.onNodeWithTag("audio_gated_banner_dismiss_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertTrue(dismissed)
    }

    /**
     * Lightweight MediaPlayer subclass avoiding external mocking frameworks while exercising
     * SnippetAudioPlayer's real `try/finally`, `OnCompletionListener`, and `OnErrorListener`.
     */
    private class FakeMediaPlayer(
        private val throwOnPrepare: Boolean = false
    ) : MediaPlayer() {
        private var completionListener: OnCompletionListener? = null
        private var errorListener: OnErrorListener? = null

        override fun setAudioAttributes(attributes: AudioAttributes?) {}
        override fun setDataSource(path: String?) {}
        override fun setOnCompletionListener(listener: OnCompletionListener?) {
            completionListener = listener
        }
        override fun setOnErrorListener(listener: OnErrorListener?) {
            errorListener = listener
        }
        override fun prepare() {
            if (throwOnPrepare) {
                throw IOException("Simulated prepare failure for corrupted audio")
            }
        }
        override fun setVolume(leftVolume: Float, rightVolume: Float) {}
        override fun start() {}
        override fun getDuration(): Int = 1200
        override fun isPlaying(): Boolean = false
        override fun stop() {}
        override fun reset() {}
        override fun release() {}

        fun triggerCompletion() {
            completionListener?.onCompletion(this)
        }

        fun triggerError(what: Int, extra: Int) {
            errorListener?.onError(this, what, extra)
        }
    }
}
