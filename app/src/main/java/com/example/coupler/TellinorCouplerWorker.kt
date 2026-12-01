package com.example.coupler

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.example.data.db.AppDatabase
import com.example.nexus.data.ChatThreadMessageEntity
import com.example.util.rethrowIfCancellation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class TellinorCouplerWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        private const val TAG = "TellinorCouplerWorker"
        private const val NOTIFICATION_ID = 8849
        private const val CHANNEL_ID = "autonomous_bridge_service_channel"
        private const val WS_URL = "ws://127.0.0.1:8765"
    }

    private val isRunning = AtomicBoolean(true)
    private val client = OkHttpClient.Builder()
        .pingInterval(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    override suspend fun doWork(): Result {
        setForeground(createForegroundInfo())

        var reconnectDelayMs = 5000L
        while (isRunning.get() && !isStopped) {
            val connected = connectWebSocket()
            if (!connected) {
                Log.w(TAG, "WebSocket connection failed. Reconnecting in ${reconnectDelayMs}ms...")
                delay(reconnectDelayMs)
                reconnectDelayMs = (reconnectDelayMs * 2).coerceAtMost(60000L)
            } else {
                reconnectDelayMs = 5000L
            }
        }
        return Result.success()
    }

    private suspend fun connectWebSocket(): Boolean = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(WS_URL).build()
        val connectedSignal = AtomicBoolean(false)

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.i(TAG, "Connected to Tellinor v1.8 local loopback at $WS_URL")
                connectedSignal.set(true)
                val handshake = ProjectCouplerCodec.createHandshakeFrame()
                webSocket.send(handshake)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleInboundMessage(webSocket, text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.e(TAG, "WebSocket failure: ${t.message}", t)
                connectedSignal.set(false)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Log.i(TAG, "WebSocket closed: $code / $reason")
                connectedSignal.set(false)
            }
        }

        val ws = client.newWebSocket(request, listener)
        try {
            while (isRunning.get() && !isStopped && connectedSignal.get()) {
                delay(1000L)
            }
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Log.e(TAG, "Error in WebSocket session loop: ${e.message}", e)
        } finally {
            ws.close(1000, "Worker stopping")
        }
        return@withContext connectedSignal.get()
    }

    private fun handleInboundMessage(webSocket: WebSocket, rawMessage: String) {
        val frame = ProjectCouplerCodec.parseInboundFrame(rawMessage) ?: return
        if (!ProjectCouplerCodec.canProcessNewTurn()) {
            Log.w(TAG, "Settle guard or turn cooldown active. Dropping frame.")
            return
        }

        try {
            val db = AppDatabase.getDatabase(applicationContext, CoroutineScope(Dispatchers.IO))
            val messageEntity = ChatThreadMessageEntity(
                messageId = "coupler_${System.currentTimeMillis()}",
                threadId = "tellinor_bridge",
                channel = "#audio-bridge-feed",
                role = "inbound",
                content = frame.payloadJson,
                syncStatus = "PENDING",
                timestampMs = System.currentTimeMillis()
            )
            CoroutineScope(Dispatchers.IO).launch {
                db.nexusWorkspaceDao().upsertThreadMessage(messageEntity)
            }

            val responseText = "Processed telemetry event (hops: ${frame.hopCount})"
            val responseFrame = ProjectCouplerCodec.createGemiResponseFrame(responseText)
            webSocket.send(responseFrame)
        } catch (e: Exception) {
            Log.e(TAG, "Error processing inbound coupler message: ${e.message}", e)
        }
    }

    private fun createForegroundInfo(): ForegroundInfo {
        val notificationManager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Autonomous Bridge Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "AMOLED Obsidian status notification for Tellinor bridge worker"
            }
            notificationManager.createNotificationChannel(channel)
        }

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setContentTitle("Autonomous Bridge Active")
            .setContentText("Connected to Tellinor local loopback (v1.8)")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIFICATION_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
            )
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return createForegroundInfo()
    }
}
