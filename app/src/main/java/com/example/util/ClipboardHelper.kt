package com.example.util

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Immutable snapshot of the current system primary clipboard state.
 */
data class ClipboardSnapshot(
    val sequenceId: Long,
    val updatedAtMs: Long,
    val plainText: String?,
    val imageUri: Uri?,
    val mimeTypes: List<String>,
    val clipFingerprint: String,
    val sourceReason: String
)

/**
 * Thread-safe, Binder-size-bounded, and Android 10–16 / Samsung One UI resilient
 * helper for system clipboard read/write and image URI inspection.
 */
object ClipboardHelper {

    private const val TAG = "ClipboardHelper"
    const val MAX_CLIPBOARD_CHARS = 100_000
    private const val TRUNCATED_SUFFIX = "\n…[truncated for clipboard]"
    private const val MAIN_LOOPER_WAIT_MS = 180L

    fun resolveClipboardManager(context: Context): ClipboardManager? {
        return runCatching {
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                ?: (context.applicationContext?.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
        }.getOrNull()
    }

    fun boundForClipboard(text: String, maxChars: Int = MAX_CLIPBOARD_CHARS): String {
        val safeMax = maxChars.coerceIn(256, MAX_CLIPBOARD_CHARS)
        if (text.length <= safeMax) return text
        val cut = (safeMax - TRUNCATED_SUFFIX.length).coerceAtLeast(1)
        return text.take(cut) + TRUNCATED_SUFFIX
    }

    private fun <T> runOnMainLooperOrFallback(block: () -> T): T {
        val mainLooper = Looper.getMainLooper()
        if (mainLooper == null || Looper.myLooper() == mainLooper) {
            return block()
        }
        val completed = AtomicBoolean(false)
        val resultRef = AtomicReference<T?>(null)
        val latch = CountDownLatch(1)
        val posted = runCatching {
            Handler(mainLooper).post {
                try {
                    resultRef.set(block())
                    completed.set(true)
                } finally {
                    latch.countDown()
                }
            }
        }.getOrDefault(false)

        if (posted) {
            runCatching { latch.await(MAIN_LOOPER_WAIT_MS, TimeUnit.MILLISECONDS) }
            if (completed.get()) {
                @Suppress("UNCHECKED_CAST")
                return resultRef.get() as T
            }
        }
        return block()
    }

    fun copyPlainText(
        context: Context,
        label: String,
        text: String,
        toastMessage: String? = null,
        maxChars: Int = MAX_CLIPBOARD_CHARS
    ): Boolean {
        if (text.isEmpty()) return false
        val safeLabel = label.trim().ifBlank { "Copied Text" }
        val boundedText = boundForClipboard(text, maxChars)

        val executeWrite: () -> Boolean = {
            try {
                val clipboard = resolveClipboardManager(context)
                if (clipboard == null) {
                    false
                } else {
                    val clip = ClipData.newPlainText(safeLabel, boundedText)
                    clipboard.setPrimaryClip(clip)
                    if (!toastMessage.isNullOrBlank()) {
                        val showToast = {
                            runCatching {
                                Toast.makeText(context, toastMessage, Toast.LENGTH_SHORT).show()
                            }
                        }
                        val mainLooper = Looper.getMainLooper()
                        if (mainLooper == null || Looper.myLooper() == mainLooper) {
                            showToast()
                        } else {
                            runCatching { Handler(mainLooper).post { showToast() } }
                        }
                    }
                    true
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Clipboard copy failed ($safeLabel): ${t.message}")
                false
            }
        }

        return runOnMainLooperOrFallback(executeWrite)
    }

    fun readPlainText(context: Context): String? {
        return runOnMainLooperOrFallback {
            inspectSnapshotInternal(context, sequenceId = 0L, sourceReason = "read_plain_text")?.plainText
        }
    }

    fun hasClipboardImage(context: Context): Boolean {
        return runOnMainLooperOrFallback {
            runCatching {
                val clipboard = resolveClipboardManager(context) ?: return@runCatching false
                clipboard.primaryClipDescription?.hasMimeType("image/*") == true ||
                    clipboard.primaryClip?.description?.hasMimeType("image/*") == true
            }.getOrDefault(false)
        }
    }

    fun findReadableImageUri(context: Context): Uri? {
        return runOnMainLooperOrFallback {
            inspectSnapshotInternal(context, sequenceId = 0L, sourceReason = "find_image_uri")?.imageUri
        }
    }

    fun findReadableImageWithMime(context: Context): Pair<Uri, String?>? {
        return runOnMainLooperOrFallback {
            val snap = inspectSnapshotInternal(context, sequenceId = 0L, sourceReason = "find_image_with_mime")
            val uri = snap?.imageUri ?: return@runOnMainLooperOrFallback null
            val mime = snap.mimeTypes.firstOrNull { it.startsWith("image/", ignoreCase = true) }
            uri to mime
        }
    }

    fun inspectSnapshot(
        context: Context,
        sequenceId: Long = 0L,
        sourceReason: String = "manual"
    ): ClipboardSnapshot? {
        return runOnMainLooperOrFallback {
            inspectSnapshotInternal(context, sequenceId = sequenceId, sourceReason = sourceReason)
        }
    }

    private fun inspectSnapshotInternal(
        context: Context,
        sequenceId: Long,
        sourceReason: String
    ): ClipboardSnapshot? {
        return try {
            val clipboard = resolveClipboardManager(context) ?: return null
            if (!clipboard.hasPrimaryClip() && clipboard.primaryClip == null) {
                return null
            }
            val desc: ClipDescription? = clipboard.primaryClipDescription ?: clipboard.primaryClip?.description
            val descriptionHasImage = desc?.hasMimeType("image/*") == true
            val clip = clipboard.primaryClip ?: return null
            if (clip.itemCount <= 0) {
                return null
            }

            val resolvedDesc: ClipDescription? = clip.description ?: desc
            val mimeTypes = if (resolvedDesc != null) {
                (0 until resolvedDesc.mimeTypeCount).mapNotNull { idx ->
                    runCatching { resolvedDesc.getMimeType(idx) }.getOrNull()
                }
            } else {
                emptyList()
            }

            val hasImageMime = descriptionHasImage ||
                resolvedDesc?.hasMimeType("image/*") == true ||
                mimeTypes.any { rawMime ->
                    val mime = rawMime.lowercase(Locale.US)
                    mime == "image/png" ||
                        mime == "image/jpeg" ||
                        mime == "image/jpg" ||
                        mime == "image/webp" ||
                        mime == "image/heic" ||
                        mime == "image/heif" ||
                        mime.startsWith("image/")
                }

            var resolvedText: String? = null
            var matchedImageUri: Uri? = null

            for (i in 0 until clip.itemCount) {
                val item = clip.getItemAt(i) ?: continue

                if (resolvedText == null) {
                    val direct = item.text?.toString()?.takeIf { it.isNotBlank() }
                    val htmlFallback = item.htmlText?.takeIf { it.isNotBlank() }
                    val coerced = direct ?: runCatching {
                        item.coerceToText(context)?.toString()?.takeIf { it.isNotBlank() }
                    }.getOrNull() ?: htmlFallback
                    if (!coerced.isNullOrBlank()) {
                        resolvedText = coerced
                    }
                }

                if (matchedImageUri == null) {
                    val candidateUri = item.uri
                    if (candidateUri != null) {
                        val resolvedMime = runCatching {
                            context.contentResolver.getType(candidateUri)?.lowercase(Locale.US).orEmpty()
                        }.getOrDefault("")
                        val lowerUri = candidateUri.toString().lowercase(Locale.US)
                        val looksImageByExt = lowerUri.endsWith(".png") ||
                            lowerUri.endsWith(".jpg") ||
                            lowerUri.endsWith(".jpeg") ||
                            lowerUri.endsWith(".webp") ||
                            lowerUri.endsWith(".gif") ||
                            lowerUri.endsWith(".heic") ||
                            lowerUri.endsWith(".heif")
                        if (hasImageMime || resolvedMime.startsWith("image/") || looksImageByExt) {
                            matchedImageUri = candidateUri
                        }
                    }
                }

                if (resolvedText != null && matchedImageUri != null) break
            }

            if (resolvedText == null && matchedImageUri == null && mimeTypes.isEmpty()) {
                return null
            }

            val clipTimestamp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && desc != null) {
                runCatching { desc.timestamp }.getOrDefault(0L)
            } else {
                0L
            }

            val fingerprint = buildClipFingerprint(
                clipTimestamp = clipTimestamp,
                mimeTypes = mimeTypes,
                imageUri = matchedImageUri,
                plainText = resolvedText
            )

            ClipboardSnapshot(
                sequenceId = sequenceId,
                updatedAtMs = if (clipTimestamp > 0L) clipTimestamp else System.currentTimeMillis(),
                plainText = resolvedText,
                imageUri = matchedImageUri,
                mimeTypes = mimeTypes,
                clipFingerprint = fingerprint,
                sourceReason = sourceReason
            )
        } catch (se: SecurityException) {
            Log.d(TAG, "Clipboard access gated by OS focus rules ($sourceReason): ${se.message}")
            null
        } catch (t: Throwable) {
            Log.w(TAG, "Clipboard inspection failed ($sourceReason): ${t.message}")
            null
        }
    }

    private fun buildClipFingerprint(
        clipTimestamp: Long,
        mimeTypes: List<String>,
        imageUri: Uri?,
        plainText: String?
    ): String {
        val textSig = plainText?.let { "${it.length}:${it.hashCode()}" } ?: "no_text"
        val uriSig = imageUri?.toString() ?: "no_uri"
        val mimeSig = mimeTypes.joinToString(",")
        return "$clipTimestamp|$mimeSig|$uriSig|$textSig"
    }
}

