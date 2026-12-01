package com.example.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.example.MainActivity
import com.example.R

/**
 * Pillar 5C: Compact 2×1 Quick-Voice & Live Vision Home Screen AppWidget
 * tuned for Samsung Galaxy Note 20 5G One UI and Lenovo IdeaTab Gen 2 launchers.
 * Every button enforces `>= 48dp` minimum touch height.
 */
class QuickVoiceWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        for (widgetId in appWidgetIds) {
            appWidgetManager.updateAppWidget(widgetId, buildRemoteViews(context))
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_REFRESH_QUICK_VOICE_WIDGET) {
            updateAllWidgets(context)
        }
    }

    companion object {
        const val EXTRA_QUICK_WIDGET_MODE = "com.example.extra.QUICK_WIDGET_MODE"
        const val MODE_HANDS_FREE = "HANDS_FREE"
        const val MODE_INSTANT_DICTATE = "INSTANT_DICTATE"
        const val MODE_LIVE_VISION = "LIVE_VISION"
        const val ACTION_REFRESH_QUICK_VOICE_WIDGET =
            "com.aistudio.geminiwake.vztrkq.ACTION_REFRESH_QUICK_VOICE_WIDGET"

        fun buildLaunchIntent(context: Context, mode: String): Intent =
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_QUICK_WIDGET_MODE, mode)
            }

        private fun buildPendingIntent(context: Context, reqCode: Int, mode: String): PendingIntent {
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            return PendingIntent.getActivity(
                context,
                reqCode,
                buildLaunchIntent(context, mode),
                flags
            )
        }

        fun buildRemoteViews(context: Context): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_quick_voice_2x1)
            views.setOnClickPendingIntent(
                R.id.widget_qv_handsfree_btn,
                buildPendingIntent(context, 7101, MODE_HANDS_FREE)
            )
            views.setOnClickPendingIntent(
                R.id.widget_qv_dictate_btn,
                buildPendingIntent(context, 7102, MODE_INSTANT_DICTATE)
            )
            views.setOnClickPendingIntent(
                R.id.widget_qv_live_vision_btn,
                buildPendingIntent(context, 7103, MODE_LIVE_VISION)
            )
            return views
        }

        fun updateAllWidgets(context: Context) {
            val appCtx = context.applicationContext ?: context
            val mgr = AppWidgetManager.getInstance(appCtx) ?: return
            val ids = mgr.getAppWidgetIds(ComponentName(appCtx, QuickVoiceWidgetProvider::class.java))
            if (ids != null && ids.isNotEmpty()) {
                for (id in ids) {
                    mgr.updateAppWidget(id, buildRemoteViews(appCtx))
                }
            }
        }
    }
}
