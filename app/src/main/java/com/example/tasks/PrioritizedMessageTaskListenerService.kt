package com.example.tasks

import android.content.Context
import android.util.Log
import com.example.data.model.ChatMessage
import com.example.util.ChatPriorityLevel
import com.example.util.TasksDataStoreConfig
import com.example.util.TasksDataStoreManager
import com.example.voice.AudioStateMediator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Reactive in-app listener service that monitors persisted Room chat messages,
 * per-chat priority tiers ([ChatPriorityLevel]), and pinned message IDs,
 * automatically converting qualifying prioritized messages into deduplicated
 * Google Tasks synced to [GoogleTasksRepository].
 */
object PrioritizedMessageTaskListenerService {

    private const val TAG = "PrioritizedTaskListener"
    const val DEFAULT_INITIAL_LOOKBACK_MS = 120_000L

    private val lifecycleLock = Any()
    private val evaluationMutex = Mutex()

    private var internalScope: CoroutineScope? = null
    private var listenerJob: Job? = null

    private val _telemetryState = MutableStateFlow(PrioritizedTaskListenerTelemetry())
    val telemetryState: StateFlow<PrioritizedTaskListenerTelemetry> = _telemetryState.asStateFlow()

    @Volatile
    private var attachedAtMs: Long = 0L

    @Volatile
    private var hasProcessedInitialBatch: Boolean = false

    private val initiallyPinnedIds = mutableSetOf<Long>()
    private val ignoredPreExistingIds = mutableSetOf<Long>()
    private val inFlightOrConvertedSessionIds = mutableSetOf<Long>()

    fun qualifyMessage(
        message: ChatMessage,
        chatPriorityMap: Map<Long, ChatPriorityLevel>,
        pinnedMessageIds: Set<Long>
    ): TaskConversionReason? {
        if (message.id <= 0L || message.isDeleted) return null
        val text = message.sanitizedTextContent
        if (text.isBlank()) return null

        val isPinned = message.id in pinnedMessageIds
        if (isPinned) {
            return if (!VoiceTaskParser.isTrivialNonActionableMessage(text)) {
                TaskConversionReason.PINNED_MESSAGE
            } else {
                null
            }
        }

        if (VoiceTaskParser.isTrivialNonActionableMessage(text)) {
            return null
        }

        val chatPriority = chatPriorityMap[message.chatId] ?: ChatPriorityLevel.NORMAL
        if (chatPriority == ChatPriorityLevel.CRITICAL || chatPriority == ChatPriorityLevel.HIGH) {
            return TaskConversionReason.PRIORITY_CHAT
        }

        if (VoiceTaskParser.detectUrgentOrActionCue(text)) {
            return TaskConversionReason.URGENT_CUE
        }

        return null
    }

    fun start(
        context: Context,
        messagesFlow: Flow<List<ChatMessage>>,
        chatPriorityMapFlow: Flow<Map<Long, ChatPriorityLevel>>,
        pinnedMessageIdsFlow: Flow<Set<Long>>,
        tasksRepository: GoogleTasksRepository = GoogleTasksRepository.getInstance(context),
        scope: CoroutineScope? = null,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
        initialLookbackWindowMs: Long = DEFAULT_INITIAL_LOOKBACK_MS,
        isOnlineOverride: Boolean? = null,
        isLowPowerBlockedOverride: Boolean? = null
    ) {
        val appCtx = context.applicationContext ?: context
        synchronized(lifecycleLock) {
            listenerJob?.cancel()
            attachedAtMs = System.currentTimeMillis()
            hasProcessedInitialBatch = false
            initiallyPinnedIds.clear()
            ignoredPreExistingIds.clear()
            inFlightOrConvertedSessionIds.clear()

            val targetScope = scope ?: (internalScope ?: CoroutineScope(SupervisorJob() + dispatcher).also {
                internalScope = it
            })

            _telemetryState.value = _telemetryState.value.copy(
                isListening = true,
                autoConvertEnabled = TasksDataStoreManager.configState.value.autoConvertPrioritizedMessagesEnabled,
                geminiRefinementEnabled = TasksDataStoreManager.configState.value.geminiTaskRefinementEnabled,
                convertedCount = TasksDataStoreManager.configState.value.totalAutoConvertedCount,
                pendingQueueCount = tasksRepository.pendingMutationCountState.value
            )

            listenerJob = targetScope.launch(dispatcher) {
                combine(
                    messagesFlow,
                    chatPriorityMapFlow,
                    pinnedMessageIdsFlow,
                    TasksDataStoreManager.observeConfig(appCtx)
                ) { messages, priorityMap, pinnedIds, config ->
                    ListenerSnapshot(
                        messages = messages,
                        priorityMap = priorityMap,
                        pinnedIds = pinnedIds,
                        config = config
                    )
                }.distinctUntilChanged().collect { snapshot ->
                    processSnapshot(
                        context = appCtx,
                        snapshot = snapshot,
                        tasksRepository = tasksRepository,
                        initialLookbackWindowMs = initialLookbackWindowMs,
                        isOnlineOverride = isOnlineOverride,
                        isLowPowerBlockedOverride = isLowPowerBlockedOverride
                    )
                }
            }
        }
    }

    fun stop() {
        synchronized(lifecycleLock) {
            listenerJob?.cancel()
            listenerJob = null
            _telemetryState.value = _telemetryState.value.copy(isListening = false)
        }
    }

    fun resetForTest() {
        stop()
        attachedAtMs = 0L
        hasProcessedInitialBatch = false
        initiallyPinnedIds.clear()
        ignoredPreExistingIds.clear()
        inFlightOrConvertedSessionIds.clear()
        _telemetryState.value = PrioritizedTaskListenerTelemetry()
    }

    internal suspend fun processSnapshot(
        context: Context,
        snapshot: ListenerSnapshot,
        tasksRepository: GoogleTasksRepository,
        initialLookbackWindowMs: Long = DEFAULT_INITIAL_LOOKBACK_MS,
        isOnlineOverride: Boolean? = null,
        isLowPowerBlockedOverride: Boolean? = null
    ) {
        evaluationMutex.withLock {
            val config = snapshot.config
            _telemetryState.value = _telemetryState.value.copy(
                isListening = true,
                autoConvertEnabled = config.autoConvertPrioritizedMessagesEnabled,
                geminiRefinementEnabled = config.geminiTaskRefinementEnabled,
                convertedCount = config.totalAutoConvertedCount,
                pendingQueueCount = tasksRepository.pendingMutationCountState.value,
                lastSyncOutcome = tasksRepository.lastSyncOutcomeState.value
            )

            if (!hasProcessedInitialBatch) {
                hasProcessedInitialBatch = true
                initiallyPinnedIds.addAll(snapshot.pinnedIds)
                if (initialLookbackWindowMs >= 0L) {
                    val cutoff = attachedAtMs - initialLookbackWindowMs
                    snapshot.messages.forEach { msg ->
                        if (msg.id > 0L && msg.timestamp > 0L && msg.timestamp < cutoff && msg.id !in snapshot.pinnedIds) {
                            ignoredPreExistingIds.add(msg.id)
                        }
                    }
                }
            }

            if (!config.autoConvertPrioritizedMessagesEnabled) {
                return
            }

            val targetListId = config.selectedTaskListId
                ?.takeIf { id -> tasksRepository.taskListsState.value.any { it.id == id } }
                ?: tasksRepository.taskListsState.value.firstOrNull()?.id
                ?: "default_list_1"

            // Evaluate oldest-to-newest so tasks appear in natural order
            val chronological = snapshot.messages.sortedWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })
            for (msg in chronological) {
                if (msg.id <= 0L) continue
                if (msg.id in inFlightOrConvertedSessionIds) continue
                if (msg.id in config.convertedTaskMessageIds) continue
                if (msg.id in config.suppressedTaskMessageIds) continue
                if (tasksRepository.tasksState.value.any { it.sourceMessageId == msg.id }) {
                    inFlightOrConvertedSessionIds.add(msg.id)
                    continue
                }

                val newlyPinnedDuringSession = msg.id in snapshot.pinnedIds && msg.id !in initiallyPinnedIds
                if (msg.id in ignoredPreExistingIds && !newlyPinnedDuringSession) {
                    continue
                }

                val reason = qualifyMessage(
                    message = msg,
                    chatPriorityMap = snapshot.priorityMap,
                    pinnedMessageIds = snapshot.pinnedIds
                ) ?: continue

                inFlightOrConvertedSessionIds.add(msg.id)
                try {
                    val cleanText = msg.sanitizedTextContent
                    val chatPriority = snapshot.priorityMap[msg.chatId] ?: ChatPriorityLevel.NORMAL
                    val isPinned = msg.id in snapshot.pinnedIds

                    val localParsed = VoiceTaskParser.parsePrioritizedChatMessage(
                        messageText = cleanText,
                        chatPriority = chatPriority,
                        isPinned = isPinned
                    )
                    val resolvedParsed = VoiceTaskParser.refineWithGeminiIfEligible(
                        context = context,
                        rawText = cleanText,
                        fallback = localParsed,
                        geminiRefinementEnabled = config.geminiTaskRefinementEnabled,
                        isOnlineOverride = isOnlineOverride,
                        isLowPowerBlockedOverride = isLowPowerBlockedOverride
                    )

                    val snippet = cleanText.replace(Regex("\\s+"), " ").take(140)
                    val notes = "From chat #${msg.chatId} (${msg.sender}): \"$snippet\""

                    val createdTask = tasksRepository.createNewTask(
                        listId = targetListId,
                        title = resolvedParsed.title,
                        notes = notes,
                        due = resolvedParsed.due,
                        priority = resolvedParsed.priority,
                        sourceMessageId = msg.id,
                        sourceChatId = msg.chatId,
                        conversionReason = reason.name,
                        pushImmediately = true
                    )

                    TasksDataStoreManager.recordConvertedMessageId(context, msg.id)

                    val updatedConfig = TasksDataStoreManager.configState.value
                    val syncOutcome = tasksRepository.lastSyncOutcomeState.value
                    _telemetryState.value = PrioritizedTaskListenerTelemetry(
                        isListening = true,
                        autoConvertEnabled = updatedConfig.autoConvertPrioritizedMessagesEnabled,
                        geminiRefinementEnabled = updatedConfig.geminiTaskRefinementEnabled,
                        lastConvertedTitle = createdTask.title,
                        lastConversionReason = reason,
                        lastConvertedMessageId = msg.id,
                        convertedCount = updatedConfig.totalAutoConvertedCount,
                        pendingQueueCount = tasksRepository.pendingMutationCountState.value,
                        lastSyncOutcome = syncOutcome,
                        usedGeminiRefinementOnLastConversion = resolvedParsed.usedGeminiRefinement,
                        updatedAtEpochMs = System.currentTimeMillis()
                    )

                    AudioStateMediator.emitVisualAlert(
                        title = "Task Auto-Added (${reason.displayLabel})",
                        message = "${createdTask.title} • $syncOutcome",
                        category = "PRIORITIZED_TASK_AUTO_CONVERT",
                        visualHapticOnly = true
                    )
                } catch (e: CancellationException) {
                    inFlightOrConvertedSessionIds.remove(msg.id)
                    throw e
                } catch (e: Exception) {
                    inFlightOrConvertedSessionIds.remove(msg.id)
                    Log.e(TAG, "Failed to auto-convert prioritized message ${msg.id}", e)
                }
            }
        }
    }

    internal data class ListenerSnapshot(
        val messages: List<ChatMessage>,
        val priorityMap: Map<Long, ChatPriorityLevel>,
        val pinnedIds: Set<Long>,
        val config: TasksDataStoreConfig
    )
}
