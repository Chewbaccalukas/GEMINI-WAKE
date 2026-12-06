package com.example.util

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Base64
import android.util.Log
import android.view.PixelCopy
import android.webkit.WebView
import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

data class InAppBrowserPageState(
    val url: String = "",
    val title: String = "",
    val isAttached: Boolean = false,
    val updatedAtMs: Long = 0L
)

private data class BrowserMainCapture(
    val url: String,
    val title: String,
    val visibleText: String,
    val wasTruncated: Boolean,
    val bitmap: Bitmap?
)

/**
 * Lifecycle-safe singleton bridge connecting Gemi's embedded [WebView] modal sheet to AI tool
 * inspection (`inspect_in_app_browser`).
 *
 * Holds only a [WeakReference] to the active [WebView] so closed sheets never leak Activity/View
 * memory, exposes current URL and title via non-blocking [StateFlow]s, hops cleanly onto
 * [Dispatchers.Main.immediate] inside a 3-second JS timeout, and JPEG-compresses any requested
 * snapshot off the main thread on [Dispatchers.Default].
 */
object InAppBrowserBridge {

    private const val TAG = "InAppBrowserBridge"
    const val MAX_VISIBLE_TEXT_CHARS = 16_000
    const val INSPECT_OUTER_TIMEOUT_MS = 5_000L
    const val INSPECT_JS_MAIN_TIMEOUT_MS = 3_000L
    const val SNAPSHOT_MAX_WIDTH_PX = 720
    const val SNAPSHOT_JPEG_QUALITY = 70

    @Volatile
    private var webViewWeakRef: WeakReference<WebView>? = null

    @VisibleForTesting
    @Volatile
    internal var pageInspectionOverrideForTest: (suspend (includeSnapshot: Boolean) -> JSONObject)? = null

    private val _pageState = MutableStateFlow(InAppBrowserPageState())
    val pageState: StateFlow<InAppBrowserPageState> = _pageState.asStateFlow()

    private val _currentUrl = MutableStateFlow("")
    val currentUrl: StateFlow<String> = _currentUrl.asStateFlow()

    private val _pageTitle = MutableStateFlow("")
    val pageTitle: StateFlow<String> = _pageTitle.asStateFlow()

    fun attachWebView(
        webView: WebView,
        initialUrl: String? = null,
        initialTitle: String? = null
    ) {
        webViewWeakRef = WeakReference(webView)
        val resolvedUrl = initialUrl?.trim()?.takeIf { it.isNotEmpty() } ?: _currentUrl.value
        val resolvedTitle = initialTitle?.trim()?.takeIf { it.isNotEmpty() } ?: _pageTitle.value
        _currentUrl.value = resolvedUrl
        _pageTitle.value = resolvedTitle
        _pageState.value = InAppBrowserPageState(
            url = resolvedUrl,
            title = resolvedTitle,
            isAttached = true,
            updatedAtMs = System.currentTimeMillis()
        )
    }

    fun updatePageMetadata(
        url: String? = null,
        title: String? = null
    ) {
        val nextUrl = url?.trim()?.takeIf { it.isNotEmpty() } ?: _currentUrl.value
        val nextTitle = title?.trim()?.takeIf { it.isNotEmpty() } ?: _pageTitle.value
        _currentUrl.value = nextUrl
        _pageTitle.value = nextTitle
        _pageState.value = _pageState.value.copy(
            url = nextUrl,
            title = nextTitle,
            isAttached = webViewWeakRef?.get() != null,
            updatedAtMs = System.currentTimeMillis()
        )
    }

    fun detachWebView(webView: WebView? = null) {
        val current = webViewWeakRef?.get()
        if (webView == null || current == null || current === webView) {
            webViewWeakRef?.clear()
            webViewWeakRef = null
            _pageState.value = _pageState.value.copy(
                isAttached = false,
                updatedAtMs = System.currentTimeMillis()
            )
        }
    }

    fun clearSession() {
        webViewWeakRef?.clear()
        webViewWeakRef = null
        _currentUrl.value = ""
        _pageTitle.value = ""
        _pageState.value = InAppBrowserPageState()
        pageInspectionOverrideForTest = null
    }

    internal fun hasActiveWebViewReference(): Boolean = webViewWeakRef?.get() != null

    /**
     * Unescapes the JSON-encoded string returned by [WebView.evaluateJavascript].
     */
    internal fun unescapeEvaluateJavascriptResult(raw: String?): String {
        if (raw == null) return ""
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed == "null" || trimmed == "undefined") return ""
        if (trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length >= 2) {
            val decoded = runCatching { JSONArray("[$trimmed]").getString(0) }.getOrNull()
            if (decoded != null) return decoded
        }
        return trimmed
    }

    internal fun scaleBitmapToMaxWidth(source: Bitmap, maxWidthPx: Int = SNAPSHOT_MAX_WIDTH_PX): Bitmap {
        if (source.width <= maxWidthPx || source.width <= 0 || source.height <= 0) {
            return source
        }
        val scale = maxWidthPx.toFloat() / source.width.toFloat()
        val targetW = (source.width * scale).roundToInt().coerceIn(1, maxWidthPx)
        val targetH = (source.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, targetW, targetH, true)
    }

    internal fun encodeBitmapToJpegBase64(bitmap: Bitmap, quality: Int = SNAPSHOT_JPEG_QUALITY): String {
        val out = ByteArrayOutputStream()
        out.use { stream ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(1, 100), stream)
        }
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun findHostActivity(context: Context?): Activity? {
        var current = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }

    /**
     * Captures a viewport snapshot asynchronously via [PixelCopy] on API 26+ hardware-accelerated
     * windows so rendering executes off the UI thread on the GPU RenderThread. Falls back to
     * downscaled Canvas draw only on API 24-25 or headless test environments without a Window.
     */
    private suspend fun captureViewportBitmapAsync(webView: WebView): Bitmap? {
        val metrics = withContext(Dispatchers.Main.immediate) {
            if (!webView.isAttachedToWindow || webView.width <= 0 || webView.height <= 0) {
                return@withContext null
            }
            val loc = IntArray(2)
            webView.getLocationInWindow(loc)
            val rect = Rect(loc[0], loc[1], loc[0] + webView.width, loc[1] + webView.height)
            val hostWindow = findHostActivity(webView.context)?.window
            Triple(webView.width to webView.height, rect, hostWindow)
        } ?: return null

        val (dims, rect, hostWindow) = metrics
        val (rawW, rawH) = dims
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && hostWindow != null && rect.width() > 0 && rect.height() > 0) {
            val copyResult = withContext(Dispatchers.Default) {
                val targetBitmap = runCatching {
                    Bitmap.createBitmap(rawW, rawH, Bitmap.Config.ARGB_8888)
                }.getOrNull() ?: return@withContext null

                val pixelCopyDeferred = CompletableDeferred<Int>()
                val thread = HandlerThread("GemiWebViewPixelCopy").apply { start() }
                try {
                    val handler = Handler(thread.looper)
                    PixelCopy.request(
                        hostWindow,
                        rect,
                        targetBitmap,
                        { copyStatus -> pixelCopyDeferred.complete(copyStatus) },
                        handler
                    )
                    val status = withTimeoutOrNull(1_500L) { pixelCopyDeferred.await() }
                    if (status == PixelCopy.SUCCESS) {
                        val scaled = scaleBitmapToMaxWidth(targetBitmap, SNAPSHOT_MAX_WIDTH_PX)
                        if (scaled !== targetBitmap && !targetBitmap.isRecycled) {
                            targetBitmap.recycle()
                        }
                        scaled
                    } else {
                        if (!targetBitmap.isRecycled) targetBitmap.recycle()
                        null
                    }
                } catch (_: Throwable) {
                    if (!targetBitmap.isRecycled) targetBitmap.recycle()
                    null
                } finally {
                    runCatching { thread.quitSafely() }
                }
            }
            if (copyResult != null) return copyResult
        }

        // Safe fallback for API 24-25 or headless Robolectric windows
        return withContext(Dispatchers.Main.immediate) {
            runCatching {
                val w = webView.width
                val h = webView.height
                if (!webView.isAttachedToWindow || w <= 0 || h <= 0) {
                    return@runCatching null
                }
                val scale = if (w > SNAPSHOT_MAX_WIDTH_PX) {
                    SNAPSHOT_MAX_WIDTH_PX.toFloat() / w.toFloat()
                } else {
                    1f
                }
                val targetW = (w * scale).roundToInt().coerceIn(1, SNAPSHOT_MAX_WIDTH_PX)
                val targetH = (h * scale).roundToInt().coerceIn(1, 1440)
                val bitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                canvas.save()
                canvas.scale(scale, scale)
                canvas.translate(-webView.scrollX.toFloat(), -webView.scrollY.toFloat())
                webView.draw(canvas)
                canvas.restore()
                bitmap
            }.getOrNull()
        }
    }

    private fun timeoutJson(snapshot: InAppBrowserPageState): JSONObject {
        return JSONObject()
            .put("status", "timeout")
            .put("url", snapshot.url)
            .put("title", snapshot.title)
            .put("visibleText", "")
            .put("snapshotIncluded", false)
            .put("error", "In-app browser inspection timed out after ${INSPECT_OUTER_TIMEOUT_MS}ms.")
    }

    private fun errorJson(snapshot: InAppBrowserPageState, message: String): JSONObject {
        return JSONObject()
            .put("status", "error")
            .put("url", snapshot.url)
            .put("title", snapshot.title)
            .put("visibleText", "")
            .put("snapshotIncluded", false)
            .put("error", message)
    }

    /**
     * Safely inspects the currently attached embedded [WebView] within a 5s outer budget and 3s
     * main-thread JS evaluation timeout, capping visible text at 16,000 characters and optionally
     * JPEG-encoding a downscaled (`maxWidth = 720px`, quality `70`) viewport snapshot off-main.
     */
    suspend fun inspectCurrentPage(includeSnapshot: Boolean = false): JSONObject {
        val stateSnapshot = _pageState.value
        pageInspectionOverrideForTest?.let { overrideInspector ->
            return try {
                withTimeoutOrNull(INSPECT_OUTER_TIMEOUT_MS) {
                    overrideInspector(includeSnapshot)
                } ?: timeoutJson(_pageState.value)
            } catch (ce: CancellationException) {
                if (!currentCoroutineContext().isActive) throw ce
                errorJson(_pageState.value, ce.message ?: "In-app browser inspection cancelled.")
            } catch (e: Exception) {
                errorJson(_pageState.value, e.localizedMessage ?: e.message ?: "In-app browser inspection failed.")
            }
        }

        return try {
            withTimeoutOrNull(INSPECT_OUTER_TIMEOUT_MS) {
                val webView = webViewWeakRef?.get()
                if (webView == null) {
                    return@withTimeoutOrNull JSONObject()
                        .put("status", "closed")
                        .put("url", stateSnapshot.url)
                        .put("title", stateSnapshot.title)
                        .put("visibleText", "")
                        .put("snapshotIncluded", false)
                        .put("error", "No embedded in-app browser page is currently open.")
                }

                val rawJsResultDeferred = CompletableDeferred<String>()
                val liveMetadata = withContext(Dispatchers.Main.immediate) {
                    val liveUrl = webView.url?.takeIf { it.isNotBlank() } ?: _pageState.value.url
                    val liveTitle = webView.title?.takeIf { it.isNotBlank() } ?: _pageState.value.title
                    updatePageMetadata(url = liveUrl, title = liveTitle)

                    // Trigger async JS evaluation with zero string parsing on the UI thread
                    try {
                        webView.evaluateJavascript(
                            "(function(){ return document.body ? document.body.innerText : ''; })();"
                        ) { rawValue ->
                            rawJsResultDeferred.complete(rawValue ?: "")
                        }
                    } catch (_: Throwable) {
                        rawJsResultDeferred.complete("")
                    }
                    liveUrl to liveTitle
                }

                var jsTimedOut = false
                val rawJsPayload = withTimeoutOrNull(INSPECT_JS_MAIN_TIMEOUT_MS) {
                    rawJsResultDeferred.await()
                } ?: run {
                    jsTimedOut = true
                    ""
                }

                // Offload DOM JSON unescaping and text capping strictly to Dispatchers.Default
                val (cappedText, wasTruncated) = withContext(Dispatchers.Default) {
                    val extracted = unescapeEvaluateJavascriptResult(rawJsPayload)
                    extracted.take(MAX_VISIBLE_TEXT_CHARS) to (extracted.length > MAX_VISIBLE_TEXT_CHARS)
                }

                val capturedBitmap = if (includeSnapshot) {
                    captureViewportBitmapAsync(webView)
                } else {
                    null
                }

                val mainCapture = BrowserMainCapture(
                    url = liveMetadata.first,
                    title = liveMetadata.second,
                    visibleText = cappedText,
                    wasTruncated = wasTruncated,
                    bitmap = capturedBitmap
                )

                // Offload JPEG encoding, Base64 conversion, and JSON response assembly to Dispatchers.Default
                withContext(Dispatchers.Default) {
                    var encodedBase64: String? = null
                    var snapW = 0
                    var snapH = 0
                    val rawBitmap = mainCapture.bitmap
                    if (rawBitmap != null) {
                        snapW = rawBitmap.width
                        snapH = rawBitmap.height
                        encodedBase64 = try {
                            encodeBitmapToJpegBase64(rawBitmap, SNAPSHOT_JPEG_QUALITY)
                        } catch (_: Exception) {
                            null
                        } finally {
                            if (!rawBitmap.isRecycled) {
                                rawBitmap.recycle()
                            }
                        }
                    }

                    JSONObject()
                        .put("status", if (jsTimedOut) "partial_timeout" else "ok")
                        .put("url", mainCapture.url)
                        .put("title", mainCapture.title)
                        .put("visibleText", mainCapture.visibleText)
                        .put("truncated", mainCapture.wasTruncated)
                        .put("snapshotIncluded", encodedBase64 != null)
                        .apply {
                            if (encodedBase64 != null) {
                                put("snapshotMimeType", "image/jpeg")
                                put("snapshotWidth", snapW)
                                put("snapshotHeight", snapH)
                                put("snapshotBase64", encodedBase64)
                            }
                        }
                }
            } ?: timeoutJson(_pageState.value)
        } catch (ce: CancellationException) {
            if (!currentCoroutineContext().isActive) throw ce
            errorJson(_pageState.value, ce.message ?: "In-app browser inspection cancelled.")
        } catch (e: Exception) {
            Log.w(TAG, "inspectCurrentPage failed: ${e.message}", e)
            errorJson(_pageState.value, e.localizedMessage ?: e.message ?: "In-app browser inspection failed.")
        }
    }

    /**
     * Builds a clean `[PAGE VISION CONTEXT]` prompt snippet suitable for prefilling the composer
     * without auto-sending.
     */
    fun buildPageVisionPrefill(
        inspectionJson: JSONObject?,
        fallbackUrl: String,
        fallbackTitle: String
    ): String {
        val resolvedTitle = inspectionJson?.optString("title", "")?.trim().orEmpty()
            .ifBlank { fallbackTitle.trim().ifBlank { "Web Page" } }
        val resolvedUrl = inspectionJson?.optString("url", "")?.trim().orEmpty()
            .ifBlank { fallbackUrl.trim() }
        val rawVisible = inspectionJson?.optString("visibleText", "")?.trim().orEmpty()
        val normalizedExcerpt = rawVisible
            .replace(Regex("[ \\t\\x0B\\f\\r]+"), " ")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
            .take(3_600)

        return buildString {
            appendLine("[PAGE VISION CONTEXT]")
            appendLine("Title: $resolvedTitle")
            if (resolvedUrl.isNotBlank()) {
                appendLine("URL: $resolvedUrl")
            }
            if (normalizedExcerpt.isNotBlank()) {
                appendLine("Visible Content:")
                appendLine(normalizedExcerpt)
            } else {
                appendLine("Visible Content: (No readable page text captured; offline cache or dynamic canvas.)")
            }
            append("[/PAGE VISION CONTEXT]\n\nPlease review this page:")
        }
    }

    /**
     * Offloads Page Vision regex normalization and excerpt formatting strictly to [Dispatchers.Default]
     * so invoking page inspection from Compose never stutters the main looper.
     */
    suspend fun buildPageVisionPrefillAsync(
        inspectionJson: JSONObject?,
        fallbackUrl: String,
        fallbackTitle: String
    ): String = withContext(Dispatchers.Default) {
        buildPageVisionPrefill(
            inspectionJson = inspectionJson,
            fallbackUrl = fallbackUrl,
            fallbackTitle = fallbackTitle
        )
    }

    fun extractDomainRoot(hostOrUrl: String?): String {
        if (hostOrUrl.isNullOrBlank()) return ""
        val host = if (hostOrUrl.contains("://")) {
            runCatching { android.net.Uri.parse(hostOrUrl).host.orEmpty() }.getOrDefault("")
        } else {
            hostOrUrl
        }.trim().lowercase()
        if (host.isEmpty()) return ""
        val parts = host.split('.').filter { it.isNotBlank() }
        return if (parts.size >= 2) {
            "${parts[parts.size - 2]}.${parts[parts.size - 1]}"
        } else {
            host
        }
    }
}
