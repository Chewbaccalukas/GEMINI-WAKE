package com.example.bridge

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.util.Log
import com.example.data.db.AppDatabase
import com.example.data.model.ChatMessage
import com.example.nexus.data.ChatThreadMessageEntity
import com.example.nexus.data.NexusWorkspaceDao
import com.example.nexus.data.SyncQueueOperationEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.Collections

data class NexusBridgeState(
    val isBound: Boolean = false,
    val isBinding: Boolean = false,
    val isHostInstalled: Boolean = false,
    val statusText: String = "Standby",
    val queuedCount: Int = 0,
    val syncedCount: Int = 0,
    val lastSyncedMessageId: String? = null,
    val lastSyncedTimestampMs: Long = 0L,
    val lastError: String? = null
)

private data class PendingWakeSync(
    val messageId: String,
    val role: String,
    val content: String,
    val timestampMs: Long,
    val channel: String,
    val firestorePath: String?,
    val fileId: String?,
    val audioUri: Uri?
)

class NexusBridgeClient(
    private val context: Context,
    private val isTestMode: Boolean = false,
    private val inProcessDaoOverride: NexusWorkspaceDao? = null,
    private val ioScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {

    companion object {
        private const val TAG = "NexusBridgeClient"
        const val BRIDGE_PACKAGE = "com.aistudio.nexusbridge.qxzvpl"
        const val BIND_ACTION = "com.aistudio.nexusbridge.BIND_HOST_CHAT_SERVICE"
        const val MSG_WAKE_SYNC = 105
        const val DEFAULT_CHANNEL = "#multi-gemini-sync"
        const val AUDIO_CHANNEL = "#audio-bridge-feed"
        private const val MAX_QUEUED_TURNS = 60
        private const val MAX_SENT_DEDUP_KEYS = 512
    }

    private val lock = Any()
    private val pendingQueue = ArrayDeque<PendingWakeSync>()
    private val dispatchedDedupKeys = Collections.synchronizedSet(LinkedHashSet<String>())

    @Volatile
    private var serviceMessenger: Messenger? = null

    @Volatile
    private var isBound = false

    @Volatile
    private var isBindRequested = false

    private val _bridgeState = MutableStateFlow(
        NexusBridgeState(
            isHostInstalled = checkHostInstalled()
        )
    )
    val bridgeState: StateFlow<NexusBridgeState> = _bridgeState.asStateFlow()

    internal val serviceConnection: ServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder == null) {
                Log.w(TAG, "Received null binder from NexusBridge HostChatBridgeService")
                _bridgeState.value = _bridgeState.value.copy(
                    isBound = false,
                    isBinding = false,
                    statusText = "Null binder received",
                    lastError = "Null binder from HostChatBridgeService"
                )
                return
            }
            serviceMessenger = Messenger(binder)
            isBound = true
            isBindRequested = false
            Log.i(TAG, "Connected to NexusBridge HostChatBridgeService")
            _bridgeState.value = _bridgeState.value.copy(
                isBound = true,
                isBinding = false,
                isHostInstalled = true,
                statusText = "Connected to HostChatBridgeService",
                lastError = null
            )
            flushPendingQueue()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            serviceMessenger = null
            isBound = false
            isBindRequested = false
            Log.w(TAG, "Disconnected from NexusBridge HostChatBridgeService")
            _bridgeState.value = _bridgeState.value.copy(
                isBound = false,
                isBinding = false,
                statusText = "Disconnected"
            )
        }

        override fun onBindingDied(name: ComponentName?) {
            serviceMessenger = null
            isBound = false
            isBindRequested = false
            Log.w(TAG, "Binding died for NexusBridge HostChatBridgeService")
            _bridgeState.value = _bridgeState.value.copy(
                isBound = false,
                isBinding = false,
                statusText = "Binding died — tap Reconnect"
            )
        }

        override fun onNullBinding(name: ComponentName?) {
            serviceMessenger = null
            isBound = false
            isBindRequested = false
            Log.w(TAG, "Null binding returned by NexusBridge HostChatBridgeService")
            _bridgeState.value = _bridgeState.value.copy(
                isBound = false,
                isBinding = false,
                statusText = "Host rejected binding"
            )
        }
    }

    private fun checkHostInstalled(): Boolean {
        if (isTestMode) return true
        return try {
            context.packageManager.getPackageInfo(BRIDGE_PACKAGE, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: Throwable) {
            false
        }
    }

    private fun isHostServiceAvailable(intent: Intent): Boolean {
        if (isTestMode) return true
        return try {
            context.packageManager.resolveService(intent, 0) != null
        } catch (_: Throwable) {
            false
        }
    }

    fun bind() {
        val hostInstalled = checkHostInstalled()
        if (isBound && serviceMessenger != null) {
            _bridgeState.value = _bridgeState.value.copy(
                isBound = true,
                isBinding = false,
                isHostInstalled = hostInstalled,
                statusText = "Connected to HostChatBridgeService"
            )
            flushPendingQueue()
            return
        }
        val intent = Intent(BIND_ACTION).apply {
            setPackage(BRIDGE_PACKAGE)
        }
        if (!isTestMode && !hostInstalled) {
            isBindRequested = false
            Log.i(TAG, "NexusBridge ($BRIDGE_PACKAGE) not installed on device; standing by")
            val queued = synchronized(lock) { pendingQueue.size }
            _bridgeState.value = _bridgeState.value.copy(
                isBound = false,
                isBinding = false,
                isHostInstalled = false,
                statusText = if (queued > 0) {
                    "Standby — NexusBridge not installed ($queued queued)"
                } else {
                    "Standby (NexusBridge not installed)"
                },
                lastError = null
            )
            return
        }
        if (!isTestMode && !isHostServiceAvailable(intent)) {
            isBindRequested = false
            Log.w(TAG, "NexusBridge installed, but $BIND_ACTION is unavailable or not exported")
            _bridgeState.value = _bridgeState.value.copy(
                isBound = false,
                isBinding = false,
                isHostInstalled = true,
                statusText = "Host service unavailable ($BIND_ACTION)",
                lastError = null
            )
            return
        }
        val accepted = try {
            isBindRequested = true
            _bridgeState.value = _bridgeState.value.copy(
                isBinding = true,
                isHostInstalled = hostInstalled,
                statusText = "Connecting..."
            )
            context.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        } catch (se: SecurityException) {
            Log.w(TAG, "bindService permission denied for $BRIDGE_PACKAGE: ${se.message}")
            isBindRequested = false
            runCatching { context.unbindService(serviceConnection) }
            _bridgeState.value = _bridgeState.value.copy(
                isBound = false,
                isBinding = false,
                isHostInstalled = hostInstalled,
                statusText = "Permission denied (HOST_CHAT_BRIDGE)",
                lastError = se.message
            )
            false
        } catch (e: Exception) {
            Log.w(TAG, "bindService exception: ${e.message}")
            isBindRequested = false
            runCatching { context.unbindService(serviceConnection) }
            _bridgeState.value = _bridgeState.value.copy(
                isBound = false,
                isBinding = false,
                isHostInstalled = hostInstalled,
                statusText = "Bind error: ${e.message ?: "failed"}",
                lastError = e.message
            )
            false
        }
        if (!accepted) {
            isBindRequested = false
            runCatching { context.unbindService(serviceConnection) }
            Log.w(TAG, "bindService returned false for $BRIDGE_PACKAGE")
            _bridgeState.value = _bridgeState.value.copy(
                isBound = false,
                isBinding = false,
                isHostInstalled = hostInstalled,
                statusText = "Bind rejected by host"
            )
        }
    }

    fun unbind() {
        synchronized(lock) {
            pendingQueue.clear()
        }
        if (isBound || isBindRequested) {
            runCatching {
                context.unbindService(serviceConnection)
            }.onFailure { e ->
                Log.w(TAG, "unbindService warning: ${e.message}")
            }
            isBound = false
            isBindRequested = false
            serviceMessenger = null
            _bridgeState.value = _bridgeState.value.copy(
                isBound = false,
                isBinding = false,
                queuedCount = 0,
                statusText = "Disconnected"
            )
        }
    }

    fun sendWakeSync(
        messageId: String,
        role: String,
        content: String,
        timestampMs: Long = System.currentTimeMillis(),
        channel: String = DEFAULT_CHANNEL,
        firestorePath: String? = null,
        fileId: String? = null,
        audioUri: Uri? = null
    ): Boolean {
        val resolvedChannel = if (audioUri != null) AUDIO_CHANNEL else channel

        // Additive v26.0 in-process Nexus Room persistence when running in production mode
        if (!isTestMode) {
            persistTurnInProcessAsync(
                messageId = messageId,
                role = role,
                content = content,
                timestampMs = timestampMs,
                channel = resolvedChannel,
                firestorePath = firestorePath,
                fileId = fileId,
                audioUri = audioUri
            )
        }

        val messenger = serviceMessenger
        if (messenger == null) {
            if (!isTestMode && !checkHostInstalled()) {
                val prev = _bridgeState.value
                _bridgeState.value = prev.copy(
                    isBound = false,
                    isBinding = false,
                    isHostInstalled = false,
                    statusText = "Standby (In-Process Nexus Room Active)",
                    syncedCount = prev.syncedCount + 1,
                    lastSyncedMessageId = messageId,
                    lastSyncedTimestampMs = timestampMs,
                    lastError = null
                )
                return true
            }
            enqueuePendingSync(
                PendingWakeSync(
                    messageId = messageId,
                    role = role,
                    content = content,
                    timestampMs = timestampMs,
                    channel = channel,
                    firestorePath = firestorePath,
                    fileId = fileId,
                    audioUri = audioUri
                )
            )
            if (!isBound && !isBindRequested && (isTestMode || checkHostInstalled())) {
                bind()
            }
            Log.d(TAG, "Bridge not bound yet; queued messageId=$messageId")
            return false
        }

        return dispatchWakeSyncOverMessenger(
            messenger = messenger,
            messageId = messageId,
            role = role,
            content = content,
            timestampMs = timestampMs,
            channel = channel,
            firestorePath = firestorePath,
            fileId = fileId,
            audioUri = audioUri
        )
    }

    private suspend fun writeTurnToNexusDao(
        dao: NexusWorkspaceDao,
        messageId: String,
        role: String,
        content: String,
        timestampMs: Long,
        channel: String,
        firestorePath: String?,
        fileId: String?,
        audioUri: Uri?
    ) {
        dao.upsertThreadMessage(
            ChatThreadMessageEntity(
                messageId = messageId,
                threadId = "multi_gemini_sync",
                channel = channel,
                role = role,
                content = content,
                firestorePath = firestorePath,
                fileId = fileId,
                audioStreamUri = audioUri?.toString(),
                syncStatus = "PENDING",
                timestampMs = timestampMs
            )
        )
        val payload = JSONObject().apply {
            put("messageId", messageId)
            put("threadId", "multi_gemini_sync")
            put("channel", channel)
            put("role", role)
            put("content", content)
            put("timestampMs", timestampMs)
            if (!firestorePath.isNullOrBlank()) put("firestorePath", firestorePath)
            if (!fileId.isNullOrBlank()) put("fileId", fileId)
            if (audioUri != null) put("audioStreamUri", audioUri.toString())
        }.toString()
        dao.enqueueSyncOperation(
            SyncQueueOperationEntity(
                operationType = SyncQueueOperationEntity.OP_FIRESTORE_THREAD_SYNC,
                targetEntityId = messageId,
                payloadJson = payload
            )
        )
    }

    private fun persistTurnInProcessAsync(
        messageId: String,
        role: String,
        content: String,
        timestampMs: Long,
        channel: String,
        firestorePath: String?,
        fileId: String?,
        audioUri: Uri?
    ) {
        val overrideDao = inProcessDaoOverride
        if (overrideDao != null) {
            runCatching {
                kotlinx.coroutines.runBlocking {
                    kotlinx.coroutines.withTimeoutOrNull(3_000L) {
                        writeTurnToNexusDao(
                            dao = overrideDao,
                            messageId = messageId,
                            role = role,
                            content = content,
                            timestampMs = timestampMs,
                            channel = channel,
                            firestorePath = firestorePath,
                            fileId = fileId,
                            audioUri = audioUri
                        )
                    }
                }
            }.onFailure { e ->
                Log.w(TAG, "In-process override Nexus Room write warning: ${e.message}")
            }
            return
        }

        ioScope.launch {
            runCatching {
                val dao = AppDatabase.getInstance(context).nexusWorkspaceDao()
                writeTurnToNexusDao(
                    dao = dao,
                    messageId = messageId,
                    role = role,
                    content = content,
                    timestampMs = timestampMs,
                    channel = channel,
                    firestorePath = firestorePath,
                    fileId = fileId,
                    audioUri = audioUri
                )
            }.onFailure { e ->
                Log.w(TAG, "In-process Nexus Room write warning: ${e.message}")
            }
        }
    }

    /**
     * Pushes a live [ChatMessage] turn (or generated TTS audio track) to NexusBridge with
     * deduplication keyed on `(messageId, audioUri)` so neither 30-message window refreshes
     * nor voice pipeline handoffs emit duplicate IPC frames.
     */
    fun pushChatMessageTurn(
        message: ChatMessage,
        firestorePath: String? = null,
        audioUri: Uri? = null,
        channel: String = DEFAULT_CHANNEL
    ): Boolean {
        val cleanText = message.sanitizedTextContent.ifBlank { message.content.trim() }
        if (cleanText.isBlank() && audioUri == null && message.attachmentName.isNullOrBlank()) {
            return false
        }
        val resolvedId = if (message.id > 0L) {
            "msg_${message.chatId}_${message.id}"
        } else {
            "msg_${message.chatId}_${message.timestamp}_${message.sender}"
        }
        val dedupKey = "$resolvedId|${audioUri?.toString().orEmpty()}"
        if (!recordDedupKey(dedupKey)) {
            return false
        }

        val normalizedRole = when {
            message.sender.equals("user", ignoreCase = true) -> "user"
            message.sender.equals("system", ignoreCase = true) -> "system"
            else -> "assistant"
        }
        val resolvedContent = cleanText.ifBlank {
            message.attachmentName?.let { "[Attachment: $it]" } ?: "[Audio stream]"
        }
        return sendWakeSync(
            messageId = resolvedId,
            role = normalizedRole,
            content = resolvedContent,
            timestampMs = message.timestamp,
            channel = channel,
            firestorePath = firestorePath,
            fileId = message.attachmentName,
            audioUri = audioUri
        )
    }

    /**
     * Flushes any unsynced turns from a 30-message hot window list into the IPC pipeline.
     */
    fun syncWindowSnapshot(
        messages: List<ChatMessage>,
        firestorePathResolver: (ChatMessage) -> String? = { null }
    ): Int {
        var dispatchedOrQueued = 0
        for (msg in messages) {
            if (msg.isDeleted || !msg.hasPersistableContent) continue
            val existingAudioUri = msg.audioTrackUri
                ?.takeIf { it.startsWith("content://") }
                ?.let { runCatching { Uri.parse(it) }.getOrNull() }
            val sent = pushChatMessageTurn(
                message = msg,
                firestorePath = firestorePathResolver(msg),
                audioUri = existingAudioUri
            )
            if (sent) {
                dispatchedOrQueued++
            }
        }
        return dispatchedOrQueued
    }

    fun flushPendingQueue(): Int {
        val messenger = serviceMessenger ?: return 0
        val toFlush = synchronized(lock) {
            if (pendingQueue.isEmpty()) return 0
            val copy = pendingQueue.toList()
            pendingQueue.clear()
            copy
        }
        var flushedCount = 0
        for (item in toFlush) {
            val ok = dispatchWakeSyncOverMessenger(
                messenger = messenger,
                messageId = item.messageId,
                role = item.role,
                content = item.content,
                timestampMs = item.timestampMs,
                channel = item.channel,
                firestorePath = item.firestorePath,
                fileId = item.fileId,
                audioUri = item.audioUri
            )
            if (ok) {
                flushedCount++
            } else if (serviceMessenger == null) {
                // Service dropped mid-flush; re-enqueue remaining items
                enqueuePendingSync(item)
            }
        }
        val remaining = synchronized(lock) { pendingQueue.size }
        _bridgeState.value = _bridgeState.value.copy(queuedCount = remaining)
        return flushedCount
    }

    fun clearDedupCache() {
        synchronized(dispatchedDedupKeys) {
            dispatchedDedupKeys.clear()
        }
    }

    private fun recordDedupKey(key: String): Boolean {
        synchronized(dispatchedDedupKeys) {
            if (!dispatchedDedupKeys.add(key)) {
                return false
            }
            if (dispatchedDedupKeys.size > MAX_SENT_DEDUP_KEYS) {
                val iterator = dispatchedDedupKeys.iterator()
                if (iterator.hasNext()) {
                    iterator.next()
                    iterator.remove()
                }
            }
            return true
        }
    }

    private fun enqueuePendingSync(item: PendingWakeSync) {
        val sizeAfter = synchronized(lock) {
            pendingQueue.removeAll {
                it.messageId == item.messageId && it.audioUri == item.audioUri
            }
            while (pendingQueue.size >= MAX_QUEUED_TURNS) {
                pendingQueue.removeFirst()
            }
            pendingQueue.addLast(item)
            pendingQueue.size
        }
        _bridgeState.value = _bridgeState.value.copy(
            queuedCount = sizeAfter,
            statusText = if (isBindRequested) {
                "Connecting ($sizeAfter queued)"
            } else if (!checkHostInstalled()) {
                "Host not installed ($sizeAfter queued)"
            } else {
                "Queued ($sizeAfter pending)"
            }
        )
    }

    private fun dispatchWakeSyncOverMessenger(
        messenger: Messenger,
        messageId: String,
        role: String,
        content: String,
        timestampMs: Long,
        channel: String,
        firestorePath: String?,
        fileId: String?,
        audioUri: Uri?
    ): Boolean {
        // Grant explicit read access before sending MSG_WAKE_SYNC (105)
        audioUri?.let { uri ->
            try {
                context.grantUriPermission(
                    BRIDGE_PACKAGE,
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (e: Exception) {
                Log.w(TAG, "grantUriPermission failed for uri=$uri: ${e.message}")
            }
        }

        val payload = Bundle().apply {
            putString("channel", if (audioUri != null) AUDIO_CHANNEL else channel)
            putString("message_id", messageId)
            putString("role", role)
            putString("content", content)
            putLong("timestamp_ms", timestampMs)
            firestorePath?.let { putString("firestore_path", it) }
            fileId?.let { putString("file_id", it) }
            audioUri?.let { putString("audio_stream_uri", it.toString()) }
        }

        val msg = Message.obtain(null, MSG_WAKE_SYNC).apply {
            data = payload
        }

        return try {
            messenger.send(msg)
            val prev = _bridgeState.value
            _bridgeState.value = prev.copy(
                isBound = true,
                isBinding = false,
                statusText = "Connected to HostChatBridgeService",
                queuedCount = synchronized(lock) { pendingQueue.size },
                syncedCount = prev.syncedCount + 1,
                lastSyncedMessageId = messageId,
                lastSyncedTimestampMs = timestampMs,
                lastError = null
            )
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed sending MSG_WAKE_SYNC for messageId=$messageId", e)
            serviceMessenger = null
            isBound = false
            enqueuePendingSync(
                PendingWakeSync(
                    messageId = messageId,
                    role = role,
                    content = content,
                    timestampMs = timestampMs,
                    channel = channel,
                    firestorePath = firestorePath,
                    fileId = fileId,
                    audioUri = audioUri
                )
            )
            _bridgeState.value = _bridgeState.value.copy(
                isBound = false,
                isBinding = false,
                statusText = "Send failed — queued",
                lastError = e.message
            )
            false
        }
    }
}
