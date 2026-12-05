package com.example.voice

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.util.AppSettingsManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.util.Locale

object NeuralVoiceBounds {
    const val MIN_PITCH = 0.50f
    const val MAX_PITCH = 2.00f
    const val MIN_SPEECH_RATE = 0.50f
    const val MAX_SPEECH_RATE = 2.00f

    fun clampPitch(raw: Float): Float =
        if (raw.isNaN() || raw.isInfinite()) 1.00f else raw.coerceIn(MIN_PITCH, MAX_PITCH)

    fun clampSpeechRate(raw: Float): Float =
        if (raw.isNaN() || raw.isInfinite()) 1.00f else raw.coerceIn(MIN_SPEECH_RATE, MAX_SPEECH_RATE)
}

enum class NeuralVoiceSwitchMode(val displayLabel: String, val badge: String) {
    AUTO_FALLBACK_CLOUD_TO_OFFLINE("Auto-Fallback (Gemini -> Offline)", "Auto Fallback"),
    CLOUD_GEMINI_ONLY("Gemini Cloud Neural", "Gemini Cloud"),
    OFFLINE_ANDROID_ONLY("Offline Android TTS", "Local Offline")
}

enum class NeuralVoiceTimbrePreset(
    val displayLabel: String,
    val pitchMultiplier: Float,
    val rateMultiplier: Float,
    val defaultCloudPersona: String
) {
    STUDIO_NEUTRAL("Studio Neutral", 1.00f, 1.00f, "Fenrir"),
    WARM_NARRATOR("Warm Narrator", 0.94f, 0.96f, "Aoede"),
    CRISP_ANALYST("Crisp Analyst", 1.06f, 1.08f, "Kore"),
    LOW_BARITONE("Low Baritone", 0.78f, 0.94f, "Charon"),
    BRIGHT_ASSISTANT("Bright Assistant", 1.15f, 1.05f, "Puck")
}

data class NeuralVoiceConversionProfile(
    val switchMode: NeuralVoiceSwitchMode = NeuralVoiceSwitchMode.AUTO_FALLBACK_CLOUD_TO_OFFLINE,
    val timbrePreset: NeuralVoiceTimbrePreset = NeuralVoiceTimbrePreset.STUDIO_NEUTRAL,
    val orionVoicePersona: String = "Fenrir",
    val offlineAndroidVoiceName: String = "",
    val languageTag: String = Locale.US.toLanguageTag(),
    val basePitch: Float = 1.00f,
    val baseSpeechRate: Float = 1.00f
) {
    val effectivePitch: Float
        get() = NeuralVoiceBounds.clampPitch(basePitch * timbrePreset.pitchMultiplier)

    val effectiveSpeechRate: Float
        get() = NeuralVoiceBounds.clampSpeechRate(baseSpeechRate * timbrePreset.rateMultiplier)
}

data class NeuralVoiceDescriptor(
    val id: String,
    val displayLabel: String,
    val languageTag: String,
    val isCloudBacked: Boolean
)

data class NeuralVoiceSynthesisOutcome(
    val backendUsed: NeuralVoiceBackendKind,
    val fallbackTriggered: Boolean,
    val appliedPitch: Float,
    val appliedSpeechRate: Float,
    val voiceDescriptor: NeuralVoiceDescriptor,
    val conversionResult: NeuralAudioConversionResult? = null,
    val diagnosticDetail: String
)

enum class NeuralVoiceBackendKind(val label: String) {
    GEMINI_CLOUD("Gemini Cloud Neural"),
    OFFLINE_ANDROID_TTS("Offline Android TTS"),
    OFFLINE_ACOUSTIC_WAV("Offline Acoustic Safeguard")
}

data class NeuralVoiceEngineTelemetry(
    val activeBackend: NeuralVoiceBackendKind = NeuralVoiceBackendKind.GEMINI_CLOUD,
    val lastFallbackOccurred: Boolean = false,
    val effectivePitch: Float = 1.00f,
    val effectiveSpeechRate: Float = 1.00f,
    val lastDetail: String = "Ready (Auto-Fallback Cloud -> Offline)"
)

/**
 * Pluggable Neural Voice Conversion backend contract allowing seamless switching between
 * local offline Android TTS models and cloud Gemini Neural TTS APIs.
 */
interface NeuralVoiceBackend {
    val kind: NeuralVoiceBackendKind

    fun isAvailable(context: Context): Boolean

    fun availableVoices(context: Context): List<NeuralVoiceDescriptor>

    suspend fun synthesize(
        context: Context,
        text: String,
        profile: NeuralVoiceConversionProfile
    ): NeuralVoiceSynthesisOutcome?
}

class GeminiCloudNeuralVoiceBackend(
    private val availabilityOverride: ((Context) -> Boolean)? = null,
    private val cloudSynthOverride: (suspend (Context, String, NeuralVoiceConversionProfile) -> NeuralAudioConversionResult?)? = null
) : NeuralVoiceBackend {
    override val kind: NeuralVoiceBackendKind = NeuralVoiceBackendKind.GEMINI_CLOUD

    override fun isAvailable(context: Context): Boolean {
        availabilityOverride?.let { return it(context) }
        if (cloudSynthOverride != null) return true
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return true // Assume available in stubbed test containers unless explicitly overridden
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    override fun availableVoices(context: Context): List<NeuralVoiceDescriptor> =
        NeuralVoiceAudioConverter.SUPPORTED_ORION_VOICES.map { name ->
            NeuralVoiceDescriptor(
                id = "gemini_orion_$name",
                displayLabel = "$name (Gemini Neural)",
                languageTag = Locale.US.toLanguageTag(),
                isCloudBacked = true
            )
        }

    override suspend fun synthesize(
        context: Context,
        text: String,
        profile: NeuralVoiceConversionProfile
    ): NeuralVoiceSynthesisOutcome? {
        val clampedPitch = profile.effectivePitch
        val clampedRate = profile.effectiveSpeechRate
        val persona = profile.orionVoicePersona.ifBlank { profile.timbrePreset.defaultCloudPersona }

        val result = cloudSynthOverride?.invoke(context, text, profile)
            ?: NeuralVoiceAudioConverter.convertTextToWav(
                context = context,
                rawText = text,
                requestedVoicePersona = persona,
                preferCloud = true
            )
        if (result == null || result.source != NeuralAudioSource.GEMINI_CLOUD_ORION) {
            return null
        }
        return NeuralVoiceSynthesisOutcome(
            backendUsed = NeuralVoiceBackendKind.GEMINI_CLOUD,
            fallbackTriggered = false,
            appliedPitch = clampedPitch,
            appliedSpeechRate = clampedRate,
            voiceDescriptor = NeuralVoiceDescriptor(
                id = "gemini_orion_$persona",
                displayLabel = "$persona (Gemini Neural)",
                languageTag = profile.languageTag,
                isCloudBacked = true
            ),
            conversionResult = result,
            diagnosticDetail = "Gemini Cloud ($persona) @ pitch=${"%.2f".format(Locale.US, clampedPitch)} rate=${"%.2f".format(Locale.US, clampedRate)}"
        )
    }
}

class LocalOfflineAndroidTtsBackend(
    private val offlineSpeakOverride: (suspend (Context, String, NeuralVoiceConversionProfile) -> Boolean)? = null
) : NeuralVoiceBackend {
    override val kind: NeuralVoiceBackendKind = NeuralVoiceBackendKind.OFFLINE_ANDROID_TTS

    override fun isAvailable(context: Context): Boolean = true

    override fun availableVoices(context: Context): List<NeuralVoiceDescriptor> {
        val catalogVoices = TextToSpeechManager.sharedCatalogState.value.voices
            .filter { !it.isNetworkRequired }
            .map {
                NeuralVoiceDescriptor(
                    id = it.name,
                    displayLabel = it.displayLabel,
                    languageTag = it.localeTag,
                    isCloudBacked = false
                )
            }
        if (catalogVoices.isNotEmpty()) return catalogVoices
        return listOf(
            NeuralVoiceDescriptor(
                id = "en-us-x-sfg-local",
                displayLabel = "Android Local Neural (US English)",
                languageTag = Locale.US.toLanguageTag(),
                isCloudBacked = false
            )
        )
    }

    override suspend fun synthesize(
        context: Context,
        text: String,
        profile: NeuralVoiceConversionProfile
    ): NeuralVoiceSynthesisOutcome {
        val clampedPitch = profile.effectivePitch
        val clampedRate = profile.effectiveSpeechRate
        val targetVoiceId = profile.offlineAndroidVoiceName.trim()

        if (targetVoiceId.isNotBlank()) {
            runCatching {
                TextToSpeechManager.selectVoiceOnActiveInstance(context, targetVoiceId)
            }
        }
        runCatching {
            AppSettingsManager.setTtsSpeechPitch(context, clampedPitch)
            AppSettingsManager.setTtsSpeechRate(context, clampedRate)
            TextToSpeechManager.setSpeechPitchOnActiveInstance(context, clampedPitch)
            TextToSpeechManager.setSpeechRateOnActiveInstance(context, clampedRate)
        }

        val spokeLive = try {
            offlineSpeakOverride?.invoke(context, text, profile)
                ?: TextToSpeechManager.speakTestPreviewOnActiveInstance(text)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            false
        }

        val wavResult = if (!spokeLive) {
            NeuralVoiceAudioConverter.convertTextToWav(
                context = context,
                rawText = text,
                requestedVoicePersona = profile.orionVoicePersona,
                preferCloud = false
            )
        } else {
            null
        }

        val usedKind = if (spokeLive || wavResult?.source == NeuralAudioSource.ANDROID_OFFLINE_NEURAL) {
            NeuralVoiceBackendKind.OFFLINE_ANDROID_TTS
        } else {
            NeuralVoiceBackendKind.OFFLINE_ACOUSTIC_WAV
        }

        return NeuralVoiceSynthesisOutcome(
            backendUsed = usedKind,
            fallbackTriggered = false,
            appliedPitch = clampedPitch,
            appliedSpeechRate = clampedRate,
            voiceDescriptor = NeuralVoiceDescriptor(
                id = targetVoiceId.ifBlank { "android_local_tts" },
                displayLabel = targetVoiceId.ifBlank { "Offline Android TTS" },
                languageTag = profile.languageTag,
                isCloudBacked = false
            ),
            conversionResult = wavResult,
            diagnosticDetail = "${usedKind.label} @ pitch=${"%.2f".format(Locale.US, clampedPitch)} rate=${"%.2f".format(Locale.US, clampedRate)}"
        )
    }
}

/**
 * Scalable coordinator managing [NeuralVoiceConversionProfile], pitch/rate clamping (`0.50f..2.00f`),
 * available voice enumeration, and auto-fallback from Gemini Cloud to Offline Android TTS
 * without altering [TextToSpeechManager] internals or [WakeWordManager.POST_TTS_SETTLE_BUFFER_MS].
 */
object UnifiedNeuralVoiceConversionEngine {
    private const val PREFS_NAME = "gemi_neural_voice_conversion_prefs_v1"
    private const val KEY_SWITCH_MODE = "switch_mode"
    private const val KEY_TIMBRE_PRESET = "timbre_preset"
    private const val KEY_CLOUD_PERSONA = "cloud_persona"
    private const val KEY_OFFLINE_VOICE = "offline_voice"
    private const val KEY_BASE_PITCH = "base_pitch"
    private const val KEY_BASE_RATE = "base_rate"

    private val _profile = MutableStateFlow(NeuralVoiceConversionProfile())
    val profile: StateFlow<NeuralVoiceConversionProfile> = _profile.asStateFlow()

    private val _telemetry = MutableStateFlow(NeuralVoiceEngineTelemetry())
    val telemetry: StateFlow<NeuralVoiceEngineTelemetry> = _telemetry.asStateFlow()

    @Volatile
    private var defaultCloudBackend: NeuralVoiceBackend = GeminiCloudNeuralVoiceBackend()

    @Volatile
    private var defaultOfflineBackend: NeuralVoiceBackend = LocalOfflineAndroidTtsBackend()

    fun init(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val switchMode = prefs.getString(KEY_SWITCH_MODE, null)
            ?.let { raw -> NeuralVoiceSwitchMode.entries.firstOrNull { it.name == raw } }
            ?: NeuralVoiceSwitchMode.AUTO_FALLBACK_CLOUD_TO_OFFLINE
        val preset = prefs.getString(KEY_TIMBRE_PRESET, null)
            ?.let { raw -> NeuralVoiceTimbrePreset.entries.firstOrNull { it.name == raw } }
            ?: NeuralVoiceTimbrePreset.STUDIO_NEUTRAL
        val persona = prefs.getString(KEY_CLOUD_PERSONA, null)?.takeIf { it.isNotBlank() } ?: "Fenrir"
        val offlineVoice = prefs.getString(KEY_OFFLINE_VOICE, null).orEmpty()
        val pitch = NeuralVoiceBounds.clampPitch(prefs.getFloat(KEY_BASE_PITCH, 1.00f))
        val rate = NeuralVoiceBounds.clampSpeechRate(prefs.getFloat(KEY_BASE_RATE, 1.00f))

        _profile.value = NeuralVoiceConversionProfile(
            switchMode = switchMode,
            timbrePreset = preset,
            orionVoicePersona = persona,
            offlineAndroidVoiceName = offlineVoice,
            basePitch = pitch,
            baseSpeechRate = rate
        )
    }

    fun updateProfile(context: Context, transform: (NeuralVoiceConversionProfile) -> NeuralVoiceConversionProfile) {
        val rawUpdated = transform(_profile.value)
        val clamped = rawUpdated.copy(
            basePitch = NeuralVoiceBounds.clampPitch(rawUpdated.basePitch),
            baseSpeechRate = NeuralVoiceBounds.clampSpeechRate(rawUpdated.baseSpeechRate)
        )
        _profile.value = clamped
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_SWITCH_MODE, clamped.switchMode.name)
            .putString(KEY_TIMBRE_PRESET, clamped.timbrePreset.name)
            .putString(KEY_CLOUD_PERSONA, clamped.orionVoicePersona)
            .putString(KEY_OFFLINE_VOICE, clamped.offlineAndroidVoiceName)
            .putFloat(KEY_BASE_PITCH, clamped.basePitch)
            .putFloat(KEY_BASE_RATE, clamped.baseSpeechRate)
            .apply()

        AppSettingsManager.setTtsSpeechPitch(context, clamped.effectivePitch)
        AppSettingsManager.setTtsSpeechRate(context, clamped.effectiveSpeechRate)
    }

    fun listAllAvailableVoices(context: Context): List<NeuralVoiceDescriptor> {
        val cloud = defaultCloudBackend.availableVoices(context)
        val offline = defaultOfflineBackend.availableVoices(context)
        return cloud + offline
    }

    suspend fun synthesizeWithProfile(
        context: Context,
        text: String,
        profileOverride: NeuralVoiceConversionProfile? = null,
        cloudBackend: NeuralVoiceBackend = defaultCloudBackend,
        offlineBackend: NeuralVoiceBackend = defaultOfflineBackend,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ): NeuralVoiceSynthesisOutcome = withContext(ioDispatcher) {
        val activeProfile = (profileOverride ?: _profile.value).let {
            it.copy(
                basePitch = NeuralVoiceBounds.clampPitch(it.basePitch),
                baseSpeechRate = NeuralVoiceBounds.clampSpeechRate(it.baseSpeechRate)
            )
        }
        val cleanText = text.trim().ifBlank { TextToSpeechManager.DEFAULT_VOICE_CHECK_PHRASE }

        var fallbackTriggered = false
        val outcome: NeuralVoiceSynthesisOutcome = when (activeProfile.switchMode) {
            NeuralVoiceSwitchMode.OFFLINE_ANDROID_ONLY -> {
                offlineBackend.synthesize(context, cleanText, activeProfile)
                    ?: fallbackAcousticOutcome(context, cleanText, activeProfile, false)
            }
            NeuralVoiceSwitchMode.CLOUD_GEMINI_ONLY -> {
                val cloudAttempt = tryCloudSafe(cloudBackend, context, cleanText, activeProfile)
                cloudAttempt ?: run {
                    fallbackTriggered = true
                    offlineBackend.synthesize(context, cleanText, activeProfile)
                        ?: fallbackAcousticOutcome(context, cleanText, activeProfile, true)
                }
            }
            NeuralVoiceSwitchMode.AUTO_FALLBACK_CLOUD_TO_OFFLINE -> {
                val cloudAttempt = if (cloudBackend.isAvailable(context)) {
                    tryCloudSafe(cloudBackend, context, cleanText, activeProfile)
                } else {
                    null
                }
                if (cloudAttempt != null) {
                    cloudAttempt
                } else {
                    fallbackTriggered = true
                    offlineBackend.synthesize(context, cleanText, activeProfile)
                        ?: fallbackAcousticOutcome(context, cleanText, activeProfile, true)
                }
            }
        }

        val finalOutcome = outcome.copy(fallbackTriggered = fallbackTriggered)
        _telemetry.value = NeuralVoiceEngineTelemetry(
            activeBackend = finalOutcome.backendUsed,
            lastFallbackOccurred = fallbackTriggered,
            effectivePitch = finalOutcome.appliedPitch,
            effectiveSpeechRate = finalOutcome.appliedSpeechRate,
            lastDetail = if (fallbackTriggered) {
                "Auto-fallback -> ${finalOutcome.diagnosticDetail}"
            } else {
                finalOutcome.diagnosticDetail
            }
        )
        finalOutcome
    }

    private suspend fun tryCloudSafe(
        cloudBackend: NeuralVoiceBackend,
        context: Context,
        text: String,
        profile: NeuralVoiceConversionProfile
    ): NeuralVoiceSynthesisOutcome? {
        return try {
            cloudBackend.synthesize(context, text, profile)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun fallbackAcousticOutcome(
        context: Context,
        text: String,
        profile: NeuralVoiceConversionProfile,
        fallbackTriggered: Boolean
    ): NeuralVoiceSynthesisOutcome {
        val wav = NeuralVoiceAudioConverter.convertTextToWav(
            context = context,
            rawText = text,
            requestedVoicePersona = profile.orionVoicePersona,
            preferCloud = false
        )
        return NeuralVoiceSynthesisOutcome(
            backendUsed = NeuralVoiceBackendKind.OFFLINE_ACOUSTIC_WAV,
            fallbackTriggered = fallbackTriggered,
            appliedPitch = profile.effectivePitch,
            appliedSpeechRate = profile.effectiveSpeechRate,
            voiceDescriptor = NeuralVoiceDescriptor(
                id = "acoustic_safeguard",
                displayLabel = "Offline Acoustic Safeguard",
                languageTag = profile.languageTag,
                isCloudBacked = false
            ),
            conversionResult = wav,
            diagnosticDetail = "Acoustic safeguard @ pitch=${"%.2f".format(Locale.US, profile.effectivePitch)}"
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScalableNeuralVoiceConversionCard(
    samplePhrase: String,
    onAuditionConversion: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val profile by UnifiedNeuralVoiceConversionEngine.profile.collectAsStateWithLifecycle()
    val telemetry by UnifiedNeuralVoiceConversionEngine.telemetry.collectAsStateWithLifecycle()

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("scalable_neural_voice_conversion_card"),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "Neural Voice Conversion Studio",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = telemetry.lastDetail,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("neural_conversion_telemetry_text")
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Text(
                        text = telemetry.activeBackend.label,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            Text(
                text = "Engine Switching Mode",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                NeuralVoiceSwitchMode.entries.forEach { mode ->
                    FilterChip(
                        selected = profile.switchMode == mode,
                        onClick = {
                            UnifiedNeuralVoiceConversionEngine.updateProfile(context) {
                                it.copy(switchMode = mode)
                            }
                        },
                        label = { Text(mode.badge) },
                        leadingIcon = {
                            Icon(
                                imageVector = when (mode) {
                                    NeuralVoiceSwitchMode.AUTO_FALLBACK_CLOUD_TO_OFFLINE -> Icons.Default.GraphicEq
                                    NeuralVoiceSwitchMode.CLOUD_GEMINI_ONLY -> Icons.Default.CloudUpload
                                    NeuralVoiceSwitchMode.OFFLINE_ANDROID_ONLY -> Icons.Default.Settings
                                },
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("neural_switch_mode_${mode.name.lowercase(Locale.US)}")
                    )
                }
            }

            Text(
                text = "Voice Timbre Preset",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                NeuralVoiceTimbrePreset.entries.forEach { preset ->
                    FilterChip(
                        selected = profile.timbrePreset == preset,
                        onClick = {
                            UnifiedNeuralVoiceConversionEngine.updateProfile(context) {
                                it.copy(
                                    timbrePreset = preset,
                                    orionVoicePersona = preset.defaultCloudPersona
                                )
                            }
                        },
                        label = { Text(preset.displayLabel) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("neural_timbre_preset_${preset.name.lowercase(Locale.US)}")
                    )
                }
            }

            Text(
                text = "Cloud Orion Persona (${profile.orionVoicePersona})",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                NeuralVoiceAudioConverter.SUPPORTED_ORION_VOICES.forEach { persona ->
                    FilterChip(
                        selected = profile.orionVoicePersona.equals(persona, ignoreCase = true),
                        onClick = {
                            UnifiedNeuralVoiceConversionEngine.updateProfile(context) {
                                it.copy(orionVoicePersona = persona)
                            }
                        },
                        label = { Text(persona) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("neural_persona_chip_${persona.lowercase(Locale.US)}")
                    )
                }
            }

            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Conversion Pitch (Clamped 0.50x–2.00x)",
                        style = MaterialTheme.typography.labelMedium
                    )
                    Text(
                        text = String.format(Locale.US, "%.2fx (Eff %.2fx)", profile.basePitch, profile.effectivePitch),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.testTag("neural_conversion_pitch_label")
                    )
                }
                Slider(
                    value = profile.basePitch,
                    onValueChange = { raw ->
                        UnifiedNeuralVoiceConversionEngine.updateProfile(context) {
                            it.copy(basePitch = NeuralVoiceBounds.clampPitch(raw))
                        }
                    },
                    valueRange = NeuralVoiceBounds.MIN_PITCH..NeuralVoiceBounds.MAX_PITCH,
                    modifier = Modifier.testTag("neural_conversion_pitch_slider")
                )
            }

            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Conversion Speed (Clamped 0.50x–2.00x)",
                        style = MaterialTheme.typography.labelMedium
                    )
                    Text(
                        text = String.format(Locale.US, "%.2fx (Eff %.2fx)", profile.baseSpeechRate, profile.effectiveSpeechRate),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.testTag("neural_conversion_rate_label")
                    )
                }
                Slider(
                    value = profile.baseSpeechRate,
                    onValueChange = { raw ->
                        UnifiedNeuralVoiceConversionEngine.updateProfile(context) {
                            it.copy(baseSpeechRate = NeuralVoiceBounds.clampSpeechRate(raw))
                        }
                    },
                    valueRange = NeuralVoiceBounds.MIN_SPEECH_RATE..NeuralVoiceBounds.MAX_SPEECH_RATE,
                    modifier = Modifier.testTag("neural_conversion_rate_slider")
                )
            }

            Button(
                onClick = onAuditionConversion,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("neural_conversion_audition_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = "Audition Neural Voice Conversion",
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (samplePhrase.isBlank()) "Audition Neural Voice" else "Audition Active Profile"
                )
            }
        }
    }
}
