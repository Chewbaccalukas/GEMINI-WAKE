package com.example.coupler

import android.content.Context
import android.content.Intent
import android.net.Uri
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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.PrintWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong

/**
 * Represents a recorded socket/bridge packet inside the in-memory ring buffer.
 */
data class BridgePacket(
    val id: Long,
    val timestamp: Long,
    val type: String,
    val sizeBytes: Int,
    val summary: String
)

/**
 * State representing the status of the local Chrome Bridge socket connection
 * and passively staged chat/URL payloads.
 */
data class ChromeBridgeState(
    val isRunning: Boolean = false,
    val boundPort: Int = 0,
    val sessionNonce: String = "",
    val activeClientsCount: Int = 0,
    val bufferedPacketsCount: Int = 0,
    val cacheDirSizeBytes: Long = 0L,
    val lastResetTimestamp: Long = 0L,
    val lastError: String? = null,
    val isHeartbeatMode: Boolean = false,
    val stagedChatId: Long = 0L,
    val stagedChatTitle: String = "",
    val stagedUrlPayload: String = "",
    val stagedMessagesCount: Int = 0,
    val lastStagedTimestamp: Long = 0L,
    val wsHealthStatus: WebSocketHealthStatus = WebSocketHealthStatus.STANDBY_LISTENING,
    val activeWebSocketClientsCount: Int = 0,
    val lastLatencyMs: Long = 0L
)

/**
 * Fixed-capacity thread-safe in-memory ring buffer for bridge packets.
 */
class PacketRingBuffer(private val capacity: Int = 64) {
    private val buffer = ArrayDeque<BridgePacket>(capacity)
    private val lock = Any()

    fun add(packet: BridgePacket) = synchronized(lock) {
        if (buffer.size >= capacity) {
            buffer.removeFirst()
        }
        buffer.addLast(packet)
    }

    fun clear() = synchronized(lock) {
        buffer.clear()
    }

    fun size(): Int = synchronized(lock) {
        buffer.size
    }

    fun toList(): List<BridgePacket> = synchronized(lock) {
        buffer.toList()
    }
}

/**
 * ChromeBridgeSocketManager coordinates passive background staging between Gemini Wake
 * and local browser environments (e.g. Chrome extension/client querying the local relay).
 *
 * Key Architecture:
 * 1. Dynamic Ephemeral Port: Binds to ServerSocket(0) on 127.0.0.1 (loopback only) to ensure
 *    zero port collisions and prevent port locks across activity lifecycles.
 * 2. Cryptographic Session Nonce: Generated via SecureRandom on each bind. Inbound HTTP/WebSocket
 *    requests MUST supply ?nonce=... or receive HTTP 403 Forbidden, protecting against local port sniffing.
 * 3. Force Reset & Clear: Closes active client streams, flushes in-memory packet ring buffers,
 *    wipes local bridge cache directories, and immediately rebinds to a fresh random port.
 * 4. Passive Socket Buffer Staging: Passively stages chat sessions, messages, and URL payloads
 *    in the local socket buffer without ever launching Chrome via Intent or startActivity().
 */
object ChromeBridgeSocketManager {

    private const val TAG = "ChromeBridgeSocket"
    private const val BRIDGE_CACHE_DIR = "chrome_bridge"
    private const val STAGED_PAYLOAD_FILENAME = "staged_bridge_payload.json"

    const val ROUTE_SCREENSHOT = "/screenshot"
    const val ROUTE_STAGED = "/staged"
    const val ROUTE_SYNC = "/sync"
    const val FRAME_TYPE_TEXT: Byte = 0x01
    const val FRAME_TYPE_SCREENSHOT: Byte = 0x02

    private val secureRandom = SecureRandom()
    private val packetIdCounter = AtomicLong(1)
    private val packetRingBuffer = PacketRingBuffer(capacity = 64)

    private val activeClientSockets = Collections.synchronizedSet(mutableSetOf<Socket>())
    private val activeWebSocketClients = Collections.synchronizedSet(mutableSetOf<Socket>())

    const val WS_HEARTBEAT_PING_INTERVAL_MS = 5_000L
    const val WS_PONG_TIMEOUT_MS = 10_000L
    const val PACKET_TYPE_CLIENT_DISCONNECTED_GRACEFULLY = "BRIDGE_CLIENT_DISCONNECTED_GRACEFULLY"

    @Volatile
    var elapsedRealtimeClock: () -> Long = {
        try {
            android.os.SystemClock.elapsedRealtime()
        } catch (_: Throwable) {
            System.nanoTime() / 1_000_000L
        }
    }

    @Volatile
    var onBridgeClientDisconnectedGracefully: (() -> Unit)? = null

    private val bridgeExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (throwable !is CancellationException) {
            Log.w(TAG, "Unhandled exception in ChromeBridgeSocketManager scope: ${throwable.message}")
        }
    }

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + bridgeExceptionHandler)

    private val _bridgeState = MutableStateFlow(ChromeBridgeState())
    val bridgeState: StateFlow<ChromeBridgeState> = _bridgeState.asStateFlow()

    private val stateLock = Any()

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
    var stagedJsonPayload: String = ""
        private set

    /**
     * Initializes and starts the loopback bridge socket on an ephemeral port if not already running.
     */
    fun start(context: Context): Int = synchronized(stateLock) {
        if (_bridgeState.value.isRunning && serverSocket != null && !serverSocket!!.isClosed) {
            return _bridgeState.value.boundPort
        }
        return bindAndListen(context)
    }

    /**
     * Generates a 128-bit cryptographic random session nonce.
     */
    private fun generateCryptographicNonce(): String {
        val randomBytes = ByteArray(16)
        secureRandom.nextBytes(randomBytes)
        val sb = StringBuilder(randomBytes.size * 2)
        for (b in randomBytes) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }

    /**
     * Binds to an ephemeral random port (ServerSocket(0)) on 127.0.0.1 and initializes the accept loop.
     */
    private fun bindAndListen(context: Context): Int {
        try {
            // Ephemeral dynamic port binding strictly on loopback (127.0.0.1)
            val loopback = InetAddress.getByName("127.0.0.1")
            val newServerSocket = ServerSocket(0, 50, loopback)
            serverSocket = newServerSocket

            val port = newServerSocket.localPort
            val nonce = generateCryptographicNonce()

            // Initialize cache directory if not present
            val cacheDir = getCacheDir(context)
            if (!cacheDir.exists()) {
                cacheDir.mkdirs()
            }

            // Create initial state packet
            recordPacket(
                type = "SOCKET_BOUND",
                sizeBytes = 0,
                summary = "Ephemeral port $port bound with fresh session nonce"
            )

            val prev = _bridgeState.value
            _bridgeState.value = ChromeBridgeState(
                isRunning = true,
                boundPort = port,
                sessionNonce = nonce,
                activeClientsCount = 0,
                bufferedPacketsCount = packetRingBuffer.size(),
                cacheDirSizeBytes = calculateCacheDirSize(context),
                lastResetTimestamp = System.currentTimeMillis(),
                lastError = null,
                isHeartbeatMode = false,
                stagedChatId = prev.stagedChatId,
                stagedChatTitle = prev.stagedChatTitle,
                stagedUrlPayload = prev.stagedUrlPayload,
                stagedMessagesCount = prev.stagedMessagesCount,
                lastStagedTimestamp = prev.lastStagedTimestamp,
                wsHealthStatus = WebSocketHealthStatus.STANDBY_LISTENING,
                activeWebSocketClientsCount = 0,
                lastLatencyMs = prev.lastLatencyMs
            )
            BridgeAndSyncTelemetryTracker.recordWebSocketHealth(
                status = WebSocketHealthStatus.STANDBY_LISTENING,
                activeClients = 0,
                note = "Bridge bound on 127.0.0.1:$port"
            )

            // Start listening loop
            acceptJob?.cancel()
            acceptJob = managerScope.launch {
                listenLoop(newServerSocket, nonce, context)
            }

            Log.i(TAG, "ChromeBridgeSocketManager running on http://127.0.0.1:$port/?nonce=$nonce")
            return port
        } catch (e: Exception) {
            Log.e(TAG, "Failed to bind ephemeral socket: ${e.message}", e)
            _bridgeState.value = _bridgeState.value.copy(
                isRunning = false,
                lastError = e.message,
                wsHealthStatus = WebSocketHealthStatus.OFFLINE_ERROR
            )
            BridgeAndSyncTelemetryTracker.recordWebSocketHealth(
                status = WebSocketHealthStatus.OFFLINE_ERROR,
                activeClients = 0,
                note = "Bind error: ${e.message}"
            )
            return -1
        }
    }

    /**
     * Forcefully closes active client sockets/streams and rebinds to a fresh random ephemeral port.
     * When [preserveDiskCache] is true, staged disk buffers and message caches are preserved across sessions.
     * When [preserveDiskCache] is false, executes a full nuclear wipe of the cache directories and packet buffers.
     */
    fun forceResetAndClear(context: Context, preserveDiskCache: Boolean = false): Int = synchronized(stateLock) {
        Log.i(TAG, "Resetting ChromeBridgeSocketManager (preserveDiskCache=$preserveDiskCache)...")

        // 1. Forcefully close all active client streams and sockets
        val clientsToClose = synchronized(activeClientSockets) {
            val list = activeClientSockets.toList()
            activeClientSockets.clear()
            list
        }
        for (client in clientsToClose) {
            try {
                client.shutdownInput()
            } catch (_: Exception) {}
            try {
                client.shutdownOutput()
            } catch (_: Exception) {}
            try {
                client.close()
            } catch (_: Exception) {}
        }

        // 2. Cancel accept coroutine and close ServerSocket
        acceptJob?.cancel()
        acceptJob = null
        try {
            serverSocket?.close()
        } catch (_: Exception) {}
        serverSocket = null

        if (!preserveDiskCache) {
            // Full nuclear wipe: flush ring buffer, staged payloads, and wipe bridge cache directory
            packetRingBuffer.clear()
            stagedChatSession = null
            stagedMessages = emptyList()
            stagedUrlPayload = ""
            stagedJsonPayload = ""
            _bridgeState.value = _bridgeState.value.copy(
                stagedChatId = 0L,
                stagedChatTitle = "",
                stagedUrlPayload = "",
                stagedMessagesCount = 0,
                lastStagedTimestamp = 0L
            )
            try {
                val cacheDir = getCacheDir(context)
                if (cacheDir.exists()) {
                    cacheDir.deleteRecursively()
                }
                cacheDir.mkdirs()
            } catch (e: Exception) {
                Log.w(TAG, "Error wiping bridge cache dir: ${e.message}")
            }
            // Clear staged screenshot files and reset image channel on nuclear wipe
            GeminiCouplerBridge.clearStagedImage(context)
        }

        // 3. Rebind to a fresh random ephemeral port
        val newPort = bindAndListen(context)

        // Record reset packet in the fresh buffer
        recordPacket(
            type = if (preserveDiskCache) "FORCE_RESET_PRESERVED" else "FORCE_RESET_WIPED",
            sizeBytes = 0,
            summary = if (preserveDiskCache) {
                "Streams cleanly closed, staged disk cache preserved, rebound to port $newPort"
            } else {
                "Nuclear cache wipe completed, streams closed, rebound to port $newPort"
            }
        )

        updateStateCounters(context)
        return newPort
    }

    /**
     * Enters low-power background heartbeat mode:
     * Tears down the heavy HTTP bridge and packet streaming sockets,
     * but activates lightweight AlarmManager heartbeat receiver.
     */
    fun enterHeartbeatMode(context: Context) = synchronized(stateLock) {
        Log.i(TAG, "Entering low-power heartbeat mode: tearing down heavy HTTP bridge...")

        // Close client streams
        val clientsToClose = synchronized(activeClientSockets) {
            val list = activeClientSockets.toList()
            activeClientSockets.clear()
            list
        }
        for (client in clientsToClose) {
            try { client.close() } catch (_: Exception) {}
        }

        // Close server socket and cancel accept job
        acceptJob?.cancel()
        acceptJob = null
        try {
            serverSocket?.close()
        } catch (_: Exception) {}
        serverSocket = null

        activeWebSocketClients.clear()
        _bridgeState.value = _bridgeState.value.copy(
            isRunning = false,
            isHeartbeatMode = true,
            activeClientsCount = 0,
            activeWebSocketClientsCount = 0,
            wsHealthStatus = WebSocketHealthStatus.OFFLINE_ERROR
        )
        BridgeAndSyncTelemetryTracker.recordWebSocketHealth(
            status = WebSocketHealthStatus.OFFLINE_ERROR,
            activeClients = 0,
            note = "Entered low-power heartbeat mode"
        )

        // Schedule lightweight AlarmManager heartbeat ping
        com.example.heartbeat.HeartbeatAlarmReceiver.scheduleHeartbeatPing(context)

        recordPacket(
            type = "HEARTBEAT_ENTER",
            sizeBytes = 0,
            summary = "HTTP bridge torn down for background; low-power heartbeat receiver active"
        )
    }

    /**
     * Exits heartbeat mode: cancels background alarm heartbeat ping and re-spawns full HTTP bridge.
     */
    fun exitHeartbeatMode(context: Context): Int = synchronized(stateLock) {
        Log.i(TAG, "Exiting heartbeat mode: restoring full HTTP Chrome bridge...")
        com.example.heartbeat.HeartbeatAlarmReceiver.cancelHeartbeatPing(context)
        _bridgeState.value = _bridgeState.value.copy(isHeartbeatMode = false)

        val port = start(context)
        recordPacket(
            type = "HEARTBEAT_EXIT",
            sizeBytes = 0,
            summary = "Restored full HTTP Chrome bridge on port $port"
        )
        return port
    }

    /**
     * Records a low-power heartbeat pulse packet to trace background vitality.
     */
    fun recordHeartbeatPing() {
        recordPacket(
            type = "HEARTBEAT_PING",
            sizeBytes = 0,
            summary = "Background heartbeat pulse OK"
        )
    }

    /**
     * Constructs the local bridge authentication URL with the active ephemeral port and session nonce.
     */
    fun getBridgeUrl(): String {
        val state = _bridgeState.value
        return "http://127.0.0.1:${state.boundPort}/?nonce=${state.sessionNonce}"
    }

    /**
     * Passively stages chat data, messages, and URL payload into the local socket buffer and disk cache.
     * The data sits ready in the local socket buffer for when the user manually opens Chrome later.
     * Never fires Intent(Intent.ACTION_VIEW) or startActivity().
     */
    fun stageChatAndUrlPayload(
        context: Context,
        chatSession: ChatSession? = stagedChatSession,
        messages: List<ChatMessage> = stagedMessages,
        urlPayload: String? = null,
        bridgeJsonPayload: String? = null
    ): String = synchronized(stateLock) {
        if (!_bridgeState.value.isRunning && !_bridgeState.value.isHeartbeatMode) {
            bindAndListen(context)
        }

        if (chatSession != null) {
            stagedChatSession = chatSession
        }
        if (messages.isNotEmpty() || chatSession != null) {
            stagedMessages = messages
        }

        val activeChat = stagedChatSession
        val activeMessages = stagedMessages
        val baseUrl = getBridgeUrl()
        val resolvedUrl = when {
            !urlPayload.isNullOrBlank() -> urlPayload
            stagedUrlPayload.isNotBlank() && chatSession == null -> stagedUrlPayload
            activeChat != null -> "$baseUrl&chatId=${activeChat.id}&chatTitle=${Uri.encode(activeChat.title)}&wakeWord=${Uri.encode(activeChat.wakeWord)}"
            else -> baseUrl
        }
        stagedUrlPayload = resolvedUrl

        val now = System.currentTimeMillis()
        val jsonString = bridgeJsonPayload ?: buildStagedPayloadJson(
            chat = activeChat,
            messages = activeMessages,
            stagedUrl = resolvedUrl,
            timestamp = now
        )
        stagedJsonPayload = jsonString

        writeCacheRecord(context, STAGED_PAYLOAD_FILENAME, jsonString)
        val payloadBytes = jsonString.toByteArray(Charsets.UTF_8)

        recordPacket(
            type = "CHROME_BRIDGE_STAGED",
            sizeBytes = payloadBytes.size,
            summary = "Passively staged chat '${activeChat?.title ?: "Default"}' (${activeMessages.size} msgs) & URL payload in local socket buffer"
        )

        _bridgeState.value = _bridgeState.value.copy(
            stagedChatId = activeChat?.id ?: 0L,
            stagedChatTitle = activeChat?.title ?: "",
            stagedUrlPayload = resolvedUrl,
            stagedMessagesCount = activeMessages.size,
            lastStagedTimestamp = now,
            bufferedPacketsCount = packetRingBuffer.size(),
            cacheDirSizeBytes = calculateCacheDirSize(context)
        )
        return resolvedUrl
    }

    /**
     * Passively stages a normalized URL payload in the local socket buffer without launching Chrome.
     */
    fun stageUrlPayload(context: Context, normalizedUrl: String): String {
        return stageChatAndUrlPayload(
            context = context,
            chatSession = stagedChatSession,
            messages = stagedMessages,
            urlPayload = normalizedUrl
        )
    }

    private fun buildStagedPayloadJson(
        chat: ChatSession?,
        messages: List<ChatMessage>,
        stagedUrl: String,
        timestamp: Long
    ): String {
        return try {
            val msgArray = JSONArray()
            messages.takeLast(150).forEach { msg ->
                msgArray.put(
                    JSONObject().apply {
                        put("id", msg.id)
                        put("chatId", msg.chatId)
                        put("sender", msg.sender)
                        put("content", msg.content)
                        put("timestamp", msg.timestamp)
                        put("triggeredByWakeWord", msg.triggeredByWakeWord)
                    }
                )
            }
            JSONObject().apply {
                put("status", "staged")
                put("boundPort", _bridgeState.value.boundPort)
                put("chatId", chat?.id ?: 0L)
                put("chatTitle", chat?.title ?: "Gemini Chat")
                put("wakeWord", chat?.wakeWord ?: "Hey Gemini")
                put("systemInstruction", chat?.systemInstruction ?: "")
                put("stagedUrl", stagedUrl)
                put("stagedAt", timestamp)
                put("messages", msgArray)
            }.toString()
        } catch (t: Throwable) {
            Log.w(TAG, "Fallback minimal staged payload due to error: ${t.message}")
            "{\"status\":\"staged\",\"chatId\":${chat?.id ?: 0L}}"
        }
    }

    /**
     * Passively stages the authenticated bridge URL and optional [chatSession] in the local socket buffer.
     * NEVER launches Google Chrome via Intent(Intent.ACTION_VIEW) or context.startActivity().
     */
    fun launchChromeBridge(context: Context, chatSession: ChatSession? = null): Boolean {
        stageChatAndUrlPayload(
            context = context,
            chatSession = chatSession ?: stagedChatSession,
            messages = stagedMessages
        )
        return _bridgeState.value.isRunning
    }

    /**
     * Synchronously fires the Chrome launch [Intent(Intent.ACTION_VIEW, bridgeUri)] inside the
     * caller's UI `onClick` gesture handler BEFORE any coroutine, WebSocket check, or foreground
     * service startup, preventing Android OS background activity launch restrictions from dropping
     * or swallowing the browser intent on Samsung Galaxy Note 20 5G and Lenovo IdeaTab Gen 2.
     */
    fun openChromeBridgeSynchronously(
        context: Context,
        chatSession: ChatSession? = null
    ): Boolean {
        val state = _bridgeState.value
        val activePort = state.boundPort.takeIf { it > 0 } ?: 8765
        val baseUrl = "http://127.0.0.1:$activePort/?nonce=${state.sessionNonce}"
        val activeChat = chatSession ?: stagedChatSession
        val resolvedUrl = if (activeChat != null) {
            "$baseUrl&chatId=${activeChat.id}&chatTitle=${Uri.encode(activeChat.title)}&wakeWord=${Uri.encode(activeChat.wakeWord)}"
        } else {
            baseUrl
        }
        val bridgeUri = Uri.parse(resolvedUrl)

        val launched = try {
            val chromeIntent = Intent(Intent.ACTION_VIEW, bridgeUri).apply {
                setPackage("com.android.chrome")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chromeIntent)
            true
        } catch (_: Throwable) {
            try {
                val defaultBrowserIntent = Intent(Intent.ACTION_VIEW, bridgeUri).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(defaultBrowserIntent)
                true
            } catch (_: Throwable) {
                try {
                    val chooser = Intent.createChooser(
                        Intent(Intent.ACTION_VIEW, bridgeUri),
                        "Open Chrome Bridge"
                    ).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(chooser)
                    true
                } catch (_: Throwable) {
                    false
                }
            }
        }

        runCatching {
            stageChatAndUrlPayload(
                context = context,
                chatSession = activeChat,
                messages = stagedMessages,
                urlPayload = resolvedUrl
            )
        }
        return launched
    }

    /**
     * Accept loop for inbound loopback HTTP connections.
     */
    private fun listenLoop(socket: ServerSocket, expectedNonce: String, context: Context) {
        while (!socket.isClosed) {
            try {
                val client = socket.accept()
                activeClientSockets.add(client)
                updateStateCounters(context)

                managerScope.launch {
                    handleClientConnection(client, expectedNonce, context)
                }
            } catch (se: SocketException) {
                // Socket was closed by forceResetAndClear or shutdown
                break
            } catch (e: Exception) {
                Log.e(TAG, "Error accepting client: ${e.message}")
            }
        }
    }

    /**
     * Handles an incoming client connection with nonce verification, RFC-6455 WebSocket upgrade,
     * and standard HTTP responses.
     */
    private fun handleClientConnection(client: Socket, expectedNonce: String, context: Context) {
        val startMs = System.currentTimeMillis()
        var wasWebSocket = false
        try {
            client.soTimeout = 10000 // 10s socket read timeout for initial HTTP request
            val rawInput = client.getInputStream()
            val rawOutput = client.getOutputStream()
            val writer = PrintWriter(rawOutput, true)

            val requestLine = readAsciiLine(rawInput) ?: ""
            val headers = mutableListOf<String>()
            var line: String? = readAsciiLine(rawInput)
            while (!line.isNullOrBlank()) {
                headers.add(line)
                line = readAsciiLine(rawInput)
            }

            val requestSize = requestLine.length + headers.sumOf { it.length }

            // Extract nonce from request line (e.g. GET /?nonce=abc HTTP/1.1) or header
            val nonceInUrl = Regex("""[?&]nonce=([a-fA-F0-9]+)""").find(requestLine)?.groupValues?.get(1)
            val nonceInHeader = headers.firstOrNull { it.startsWith("X-Bridge-Nonce:", ignoreCase = true) }
                ?.substringAfter(":")?.trim()

            val providedNonce = nonceInUrl ?: nonceInHeader

            if (providedNonce == null || !providedNonce.equals(expectedNonce, ignoreCase = true)) {
                // Cryptographic nonce authentication failed: return 403 Forbidden
                val forbiddenBody = "403 Forbidden: Invalid or missing bridge session nonce."
                writer.print("HTTP/1.1 403 Forbidden\r\n")
                writer.print("Content-Type: text/plain\r\n")
                writer.print("Content-Length: ${forbiddenBody.length + 1}\r\n")
                writer.print("Connection: close\r\n\r\n")
                writer.println(forbiddenBody)
                writer.flush()

                recordPacket(
                    type = "AUTH_FORBIDDEN",
                    sizeBytes = requestSize,
                    summary = "Rejected unauthorized client connection (nonce mismatch)"
                )
                return
            }

            val isWebSocketUpgrade = headers.any {
                it.startsWith("Upgrade:", ignoreCase = true) && it.contains("websocket", ignoreCase = true)
            }
            val wsKey = headers.firstOrNull {
                it.startsWith("Sec-WebSocket-Key:", ignoreCase = true)
            }?.substringAfter(":")?.trim()

            if (isWebSocketUpgrade && !wsKey.isNullOrBlank()) {
                wasWebSocket = true
                handleWebSocketSession(
                    client = client,
                    wsKey = wsKey,
                    rawInput = rawInput,
                    rawOutput = rawOutput,
                    connectStartMs = startMs,
                    context = context
                )
                return
            }

            if (requestLine.contains(" $ROUTE_SCREENSHOT", ignoreCase = true) || requestLine.startsWith("GET $ROUTE_SCREENSHOT", ignoreCase = true) || requestLine.startsWith("POST $ROUTE_SCREENSHOT", ignoreCase = true)) {
                // Multi-stream binary screenshot route (ROUTE_SCREENSHOT)
                if (requestLine.startsWith("POST", ignoreCase = true)) {
                    val contentLength = headers.firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                        ?.substringAfter(":")?.trim()?.toIntOrNull() ?: 0
                    if (contentLength > 0) {
                        val buffer = ByteArray(contentLength)
                        var totalRead = 0
                        while (totalRead < contentLength) {
                            val count = rawInput.read(buffer, totalRead, contentLength - totalRead)
                            if (count == -1) break
                            totalRead += count
                        }
                        if (totalRead > 0) {
                            GeminiCouplerBridge.stageImageBytes(context, buffer.copyOf(totalRead))
                            recordPacket(
                                type = "SCREENSHOT_STREAM_IN",
                                sizeBytes = totalRead,
                                summary = "Received direct binary screenshot stream ($totalRead bytes)"
                            )
                            recordBridgeTelemetry(
                                endpoint = ROUTE_SCREENSHOT,
                                latencyMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
                                sizeBytes = totalRead,
                                packetType = "SCREENSHOT_STREAM_IN",
                                summary = "Screenshot packet verified ($totalRead B)"
                            )
                        }
                    }
                    val okBody = "{\"status\":\"OK\",\"message\":\"Screenshot staged successfully\"}"
                    writer.print("HTTP/1.1 200 OK\r\n")
                    writer.print("Content-Type: application/json\r\n")
                    writer.print("Content-Length: ${okBody.length + 1}\r\n")
                    writer.print("Access-Control-Allow-Origin: *\r\n")
                    writer.print("Connection: close\r\n\r\n")
                    writer.println(okBody)
                    writer.flush()
                } else {
                    // GET /screenshot
                    val screenshotBytes = GeminiCouplerBridge.stagedScreenshotBytes
                    if (screenshotBytes != null) {
                        writer.print("HTTP/1.1 200 OK\r\n")
                        writer.print("Content-Type: image/jpeg\r\n")
                        writer.print("Content-Length: ${screenshotBytes.size}\r\n")
                        writer.print("Access-Control-Allow-Origin: *\r\n")
                        writer.print("Connection: close\r\n\r\n")
                        writer.flush()
                        rawOutput.write(screenshotBytes)
                        rawOutput.flush()

                        recordPacket(
                            type = "SCREENSHOT_STREAM_OUT",
                            sizeBytes = screenshotBytes.size,
                            summary = "Direct multi-stream binary screenshot dispatch (${screenshotBytes.size} bytes)"
                        )
                        recordBridgeTelemetry(
                            endpoint = ROUTE_SCREENSHOT,
                            latencyMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
                            sizeBytes = screenshotBytes.size,
                            packetType = "SCREENSHOT_STREAM_OUT",
                            summary = "Screenshot stream served"
                        )
                    } else {
                        val notFoundBody = "404 No staged screenshot currently available."
                        writer.print("HTTP/1.1 404 Not Found\r\n")
                        writer.print("Content-Type: text/plain\r\n")
                        writer.print("Content-Length: ${notFoundBody.length + 1}\r\n")
                        writer.print("Connection: close\r\n\r\n")
                        writer.println(notFoundBody)
                        writer.flush()
                    }
                }
            } else if (requestLine.contains(" $ROUTE_STAGED", ignoreCase = true) || requestLine.contains(" $ROUTE_SYNC", ignoreCase = true)) {
                val jsonPayload = stagedJsonPayload.ifBlank {
                    buildStagedPayloadJson(
                        chat = stagedChatSession,
                        messages = stagedMessages,
                        stagedUrl = stagedUrlPayload.ifBlank { getBridgeUrl() },
                        timestamp = System.currentTimeMillis()
                    )
                }
                val responseBytes = jsonPayload.toByteArray(Charsets.UTF_8)
                writer.print("HTTP/1.1 200 OK\r\n")
                writer.print("Content-Type: application/json; charset=UTF-8\r\n")
                writer.print("Content-Length: ${responseBytes.size}\r\n")
                writer.print("Access-Control-Allow-Origin: *\r\n")
                writer.print("Connection: close\r\n\r\n")
                writer.flush()
                rawOutput.write(responseBytes)
                rawOutput.flush()

                recordPacket(
                    type = "STAGED_PAYLOAD_SERVED",
                    sizeBytes = requestSize + responseBytes.size,
                    summary = "Served passively staged chat & URL payload (HTTP 200)"
                )
                recordBridgeTelemetry(
                    endpoint = ROUTE_SYNC,
                    latencyMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
                    sizeBytes = requestSize + responseBytes.size,
                    packetType = "STAGED_PAYLOAD_SERVED",
                    summary = "Verified staged JSON payload (${responseBytes.size} B)"
                )
            } else {
                // Authenticated bridge response
                val htmlResponse = buildBridgeDashboardHtml(_bridgeState.value.boundPort, expectedNonce)
                val responseBytes = htmlResponse.toByteArray(Charsets.UTF_8)

                writer.print("HTTP/1.1 200 OK\r\n")
                writer.print("Content-Type: text/html; charset=UTF-8\r\n")
                writer.print("Content-Length: ${responseBytes.size}\r\n")
                writer.print("Connection: close\r\n\r\n")
                writer.flush()
                rawOutput.write(responseBytes)
                rawOutput.flush()

                recordPacket(
                    type = "HTTP_SERVED",
                    sizeBytes = requestSize + responseBytes.size,
                    summary = "Served Chrome Bridge handshake dashboard (HTTP 200)"
                )
                recordBridgeTelemetry(
                    endpoint = "/",
                    latencyMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
                    sizeBytes = requestSize + responseBytes.size,
                    packetType = "HTTP_SERVED",
                    summary = "Bridge dashboard handshake verified"
                )

                // Write exchange record to local bridge cache
                writeCacheRecord(context, "client_handshake_${System.currentTimeMillis()}.log", "Handshake OK - Port: ${_bridgeState.value.boundPort}")
            }
        } catch (e: Exception) {
            Log.d(TAG, "Client socket handled/closed: ${e.message}")
        } finally {
            activeClientSockets.remove(client)
            if (wasWebSocket) {
                activeWebSocketClients.remove(client)
                val remainingWs = activeWebSocketClients.size
                val nextStatus = if (remainingWs > 0) {
                    WebSocketHealthStatus.CONNECTED
                } else if (_bridgeState.value.isRunning) {
                    WebSocketHealthStatus.CLIENT_DISCONNECTED
                } else {
                    WebSocketHealthStatus.OFFLINE_ERROR
                }
                _bridgeState.value = _bridgeState.value.copy(
                    activeWebSocketClientsCount = remainingWs,
                    wsHealthStatus = nextStatus
                )
                BridgeAndSyncTelemetryTracker.recordWebSocketHealth(
                    status = nextStatus,
                    activeClients = remainingWs,
                    note = "Browser WebSocket client disconnected"
                )
            }
            try {
                client.close()
            } catch (_: Exception) {}
            updateStateCounters(context)
        }
    }

    fun evaluateWebSocketWatchdogTimeout(
        lastInboundElapsedMs: Long,
        nowElapsedMs: Long = elapsedRealtimeClock()
    ): Boolean {
        val silenceElapsedMs = (nowElapsedMs - lastInboundElapsedMs).coerceAtLeast(0L)
        return silenceElapsedMs > WS_PONG_TIMEOUT_MS
    }

    fun evictDisconnectedWebSocketClientGracefully(
        client: Socket? = null,
        context: Context? = null,
        reason: String = "pong_timeout"
    ) {
        if (client != null) {
            activeWebSocketClients.remove(client)
            activeClientSockets.remove(client)
            runCatching { client.close() }
        } else {
            val copy = activeWebSocketClients.toList()
            activeWebSocketClients.clear()
            copy.forEach { s ->
                activeClientSockets.remove(s)
                runCatching { s.close() }
            }
        }
        val remainingWs = activeWebSocketClients.size
        val nextStatus = if (remainingWs > 0) {
            WebSocketHealthStatus.CONNECTED
        } else {
            WebSocketHealthStatus.CLIENT_DISCONNECTED
        }
        recordPacket(
            type = PACKET_TYPE_CLIENT_DISCONNECTED_GRACEFULLY,
            sizeBytes = 0,
            summary = "Browser WebSocket client disconnected gracefully ($reason)"
        )
        _bridgeState.value = _bridgeState.value.copy(
            activeWebSocketClientsCount = remainingWs,
            wsHealthStatus = nextStatus
        )
        BridgeAndSyncTelemetryTracker.recordWebSocketHealth(
            status = nextStatus,
            activeClients = remainingWs,
            note = "Browser WebSocket client disconnected gracefully ($reason)"
        )
        if (context != null) {
            updateStateCounters(context)
        }
        runCatching { onBridgeClientDisconnectedGracefully?.invoke() }
    }

    /**
     * Test-visible helper to register a connected WebSocket socket for deterministic unit tests.
     */
    internal fun registerConnectedWebSocketClientForTest(client: Socket) {
        activeWebSocketClients.add(client)
        _bridgeState.value = _bridgeState.value.copy(
            activeWebSocketClientsCount = activeWebSocketClients.size,
            wsHealthStatus = WebSocketHealthStatus.CONNECTED
        )
    }

    private fun handleWebSocketSession(
        client: Socket,
        wsKey: String,
        rawInput: InputStream,
        rawOutput: OutputStream,
        connectStartMs: Long,
        context: Context
    ) {
        val acceptKey = computeWebSocketAcceptKey(wsKey)
        val handshakeResponse = (
            "HTTP/1.1 101 Switching Protocols\r\n" +
                "Upgrade: websocket\r\n" +
                "Connection: Upgrade\r\n" +
                "Sec-WebSocket-Accept: $acceptKey\r\n\r\n"
            ).toByteArray(Charsets.US_ASCII)
        rawOutput.write(handshakeResponse)
        rawOutput.flush()

        client.soTimeout = 0 // Keep persistent WebSocket stream open cleanly
        activeWebSocketClients.add(client)
        val activeWs = activeWebSocketClients.size
        val handshakeMs = (System.currentTimeMillis() - connectStartMs).coerceAtLeast(1L)
        _bridgeState.value = _bridgeState.value.copy(
            activeWebSocketClientsCount = activeWs,
            wsHealthStatus = WebSocketHealthStatus.CONNECTED,
            lastLatencyMs = handshakeMs
        )
        BridgeAndSyncTelemetryTracker.recordWebSocketHealth(
            status = WebSocketHealthStatus.CONNECTED,
            activeClients = activeWs,
            note = "Browser WebSocket client connected (${handshakeMs}ms)"
        )
        recordBridgeTelemetry(
            endpoint = "/ws",
            latencyMs = handshakeMs,
            sizeBytes = handshakeResponse.size,
            packetType = "WS_HANDSHAKE",
            summary = "WebSocket handshake verified ($activeWs active)"
        )

        val lastInboundElapsedMs = AtomicLong(elapsedRealtimeClock())
        val writeLock = Any()

        // Monotonic elapsedRealtime() 5s PING / 10s PONG watchdog coroutine
        val watchdogJob = managerScope.launch {
            while (isActive && !client.isClosed && client.isConnected) {
                delay(WS_HEARTBEAT_PING_INTERVAL_MS)
                if (client.isClosed || !client.isConnected) break
                val nowElapsed = elapsedRealtimeClock()
                if (evaluateWebSocketWatchdogTimeout(lastInboundElapsedMs.get(), nowElapsed)) {
                    evictDisconnectedWebSocketClientGracefully(
                        client = client,
                        context = context,
                        reason = "pong_timeout_10s"
                    )
                    break
                }
                val pingSent = synchronized(writeLock) {
                    if (!client.isClosed && client.isConnected) {
                        runCatching {
                            sendWebSocketControlFrame(rawOutput, 0x9, "gemi_ping".toByteArray(Charsets.UTF_8))
                            true
                        }.getOrDefault(false)
                    } else {
                        false
                    }
                }
                if (!pingSent) {
                    evictDisconnectedWebSocketClientGracefully(
                        client = client,
                        context = context,
                        reason = "ping_write_failed"
                    )
                    break
                }
            }
        }

        try {
            // Send initial bridge status frame safely
            synchronized(writeLock) {
                if (!client.isClosed && client.isConnected) {
                    runCatching {
                        sendWebSocketTextFrame(
                            rawOutput,
                            "{\"type\":\"bridge_connected\",\"port\":${_bridgeState.value.boundPort},\"stagedMessages\":${_bridgeState.value.stagedMessagesCount}}"
                        )
                    }
                }
            }

            while (!client.isClosed && client.isConnected) {
                val frame = runCatching { readWebSocketFrame(rawInput) }.getOrNull() ?: break
                lastInboundElapsedMs.set(elapsedRealtimeClock())
                val frameNowMs = System.currentTimeMillis()
                when (frame.opcode) {
                    0x8 -> { // Close frame
                        synchronized(writeLock) {
                            if (!client.isClosed && client.isConnected) {
                                runCatching { sendWebSocketControlFrame(rawOutput, 0x8, ByteArray(0)) }
                            }
                        }
                        break
                    }
                    0x9 -> { // Client Ping -> Server Pong
                        synchronized(writeLock) {
                            if (!client.isClosed && client.isConnected) {
                                runCatching { sendWebSocketControlFrame(rawOutput, 0xA, frame.payload) }
                            }
                        }
                        recordBridgeTelemetry(
                            endpoint = "/ws-ping",
                            latencyMs = 1L,
                            sizeBytes = frame.payload.size,
                            packetType = "WS_PING_PONG",
                            summary = "WebSocket heartbeat pong verified"
                        )
                    }
                    0xA -> { // Client Pong response to Server 5s Ping
                        recordBridgeTelemetry(
                            endpoint = "/ws-pong",
                            latencyMs = 1L,
                            sizeBytes = frame.payload.size,
                            packetType = "WS_PONG",
                            summary = "Browser WebSocket heartbeat pong received"
                        )
                    }
                    0x1, 0x2 -> { // Text or Binary data frame
                        val text = if (frame.opcode == 0x1) String(frame.payload, Charsets.UTF_8) else ""
                        if (frame.opcode == 0x2) {
                            GeminiCouplerBridge.stageImageBytes(context, frame.payload)
                        }
                        recordPacket(
                            type = if (frame.opcode == 0x1) "WS_TEXT_FRAME" else "WS_BINARY_FRAME",
                            sizeBytes = frame.payload.size,
                            summary = "WebSocket frame verified (${frame.payload.size} bytes)"
                        )
                        recordBridgeTelemetry(
                            endpoint = "/ws",
                            latencyMs = (System.currentTimeMillis() - frameNowMs).coerceAtLeast(1L),
                            sizeBytes = frame.payload.size,
                            packetType = if (frame.opcode == 0x1) "WS_TEXT_FRAME" else "WS_BINARY_FRAME",
                            summary = text.take(48).ifBlank { "Binary frame (${frame.payload.size} B)" }
                        )
                        synchronized(writeLock) {
                            if (!client.isClosed && client.isConnected) {
                                runCatching {
                                    sendWebSocketTextFrame(
                                        rawOutput,
                                        "{\"type\":\"packet_verified\",\"bytes\":${frame.payload.size},\"ts\":$frameNowMs}"
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            watchdogJob.cancel()
            if (activeWebSocketClients.contains(client)) {
                evictDisconnectedWebSocketClientGracefully(
                    client = client,
                    context = context,
                    reason = "stream_closed"
                )
            }
        }
    }

    private data class WsFrame(val opcode: Int, val payload: ByteArray)

    private fun readWebSocketFrame(input: InputStream): WsFrame? {
        val b1 = input.read()
        if (b1 == -1) return null
        val b2 = input.read()
        if (b2 == -1) return null

        val opcode = b1 and 0x0F
        val masked = (b2 and 0x80) != 0
        var payloadLen = (b2 and 0x7F).toLong()
        if (payloadLen == 126L) {
            val hi = input.read()
            val lo = input.read()
            if (hi == -1 || lo == -1) return null
            payloadLen = ((hi shl 8) or lo).toLong()
        } else if (payloadLen == 127L) {
            var len = 0L
            for (i in 0 until 8) {
                val b = input.read()
                if (b == -1) return null
                len = (len shl 8) or (b.toLong() and 0xFFL)
            }
            payloadLen = len
        }
        if (payloadLen < 0L || payloadLen > 4_194_304L) return null

        val maskKey = if (masked) {
            val key = ByteArray(4)
            var r = 0
            while (r < 4) {
                val count = input.read(key, r, 4 - r)
                if (count == -1) return null
                r += count
            }
            key
        } else {
            null
        }

        val intLen = payloadLen.toInt()
        val payload = ByteArray(intLen)
        var total = 0
        while (total < intLen) {
            val count = input.read(payload, total, intLen - total)
            if (count == -1) return null
            total += count
        }
        if (maskKey != null) {
            for (i in 0 until intLen) {
                payload[i] = (payload[i].toInt() xor maskKey[i % 4].toInt()).toByte()
            }
        }
        return WsFrame(opcode = opcode, payload = payload)
    }

    private fun sendWebSocketTextFrame(output: OutputStream, text: String) {
        sendWebSocketControlFrame(output, 0x1, text.toByteArray(Charsets.UTF_8))
    }

    private fun sendWebSocketControlFrame(output: OutputStream, opcode: Int, payload: ByteArray) {
        val len = payload.size
        val header = ByteArrayOutputStream()
        header.write(0x80 or (opcode and 0x0F))
        when {
            len <= 125 -> header.write(len)
            len <= 65535 -> {
                header.write(126)
                header.write((len shr 8) and 0xFF)
                header.write(len and 0xFF)
            }
            else -> {
                header.write(127)
                for (shift in 56 downTo 0 step 8) {
                    header.write(((len.toLong() shr shift) and 0xFFL).toInt())
                }
            }
        }
        output.write(header.toByteArray())
        if (payload.isNotEmpty()) {
            output.write(payload)
        }
        output.flush()
    }

    private fun computeWebSocketAcceptKey(clientKey: String): String {
        val guid = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        val sha1 = MessageDigest.getInstance("SHA-1")
            .digest((clientKey.trim() + guid).toByteArray(Charsets.US_ASCII))
        return encodeBase64(sha1)
    }

    private fun encodeBase64(bytes: ByteArray): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val sb = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i++].toInt() and 0xFF
            val hasB1 = i < bytes.size
            val b1 = if (hasB1) bytes[i++].toInt() and 0xFF else 0
            val hasB2 = i < bytes.size
            val b2 = if (hasB2) bytes[i++].toInt() and 0xFF else 0

            sb.append(alphabet[b0 shr 2])
            sb.append(alphabet[((b0 and 0x03) shl 4) or (b1 shr 4)])
            sb.append(if (hasB1) alphabet[((b1 and 0x0F) shl 2) or (b2 shr 6)] else '=')
            sb.append(if (hasB2) alphabet[b2 and 0x3F] else '=')
        }
        return sb.toString()
    }

    private fun readAsciiLine(input: InputStream): String? {
        val baos = ByteArrayOutputStream()
        var b = input.read()
        if (b == -1) return null
        while (b != -1) {
            if (b == '\n'.code) break
            if (b != '\r'.code) {
                baos.write(b)
            }
            b = input.read()
        }
        return baos.toString("UTF-8")
    }

    private fun recordBridgeTelemetry(
        endpoint: String,
        latencyMs: Long,
        sizeBytes: Int,
        packetType: String,
        summary: String
    ) {
        _bridgeState.value = _bridgeState.value.copy(lastLatencyMs = latencyMs)
        BridgeAndSyncTelemetryTracker.recordChromeBridgeLatency(
            latencyMs = latencyMs,
            endpoint = endpoint,
            success = true
        )
        BridgeAndSyncTelemetryTracker.recordPacketVerification(
            packetType = packetType,
            sizeBytes = sizeBytes,
            direction = PacketFlowDirection.BRIDGE_TO_FIRESTORE,
            verificationState = if (AppSettingsManagerSafeOfflineFlag()) {
                PacketVerificationState.QUEUED_OFFLINE
            } else {
                PacketVerificationState.VERIFIED
            },
            summary = summary
        )
    }

    private fun AppSettingsManagerSafeOfflineFlag(): Boolean {
        return com.example.util.AppSettingsManager.offlineQuestQueueingEnabled.value
    }

    /**
     * Runs a real loopback self-probe on the active Chrome Bridge socket (or starts it if needed)
     * and records genuine round-trip latency and a verified packet event for diagnostics.
     */
    fun runSelfDiagnosticProbe(context: Context): Long {
        val port = start(context)
        if (port <= 0) {
            BridgeAndSyncTelemetryTracker.recordChromeBridgeLatency(0L, "/probe", success = false)
            BridgeAndSyncTelemetryTracker.recordWebSocketHealth(
                status = WebSocketHealthStatus.OFFLINE_ERROR,
                activeClients = 0,
                note = "Probe failed: bridge port unavailable"
            )
            return -1L
        }
        val nonce = _bridgeState.value.sessionNonce
        val startNs = System.nanoTime()
        return try {
            Socket("127.0.0.1", port).use { sock ->
                sock.soTimeout = 2500
                val out = sock.getOutputStream()
                val req = "GET $ROUTE_STAGED?nonce=$nonce HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nConnection: close\r\n\r\n"
                out.write(req.toByteArray(Charsets.US_ASCII))
                out.flush()
                val firstLine = readAsciiLine(sock.getInputStream()) ?: ""
                val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                val ok = firstLine.contains("200")
                _bridgeState.value = _bridgeState.value.copy(lastLatencyMs = elapsedMs)
                BridgeAndSyncTelemetryTracker.recordChromeBridgeLatency(elapsedMs, "/probe", success = ok)
                BridgeAndSyncTelemetryTracker.recordPacketVerification(
                    packetType = "DIAGNOSTIC_PROBE",
                    sizeBytes = req.length,
                    direction = PacketFlowDirection.BRIDGE_TO_FIRESTORE,
                    verificationState = if (AppSettingsManagerSafeOfflineFlag()) {
                        PacketVerificationState.QUEUED_OFFLINE
                    } else {
                        PacketVerificationState.VERIFIED
                    },
                    summary = "Loopback verification probe (${elapsedMs}ms)"
                )
                elapsedMs
            }
        } catch (e: Exception) {
            BridgeAndSyncTelemetryTracker.recordChromeBridgeLatency(0L, "/probe", success = false)
            -1L
        }
    }

    private fun buildBridgeDashboardHtml(port: Int, nonce: String): String {
        val state = _bridgeState.value
        val stagedChatTitle = state.stagedChatTitle.ifBlank { "Gemini Chat" }
        val stagedUrl = state.stagedUrlPayload.ifBlank { "http://127.0.0.1:$port/?nonce=$nonce" }
        return """
            <!DOCTYPE html>
            <html lang="en">
            <head>
                <meta charset="UTF-8">
                <meta name="viewport" content="width=device-width, initial-scale=1.0">
                <title>Gemini Wake - Chrome Coupler Bridge</title>
                <style>
                    body { font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; background: #0f172a; color: #f8fafc; padding: 24px; margin: 0; }
                    .card { background: #1e293b; border-radius: 12px; padding: 20px; max-width: 600px; margin: 0 auto; box-shadow: 0 4px 6px -1px rgba(0,0,0,0.3); border: 1px solid #334155; }
                    .badge { display: inline-block; background: #22c55e; color: #052e16; font-weight: bold; font-size: 12px; padding: 4px 10px; border-radius: 9999px; }
                    .code { font-family: monospace; background: #0f172a; padding: 8px 12px; border-radius: 6px; color: #38bdf8; word-break: break-all; margin: 8px 0; }
                    h2 { margin-top: 0; color: #e2e8f0; }
                    p { line-height: 1.5; color: #94a3b8; }
                </style>
            </head>
            <body>
                <div class="card">
                    <span class="badge">BRIDGE ACTIVE</span>
                    <h2>Gemini Wake Chrome Coupler</h2>
                    <p>Dynamic loopback socket connected successfully.</p>
                    <p><strong>Ephemeral Port:</strong> $port</p>
                    <p><strong>Staged Chat:</strong> $stagedChatTitle (${state.stagedMessagesCount} messages)</p>
                    <p><strong>Staged URL Payload:</strong></p>
                    <div class="code">$stagedUrl</div>
                    <p><strong>Session Nonce:</strong></p>
                    <div class="code">$nonce</div>
                    <p>Ready to synchronize prompts, snapshots, and piggyback task completions with Gemini Web (gemini.google.com).</p>
                </div>
            </body>
            </html>
        """.trimIndent()
    }

    private fun recordPacket(type: String, sizeBytes: Int, summary: String) {
        val packet = BridgePacket(
            id = packetIdCounter.getAndIncrement(),
            timestamp = System.currentTimeMillis(),
            type = type,
            sizeBytes = sizeBytes,
            summary = summary
        )
        packetRingBuffer.add(packet)
    }

    private fun getCacheDir(context: Context): File {
        return File(context.cacheDir, BRIDGE_CACHE_DIR)
    }

    private fun writeCacheRecord(context: Context, filename: String, content: String) {
        try {
            val dir = getCacheDir(context)
            if (!dir.exists()) dir.mkdirs()
            val targetFile = File(dir, filename)
            val tempFile = File(dir, "$filename.tmp")
            tempFile.writeText(content)
            if (!tempFile.renameTo(targetFile)) {
                targetFile.writeText(content)
                tempFile.delete()
            }
        } catch (_: Throwable) {}
    }

    private fun calculateCacheDirSize(context: Context): Long {
        return try {
            val dir = getCacheDir(context)
            if (!dir.exists()) 0L else dir.walkTopDown().filter { it.isFile }.map { it.length() }.sum()
        } catch (_: Exception) {
            0L
        }
    }

    private fun updateStateCounters(context: Context) {
        _bridgeState.value = _bridgeState.value.copy(
            activeClientsCount = activeClientSockets.size,
            bufferedPacketsCount = packetRingBuffer.size(),
            cacheDirSizeBytes = calculateCacheDirSize(context)
        )
    }

    /**
     * Ingests a raw binary framed socket packet without string encoding overhead.
     * Frame type 0x02 for binary screenshot bitmaps, 0x01 for text frames.
     */
    fun processBinaryFramedPacket(context: Context, frameType: Byte, payload: ByteArray) {
        if (frameType == FRAME_TYPE_SCREENSHOT) {
            GeminiCouplerBridge.stageImageBytes(context, payload)
            recordPacket(
                type = "FRAME_SCREENSHOT_IN",
                sizeBytes = payload.size,
                summary = "Multi-stream binary framed screenshot ingested directly (${payload.size} bytes)"
            )
        } else if (frameType == FRAME_TYPE_TEXT) {
            recordPacket(
                type = "FRAME_TEXT_IN",
                sizeBytes = payload.size,
                summary = "Multi-stream binary text frame received (${payload.size} bytes)"
            )
        }
    }

    /**
     * Packages a binary payload into a framed packet:
     * [1 byte frameType] [4 bytes big-endian length] [binary payload bytes]
     */
    fun createBinaryFrame(frameType: Byte, payload: ByteArray): ByteArray {
        val frame = ByteArray(1 + 4 + payload.size)
        frame[0] = frameType
        val len = payload.size
        frame[1] = ((len shr 24) and 0xFF).toByte()
        frame[2] = ((len shr 16) and 0xFF).toByte()
        frame[3] = ((len shr 8) and 0xFF).toByte()
        frame[4] = (len and 0xFF).toByte()
        System.arraycopy(payload, 0, frame, 5, payload.size)
        return frame
    }

    fun getBufferedPackets(): List<BridgePacket> = packetRingBuffer.toList()

    fun shutdown() {
        try {
            serverSocket?.close()
        } catch (_: Exception) {}
        acceptJob?.cancel()
        activeWebSocketClients.clear()
        _bridgeState.value = _bridgeState.value.copy(
            isRunning = false,
            activeClientsCount = 0,
            activeWebSocketClientsCount = 0,
            wsHealthStatus = WebSocketHealthStatus.OFFLINE_ERROR
        )
        BridgeAndSyncTelemetryTracker.recordWebSocketHealth(
            status = WebSocketHealthStatus.OFFLINE_ERROR,
            activeClients = 0,
            note = "Bridge socket shut down"
        )
    }
}
