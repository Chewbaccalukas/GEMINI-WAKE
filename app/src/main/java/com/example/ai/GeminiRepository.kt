package com.example.ai

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import android.util.Log
import com.example.cache.ChatMemoryBufferManager
import com.example.data.model.ChatMessage
import com.example.game.world3d.AdventureWorldBuilderTool
import com.example.nexus.ai.NexusAssistantToolRegistry
import com.example.util.AppSettingsManager
import com.example.util.GeminiModelTier
import com.example.util.GeminiProcessingMode
import com.example.util.InAppBrowserBridge
import com.example.voice.NeuralVoiceAudioConverter
import com.example.workspace.GoogleWorkspaceClient
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.AspectRatio
import com.google.firebase.ai.type.FunctionCallPart
import com.google.firebase.ai.type.FunctionDeclaration
import com.google.firebase.ai.type.FunctionResponsePart
import com.google.firebase.ai.type.InlineDataPart
import com.google.firebase.ai.type.ImageConfig
import com.google.firebase.ai.type.ImagePart
import com.google.firebase.ai.type.ImageSize
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.Tool
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

typealias ModelTier = GeminiModelTier

/**
 * GeminiRepository manages dynamic Gemini model selection (`gemini-4-argon` for High-Thinking,
 * `gemini-3.5-flash-lite` for Low-Latency, and `gemini-3.8-flash` for Standard) and Gemini Function Calling
 * (`Tool.functionDeclarations`) for Google Workspace integrations (`search_google_drive`
 * and `read_google_doc`).
 *
 * Changing the active [GeminiModelTier] dynamically updates the active [GenerativeModel]
 * instance used for future chat messages and voice commands without requiring an app restart
 * or crashing the session.
 */
class GeminiRepository(
    private val workspaceClient: GoogleWorkspaceClient = GoogleWorkspaceClient()
) {
    private data class ModelCacheKey(
        val modelName: String,
        val systemInstruction: String,
        val includeWorkspaceTool: Boolean,
        val useGoogleSearch: Boolean,
        val useGoogleMaps: Boolean
    )

    private val modelCache = ConcurrentHashMap<ModelCacheKey, GenerativeModel>()

    @Volatile
    var activeGenerativeModel: GenerativeModel? = null
        private set

    @Volatile
    var currentConfiguredModelName: String = _activeModelName.value
        private set

    val modelTierFlow: StateFlow<GeminiModelTier>
        get() = activeModelTier

    val processingModeFlow: StateFlow<GeminiProcessingMode>
        get() = activeProcessingMode

    val activeModelNameFlow: StateFlow<String>
        get() = activeModelName

    init {
        registerInstance(this)
    }

    companion object {
        private const val TAG = "GeminiRepository"
        const val TOOL_SEARCH_GOOGLE_DRIVE = "search_google_drive"
        const val TOOL_READ_GOOGLE_DOC = "read_google_doc"
        const val TOOL_GOOGLE_SEARCH = "google_search"
        const val TOOL_GOOGLE_MAPS_LOOKUP = "google_maps_lookup"
        const val SEARCH_DRIVE_DESCRIPTION =
            "Searches the user's Google Drive for documents and files matching the search query."
        const val READ_DOC_DESCRIPTION =
            "Reads and extracts the text content of a Google Doc or Google Drive file by its fileId."

        const val MODEL_HIGH_THINKING = "gemini-4-argon"
        const val MODEL_LOW_LATENCY = "gemini-3.5-flash-lite"
        const val MODEL_STANDARD = "gemini-3.8-flash"
        const val MODEL_IMAGE_GEN = "gemini-3-pro-image"
        const val MODEL_TTS = "gemini-3.1-flash-tts-preview"
        const val TOOL_IMAGE_GENERATION = "image_generation"
        const val TOOL_GENERATE_TTS_AUDIO = "generate_tts_audio"
        const val TOOL_INSPECT_IN_APP_BROWSER = "inspect_in_app_browser"
        const val INSPECT_IN_APP_BROWSER_DESCRIPTION =
            "Reads the current URL, page title, visible text (truncated to 16,000 chars), and an optional compressed snapshot from Gemi's embedded in-app browser."
        const val TOOL_CALL_TIMEOUT_MS = 6_000L
        const val DEFAULT_MODEL_NAME = MODEL_STANDARD

        private val ttsHttpClient: OkHttpClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
            OkHttpClient.Builder()
                .connectTimeout(60, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .build()
        }

        private val _activeModelTier = MutableStateFlow(GeminiModelTier.STANDARD)
        val activeModelTier: StateFlow<GeminiModelTier> = _activeModelTier.asStateFlow()

        private val _activeProcessingMode = MutableStateFlow(GeminiProcessingMode.ONLINE)
        val activeProcessingMode: StateFlow<GeminiProcessingMode> = _activeProcessingMode.asStateFlow()

        private val _activeModelName = MutableStateFlow(MODEL_STANDARD)
        val activeModelName: StateFlow<String> = _activeModelName.asStateFlow()

        @Volatile
        var lastConfiguredModelName: String = MODEL_STANDARD
            internal set

        @Volatile
        var generativeModelFactoryOverrideForTest: ((
            modelName: String,
            systemInstruction: String,
            includeSearchTool: Boolean
        ) -> GenerativeModel)? = null

        private val activeInstances = CopyOnWriteArrayList<GeminiRepository>()
        private val modelChangeListeners = CopyOnWriteArrayList<(GeminiModelTier, String) -> Unit>()

        @Volatile
        private var sharedInstance: GeminiRepository? = null

        fun getInstance(): GeminiRepository {
            return sharedInstance ?: synchronized(this) {
                sharedInstance ?: GeminiRepository().also { sharedInstance = it }
            }
        }

        private fun registerInstance(repo: GeminiRepository) {
            if (!activeInstances.contains(repo)) {
                activeInstances.add(repo)
            }
            if (sharedInstance == null) {
                sharedInstance = repo
            }
        }

        fun addModelChangeListener(listener: (GeminiModelTier, String) -> Unit) {
            modelChangeListeners.add(listener)
        }

        fun resolveModelNameForTier(tier: GeminiModelTier): String {
            return when (tier) {
                GeminiModelTier.HIGH_THINKING -> MODEL_HIGH_THINKING
                GeminiModelTier.LOW_LATENCY -> MODEL_LOW_LATENCY
                GeminiModelTier.STANDARD -> MODEL_STANDARD
            }
        }

        /**
         * Synchronizes all [GeminiRepository] instances and listeners whenever the user
         * switches between "Add Gemini intelligence", "Enable high thinking" (`gemini-1.5-pro`),
         * and "Add low-latency responses" (`gemini-1.5-flash`).
         */
        fun onModelTierUpdated(tier: GeminiModelTier) {
            val resolvedModel = resolveModelNameForTier(tier)
            _activeModelTier.value = tier
            _activeModelName.value = resolvedModel
            lastConfiguredModelName = resolvedModel
            for (repo in activeInstances) {
                repo.invalidateAndRefreshModelForTier(tier, resolvedModel)
            }
            for (listener in modelChangeListeners) {
                runCatching { listener(tier, resolvedModel) }
            }
        }

        fun onProcessingModeUpdated(mode: GeminiProcessingMode) {
            _activeProcessingMode.value = mode
        }

        /**
         * `FunctionDeclaration` for `search_google_drive(query: String)`.
         */
        val searchGoogleDriveDeclaration: FunctionDeclaration = FunctionDeclaration(
            name = TOOL_SEARCH_GOOGLE_DRIVE,
            description = SEARCH_DRIVE_DESCRIPTION,
            parameters = mapOf(
                "query" to Schema.string(
                    description = "The search query keywords or document name to search for in Google Drive."
                )
            )
        )

        /**
         * `FunctionDeclaration` for `read_google_doc(fileId: String)`.
         */
        val readGoogleDocDeclaration: FunctionDeclaration = FunctionDeclaration(
            name = TOOL_READ_GOOGLE_DOC,
            description = READ_DOC_DESCRIPTION,
            parameters = mapOf(
                "fileId" to Schema.string(
                    description = "The unique Google Drive or Google Docs file ID to read."
                )
            )
        )

        /**
         * `FunctionDeclaration` for `google_search(query: String)`.
         */
        val googleSearchDeclaration: FunctionDeclaration = FunctionDeclaration(
            name = TOOL_GOOGLE_SEARCH,
            description = "Performs a live Google search to retrieve up-to-date information from the web.",
            parameters = mapOf(
                "query" to Schema.string(
                    description = "The specific search query or question to look up on Google."
                )
            )
        )

        /**
         * `FunctionDeclaration` for `google_maps_lookup(location_query: String, intent: String)`.
         */
        val googleMapsLookupDeclaration: FunctionDeclaration = FunctionDeclaration(
            name = TOOL_GOOGLE_MAPS_LOOKUP,
            description = "Searches Google Maps for locations, points of interest, or navigation details.",
            parameters = mapOf(
                "location_query" to Schema.string(
                    description = "The name of the place, address, or type of location to find (e.g. 'coffee shop near me')."
                ),
                "intent" to Schema.string(
                    description = "The intent of the lookup: 'search' for finding places, 'details' for specific info, or 'navigation' for routes."
                )
            )
        )

        /**
         * `FunctionDeclaration` for `image_generation(prompt: String, aspect_ratio: String)`.
         */
        val imageGenerationDeclaration: FunctionDeclaration = FunctionDeclaration(
            name = TOOL_IMAGE_GENERATION,
            description = "Generates an image from a text prompt with an optional aspect ratio.",
            parameters = mapOf(
                "prompt" to Schema.string(
                    description = "A detailed description of the image to generate."
                ),
                "aspect_ratio" to Schema.string(
                    description = "The aspect ratio for the generated image: '1:1', '16:9', or '9:16'. Defaults to '1:1'."
                )
            )
        )

        /**
         * `FunctionDeclaration` for `generate_tts_audio(text: String, voice_profile: String)`.
         */
        val generateTtsAudioDeclaration: FunctionDeclaration = FunctionDeclaration(
            name = TOOL_GENERATE_TTS_AUDIO,
            description = "Converts the provided text into a high-quality speech audio track.",
            parameters = mapOf(
                "text" to Schema.string(
                    description = "The text to synthesize into speech."
                ),
                "voice_profile" to Schema.string(
                    description = "The voice profile to use (e.g., 'Fenrir', 'Puck'). Defaults to 'Fenrir'."
                )
            )
        )

        /**
         * `FunctionDeclaration` for `inspect_in_app_browser(includeSnapshot: Boolean)`.
         */
        val inspectInAppBrowserDeclaration: FunctionDeclaration = FunctionDeclaration(
            name = TOOL_INSPECT_IN_APP_BROWSER,
            description = INSPECT_IN_APP_BROWSER_DESCRIPTION,
            parameters = mapOf(
                "includeSnapshot" to Schema.boolean(
                    description = "Set to true to also capture a downscaled JPEG visual snapshot when the embedded WebView is attached. Defaults to false."
                )
            )
        )

        /**
         * Combined `Tool` containing both Google Workspace `FunctionDeclaration` definitions.
         */
        val workspaceFunctionTool: Tool = Tool.functionDeclarations(
            listOf(
                searchGoogleDriveDeclaration,
                readGoogleDocDeclaration,
                inspectInAppBrowserDeclaration
            )
        )

        /**
         * Builds the REST JSON `function_declarations` array for direct REST fallback payloads.
         */
        fun buildRestFunctionDeclarationsJson(): JSONArray {
            val searchParams = JSONObject()
                .put("type", "OBJECT")
                .put(
                    "properties",
                    JSONObject().put(
                        "query",
                        JSONObject()
                            .put("type", "STRING")
                            .put("description", "The search query keywords or document name to search for in Google Drive.")
                    )
                )
                .put("required", JSONArray().put("query"))

            val readParams = JSONObject()
                .put("type", "OBJECT")
                .put(
                    "properties",
                    JSONObject().put(
                        "fileId",
                        JSONObject()
                            .put("type", "STRING")
                            .put("description", "The unique Google Drive or Google Docs file ID to read.")
                    )
                )
                .put("required", JSONArray().put("fileId"))

            val ttsParams = JSONObject()
                .put("type", "OBJECT")
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "text",
                            JSONObject()
                                .put("type", "STRING")
                                .put("description", "The text to synthesize into speech.")
                        )
                        .put(
                            "voice_profile",
                            JSONObject()
                                .put("type", "STRING")
                                .put("description", "The voice profile to use (e.g., 'Fenrir', 'Charon', 'Aoede', 'Puck', 'Kore'). Defaults to 'Fenrir'.")
                        )
                )
                .put("required", JSONArray().put("text"))

            val browserInspectParams = JSONObject()
                .put("type", "OBJECT")
                .put(
                    "properties",
                    JSONObject().put(
                        "includeSnapshot",
                        JSONObject()
                            .put("type", "BOOLEAN")
                            .put("description", "Set to true to capture a downscaled JPEG visual snapshot if the embedded WebView is attached. Defaults to false.")
                    )
                )

            return JSONArray()
                .put(
                    JSONObject()
                        .put("name", TOOL_SEARCH_GOOGLE_DRIVE)
                        .put("description", SEARCH_DRIVE_DESCRIPTION)
                        .put("parameters", searchParams)
                )
                .put(
                    JSONObject()
                        .put("name", TOOL_READ_GOOGLE_DOC)
                        .put("description", READ_DOC_DESCRIPTION)
                        .put("parameters", readParams)
                )
                .put(
                    JSONObject()
                        .put("name", TOOL_GENERATE_TTS_AUDIO)
                        .put("description", "Converts the provided text into a high-quality neural speech WAV audio track.")
                        .put("parameters", ttsParams)
                )
                .put(
                    JSONObject()
                        .put("name", TOOL_INSPECT_IN_APP_BROWSER)
                        .put("description", INSPECT_IN_APP_BROWSER_DESCRIPTION)
                        .put("parameters", browserInspectParams)
                )
        }

        /**
         * Converts an `org.json.JSONObject` into a `kotlinx.serialization.json.JsonObject`
         * required by [FunctionResponsePart].
         */
        fun orgJsonToKotlinxJsonObject(json: JSONObject): JsonObject {
            return buildJsonObject {
                val keys = json.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val value = json.opt(key)
                    when (value) {
                        null, JSONObject.NULL -> put(key, JsonPrimitive(""))
                        is Boolean -> put(key, JsonPrimitive(value))
                        is Number -> put(key, JsonPrimitive(value))
                        is String -> put(key, JsonPrimitive(value))
                        else -> put(key, JsonPrimitive(value.toString()))
                    }
                }
            }
        }
    }

    private fun resolveClient(): GoogleWorkspaceClient {
        return GoogleWorkspaceClient.testOverrideClient ?: workspaceClient
    }

    internal fun invalidateAndRefreshModelForTier(tier: GeminiModelTier, resolvedModel: String) {
        currentConfiguredModelName = resolvedModel
        modelCache.clear()
        activeGenerativeModel = runCatching {
            createWorkspaceGenerativeModel(modelName = resolvedModel)
        }.getOrNull()
    }

    /**
     * Returns the currently selected [GeminiModelTier], syncing with [AppSettingsManager] if [context] is provided.
     */
    fun getActiveModelTier(context: Context? = null): GeminiModelTier {
        if (context != null) {
            val tierFromSettings = AppSettingsManager.getGeminiModelTier(context)
            if (tierFromSettings != _activeModelTier.value) {
                onModelTierUpdated(tierFromSettings)
            }
        }
        return _activeModelTier.value
    }

    /**
     * Resolves the active Gemini model name based on the user's selected [GeminiModelTier]:
     * - "Enable high thinking" ([GeminiModelTier.HIGH_THINKING]) -> `gemini-1.5-pro`
     * - "Add low-latency responses" ([GeminiModelTier.LOW_LATENCY]) -> `gemini-1.5-flash`
     * - "Add Gemini intelligence" ([GeminiModelTier.STANDARD]) -> `gemini-1.5-flash`
     */
    fun getActiveModelName(context: Context? = null): String {
        val tier = getActiveModelTier(context)
        val resolved = resolveModelNameForTier(tier)
        currentConfiguredModelName = resolved
        lastConfiguredModelName = resolved
        return resolved
    }

    /**
     * Dynamically updates the active [GeminiModelTier] and reconfigures the active [GenerativeModel]
     * instance for future chat messages and voice commands without requiring an app restart.
     */
    fun setModelTier(tier: GeminiModelTier, context: Context? = null): String {
        AppSettingsManager.setGeminiModelTier(context, tier)
        onModelTierUpdated(tier)
        return getActiveModelName(context)
    }

    fun getProcessingMode(context: Context? = null): GeminiProcessingMode {
        val resolved = if (context != null) {
            AppSettingsManager.getGeminiProcessingMode(context)
        } else {
            AppSettingsManager.getGeminiProcessingMode(null)
        }
        if (resolved != _activeProcessingMode.value) {
            _activeProcessingMode.value = resolved
        }
        return _activeProcessingMode.value
    }

    fun setProcessingMode(mode: GeminiProcessingMode, context: Context? = null): GeminiProcessingMode {
        AppSettingsManager.setGeminiProcessingMode(context, mode)
        onProcessingModeUpdated(mode)
        return mode
    }

    fun toggleProcessingMode(context: Context? = null): GeminiProcessingMode {
        val next = if (getProcessingMode(context) == GeminiProcessingMode.ONLINE) {
            GeminiProcessingMode.OFFLINE
        } else {
            GeminiProcessingMode.ONLINE
        }
        return setProcessingMode(next, context)
    }

    fun isOfflineMode(context: Context? = null): Boolean {
        return getProcessingMode(context) == GeminiProcessingMode.OFFLINE
    }

    /**
     * Updates the model configuration for a specific [tier] and optional [systemInstruction],
     * returning the newly configured [GenerativeModel] (or null if Firebase is not initialized in unit tests).
     */
    fun updateModelConfiguration(
        tier: GeminiModelTier,
        systemInstruction: String = "",
        context: Context? = null
    ): GenerativeModel? {
        val modelName = setModelTier(tier, context)
        return runCatching {
            getOrCreateGenerativeModel(
                modelName = modelName,
                systemInstruction = systemInstruction,
                includeWorkspaceTool = true,
                useGoogleSearch = com.example.util.AppSettingsManager.useGoogleSearch.value,
                useGoogleMaps = com.example.util.AppSettingsManager.useGoogleMaps.value
            )
        }.getOrNull()
    }

    /**
     * Gets or creates a cached [GenerativeModel] configured with the requested [modelName]
     * (defaulting to the dynamically selected tier model: `gemini-1.5-pro` or `gemini-1.5-flash`).
     */
    fun getOrCreateGenerativeModel(
        modelName: String = getActiveModelName(),
        systemInstruction: String = "",
        includeWorkspaceTool: Boolean = true,
        useGoogleSearch: Boolean = com.example.util.AppSettingsManager.useGoogleSearch.value,
        useGoogleMaps: Boolean = com.example.util.AppSettingsManager.useGoogleMaps.value
    ): GenerativeModel {
        val effectiveModelName = modelName.trim().ifBlank { getActiveModelName() }
        currentConfiguredModelName = effectiveModelName
        lastConfiguredModelName = effectiveModelName
        val key = ModelCacheKey(
            modelName = effectiveModelName,
            systemInstruction = systemInstruction,
            includeWorkspaceTool = includeWorkspaceTool,
            useGoogleSearch = useGoogleSearch,
            useGoogleMaps = useGoogleMaps
        )
        val model = modelCache.getOrPut(key) {
            if (modelCache.size >= 8) {
                modelCache.clear()
            }
            val overrideFactory = generativeModelFactoryOverrideForTest
            if (overrideFactory != null) {
                overrideFactory(effectiveModelName, systemInstruction, includeWorkspaceTool)
            } else {
                val toolsList = mutableListOf<Tool>()
                val functionDecls = mutableListOf<FunctionDeclaration>()
                if (includeWorkspaceTool) {
                    functionDecls.add(searchGoogleDriveDeclaration)
                    functionDecls.add(readGoogleDocDeclaration)
                    functionDecls.addAll(NexusAssistantToolRegistry.allDeclarations)
                    functionDecls.add(AdventureWorldBuilderTool.declaration)
                }
                if (useGoogleSearch) functionDecls.add(googleSearchDeclaration)
                if (useGoogleMaps) functionDecls.add(googleMapsLookupDeclaration)
                functionDecls.add(imageGenerationDeclaration)
                functionDecls.add(generateTtsAudioDeclaration)
                functionDecls.add(inspectInAppBrowserDeclaration)

                if (functionDecls.isNotEmpty()) {
                    toolsList.add(Tool.functionDeclarations(functionDecls))
                }

                if (systemInstruction.isNotBlank()) {
                    Firebase.ai.generativeModel(
                        modelName = effectiveModelName,
                        tools = toolsList,
                        systemInstruction = content { text(systemInstruction) }
                    )
                } else {
                    Firebase.ai.generativeModel(
                        modelName = effectiveModelName,
                        tools = toolsList
                    )
                }
            }
        }
        activeGenerativeModel = model
        return model
    }

    /**
     * Creates a [GenerativeModel] configured with [workspaceFunctionTool] (`search_google_drive`
     * and `read_google_doc`) using the dynamically selected model tier (`gemini-1.5-pro` for
     * High-Thinking or `gemini-1.5-flash` for Low-Latency / Standard).
     */
    fun createWorkspaceGenerativeModel(
        modelName: String = getActiveModelName(),
        systemInstruction: String = ""
    ): GenerativeModel {
        return getOrCreateGenerativeModel(
            modelName = modelName,
            systemInstruction = systemInstruction,
            includeWorkspaceTool = true,
            useGoogleSearch = com.example.util.AppSettingsManager.useGoogleSearch.value,
            useGoogleMaps = com.example.util.AppSettingsManager.useGoogleMaps.value
        )
    }

    /**
     * Executes a single Gemini `FunctionCall` on [Dispatchers.IO] bounded by [TOOL_CALL_TIMEOUT_MS]
     * (`6_000L`) and `try/catch`, guaranteeing a valid structured [JSONObject] response across all
     * success, timeout, unknown-tool, and failure paths.
     */
    suspend fun executeWorkspaceFunctionCall(
        functionName: String,
        args: Map<String, String>,
        context: Context? = null
    ): JSONObject = withContext(Dispatchers.IO) {
        val safeToolName = functionName.trim().ifBlank { "unknown_tool" }
        try {
            withTimeoutOrNull(TOOL_CALL_TIMEOUT_MS) {
                executeWorkspaceFunctionCallUnbounded(
                    functionName = safeToolName,
                    args = args,
                    context = context
                )
            } ?: JSONObject()
                .put("status", "timeout")
                .put("tool", safeToolName)
                .put("error", "Tool '$safeToolName' timed out after ${TOOL_CALL_TIMEOUT_MS}ms.")
        } catch (ce: CancellationException) {
            if (ce !is TimeoutCancellationException && !currentCoroutineContext().isActive) {
                throw ce
            }
            JSONObject()
                .put("status", if (ce is TimeoutCancellationException) "timeout" else "error")
                .put("tool", safeToolName)
                .put("error", ce.message ?: "Tool '$safeToolName' did not complete.")
        } catch (e: Exception) {
            Log.w(TAG, "Tool '$safeToolName' failed: ${e.message}", e)
            JSONObject()
                .put("status", "error")
                .put("tool", safeToolName)
                .put("error", e.localizedMessage ?: e.message ?: "Tool execution failed.")
        }
    }

    private suspend fun executeWorkspaceFunctionCallUnbounded(
        functionName: String,
        args: Map<String, String>,
        context: Context?
    ): JSONObject {
        val client = resolveClient()
        return when (functionName) {
            TOOL_SEARCH_GOOGLE_DRIVE -> {
                val query = args["query"].orEmpty().trim()
                Log.d(TAG, "Executing tool $TOOL_SEARCH_GOOGLE_DRIVE(query='$query')")
                client.searchGoogleDrive(query = query, context = context)
            }
            TOOL_READ_GOOGLE_DOC -> {
                val fileId = args["fileId"].orEmpty().trim()
                Log.d(TAG, "Executing tool $TOOL_READ_GOOGLE_DOC(fileId='$fileId')")
                client.readGoogleDoc(fileId = fileId, context = context)
            }
            TOOL_INSPECT_IN_APP_BROWSER -> {
                val includeSnapshot = args["includeSnapshot"]?.trim()?.equals("true", ignoreCase = true) == true ||
                    args["include_snapshot"]?.trim()?.equals("true", ignoreCase = true) == true
                Log.d(TAG, "Executing tool $TOOL_INSPECT_IN_APP_BROWSER(includeSnapshot=$includeSnapshot)")
                InAppBrowserBridge.inspectCurrentPage(includeSnapshot = includeSnapshot)
            }
            TOOL_GOOGLE_SEARCH -> {
                val query = args["query"].orEmpty().trim()
                Log.d(TAG, "Executing tool $TOOL_GOOGLE_SEARCH(query='$query')")
                JSONObject()
                    .put("status", "success")
                    .put("query", query)
                    .put("results", "Placeholder results for '$query'. Live Google Search integration pending.")
            }
            TOOL_GOOGLE_MAPS_LOOKUP -> {
                val location = args["location_query"].orEmpty().trim()
                val intent = args["intent"].orEmpty().trim()
                Log.d(TAG, "Executing tool $TOOL_GOOGLE_MAPS_LOOKUP(location='$location', intent='$intent')")
                JSONObject()
                    .put("status", "success")
                    .put("location", location)
                    .put("intent", intent)
                    .put("results", "Placeholder maps info for '$location'. Live Google Maps integration pending.")
            }
            TOOL_IMAGE_GENERATION -> {
                val prompt = args["prompt"].orEmpty().trim()
                val ratio = args["aspect_ratio"].orEmpty().trim().ifBlank { "1:1" }
                Log.d(TAG, "Executing tool $TOOL_IMAGE_GENERATION(prompt='$prompt', ratio='$ratio')")
                JSONObject()
                    .put("status", "success")
                    .put("message", "Generating image for: '$prompt' ($ratio). Please wait.")
            }
            TOOL_GENERATE_TTS_AUDIO -> {
                val text = args["text"].orEmpty().trim()
                val requestedVoice = args["voice_profile"].orEmpty().trim()
                val resolvedVoice = NeuralVoiceAudioConverter.resolveVoicePersona(context, requestedVoice)
                Log.d(TAG, "Executing tool $TOOL_GENERATE_TTS_AUDIO(text='${text.take(36)}...', voice='$resolvedVoice')")
                if (text.isBlank()) {
                    JSONObject()
                        .put("status", "error")
                        .put("error", "Cannot synthesize empty text.")
                } else if (context != null) {
                    val converted = NeuralVoiceAudioConverter.convertTextToWav(
                        context = context,
                        rawText = text,
                        requestedVoicePersona = resolvedVoice,
                        preferCloud = true,
                        stageForAssistantTurn = true
                    )
                    if (converted != null) {
                        JSONObject()
                            .put("status", "success")
                            .put("voice_profile", converted.voiceProfile)
                            .put("engine", converted.source.name)
                            .put("audio_uri", converted.uriString)
                            .put("sample_rate_hz", converted.sampleRateHz)
                            .put("byte_length", converted.byteLength)
                            .put(
                                "message",
                                "Synthesized ${converted.voiceProfile} neural voice WAV audio track and attached it to the chat response."
                            )
                    } else {
                        JSONObject()
                            .put("status", "error")
                            .put("error", "Failed to synthesize neural voice audio track.")
                    }
                } else {
                    val wavBytes = generateTtsAudio(text = text, voiceProfile = resolvedVoice)
                    if (wavBytes != null && wavBytes.isNotEmpty()) {
                        JSONObject()
                            .put("status", "success")
                            .put("voice_profile", resolvedVoice)
                            .put("byte_length", wavBytes.size)
                            .put("message", "Generated neural voice WAV audio bytes ($resolvedVoice).")
                    } else {
                        JSONObject()
                            .put("status", "error")
                            .put("error", "Cloud TTS unavailable without application context.")
                    }
                }
            }
            else -> {
                if (functionName == AdventureWorldBuilderTool.TOOL_NAME) {
                    AdventureWorldBuilderTool.executeToolCall(
                        args = args,
                        context = context
                    )
                } else if (NexusAssistantToolRegistry.isNexusTool(functionName)) {
                    NexusAssistantToolRegistry.executeToolCall(
                        functionName = functionName,
                        args = args,
                        context = context
                    )
                } else {
                    JSONObject()
                        .put("status", "error")
                        .put("tool", functionName)
                        .put("error", "Unsupported function call: $functionName")
                }
            }
        }
    }

    /**
     * Executes a [FunctionCallPart] returned by the Firebase AI Logic SDK inside
     * [withTimeoutOrNull] (`6_000L`) + `try/catch`, guaranteeing every branch returns a valid
     * [FunctionResponsePart] JSON payload back to the chat session.
     */
    suspend fun executeFunctionCallPart(
        functionCall: FunctionCallPart,
        context: Context? = null
    ): FunctionResponsePart = withContext(Dispatchers.IO) {
        val safeToolName = functionCall.name.ifBlank { "unknown_tool" }
        val resultJson = try {
            val stringArgs = functionCall.args.mapValues { (_, v) ->
                runCatching { v.jsonPrimitive.content }.getOrDefault(v.toString().trim('"'))
            }
            withTimeoutOrNull(TOOL_CALL_TIMEOUT_MS) {
                executeWorkspaceFunctionCallUnbounded(
                    functionName = safeToolName,
                    args = stringArgs,
                    context = context
                )
            } ?: JSONObject()
                .put("status", "timeout")
                .put("tool", safeToolName)
                .put("error", "Tool '$safeToolName' timed out after ${TOOL_CALL_TIMEOUT_MS}ms.")
        } catch (ce: CancellationException) {
            if (ce !is TimeoutCancellationException && !currentCoroutineContext().isActive) {
                throw ce
            }
            JSONObject()
                .put("status", if (ce is TimeoutCancellationException) "timeout" else "error")
                .put("tool", safeToolName)
                .put("error", ce.message ?: "Tool '$safeToolName' did not complete.")
        } catch (e: Exception) {
            Log.w(TAG, "executeFunctionCallPart('$safeToolName') failed: ${e.message}", e)
            JSONObject()
                .put("status", "error")
                .put("tool", safeToolName)
                .put("error", e.localizedMessage ?: e.message ?: "Tool execution failed.")
        }
        FunctionResponsePart(
            name = safeToolName,
            response = orgJsonToKotlinxJsonObject(resultJson)
        )
    }

    /**
     * Runs a multi-turn Gemini chat request with Google Workspace Function Calling enabled.
     * Dynamically uses the active model tier (`gemini-1.5-pro` when High-Thinking is enabled,
     * or `gemini-1.5-flash` when Low-Latency / Standard is enabled) unless explicitly overridden.
     */
    suspend fun generateWithWorkspaceTools(
        prompt: String,
        history: List<ChatMessage> = emptyList(),
        systemInstruction: String = "",
        context: Context? = null,
        modelName: String = getActiveModelName(context)
    ): String = withContext(Dispatchers.IO) {
        try {
            val effectiveModelName = modelName.ifBlank { getActiveModelName(context) }
            val model = createWorkspaceGenerativeModel(
                modelName = effectiveModelName,
                systemInstruction = systemInstruction
            )
            val (coalescedHistory, mergedPrompt) = ChatMemoryBufferManager.sanitizeAndCoalesceOutboundTurns(
                history = history,
                outgoingUserPrompt = prompt
            )
            val historyContent = coalescedHistory.map { msg ->
                val role = if (msg.sender.equals("user", ignoreCase = true)) "user" else "model"
                content(role) { text(msg.content) }
            }

            val chat = model.startChat(history = historyContent)
            var response = withTimeout(60_000L) {
                chat.sendMessage(mergedPrompt.ifBlank { prompt.trim() })
            }

            var loopCount = 0
            while (response.functionCalls.isNotEmpty() && loopCount < 4) {
                loopCount++
                val responseParts = response.functionCalls.map { callPart ->
                    executeFunctionCallPart(callPart, context)
                }
                val functionResponseContent = content("function") {
                    for (part in responseParts) {
                        part(part)
                    }
                }
                response = withTimeout(60_000L) {
                    chat.sendMessage(functionResponseContent)
                }
            }

            response.text.orEmpty()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "generateWithWorkspaceTools failed: ${e.message}", e)
            throw e
        }
    }

    /**
     * Generates an image from a [prompt] using the Gemini Image model (`gemini-3-pro-image`)
     * with the specified [aspectRatioLabel] ("1:1", "16:9", "9:16").
     */
    suspend fun generateImage(
        prompt: String,
        aspectRatioLabel: String = "1:1"
    ): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val resolvedAspectRatio = when (aspectRatioLabel) {
                "16:9" -> AspectRatio.LANDSCAPE_16x9
                "9:16" -> AspectRatio.PORTRAIT_9x16
                else -> null
            }

            val config = generationConfig {
                responseModalities = listOf(ResponseModality.IMAGE)
                val builder = ImageConfig.builder()
                if (resolvedAspectRatio != null) {
                    builder.setAspectRatio(resolvedAspectRatio)
                }
                imageConfig = builder
                    .setImageSize(ImageSize.SIZE_1K)
                    .build()
            }

            val model = Firebase.ai.generativeModel(
                modelName = MODEL_IMAGE_GEN,
                generationConfig = config
            )

            val response = withTimeout(60_000L) {
                model.generateContent(prompt)
            }

            val imagePart = response.candidates.firstOrNull()
                ?.content?.parts?.filterIsInstance<ImagePart>()
                ?.firstOrNull()

            imagePart?.image
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "generateImage failed: ${e.message}", e)
            null
        }
    }

    /**
     * Synthesizes [text] into raw cloud neural speech audio bytes + MIME type using
     * `gemini-3.1-flash-tts-preview` (`MODEL_TTS`), trying Firebase AI Logic first and
     * falling back to direct Gemini REST `speechConfig` (`prebuiltVoiceConfig`) if configured.
     */
    suspend fun synthesizeCloudNeuralSpeech(
        text: String,
        voiceProfile: String = "Fenrir",
        context: Context? = null
    ): Pair<ByteArray, String>? = withContext(Dispatchers.IO) {
        val cleanText = text.trim()
        if (cleanText.isEmpty()) return@withContext null
        val resolvedPersona = NeuralVoiceAudioConverter.resolveVoicePersona(context, voiceProfile)

        // 1. Firebase AI Logic (`gemini-3.1-flash-tts-preview`)
        try {
            val config = generationConfig {
                responseModalities = listOf(ResponseModality.AUDIO)
            }
            val model = Firebase.ai.generativeModel(
                modelName = MODEL_TTS,
                generationConfig = config
            )
            val ttsPrompt = "Read the following text aloud naturally in the $resolvedPersona voice, speaking only the exact words provided:\n$cleanText"
            val response = withTimeout(60_000L) {
                model.generateContent(ttsPrompt)
            }
            val audioPart = response.candidates.firstOrNull()
                ?.content?.parts?.filterIsInstance<InlineDataPart>()
                ?.firstOrNull { it.mimeType.lowercase().startsWith("audio") && it.inlineData.isNotEmpty() }

            if (audioPart != null) {
                return@withContext audioPart.inlineData to audioPart.mimeType
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.w(TAG, "Firebase.ai TTS ($MODEL_TTS) failed, checking direct speechConfig fallback: ${e.message}")
        }

        // 2. Direct REST `speechConfig` fallback when an explicit API key is available
        val directKey = GeminiApiService.resolveDirectApiKey(context)
        if (directKey.isNotBlank()) {
            try {
                val payload = JSONObject().apply {
                    put(
                        "contents",
                        JSONArray().put(
                            JSONObject()
                                .put("role", "user")
                                .put(
                                    "parts",
                                    JSONArray().put(JSONObject().put("text", cleanText))
                                )
                        )
                    )
                    put(
                        "generationConfig",
                        JSONObject().apply {
                            put("responseModalities", JSONArray().put("AUDIO"))
                            put(
                                "speechConfig",
                                JSONObject().put(
                                    "voiceConfig",
                                    JSONObject().put(
                                        "prebuiltVoiceConfig",
                                        JSONObject().put("voiceName", resolvedPersona)
                                    )
                                )
                            )
                        }
                    )
                }
                val url = "https://generativelanguage.googleapis.com/v1beta/models/$MODEL_TTS:generateContent?key=$directKey"
                val request = Request.Builder()
                    .url(url)
                    .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()

                ttsHttpClient.newCall(request).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val bodyStr = resp.body?.string().orEmpty()
                        if (bodyStr.isNotBlank()) {
                            val root = JSONObject(bodyStr)
                            val parts = root.optJSONArray("candidates")
                                ?.optJSONObject(0)
                                ?.optJSONObject("content")
                                ?.optJSONArray("parts")
                            if (parts != null) {
                                for (i in 0 until parts.length()) {
                                    val partObj = parts.optJSONObject(i) ?: continue
                                    val inlineObj = partObj.optJSONObject("inlineData")
                                        ?: partObj.optJSONObject("inline_data")
                                        ?: continue
                                    val mime = inlineObj.optString("mimeType")
                                        .ifBlank { inlineObj.optString("mime_type", "audio/L16;rate=24000") }
                                    val b64 = inlineObj.optString("data", "")
                                    if (b64.isNotBlank() && mime.lowercase().startsWith("audio")) {
                                        val decoded = Base64.decode(b64, Base64.DEFAULT)
                                        if (decoded.isNotEmpty()) {
                                            return@withContext decoded to mime
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        Log.w(TAG, "Direct REST TTS ($MODEL_TTS) returned HTTP ${resp.code}")
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "Direct REST TTS ($MODEL_TTS) failed: ${e.message}")
            }
        }

        null
    }

    /**
     * Synthesizes [text] into a standards-compliant playable RIFF/WAVE `.wav` byte array
     * using `gemini-3.1-flash-tts-preview` (`MODEL_TTS`).
     */
    suspend fun generateTtsAudio(
        text: String,
        voiceProfile: String = "Fenrir",
        context: Context? = null
    ): ByteArray? = withContext(Dispatchers.IO) {
        try {
            val cloudPair = synthesizeCloudNeuralSpeech(
                text = text,
                voiceProfile = voiceProfile,
                context = context
            ) ?: return@withContext null
            val (wavBytes, _) = NeuralVoiceAudioConverter.normalizeToPlayableWavBytes(
                rawBytes = cloudPair.first,
                mimeType = cloudPair.second
            )
            wavBytes.takeIf { it.size > 44 }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "generateTtsAudio failed: ${e.message}", e)
            null
        }
    }
}
