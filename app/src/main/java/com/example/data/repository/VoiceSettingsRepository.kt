package com.example.data.repository

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.voice.CustomWakeTriggerEntity
import com.example.voice.CustomWakeTriggerJsonCodec
import com.example.voice.KeywordAppFunction
import com.example.voice.KeywordDictionaryRule
import com.example.voice.KeywordMatchMode
import com.example.voice.KeywordTargetType
import com.example.voice.PinnedTurnOption
import com.example.voice.TriggerPhraseValidationResult
import com.example.voice.TriggerPhraseValidator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * Atomic Jetpack [Serializer] storing persistent [CustomWakeTriggerEntity] records in
 * `voice_wake_triggers.json` without persisting transient `isOrphaned` state.
 */
object CustomWakeTriggerDataStoreSerializer : Serializer<List<CustomWakeTriggerEntity>> {
    override val defaultValue: List<CustomWakeTriggerEntity> = emptyList()

    override suspend fun readFrom(input: InputStream): List<CustomWakeTriggerEntity> {
        return try {
            val raw = input.readBytes().toString(Charsets.UTF_8)
            if (raw.isBlank()) emptyList() else CustomWakeTriggerJsonCodec.decode(raw)
        } catch (t: Throwable) {
            throw CorruptionException("Unable to read voice_wake_triggers.json", t)
        }
    }

    override suspend fun writeTo(t: List<CustomWakeTriggerEntity>, output: OutputStream) {
        val json = CustomWakeTriggerJsonCodec.encode(t)
        output.write(json.toByteArray(Charsets.UTF_8))
    }
}

sealed class VoiceBookmarkSaveResult {
    data class Success(val trigger: CustomWakeTriggerEntity) : VoiceBookmarkSaveResult()
    data class ValidationFailed(val validation: TriggerPhraseValidationResult) : VoiceBookmarkSaveResult()
    data class InvalidTarget(val message: String) : VoiceBookmarkSaveResult()
}

/**
 * Dedicated repository managing [CustomWakeTriggerEntity] persistence in an isolated
 * Jetpack DataStore file (`voice_wake_triggers.json`), reactive CRUD via [StateFlow],
 * strict 4-step phrase validation, and dynamic `isOrphaned` reconciliation against
 * pinned message turns.
 */
class VoiceSettingsRepository private constructor(
    private val dataStore: DataStore<List<CustomWakeTriggerEntity>>,
    private val scope: CoroutineScope
) {

    private val writeMutex = Mutex()
    private val syncMutex = Mutex()
    private var backgroundSyncJob: Job? = null

    private var latestSyncParams: SyncSourceParams? = null

    private data class SyncSourceParams(
        val pinnedIdsFlow: StateFlow<Set<Long>>,
        val chatsFlow: Flow<List<ChatSession>>,
        val loadMessagesForChat: suspend (Long) -> List<ChatMessage>,
        val resolveChatIdForMessage: suspend (Long) -> Long?
    )

    private val _rawTriggers = MutableStateFlow<List<CustomWakeTriggerEntity>>(emptyList())
    private val _triggers = MutableStateFlow<List<CustomWakeTriggerEntity>>(emptyList())
    val triggers: StateFlow<List<CustomWakeTriggerEntity>> = _triggers.asStateFlow()

    private val _pinnedTurnOptions = MutableStateFlow<List<PinnedTurnOption>>(emptyList())
    val pinnedTurnOptions: StateFlow<List<PinnedTurnOption>> = _pinnedTurnOptions.asStateFlow()

    @Volatile
    private var latestPinnedMessageIds: Set<Long> = emptySet()

    @Volatile
    private var latestAvailableMessageIdsByChat: Map<Long, Set<Long>>? = null

    init {
        scope.launch {
            dataStore.data
                .catch { emit(emptyList()) }
                .collect { persisted ->
                    _rawTriggers.value = persisted
                    reconcileOrphanedState()
                }
        }
    }

    /**
     * Starts a continuous background Flow sync task inside [VoiceSettingsRepository] that
     * cross-references [CustomWakeTriggerEntity] IDs and [pinnedIdsFlow] against active Room
     * chat/message records, and triggers an immediate launch reconciliation pass.
     */
    fun startBackgroundOrphanSync(
        pinnedIdsFlow: StateFlow<Set<Long>>,
        chatsFlow: Flow<List<ChatSession>>,
        messagesChangeSignalFlow: Flow<*>,
        loadMessagesForChat: suspend (Long) -> List<ChatMessage>,
        resolveChatIdForMessage: suspend (Long) -> Long?
    ) {
        latestSyncParams = SyncSourceParams(
            pinnedIdsFlow = pinnedIdsFlow,
            chatsFlow = chatsFlow,
            loadMessagesForChat = loadMessagesForChat,
            resolveChatIdForMessage = resolveChatIdForMessage
        )
        backgroundSyncJob?.cancel()
        backgroundSyncJob = scope.launch(Dispatchers.IO) {
            combine(
                pinnedIdsFlow,
                chatsFlow.distinctUntilChanged(),
                messagesChangeSignalFlow.distinctUntilChanged()
            ) { pinnedIds, chats, msgSignal ->
                Triple(pinnedIds, chats, msgSignal)
            }
                .distinctUntilChanged()
                .catch { /* keep collector alive on transient Room read glitches */ }
                .collect { (pinnedIds, chats, _) ->
                    reconcileFromSources(
                        pinnedIds = pinnedIds,
                        chats = chats,
                        loadMessagesForChat = loadMessagesForChat,
                        resolveChatIdForMessage = resolveChatIdForMessage
                    )
                }
        }
        scope.launch(Dispatchers.IO) {
            refreshOrphanSyncNow()
        }
    }

    /**
     * Executes an immediate active reconciliation pass (e.g., on app launch or after restore)
     * without waiting for the next Room Flow emission.
     */
    suspend fun refreshOrphanSyncNow() {
        val params = latestSyncParams ?: return
        val pinnedIds = params.pinnedIdsFlow.value
        val chats = when (val flow = params.chatsFlow) {
            is StateFlow<List<ChatSession>> -> flow.value
            else -> kotlinx.coroutines.withTimeoutOrNull(1_000L) {
                flow.catch { emit(emptyList()) }.first()
            }.orEmpty()
        }
        reconcileFromSources(
            pinnedIds = pinnedIds,
            chats = chats,
            loadMessagesForChat = params.loadMessagesForChat,
            resolveChatIdForMessage = params.resolveChatIdForMessage
        )
    }

    private suspend fun reconcileFromSources(
        pinnedIds: Set<Long>,
        chats: List<ChatSession>,
        loadMessagesForChat: suspend (Long) -> List<ChatMessage>,
        resolveChatIdForMessage: suspend (Long) -> Long?
    ) = syncMutex.withLock {
        withContext(Dispatchers.IO) {
            val activeChatIds = chats.filter { !it.isDeleted }.map { it.id }.toSet()
            val candidateChatIds = linkedSetOf<Long>()
            for (trigger in _rawTriggers.value) {
                trigger.targetConversationId.toLongOrNull()?.takeIf { it > 0L && it in activeChatIds }?.let {
                    candidateChatIds.add(it)
                }
            }
            for (pinnedId in pinnedIds) {
                val resolvedChatId = runCatching { resolveChatIdForMessage(pinnedId) }.getOrNull()
                if (resolvedChatId != null && resolvedChatId > 0L && resolvedChatId in activeChatIds) {
                    candidateChatIds.add(resolvedChatId)
                }
            }
            val grouped = mutableMapOf<Long, List<ChatMessage>>()
            for (chatId in candidateChatIds) {
                val thread = runCatching { loadMessagesForChat(chatId) }.getOrDefault(emptyList())
                if (thread.isNotEmpty()) {
                    grouped[chatId] = thread
                }
            }
            updatePinnedTurnsSnapshot(
                pinnedMessageIds = pinnedIds,
                chats = chats,
                messagesByChat = grouped
            )
        }
    }

    /**
     * Reconciles dynamic [@Transient isOrphaned] status whenever pinned message IDs or
     * Room conversation messages change, without modifying persisted disk records.
     */
    fun updatePinnedTurnsSnapshot(
        pinnedMessageIds: Set<Long>,
        chats: List<ChatSession>,
        messagesByChat: Map<Long, List<ChatMessage>>
    ) {
        latestPinnedMessageIds = pinnedMessageIds
        val chatTitles = chats.filter { !it.isDeleted }.associate { it.id to it.title }
        val activeIdsByChat = mutableMapOf<Long, Set<Long>>()
        val options = mutableListOf<PinnedTurnOption>()

        for ((chatId, messages) in messagesByChat) {
            val chatTitle = chatTitles[chatId] ?: continue
            val chronological = messages
                .filter { !it.isDeleted && it.hasPersistableContent && it.id > 0L }
                .sortedWith(compareBy<ChatMessage> { it.timestamp }.thenBy { it.id })
            activeIdsByChat[chatId] = chronological.map { it.id }.toSet()

            chronological.forEachIndexed { index, msg ->
                if (msg.id in pinnedMessageIds) {
                    val snippetText = msg.sanitizedTextContent.ifBlank {
                        msg.attachmentName?.let { "[Attachment: $it]" }.orEmpty()
                    }
                    options.add(
                        PinnedTurnOption(
                            conversationId = chatId.toString(),
                            conversationTitle = chatTitle,
                            turnId = msg.id.toString(),
                            turnIndexInChat = index,
                            sender = msg.sender,
                            snippet = snippetText,
                            timestampMs = msg.timestamp
                        )
                    )
                }
            }
        }

        latestAvailableMessageIdsByChat = activeIdsByChat
        _pinnedTurnOptions.value = options.sortedByDescending { it.timestampMs }
        reconcileOrphanedState()
    }

    /**
     * Direct orphan refresh helper for tests or synchronous Room verification.
     */
    fun refreshOrphanedStatus(
        pinnedMessageIds: Set<Long>,
        existingMessageIdsByChat: Map<Long, Set<Long>>? = latestAvailableMessageIdsByChat
    ) {
        latestPinnedMessageIds = pinnedMessageIds
        if (existingMessageIdsByChat != null) {
            latestAvailableMessageIdsByChat = existingMessageIdsByChat
        }
        reconcileOrphanedState()
    }

    private fun reconcileOrphanedState() {
        val raw = _rawTriggers.value
        val pinnedIds = latestPinnedMessageIds
        val messageMap = latestAvailableMessageIdsByChat

        _triggers.value = raw.map { entity ->
            val convId = entity.targetConversationId.toLongOrNull()
            val turnId = entity.targetTurnId.toLongOrNull()
            val orphaned = when {
                convId == null || convId <= 0L || turnId == null || turnId <= 0L -> true
                turnId !in pinnedIds -> true
                messageMap != null -> {
                    val chatMessages = messageMap[convId]
                    chatMessages == null || turnId !in chatMessages
                }
                else -> false
            }
            entity.copy(isOrphaned = orphaned)
        }
    }

    fun validatePhrase(
        rawPhrase: String,
        editingTriggerId: String? = null,
        activeWakeWords: Collection<String> = emptyList(),
        activeKeywordRules: Collection<KeywordDictionaryRule> = emptyList()
    ): TriggerPhraseValidationResult {
        return TriggerPhraseValidator.validate(
            rawPhrase = rawPhrase,
            existingTriggers = _rawTriggers.value,
            editingTriggerId = editingTriggerId,
            activeWakeWords = activeWakeWords,
            activeKeywordRules = activeKeywordRules
        )
    }

    suspend fun upsertTrigger(
        id: String? = null,
        rawPhrase: String,
        targetConversationId: String,
        targetTurnId: String,
        label: String,
        isEnabled: Boolean = true,
        activeWakeWords: Collection<String> = emptyList(),
        activeKeywordRules: Collection<KeywordDictionaryRule> = emptyList()
    ): VoiceBookmarkSaveResult = writeMutex.withLock {
        val cleanConvId = targetConversationId.trim()
        val cleanTurnId = targetTurnId.trim()
        if (cleanConvId.isBlank() || cleanTurnId.isBlank()) {
            return@withLock VoiceBookmarkSaveResult.InvalidTarget(
                "Select a pinned conversation turn before saving."
            )
        }

        val currentPersisted = _rawTriggers.value.ifEmpty {
            kotlinx.coroutines.withTimeoutOrNull(1_000L) {
                dataStore.data.catch { emit(emptyList()) }.first()
            } ?: _rawTriggers.value
        }
        val validation = TriggerPhraseValidator.validate(
            rawPhrase = rawPhrase,
            existingTriggers = currentPersisted,
            editingTriggerId = id,
            activeWakeWords = activeWakeWords,
            activeKeywordRules = activeKeywordRules
        )
        if (!validation.isValid) {
            return@withLock VoiceBookmarkSaveResult.ValidationFailed(validation)
        }

        val entity = CustomWakeTriggerEntity(
            id = id?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString(),
            normalizedPhrase = validation.normalizedPhrase,
            targetConversationId = cleanConvId,
            targetTurnId = cleanTurnId,
            label = label.trim().ifBlank { validation.normalizedPhrase },
            isEnabled = isEnabled,
            isOrphaned = false
        )

        val updated = dataStore.updateData { existing ->
            val idx = existing.indexOfFirst { it.id == entity.id }
            if (idx >= 0) {
                existing.toMutableList().apply { this[idx] = entity }
            } else {
                existing + entity
            }
        }
        _rawTriggers.value = updated
        reconcileOrphanedState()
        val resolved = _triggers.value.firstOrNull { it.id == entity.id } ?: entity
        VoiceBookmarkSaveResult.Success(resolved)
    }

    suspend fun setTriggerEnabled(triggerId: String, isEnabled: Boolean): Boolean = writeMutex.withLock {
        var found = false
        val updated = dataStore.updateData { existing ->
            existing.map { item ->
                if (item.id == triggerId) {
                    found = true
                    item.copy(isEnabled = isEnabled)
                } else {
                    item
                }
            }
        }
        _rawTriggers.value = updated
        reconcileOrphanedState()
        found
    }

    suspend fun deleteTrigger(triggerId: String): CustomWakeTriggerEntity? = writeMutex.withLock {
        var deletedItem: CustomWakeTriggerEntity? = null
        val updated = dataStore.updateData { existing ->
            deletedItem = existing.firstOrNull { it.id == triggerId }
            existing.filterNot { it.id == triggerId }
        }
        _rawTriggers.value = updated
        reconcileOrphanedState()
        deletedItem
    }

    suspend fun restoreTrigger(entity: CustomWakeTriggerEntity) = writeMutex.withLock {
        val clean = entity.copy(
            normalizedPhrase = TriggerPhraseValidator.sanitizePhrase(entity.normalizedPhrase),
            isOrphaned = false
        )
        val updated = dataStore.updateData { existing ->
            if (existing.any { it.id == clean.id }) {
                existing.map { if (it.id == clean.id) clean else it }
            } else {
                existing + clean
            }
        }
        _rawTriggers.value = updated
        reconcileOrphanedState()
    }

    /**
     * Projects enabled, non-orphaned custom voice bookmark triggers into [KeywordDictionaryRule]
     * instances so runtime speech routes uniformly through [com.example.voice.KeywordDictionaryEngine],
     * [com.example.voice.UtteranceShapeFilter], and the 1.5s [com.example.voice.PendingDictionaryConfirmation] gate.
     */
    fun toKeywordDictionaryRules(
        triggersSnapshot: List<CustomWakeTriggerEntity> = _triggers.value
    ): List<KeywordDictionaryRule> {
        return triggersSnapshot.mapNotNull { trigger ->
            if (!trigger.isEnabled || trigger.isOrphaned) return@mapNotNull null
            val chatId = trigger.targetConversationId.toLongOrNull()?.takeIf { it > 0L } ?: return@mapNotNull null
            val turnId = trigger.targetTurnId.toLongOrNull()?.takeIf { it > 0L } ?: return@mapNotNull null
            KeywordDictionaryRule(
                id = "$BOOKMARK_RULE_ID_PREFIX${trigger.id}",
                keyword = trigger.normalizedPhrase,
                aliases = emptyList(),
                matchMode = KeywordMatchMode.WHOLE_WORD,
                targetType = KeywordTargetType.CHAT_ID,
                targetChatId = chatId,
                targetChatTitle = trigger.label,
                targetTurnId = turnId,
                functionType = KeywordAppFunction.OPEN_CHAT,
                requiresConfirmation = true,
                isEnabled = true
            )
        }
    }

    companion object {
        const val DATASTORE_FILE_NAME = "voice_wake_triggers.json"
        const val BOOKMARK_RULE_ID_PREFIX = "voice_bookmark_"

        private val instanceLock = Any()
        @Volatile
        private var singletonInstance: VoiceSettingsRepository? = null
        private var singletonDataStore: DataStore<List<CustomWakeTriggerEntity>>? = null

        fun getInstance(context: Context): VoiceSettingsRepository {
            singletonInstance?.let { return it }
            return synchronized(instanceLock) {
                singletonInstance ?: run {
                    val appContext = context.applicationContext ?: context
                    val store = singletonDataStore ?: DataStoreFactory.create(
                        serializer = CustomWakeTriggerDataStoreSerializer,
                        produceFile = { File(appContext.filesDir, "datastore/$DATASTORE_FILE_NAME") }
                    ).also { singletonDataStore = it }
                    val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                    VoiceSettingsRepository(store, repoScope).also { singletonInstance = it }
                }
            }
        }

        fun createForTesting(
            storageFile: File,
            scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        ): VoiceSettingsRepository {
            storageFile.parentFile?.mkdirs()
            val store = DataStoreFactory.create(
                serializer = CustomWakeTriggerDataStoreSerializer,
                scope = scope,
                produceFile = { storageFile }
            )
            return VoiceSettingsRepository(store, scope)
        }

        fun clearSingletonForTesting() {
            synchronized(instanceLock) {
                singletonInstance?.scope?.cancel()
                singletonInstance = null
                singletonDataStore = null
            }
        }
    }
}
