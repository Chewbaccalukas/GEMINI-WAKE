package com.example.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.widget.RemoteViews
import com.example.MainActivity
import com.example.R
import com.example.nexus.sync.BridgeSyncWorker
import com.example.util.AppSettingsManager
import com.example.util.RoomFirestoreSyncHistoryManager
import com.example.util.RoomFirestoreSyncOutcome
import com.example.util.RoomFirestoreSyncState
import com.example.util.RoomFirestoreSyncStatusMonitor
import com.example.voice.BatterySaverMonitorWorker
import com.example.voice.WakeAndKeywordCloudSyncEngine

/**
 * Native Android Home Screen Widget displaying:
 * 1. Live device battery percentage and power/charging posture.
 * 2. Room-to-Cloud Firestore bridge sync status (`Synced`, `Out of Sync`, `Paused (Low Battery)`,
 *    or `Manual Sync Active`).
 * 3. An accessible toggle button allowing the user to manually enable/override or pause
 *    Room-to-Firestore sync when device battery is low (`< 15%` or Battery Saver active),
 *    or trigger an immediate sync check at normal battery levels.
 */
class BatteryAndSyncWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        updateWidgetIds(context, appWidgetManager, appWidgetIds)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val appCtx = context.applicationContext ?: context
        when (intent.action) {
            ACTION_TOGGLE_MANUAL_SYNC -> {
                handleManualSyncToggle(appCtx)
                updateAllWidgetsIfBound(appCtx)
            }
            ACTION_REFRESH_WIDGET,
            Intent.ACTION_BATTERY_CHANGED,
            Intent.ACTION_POWER_CONNECTED,
            Intent.ACTION_POWER_DISCONNECTED -> {
                updateAllWidgetsIfBound(appCtx)
            }
        }
    }

    companion object {
        const val ACTION_TOGGLE_MANUAL_SYNC =
            "com.aistudio.geminiwake.vztrkq.ACTION_WIDGET_TOGGLE_MANUAL_SYNC"
        const val ACTION_REFRESH_WIDGET =
            "com.aistudio.geminiwake.vztrkq.ACTION_WIDGET_REFRESH"

        fun handleManualSyncToggle(context: Context) {
            val appCtx = context.applicationContext ?: context
            AppSettingsManager.ensureInitialized(appCtx)
            val (batteryPct, isCharging) = BatterySaverMonitorWorker.readBatteryTelemetry(appCtx)
            val powerSave = BatterySaverMonitorWorker.isBatterySaverActive(appCtx)
            val isLowPowerState = (!isCharging && batteryPct < BatterySaverMonitorWorker.LOW_BATTERY_PAUSE_THRESHOLD_PCT) ||
                powerSave

            if (isLowPowerState) {
                val nextOverride = !AppSettingsManager.isManualLowBatterySyncOverrideEnabled(appCtx)
                AppSettingsManager.setManualLowBatterySyncOverride(appCtx, nextOverride)
                if (nextOverride) {
                    if (AppSettingsManager.isOfflineQuestQueueingEnabled(appCtx)) {
                        AppSettingsManager.setOfflineQuestQueueingEnabled(appCtx, false)
                    }
                    RoomFirestoreSyncHistoryManager.recordSyncEvent(
                        context = appCtx,
                        operation = "WIDGET_MANUAL_SYNC_OVERRIDE_ON",
                        docPath = "bridge/room_firestore",
                        outcome = RoomFirestoreSyncOutcome.SYNCED,
                        latencyMs = 0L,
                        summary = "Manual sync enabled via Home Widget at $batteryPct% battery"
                    )
                    BridgeSyncWorker.enqueueOneTimeSync(appCtx, respectBatteryThrottle = false)
                    WakeAndKeywordCloudSyncEngine.scheduleSyncAfterLocalEdit(
                        context = appCtx,
                        reason = "widget_manual_override"
                    )
                } else {
                    RoomFirestoreSyncHistoryManager.recordSyncEvent(
                        context = appCtx,
                        operation = "WIDGET_MANUAL_SYNC_PAUSED",
                        docPath = "bridge/room_firestore",
                        outcome = RoomFirestoreSyncOutcome.OFFLINE_QUEUED,
                        latencyMs = 0L,
                        summary = "Manual sync paused via Home Widget at $batteryPct% battery"
                    )
                }
            } else {
                // Normal battery: trigger immediate Room-to-Firestore sync flush (and ensure offline cache isn't blocking if user tapped Sync)
                BridgeSyncWorker.enqueueOneTimeSync(appCtx, respectBatteryThrottle = false)
                WakeAndKeywordCloudSyncEngine.scheduleSyncAfterLocalEdit(
                    context = appCtx,
                    reason = "widget_sync_now"
                )
                RoomFirestoreSyncHistoryManager.recordSyncEvent(
                    context = appCtx,
                    operation = "WIDGET_MANUAL_SYNC_TRIGGER",
                    docPath = "bridge/room_firestore",
                    outcome = RoomFirestoreSyncOutcome.SYNCED,
                    latencyMs = 0L,
                    summary = "Manual sync requested via Home Widget ($batteryPct%)"
                )
            }
            BatterySaverMonitorWorker.refreshBatterySaverStatus(appCtx)
        }

        fun buildRemoteViews(context: Context): RemoteViews {
            val appCtx = context.applicationContext ?: context
            AppSettingsManager.ensureInitialized(appCtx)

            val (batteryPct, isCharging) = BatterySaverMonitorWorker.readBatteryTelemetry(appCtx)
            val powerSave = BatterySaverMonitorWorker.isBatterySaverActive(appCtx)
            val manualOverride = AppSettingsManager.isManualLowBatterySyncOverrideEnabled(appCtx)
            val snapshot = RoomFirestoreSyncStatusMonitor.syncSnapshot.value

            val isLowBattery = !isCharging && batteryPct < BatterySaverMonitorWorker.LOW_BATTERY_PAUSE_THRESHOLD_PCT
            val isConstrainedPower = isLowBattery || powerSave
            val isLowPowerSyncPaused = isConstrainedPower && !manualOverride

            val batteryBadgeText = buildString {
                append("$batteryPct%")
                when {
                    isCharging -> append(" • Charging")
                    powerSave -> append(" • Saver")
                    isLowBattery -> append(" • Low")
                    else -> append(" • Battery")
                }
            }
            val batteryColor = when {
                isCharging -> Color.parseColor("#10B981")
                isLowBattery || powerSave -> Color.parseColor("#F59E0B")
                else -> Color.parseColor("#38BDF8")
            }

            val chargingFlushStatus = com.example.sync.BackgroundChargingFlushWorker.hydrateStatus(appCtx)
            val chargingFlushTag = when {
                !chargingFlushStatus.isEnabled -> null
                snapshot.isOfflineCacheMode ||
                    chargingFlushStatus.lastOutcome == com.example.sync.ChargingFlushOutcome.DEFERRED_OFFLINE_MODE ->
                    "Charging flush deferred (Offline Mode)"
                chargingFlushStatus.lastOutcome == com.example.sync.ChargingFlushOutcome.FLUSHED &&
                    chargingFlushStatus.lastTotalFlushedCount > 0 ->
                    "Auto-flushed ${chargingFlushStatus.lastTotalFlushedCount} item(s) on charge"
                chargingFlushStatus.wifiOnly ->
                    "Charging flush armed (Wi-Fi)"
                else ->
                    "Charging flush armed"
            }

            val syncHeadline: String
            val syncHeadlineColor: Int
            val syncDetail: String
            when {
                isLowPowerSyncPaused -> {
                    syncHeadline = "Bridge: Paused (Low Battery)"
                    syncHeadlineColor = Color.parseColor("#F59E0B")
                    val suffix = chargingFlushTag?.let { " • $it" }.orEmpty()
                    syncDetail = "${snapshot.totalPendingCount} queued • Auto-sync paused below ${BatterySaverMonitorWorker.LOW_BATTERY_PAUSE_THRESHOLD_PCT}%$suffix"
                }
                isConstrainedPower && manualOverride -> {
                    syncHeadline = if (snapshot.totalPendingCount > 0) {
                        "Bridge: Manual Sync (${snapshot.totalPendingCount} queued)"
                    } else {
                        "Bridge: Manual Sync Enabled"
                    }
                    syncHeadlineColor = Color.parseColor("#38BDF8")
                    syncDetail = "Low-battery override ON • Room ↔ Firestore active"
                }
                snapshot.isOfflineCacheMode -> {
                    syncHeadline = "Bridge: Offline Cache (${snapshot.totalPendingCount} queued)"
                    syncHeadlineColor = Color.parseColor("#EF4444")
                    syncDetail = chargingFlushTag ?: snapshot.statusSummary
                }
                snapshot.syncState == RoomFirestoreSyncState.OUT_OF_SYNC || snapshot.hasRecentSyncError -> {
                    syncHeadline = "Bridge: Out of Sync (${snapshot.totalPendingCount} pending)"
                    syncHeadlineColor = Color.parseColor("#EF4444")
                    val suffix = chargingFlushTag?.let { " • $it" }.orEmpty()
                    syncDetail = "${snapshot.statusSummary}$suffix"
                }
                else -> {
                    syncHeadline = "Bridge: Synced"
                    syncHeadlineColor = Color.parseColor("#10B981")
                    syncDetail = chargingFlushTag ?: snapshot.statusSummary
                }
            }

            val buttonLabel = when {
                isLowPowerSyncPaused -> "Resume Sync (Low Battery)"
                isConstrainedPower && manualOverride -> "Pause Low-Battery Sync"
                else -> appCtx.getString(R.string.widget_sync_now_button)
            }

            val views = RemoteViews(appCtx.packageName, R.layout.widget_battery_sync)
            views.setTextViewText(R.id.widget_battery_badge, batteryBadgeText)
            views.setTextColor(R.id.widget_battery_badge, batteryColor)
            views.setTextViewText(R.id.widget_sync_status_text, syncHeadline)
            views.setTextColor(R.id.widget_sync_status_text, syncHeadlineColor)
            views.setTextViewText(R.id.widget_sync_detail_text, syncDetail)
            views.setTextViewText(R.id.widget_toggle_sync_button, buttonLabel)

            val openAppIntent = Intent(appCtx, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openAppPending = PendingIntent.getActivity(
                appCtx,
                9101,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root_container, openAppPending)

            val toggleIntent = Intent(appCtx, BatteryAndSyncWidgetProvider::class.java).apply {
                action = ACTION_TOGGLE_MANUAL_SYNC
            }
            val togglePending = PendingIntent.getBroadcast(
                appCtx,
                9102,
                toggleIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_toggle_sync_button, togglePending)
            return views
        }

        fun updateWidgetIds(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetIds: IntArray
        ) {
            if (appWidgetIds.isEmpty()) return
            val remoteViews = buildRemoteViews(context)
            for (widgetId in appWidgetIds) {
                appWidgetManager.updateAppWidget(widgetId, remoteViews)
            }
        }

        fun updateAllWidgetsIfBound(context: Context) {
            runCatching {
                val appCtx = context.applicationContext ?: context
                val manager = AppWidgetManager.getInstance(appCtx) ?: return
                val component = ComponentName(appCtx, BatteryAndSyncWidgetProvider::class.java)
                val ids = manager.getAppWidgetIds(component)
                if (ids != null && ids.isNotEmpty()) {
                    updateWidgetIds(appCtx, manager, ids)
                }
            }
        }
    }
}
