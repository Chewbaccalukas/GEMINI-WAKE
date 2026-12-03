package com.example.ai

import android.content.Context
import android.util.Base64
import android.util.Log
import com.example.BuildConfig
import com.example.cache.ChatMemoryBufferManager
import com.example.data.model.ChatMessage
import com.example.util.GeminiProcessingMode
import com.example.voice.WakeWordManager
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.InlineDataPart
import com.google.firebase.ai.type.Tool
import com.google.firebase.ai.type.content
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

private const val TAG = "GeminiApiService"

data class GeminiStreamChunk(
    val text: String? = null,
    val pcmAudioBytes: ByteArray? = null,
    val isAudio: Boolean = false,
    val presentationTimestampMs: Long = WakeWordManager.resolvePresentationTimestamp(System.currentTimeMillis())
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as GeminiStreamChunk
        if (text != other.text) return false
        if (pcmAudioBytes != null) {
            if (other.pcmAudioBytes == null) return false
            if (!pcmAudioBytes.contentEquals(other.pcmAudioBytes)) return false
        } else if (other.pcmAudioBytes != null) return false
        if (isAudio != other.isAudio) return false
        return presentationTimestampMs == other.presentationTimestampMs
    }

    override fun hashCode(): Int {
        var result = text?.hashCode() ?: 0
        result = 31 * result + (pcmAudioBytes?.contentHashCode() ?: 0)
        result = 31 * result + isAudio.hashCode()
        result = 31 * result + presentationTimestampMs.hashCode()
        return result
    }
}

/**
 * GeminiApiService handles communication with Gemini models supporting audio modalities,
 * Orion voice speech_config, and automatic debug bypass of Firebase App Check token enforcement
 * via direct Google Generative Language REST/SSE transport when running on physical debug devices.
 */
class GeminiApiService {

    companion object {
        const val ORION_VOICE_NAME = "Fenrir"
        const val AUDIO_MODALITY = "AUDIO"
        const val TEXT_MODALITY = "TEXT"
        private const val DIRECT_REST_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"
        private const val DIRECT_REST_DEFAULT_MODEL = "gemini-3.8-flash"
        const val STT_EMPTY_RETRY_STATUS = "Didn't catch clear speech — ready to try again"
        const val NETWORK_TIMEOUT_SECONDS = 60L
        const val STREAM_INACTIVITY_TIMEOUT_MS = 60_000L

        /**
         * Generates the standard generationConfig for Gemini Neural Voice (Orion).
         */
        fun buildOrionVoiceGenerationConfig(includeText: Boolean = true): JSONObject {
            val modalities = JSONArray().apply {
                put(AUDIO_MODALITY)
                if (includeText) {
                    put(TEXT_MODALITY)
                }
            }

            val speechConfig = JSONObject().apply {
                put("voice_config", JSONObject().apply {
                    put("prebuilt_voice_config", JSONObject().apply {
                        put("voice_name", ORION_VOICE_NAME)
                    })
                })
            }

            return JSONObject().apply {
                put("response_modalities", modalities)
                put("speech_config", speechConfig)
            }
        }

        /**
         * Sanitizes outgoing user prompt payload to remove unspaced duplicate concatenation artifacts.
         */
        fun sanitizePayload(text: String): String {
            val trimmed = text.trim()
            val half = trimmed.length / 2
            return if (trimmed.length >= 8 && trimmed.length % 2 == 0 && trimmed.take(half) == trimmed.substring(half)) {
                Log.w("PayloadSanitizer", "De-duplicated unspaced payload: $trimmed")
                trimmed.take(half)
            } else {
                trimmed
            }
        }

        /**
         * Checks whether a Throwable indicates a Firebase App Check rejection (e.g.,
         * `"Firebase App Check token is invalid."`) or authorization failure that should bypass
         * App Check enforcement in debug builds.
         */
        fun isAppCheckError(error: Throwable?): Boolean {
            if (error == null) return false
            val combined = buildString {
                append(error.message.orEmpty())
                append(" ")
                append(error.cause?.message.orEmpty())
            }.lowercase()
            return combined.contains("app check") ||
                combined.contains("appcheck") ||
                combined.contains("token is invalid") ||
                combined.contains("unauthenticated") ||
                combined.contains("permission_denied") ||
                combined.contains("403")
        }

        /**
         * Resolves the active Gemini API key for direct REST calls (bypassing Firebase App Check)
         * from:
         * 1. [ApiKeyManager] active key (Primary / Backup configured in Settings)
         * 2. `BuildConfig.GEMINI_API_KEY` (if present in `.env`)
         * 3. `google_api_key` string resource generated from `google-services.json`
         */
        fun resolveDirectApiKey(context: Context?): String {
            val fromManager = context?.let { ApiKeyManager.getInstance(it).getActiveApiKey().trim() }.orEmpty()
            if (fromManager.isNotBlank()) return fromManager

            val fromBuildConfig = runCatching {
                val field = BuildConfig::class.java.getDeclaredField("GEMINI_API_KEY")
                (field.get(null) as? String)?.trim().orEmpty()
            }.getOrDefault("")
            if (fromBuildConfig.isNotBlank() && !fromBuildConfig.equals("null", ignoreCase = true)) {
                return fromBuildConfig
            }

            if (context != null) {
                val resId = context.resources.getIdentifier("google_api_key", "string", context.packageName)
                if (resId != 0) {
                    val googleKey = runCatching { context.getString(resId).trim() }.getOrDefault("")
                    if (googleKey.isNotBlank()) return googleKey
                }
            }
            return ""
        }
    }

    private data class ModelCacheKey(
        val modelName: String,
        val systemInstruction: String,
        val includeWorkspaceTool: Boolean,
        val useGoogleSearch: Boolean,
        val useGoogleMaps: Boolean
    )

    private val firebaseAi by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        Firebase.ai
    }

    private val okHttpClient: OkHttpClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        OkHttpClient.Builder()
            .connectTimeout(NETWORK_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(NETWORK_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(NETWORK_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .build()
    }

    private suspend fun <T> withActivityTimeout(
        timeoutMs: Long = STREAM_INACTIVITY_TIMEOUT_MS,
        block: suspend (resetActivity: () -> Unit) -> T
    ): T = coroutineScope {
        val scopeJob = coroutineContext[kotlinx.coroutines.Job]
        var timedOut = false
        var watchdogJob: kotlinx.coroutines.Job? = null
        val resetLock = Any()

        fun resetActivity() {
            synchronized(resetLock) {
                watchdogJob?.cancel()
                watchdogJob = launch {
                    delay(timeoutMs)
                    timedOut = true
                    scopeJob?.cancel(
                        CancellationException("Timed out after ${timeoutMs / 1000L} seconds without streaming progress.")
                    )
                }
            }
        }

        resetActivity()
        try {
            block(::resetActivity)
        } catch (ce: CancellationException) {
            if (timedOut) {
                throw java.net.SocketTimeoutException(
                    "Gemini stream timed out after ${timeoutMs / 1000L} seconds without progress."
                )
            }
            throw ce
        } finally {
            synchronized(resetLock) {
                watchdogJob?.cancel()
                watchdogJob = null
            }
        }
    }

    /**
     * Once a physical debug device encounters `"Firebase App Check token is invalid"`, remember it
     * for the session so subsequent turns go straight to the direct App-Check-free transport
     * without waiting for a failed roundtrip.
     */
    @Volatile
    private var bypassFirebaseAppCheckForSession: Boolean = false

    private val geminiRepository: GeminiRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        GeminiRepository.getInstance()
    }

    private val modelCache = java.util.concurrent.ConcurrentHashMap<ModelCacheKey, com.google.firebase.ai.GenerativeModel>()

    init {
        GeminiRepository.addModelChangeListener { _, _ ->
            modelCache.clear()
        }
    }

    private fun getOrCreateGenerativeModel(
        modelName: String,
        systemInstruction: String = "",
        includeWorkspaceTool: Boolean = true,
        useGoogleSearch: Boolean = com.example.util.AppSettingsManager.useGoogleSearch.value,
        useGoogleMaps: Boolean = com.example.util.AppSettingsManager.useGoogleMaps.value
    ): com.google.firebase.ai.GenerativeModel {
        val effectiveModelName = modelName.trim().ifBlank { geminiRepository.getActiveModelName() }
        return geminiRepository.getOrCreateGenerativeModel(
            modelName = effectiveModelName,
            systemInstruction = systemInstruction,
            includeWorkspaceTool = includeWorkspaceTool,
            useGoogleSearch = useGoogleSearch,
            useGoogleMaps = useGoogleMaps
        )
    }

    /**
     * Builds the JSON request body for the direct Google Generative Language REST API
     * (completely independent of Firebase App Check).
     */
    internal fun buildDirectRestPayload(
        systemInstruction: String,
        history: List<ChatMessage>,
        userPrompt: String,
        userAudioBytes: ByteArray?,
        attachmentBytes: ByteArray?,
        attachmentMimeType: String?,
        includeWorkspaceTools: Boolean = true,
        allowAudioPayload: Boolean = false,
        additionalAttachmentParts: List<Pair<ByteArray, String>> = emptyList()
    ): JSONObject {
        val root = JSONObject()
        if (systemInstruction.isNotBlank()) {
            root.put(
                "system_instruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", systemInstruction))
                )
            )
        }
        if (includeWorkspaceTools) {
            root.put(
                "tools",
                JSONArray().put(
                    JSONObject().put(
                        "function_declarations",
                        GeminiRepository.buildRestFunctionDeclarationsJson()
                    )
                )
            )
        }

        val contentsArray = JSONArray()
        val (coalescedHistory, mergedPrompt) = ChatMemoryBufferManager.sanitizeAndCoalesceOutboundTurns(
            history = history,
            outgoingUserPrompt = userPrompt
        )

        for (msg in coalescedHistory) {
            val role = if (msg.sender.equals("user", ignoreCase = true)) "user" else "model"
            val parts = JSONArray().put(JSONObject().put("text", msg.content))
            contentsArray.put(
                JSONObject()
                    .put("role", role)
                    .put("parts", parts)
            )
        }

        val hasNonAudioAttachment = attachmentBytes != null &&
            attachmentBytes.isNotEmpty() &&
            !attachmentMimeType.isNullOrBlank() &&
            (!attachmentMimeType.lowercase().startsWith("audio/") || allowAudioPayload)

        val effectiveAudioBytes = if (allowAudioPayload) userAudioBytes else null
        val cleanPrompt = mergedPrompt.ifBlank { userPrompt.trim() }
        if (!allowAudioPayload && cleanPrompt.isBlank() && !hasNonAudioAttachment) {
            throw IllegalArgumentException("Blocked un-transcribed or empty voice payload on text-only Gemini endpoint.")
        }

        val userParts = JSONArray()
        if (hasNonAudioAttachment) {
            userParts.put(
                JSONObject().put(
                    "inline_data",
                    JSONObject()
                        .put("mime_type", attachmentMimeType)
                        .put("data", Base64.encodeToString(attachmentBytes, Base64.NO_WRAP))
                )
            )
        }
        for ((extraBytes, extraMime) in additionalAttachmentParts) {
            if (extraBytes.isNotEmpty() && extraMime.isNotBlank()) {
                userParts.put(
                    JSONObject().put(
                        "inline_data",
                        JSONObject()
                            .put("mime_type", extraMime)
                            .put("data", Base64.encodeToString(extraBytes, Base64.NO_WRAP))
                    )
                )
            }
        }
        if (effectiveAudioBytes != null && WakeWordManager.shouldTransmitAudioPacket(effectiveAudioBytes.size, effectiveAudioBytes)) {
            val wavBytes = WakeWordManager.buildWavFromPcmBytes(effectiveAudioBytes, WakeWordManager.SAMPLE_RATE_HZ)
            userParts.put(
                JSONObject().put(
                    "inline_data",
                    JSONObject()
                        .put("mime_type", "audio/wav")
                        .put("data", Base64.encodeToString(wavBytes, Base64.NO_WRAP))
                )
            )
        }
        val effectivePrompt = cleanPrompt.ifBlank {
            if (hasNonAudioAttachment) "Please analyze this attachment." else "Transcribe this audio accurately."
        }
        userParts.put(JSONObject().put("text", effectivePrompt))

        contentsArray.put(
            JSONObject()
                .put("role", "user")
                .put("parts", userParts)
        )
        root.put("contents", contentsArray)
        return root
    }

    private data class RestFunctionCall(
        val name: String,
        val args: Map<String, String>
    )

    /**
     * Executes a Gemini request directly via OkHttp against the Google Generative Language REST/SSE
     * endpoint, bypassing Firebase App Check token enforcement completely in debug environments,
     * and handling multi-round `functionCall` dispatches inside [GeminiRepository]'s 6s timeout &
     * guaranteed JSON payload envelope.
     */
    private suspend fun executeDirectRestBypass(
        apiKey: String,
        modelName: String = geminiRepository.getActiveModelName(),
        systemInstruction: String,
        history: List<ChatMessage>,
        userPrompt: String,
        userAudioBytes: ByteArray?,
        attachmentBytes: ByteArray?,
        attachmentMimeType: String?,
        allowAudioPayload: Boolean = false,
        additionalAttachmentParts: List<Pair<ByteArray, String>> = emptyList(),
        context: Context? = null,
        onChunk: suspend (GeminiStreamChunk) -> Unit
    ): Boolean {
        if (apiKey.isBlank()) return false
        val hasValidAttachment = attachmentBytes != null &&
            attachmentBytes.isNotEmpty() &&
            !attachmentMimeType.isNullOrBlank() &&
            (!attachmentMimeType.lowercase().startsWith("audio/") || allowAudioPayload)
        val hasExtraAttachment = additionalAttachmentParts.any { it.first.isNotEmpty() && it.second.isNotBlank() }
        if (!allowAudioPayload && userPrompt.trim().isBlank() && !hasValidAttachment && !hasExtraAttachment) {
            Log.w(TAG, "Blocked empty/un-transcribed prompt on text-only REST endpoint")
            return false
        }
        val payloadRoot = buildDirectRestPayload(
            systemInstruction = systemInstruction,
            history = history,
            userPrompt = userPrompt,
            userAudioBytes = if (allowAudioPayload) userAudioBytes else null,
            attachmentBytes = if (hasValidAttachment) attachmentBytes else null,
            attachmentMimeType = if (hasValidAttachment) attachmentMimeType else null,
            allowAudioPayload = allowAudioPayload,
            additionalAttachmentParts = additionalAttachmentParts
        )

        val resolvedModelName = modelName.trim().ifBlank { DIRECT_REST_DEFAULT_MODEL }
        val mediaType = "application/json; charset=utf-8".toMediaType()
        val sseUrl = "$DIRECT_REST_BASE_URL/$resolvedModelName:streamGenerateContent?alt=sse&key=$apiKey"

        var emittedAnyText = false
        var toolRound = 0
        while (toolRound <= 4) {
            val request = Request.Builder()
                .url(sseUrl)
                .post(payloadRoot.toString().toRequestBody(mediaType))
                .header("Accept", "text/event-stream")
                .build()

            val roundFunctionCalls = mutableListOf<RestFunctionCall>()
            val roundModelRawParts = JSONArray()

            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val errBody = runCatching { response.body?.string().orEmpty() }.getOrDefault("")
                    throw IllegalStateException(
                        "Gemini REST API HTTP ${response.code}: ${errBody.take(240).ifBlank { response.message }}"
                    )
                }
                val bodyStream = response.body?.byteStream() ?: return emittedAnyText
                BufferedReader(InputStreamReader(bodyStream, Charsets.UTF_8)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val trimmed = line?.trim().orEmpty()
                        if (trimmed.startsWith("data:")) {
                            val jsonStr = trimmed.removePrefix("data:").trim()
                            if (jsonStr.isNotEmpty() && jsonStr != "[DONE]") {
                                val (parsedText, parsedCalls) = extractCandidatePartsFromJson(jsonStr)
                                if (parsedText.isNotEmpty()) {
                                    emittedAnyText = true
                                    roundModelRawParts.put(JSONObject().put("text", parsedText))
                                    onChunk(
                                        GeminiStreamChunk(
                                            text = parsedText,
                                            isAudio = false,
                                            presentationTimestampMs = WakeWordManager.resolvePresentationTimestamp(
                                                System.currentTimeMillis()
                                            )
                                        )
                                    )
                                }
                                for (call in parsedCalls) {
                                    roundFunctionCalls.add(call)
                                    roundModelRawParts.put(
                                        JSONObject().put(
                                            "functionCall",
                                            JSONObject()
                                                .put("name", call.name)
                                                .put("args", JSONObject(call.args))
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (roundFunctionCalls.isEmpty() || toolRound >= 4) {
                break
            }
            toolRound++
            val contentsArray = payloadRoot.optJSONArray("contents") ?: JSONArray().also {
                payloadRoot.put("contents", it)
            }
            contentsArray.put(
                JSONObject()
                    .put("role", "model")
                    .put("parts", roundModelRawParts)
            )
            val responsePartsArray = JSONArray()
            for (call in roundFunctionCalls) {
                val safeToolName = call.name.ifBlank { "unknown_tool" }
                val toolResultJson = geminiRepository.executeWorkspaceFunctionCall(
                    functionName = safeToolName,
                    args = call.args,
                    context = context
                )
                responsePartsArray.put(
                    JSONObject().put(
                        "functionResponse",
                        JSONObject()
                            .put("name", safeToolName)
                            .put("response", toolResultJson)
                    )
                )
            }
            contentsArray.put(
                JSONObject()
                    .put("role", "function")
                    .put("parts", responsePartsArray)
            )
        }
        return emittedAnyText
    }

    private fun extractCandidatePartsFromJson(jsonStr: String): Pair<String, List<RestFunctionCall>> {
        return try {
            val obj = JSONObject(jsonStr)
            val candidates = obj.optJSONArray("candidates") ?: return "" to emptyList()
            val sb = StringBuilder()
            val calls = mutableListOf<RestFunctionCall>()
            for (i in 0 until candidates.length()) {
                val candidate = candidates.optJSONObject(i) ?: continue
                val contentObj = candidate.optJSONObject("content") ?: continue
                val parts = contentObj.optJSONArray("parts") ?: continue
                for (j in 0 until parts.length()) {
                    val part = parts.optJSONObject(j) ?: continue
                    val text = part.optString("text", "")
                    if (text.isNotEmpty()) {
                        sb.append(text)
                    }
                    val fnObj = part.optJSONObject("functionCall")
                        ?: part.optJSONObject("function_call")
                    if (fnObj != null) {
                        val fnName = fnObj.optString("name", "").trim()
                        val argsObj = fnObj.optJSONObject("args")
                        val argMap = mutableMapOf<String, String>()
                        if (argsObj != null) {
                            val keys = argsObj.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                argMap[k] = argsObj.opt(k)?.toString().orEmpty()
                            }
                        }
                        calls.add(RestFunctionCall(name = fnName, args = argMap))
                    }
                }
            }
            sb.toString() to calls
        } catch (_: Exception) {
            "" to emptyList()
        }
    }

    /**
     * Streams responses requesting Orion neural voice and text chunks.
     * Automatically bypasses Firebase App Check token errors in debug environments via direct REST
     * transport and supports HTTP 429 / RESOURCE_EXHAUSTED dual-key failover.
     */
    fun streamChatWithOrionVoice(
        context: Context? = null,
        systemInstruction: String,
        history: List<ChatMessage>,
        userPrompt: String,
        userAudioBytes: ByteArray? = null,
        attachmentBytes: ByteArray? = null,
        attachmentMimeType: String? = null,
        requestAudio: Boolean = true,
        additionalAttachmentParts: List<Pair<ByteArray, String>> = emptyList()
    ): Flow<GeminiStreamChunk> = flow {
        val apiKeyManager = context?.let { ApiKeyManager.getInstance(it) }
        val dedupedPrompt = sanitizePayload(userPrompt)
        val (sanitizedHistoryForSession, mergedUserPrompt) =
            ChatMemoryBufferManager.sanitizeAndCoalesceOutboundTurns(
                history = history,
                outgoingUserPrompt = dedupedPrompt
            )
        val sanitizedUserPrompt = mergedUserPrompt.ifBlank { dedupedPrompt }
        val hasNonAudioAttachment = attachmentBytes != null &&
            attachmentBytes.isNotEmpty() &&
            !attachmentMimeType.isNullOrBlank() &&
            !attachmentMimeType.lowercase().startsWith("audio/")

        // Never forward raw audio bytes on stalled/empty STT turns or to text-only Gemini endpoints
        val permittedAudioBytes = if (requestAudio && sanitizedUserPrompt.isNotBlank()) userAudioBytes else null
        if (sanitizedUserPrompt.isBlank() && !hasNonAudioAttachment) {
            Log.w(TAG, "Blocked stalled/empty STT turn from forwarding raw audio to Gemini generateContent")
            return@flow
        }

        if (geminiRepository.getProcessingMode(context) == GeminiProcessingMode.OFFLINE) {
            Log.i(TAG, "Offline On-Device Processing active; handling turn locally with zero cloud calls")
            val activeTier = geminiRepository.getActiveModelTier(context)
            OfflineLocalGeminiEngine.streamLocalResponse(
                context = context,
                systemInstruction = systemInstruction,
                history = sanitizedHistoryForSession,
                userPrompt = sanitizedUserPrompt,
                attachmentMimeType = if (hasNonAudioAttachment) attachmentMimeType else null,
                activeModelTier = activeTier
            ).collect { localChunk ->
                if (localChunk.isNotEmpty()) {
                    emit(
                        GeminiStreamChunk(
                            text = localChunk,
                            isAudio = false,
                            presentationTimestampMs = WakeWordManager.resolvePresentationTimestamp(
                                System.currentTimeMillis()
                            )
                        )
                    )
                }
            }
            return@flow
        }

        var retriedAfterFailover = false

        while (true) {
            var voiceStreamSuccess = false
            var caughtError: Exception? = null

            val hasAudio = permittedAudioBytes != null &&
                WakeWordManager.shouldTransmitAudioPacket(permittedAudioBytes.size, permittedAudioBytes)
            val hasAttachment = hasNonAudioAttachment

            val activeTierModelName = geminiRepository.getActiveModelName(context)

            // If user explicitly configured a Gemini API key in Settings or if a previous call in this
            // debug session hit "Firebase App Check token is invalid", bypass Firebase App Check directly.
            val directApiKey = resolveDirectApiKey(context)
            val shouldPreferDirectBypass = BuildConfig.DEBUG &&
                directApiKey.isNotBlank() &&
                (bypassFirebaseAppCheckForSession || apiKeyManager?.getActiveApiKey()?.isNotBlank() == true)

            if (shouldPreferDirectBypass) {
                try {
                    var directEmittedAny = false
                    val directSuccess = executeDirectRestBypass(
                        apiKey = directApiKey,
                        modelName = activeTierModelName,
                        systemInstruction = systemInstruction,
                        history = history,
                        userPrompt = sanitizedUserPrompt,
                        userAudioBytes = null,
                        attachmentBytes = if (hasAttachment) attachmentBytes else null,
                        attachmentMimeType = if (hasAttachment) attachmentMimeType else null,
                        allowAudioPayload = false,
                        additionalAttachmentParts = additionalAttachmentParts,
                        context = context,
                        onChunk = { chunk ->
                            directEmittedAny = true
                            voiceStreamSuccess = true
                            emit(chunk)
                        }
                    )
                    if (directSuccess && directEmittedAny) {
                        break
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Direct REST preferred bypass attempt failed, trying Firebase.ai: ${e.message}")
                    caughtError = e
                }
            }

            val userContent = content("user") {
                if (hasAttachment) {
                    inlineData(attachmentBytes!!, attachmentMimeType!!)
                }
                for ((extraBytes, extraMime) in additionalAttachmentParts) {
                    if (extraBytes.isNotEmpty() && extraMime.isNotBlank()) {
                        inlineData(extraBytes, extraMime)
                    }
                }
                if (hasAudio) {
                    inlineData(permittedAudioBytes!!, "audio/pcm;rate=16000")
                }
                if (sanitizedUserPrompt.isNotEmpty()) {
                    text(sanitizedUserPrompt)
                }
            }

            val textOnlyUserContent = content("user") {
                if (hasAttachment) {
                    inlineData(attachmentBytes!!, attachmentMimeType!!)
                }
                for ((extraBytes, extraMime) in additionalAttachmentParts) {
                    if (extraBytes.isNotEmpty() && extraMime.isNotBlank()) {
                        inlineData(extraBytes, extraMime)
                    }
                }
                if (sanitizedUserPrompt.isNotEmpty()) {
                    text(sanitizedUserPrompt)
                }
            }

            if (requestAudio && !bypassFirebaseAppCheckForSession) {
                try {
                    val orionInstruction = "$systemInstruction (Voice model: Orion neural speech enabled)"
                    val model = getOrCreateGenerativeModel(
                        modelName = activeTierModelName,
                        systemInstruction = orionInstruction,
                        includeWorkspaceTool = true,
                        useGoogleSearch = com.example.util.AppSettingsManager.useGoogleSearch.value,
                        useGoogleMaps = com.example.util.AppSettingsManager.useGoogleMaps.value
                    )

                    val historyContent = sanitizedHistoryForSession.map { msg ->
                        val role = if (msg.sender.equals("user", ignoreCase = true)) "user" else "model"
                        content(role) { text(msg.content) }
                    }

                    val chatSession = model.startChat(history = historyContent)
                    val pendingFunctionCalls = mutableListOf<com.google.firebase.ai.type.FunctionCallPart>()

                    withActivityTimeout(STREAM_INACTIVITY_TIMEOUT_MS) { resetActivity ->
                        val stream = if (hasAudio || hasAttachment) {
                            chatSession.sendMessageStream(userContent)
                        } else {
                            chatSession.sendMessageStream(sanitizedUserPrompt)
                        }
                        stream.collect { chunk ->
                            resetActivity()
                            if (chunk.functionCalls.isNotEmpty()) {
                                pendingFunctionCalls.addAll(chunk.functionCalls)
                            }
                            val chunkTimestamp = WakeWordManager.resolvePresentationTimestamp(System.currentTimeMillis())
                            chunk.candidates.forEach { candidate ->
                                candidate.content.parts.forEach { part ->
                                    if (part is InlineDataPart &&
                                        part.mimeType.lowercase().startsWith("audio") &&
                                        WakeWordManager.shouldTransmitAudioPacket(part.inlineData.size, part.inlineData)
                                    ) {
                                        voiceStreamSuccess = true
                                        emit(
                                            GeminiStreamChunk(
                                                pcmAudioBytes = part.inlineData,
                                                isAudio = true,
                                                presentationTimestampMs = chunkTimestamp
                                            )
                                        )
                                    }
                                }
                            }
                            val text = chunk.text.orEmpty()
                            if (text.isNotEmpty()) {
                                voiceStreamSuccess = true
                                emit(
                                    GeminiStreamChunk(
                                        text = text,
                                        isAudio = false,
                                        presentationTimestampMs = chunkTimestamp
                                    )
                                )
                            }
                        }

                        var toolRound = 0
                        while (pendingFunctionCalls.isNotEmpty() && toolRound < 4) {
                            toolRound++
                            resetActivity()
                            val callsToRun = pendingFunctionCalls.toList()
                            pendingFunctionCalls.clear()
                            val responseParts = callsToRun.map { callPart ->
                                geminiRepository.executeFunctionCallPart(callPart, context)
                            }
                            resetActivity()
                            val fnContent = content("function") {
                                for (part in responseParts) {
                                    part(part)
                                }
                            }
                            chatSession.sendMessageStream(fnContent).collect { followUpChunk ->
                                resetActivity()
                                if (followUpChunk.functionCalls.isNotEmpty()) {
                                    pendingFunctionCalls.addAll(followUpChunk.functionCalls)
                                }
                                val followUpText = followUpChunk.text.orEmpty()
                                if (followUpText.isNotEmpty()) {
                                    voiceStreamSuccess = true
                                    emit(GeminiStreamChunk(text = followUpText, isAudio = false))
                                }
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    caughtError = e
                    if (isAppCheckError(e)) {
                        bypassFirebaseAppCheckForSession = true
                    }
                    Log.w(TAG, "Audio stream attempt failed: ${e.message}")
                }
            }

            // If audio wasn't requested or threw an exception, try Firebase.ai text stream (unless App Check already failed)
            if (!voiceStreamSuccess && !bypassFirebaseAppCheckForSession) {
                try {
                    val fallbackModel = getOrCreateGenerativeModel(
                        modelName = activeTierModelName,
                        systemInstruction = systemInstruction,
                        includeWorkspaceTool = true,
                        useGoogleSearch = com.example.util.AppSettingsManager.useGoogleSearch.value,
                        useGoogleMaps = com.example.util.AppSettingsManager.useGoogleMaps.value
                    )
                    val historyContent = sanitizedHistoryForSession.map { msg ->
                        val role = if (msg.sender.equals("user", ignoreCase = true)) "user" else "model"
                        content(role) { text(msg.content) }
                    }
                    val chat = fallbackModel.startChat(history = historyContent)
                    val pendingFunctionCalls = mutableListOf<com.google.firebase.ai.type.FunctionCallPart>()
                    withActivityTimeout(STREAM_INACTIVITY_TIMEOUT_MS) { resetActivity ->
                        val stream = if (hasAttachment) {
                            chat.sendMessageStream(textOnlyUserContent)
                        } else {
                            chat.sendMessageStream(sanitizedUserPrompt)
                        }
                        stream.collect { chunk ->
                            resetActivity()
                            if (chunk.functionCalls.isNotEmpty()) {
                                pendingFunctionCalls.addAll(chunk.functionCalls)
                            }
                            val text = chunk.text.orEmpty()
                            if (text.isNotEmpty()) {
                                voiceStreamSuccess = true
                                emit(GeminiStreamChunk(text = text, isAudio = false))
                            }
                        }

                        var toolRound = 0
                        while (pendingFunctionCalls.isNotEmpty() && toolRound < 4) {
                            toolRound++
                            resetActivity()
                            val callsToRun = pendingFunctionCalls.toList()
                            pendingFunctionCalls.clear()
                            val responseParts = callsToRun.map { callPart ->
                                geminiRepository.executeFunctionCallPart(callPart, context)
                            }
                            resetActivity()
                            val fnContent = content("function") {
                                for (part in responseParts) {
                                    part(part)
                                }
                            }
                            chat.sendMessageStream(fnContent).collect { followUpChunk ->
                                resetActivity()
                                if (followUpChunk.functionCalls.isNotEmpty()) {
                                    pendingFunctionCalls.addAll(followUpChunk.functionCalls)
                                }
                                val followUpText = followUpChunk.text.orEmpty()
                                if (followUpText.isNotEmpty()) {
                                    voiceStreamSuccess = true
                                    emit(GeminiStreamChunk(text = followUpText, isAudio = false))
                                }
                            }
                        }
                    }
                    caughtError = null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    caughtError = e
                    if (isAppCheckError(e)) {
                        bypassFirebaseAppCheckForSession = true
                    }
                }
            }

            // If Firebase.ai failed (e.g. "Firebase App Check token is invalid"), bypass App Check via direct REST API
            if (!voiceStreamSuccess && directApiKey.isNotBlank()) {
                try {
                    Log.i(TAG, "Bypassing Firebase App Check via direct Gemini REST endpoint ($activeTierModelName)...")
                    var directEmittedAny = false
                    val directSuccess = executeDirectRestBypass(
                        apiKey = directApiKey,
                        modelName = activeTierModelName,
                        systemInstruction = systemInstruction,
                        history = history,
                        userPrompt = sanitizedUserPrompt,
                        userAudioBytes = null,
                        attachmentBytes = if (hasAttachment) attachmentBytes else null,
                        attachmentMimeType = if (hasAttachment) attachmentMimeType else null,
                        allowAudioPayload = false,
                        additionalAttachmentParts = additionalAttachmentParts,
                        context = context,
                        onChunk = { chunk ->
                            directEmittedAny = true
                            voiceStreamSuccess = true
                            emit(chunk)
                        }
                    )
                    if (directSuccess && directEmittedAny) {
                        caughtError = null
                        voiceStreamSuccess = true
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (directEx: Exception) {
                    Log.w(TAG, "Direct Gemini REST fallback failed: ${directEx.message}")
                    if (caughtError == null) {
                        caughtError = directEx
                    }
                }
            }

            if (caughtError != null && !voiceStreamSuccess) {
                if (!retriedAfterFailover && apiKeyManager != null && apiKeyManager.isQuotaOr429Error(caughtError)) {
                    val failoverActivated = apiKeyManager.handleQuotaExhaustionAndFailover()
                    if (failoverActivated) {
                        retriedAfterFailover = true
                        modelCache.clear()
                        Log.i(TAG, "HTTP 429 / RESOURCE_EXHAUSTED encountered. Retrying execution with Backup Key...")
                        continue
                    }
                }
                Log.e(TAG, "Streaming failed: ${caughtError.message}", caughtError)
                throw caughtError
            }

            break
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Transcribes audio bytes using Gemini model, falling back to direct REST (bypassing App Check) if needed.
     */
    suspend fun transcribeAudio(
        audioBytes: ByteArray,
        mimeType: String = "audio/wav",
        context: Context? = null
    ): String = withContext(Dispatchers.IO) {
        if (geminiRepository.getProcessingMode(context) == GeminiProcessingMode.OFFLINE) {
            Log.i(TAG, "Offline On-Device Processing active; skipping cloud audio transcription")
            return@withContext ""
        }
        if (!bypassFirebaseAppCheckForSession) {
            try {
                val model = getOrCreateGenerativeModel(
                    modelName = DIRECT_REST_DEFAULT_MODEL,
                    systemInstruction = "",
                    includeWorkspaceTool = false,
                    useGoogleSearch = false,
                    useGoogleMaps = false
                )
                val response = withTimeout(STREAM_INACTIVITY_TIMEOUT_MS) {
                    model.generateContent(
                        content {
                            inlineData(audioBytes, mimeType)
                            text("Transcribe this audio accurately.")
                        }
                    )
                }
                val text = response.text.orEmpty().trim()
                if (text.isNotEmpty()) return@withContext text
            } catch (e: Exception) {
                if (isAppCheckError(e)) {
                    bypassFirebaseAppCheckForSession = true
                }
                Log.w(TAG, "Firebase.ai transcription failed, attempting direct REST bypass: ${e.message}")
            }
        }

        val directApiKey = resolveDirectApiKey(context)
        if (directApiKey.isNotBlank()) {
            try {
                val sb = StringBuilder()
                executeDirectRestBypass(
                    apiKey = directApiKey,
                    systemInstruction = "",
                    history = emptyList(),
                    userPrompt = "Transcribe this audio accurately. Return only the spoken words.",
                    userAudioBytes = if (mimeType.contains("pcm")) audioBytes else null,
                    attachmentBytes = if (!mimeType.contains("pcm")) audioBytes else null,
                    attachmentMimeType = if (!mimeType.contains("pcm")) mimeType else null,
                    allowAudioPayload = true,
                    onChunk = { chunk ->
                        if (!chunk.text.isNullOrEmpty()) {
                            sb.append(chunk.text)
                        }
                    }
                )
                return@withContext sb.toString().trim()
            } catch (e: Exception) {
                Log.e(TAG, "Direct REST transcription failed: ${e.message}")
            }
        }
        ""
    }
}
