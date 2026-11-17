package com.example.voxbridge.bridge

import com.example.bridge.LocalSyncRelayServer
import com.example.bridge.RelayServerState
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64

data class VoxIncomingWsFrame(
    val streamType: String,
    val channelId: String,
    val text: String,
    val speak: Boolean,
    val chatId: Long
)

/**
 * Shared process-wide bridge coordinator unifying [LocalSyncRelayServer] and
 * [VoxWebSocketBridgeService] on port `8765` without `EADDRINUSE` port collisions.
 */
object VoxBridgeRelayBus {
    private val _isForegroundServiceRunning = MutableStateFlow(false)
    val isForegroundServiceRunning: StateFlow<Boolean> = _isForegroundServiceRunning.asStateFlow()

    private val _lanModeEnabled = MutableStateFlow(false)
    val lanModeEnabled: StateFlow<Boolean> = _lanModeEnabled.asStateFlow()

    private val _relaySnapshot = MutableStateFlow(RelayServerState())
    val relaySnapshot: StateFlow<RelayServerState> = _relaySnapshot.asStateFlow()

    private val _incomingChannelFrames = MutableSharedFlow<VoxIncomingWsFrame>(extraBufferCapacity = 32)
    val incomingChannelFrames: SharedFlow<VoxIncomingWsFrame> = _incomingChannelFrames.asSharedFlow()

    @Volatile
    var attachedServer: LocalSyncRelayServer? = null
        private set

    @Volatile
    var activeLocaleTag: String = "en-US"

    fun attachServer(server: LocalSyncRelayServer) {
        attachedServer = server
        _relaySnapshot.value = server.serverState.value
    }

    fun updateSnapshot(state: RelayServerState) {
        _relaySnapshot.value = state
        _lanModeEnabled.value = state.bindHost == VoxWebSocketProtocol.LAN_HOST
    }

    fun markForegroundServiceRunning(running: Boolean) {
        _isForegroundServiceRunning.value = running
    }

    fun setLanMode(enabled: Boolean) {
        _lanModeEnabled.value = enabled
        attachedServer?.setLanModeEnabled(enabled)
    }

    fun rotatePairingToken(): String {
        return attachedServer?.regenerateSessionToken() ?: ""
    }

    fun broadcastChannelChunk(channelId: String, languageTag: String, text: String, encrypted: Boolean) {
        activeLocaleTag = languageTag
        val frameJson = JSONObject().apply {
            put("type", "channel_chunk")
            put("streamType", "channel")
            put("channelId", channelId)
            put("languageTag", languageTag)
            put("text", text)
            put("encrypted", encrypted)
            put("timestamp", System.currentTimeMillis())
        }.toString()
        attachedServer?.broadcastWebSocketJson(frameJson)
    }

    fun broadcastLocaleSync(channelId: String, languageTag: String, pitch: Float, rate: Float) {
        activeLocaleTag = languageTag
        val frameJson = JSONObject().apply {
            put("type", "locale_sync")
            put("channelId", channelId)
            put("languageTag", languageTag)
            put("pitch", pitch.toDouble())
            put("speechRate", rate.toDouble())
            put("timestamp", System.currentTimeMillis())
        }.toString()
        attachedServer?.broadcastWebSocketJson(frameJson)
    }

    fun emitIncomingChannelFrame(frame: VoxIncomingWsFrame) {
        _incomingChannelFrames.tryEmit(frame)
    }

    fun resolveDeviceLanIp(): String {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (nif in interfaces) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in nif.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress ?: "0.0.0.0"
                    }
                }
            }
            "127.0.0.1"
        } catch (_: Exception) {
            "127.0.0.1"
        }
    }
}

/**
 * RFC-6455 WebSocket handshake, masked frame codec, constant-time token verification,
 * and self-contained dark-mode VoxBridge Studio WebSocket HTML console.
 */
object VoxWebSocketProtocol {
    const val LOOPBACK_HOST = "127.0.0.1"
    const val LAN_HOST = "0.0.0.0"
    private const val WS_MAGIC_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

    /**
     * Constant-time token comparison (`MessageDigest.isEqual`) preventing timing side-channels
     * when opt-in LAN (`0.0.0.0:8765`) pairing tokens are verified.
     */
    fun constantTimeTokenEquals(provided: String?, expected: String?): Boolean {
        if (provided.isNullOrEmpty() || expected.isNullOrEmpty()) return false
        val a = provided.toByteArray(StandardCharsets.UTF_8)
        val b = expected.toByteArray(StandardCharsets.UTF_8)
        return MessageDigest.isEqual(a, b)
    }

    fun computeWebSocketAcceptKey(secWebSocketKey: String): String {
        val concat = secWebSocketKey.trim() + WS_MAGIC_GUID
        val sha1 = MessageDigest.getInstance("SHA-1").digest(concat.toByteArray(StandardCharsets.US_ASCII))
        return Base64.getEncoder().encodeToString(sha1)
    }

    fun writeHandshakeResponse(out: OutputStream, secWebSocketKey: String) {
        val accept = computeWebSocketAcceptKey(secWebSocketKey)
        val headers = "HTTP/1.1 101 Switching Protocols\r\n" +
            "Upgrade: websocket\r\n" +
            "Connection: Upgrade\r\n" +
            "Sec-WebSocket-Accept: $accept\r\n\r\n"
        synchronized(out) {
            out.write(headers.toByteArray(StandardCharsets.UTF_8))
            out.flush()
        }
    }

    fun writeTextFrame(out: OutputStream, text: String) {
        writeFrame(out, opcode = 0x1, payload = text.toByteArray(StandardCharsets.UTF_8))
    }

    fun writePongFrame(out: OutputStream, payload: ByteArray) {
        writeFrame(out, opcode = 0xA, payload = payload)
    }

    private fun writeFrame(out: OutputStream, opcode: Int, payload: ByteArray) {
        val len = payload.size
        synchronized(out) {
            out.write(0x80 or (opcode and 0x0F))
            when {
                len <= 125 -> out.write(len)
                len <= 65_535 -> {
                    out.write(126)
                    out.write((len shr 8) and 0xFF)
                    out.write(len and 0xFF)
                }
                else -> {
                    out.write(127)
                    val longLen = len.toLong()
                    for (shift in 56 downTo 0 step 8) {
                        out.write(((longLen ushr shift) and 0xFFL).toInt())
                    }
                }
            }
            out.write(payload)
            out.flush()
        }
    }

    sealed interface DecodedWsPacket {
        data class Text(val value: String) : DecodedWsPacket
        data class Ping(val data: ByteArray) : DecodedWsPacket
        object Close : DecodedWsPacket
        object Ignore : DecodedWsPacket
    }

    fun readClientFrame(input: InputStream): DecodedWsPacket? {
        val b0 = input.read()
        if (b0 == -1) return null
        val b1 = input.read()
        if (b1 == -1) return null

        val opcode = b0 and 0x0F
        val isMasked = (b1 and 0x80) != 0
        var payloadLen = (b1 and 0x7F).toLong()

        if (payloadLen == 126L) {
            val hi = input.read()
            val lo = input.read()
            if (hi == -1 || lo == -1) return null
            payloadLen = (((hi and 0xFF) shl 8) or (lo and 0xFF)).toLong()
        } else if (payloadLen == 127L) {
            var v = 0L
            repeat(8) {
                val r = input.read()
                if (r == -1) return null
                v = (v shl 8) or (r.toLong() and 0xFFL)
            }
            payloadLen = v
        }

        if (payloadLen < 0L || payloadLen > 524_288L) {
            return DecodedWsPacket.Close
        }

        val maskKey = if (isMasked) {
            ByteArray(4).also { readFully(input, it) }
        } else {
            null
        }
        val payload = ByteArray(payloadLen.toInt())
        readFully(input, payload)
        if (maskKey != null) {
            for (i in payload.indices) {
                payload[i] = (payload[i].toInt() xor maskKey[i % 4].toInt()).toByte()
            }
        }

        return when (opcode) {
            0x8 -> DecodedWsPacket.Close
            0x9 -> DecodedWsPacket.Ping(payload)
            0x1 -> DecodedWsPacket.Text(String(payload, StandardCharsets.UTF_8))
            else -> DecodedWsPacket.Ignore
        }
    }

    private fun readFully(input: InputStream, dst: ByteArray) {
        var offset = 0
        while (offset < dst.size) {
            val read = input.read(dst, offset, dst.size - offset)
            if (read == -1) throw EOFException("Unexpected EOF in WebSocket frame")
            offset += read
        }
    }

    fun buildConsoleHtml(bindHost: String, port: Int, sessionToken: String, embedToken: Boolean): String {
        val tokenJs = if (embedToken) sessionToken else ""
        return """
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1"/>
<title>Gemi • VoxBridge WebSocket Console</title>
<style>
  body { margin:0; font-family:system-ui,-apple-system,sans-serif; background:#090D16; color:#E2E8F0; }
  header { padding:14px 18px; background:#111827; border-bottom:1px solid #1E293B; display:flex; justify-content:space-between; align-items:center; }
  .pill { padding:4px 10px; border-radius:999px; font-size:12px; font-weight:700; background:#064E3B; color:#34D399; }
  main { max-width:920px; margin:0 auto; padding:16px; }
  #feed { height:62vh; overflow-y:auto; background:#0F172A; border:1px solid #1E293B; border-radius:12px; padding:12px; display:flex; flex-direction:column; gap:8px; }
  .msg { padding:8px 12px; border-radius:10px; background:#1E293B; font-size:14px; line-height:1.45; }
  .msg.gemini { border-left:3px solid #38BDF8; }
  .msg.channel { border-left:3px solid #A855F7; }
  .bar { margin-top:12px; display:flex; gap:8px; }
  input, select, button { border-radius:10px; border:1px solid #334155; background:#0F172A; color:#F8FAFC; padding:10px 12px; font-size:14px; }
  input { flex:1; }
  button { background:#0284C7; border:none; font-weight:700; cursor:pointer; }
</style>
</head>
<body>
<header>
  <div><strong>Gemi • VoxBridge Studio Bridge</strong> <small style="color:#94A3B8">($bindHost:$port)</small></div>
  <span id="status" class="pill">Connecting…</span>
</header>
<main>
  <div id="feed"></div>
  <div class="bar">
    <select id="streamType">
      <option value="hybrid-chat">#hybrid-chat</option>
      <option value="channel">Live Voice Channel</option>
    </select>
    <input id="composer" placeholder="Send message or neural TTS prompt…"/>
    <button onclick="sendTurn()">Send</button>
  </div>
</main>
<script>
  const urlParams = new URLSearchParams(window.location.search);
  const tok = urlParams.get('token') || '$tokenJs';
  const wsProto = location.protocol === 'https:' ? 'wss:' : 'ws:';
  const ws = new WebSocket(wsProto + '//' + location.host + '/ws?token=' + encodeURIComponent(tok));
  const feed = document.getElementById('feed');
  const statusEl = document.getElementById('status');
  function addRow(label, body, cls) {
    const d = document.createElement('div');
    d.className = 'msg ' + (cls || '');
    d.textContent = '[' + label + '] ' + body;
    feed.appendChild(d);
    feed.scrollTop = feed.scrollHeight;
  }
  ws.onopen = () => { statusEl.textContent = 'RFC-6455 Connected'; };
  ws.onclose = () => { statusEl.textContent = 'Disconnected'; statusEl.style.background='#7F1D1D'; statusEl.style.color='#FCA5A5'; };
  ws.onmessage = (ev) => {
    try {
      const p = JSON.parse(ev.data);
      if (p.type === 'history_sync' && Array.isArray(p.messages)) {
        p.messages.forEach(m => addRow(m.sender, m.content, m.sender));
      } else if (p.type === 'hybrid_chat_message') {
        addRow(p.sender || 'chat', p.content || '', p.sender);
      } else if (p.type === 'channel_chunk') {
        addRow(p.channelId + ' • ' + p.languageTag, p.text, 'channel');
      } else if (p.type === 'locale_sync') {
        addRow('locale', p.channelId + ' -> ' + p.languageTag, 'channel');
      }
    } catch (_) {}
  };
  function sendTurn() {
    const input = document.getElementById('composer');
    const streamType = document.getElementById('streamType').value;
    if (!input.value.trim()) return;
    ws.send(JSON.stringify({ streamType, channelId: 'chan_primary', text: input.value.trim(), speak: streamType === 'channel' }));
    input.value = '';
  }
</script>
</body>
</html>
        """.trimIndent()
    }
}
