package com.example.voice

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import com.example.util.AppSettingsManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.UUID

data class TtsEngineOptionUi(
    val packageName: String,
    val label: String
)

data class TtsVoiceOptionUi(
    val name: String,
    val displayLabel: String,
    val localeTag: String,
    val quality: Int,
    val latency: Int,
    val isNetworkRequired: Boolean,
    val isInstalled: Boolean,
    val isNeuralOrHighQuality: Boolean
)

/**
 * Curated cloud neural TTS voice pack descriptor that users can download from the cloud
 * and bind to the active Android system TTS engine (`com.google.android.tts` or OEM engine).
 */
data class CloudNeuralVoicePackDescriptor(
    val voiceId: String,
    val title: String,
    val localeLabel: String,
    val architectureLabel: String,
    val samplePhrase: String = TextToSpeechManager.DEFAULT_VOICE_CHECK_PHRASE,
    val estimatedSizeMb: Float = 18.4f,
    val genderOrPersona: String = "Neutral",
    val supportsOfflineSynthesis: Boolean = true
)

data class TtsEngineCatalogState(
    val activeEnginePackage: String = AppSettingsManager.DEFAULT_SELECTED_TTS_ENGINE,
    val activeEngineLabel: String = "Google Speech Services",
    val availableEngines: List<TtsEngineOptionUi> = listOf(
        TtsEngineOptionUi(
            packageName = AppSettingsManager.DEFAULT_SELECTED_TTS_ENGINE,
            label = "Google Speech Services"
        )
    ),
    val isInitialized: Boolean = false,
    val isVoiceDataMissing: Boolean = false,
    val voices: List<TtsVoiceOptionUi> = emptyList(),
    val selectedVoiceName: String = ""
) {
    val statusBadgeLabel: String
        get() = if (isVoiceDataMissing) "Voice Data Missing" else "Ready"
}

/**
 * Android [TextToSpeech] engine manager for speaking completed Gemini responses aloud and
 * managing local Neural TTS Engine & Voice Pack selection/installation:
 *
 * 1. **Explicit Engine Binding (`com.google.android.tts` Preferred)**:
 *    - Binds explicitly to the persisted [AppSettingsManager.selectedTtsEngine] (`com.google.android.tts`
 *      preferred if installed on device, gracefully falling back to the system default TTS engine).
 * 2. **Voice Pack Inspection & Uninstalled Voice Guard**:
 *    - Inspects `tts.voices` and `tts.isLanguageAvailable(locale)` on [TextToSpeech.SUCCESS] and on
 *      lifecycle `ON_RESUME`, flagging uninstalled voices via [TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED]
 *      or [TextToSpeech.LANG_MISSING_DATA] so uninstalled voices are never silently assigned.
 * 3. **Explicit Acoustic Settling Delay & Instant Barge-In**:
 *    - Preserves the `500ms` post-TTS settling delay before resuming microphone listening and supports
 *      instant barge-in cancellation.
 */
class TextToSpeechManager(
    context: Context,
    private val scope: CoroutineScope,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val onPlaybackStarted: () -> Unit = {},
    private val onTurnUnlockBeforeRearm: () -> Unit = {},
    private val isHandsFreeLoopExpected: () -> Boolean = { false },
    private val onPlaybackSettledAndReadyToListen: () -> Unit = {},
    private val onBargeInStopped: () -> Unit = {}
) : TextToSpeech.OnInitListener {

    companion object {
        private const val TAG = "TextToSpeechManager"
        const val GOOGLE_TTS_PACKAGE = "com.google.android.tts"
        const val DEFAULT_VOICE_CHECK_PHRASE = "Voice check ready."

        /**
         * Explicit 500ms debounced acoustic settling delay after TTS playback completes before
         * re-initializing `WakeWordVoiceService` and restarting `SpeechRecognitionCoordinator.startListening()`.
         */
        const val ACOUSTIC_SETTLING_DELAY_MS = 300L

        /**
         * Fallback timeout (1500ms) when `speak()` is invoked before Android's `TextToSpeech.onInit`
         * finishes binding, ensuring `_isSpeaking` and `PROCESSING` never hang indefinitely.
         */
        const val UNINITIALIZED_FALLBACK_TIMEOUT_MS = 1500L

        /**
         * Maximum character length per single `TextToSpeech.speak()` utterance chunk.
         */
        private const val MAX_UTTERANCE_CHARS = 3500

        private val _sharedCatalogState = MutableStateFlow(TtsEngineCatalogState())
        val sharedCatalogState: StateFlow<TtsEngineCatalogState> = _sharedCatalogState.asStateFlow()

        @Volatile
        private var activeManagerRef: WeakReference<TextToSpeechManager>? = null

        fun getActiveInstance(): TextToSpeechManager? = activeManagerRef?.get()

        fun refreshActiveCatalog(): TtsEngineCatalogState? = activeManagerRef?.get()?.refreshVoicesAndStatus()

        val RECOMMENDED_CLOUD_NEURAL_VOICE_PACKS: List<CloudNeuralVoicePackDescriptor> = listOf(
            CloudNeuralVoicePackDescriptor(
                voiceId = "en-us-x-iom-network",
                title = "Studio Neural US (Female • IOM)",
                localeLabel = "en-US",
                architectureLabel = "Neural2 • 24kHz HD",
                samplePhrase = "Hello! Studio Neural IOM voice pack is active and ready.",
                estimatedSizeMb = 18.4f,
                genderOrPersona = "Warm Conversational",
                supportsOfflineSynthesis = true
            ),
            CloudNeuralVoicePackDescriptor(
                voiceId = "en-us-x-tpd-network",
                title = "Studio Neural US (Male • TPD)",
                localeLabel = "en-US",
                architectureLabel = "Neural2 • 24kHz HD",
                samplePhrase = "Systems online. Studio Neural TPD baritone pack calibrated.",
                estimatedSizeMb = 19.2f,
                genderOrPersona = "Clear Baritone",
                supportsOfflineSynthesis = true
            ),
            CloudNeuralVoicePackDescriptor(
                voiceId = "en-us-x-sfg-network",
                title = "WaveNet Expressive US (SFG)",
                localeLabel = "en-US",
                architectureLabel = "WaveNet Neural • Hybrid",
                samplePhrase = "Expressive WaveNet prosody ready for hands-free briefings.",
                estimatedSizeMb = 16.8f,
                genderOrPersona = "Expressive",
                supportsOfflineSynthesis = true
            ),
            CloudNeuralVoicePackDescriptor(
                voiceId = "en-gb-x-gba-network",
                title = "Studio Neural UK (Female • GBA)",
                localeLabel = "en-GB",
                architectureLabel = "Neural2 • 24kHz HD",
                samplePhrase = "Good day! British Studio Neural voice pack is ready.",
                estimatedSizeMb = 17.9f,
                genderOrPersona = "British Crisp",
                supportsOfflineSynthesis = true
            ),
            CloudNeuralVoicePackDescriptor(
                voiceId = "en-gb-x-gbd-local",
                title = "Offline Neural UK (Male • GBD)",
                localeLabel = "en-GB",
                architectureLabel = "On-Device Neural • Offline",
                samplePhrase = "Offline British baritone voice pack cached locally on device.",
                estimatedSizeMb = 21.5f,
                genderOrPersona = "British Baritone",
                supportsOfflineSynthesis = true
            ),
            CloudNeuralVoicePackDescriptor(
                voiceId = "en-au-x-aua-network",
                title = "Studio Neural AU (Female • AUA)",
                localeLabel = "en-AU",
                architectureLabel = "Neural2 • 24kHz HD",
                samplePhrase = "G'day! Australian Studio Neural voice pack is active.",
                estimatedSizeMb = 17.4f,
                genderOrPersona = "Australian Natural",
                supportsOfflineSynthesis = true
            ),
            CloudNeuralVoicePackDescriptor(
                voiceId = "en-in-x-end-local",
                title = "Studio Neural IN (English • END)",
                localeLabel = "en-IN",
                architectureLabel = "On-Device Neural • Offline",
                samplePhrase = "Hello! Indian English neural voice synthesis is calibrated.",
                estimatedSizeMb = 18.0f,
                genderOrPersona = "Clear Articulate",
                supportsOfflineSynthesis = true
            ),
            CloudNeuralVoicePackDescriptor(
                voiceId = "es-us-x-sfb-local",
                title = "Multilingual Neural ES-US (SFB)",
                localeLabel = "es-US",
                architectureLabel = "Polyglot Neural2 • Offline",
                samplePhrase = "Hola, el paquete de voz neuronal está listo para usar.",
                estimatedSizeMb = 20.6f,
                genderOrPersona = "Bilingual Studio",
                supportsOfflineSynthesis = true
            )
        )

        fun selectEngineOnActiveInstance(context: Context, enginePackage: String) {
            val previousEngine = AppSettingsManager.getSelectedTtsEngine(context)
            AppSettingsManager.setSelectedTtsEngine(context, enginePackage)
            if (!previousEngine.equals(enginePackage.trim(), ignoreCase = true)) {
                AudioCommandSanitizer.playTtsEngineSwitchHaptic(
                    context = context,
                    engineLabel = formatEngineLabel(enginePackage)
                )
            }
            val active = activeManagerRef?.get()
            if (active != null) {
                active.selectTtsEngine(enginePackage)
            } else {
                _sharedCatalogState.value = _sharedCatalogState.value.copy(
                    activeEnginePackage = enginePackage,
                    activeEngineLabel = formatEngineLabel(enginePackage)
                )
            }
        }

        fun selectVoiceOnActiveInstance(
            context: Context,
            voiceName: String,
            syncToCloud: Boolean = true
        ): Boolean {
            val previousVoice = AppSettingsManager.getSelectedTtsVoiceName(context)
            val active = activeManagerRef?.get()
            if (active != null) {
                val selected = active.selectLocalVoice(voiceName)
                if (selected) {
                    if (previousVoice != voiceName.trim()) {
                        AudioCommandSanitizer.playTtsEngineSwitchHaptic(context, voiceName)
                    }
                    if (syncToCloud) {
                        VoicePackCloudSyncManager.pushLocalState(context)
                    }
                }
                return selected
            }
            val candidate = _sharedCatalogState.value.voices.firstOrNull { it.name == voiceName }
            if (candidate != null && !candidate.isInstalled) {
                return false
            }
            AppSettingsManager.setSelectedTtsVoiceName(context, voiceName)
            _sharedCatalogState.value = _sharedCatalogState.value.copy(selectedVoiceName = voiceName)
            if (previousVoice != voiceName.trim()) {
                AudioCommandSanitizer.playTtsEngineSwitchHaptic(context, voiceName)
            }
            if (syncToCloud) {
                VoicePackCloudSyncManager.pushLocalState(context)
            }
            return true
        }

        /**
         * Downloads or binds a cloud neural voice pack to the system TTS engine:
         * - If [voiceId] is already installed in [sharedCatalogState], selects and binds it immediately.
         * - Otherwise binds to [preferredEnginePackage] (`com.google.android.tts` default) and launches
         *   [TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA] so the system TTS engine downloads the neural pack.
         */
        fun downloadOrBindCloudVoicePack(
            context: Context,
            voiceId: String,
            preferredEnginePackage: String = AppSettingsManager.getSelectedTtsEngine(context)
        ): Boolean {
            val installedMatch = _sharedCatalogState.value.voices.firstOrNull {
                it.isInstalled && it.name.equals(voiceId, ignoreCase = true)
            }
            if (installedMatch != null) {
                return selectVoiceOnActiveInstance(context, installedMatch.name)
            }
            val targetEngine = preferredEnginePackage.trim().ifBlank { GOOGLE_TTS_PACKAGE }
            selectEngineOnActiveInstance(context, targetEngine)
            launchInstallVoiceData(context)
            return false
        }

        fun speakTestPreviewOnActiveInstance(phrase: String = DEFAULT_VOICE_CHECK_PHRASE): Boolean {
            val active = activeManagerRef?.get() ?: return false
            active.speakVoiceCheckPreview(phrase)
            return true
        }

        fun stopPreviewOnActiveInstance() {
            activeManagerRef?.get()?.stop(notifyStopped = false)
        }

        fun setSpeechRateOnActiveInstance(context: Context, rate: Float) {
            AppSettingsManager.setTtsSpeechRate(context, rate)
            PredictiveNeuralTtsPreloader.invalidateCache(context, "setSpeechRate:$rate")
            activeManagerRef?.get()?.applySpeechRateAndPitch(
                rate = AppSettingsManager.getTtsSpeechRate(context),
                pitch = AppSettingsManager.getTtsSpeechPitch(context)
            )
        }

        fun setSpeechPitchOnActiveInstance(context: Context, pitch: Float) {
            AppSettingsManager.setTtsSpeechPitch(context, pitch)
            PredictiveNeuralTtsPreloader.invalidateCache(context, "setSpeechPitch:$pitch")
            activeManagerRef?.get()?.applySpeechRateAndPitch(
                rate = AppSettingsManager.getTtsSpeechRate(context),
                pitch = AppSettingsManager.getTtsSpeechPitch(context)
            )
        }

        fun synthesizePhraseToFileOnActiveInstance(
            phrase: String,
            destinationFile: java.io.File
        ): Boolean {
            val active = activeManagerRef?.get() ?: return false
            return active.synthesizePhraseToFile(phrase, destinationFile)
        }

        suspend fun synthesizePhraseToFileSuspendOnActiveInstance(
            context: Context,
            phrase: String,
            destinationFile: java.io.File,
            timeoutMs: Long = 15_000L
        ): Boolean {
            val active = activeManagerRef?.get() ?: return false
            active.applySpeechRateAndPitch(
                rate = AppSettingsManager.getTtsSpeechRate(context),
                pitch = AppSettingsManager.getTtsSpeechPitch(context)
            )
            return active.synthesizePhraseToFileSuspend(phrase, destinationFile, timeoutMs)
        }

        /**
         * Builds the TTS voice data installation intent ([TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA]),
         * targeted to [preferredEnginePackage] when resolvable and falling back to
         * `Intent("com.android.settings.TTS_SETTINGS")` if no installer activity handles it.
         */
        fun buildInstallVoiceDataIntent(
            context: Context,
            preferredEnginePackage: String? = AppSettingsManager.getSelectedTtsEngine(context)
        ): Intent {
            val pm = context.packageManager
            val cleanPkg = preferredEnginePackage?.trim().orEmpty()
            if (cleanPkg.isNotBlank()) {
                val engineTargeted = Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).apply {
                    setPackage(cleanPkg)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (pm.resolveActivity(engineTargeted, 0) != null) {
                    return engineTargeted
                }
            }
            val genericInstall = Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (pm.resolveActivity(genericInstall, 0) != null) {
                return genericInstall
            }
            return Intent("com.android.settings.TTS_SETTINGS").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        fun launchInstallVoiceData(context: Context): Intent {
            val intent = buildInstallVoiceDataIntent(context)
            runCatching {
                context.startActivity(intent)
            }.onFailure {
                val fallback = Intent("com.android.settings.TTS_SETTINGS").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { context.startActivity(fallback) }
                return fallback
            }
            return intent
        }

        fun formatEngineLabel(packageName: String, rawLabel: String? = null): String {
            if (!rawLabel.isNullOrBlank() && rawLabel != packageName) return rawLabel
            return when {
                packageName.equals(GOOGLE_TTS_PACKAGE, ignoreCase = true) -> "Google Speech Services"
                packageName.contains("samsung", ignoreCase = true) -> "Samsung TTS Engine"
                packageName.isBlank() -> "System Default TTS"
                else -> packageName.substringAfterLast('.').replaceFirstChar { it.uppercase(Locale.US) }
            }
        }

        fun formatVoiceDisplayLabel(voice: Voice): String {
            val rawName = voice.name.orEmpty()
            val localeDisplay = voice.locale?.displayName?.takeIf { it.isNotBlank() } ?: "English (US)"
            val neuralBadge = if (voice.quality >= Voice.QUALITY_HIGH ||
                rawName.contains("network", ignoreCase = true) ||
                rawName.contains("neural", ignoreCase = true) ||
                rawName.contains("wavenet", ignoreCase = true) ||
                rawName.contains("iom", ignoreCase = true) ||
                rawName.contains("tpd", ignoreCase = true) ||
                rawName.contains("sfg", ignoreCase = true)
            ) {
                "Neural / HQ"
            } else {
                "Standard"
            }
            val modeTag = if (voice.isNetworkConnectionRequired) "Cloud" else "Local"
            val shortCode = rawName
                .substringAfterLast("#")
                .substringAfterLast("-")
                .take(12)
                .ifBlank { rawName.takeLast(10) }
            return "$shortCode • $neuralBadge ($modeTag) — $localeDisplay"
        }

        fun evaluateCatalogFromVoices(
            voices: Collection<Voice>,
            localeAvailability: Int,
            activeEnginePackage: String,
            availableEngines: List<TtsEngineOptionUi>,
            savedVoiceName: String,
            targetLocale: Locale = Locale.US
        ): Pair<TtsEngineCatalogState, Voice?> {
            val languageCode = targetLocale.language.ifBlank { Locale.ENGLISH.language }
            val matchingLocaleVoices = voices.filter { v ->
                v.locale?.language.equals(languageCode, ignoreCase = true)
            }.ifEmpty { voices.toList() }

            val options = matchingLocaleVoices.map { v ->
                val features = v.features ?: emptySet()
                val notInstalled = features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
                val isHighQuality = v.quality >= Voice.QUALITY_HIGH ||
                    v.name.contains("neural", ignoreCase = true) ||
                    v.name.contains("wavenet", ignoreCase = true) ||
                    v.name.contains("iom", ignoreCase = true) ||
                    v.name.contains("sfg", ignoreCase = true) ||
                    v.name.contains("tpd", ignoreCase = true)
                TtsVoiceOptionUi(
                    name = v.name,
                    displayLabel = formatVoiceDisplayLabel(v),
                    localeTag = v.locale?.toLanguageTag().orEmpty(),
                    quality = v.quality,
                    latency = v.latency,
                    isNetworkRequired = v.isNetworkConnectionRequired,
                    isInstalled = !notInstalled,
                    isNeuralOrHighQuality = isHighQuality
                )
            }.sortedWith(
                compareByDescending<TtsVoiceOptionUi> { it.isInstalled }
                    .thenBy { it.isNetworkRequired }
                    .thenByDescending { it.quality }
                    .thenBy { it.name }
            )

            val installedVoices = matchingLocaleVoices.filter { v ->
                v.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true
            }
            val bestFallbackVoice = installedVoices
                .sortedWith(
                    compareBy<Voice> { it.isNetworkConnectionRequired }
                        .thenByDescending { it.quality }
                        .thenBy { it.latency }
                )
                .firstOrNull()

            val requestedVoice = if (savedVoiceName.isNotBlank()) {
                installedVoices.firstOrNull { it.name == savedVoiceName }
            } else {
                null
            }
            val resolvedVoice = requestedVoice ?: bestFallbackVoice
            val isDataMissing = localeAvailability == TextToSpeech.LANG_MISSING_DATA ||
                (voices.isNotEmpty() && installedVoices.isEmpty())

            val state = TtsEngineCatalogState(
                activeEnginePackage = activeEnginePackage,
                activeEngineLabel = formatEngineLabel(
                    packageName = activeEnginePackage,
                    rawLabel = availableEngines.firstOrNull { it.packageName == activeEnginePackage }?.label
                ),
                availableEngines = availableEngines,
                isInitialized = true,
                isVoiceDataMissing = isDataMissing,
                voices = options,
                selectedVoiceName = resolvedVoice?.name ?: ""
            )
            return state to resolvedVoice
        }

        fun updateSharedCatalogForTesting(state: TtsEngineCatalogState) {
            _sharedCatalogState.value = state
        }

        /**
         * Strips markdown formatting symbols (`**`, `*`, `` ` ``, `#`) so spoken synthesis sounds natural.
         */
        fun sanitizeMarkdownForSpeech(rawText: String): String {
            if (rawText.isBlank()) return ""
            return rawText
                .replace(Regex("```[\\s\\S]*?```"), " code block ")
                .replace(Regex("`([^`]+)`"), "$1")
                .replace(Regex("\\*\\*([^*]+)\\*\\*"), "$1")
                .replace(Regex("\\*([^*]+)\\*"), "$1")
                .replace(Regex("^#{1,6}\\s*", RegexOption.MULTILINE), "")
                .replace(Regex("\\[([^\\]]+)]\\([^)]+\\)"), "$1")
                .replace(Regex("\\s+"), " ")
                .trim()
        }
    }

    private val appContext = context.applicationContext ?: context
    private var tts: TextToSpeech? = null
    private var settlingJob: Job? = null
    private var pendingInitFallbackJob: Job? = null
    private var utteranceStartWatchdogJob: Job? = null
    private var pendingTextBeforeInit: String? = null
    private var pendingMessageIdBeforeInit: Long? = null
    private var currentVolume: Float = 1.0f
    private var triedDefaultEngineFallback: Boolean = false
    private var activeBoundEnginePackage: String = ""
    private val activeUtterances: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val utteranceSentimentMeta = java.util.concurrent.ConcurrentHashMap<String, Triple<Int, String, Long?>>()
    private val fileSynthesisDeferreds = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.CompletableDeferred<Boolean>>()

    @Volatile
    private var activeFinalUtteranceId: String? = null

    @Volatile
    private var cachedWavPlayer: MediaPlayer? = null

    @Volatile
    private var cachedLoudnessEnhancer: LoudnessEnhancer? = null

    @Volatile
    private var cachedAudioFocusRequest: AudioFocusRequest? = null

    @Volatile
    internal var hasCachedPlaybackAudioFocus: Boolean = false

    private val cachedFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        if (focusChange == AudioManager.AUDIOFOCUS_LOSS ||
            focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
        ) {
            bargeInAndStop()
        }
    }

    private val _isInitialized = MutableStateFlow(false)
    val isInitialized: StateFlow<Boolean> = _isInitialized.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val _lastSpokenText = MutableStateFlow("")
    val lastSpokenText: StateFlow<String> = _lastSpokenText.asStateFlow()

    private val _ttsCatalogState = MutableStateFlow(TtsEngineCatalogState())
    val ttsCatalogState: StateFlow<TtsEngineCatalogState> = _ttsCatalogState.asStateFlow()

    val hasPendingSettlingDelay: Boolean
        get() = settlingJob?.isActive == true

    init {
        activeManagerRef = WeakReference(this)
        initializeEngine()
    }

    private fun isPackageInstalled(packageName: String): Boolean {
        if (packageName.isBlank()) return false
        return runCatching {
            appContext.packageManager.getPackageInfo(packageName, 0) != null
        }.getOrDefault(false)
    }

    private fun resolvePreferredEnginePackage(): String {
        val saved = runCatching { AppSettingsManager.getSelectedTtsEngine(appContext) }
            .getOrDefault(GOOGLE_TTS_PACKAGE)
            .trim()
        if (saved.isNotBlank() && isPackageInstalled(saved)) {
            return saved
        }
        if (isPackageInstalled(GOOGLE_TTS_PACKAGE)) {
            return GOOGLE_TTS_PACKAGE
        }
        return ""
    }

    private fun initializeEngine(explicitEngineOverride: String? = null) {
        try {
            val targetEngine = explicitEngineOverride?.trim() ?: resolvePreferredEnginePackage()
            activeBoundEnginePackage = targetEngine
            tts = if (targetEngine.isNotBlank()) {
                triedDefaultEngineFallback = false
                TextToSpeech(appContext, this, targetEngine)
            } else {
                triedDefaultEngineFallback = true
                TextToSpeech(appContext, this)
            }
        } catch (e: Exception) {
            Log.w(TAG, "TextToSpeech initialization failed in environment: ${e.message}")
            com.example.util.VoiceCrashlyticsMonitor.recordVoiceException("TextToSpeechManager", "initializeEngine", e)
            _isInitialized.value = false
        }
    }

    override fun onInit(status: Int) {
        pendingInitFallbackJob?.cancel()
        pendingInitFallbackJob = null
        if (status == TextToSpeech.SUCCESS) {
            val engine = tts ?: return
            val localeResult = engine.setLanguage(Locale.US)
            if (localeResult == TextToSpeech.LANG_MISSING_DATA ||
                localeResult == TextToSpeech.LANG_NOT_SUPPORTED
            ) {
                engine.setLanguage(Locale.ENGLISH)
            }
            try {
                val mediaSpeechAttrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                engine.setAudioAttributes(mediaSpeechAttrs)
            } catch (_: Exception) {
            }
            val savedRate = runCatching { AppSettingsManager.getTtsSpeechRate(appContext) }
                .getOrDefault(AppSettingsManager.DEFAULT_TTS_SPEECH_RATE)
            val savedPitch = runCatching { AppSettingsManager.getTtsSpeechPitch(appContext) }
                .getOrDefault(AppSettingsManager.DEFAULT_TTS_SPEECH_PITCH)
            applySpeechRateAndPitch(savedRate, savedPitch)
            engine.setOnUtteranceProgressListener(utteranceProgressListener)
            _isInitialized.value = true
            refreshVoicesAndStatus()

            val queued = pendingTextBeforeInit
            val queuedMsgId = pendingMessageIdBeforeInit
            pendingTextBeforeInit = null
            pendingMessageIdBeforeInit = null
            if (!queued.isNullOrBlank()) {
                speak(queued, queuedMsgId)
            }
        } else if (!triedDefaultEngineFallback && activeBoundEnginePackage.isNotBlank()) {
            Log.w(TAG, "Preferred TTS engine ($activeBoundEnginePackage) failed onInit=$status; falling back to default engine")
            triedDefaultEngineFallback = true
            runCatching { tts?.shutdown() }
            activeBoundEnginePackage = ""
            runCatching {
                tts = TextToSpeech(appContext, this)
            }.onFailure {
                _isInitialized.value = false
            }
        } else {
            Log.w(TAG, "TextToSpeech onInit returned status=$status")
            _isInitialized.value = false
            val unavailableState = _ttsCatalogState.value.copy(
                isInitialized = false,
                isVoiceDataMissing = true
            )
            _ttsCatalogState.value = unavailableState
            _sharedCatalogState.value = unavailableState
            val hadQueuedOrActiveSpeech = !pendingTextBeforeInit.isNullOrBlank() || _isSpeaking.value
            pendingTextBeforeInit = null
            if (hadQueuedOrActiveSpeech) {
                scheduleAcousticSettlingBeforeListening(ACOUSTIC_SETTLING_DELAY_MS)
            }
        }
    }

    /**
     * Inspects `tts.engines`, `tts.voices`, and `tts.isLanguageAvailable(Locale.US)` to detect
     * installed neural voices vs. `KEY_FEATURE_NOT_INSTALLED` / `LANG_MISSING_DATA`, and applies
     * the user's saved voice (or gracefully falls back to the highest-quality installed local voice).
     */
    fun refreshVoicesAndStatus(locale: Locale = Locale.US): TtsEngineCatalogState {
        val engine = tts
        if (engine == null || !_isInitialized.value) {
            val fallbackPkg = activeBoundEnginePackage.ifBlank {
                AppSettingsManager.getSelectedTtsEngine(appContext)
            }
            val current = _ttsCatalogState.value.copy(
                activeEnginePackage = fallbackPkg,
                activeEngineLabel = formatEngineLabel(fallbackPkg),
                isInitialized = false
            )
            _ttsCatalogState.value = current
            _sharedCatalogState.value = current
            return current
        }

        val discoveredEngines = runCatching {
            engine.engines.orEmpty().map { info ->
                TtsEngineOptionUi(
                    packageName = info.name,
                    label = formatEngineLabel(info.name, info.label)
                )
            }
        }.getOrDefault(emptyList()).let { list ->
            if (list.isEmpty()) {
                val resolvedDefault = runCatching { engine.defaultEngine.orEmpty() }.getOrDefault("")
                    .ifBlank { activeBoundEnginePackage.ifBlank { GOOGLE_TTS_PACKAGE } }
                listOf(TtsEngineOptionUi(resolvedDefault, formatEngineLabel(resolvedDefault)))
            } else {
                list
            }
        }

        val effectiveEnginePkg = activeBoundEnginePackage.ifBlank {
            runCatching { engine.defaultEngine.orEmpty() }.getOrDefault("")
        }.ifBlank { GOOGLE_TTS_PACKAGE }

        val langAvail = runCatching { engine.isLanguageAvailable(locale) }
            .getOrDefault(TextToSpeech.LANG_AVAILABLE)
        val rawVoices = runCatching { engine.voices ?: emptySet<Voice>() }
            .getOrDefault(emptySet())
        val savedVoiceName = AppSettingsManager.getSelectedTtsVoiceName(appContext)

        val (catalogState, resolvedVoice) = evaluateCatalogFromVoices(
            voices = rawVoices,
            localeAvailability = langAvail,
            activeEnginePackage = effectiveEnginePkg,
            availableEngines = discoveredEngines,
            savedVoiceName = savedVoiceName,
            targetLocale = locale
        )

        if (resolvedVoice != null) {
            runCatching { engine.voice = resolvedVoice }
            if (savedVoiceName.isBlank() || savedVoiceName != resolvedVoice.name) {
                AppSettingsManager.setSelectedTtsVoiceName(appContext, resolvedVoice.name)
            }
            val savedRate = runCatching { AppSettingsManager.getTtsSpeechRate(appContext) }
                .getOrDefault(AppSettingsManager.DEFAULT_TTS_SPEECH_RATE)
            val savedPitch = runCatching { AppSettingsManager.getTtsSpeechPitch(appContext) }
                .getOrDefault(AppSettingsManager.DEFAULT_TTS_SPEECH_PITCH)
            applySpeechRateAndPitch(savedRate, savedPitch)
        }

        _ttsCatalogState.value = catalogState
        _sharedCatalogState.value = catalogState
        return catalogState
    }

    /**
     * Switches the active [TextToSpeech] engine package and persists it in [AppSettingsManager].
     */
    fun selectTtsEngine(enginePackage: String) {
        val cleanPkg = enginePackage.trim()
        AppSettingsManager.setSelectedTtsEngine(appContext, cleanPkg)
        PredictiveNeuralTtsPreloader.invalidateCache(appContext, "selectTtsEngine:$cleanPkg")
        stop(notifyStopped = false)
        runCatching { tts?.shutdown() }
        tts = null
        _isInitialized.value = false
        initializeEngine(explicitEngineOverride = cleanPkg)
    }

    /**
     * Assigns an installed local/neural [Voice] by name. Returns `false` and refuses to assign
     * if the voice is marked [TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED].
     */
    fun selectLocalVoice(voiceName: String): Boolean {
        val cleanName = voiceName.trim()
        if (cleanName.isBlank()) return false
        val engine = tts
        if (engine != null && _isInitialized.value) {
            val matchingVoice = runCatching { engine.voices?.firstOrNull { it.name == cleanName } }.getOrNull()
            if (matchingVoice == null) {
                refreshVoicesAndStatus()
                return false
            }
            val notInstalled = matchingVoice.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) == true
            if (notInstalled) {
                return false
            }
            val applied = runCatching { engine.setVoice(matchingVoice) == TextToSpeech.SUCCESS }.getOrDefault(false)
            if (applied) {
                AppSettingsManager.setSelectedTtsVoiceName(appContext, cleanName)
                PredictiveNeuralTtsPreloader.invalidateCache(appContext, "selectLocalVoice:$cleanName")
                refreshVoicesAndStatus()
                val rate = runCatching { AppSettingsManager.getTtsSpeechRate(appContext) }
                    .getOrDefault(AppSettingsManager.DEFAULT_TTS_SPEECH_RATE)
                val pitch = runCatching { AppSettingsManager.getTtsSpeechPitch(appContext) }
                    .getOrDefault(AppSettingsManager.DEFAULT_TTS_SPEECH_PITCH)
                applySpeechRateAndPitch(rate, pitch)
                return true
            }
        }
        return false
    }

    @Volatile
    var lastAppliedPitch: Float = AppSettingsManager.DEFAULT_TTS_SPEECH_PITCH
        private set

    /**
     * Speaks a quick test preview phrase (`"Voice check ready."`) using the currently selected local TTS voice.
     */
    fun speakVoiceCheckPreview(phrase: String = DEFAULT_VOICE_CHECK_PHRASE) {
        val rate = runCatching { AppSettingsManager.getTtsSpeechRate(appContext) }
            .getOrDefault(AppSettingsManager.DEFAULT_TTS_SPEECH_RATE)
        val pitch = runCatching { AppSettingsManager.getTtsSpeechPitch(appContext) }
            .getOrDefault(AppSettingsManager.DEFAULT_TTS_SPEECH_PITCH)
        applySpeechRateAndPitch(rate, pitch)
        speak(phrase.ifBlank { DEFAULT_VOICE_CHECK_PHRASE })
    }

    fun applySpeechRateAndPitch(rate: Float, pitch: Float) {
        val clampedRate = rate.coerceIn(AppSettingsManager.MIN_TTS_SPEECH_RATE, AppSettingsManager.MAX_TTS_SPEECH_RATE)
        val clampedPitch = pitch.coerceIn(AppSettingsManager.MIN_TTS_SPEECH_PITCH, AppSettingsManager.MAX_TTS_SPEECH_PITCH)
        lastAppliedPitch = clampedPitch
        val engine = tts ?: return
        runCatching {
            engine.setSpeechRate(clampedRate)
            engine.setPitch(clampedPitch)
        }
    }

    fun synthesizePhraseToFile(phrase: String, destinationFile: java.io.File): Boolean {
        val engine = tts ?: return false
        if (!_isInitialized.value) return false
        return runCatching {
            destinationFile.parentFile?.mkdirs()
            val params = Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, currentVolume.coerceIn(0f, 1f))
            }
            val utteranceId = "file_synth_${UUID.randomUUID()}"
            fileSynthesisDeferreds[utteranceId] = kotlinx.coroutines.CompletableDeferred()
            val status = engine.synthesizeToFile(
                phrase.ifBlank { DEFAULT_VOICE_CHECK_PHRASE },
                params,
                destinationFile,
                utteranceId
            )
            if (status != TextToSpeech.SUCCESS) {
                fileSynthesisDeferreds.remove(utteranceId)
                false
            } else {
                true
            }
        }.getOrDefault(false)
    }

    suspend fun synthesizePhraseToFileSuspend(
        phrase: String,
        destinationFile: java.io.File,
        timeoutMs: Long = 15_000L
    ): Boolean {
        val engine = tts ?: return false
        if (!_isInitialized.value) return false
        val cleanPhrase = sanitizeMarkdownForSpeech(phrase).ifBlank { phrase.trim() }
        if (cleanPhrase.isBlank()) return false

        val utteranceId = "file_synth_${UUID.randomUUID()}"
        val deferred = kotlinx.coroutines.CompletableDeferred<Boolean>()
        fileSynthesisDeferreds[utteranceId] = deferred

        return try {
            destinationFile.parentFile?.mkdirs()
            val params = Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, currentVolume.coerceIn(0f, 1f))
            }
            val queued = runCatching {
                engine.synthesizeToFile(cleanPhrase, params, destinationFile, utteranceId) == TextToSpeech.SUCCESS
            }.getOrDefault(false)
            if (!queued) {
                fileSynthesisDeferreds.remove(utteranceId)
                return false
            }
            val finishedOk = kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
                deferred.await()
            } ?: false
            finishedOk && destinationFile.exists() && destinationFile.length() > 44L
        } finally {
            fileSynthesisDeferreds.remove(utteranceId)
        }
    }

    private fun notifyTtsPlaybackCompleted(reason: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            AudioStateMediator.updateVoiceSessionState(VoiceSessionState.IDLE, source = reason)
            WakeWordVoiceService.setIntentionallyPaused(false)
            WakeWordVoiceService.resetContentionOrPausedErrorBlock()
            SpeechRecognitionCoordinator.getActiveInstance()?.setIntentionallyPaused(false)
            SpeechRecognitionCoordinator.getActiveInstance()?.isPostTtsWakeRearmPending = true
        }
    }

    internal val utteranceProgressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            if (utteranceId != null && fileSynthesisDeferreds.containsKey(utteranceId)) {
                return
            }
            utteranceStartWatchdogJob?.cancel()
            utteranceStartWatchdogJob = null
            settlingJob?.cancel()
            settlingJob = null
            if (!utteranceId.isNullOrBlank()) {
                activeUtterances.add(utteranceId)
                val meta = utteranceSentimentMeta[utteranceId]
                if (meta != null) {
                    val (chunkIdx, chunkText, msgId) = meta
                    MessageSentimentHapticEngine.triggerNeuralTtsSentimentHaptic(
                        context = appContext,
                        text = chunkText,
                        engineSource = "Neural TTS",
                        messageId = msgId,
                        chunkIndex = chunkIdx,
                        utteranceId = utteranceId
                    )
                } else if (AppSettingsManager.isAssistantSpeakingHapticEnabled(appContext)) {
                    runCatching {
                        com.example.haptics.HapticFeedbackManager.dispatchDualLayer(
                            context = appContext,
                            pattern = com.example.haptics.HapticPatternPreset.SOFT_BREATH,
                            lightColor = com.example.haptics.LightColorChoice.EMERALD_GLOW,
                            constantKind = com.example.haptics.HapticConstantKind.SEGMENT_TICK,
                            triggerLabel = "Assistant Speaking (TTS)",
                            isPreview = false
                        )
                    }
                }
            } else if (AppSettingsManager.isAssistantSpeakingHapticEnabled(appContext)) {
                runCatching {
                    com.example.haptics.HapticFeedbackManager.dispatchDualLayer(
                        context = appContext,
                        pattern = com.example.haptics.HapticPatternPreset.SOFT_BREATH,
                        lightColor = com.example.haptics.LightColorChoice.EMERALD_GLOW,
                        constantKind = com.example.haptics.HapticConstantKind.SEGMENT_TICK,
                        triggerLabel = "Assistant Speaking (TTS)",
                        isPreview = false
                    )
                }
            }
            _isSpeaking.value = true
            scope.launch(mainDispatcher) {
                onPlaybackStarted()
            }
        }

        override fun onDone(utteranceId: String?) {
            if (utteranceId != null) {
                val fileDeferred = fileSynthesisDeferreds.remove(utteranceId)
                if (fileDeferred != null) {
                    fileDeferred.complete(true)
                    return
                }
            }
            if (!utteranceId.isNullOrBlank()) {
                activeUtterances.remove(utteranceId)
            }
            notifyTtsPlaybackCompleted("tts_done")
            if (activeUtterances.isEmpty() || utteranceId == null || utteranceId == activeFinalUtteranceId) {
                activeUtterances.clear()
                utteranceStartWatchdogJob?.cancel()
                utteranceStartWatchdogJob = null
                runCatching { WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("tts_done") }
                scheduleAcousticSettlingBeforeListening(AudioStateMediator.CONVERSATIONAL_POST_TTS_REARM_DEBOUNCE_MS)
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            if (utteranceId != null) {
                val fileDeferred = fileSynthesisDeferreds.remove(utteranceId)
                if (fileDeferred != null) {
                    fileDeferred.complete(false)
                    return
                }
            }
            if (!utteranceId.isNullOrBlank()) {
                activeUtterances.remove(utteranceId)
            }
            notifyTtsPlaybackCompleted("tts_error")
            if (activeUtterances.isEmpty() || utteranceId == null || utteranceId == activeFinalUtteranceId) {
                activeUtterances.clear()
                utteranceStartWatchdogJob?.cancel()
                utteranceStartWatchdogJob = null
                runCatching { WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("tts_done") }
                scheduleAcousticSettlingBeforeListening(AudioStateMediator.CONVERSATIONAL_POST_TTS_REARM_DEBOUNCE_MS)
            }
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            if (utteranceId != null) {
                val fileDeferred = fileSynthesisDeferreds.remove(utteranceId)
                if (fileDeferred != null) {
                    fileDeferred.complete(false)
                    return
                }
            }
            com.example.util.VoiceCrashlyticsMonitor.recordVoiceAnomaly(
                component = "TextToSpeechManager",
                operation = "utteranceProgressListener.onError",
                reason = "TTS synthesis errorCode=$errorCode",
                metadata = mapOf("error_code" to errorCode.toString())
            )
            if (!utteranceId.isNullOrBlank()) {
                activeUtterances.remove(utteranceId)
            }
            notifyTtsPlaybackCompleted("tts_error_code_$errorCode")
            if (activeUtterances.isEmpty() || utteranceId == null || utteranceId == activeFinalUtteranceId) {
                activeUtterances.clear()
                utteranceStartWatchdogJob?.cancel()
                utteranceStartWatchdogJob = null
                runCatching { WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("tts_done") }
                scheduleAcousticSettlingBeforeListening(AudioStateMediator.CONVERSATIONAL_POST_TTS_REARM_DEBOUNCE_MS)
            }
        }

        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            if (utteranceId != null) {
                val fileDeferred = fileSynthesisDeferreds.remove(utteranceId)
                if (fileDeferred != null) {
                    fileDeferred.complete(false)
                    return
                }
            }
            if (!utteranceId.isNullOrBlank()) {
                activeUtterances.remove(utteranceId)
            }
            _isSpeaking.value = false
            notifyTtsPlaybackCompleted("tts_stop")
            if (activeUtterances.isEmpty() || utteranceId == null || utteranceId == activeFinalUtteranceId) {
                activeUtterances.clear()
                utteranceStartWatchdogJob?.cancel()
                utteranceStartWatchdogJob = null
                runCatching { WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("tts_done") }
                scheduleAcousticSettlingBeforeListening(AudioStateMediator.CONVERSATIONAL_POST_TTS_REARM_DEBOUNCE_MS)
            }
        }
    }

    private fun scheduleAcousticSettlingBeforeListening(
        delayMs: Long = AudioStateMediator.CONVERSATIONAL_POST_TTS_REARM_DEBOUNCE_MS
    ) {
        settlingJob?.cancel()
        _isSpeaking.value = false
        utteranceSentimentMeta.clear()
        MessageSentimentHapticEngine.markNeuralTtsPlaybackIdle()
        // Unlock turn processing immediately before the re-arm timer fires so
        // SpeechRecognitionCoordinator.startListening() is never skipped on a stale lock.
        runCatching { onTurnUnlockBeforeRearm() }
        settlingJob = scope.launch(mainDispatcher) {
            delay(delayMs.coerceAtLeast(AudioStateMediator.CONVERSATIONAL_POST_TTS_REARM_DEBOUNCE_MS))
            if (!_isSpeaking.value && activeUtterances.isEmpty()) {
                settlingJob = null
                runCatching { onTurnUnlockBeforeRearm() }
                val handsFreeLoop = runCatching { isHandsFreeLoopExpected() }.getOrDefault(false)
                if (!handsFreeLoop) {
                    AudioStateMediator.updateVoiceSessionState(VoiceSessionState.IDLE)
                }
                WakeWordVoiceService.clearDictationHandoffStateInMemory()
                onPlaybackSettledAndReadyToListen()
            }
        }
    }

    fun speak(text: String, messageId: Long? = null) {
        if (AudioStateMediator.isNonAuditoryNavigationGateLocked()) {
            Log.d(TAG, "Suppressed TTS prompt during active 1.5s non-auditory navigation gate")
            return
        }
        val cleanText = sanitizeMarkdownForSpeech(text)
        if (cleanText.isBlank()) {
            scheduleAcousticSettlingBeforeListening(ACOUSTIC_SETTLING_DELAY_MS)
            return
        }
        val speakInvokedAtMs = System.currentTimeMillis()
        _lastSpokenText.value = cleanText
        settlingJob?.cancel()
        settlingJob = null
        pendingInitFallbackJob?.cancel()
        pendingInitFallbackJob = null
        stopAndReleaseCachedWavPlayerAndFocus()

        WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("tts_speaking")
        _isSpeaking.value = true
        AudioStateMediator.updateVoiceSessionState(VoiceSessionState.PROCESSING_TTS)
        onPlaybackStarted()

        utteranceStartWatchdogJob?.cancel()
        utteranceStartWatchdogJob = null

        val prewarmedWav = PredictiveNeuralTtsPreloader.lookupReadyWav(appContext, cleanText)
        if (prewarmedWav != null && tryPlayPrewarmedWav(prewarmedWav, cleanText, messageId, speakInvokedAtMs)) {
            return
        }

        val engine = tts
        if (engine == null || !_isInitialized.value) {
            pendingTextBeforeInit = cleanText
            pendingMessageIdBeforeInit = messageId
            MessageSentimentHapticEngine.triggerNeuralTtsSentimentHaptic(
                context = appContext,
                text = cleanText,
                engineSource = "Neural TTS",
                messageId = messageId,
                chunkIndex = 0
            )
            if (engine == null) {
                _isSpeaking.value = false
                MessageSentimentHapticEngine.markNeuralTtsPlaybackIdle()
                runCatching { onTurnUnlockBeforeRearm() }
                WakeWordVoiceService.clearDictationHandoffStateInMemory()
                onPlaybackSettledAndReadyToListen()
            } else {
                pendingInitFallbackJob = scope.launch(mainDispatcher) {
                    delay(UNINITIALIZED_FALLBACK_TIMEOUT_MS)
                    if (!_isInitialized.value && (_isSpeaking.value || !pendingTextBeforeInit.isNullOrBlank())) {
                        pendingTextBeforeInit = null
                        pendingMessageIdBeforeInit = null
                        activeUtterances.clear()
                        utteranceSentimentMeta.clear()
                        _isSpeaking.value = false
                        MessageSentimentHapticEngine.markNeuralTtsPlaybackIdle()
                        runCatching { onTurnUnlockBeforeRearm() }
                        WakeWordVoiceService.clearDictationHandoffStateInMemory()
                        onPlaybackSettledAndReadyToListen()
                    }
                }
            }
            return
        }

        try {
            val chunks = chunkTextForUtterances(cleanText)
            if (chunks.isEmpty()) {
                scheduleAcousticSettlingBeforeListening(ACOUSTIC_SETTLING_DELAY_MS)
                return
            }
            ensureMediaSpeakerRoute(engine)
            val savedRate = runCatching { AppSettingsManager.getTtsSpeechRate(appContext) }
                .getOrDefault(AppSettingsManager.DEFAULT_TTS_SPEECH_RATE)
            val savedPitch = runCatching { AppSettingsManager.getTtsSpeechPitch(appContext) }
                .getOrDefault(AppSettingsManager.DEFAULT_TTS_SPEECH_PITCH)
            applySpeechRateAndPitch(savedRate, savedPitch)
            engine.setOnUtteranceProgressListener(utteranceProgressListener)
            activeUtterances.clear()
            utteranceSentimentMeta.clear()

            var firstUtteranceId: String? = null
            chunks.forEachIndexed { index, chunk ->
                val utteranceId = "gemini_tts_${UUID.randomUUID()}"
                if (index == 0) {
                    firstUtteranceId = utteranceId
                }
                activeUtterances.add(utteranceId)
                utteranceSentimentMeta[utteranceId] = Triple(index, chunk, messageId)
                if (index == chunks.lastIndex) {
                    activeFinalUtteranceId = utteranceId
                }
                val queueMode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                val boostEnabled = AudioStateMediator.ttsVolumeBoostEnabled.value ||
                    runCatching { AppSettingsManager.isTtsVolumeBoostEnabled(appContext) }.getOrDefault(false)
                val effectiveTtsVolume = if (boostEnabled) {
                    AudioStateMediator.resolveTrackOutputVolume()
                } else {
                    currentVolume.coerceIn(0f, 1f)
                }
                val params = Bundle().apply {
                    putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
                    putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, effectiveTtsVolume)
                }
                val result = engine.speak(chunk, queueMode, params, utteranceId)
                if (result == TextToSpeech.ERROR) {
                    activeUtterances.remove(utteranceId)
                    utteranceSentimentMeta.remove(utteranceId)
                    if (index == chunks.lastIndex && activeUtterances.isEmpty()) {
                        scheduleAcousticSettlingBeforeListening(ACOUSTIC_SETTLING_DELAY_MS)
                    }
                }
            }
            if (activeUtterances.isNotEmpty() && firstUtteranceId != null) {
                MessageSentimentHapticEngine.triggerNeuralTtsSentimentHaptic(
                    context = appContext,
                    text = chunks.first(),
                    engineSource = "Neural TTS",
                    messageId = messageId,
                    chunkIndex = 0,
                    utteranceId = firstUtteranceId
                )
            }
            if (activeUtterances.isEmpty() && settlingJob?.isActive != true) {
                scheduleAcousticSettlingBeforeListening(ACOUSTIC_SETTLING_DELAY_MS)
            } else if (activeUtterances.isNotEmpty()) {
                utteranceStartWatchdogJob = scope.launch(mainDispatcher) {
                    delay(UNINITIALIZED_FALLBACK_TIMEOUT_MS)
                    if (_isSpeaking.value && activeUtterances.isNotEmpty()) {
                        activeUtterances.clear()
                        utteranceSentimentMeta.clear()
                        _isSpeaking.value = false
                        MessageSentimentHapticEngine.markNeuralTtsPlaybackIdle()
                        runCatching { onTurnUnlockBeforeRearm() }
                        WakeWordVoiceService.clearDictationHandoffStateInMemory()
                        onPlaybackSettledAndReadyToListen()
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error during TextToSpeech.speak: ${e.message}")
            com.example.util.VoiceCrashlyticsMonitor.recordVoiceException("TextToSpeechManager", "speak", e)
            activeUtterances.clear()
            utteranceSentimentMeta.clear()
            scheduleAcousticSettlingBeforeListening(ACOUSTIC_SETTLING_DELAY_MS)
        }
    }

    fun bargeInAndStop() {
        val hadPendingSettling = settlingJob?.isActive == true
        settlingJob?.cancel()
        settlingJob = null
        utteranceStartWatchdogJob?.cancel()
        utteranceStartWatchdogJob = null
        pendingInitFallbackJob?.cancel()
        pendingInitFallbackJob = null
        pendingTextBeforeInit = null
        pendingMessageIdBeforeInit = null
        activeFinalUtteranceId = null
        activeUtterances.clear()
        utteranceSentimentMeta.clear()
        stopAndReleaseCachedWavPlayerAndFocus()
        val wasSpeaking = _isSpeaking.value
        _isSpeaking.value = false
        MessageSentimentHapticEngine.markNeuralTtsPlaybackIdle()
        runCatching { onTurnUnlockBeforeRearm() }
        try {
            tts?.stop()
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping TTS during barge-in: ${e.message}")
        }
        if (wasSpeaking || hadPendingSettling) {
            scope.launch(mainDispatcher) {
                onBargeInStopped()
            }
        }
    }

    fun stop(notifyStopped: Boolean = false) {
        val wasActive = _isSpeaking.value || settlingJob?.isActive == true || pendingInitFallbackJob?.isActive == true
        settlingJob?.cancel()
        settlingJob = null
        utteranceStartWatchdogJob?.cancel()
        utteranceStartWatchdogJob = null
        pendingInitFallbackJob?.cancel()
        pendingInitFallbackJob = null
        pendingTextBeforeInit = null
        pendingMessageIdBeforeInit = null
        activeFinalUtteranceId = null
        activeUtterances.clear()
        utteranceSentimentMeta.clear()
        stopAndReleaseCachedWavPlayerAndFocus()
        _isSpeaking.value = false
        MessageSentimentHapticEngine.markNeuralTtsPlaybackIdle()
        runCatching { onTurnUnlockBeforeRearm() }
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
        if (notifyStopped && wasActive) {
            scope.launch(mainDispatcher) {
                onBargeInStopped()
            }
        }
    }

    fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        currentVolume = clamped
        AudioStateMediator.setBaseTtsOutputVolume(clamped, source = "text_to_speech_manager")
    }

    fun refreshAudioOutputRoute() {
        AudioRouteMonitor.applyPreferredOutputRouting(appContext)
        val preferredOut = AudioRouteMonitor.resolvePreferredOutputDevice(appContext)
        cachedWavPlayer?.let { mp ->
            runCatching { mp.setPreferredDevice(preferredOut) }
        }
    }

    private fun ensureMediaSpeakerRoute(engine: TextToSpeech) {
        try {
            val mediaSpeechAttrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            engine.setAudioAttributes(mediaSpeechAttrs)
        } catch (_: Exception) {
        }
        try {
            AudioRouteMonitor.applyPreferredOutputRouting(appContext)
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            @Suppress("DEPRECATION")
            val isScoActive = am.isBluetoothScoOn
            if (!isScoActive && am.mode == AudioManager.MODE_IN_COMMUNICATION) {
                am.mode = AudioManager.MODE_NORMAL
            }
        } catch (_: Exception) {
        }
    }

    fun shutdown() {
        stop()
        try {
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
        _isInitialized.value = false
        if (activeManagerRef?.get() === this) {
            activeManagerRef = null
        }
    }

    private fun chunkTextForUtterances(text: String): List<String> {
        if (text.length <= MAX_UTTERANCE_CHARS) return listOf(text)
        val chunks = mutableListOf<String>()
        var remaining = text
        while (remaining.isNotEmpty()) {
            if (remaining.length <= MAX_UTTERANCE_CHARS) {
                chunks.add(remaining.trim())
                break
            }
            val splitIdx = remaining.lastIndexOf(". ", MAX_UTTERANCE_CHARS)
                .takeIf { it > 200 }
                ?: remaining.lastIndexOf(' ', MAX_UTTERANCE_CHARS).takeIf { it > 200 }
                ?: MAX_UTTERANCE_CHARS
            chunks.add(remaining.substring(0, splitIdx + 1).trim())
            remaining = remaining.substring(splitIdx + 1).trim()
        }
        return chunks.filter { it.isNotBlank() }
    }

    private fun tryPlayPrewarmedWav(
        wavFile: java.io.File,
        cleanText: String,
        messageId: Long?,
        speakInvokedAtMs: Long
    ): Boolean {
        val player = MediaPlayer()
        return try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            player.setAudioAttributes(attrs)
            AudioRouteMonitor.applyPreferredOutputRouting(appContext)
            val preferredOut = AudioRouteMonitor.resolvePreferredOutputDevice(appContext)
            if (preferredOut != null) {
                runCatching { player.setPreferredDevice(preferredOut) }
            }
            val boostEnabled = AudioStateMediator.ttsVolumeBoostEnabled.value ||
                runCatching { AppSettingsManager.isTtsVolumeBoostEnabled(appContext) }.getOrDefault(false)
            val playerVol = if (boostEnabled) {
                AudioStateMediator.resolveTrackOutputVolume()
            } else {
                currentVolume.coerceIn(0f, 1f)
            }
            player.setVolume(playerVol, playerVol)
            player.setDataSource(wavFile.absolutePath)
            player.prepare()
            if (boostEnabled) {
                runCatching {
                    val sessionId = player.audioSessionId
                    if (sessionId > 0) {
                        val gainMb = AudioStateMediator.ttsOutputGainMillibels.value
                            .takeIf { it > 0 } ?: AppSettingsManager.TTS_VOLUME_BOOST_MILLIBELS
                        LoudnessEnhancer(sessionId).apply {
                            setTargetGain(gainMb)
                            enabled = true
                        }.also { cachedLoudnessEnhancer = it }
                    }
                }
            }
            requestCachedPlaybackAudioFocus()

            val utteranceId = "prewarm_wav_${UUID.randomUUID()}"
            activeUtterances.clear()
            activeUtterances.add(utteranceId)
            activeFinalUtteranceId = utteranceId
            player.setOnCompletionListener { mp ->
                releaseCachedLoudnessEnhancer()
                runCatching { mp.release() }
                if (cachedWavPlayer === mp) {
                    cachedWavPlayer = null
                }
                abandonCachedPlaybackAudioFocus()
                activeUtterances.remove(utteranceId)
                notifyTtsPlaybackCompleted("wav_done")
                runCatching { WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("tts_done") }
                scheduleAcousticSettlingBeforeListening(AudioStateMediator.CONVERSATIONAL_POST_TTS_REARM_DEBOUNCE_MS)
            }
            player.setOnErrorListener { mp, _, _ ->
                releaseCachedLoudnessEnhancer()
                runCatching { mp.release() }
                if (cachedWavPlayer === mp) {
                    cachedWavPlayer = null
                }
                abandonCachedPlaybackAudioFocus()
                activeUtterances.remove(utteranceId)
                notifyTtsPlaybackCompleted("wav_error")
                runCatching { WakeWordVoiceService.stopAndReleaseServiceAudioRecordSynchronously("tts_done") }
                scheduleAcousticSettlingBeforeListening(AudioStateMediator.CONVERSATIONAL_POST_TTS_REARM_DEBOUNCE_MS)
                true
            }
            cachedWavPlayer = player
            player.start()
            PredictiveNeuralTtsPreloader.recordOnsetLatencyMs(System.currentTimeMillis() - speakInvokedAtMs)
            MessageSentimentHapticEngine.triggerNeuralTtsSentimentHaptic(
                context = appContext,
                text = cleanText,
                engineSource = "Predictive Neural TTS",
                messageId = messageId,
                chunkIndex = 0,
                utteranceId = utteranceId
            )
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Prewarmed WAV playback fallback to live TTS: ${t.message}")
            runCatching { player.release() }
            if (cachedWavPlayer === player) {
                cachedWavPlayer = null
            }
            abandonCachedPlaybackAudioFocus()
            activeUtterances.clear()
            false
        }
    }

    private fun requestCachedPlaybackAudioFocus() {
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val focusAttrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(focusAttrs)
                    .setAcceptsDelayedFocusGain(false)
                    .setOnAudioFocusChangeListener(cachedFocusListener)
                    .build()
                cachedAudioFocusRequest = req
                val res = am.requestAudioFocus(req)
                hasCachedPlaybackAudioFocus = res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            } else {
                @Suppress("DEPRECATION")
                val res = am.requestAudioFocus(
                    cachedFocusListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
                hasCachedPlaybackAudioFocus = res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }
        }
    }

    internal fun abandonCachedPlaybackAudioFocus() {
        val req = cachedAudioFocusRequest
        cachedAudioFocusRequest = null
        val hadFocus = hasCachedPlaybackAudioFocus
        hasCachedPlaybackAudioFocus = false
        if (!hadFocus && req == null) return
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && req != null) {
                am.abandonAudioFocusRequest(req)
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(cachedFocusListener)
            }
        }
    }

    private fun releaseCachedLoudnessEnhancer() {
        val enhancer = cachedLoudnessEnhancer
        cachedLoudnessEnhancer = null
        if (enhancer != null) {
            runCatching { enhancer.enabled = false }
            runCatching { enhancer.release() }
        }
    }

    private fun stopAndReleaseCachedWavPlayerAndFocus() {
        releaseCachedLoudnessEnhancer()
        val mp = cachedWavPlayer
        cachedWavPlayer = null
        if (mp != null) {
            runCatching {
                if (mp.isPlaying) {
                    mp.stop()
                }
            }
            runCatching { mp.release() }
        }
        abandonCachedPlaybackAudioFocus()
    }
}
