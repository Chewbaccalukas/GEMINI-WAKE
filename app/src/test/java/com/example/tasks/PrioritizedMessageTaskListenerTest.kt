package com.example.tasks

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ChatMessage
import com.example.ui.screens.TasksWindowScreen
import com.example.util.ChatPriorityLevel
import com.example.util.TasksDataStoreManager
import com.example.voice.AudioStateMediator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class PrioritizedMessageTaskListenerTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PrioritizedMessageTaskListenerService.resetForTest()
        GoogleTasksRepository.resetForTest()
        VoiceTaskParser.resetForTest()
        AudioStateMediator.resetForTest()
        runBlocking {
            TasksDataStoreManager.clearListenerTrackingForTest(context)
        }
    }

    @After
    fun tearDown() {
        PrioritizedMessageTaskListenerService.resetForTest()
        GoogleTasksRepository.resetForTest()
        VoiceTaskParser.resetForTest()
        AudioStateMediator.resetForTest()
        runBlocking {
            TasksDataStoreManager.clearListenerTrackingForTest(context)
        }
    }

    @Test
    fun `listener converts priority chat, pinned turn, and urgent cue while deduplicating and filtering noise`() {
        runBlocking {
            withTimeout(25_000L) {
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                val recordedHttpCalls = mutableListOf<Triple<String, String, String?>>()

                GoogleTasksRepository.configureForTest(
                    isOnline = true,
                    isLowBatteryBlocked = false,
                    accessToken = "test_oauth_token",
                    httpTransport = TasksHttpTransport { method, url, _, body ->
                        recordedHttpCalls.add(Triple(method, url, body))
                        when (method) {
                            "POST" -> TasksHttpResponse(
                                code = 200,
                                body = JSONObject().put("id", "gtask_remote_${recordedHttpCalls.size}").toString()
                            )
                            else -> TasksHttpResponse(code = 200, body = "{}")
                        }
                    }
                )

                val repo = GoogleTasksRepository.getInstance(context)
                val now = System.currentTimeMillis()

                // Old historical message (10 minutes ago) in NORMAL chat -> should NOT convert unless pinned
                val oldHistoricalMsg = ChatMessage(
                    id = 101L,
                    chatId = 1L,
                    sender = "gemini",
                    content = "Send quarterly summary to finance team",
                    timestamp = now - 600_000L
                )
                val messagesFlow = MutableStateFlow(listOf(oldHistoricalMsg))
                val priorityFlow = MutableStateFlow<Map<Long, ChatPriorityLevel>>(
                    mapOf(1L to ChatPriorityLevel.NORMAL, 2L to ChatPriorityLevel.HIGH)
                )
                val pinnedFlow = MutableStateFlow<Set<Long>>(emptySet())

                try {
                    PrioritizedMessageTaskListenerService.start(
                        context = context,
                        messagesFlow = messagesFlow,
                        chatPriorityMapFlow = priorityFlow,
                        pinnedMessageIdsFlow = pinnedFlow,
                        tasksRepository = repo,
                        scope = scope,
                        dispatcher = Dispatchers.Default,
                        isOnlineOverride = true,
                        isLowPowerBlockedOverride = false
                    )
                    // Allow initial DataStore config emission & baseline snapshot evaluation
                    PrioritizedMessageTaskListenerService.telemetryState.first { it.isListening }
                    delay(150L)

                    assertFalse(repo.tasksState.value.any { it.sourceMessageId == 101L })

                    // 1. Add: Priority chat actionable message + Priority chat trivial noise + Normal chat urgent cue + Normal chat chit-chat
                    val priorityChatMsg = ChatMessage(
                        id = 201L,
                        chatId = 2L,
                        sender = "user",
                        content = "Deploy hotfix for wake-word latency tomorrow",
                        timestamp = now
                    )
                    val trivialNoiseMsg = ChatMessage(
                        id = 202L,
                        chatId = 2L,
                        sender = "user",
                        content = "ok",
                        timestamp = now + 10
                    )
                    val urgentCueMsg = ChatMessage(
                        id = 203L,
                        chatId = 1L,
                        sender = "gemini",
                        content = "Urgent: renew Workspace SSL certificate today",
                        timestamp = now + 20
                    )
                    val normalChitChat = ChatMessage(
                        id = 204L,
                        chatId = 1L,
                        sender = "gemini",
                        content = "The weather looks sunny and clear this afternoon.",
                        timestamp = now + 30
                    )
                    messagesFlow.value = listOf(oldHistoricalMsg, priorityChatMsg, trivialNoiseMsg, urgentCueMsg, normalChitChat)

                    val tasksAfterLiveBatch = repo.tasksState.first { list ->
                        val t201 = list.find { it.sourceMessageId == 201L }
                        val t203 = list.find { it.sourceMessageId == 203L }
                        t201 != null && t201.id.startsWith("gtask_remote_") &&
                            t203 != null && t203.id.startsWith("gtask_remote_")
                    }
                    delay(100L)

                    val task201 = tasksAfterLiveBatch.find { it.sourceMessageId == 201L }
                    val task203 = tasksAfterLiveBatch.find { it.sourceMessageId == 203L }
                    assertNotNull("Priority chat message should auto-convert", task201)
                    assertEquals(TaskConversionReason.PRIORITY_CHAT.name, task201?.conversionReason)
                    assertEquals("HIGH", task201?.priority)
                    assertNotNull("Due date 'tomorrow' should be parsed", task201?.due)

                    assertNotNull("Urgent cue message should auto-convert", task203)
                    assertEquals(TaskConversionReason.URGENT_CUE.name, task203?.conversionReason)
                    assertEquals("URGENT", task203?.priority)

                    assertTrue("Trivial noise should be ignored", repo.tasksState.value.none { it.sourceMessageId == 202L })
                    assertTrue("Normal non-urgent chat should be ignored", repo.tasksState.value.none { it.sourceMessageId == 204L })

                    // 2. Pin the old historical message (101L) -> must convert immediately as PINNED_MESSAGE
                    pinnedFlow.value = setOf(101L)
                    val tasksAfterPin = repo.tasksState.first { list ->
                        val t101 = list.find { it.sourceMessageId == 101L }
                        t101 != null && t101.id.startsWith("gtask_remote_")
                    }
                    val task101 = tasksAfterPin.find { it.sourceMessageId == 101L }
                    assertNotNull("Newly pinned message should auto-convert regardless of age", task101)
                    assertEquals(TaskConversionReason.PINNED_MESSAGE.name, task101?.conversionReason)

                    // 3. Re-emitting same messages must NOT create duplicates
                    val countBefore = repo.tasksState.value.size
                    messagesFlow.value = messagesFlow.value.toList()
                    delay(150L)
                    assertEquals(countBefore, repo.tasksState.value.size)

                    // Verify POST calls hit Google Tasks REST endpoint
                    assertTrue(recordedHttpCalls.count { it.first == "POST" && it.second.contains("/tasks/v1/lists/") } >= 3)

                    // 4. Delete task201 -> suppresses 201L; re-emitting doesn't re-create it; Undo (restoreTask) unsuppresses
                    val deleted = repo.deleteTask(task201!!.id)
                    assertNotNull(deleted)
                    TasksDataStoreManager.observeConfig(context).first { 201L in it.suppressedTaskMessageIds }
                    messagesFlow.value = messagesFlow.value + ChatMessage(id = 205L, chatId = 1L, sender = "user", content = "Just chatting", timestamp = now + 40)
                    delay(150L)
                    assertTrue(repo.tasksState.value.none { it.sourceMessageId == 201L })

                    repo.restoreTask(deleted!!)
                    TasksDataStoreManager.observeConfig(context).first { 201L !in it.suppressedTaskMessageIds }
                } finally {
                    PrioritizedMessageTaskListenerService.stop()
                    scope.cancel()
                }
            }
        }
    }

    @Test
    fun `gemini refinement enriches verbose message and falls back cleanly on error`() {
        runBlocking {
            withTimeout(15_000L) {
                val longMessage = "Urgent: We have an architecture review coming up and you really need to audit the Room database migrations, verify the Google Tasks OAuth token refresh flow, and benchmark cold startup latency before Friday."
                val fallback = VoiceTaskParser.parsePrioritizedChatMessage(
                    messageText = longMessage,
                    chatPriority = ChatPriorityLevel.NORMAL,
                    isPinned = false
                )
                assertTrue(VoiceTaskParser.shouldAttemptGeminiRefinement(longMessage, fallback))

                VoiceTaskParser.configureGeminiRefinerForTest { _, base ->
                    base.copy(
                        title = "Audit Room migrations & Google Tasks OAuth",
                        priority = "URGENT",
                        due = "2026-12-04"
                    )
                }
                val refined = VoiceTaskParser.refineWithGeminiIfEligible(
                    context = context,
                    rawText = longMessage,
                    fallback = fallback,
                    geminiRefinementEnabled = true,
                    isOnlineOverride = true,
                    isLowPowerBlockedOverride = false
                )
                assertTrue(refined.usedGeminiRefinement)
                assertEquals("Audit Room migrations & Google Tasks OAuth", refined.title)
                assertEquals("2026-12-04", refined.due)
                assertEquals("URGENT", refined.priority)

                // Error fallback returns deterministic parse cleanly
                VoiceTaskParser.configureGeminiRefinerForTest { _, _ ->
                    throw IllegalStateException("Simulated Gemini offline/403 error")
                }
                val safeFallback = VoiceTaskParser.refineWithGeminiIfEligible(
                    context = context,
                    rawText = longMessage,
                    fallback = fallback,
                    geminiRefinementEnabled = true,
                    isOnlineOverride = true,
                    isLowPowerBlockedOverride = false
                )
                assertFalse(safeFallback.usedGeminiRefinement)
                assertEquals(fallback.title, safeFallback.title)
            }
        }
    }

    @Test
    fun `offline mutations queue in DataStore and flush with ID remapping when reconnected`() {
        runBlocking {
            withTimeout(15_000L) {
                // Start offline: create -> toggle -> observe 2 queued mutations
                GoogleTasksRepository.configureForTest(
                    isOnline = false,
                    isLowBatteryBlocked = false,
                    accessToken = "token_abc"
                )
                val repo = GoogleTasksRepository.getInstance(context)
                val created = repo.createNewTask(
                    listId = "default_list_1",
                    title = "Prepare Galaxy Note 20 telemetry report",
                    priority = "HIGH",
                    sourceMessageId = 9001L,
                    sourceChatId = 5L,
                    conversionReason = TaskConversionReason.PRIORITY_CHAT.name
                )
                assertTrue(created.id.startsWith("task_"))
                assertEquals(1, repo.pendingMutationCountState.value)

                repo.toggleTaskCompletion(created.id)
                assertEquals(2, repo.pendingMutationCountState.value)

                // Low power (<15%) blocks automatic flush without override while preserving queue
                GoogleTasksRepository.configureForTest(
                    isOnline = true,
                    isLowBatteryBlocked = true,
                    accessToken = "token_abc",
                    httpTransport = TasksHttpTransport { _, _, _, _ ->
                        TasksHttpResponse(500, "{}")
                    }
                )
                val blockedRemaining = repo.flushOfflineMutationQueue(bypassBatteryGuard = false)
                assertEquals(2, blockedRemaining)
                assertTrue(repo.lastSyncOutcomeState.value.contains("Low Power"))

                // 403 Permission Grant pauses push, flags requiresPermissionGrantState, and preserves mutations
                GoogleTasksRepository.configureForTest(
                    isOnline = true,
                    isLowBatteryBlocked = false,
                    accessToken = "token_abc",
                    httpTransport = TasksHttpTransport { _, _, _, _ ->
                        TasksHttpResponse(403, """{"error":"insufficientPermissions"}""")
                    }
                )
                val forbiddenRemaining = repo.flushOfflineMutationQueue(bypassBatteryGuard = true)
                assertEquals(2, forbiddenRemaining)
                assertTrue(repo.requiresPermissionGrantState.value)

                // Come back online with valid token: mock POST + PATCH and flush
                val calls = mutableListOf<Pair<String, String>>()
                GoogleTasksRepository.configureForTest(
                    isOnline = true,
                    isLowBatteryBlocked = false,
                    accessToken = "token_abc",
                    httpTransport = TasksHttpTransport { method, url, _, _ ->
                        calls.add(method to url)
                        if (method == "POST") {
                            TasksHttpResponse(200, JSONObject().put("id", "remote_999").toString())
                        } else {
                            TasksHttpResponse(200, "{}")
                        }
                    }
                )
                val remaining = repo.flushOfflineMutationQueue(bypassBatteryGuard = false)
                assertEquals(0, remaining)
                assertEquals(0, repo.pendingMutationCountState.value)
                assertFalse(repo.requiresPermissionGrantState.value)
                assertEquals("POST", calls[0].first)
                assertEquals("PATCH", calls[1].first)
                assertTrue("PATCH must target remapped remote ID", calls[1].second.endsWith("/tasks/remote_999"))
                assertTrue(repo.tasksState.value.any { it.id == "remote_999" && it.status == "completed" })
            }
        }
    }

    @Test
    fun `TasksWindowScreen renders Auto from Chat provenance and toggles cleanly on Note 20`() {
        runBlocking {
            GoogleTasksRepository.configureForTest(isOnline = false, accessToken = null)
            val repo = GoogleTasksRepository.getInstance(context)
            repo.createNewTask(
                listId = "default_list_1",
                title = "Ship workspace listener",
                notes = "From chat #4: Urgent: ship workspace listener",
                priority = "URGENT",
                sourceMessageId = 555L,
                sourceChatId = 4L,
                conversionReason = TaskConversionReason.URGENT_CUE.name,
                pushImmediately = false
            )

            // Samsung Galaxy Note 20 5G compact handheld layout (412dp x 915dp)
            val handheldHost = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
            handheldHost.setContent {
                MaterialTheme {
                    TasksWindowScreen(repositoryOverride = repo)
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("auto_convert_listener_card").assertIsDisplayed()
            composeRule.onNodeWithTag("auto_convert_prioritized_switch_handheld")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeRule.waitForIdle()
            assertFalse(TasksDataStoreManager.observeConfig(context).first().autoConvertPrioritizedMessagesEnabled)

            composeRule.onNodeWithTag("gemini_task_refinement_chip")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            composeRule.onNodeWithTag("flush_tasks_queue_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            composeRule.onNodeWithText("Ship workspace listener").assertIsDisplayed()
            composeRule.onNodeWithText("URGENT").assertIsDisplayed()
        }
    }

    @Test
    @Config(qualifiers = "w840dp-h700dp-mdpi")
    fun `TasksWindowScreen renders Auto from Chat two-pane layout cleanly on Lenovo IdeaTab`() {
        runBlocking {
            GoogleTasksRepository.configureForTest(isOnline = false, accessToken = null)
            val repo = GoogleTasksRepository.getInstance(context)
            repo.createNewTask(
                listId = "default_list_1",
                title = "Ship workspace listener",
                notes = "From chat #4: Urgent: ship workspace listener",
                priority = "URGENT",
                sourceMessageId = 556L,
                sourceChatId = 4L,
                conversionReason = TaskConversionReason.URGENT_CUE.name,
                pushImmediately = false
            )

            // Lenovo IdeaTab Gen 2 expanded two-pane layout (840dp x 700dp)
            val tabletHost = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
            tabletHost.setContent {
                MaterialTheme {
                    TasksWindowScreen(repositoryOverride = repo)
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("tasks_window_back_button")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
            composeRule.onNodeWithTag("auto_convert_prioritized_switch")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeRule.waitForIdle()
            assertFalse(TasksDataStoreManager.observeConfig(context).first().autoConvertPrioritizedMessagesEnabled)

            composeRule.onNodeWithTag("gemini_task_refinement_chip")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            composeRule.onNodeWithTag("flush_tasks_queue_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            composeRule.onNodeWithText("Ship workspace listener").assertIsDisplayed()
            composeRule.onNodeWithText("URGENT").assertIsDisplayed()
        }
    }
}
