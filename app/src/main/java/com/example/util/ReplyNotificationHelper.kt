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
    const val SILENT_GATED_CHANNEL_ID = "gemini_audio_gated_visual_channel"
    private const val CHANNEL_NAME = "Active Conversation Replies"
    private const val SILENT_GATED_CHANNEL_NAME = "Voice-Safe Visual Alerts"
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
        if (com.example.voice.AudioStateMediator.isNonAuditoryNavigationGateLocked()) {
            return false
        }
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

        val configuredMode = AppSettingsManager.getNotificationDeliveryMode(context)
        val audioGated = com.example.voice.AudioStateMediator.shouldSuppressAudibleFeedback()
        val effectiveMode = com.example.voice.AudioStateMediator.resolveEffectiveNotificationDeliveryMode(configuredMode)
        val targetChannelId = if (audioGated) SILENT_GATED_CHANNEL_ID else CHANNEL_ID

        val builder = NotificationCompat.Builder(context, targetChannelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Gemini replied in $chatTitle")
            .setContentText(preview)
            .setStyle(NotificationCompat.BigTextStyle().bigText(preview))
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)

        if (audioGated) {
            builder.setPriority(NotificationCompat.PRIORITY_LOW)
                .setSound(null)
                .setVibrate(longArrayOf(0L))
                .setSilent(true)
            com.example.voice.AudioStateMediator.dispatchSystemCue(
                context = context,
                category = "REPLY_NOTIFICATION",
                summary = "Gemini replied in $chatTitle",
                hapticPattern = if (configuredMode != NotificationDeliveryMode.SILENT) {
                    com.example.voice.HapticPatternType.VOICE_COMMAND_TRIGGERED
                } else {
                    null
                },
                emitVisualBanner = false,
                audibleAction = {}
            )
        } else {
            when (effectiveMode) {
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
            if (manager.getNotificationChannel(SILENT_GATED_CHANNEL_ID) == null) {
                val silentChannel = NotificationChannel(
                    SILENT_GATED_CHANNEL_ID,
                    SILENT_GATED_CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Visual-only notifications used while Gemi microphone or voice processing is active"
                    setSound(null, null)
                    enableVibration(false)
                }
                manager.createNotificationChannel(silentChannel)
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
        ensureNotificationChannel(context)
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
        if (com.example.voice.AudioStateMediator.isNonAuditoryNavigationGateLocked()) {
            return false
        }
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

        val configuredMode = AppSettingsManager.getNotificationDeliveryMode(context)
        val audioGated = com.example.voice.AudioStateMediator.shouldSuppressAudibleFeedback()
        val effectiveMode = com.example.voice.AudioStateMediator.resolveEffectiveNotificationDeliveryMode(configuredMode)
        val targetChannelId = if (audioGated) SILENT_GATED_CHANNEL_ID else DICTATION_SILENCE_CHANNEL_ID

        val builder = NotificationCompat.Builder(context, targetChannelId)
            .setSmallIcon(com.example.R.drawable.ic_notification_wake_standby)
            .setContentTitle(resolvedTitle)
            .setContentText(bodyText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bodyText))
            .setContentIntent(openPendingIntent)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)

        if (audioGated) {
            builder.setPriority(NotificationCompat.PRIORITY_LOW)
                .setSound(null)
                .setVibrate(longArrayOf(0L))
                .setSilent(true)
            com.example.voice.AudioStateMediator.dispatchSystemCue(
                context = context,
                category = "DICTATION_SILENCE_PROMPT",
                summary = resolvedTitle,
                hapticPattern = if (configuredMode != NotificationDeliveryMode.SILENT) {
                    com.example.voice.HapticPatternType.VOICE_COMMAND_TRIGGERED
                } else {
                    null
                },
                emitVisualBanner = false,
                audibleAction = {}
            )
        } else {
            when (effectiveMode) {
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

    const val VOICE_HEALTH_CHANNEL_ID = "gemini_voice_health_alert_channel"
    private const val VOICE_HEALTH_CHANNEL_NAME = "Voice Service Health & Connectivity"
    const val VOICE_HEALTH_NOTIFICATION_ID = 45000
    const val EXTRA_VOICE_HEALTH_RETRY_LISTENING = "com.example.extra.VOICE_HEALTH_RETRY_LISTENING"
    const val EXTRA_OPEN_VOICE_DIAGNOSTICS = "com.example.extra.OPEN_VOICE_DIAGNOSTICS"
    private const val VOICE_HEALTH_ALERT_COOLDOWN_MS = 12_000L

    @Volatile
    private var lastVoiceHealthAlertKey: String = ""

    @Volatile
    private var lastVoiceHealthAlertAtMs: Long = 0L

    internal fun resetVoiceHealthAlertCooldownForTest() {
        lastVoiceHealthAlertKey = ""
        lastVoiceHealthAlertAtMs = 0L
    }

    /**
     * Suppresses ambient silence callbacks (`ERROR_NO_MATCH` = 7, `ERROR_SPEECH_TIMEOUT` = 6)
     * so normal room quietness never fires error notifications.
     */
    fun isAmbientSilenceError(errorCode: Int?): Boolean {
        return errorCode == android.speech.SpeechRecognizer.ERROR_NO_MATCH ||
            errorCode == android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT
    }

    /**
     * Guard 3: Suppresses all audible notification sound playback whenever the voice service
     * or SpeechRecognitionCoordinator is actively listening, dictating, or reconnecting,
     * preventing Android AUDIOFOCUS_GAIN_TRANSIENT from severing the SpeechRecognizer binder.
     */
    fun shouldSuppressAudibleVoiceHealthSound(
        servicePhase: com.example.voice.ServiceRecognitionPhase,
        coordinatorLoopState: com.example.voice.SpeechRecognitionCoordinator.SpeechLoopUiState
    ): Boolean {
        return servicePhase == com.example.voice.ServiceRecognitionPhase.PASSIVE_WAKE ||
            servicePhase == com.example.voice.ServiceRecognitionPhase.DICTATING ||
            servicePhase == com.example.voice.ServiceRecognitionPhase.RECONNECTING ||
            coordinatorLoopState == com.example.voice.SpeechRecognitionCoordinator.SpeechLoopUiState.PASSIVE_LISTENING ||
            coordinatorLoopState == com.example.voice.SpeechRecognitionCoordinator.SpeechLoopUiState.DICTATING
    }

    private fun ensureVoiceHealthChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
            if (manager.getNotificationChannel(VOICE_HEALTH_CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    VOICE_HEALTH_CHANNEL_ID,
                    VOICE_HEALTH_CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Audio-focus-safe visual alerts when Gemi listening encounters a real error or loses network connectivity"
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(true)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    /**
     * Posts a silent (`IMPORTANCE_LOW`) system notification if Gemi is in listening mode and either
     * loses network connectivity or encounters a genuine SpeechRecognizer error (never silence).
     */
    fun notifyVoiceHealthAlertIfListening(
        context: Context,
        isListeningModeActive: Boolean,
        title: String,
        message: String,
        alertKey: String,
        errorCode: Int? = null,
        servicePhase: com.example.voice.ServiceRecognitionPhase = com.example.voice.WakeWordVoiceService.serviceRecognitionState.value.phase,
        coordinatorLoopState: com.example.voice.SpeechRecognitionCoordinator.SpeechLoopUiState = com.example.voice.SpeechRecognitionCoordinator.SpeechLoopUiState.PAUSED_OR_IDLE,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (com.example.voice.AudioStateMediator.isNonAuditoryNavigationGateLocked()) return false
        if (!isListeningModeActive) return false
        if (isAmbientSilenceError(errorCode)) return false

        val normalizedKey = alertKey.trim().ifBlank { title }
        if (normalizedKey == lastVoiceHealthAlertKey && (nowMs - lastVoiceHealthAlertAtMs) < VOICE_HEALTH_ALERT_COOLDOWN_MS) {
            return false
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }

        ensureVoiceHealthChannel(context)

        val diagnosticsIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_VOICE_DIAGNOSTICS, true)
        }
        val diagnosticsPendingIntent = PendingIntent.getActivity(
            context,
            VOICE_HEALTH_NOTIFICATION_ID + 1,
            diagnosticsIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val retryIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_VOICE_HEALTH_RETRY_LISTENING, true)
        }
        val retryPendingIntent = PendingIntent.getActivity(
            context,
            VOICE_HEALTH_NOTIFICATION_ID + 2,
            retryIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val suppressSound = shouldSuppressAudibleVoiceHealthSound(servicePhase, coordinatorLoopState) ||
            com.example.voice.AudioStateMediator.shouldSuppressAudibleFeedback()

        if (suppressSound) {
            com.example.voice.AudioStateMediator.dispatchSystemCue(
                context = context,
                category = "VOICE_HEALTH_ALERT",
                summary = title,
                hapticPattern = com.example.voice.HapticPatternType.VOICE_COMMAND_TRIGGERED,
                emitVisualBanner = false,
                audibleAction = {}
            )
        }

        val builder = NotificationCompat.Builder(context, VOICE_HEALTH_CHANNEL_ID)
            .setSmallIcon(com.example.R.drawable.ic_notification_wake_standby)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(diagnosticsPendingIntent)
            .addAction(
                android.R.drawable.ic_menu_rotate,
                context.getString(com.example.R.string.voice_health_action_retry),
                retryPendingIntent
            )
            .addAction(
                android.R.drawable.ic_menu_info_details,
                context.getString(com.example.R.string.voice_health_action_diagnostics),
                diagnosticsPendingIntent
            )
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setSound(null)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)

        if (suppressSound) {
            builder.setVibrate(longArrayOf(0L))
        }

        return try {
            NotificationManagerCompat.from(context)
                .notify(VOICE_HEALTH_NOTIFICATION_ID, builder.build())
            lastVoiceHealthAlertKey = normalizedKey
            lastVoiceHealthAlertAtMs = nowMs
            true
        } catch (_: SecurityException) {
            false
        }
    }

    fun dismissVoiceHealthAlertNotification(context: Context) {
        lastVoiceHealthAlertKey = ""
        try {
            NotificationManagerCompat.from(context).cancel(VOICE_HEALTH_NOTIFICATION_ID)
        } catch (_: SecurityException) {
        }
    }

    const val WAKE_BATTERY_ALERT_CHANNEL_ID = "gemini_wake_battery_alert_channel"
    const val WAKE_BATTERY_ALERT_NOTIFICATION_ID = 44010
    private const val BATTERY_ALERT_COOLDOWN_MS = 15L * 60L * 1000L

    @Volatile
    private var lastBatteryAlertKey: String = ""

    @Volatile
    private var lastBatteryAlertAtMs: Long = 0L

    @Volatile
    var lastDispatchedWakeBatteryAlertSummary: String? = null
        private set

    fun resetWakeBatteryAlertThrottleForTests() {
        lastBatteryAlertKey = ""
        lastBatteryAlertAtMs = 0L
        lastDispatchedWakeBatteryAlertSummary = null
    }

    /**
     * Dispatches a soft (or standard) notification when background wake-word sampling exceeds
     * a user-configured 6-hour, daily, or soft power consumption threshold.
     */
    fun notifyWakeBatteryThresholdExceeded(
        context: Context,
        alertKey: String,
        title: String,
        message: String,
        isSoftNotification: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val cleanKey = alertKey.trim().ifEmpty { "WAKE_BATTERY_THRESHOLD" }
        if (cleanKey == lastBatteryAlertKey && (nowMs - lastBatteryAlertAtMs) < BATTERY_ALERT_COOLDOWN_MS) {
            return false
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                // Still record the soft in-app diagnostic state even if OS notification permission isn't granted
                lastBatteryAlertKey = cleanKey
                lastBatteryAlertAtMs = nowMs
                lastDispatchedWakeBatteryAlertSummary = "$title: $message"
                return false
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            if (manager != null && manager.getNotificationChannel(WAKE_BATTERY_ALERT_CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    WAKE_BATTERY_ALERT_CHANNEL_ID,
                    "Wake Sampling Battery Alerts",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Soft alerts when background wake sampling exceeds configured power thresholds"
                    setSound(null, null)
                    enableVibration(false)
                }
                manager.createNotificationChannel(channel)
            }
        }

        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            WAKE_BATTERY_ALERT_NOTIFICATION_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val audioGated = com.example.voice.AudioStateMediator.shouldSuppressAudibleFeedback()
        val silentDelivery = isSoftNotification || audioGated
        val builder = NotificationCompat.Builder(context, WAKE_BATTERY_ALERT_CHANNEL_ID)
            .setSmallIcon(com.example.R.drawable.ic_notification_wake_standby)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(if (silentDelivery) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_DEFAULT)
            .setSilent(silentDelivery)

        if (silentDelivery) {
            builder.setSound(null)
            builder.setVibrate(longArrayOf(0L))
        }

        return try {
            NotificationManagerCompat.from(context)
                .notify(WAKE_BATTERY_ALERT_NOTIFICATION_ID, builder.build())
            lastBatteryAlertKey = cleanKey
            lastBatteryAlertAtMs = nowMs
            lastDispatchedWakeBatteryAlertSummary = "$title: $message"
            true
        } catch (_: SecurityException) {
            false
        }
    }
}
