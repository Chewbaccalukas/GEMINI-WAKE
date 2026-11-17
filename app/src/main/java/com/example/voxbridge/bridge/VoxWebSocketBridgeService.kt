package com.example.voxbridge.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.bridge.LocalSyncRelayServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * Compliant Android 14+ (`API 34+`) `remoteMessaging` Foreground Service keeping the unified
 * HTTP + RFC-6455 WebSocket server alive on port `8765` (`127.0.0.1` loopback by default, or
 * opt-in tokenized LAN `0.0.0.0:8765`) for Samsung DeX, Multi-Window, and desktop companion browsers.
 */
class VoxWebSocketBridgeService : Service() {

    companion object {
        const val ACTION_START_BRIDGE = "com.example.voxbridge.action.START_BRIDGE"
        const val ACTION_STOP_BRIDGE = "com.example.voxbridge.action.STOP_BRIDGE"
        const val EXTRA_LAN_MODE = "extra_lan_mode"
        private const val CHANNEL_ID = "voxbridge_websocket_relay_channel"
        private const val NOTIFICATION_ID = 8765

        fun startBridgeService(context: Context, lanMode: Boolean = false) {
            val intent = Intent(context, VoxWebSocketBridgeService::class.java).apply {
                action = ACTION_START_BRIDGE
                putExtra(EXTRA_LAN_MODE, lanMode)
            }
            runCatching {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            }
        }

        fun stopBridgeService(context: Context) {
            val intent = Intent(context, VoxWebSocketBridgeService::class.java).apply {
                action = ACTION_STOP_BRIDGE
            }
            runCatching {
                context.applicationContext.stopService(intent)
            }
            VoxBridgeRelayBus.markForegroundServiceRunning(false)
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var standaloneServer: LocalSyncRelayServer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_BRIDGE) {
            VoxBridgeRelayBus.markForegroundServiceRunning(false)
            standaloneServer?.stop()
            standaloneServer = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val wantLan = intent?.getBooleanExtra(EXTRA_LAN_MODE, VoxBridgeRelayBus.lanModeEnabled.value)
            ?: VoxBridgeRelayBus.lanModeEnabled.value

        ensureNotificationChannel()
        val notification = buildBridgeNotification(wantLan)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: Exception) {
            // Graceful guard on restricted background starts
        }

        val existing = VoxBridgeRelayBus.attachedServer
        if (existing != null) {
            if (!existing.serverState.value.isRunning) {
                existing.start(LocalSyncRelayServer.DEFAULT_PORT)
            }
            existing.setLanModeEnabled(wantLan)
        } else {
            val fallback = standaloneServer ?: LocalSyncRelayServer(serviceScope) { }.also {
                standaloneServer = it
                VoxBridgeRelayBus.attachServer(it)
            }
            if (!fallback.serverState.value.isRunning) {
                fallback.start(LocalSyncRelayServer.DEFAULT_PORT)
            }
            fallback.setLanModeEnabled(wantLan)
        }

        VoxBridgeRelayBus.markForegroundServiceRunning(true)
        return START_STICKY
    }

    override fun onDestroy() {
        VoxBridgeRelayBus.markForegroundServiceRunning(false)
        standaloneServer?.stop()
        standaloneServer = null
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val chan = NotificationChannel(
                CHANNEL_ID,
                "VoxBridge WebSocket Relay",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Active local/LAN RFC-6455 WebSocket bridge for Gemi VoxBridge Studio"
            }
            nm.createNotificationChannel(chan)
        }
    }

    private fun buildBridgeNotification(lanMode: Boolean): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, VoxWebSocketBridgeService::class.java).apply {
            action = ACTION_STOP_BRIDGE
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val hostLabel = if (lanMode) {
            "${VoxBridgeRelayBus.resolveDeviceLanIp()}:8765 (Tokenized LAN)"
        } else {
            "127.0.0.1:8765 (Loopback Only)"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Gemi • VoxBridge WebSocket Active")
            .setContentText("Listening on $hostLabel")
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop Bridge", stopPending)
            .build()
    }
}
