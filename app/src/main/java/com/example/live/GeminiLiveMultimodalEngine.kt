package com.example.live

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.example.nexus.data.NexusWorkspaceRepository
import com.example.nexus.data.WorkspaceFileEntity
import com.example.profile.MicHardwareMutex
import com.example.voice.TextToSpeechManager
import com.example.voice.WakeWordVoiceService
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

private const val TAG = "GeminiLiveStudioEngine"

sealed interface LiveStudioUiState {
    data object Idle : LiveStudioUiState
    data class Listening(val bargeInTriggered: Boolean = false) : LiveStudioUiState
    data class Thinking(val promptPreview: String) : LiveStudioUiState
    data class Streaming(val partialReply: String) : LiveStudioUiState
    data class Speaking(val fullReply: String) : LiveStudioUiState
    data class SnappedNoteSaved(val fileName: String, val summary: String) : LiveStudioUiState
    data class Error(val message: String) : LiveStudioUiState
}

data class LiveTurnExchange(
    val id: Long = System.currentTimeMillis(),
    val userPrompt: String,
    val hasCameraFrame: Boolean,
    val modelReply: String
)

/**
 * Pillar 2: Real-Time Gemini Live Multimodal Voice & CameraX Vision Engine (`Firebase.ai` / `gemini-3.8-flash`).
 *
 * - Coordinates `MicHardwareMutex` and pauses `WakeWordVoiceService` cleanly while active so
 *   SM-N981U and Lenovo IdeaTab Gen 2 never experience dual `AudioRecord` contention.
 * - Supports instant mid-sentence TTS barge-in (`triggerBargeIn()`).
 * - Downscales CameraX frames (`<= 1024px` max edge) well below the 20MB inline limit.
 * - Provides 1-tap **Snap to Nexus Note** structured extraction via `Schema.obj`.
 */
object GeminiLiveMultimodalEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val conversationalModel by lazy {
        Firebase.ai.generativeModel("gemini-3.8-flash")
    }

    private val nexusSnapSchema by lazy {
        Schema.obj(
            properties = mapOf(
                "title" to Schema.string(description = "Concise title for the Nexus Markdown note"),
                "summary" to Schema.string(description = "One-sentence executive summary"),
                "markdownBody" to Schema.string(description = "Structured Markdown content extracted from camera frame and context"),
                "actionItems" to Schema.array(
                    items = Schema.string(),
                    description = "Concrete follow-up action items"
                )
            )
        )
    }

    private val structuredSnapModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.8-flash",
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = nexusSnapSchema
            }
        )
    }

    private val _uiState = MutableStateFlow<LiveStudioUiState>(LiveStudioUiState.Idle)
    val uiState: StateFlow<LiveStudioUiState> = _uiState.asStateFlow()

    private val _exchanges = MutableStateFlow<List<LiveTurnExchange>>(emptyList())
    val exchanges: StateFlow<List<LiveTurnExchange>> = _exchanges.asStateFlow()

    private val _isSessionActive = MutableStateFlow(false)
    val isSessionActive: StateFlow<Boolean> = _isSessionActive.asStateFlow()

    private val _isCameraEnabled = MutableStateFlow(true)
    val isCameraEnabled: StateFlow<Boolean> = _isCameraEnabled.asStateFlow()

    private var activeInferenceJob: Job? = null
    @Volatile
    private var holdsMicMutex: Boolean = false

    fun startLiveSession(context: Context): Boolean {
        WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("gemini_live_studio_open")
        holdsMicMutex = MicHardwareMutex.tryAcquire()
        _isSessionActive.value = true
        _uiState.value = LiveStudioUiState.Listening(bargeInTriggered = false)
        return holdsMicMutex
    }

    fun stopLiveSession(context: Context) {
        activeInferenceJob?.cancel()
        activeInferenceJob = null
        TextToSpeechManager.getActiveInstance()?.bargeInAndStop()
        if (holdsMicMutex) {
            MicHardwareMutex.releaseSafely()
            holdsMicMutex = false
        }
        _isSessionActive.value = false
        _uiState.value = LiveStudioUiState.Idle
        runCatching {
            WakeWordVoiceService.resumeFromForegroundIfPausedByOs(context.applicationContext)
        }
    }

    fun setCameraEnabled(enabled: Boolean) {
        _isCameraEnabled.value = enabled
    }

    /**
     * Natural mid-sentence barge-in: immediately halts TTS playback and cancels any in-flight
     * streaming generation so the user's new spoken turn takes priority without echo.
     */
    fun triggerBargeIn(): Boolean {
        val wasSpeakingOrStreaming = _uiState.value is LiveStudioUiState.Speaking ||
            _uiState.value is LiveStudioUiState.Streaming ||
            _uiState.value is LiveStudioUiState.Thinking
        activeInferenceJob?.cancel()
        activeInferenceJob = null
        TextToSpeechManager.getActiveInstance()?.bargeInAndStop()
        if (_isSessionActive.value) {
            _uiState.value = LiveStudioUiState.Listening(bargeInTriggered = wasSpeakingOrStreaming)
        }
        return wasSpeakingOrStreaming
    }

    fun downscaleFrameSafely(source: Bitmap, maxEdgePx: Int = 1024): Bitmap {
        val w = source.width
        val h = source.height
        val longest = max(w, h)
        if (longest <= maxEdgePx || longest <= 0) return source
        val scale = maxEdgePx.toFloat() / longest.toFloat()
        val targetW = (w * scale).roundToInt().coerceAtLeast(1)
        val targetH = (h * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, targetW, targetH, true)
    }

    fun submitLiveTurn(
        spokenOrTypedPrompt: String,
        cameraFrame: Bitmap?,
        speakAloud: Boolean = true
    ) {
        val cleanPrompt = spokenOrTypedPrompt.trim().ifBlank {
            if (cameraFrame != null) "Describe what you see in front of the camera concisely and highlight key details."
            else return
        }
        triggerBargeIn()
        activeInferenceJob = scope.launch {
            _uiState.value = LiveStudioUiState.Thinking(cleanPrompt)
            val safeFrame = if (_isCameraEnabled.value && cameraFrame != null) {
                downscaleFrameSafely(cameraFrame)
            } else {
                null
            }
            val accumulated = StringBuilder()
            try {
                val inputContent = content {
                    if (safeFrame != null) {
                        image(safeFrame)
                    }
                    text(
                        "You are Gemi in Live Voice & Vision Workbench mode. Keep your spoken response crisp, " +
                            "helpful, and natural (2-5 sentences unless detail is requested).\nUser: $cleanPrompt"
                    )
                }
                withTimeout(60_000L) {
                    conversationalModel.generateContentStream(inputContent).collect { chunk ->
                        val part = chunk.text.orEmpty()
                        if (part.isNotEmpty()) {
                            accumulated.append(part)
                            _uiState.value = LiveStudioUiState.Streaming(accumulated.toString())
                        }
                    }
                }
                val finalReply = accumulated.toString().trim()
                if (finalReply.isEmpty()) {
                    _uiState.value = LiveStudioUiState.Error("Gemini Live returned an empty response.")
                    return@launch
                }
                _exchanges.value = (_exchanges.value + LiveTurnExchange(
                    userPrompt = cleanPrompt,
                    hasCameraFrame = safeFrame != null,
                    modelReply = finalReply
                )).takeLast(30)
                if (speakAloud) {
                    _uiState.value = LiveStudioUiState.Speaking(finalReply)
                    withContext(Dispatchers.Main) {
                        TextToSpeechManager.getActiveInstance()?.speak(finalReply)
                    }
                } else {
                    _uiState.value = LiveStudioUiState.Listening(bargeInTriggered = false)
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Gemini Live turn timed out", e)
                _uiState.value = LiveStudioUiState.Error("Live multimodal response timed out after 60s. Tap to retry.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Gemini Live turn failed", e)
                _uiState.value = LiveStudioUiState.Error(e.localizedMessage ?: "Live multimodal inference failed.")
            }
        }
    }

    suspend fun snapFrameToNexusNote(
        cameraFrame: Bitmap?,
        customContextPrompt: String,
        nexusRepository: NexusWorkspaceRepository
    ): Result<WorkspaceFileEntity> = withContext(Dispatchers.IO) {
        val safeFrame = cameraFrame?.let { downscaleFrameSafely(it) }
        if (safeFrame == null && customContextPrompt.isBlank() && _exchanges.value.isEmpty()) {
            return@withContext Result.failure(
                IllegalArgumentException("Capture a camera frame or live turn before snapping to Nexus.")
            )
        }
        _uiState.value = LiveStudioUiState.Thinking("Extracting structured Nexus Note…")
        try {
            val recentContext = _exchanges.value.takeLast(3).joinToString("\n") {
                "User: ${it.userPrompt}\nGemi: ${it.modelReply}"
            }
            val response = withTimeout(60_000L) {
                structuredSnapModel.generateContent(
                    content {
                        if (safeFrame != null) image(safeFrame)
                        text(
                            buildString {
                                append("Extract a clean, structured Markdown workbench note from this visual/live session.\n")
                                if (customContextPrompt.isNotBlank()) {
                                    append("Focus instruction: ").append(customContextPrompt.trim()).append('\n')
                                }
                                if (recentContext.isNotBlank()) {
                                    append("Recent Live Session Transcript:\n").append(recentContext)
                                }
                            }
                        )
                    }
                )
            }
            val rawJson = response.text ?: throw IllegalStateException("Empty structured snap response.")
            val json = JSONObject(rawJson)
            val title = json.optString("title", "Live Vision Snap").trim().ifBlank { "Live Vision Snap" }
            val summary = json.optString("summary", "Captured from Gemini Live Studio").trim()
            val body = json.optString("markdownBody", "").trim()
            val actionsArr = json.optJSONArray("actionItems")
            val actions = buildList {
                if (actionsArr != null) {
                    for (i in 0 until actionsArr.length()) {
                        val item = actionsArr.optString(i).trim()
                        if (item.isNotEmpty()) add(item)
                    }
                }
            }
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
            val safeSlug = title.lowercase(Locale.US)
                .replace(Regex("[^a-z0-9]+"), "_")
                .trim('_')
                .take(36)
                .ifBlank { "live_snap" }
            val fileName = "${safeSlug}_${System.currentTimeMillis() % 10000}.md"
            val fullMarkdown = buildString {
                append("# ").append(title).append("\n\n")
                append("> **Captured:** ").append(stamp).append(" • **Summary:** ").append(summary).append("\n\n")
                append(body).append("\n\n")
                if (actions.isNotEmpty()) {
                    append("## Action Items\n")
                    actions.forEach { act -> append("- [ ] ").append(act).append('\n') }
                }
            }
            val saved = nexusRepository.saveWorkspaceFile(
                name = fileName,
                format = "md",
                content = fullMarkdown,
                tagsCsv = "live-vision,snap,workbench",
                isPinned = true,
                versionSummary = "Snapped from Gemini Live Studio"
            )
            _uiState.value = LiveStudioUiState.SnappedNoteSaved(saved.name, summary)
            Result.success(saved)
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Snap to Nexus timed out", e)
            val msg = "Snap to Nexus Note timed out after 60s."
            _uiState.value = LiveStudioUiState.Error(msg)
            Result.failure(e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Snap to Nexus failed", e)
            val msg = e.localizedMessage ?: "Failed to extract Nexus Note."
            _uiState.value = LiveStudioUiState.Error(msg)
            Result.failure(e)
        }
    }
}
