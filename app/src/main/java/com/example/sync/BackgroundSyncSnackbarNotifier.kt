package com.example.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

data class BackgroundSyncSnackbarEvent(
    val eventId: Long,
    val workerLabel: String,
    val message: String
)

/**
 * Lightweight coordinator used by WorkManager workers when background retries hit the 3-attempt
 * cap (`runAttemptCount >= 3`) so the active UI can display a polite, non-blocking snackbar
 * instead of crash-looping or failing silently.
 */
object BackgroundSyncSnackbarNotifier {
    private val nextEventId = AtomicLong(1L)
    private val _snackbarEvent = MutableStateFlow<BackgroundSyncSnackbarEvent?>(null)
    val snackbarEvent: StateFlow<BackgroundSyncSnackbarEvent?> = _snackbarEvent.asStateFlow()

    fun notifySyncFailed(workerLabel: String, detail: String? = null) {
        val cleanLabel = workerLabel.trim().ifBlank { "Background sync" }
        val cleanDetail = detail?.trim()?.takeIf { it.isNotBlank() && it.length <= 80 }
            ?.let { " ($it)" }
            .orEmpty()
        val msg = "$cleanLabel paused after 3 attempts$cleanDetail. Saved safely offline on device."
        _snackbarEvent.value = BackgroundSyncSnackbarEvent(
            eventId = nextEventId.getAndIncrement(),
            workerLabel = cleanLabel,
            message = msg
        )
    }

    fun consume(eventId: Long) {
        if (_snackbarEvent.value?.eventId == eventId) {
            _snackbarEvent.value = null
        }
    }
}
