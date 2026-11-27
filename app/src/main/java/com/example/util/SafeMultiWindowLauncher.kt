package com.example.util

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest

/**
 * Crash-safe multi-window & Workspace OAuth launcher helper for Lenovo IdeaTab Gen 2
 * ("Bailey", `LENOVO_TB336FU`, Android 16 / ZUI 17.5) and Samsung Galaxy Note 20 5G (`SM-N981U`).
 *
 * Guards split-window, `FLAG_ACTIVITY_LAUNCH_ADJACENT`, `ActivityResultLauncher<Intent>`, and
 * `IntentSenderRequest` launches against ZUI 17.5 freeform/docked `SecurityException`,
 * `IllegalArgumentException`, and `ActivityNotFoundException`, falling back cleanly in-task.
 */
object SafeMultiWindowLauncher {
    private const val TAG = "SafeMultiWindowLauncher"

    fun launchActivitySafely(
        context: Context,
        intent: Intent,
        stripAdjacentOnRetry: Boolean = true
    ): Boolean {
        val prepared = Intent(intent).apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        val firstAttempt = runCatching {
            context.startActivity(prepared)
            true
        }
        if (firstAttempt.isSuccess) return true

        Log.w(
            TAG,
            "Primary startActivity failed (${firstAttempt.exceptionOrNull()?.javaClass?.simpleName}); retrying in-task fallback"
        )
        if (!stripAdjacentOnRetry) return false

        val fallback = Intent(intent).apply {
            removeFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
            removeFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        return runCatching {
            context.startActivity(fallback)
            true
        }.getOrElse { err ->
            Log.e(TAG, "Fallback in-task startActivity also failed: ${err.message}")
            false
        }
    }

    fun launchResultIntentSafely(
        launcher: ActivityResultLauncher<Intent>,
        intent: Intent,
        onFallback: ((Throwable) -> Unit)? = null
    ): Boolean {
        val primary = runCatching {
            launcher.launch(intent)
            true
        }
        if (primary.isSuccess) return true

        val stripped = Intent(intent).apply {
            removeFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
            removeFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        }
        return runCatching {
            launcher.launch(stripped)
            true
        }.getOrElse { err ->
            Log.w(TAG, "ActivityResultLauncher<Intent> failed on multi-window host: ${err.message}")
            onFallback?.invoke(err)
            false
        }
    }

    fun launchIntentSenderSafely(
        launcher: ActivityResultLauncher<IntentSenderRequest>,
        pendingIntent: PendingIntent?,
        onFallback: ((Throwable?) -> Unit)? = null
    ): Boolean {
        if (pendingIntent == null) {
            onFallback?.invoke(null)
            return false
        }
        return runCatching {
            val request = IntentSenderRequest.Builder(pendingIntent.intentSender).build()
            launcher.launch(request)
            true
        }.getOrElse { err ->
            Log.w(TAG, "IntentSenderRequest launch failed on multi-window host: ${err.message}")
            onFallback?.invoke(err)
            false
        }
    }
}
