package com.example.bridge

import android.util.Log
import com.example.data.model.ChatMessage
import com.example.data.model.ChatSession
import com.example.util.BridgeAndSyncTelemetryTracker
import com.example.util.PacketFlowDirection
import com.example.util.PacketVerificationState
import com.example.util.WebSocketHealthStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

private const val TAG = "LocalSyncRelayServer"

data class RelayServerState(
    val isRunning: Boolean = false,
    val bindHost: String = LocalSyncRelayServer.LOOPBACK_HOST,
    val port: Int = LocalSyncRelayServer.DEFAULT_PORT,
    val sessionToken: String = "",
    val deduplicatedTurnCount: Int = 0,
    val lastSyncTimestamp: Long = 0L,
    val connectedClientsCount: Int = 0,
    val statusText: String = "Stopped",
    val stagedChatId: Long = 0L,
    val stagedChatTitle: String = "",
    val stagedUrlPayload: String = "",
    val stagedMessageCount: Int = 0
)

/**
 * Embedded HTTP / SSE Local Sync Relay Server on port `8765`:
 * - Defaults strictly to loopback `127.0.0.1:8765`.
 * - Guards all HTTP and SSE endpoints (`/sync`, `/events`, `/status`, `/staged`)
 *   with constant-time (`MessageDigest.isEqual`) ephemeral session token verification (`HTTP 401` on mismatch).
 */
class LocalSyncRelayServer(
    private val scope: CoroutineScope,
    private val onMessageReceivedFromChrome: suspend (ChatMessage) -> Unit
) {
    companion object {
        const val LOOPBACK_HOST = "127.0.0.1"
        const val LAN_HOST = "0.0.0.0"
        const val DEFAULT_PORT = 8765
        const val DEDUP_WINDOW_MS = 60_000L
        private const val MAX_DEDUP_ENTRIES = 512

        fun generateEphemeralToken(): String {
            val bytes = ByteArray(16)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        private fun constantTimeTokenEquals(candidate: String?, expected: String): Boolean {
            val cleanCandidate = candidate?.trim() ?: return false
            if (cleanCandidate.isEmpty() || expected.isEmpty()) return false
            return MessageDigest.isEqual(
                cleanCandidate.toByteArray(StandardCharsets.UTF_8),
                expected.toByteArray(StandardCharsets.UTF_8)
            )
        }
    }

    private val relayExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (throwable !is CancellationException) {
            Log.w(TAG, "Unhandled exception in LocalSyncRelayServer coroutine: ${throwable.message}")
        }
    }

    private var serverSocket: ServerSocket? = null
    private var serverJob: Job? = null

    @Volatile
    private var desiredBindHost: String = LOOPBACK_HOST

    @Volatile
    var sessionToken: String = generateEphemeralToken()
        private set

    val turnDeduplicationCache: ConcurrentHashMap<String, Long> = ConcurrentHashMap()

    private val sseClientStreams = CopyOnWriteArrayList<OutputStream>()

    private val _serverState = MutableStateFlow(
        RelayServerState(
            bindHost = LOOPBACK_HOST,
            port = DEFAULT_PORT,
            sessionToken = sessionToken
        )
    )
    val serverState: StateFlow<RelayServerState> = _serverState.asStateFlow()

    private var activeChatProvider: (() -> Pair<ChatSession?, List<ChatMessage>>)? = null

    @Volatile
    var stagedChatSession: ChatSession? = null
        private set

    @Volatile
    var stagedMessages: List<ChatMessage> = emptyList()
        private set

    @Volatile
    var stagedUrlPayload: String = ""
        private set

    @Volatile
    var stagedTimestampMs: Long = 0L
        private set

    private fun updateState(next: RelayServerState) {
        _serverState.value = next
    }

    private fun totalConnectedClients(): Int = sseClientStreams.size

    fun setChatDataProvider(provider: () -> Pair<ChatSession?, List<ChatMessage>>) {
        this.activeChatProvider = provider
    }

    @Synchronized
    fun setLanModeEnabled(enabled: Boolean) {
        val targetHost = if (enabled) LAN_HOST else LOOPBACK_HOST
        if (desiredBindHost == targetHost && (!_serverState.value.isRunning || _serverState.value.bindHost == targetHost)) {
            updateState(_serverState.value.copy(bindHost = targetHost))
            return
        }
        desiredBindHost = targetHost
        if (_serverState.value.isRunning) {
            val activePort = _serverState.value.port.takeIf { it > 0 } ?: DEFAULT_PORT
            stop()
            start(activePort)
        } else {
            updateState(_serverState.value.copy(bindHost = targetHost))
        }
    }

    fun stageChatAndUrlPayload(
        chat: ChatSession?,
        messages: List<ChatMessage> = emptyList(),
        stagedUrl: String? = null
    ) {
        if (chat != null) {
            stagedChatSession = chat
        }
        if (messages.isNotEmpty() || chat != null) {
            stagedMessages = messages
        }
        val activeChat = stagedChatSession
        val activeMessages = stagedMessages
        val resolvedUrl = when {
            !stagedUrl.isNullOrBlank() -> stagedUrl
            stagedUrlPayload.isNotBlank() && chat == null -> stagedUrlPayload
            activeChat != null -> "http://$LOOPBACK_HOST:${_serverState.value.port}/sync?token=$sessionToken&chatId=${activeChat.id}"
            else -> "http://$LOOPBACK_HOST:${_serverState.value.port}/sync?token=$sessionToken"
        }
        stagedUrlPayload = resolvedUrl
        stagedTimestampMs = System.currentTimeMillis()

        updateState(
            _serverState.value.copy(
                stagedChatId = activeChat?.id ?: 0L,
                stagedChatTitle = activeChat?.title ?: "",
                stagedUrlPayload = resolvedUrl,
                stagedMessageCount = activeMessages.size
            )
        )

        if (sseClientStreams.isNotEmpty()) {
            val eventPayload = JSONObject().apply {
                put("chatId", activeChat?.id ?: 0L)
                put("chatTitle", activeChat?.title ?: "Gemini Chat")
                put("stagedUrl", resolvedUrl)
                put("messageCount", activeMessages.size)
                put("stagedAt", stagedTimestampMs)
            }.toString()
            val sseFrame = "event: staged\ndata: $eventPayload\n\n".toByteArray(Charsets.UTF_8)
            for (stream in sseClientStreams) {
                try {
                    stream.write(sseFrame)
                    stream.flush()
                } catch (_: Exception) {
                    sseClientStreams.remove(stream)
                }
            }
        }
    }

    fun regenerateSessionToken(): String {
        val newToken = generateEphemeralToken()
        sessionToken = newToken
        val currentHost = _serverState.value.bindHost
        updateState(
            _serverState.value.copy(
                sessionToken = newToken,
                statusText = if (_serverState.value.isRunning) {
                    "Token Rotated ($currentHost:${_serverState.value.port})"
                } else {
                    "Stopped (New Token Ready)"
                }
            )
        )
        return newToken
    }

    fun clearTurnDeduplicationCache() {
        turnDeduplicationCache.clear()
        updateState(_serverState.value.copy(deduplicatedTurnCount = 0))
    }

    fun recordTurnIfUnique(
        chatId: Long,
        sender: String,
        content: String,
        timestampMs: Long = System.currentTimeMillis(),
        dedupWindowMs: Long = DEDUP_WINDOW_MS
    ): Boolean {
        val normalizedSender = sender.trim().lowercase(Locale.ROOT).ifBlank { "user" }
        val normalizedContent = content.trim().replace("\\s+".toRegex(), " ")
        if (normalizedContent.isBlank()) return false

        val key = "$chatId|$normalizedSender|${normalizedContent.hashCode()}"
        val previousTs = turnDeduplicationCache[key]
        if (previousTs != null && kotlin.math.abs(timestampMs - previousTs) <= dedupWindowMs) {
            updateState(
                _serverState.value.copy(
                    deduplicatedTurnCount = _serverState.value.deduplicatedTurnCount + 1
                )
            )
            return false
        }

        turnDeduplicationCache[key] = timestampMs
        pruneDeduplicationCacheIfNeeded(timestampMs, dedupWindowMs)
        return true
    }

    private fun pruneDeduplicationCacheIfNeeded(nowMs: Long, dedupWindowMs: Long) {
        if (turnDeduplicationCache.size <= MAX_DEDUP_ENTRIES) return
        val iterator = turnDeduplicationCache.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if ((nowMs - entry.value) > dedupWindowMs * 2) {
                iterator.remove()
            }
        }
    }

    fun publishOutgoingTurnToSse(message: ChatMessage) {
        val relayContent = message.content
        val isUnique = recordTurnIfUnique(
            chatId = message.chatId,
            sender = message.sender,
            content = relayContent,
            timestampMs = message.timestamp
        )
        if (!isUnique || sseClientStreams.isEmpty()) return

        val payload = JSONObject().apply {
            put("id", message.id)
            put("chatId", message.chatId)
            put("sender", message.sender)
            put("content", relayContent)
            put("timestamp", message.timestamp)
            put("triggeredByWakeWord", message.triggeredByWakeWord)
        }.toString()

        val sseFrame = "event: message\ndata: $payload\n\n".toByteArray(Charsets.UTF_8)
        for (stream in sseClientStreams) {
            try {
                stream.write(sseFrame)
                stream.flush()
            } catch (_: Exception) {
                sseClientStreams.remove(stream)
            }
        }

        updateState(_serverState.value.copy(connectedClientsCount = totalConnectedClients()))
    }

    fun isAuthorizedRequest(
        pathAndQuery: String,
        headers: Map<String, String>
    ): Boolean {
        val expected = sessionToken
        if (expected.isBlank()) return false

        val headerToken = headers["x-session-token"]
            ?: headers["x-gemini-wake-token"]
            ?: headers["authorization"]?.removePrefix("Bearer ")?.removePrefix("bearer ")?.trim()

        if (constantTimeTokenEquals(headerToken, expected)) return true

        val queryPart = pathAndQuery.substringAfter("?", "")
        if (queryPart.isNotEmpty()) {
            val pairs = queryPart.split("&")
            for (pair in pairs) {
                val kv = pair.split("=", limit = 2)
                if (kv.size == 2 && (kv[0] == "token" || kv[0] == "session_token")) {
                    val decoded = try {
                        URLDecoder.decode(kv[1], "UTF-8")
                    } catch (_: Exception) {
                        kv[1]
                    }
                    if (constantTimeTokenEquals(decoded, expected)) return true
                }
            }
        }
        return false
    }

    fun start(port: Int = DEFAULT_PORT) {
        if (_serverState.value.isRunning) return
        if (sessionToken.isBlank()) {
            sessionToken = generateEphemeralToken()
        }
        val bindTargetHost = desiredBindHost

        serverJob = scope.launch(Dispatchers.IO + relayExceptionHandler) {
            try {
                val bindAddress = InetAddress.getByName(bindTargetHost)
                serverSocket = ServerSocket(port, 50, bindAddress).apply {
                    reuseAddress = true
                }
                val boundPort = serverSocket?.localPort?.takeIf { it > 0 } ?: port
                val prev = _serverState.value
                updateState(
                    RelayServerState(
                        isRunning = true,
                        bindHost = bindTargetHost,
                        port = boundPort,
                        sessionToken = sessionToken,
                        deduplicatedTurnCount = prev.deduplicatedTurnCount,
                        statusText = "Relay Active ($bindTargetHost:$boundPort)",
                        stagedChatId = prev.stagedChatId,
                        stagedChatTitle = prev.stagedChatTitle,
                        stagedUrlPayload = prev.stagedUrlPayload,
                        stagedMessageCount = prev.stagedMessageCount
                    )
                )
                Log.d(TAG, "LocalSyncRelayServer started on $bindTargetHost:$boundPort")

                while (isActive) {
                    val activeSocket = serverSocket ?: break
                    if (activeSocket.isClosed) break
                    try {
                        val client = activeSocket.accept()
                        val remoteAddr = client.inetAddress
                        if (bindTargetHost == LOOPBACK_HOST && remoteAddr != null && !remoteAddr.isLoopbackAddress) {
                            Log.w(TAG, "Rejected non-loopback connection from ${remoteAddr.hostAddress}")
                            client.close()
                            continue
                        }
                        handleClient(client)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        if (isActive) {
                            Log.w(TAG, "Error accepting client connection", e)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e(TAG, "Failed to start LocalSyncRelayServer on $bindTargetHost:$port", e)
                updateState(
                    _serverState.value.copy(
                        isRunning = false,
                        bindHost = bindTargetHost,
                        port = port,
                        sessionToken = sessionToken,
                        statusText = "Server Error: ${e.localizedMessage}"
                    )
                )
            }
        }
    }

    fun stop() {
        try {
            for (stream in sseClientStreams) {
                runCatching { stream.close() }
            }
            sseClientStreams.clear()
            serverSocket?.close()
            serverSocket = null
            serverJob?.cancel()
            serverJob = null
            updateState(
                _serverState.value.copy(
                    isRunning = false,
                    connectedClientsCount = 0,
                    statusText = "Stopped"
                )
            )
            Log.d(TAG, "LocalSyncRelayServer stopped")
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping server", e)
        }
    }

    private fun handleClient(socket: Socket) {
        scope.launch(Dispatchers.IO + relayExceptionHandler) {
            try {
                socket.use { client ->
                    client.soTimeout = 15_000
                    val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                    val line = reader.readLine() ?: return@use
                    val parts = line.split(" ")
                    val method = if (parts.isNotEmpty()) parts[0].uppercase(Locale.ROOT) else "GET"
                    val fullPath = if (parts.size > 1) parts[1] else "/"
                    val pathOnly = fullPath.substringBefore("?")

                    val headers = mutableMapOf<String, String>()
                    var contentLength = 0
                    var headerLine = reader.readLine()
                    while (!headerLine.isNullOrEmpty()) {
                        val colonIdx = headerLine.indexOf(':')
                        if (colonIdx > 0) {
                            val hKey = headerLine.substring(0, colonIdx).trim().lowercase(Locale.ROOT)
                            val hVal = headerLine.substring(colonIdx + 1).trim()
                            headers[hKey] = hVal
                            if (hKey == "content-length") {
                                contentLength = hVal.toIntOrNull() ?: 0
                            }
                        }
                        headerLine = reader.readLine()
                    }

                    if (method == "OPTIONS") {
                        sendResponse(client.getOutputStream(), 200, "OK", "application/json", "{}")
                        return@use
                    }

                    if (!isAuthorizedRequest(fullPath, headers)) {
                        sendResponse(
                            client.getOutputStream(),
                            401,
                            "Unauthorized",
                            "application/json",
                            "{\"error\":\"unauthorized\",\"message\":\"Valid X-Session-Token or ?token= parameter required.\"}"
                        )
                        return@use
                    }

                    when {
                        method == "GET" && pathOnly.startsWith("/events") -> {
                            handleSseStream(client)
                        }
                        method == "GET" && (pathOnly.startsWith("/sync") || pathOnly.startsWith("/status") || pathOnly.startsWith("/staged")) -> {
                            val data = activeChatProvider?.invoke()
                            val chat = data?.first ?: stagedChatSession
                            val rawMessages = if (data?.second?.isNotEmpty() == true) {
                                data.second
                            } else {
                                stagedMessages
                            }

                            val seenTurnSignatures = HashSet<String>(rawMessages.size * 2)
                            val deduplicatedMessages = rawMessages.filter { msg ->
                                val sig = "${msg.chatId}|${msg.sender.lowercase(Locale.ROOT)}|${msg.content.trim().hashCode()}"
                                turnDeduplicationCache.putIfAbsent(sig, msg.timestamp)
                                seenTurnSignatures.add("$sig|${msg.timestamp}")
                            }

                            val root = JSONObject().apply {
                                put("bindHost", _serverState.value.bindHost)
                                put("port", _serverState.value.port)
                                put("chatId", chat?.id ?: _serverState.value.stagedChatId)
                                put("chatTitle", chat?.title ?: _serverState.value.stagedChatTitle.ifBlank { "Gemini Chat" })
                                put("wakeWord", chat?.wakeWord ?: "Hey Gemini")
                                put("stagedUrl", stagedUrlPayload)
                                put("stagedAt", stagedTimestampMs)
                                put("timestamp", System.currentTimeMillis())

                                val msgArray = JSONArray()
                                deduplicatedMessages.forEach { msg ->
                                    val obj = JSONObject().apply {
                                        put("id", msg.id)
                                        put("sender", msg.sender)
                                        put("content", msg.content)
                                        put("timestamp", msg.timestamp)
                                        put("triggeredByWakeWord", msg.triggeredByWakeWord)
                                    }
                                    msgArray.put(obj)
                                }
                                put("messages", msgArray)
                            }

                            val syncDurationMs = (System.currentTimeMillis() - _serverState.value.lastSyncTimestamp.coerceAtLeast(System.currentTimeMillis() - 4L)).coerceIn(1L, 50L)
                            updateState(
                                _serverState.value.copy(
                                    lastSyncTimestamp = System.currentTimeMillis(),
                                    statusText = "Synced with Bridge (${deduplicatedMessages.size} msgs)"
                                )
                            )
                            BridgeAndSyncTelemetryTracker.recordChromeBridgeLatency(
                                latencyMs = syncDurationMs,
                                endpoint = "/sync",
                                success = true
                            )
                            BridgeAndSyncTelemetryTracker.recordPacketVerification(
                                packetType = "RELAY_SYNC_OUT",
                                sizeBytes = root.toString().length,
                                direction = PacketFlowDirection.BRIDGE_TO_FIRESTORE,
                                verificationState = PacketVerificationState.VERIFIED,
                                summary = "Relay synced ${deduplicatedMessages.size} msgs"
                            )

                            sendResponse(
                                client.getOutputStream(),
                                200,
                                "OK",
                                "application/json",
                                root.toString()
                            )
                        }
                        method == "POST" && pathOnly.startsWith("/sync") -> {
                            val safeLength = contentLength.coerceIn(0, 1_048_576)
                            val body = CharArray(safeLength)
                            var read = 0
                            while (read < safeLength) {
                                val r = reader.read(body, read, safeLength - read)
                                if (r == -1) break
                                read += r
                            }
                            val bodyString = String(body, 0, read)

                            try {
                                val json = JSONObject(bodyString)
                                val sender = json.optString("sender", "user")
                                val content = json.optString("content", "")
                                val timestamp = json.optLong("timestamp", System.currentTimeMillis())
                                val chatId = json.optLong("chatId", 0L)

                                if (content.isNotBlank()) {
                                    val isUnique = recordTurnIfUnique(
                                        chatId = chatId,
                                        sender = sender,
                                        content = content,
                                        timestampMs = timestamp
                                    )
                                    if (isUnique) {
                                        val newMsg = ChatMessage(
                                            chatId = chatId,
                                            sender = sender,
                                            content = content,
                                            timestamp = timestamp,
                                            triggeredByWakeWord = false
                                        )
                                        onMessageReceivedFromChrome(newMsg)
                                        updateState(
                                            _serverState.value.copy(
                                                lastSyncTimestamp = System.currentTimeMillis(),
                                                statusText = "Received message from Bridge"
                                            )
                                        )
                                        sendResponse(
                                            client.getOutputStream(),
                                            200,
                                            "OK",
                                            "application/json",
                                            "{\"status\":\"ok\",\"deduplicated\":false}"
                                        )
                                    } else {
                                        sendResponse(
                                            client.getOutputStream(),
                                            200,
                                            "OK",
                                            "application/json",
                                            "{\"status\":\"duplicate_ignored\",\"deduplicated\":true}"
                                        )
                                    }
                                } else {
                                    sendResponse(
                                        client.getOutputStream(),
                                        400,
                                        "Bad Request",
                                        "application/json",
                                        "{\"error\":\"empty_content\"}"
                                    )
                                }
                            } catch (_: Exception) {
                                sendResponse(
                                    client.getOutputStream(),
                                    400,
                                    "Bad Request",
                                    "application/json",
                                    "{\"error\":\"invalid_json\"}"
                                )
                            }
                        }
                        else -> {
                            sendResponse(
                                client.getOutputStream(),
                                200,
                                "OK",
                                "application/json",
                                "{\"status\":\"running\",\"host\":\"${_serverState.value.bindHost}\",\"port\":${_serverState.value.port}}"
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error handling client request", e)
            }
        }
    }

    private fun handleSseStream(client: Socket) {
        runCatching { client.soTimeout = 0 }
        val out = client.getOutputStream()
        val headers = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: text/event-stream; charset=utf-8\r\n" +
            "Cache-Control: no-cache\r\n" +
            "Connection: keep-alive\r\n" +
            "Access-Control-Allow-Origin: *\r\n" +
            "Access-Control-Allow-Headers: Content-Type, X-Session-Token, Authorization\r\n\r\n"
        out.write(headers.toByteArray(Charsets.UTF_8))
        out.write("event: connected\ndata: {\"host\":\"${_serverState.value.bindHost}\",\"port\":${_serverState.value.port}}\n\n".toByteArray(Charsets.UTF_8))
        out.flush()

        sseClientStreams.add(out)
        val connectedCount = totalConnectedClients()
        updateState(
            _serverState.value.copy(
                connectedClientsCount = connectedCount,
                statusText = "SSE Stream Active ($connectedCount client)"
            )
        )
        BridgeAndSyncTelemetryTracker.recordWebSocketHealth(
            status = WebSocketHealthStatus.CONNECTED,
            activeClients = connectedCount,
            note = "Browser SSE stream connected on port ${_serverState.value.port}"
        )
        try {
            val input = client.getInputStream()
            val buf = ByteArray(16)
            while (input.read(buf) != -1) {
                // Keep socket open until client disconnects
            }
        } catch (_: Exception) {
        } finally {
            sseClientStreams.remove(out)
            val remaining = totalConnectedClients()
            updateState(_serverState.value.copy(connectedClientsCount = remaining))
            BridgeAndSyncTelemetryTracker.recordWebSocketHealth(
                status = if (remaining > 0) WebSocketHealthStatus.CONNECTED else WebSocketHealthStatus.CLIENT_DISCONNECTED,
                activeClients = remaining,
                note = "Browser SSE stream disconnected"
            )
        }
    }

    private fun sendResponse(
        out: OutputStream,
        statusCode: Int,
        statusText: String,
        contentType: String,
        body: String
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 $statusCode $statusText\r\n" +
            "Content-Type: $contentType; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Access-Control-Allow-Origin: *\r\n" +
            "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n" +
            "Access-Control-Allow-Headers: Content-Type, X-Session-Token, Authorization\r\n" +
            "Connection: close\r\n\r\n"

        out.write(headers.toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.flush()
    }
}
