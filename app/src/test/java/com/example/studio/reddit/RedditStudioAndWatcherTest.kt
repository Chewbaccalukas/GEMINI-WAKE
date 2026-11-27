package com.example.studio.reddit

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.AppRoutes
import com.example.AppRoutes.toAppRoute
import com.example.Screen
import com.example.ui.diagnostics.UiRoutingDiagnosticScanner
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.voice.SpeechRecognitionCoordinator
import com.example.voice.VoiceCommandAction
import com.example.voice.VoiceCommandDispatcher
import com.example.voice.VoiceScreenDestination
import kotlinx.coroutines.runBlocking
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class RedditStudioAndWatcherTest {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        RedditPostStudioManager.clearAllDrafts(context)
        RedditReplyWatcherManager.clearAllWatchedPosts(context)
        RedditPostStudioManager.resetInMemoryCacheForTests()
        RedditReplyWatcherManager.resetInMemoryCacheForTests()
        Shadows.shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun tearDown() {
        RedditPostStudioManager.clearAllDrafts(context)
        RedditReplyWatcherManager.clearAllWatchedPosts(context)
        RedditPostStudioManager.resetInMemoryCacheForTests()
        RedditReplyWatcherManager.resetInMemoryCacheForTests()
    }

    @Test
    fun draftPersistence_savesLoadsDeletesAndRecoversFromCorruptJsonInFilesDir() {
        val draft1 = RedditPostDraft(
            id = "draft_1",
            subreddit = "r/androiddev",
            title = "WorkManager polling question",
            bodyMarkdown = "How are folks handling 15m periodic syncs?",
            flair = "Discussion"
        )
        RedditPostStudioManager.saveDraft(context, draft1)

        val persistedFile = File(context.filesDir, RedditPostStudioManager.DRAFTS_FILE_NAME)
        assertTrue("Drafts JSON must live in context.filesDir", persistedFile.exists())

        RedditPostStudioManager.resetInMemoryCacheForTests()
        val reloaded = RedditPostStudioManager.loadDrafts(context)
        assertEquals(1, reloaded.size)
        assertEquals("androiddev", reloaded.first().subreddit)
        assertEquals("WorkManager polling question", reloaded.first().title)
        assertEquals("Discussion", reloaded.first().flair)

        RedditPostStudioManager.deleteDraft(context, "draft_1")
        assertTrue(RedditPostStudioManager.loadDrafts(context).isEmpty())

        persistedFile.writeText("{not-valid-json", Charsets.UTF_8)
        assertTrue(
            "Corrupt JSON must degrade gracefully to empty list",
            RedditPostStudioManager.loadDrafts(context).isEmpty()
        )
    }

    @Test
    fun refinementHelpersAndSubmitUrlBuilder_produceValidMarkdownAndDeepLinks() {
        val (tightTitle, tightBody) = RedditPostStudioManager.refineDraft(
            title = "Basically I just want to ask about WorkManager",
            bodyMarkdown = "I really think that this is actually very helpful.",
            style = RedditRefinementStyle.TIGHTEN
        )
        assertFalse(tightTitle.contains("Basically", ignoreCase = true))
        assertFalse(tightBody.contains("actually", ignoreCase = true))

        val (_, bulletBody) = RedditPostStudioManager.refineDraft(
            title = "Setup steps",
            bodyMarkdown = "First check permissions. Then start the worker.",
            style = RedditRefinementStyle.BULLETIZE
        )
        assertTrue(bulletBody.contains("- First check permissions."))
        assertTrue(bulletBody.contains("- Then start the worker."))

        val (_, casualBody) = RedditPostStudioManager.refineDraft(
            title = "Update",
            bodyMarkdown = "In conclusion, utilize this helper regarding drafts.",
            style = RedditRefinementStyle.CASUAL_TONE
        )
        assertTrue(casualBody.contains("TL;DR:"))
        assertTrue(casualBody.contains("use"))
        assertTrue(casualBody.contains("about"))

        val submitUrl = RedditPostStudioManager.buildRedditSubmitUrl(
            subreddit = "r/Kotlin",
            title = "Coroutines tip",
            bodyMarkdown = "Use `withContext(Dispatchers.IO)`."
        )
        assertTrue(submitUrl.startsWith("https://www.reddit.com/r/Kotlin/submit?"))
        assertTrue(submitUrl.contains("title=Coroutines%20tip"))
    }

    @Test
    fun watcherUrlNormalization_andCommentCountDeltaTriggersLocalNotificationWithUserAgent() = runBlocking {
        assertEquals(
            "https://www.reddit.com/r/Android/comments/abc123/my_post/",
            RedditReplyWatcherManager.normalizePostUrl("https://old.reddit.com/r/Android/comments/abc123/my_post/?utm_source=share")
        )
        assertEquals(
            "https://www.reddit.com/r/Android/comments/abc123/my_post.json",
            RedditReplyWatcherManager.toPublicJsonUrl("np.reddit.com/r/Android/comments/abc123/my_post")
        )
        assertEquals(
            "https://www.reddit.com/comments/xyz789.json",
            RedditReplyWatcherManager.toPublicJsonUrl("https://redd.it/xyz789")
        )
        assertNull(RedditReplyWatcherManager.normalizePostUrl("https://example.com/not-reddit"))

        val observedUserAgents = mutableListOf<String>()
        var remoteCount = 5
        val fakeFetcher = RedditPostSnapshotFetcher { jsonUrl, userAgent ->
            observedUserAgents.add(userAgent)
            assertTrue(jsonUrl.endsWith(".json"))
            RedditPostSnapshot(
                title = "Note 20 5G Wake Word Tuning",
                subreddit = "Android",
                numComments = remoteCount,
                permalink = "/r/Android/comments/abc123/note20/"
            )
        }

        val addResult = RedditReplyWatcherManager.addWatchedPost(
            context = context,
            rawUrl = "https://www.reddit.com/r/Android/comments/abc123/note20/",
            fetcher = fakeFetcher
        )
        assertTrue(addResult.isSuccess)
        val added = addResult.getOrThrow()
        assertEquals(5, added.lastKnownCommentCount)
        assertEquals(RedditReplyWatcherManager.USER_AGENT, observedUserAgents.last())

        val watchedFile = File(context.filesDir, RedditReplyWatcherManager.WATCHED_FILE_NAME)
        assertTrue("Watched posts JSON must persist in filesDir", watchedFile.exists())

        val workInfos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(RedditReplyWatcherManager.UNIQUE_WORK_NAME)
            .get()
        assertTrue(
            "WorkManager periodic watcher must be enqueued when an active post exists",
            workInfos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }
        )

        val notifManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNotifManager = Shadows.shadowOf(notifManager)
        assertEquals(0, shadowNotifManager.allNotifications.size)

        // Increase remote comment count from 5 -> 8 (+3 new replies)
        remoteCount = 8
        val pollResult = RedditReplyWatcherManager.pollAllWatchedPostsNow(
            context = context,
            fetcher = fakeFetcher
        )
        assertEquals(1, pollResult.checkedCount)
        assertEquals(1, pollResult.notifiedPostsCount)
        assertEquals(3, pollResult.totalNewComments)
        assertTrue(observedUserAgents.all { it == "android:${com.example.BuildConfig.APPLICATION_ID}:v${com.example.BuildConfig.VERSION_NAME}" })

        val notifications = shadowNotifManager.allNotifications
        assertEquals("Expected 1 reply watcher notification", 1, notifications.size)
        val posted = notifications.first()
        val extras = posted.extras
        assertTrue(
            extras.getCharSequence(android.app.Notification.EXTRA_TITLE)
                ?.toString()
                ?.contains("3 new Reddit replies") == true
        )

        val updatedPosts = RedditReplyWatcherManager.loadWatchedPosts(context)
        assertEquals(8, updatedPosts.first().lastKnownCommentCount)
        assertEquals(3, updatedPosts.first().lastNewRepliesDelta)
    }

    @Test
    fun parseRedditListingJson_extractsTitleSubredditAndCommentCount() {
        val sampleRedditJson = """
            [
              {
                "kind": "Listing",
                "data": {
                  "children": [
                    {
                      "kind": "t3",
                      "data": {
                        "title": "Lenovo IdeaTab Gen 2 split-screen tips",
                        "subreddit": "androidtablets",
                        "num_comments": 14,
                        "permalink": "/r/androidtablets/comments/9988/tips/"
                      }
                    }
                  ]
                }
              }
            ]
        """.trimIndent()

        val snapshot = RedditReplyWatcherManager.parseRedditListingJson(sampleRedditJson)
        assertEquals("Lenovo IdeaTab Gen 2 split-screen tips", snapshot.title)
        assertEquals("androidtablets", snapshot.subreddit)
        assertEquals(14, snapshot.numComments)
    }

    @Test
    fun routingDiagnosticsAndVoiceCommands_includeRedditStudioAndWatcher() {
        assertTrue(AppRoutes.isValidRoute(AppRoutes.REDDIT_STUDIO))
        assertTrue(AppRoutes.isValidRoute(AppRoutes.REDDIT_WATCHER))
        assertEquals(AppRoutes.REDDIT_STUDIO, Screen.RedditPostStudio.toAppRoute())
        assertEquals(AppRoutes.REDDIT_WATCHER, Screen.RedditWatchedPosts.toAppRoute())

        val audit = UiRoutingDiagnosticScanner.runFullAudit(activeScreen = Screen.RedditPostStudio)
        assertTrue("UiRoutingDiagnosticScanner audit must pass", audit.allPassed)
        assertTrue(audit.checks.any { it.checkId == "route_reddit_studio" && it.passed })
        assertTrue(audit.checks.any { it.checkId == "route_reddit_watcher" && it.passed })

        val dispatcher = VoiceCommandDispatcher(
            SpeechRecognitionCoordinator(
                context = context,
                scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate)
            )
        )
        val studioAction = dispatcher.parseCommand("Hey Gemi open reddit studio")
        assertEquals(
            VoiceScreenDestination.REDDIT_STUDIO,
            (studioAction as VoiceCommandAction.NavigateToScreen).destination
        )
        val watcherAction = dispatcher.parseCommand("check reddit replies")
        assertEquals(
            VoiceScreenDestination.REDDIT_WATCHER,
            (watcherAction as VoiceCommandAction.NavigateToScreen).destination
        )
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun note20Viewport_rendersRedditPostStudioWith48dpTargetsAndRefinementChips() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                RedditPostStudioScreen(
                    onNavigateBack = {},
                    onOpenReplyWatcher = {},
                    geminiService = null
                )
            }
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        composeTestRule.onNodeWithTag("reddit_post_studio_screen").assertIsDisplayed()
        composeTestRule.onNodeWithTag("reddit_studio_back_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("reddit_studio_open_watcher_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("reddit_studio_tab_compose").assertIsDisplayed()
        composeTestRule.onNodeWithTag("reddit_studio_tab_saved").assertIsDisplayed()
        composeTestRule.onNodeWithTag("reddit_refine_tighten_chip")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    @Config(qualifiers = "w800dp-h1280dp-xhdpi")
    fun ideaTabGen2Viewport_rendersTwoPaneStudioAndWatchedPostsScreens() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            GeminiWakeTheme {
                RedditPostStudioScreen(
                    onNavigateBack = {},
                    onOpenReplyWatcher = {},
                    geminiService = null
                )
            }
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        // Both editor and saved drafts pane appear simultaneously on >= 600dp Lenovo IdeaTab Gen 2
        composeTestRule.onNodeWithTag("reddit_studio_generate_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("reddit_studio_empty_drafts").assertIsDisplayed()

        // Now verify RedditWatchedPostsScreen renders cleanly on tablet viewport too
        activity.setContent {
            GeminiWakeTheme {
                RedditWatchedPostsScreen(onNavigateBack = {})
            }
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        composeTestRule.onNodeWithTag("reddit_watched_posts_screen").assertIsDisplayed()
        composeTestRule.onNodeWithTag("reddit_watcher_add_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeTestRule.onNodeWithTag("reddit_watcher_empty_state").assertIsDisplayed()
        composeTestRule.onNodeWithTag("reddit_watcher_back_button").performClick()
        assertNotNull(RedditReplyWatcherManager.USER_AGENT)
    }
}
