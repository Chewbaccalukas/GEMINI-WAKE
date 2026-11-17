package com.example.util

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.heartbeat.HeartbeatAlarmReceiver

/**
 * Dispatches system notifications for incoming Gemini model replies in the active conversation
 * when the setting is enabled and the app is in the background or the device screen is off.
 */
object ReplyNotificationHelper {

    const val CHANNEL_ID = "gemini_active_reply_channel"
    private const val CHANNEL_NAME = "Active Conversation Replies"
    private const val BASE_NOTIFICATION_ID = 41000

    /**
     * Checks whether a notification should be posted based on user setting, app foreground state,
     * and screen interactivity.
     */
    fun shouldNotifyForActiveReply(
        notifySettingEnabled: Boolean,
        isAppInForeground: Boolean,
        isScreenInteractive: Boolean
    ): Boolean {
        if (!notifySettingEnabled) return false
        return !isAppInForeground || !isScreenInteractive
    }

    fun isScreenInteractive(context: Context): Boolean {
        return try {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            powerManager?.isInteractive ?: true
        } catch (_: Exception) {
            true
        }
    }

    fun notifyModelReplyIfBackgroundedOrScreenOff(
        context: Context,
        notifySettingEnabled: Boolean,
        isAppInForeground: Boolean,
        chatId: Long,
        chatTitle: String,
        replyText: String
    ): Boolean {
        val interactive = isScreenInteractive(context)
        if (!shouldNotifyForActiveReply(notifySettingEnabled, isAppInForeground, interactive)) {
            return false
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }

        ensureNotificationChannel(context)

        val launchIntent = Intent(context, MainActivity::class.java).apply {
            com.example.voice.WakeWordRoutingEngine.applyGlobalChatRoutingFlags(this)
            putExtra(HeartbeatAlarmReceiver.EXTRA_TARGET_CHAT_ID, chatId)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            (BASE_NOTIFICATION_ID + (chatId % 1000).toInt()),
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val preview = replyText.trim().let {
            if (it.length > 180) it.take(180) + "…" else it
        }

        val deliveryMode = AppSettingsManager.getNotificationDeliveryMode(context)
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Gemini replied in $chatTitle")
            .setContentText(preview)
            .setStyle(NotificationCompat.BigTextStyle().bigText(preview))
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)

        when (deliveryMode) {
            NotificationDeliveryMode.AUDIBLE -> {
                builder.setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setDefaults(NotificationCompat.DEFAULT_ALL)
                    .setSilent(false)
            }
            NotificationDeliveryMode.VIBRATION -> {
                builder.setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setSound(null)
                    .setVibrate(longArrayOf(0L, 180L, 90L, 180L))
                    .setSilent(false)
            }
            NotificationDeliveryMode.SILENT -> {
                builder.setPriority(NotificationCompat.PRIORITY_LOW)
                    .setSound(null)
                    .setVibrate(longArrayOf(0L))
                    .setSilent(true)
            }
        }

        val notification = builder.build()

        return try {
            NotificationManagerCompat.from(context)
                .notify(BASE_NOTIFICATION_ID + (chatId % 1000).toInt(), notification)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun ensureNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Notifications when Gemini replies in the active conversation while backgrounded or screen is off"
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    const val PLAYBACK_CHANNEL_ID = "gemini_playback_channel"
    const val PLAYBACK_NOTIFICATION_ID = 43000
    const val ACTION_TOGGLE_AUDIO_PLAYBACK = "com.example.action.TOGGLE_AUDIO_PLAYBACK"

    fun updatePlaybackNotification(
        context: Context,
        isPlaying: Boolean,
        trackTitle: String,
        trackArtist: String
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            if (manager != null && manager.getNotificationChannel(PLAYBACK_CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    PLAYBACK_CHANNEL_ID,
                    "Audio Playback Controls",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Media playback notification with background controls"
                    setShowBadge(false)
                }
                manager.createNotificationChannel(channel)
            }
        }

        val toggleIntent = Intent(ACTION_TOGGLE_AUDIO_PLAYBACK).apply {
            setPackage(context.packageName)
        }
        val togglePendingIntent = PendingIntent.getBroadcast(
            context,
            201,
            toggleIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            context,
            202,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, PLAYBACK_CHANNEL_ID)
            .setSmallIcon(com.example.R.drawable.ic_notification_wake_standby)
            .setContentTitle(trackTitle.ifBlank { "Gemini Audio Player" })
            .setContentText(trackArtist.ifBlank { "Gemini Assistant" })
            .setSubText(if (isPlaying) "Playing" else "Paused")
            .setContentIntent(openPendingIntent)
            .addAction(
                if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (isPlaying) "Pause" else "Play",
                togglePendingIntent
            )
            .setOngoing(isPlaying)
            .setAutoCancel(!isPlaying)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(PLAYBACK_NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
        }
    }

    fun dismissPlaybackNotification(context: Context) {
        try {
            NotificationManagerCompat.from(context).cancel(PLAYBACK_NOTIFICATION_ID)
        } catch (_: SecurityException) {
        }
    }

    const val DICTATION_SILENCE_CHANNEL_ID = "gemini_dictation_silence_channel"
    private const val DICTATION_SILENCE_CHANNEL_NAME = "Dictation Silence Prompts"
    const val DICTATION_SILENCE_NOTIFICATION_ID = 44000

    private fun ensureDictationSilenceChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
            if (manager.getNotificationChannel(DICTATION_SILENCE_CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    DICTATION_SILENCE_CHANNEL_ID,
                    DICTATION_SILENCE_CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Subtle prompt when active dictation detects prolonged silence while keeping the microphone open"
                    setShowBadge(false)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    /**
     * Posts a subtle, auto-cancelling system notification when active dictation exceeds the
     * configured silence threshold while keeping the microphone open.
     */
    fun notifyDictationSilencePrompt(
        context: Context,
        thresholdSec: Int,
        chatId: Long? = null,
        chatTitle: String? = null,
        hasDraftText: Boolean = false
    ): Boolean {
        if (thresholdSec <= 0) return false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }

        ensureDictationSilenceChannel(context)

        val openIntent = Intent(context, MainActivity::class.java).apply {
            com.example.voice.WakeWordRoutingEngine.applyGlobalChatRoutingFlags(this)
            if (chatId != null && chatId > 0L) {
                putExtra(HeartbeatAlarmReceiver.EXTRA_TARGET_CHAT_ID, chatId)
            }
        }
        val openPendingIntent = PendingIntent.getActivity(
            context,
            DICTATION_SILENCE_NOTIFICATION_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val baseTitle = context.getString(com.example.R.string.dictation_silence_notif_title)
        val resolvedTitle = if (!chatTitle.isNullOrBlank()) {
            "$baseTitle • $chatTitle"
        } else {
            baseTitle
        }
        val bodyText = if (hasDraftText) {
            context.getString(com.example.R.string.dictation_silence_notif_body_draft, thresholdSec)
        } else {
            context.getString(com.example.R.string.dictation_silence_notif_body_empty, thresholdSec)
        }

        val deliveryMode = AppSettingsManager.getNotificationDeliveryMode(context)
        val builder = NotificationCompat.Builder(context, DICTATION_SILENCE_CHANNEL_ID)
            .setSmallIcon(com.example.R.drawable.ic_notification_wake_standby)
            .setContentTitle(resolvedTitle)
            .setContentText(bodyText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bodyText))
            .setContentIntent(openPendingIntent)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)

        when (deliveryMode) {
            NotificationDeliveryMode.AUDIBLE -> {
                builder.setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setSilent(false)
            }
            NotificationDeliveryMode.VIBRATION -> {
                builder.setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setSound(null)
                    .setVibrate(longArrayOf(0L, 120L))
                    .setSilent(false)
            }
            NotificationDeliveryMode.SILENT -> {
                builder.setPriority(NotificationCompat.PRIORITY_LOW)
                    .setSound(null)
                    .setVibrate(longArrayOf(0L))
                    .setSilent(true)
            }
        }

        return try {
            NotificationManagerCompat.from(context)
                .notify(DICTATION_SILENCE_NOTIFICATION_ID, builder.build())
            true
        } catch (_: SecurityException) {
            false
        }
    }

    fun dismissDictationSilencePromptNotification(context: Context) {
        try {
            NotificationManagerCompat.from(context).cancel(DICTATION_SILENCE_NOTIFICATION_ID)
        } catch (_: SecurityException) {
        }
    }
}
