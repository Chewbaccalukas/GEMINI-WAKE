package com.example.voice

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Boot-completed receiver that schedules [OfflineVoicePreCacheWorker] on device start
 * so offline neural voice models are pre-cached before the user switches to Offline mode.
 */
class OfflineVoiceBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context ?: return
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == "com.htc.intent.action.QUICKBOOT_POWERON"
        ) {
            OfflineVoicePreCacheWorker.enqueuePreCacheOnBootOrStart(ctx)
            com.example.sync.BackgroundChargingFlushWorker.ensureScheduled(
                context = ctx,
                triggerImmediateWhenPending = true,
                reason = "device_boot"
            )
        }
    }
}
