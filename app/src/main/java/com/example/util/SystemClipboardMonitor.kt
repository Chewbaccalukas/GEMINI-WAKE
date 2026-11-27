package com.example.util

import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Event-driven + focus-resume system clipboard monitor designed for Android 10–16,
 * Samsung One UI (`SM-N981U` Note 20 5G), and Lenovo IdeaTab Gen 2 split-screen workflows.
 *
 * Combines `ClipboardManager.OnPrimaryClipChangedListener` with deterministic focus/resume
 * synchronization (`syncNow`) and fingerprint deduplication so dismissed clipboard images are
 * never endlessly re-staged while new system copies are surfaced immediately.
 */
class SystemClipboardMonitor(context: Context) {

    companion object {
        private const val TAG = "SystemClipboardMonitor"
    }

    private val appContext: Context = context.applicationContext ?: context
    private val mainHandler: Handler? = runCatching {
        Looper.getMainLooper()?.let { Handler(it) }
    }.getOrNull()

    private val listenerRegistered = AtomicBoolean(false)
    private val sequenceCounter = AtomicLong(0L)
    private val syncLock = Any()

    private val _snapshot = MutableStateFlow<ClipboardSnapshot?>(null)
    val snapshot: StateFlow<ClipboardSnapshot?> = _snapshot.asStateFlow()

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _lastSyncReason = MutableStateFlow("uninitialized")
    val lastSyncReason: StateFlow<String> = _lastSyncReason.asStateFlow()

    @Volatile
    private var dismissedImageFingerprint: String? = null

    private val clipChangedListener = ClipboardManager.OnPrimaryClipChangedListener {
        syncNow(reason = "primary_clip_changed_listener")
    }

    fun startListening() {
        val registerAction = {
            if (!listenerRegistered.get()) {
                val cm = ClipboardHelper.resolveClipboardManager(appContext)
                if (cm != null) {
                    runCatching {
                        cm.addPrimaryClipChangedListener(clipChangedListener)
                        listenerRegistered.set(true)
                        _isListening.value = true
                    }.onFailure { err ->
                        Log.w(TAG, "Failed to register OnPrimaryClipChangedListener: ${err.message}")
                    }
                }
            }
            syncNow(reason = "start_listening")
        }

        val looper = Looper.getMainLooper()
        if (looper == null || Looper.myLooper() == looper || mainHandler == null) {
            registerAction()
        } else {
            mainHandler.post { registerAction() }
        }
    }

    fun stopListening() {
        val unregisterAction = {
            if (listenerRegistered.compareAndSet(true, false)) {
                val cm = ClipboardHelper.resolveClipboardManager(appContext)
                runCatching {
                    cm?.removePrimaryClipChangedListener(clipChangedListener)
                }.onFailure { err ->
                    Log.w(TAG, "Failed to unregister OnPrimaryClipChangedListener: ${err.message}")
                }
            }
            _isListening.value = false
        }

        val looper = Looper.getMainLooper()
        if (looper == null || Looper.myLooper() == looper || mainHandler == null) {
            unregisterAction()
        } else {
            mainHandler.post { unregisterAction() }
        }
    }

    fun syncNow(reason: String = "manual"): ClipboardSnapshot? {
        synchronized(syncLock) {
            _lastSyncReason.value = reason
            val cm = ClipboardHelper.resolveClipboardManager(appContext) ?: return _snapshot.value
            val hasClip = runCatching { cm.hasPrimaryClip() }.getOrDefault(false)
            val nextSeq = sequenceCounter.incrementAndGet()
            val inspected = ClipboardHelper.inspectSnapshot(
                context = appContext,
                sequenceId = nextSeq,
                sourceReason = reason
            )

            if (inspected == null) {
                // Only clear cached snapshot if clipboard is genuinely empty (not focus-gated)
                if (!hasClip && _snapshot.value != null) {
                    _snapshot.value = null
                    dismissedImageFingerprint = null
                }
                return _snapshot.value
            }

            val previous = _snapshot.value
            if (previous == null || previous.clipFingerprint != inspected.clipFingerprint) {
                if (previous?.clipFingerprint != inspected.clipFingerprint &&
                    dismissedImageFingerprint != null &&
                    dismissedImageFingerprint != inspected.clipFingerprint
                ) {
                    dismissedImageFingerprint = null
                }
                _snapshot.value = inspected
            } else {
                // Keep sequence/fingerprint stable while refreshing sync metadata if needed
                _snapshot.value = previous.copy(sourceReason = reason)
            }
            return _snapshot.value
        }
    }

    fun markClipFingerprintDismissed(fingerprint: String?) {
        dismissedImageFingerprint = fingerprint
    }

    fun markCurrentImageClipDismissed() {
        val current = _snapshot.value
        if (current?.imageUri != null) {
            dismissedImageFingerprint = current.clipFingerprint
        }
    }

    fun shouldAutoStageImage(candidate: ClipboardSnapshot? = _snapshot.value): Boolean {
        val snap = candidate ?: return false
        if (snap.imageUri == null) return false
        return snap.clipFingerprint != dismissedImageFingerprint
    }
}
