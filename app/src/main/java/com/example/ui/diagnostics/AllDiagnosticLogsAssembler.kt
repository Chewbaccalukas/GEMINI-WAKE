package com.example.ui.diagnostics

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import com.example.haptics.HapticLightPreferenceRepository
import com.example.haptics.HapticManager
import com.example.importer.ZipChatImportPipeline
import com.example.util.ClipboardHelper
import com.example.voice.AudioStateMediator
import com.example.voice.BatterySaverMonitorWorker
import com.example.voice.LocalKeywordSpotterEngine
import com.example.voice.SpeechRecognitionCoordinator
import com.example.voice.VoiceInteractionLogEntry
import com.example.voice.WakeNearMissDiagnosticsRegistry
import com.example.voice.WakeWordLogEntry
import com.example.voice.WakeWordRoutingEngine
import com.example.voice.WakeWordVoiceService
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class DiagnosticBundleFormat(
    val label: String,
    val extension: String,
    val mimeType: String
) {
    TXT("TXT", "txt", "text/plain"),
    MD("Markdown", "md", "text/markdown"),
    JSON("JSON", "json", "application/json")
}

/**
 * Unified multi-subsystem diagnostic logs assembler supporting Copy All, Share All, and Save-As
 * across selectable `TXT`, `MD`, and `JSON` formats so developers can inspect audio focus,
 * wake-word routing, haptic motor waveforms/micro-stutters, battery throttling, and chunked
 * `.zip` import streams in a single bundle.
 */
object AllDiagnosticLogsAssembler {

    private const val MAX_CLIPBOARD_SAFE_CHARS = SpeechRecognitionCoordinator.MAX_CLIPBOARD_CHARS

    fun buildSuggestedFileName(
        format: DiagnosticBundleFormat,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val sdf = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
        return "gemi_all_diagnostics_${sdf.format(Date(nowMs))}.${format.extension}"
    }

    fun assembleAllLogsBundle(
        context: Context?,
        format: DiagnosticBundleFormat,
        wakeWordLogs: List<WakeWordLogEntry> = emptyList(),
        srTraceEntries: List<String> = SpeechRecognitionCoordinator.getLatestSrTraceRingBufferSnapshot(100),
        voiceHistoryEntries: List<VoiceInteractionLogEntry> = WakeWordRoutingEngine.voiceInteractionHistory.value,
        extraGeneralReportText: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        return when (format) {
            DiagnosticBundleFormat.TXT -> buildPlainTextBundle(
                context = context,
                wakeWordLogs = wakeWordLogs,
                srTraceEntries = srTraceEntries,
                voiceHistoryEntries = voiceHistoryEntries,
                extraGeneralReportText = extraGeneralReportText,
                nowMs = nowMs
            )
            DiagnosticBundleFormat.MD -> buildMarkdownBundle(
                context = context,
                wakeWordLogs = wakeWordLogs,
                srTraceEntries = srTraceEntries,
                voiceHistoryEntries = voiceHistoryEntries,
                extraGeneralReportText = extraGeneralReportText,
                nowMs = nowMs
            )
            DiagnosticBundleFormat.JSON -> buildJsonBundle(
                context = context,
                wakeWordLogs = wakeWordLogs,
                srTraceEntries = srTraceEntries,
                voiceHistoryEntries = voiceHistoryEntries,
                extraGeneralReportText = extraGeneralReportText,
                nowMs = nowMs
            )
        }
    }

    fun copyAllLogsToClipboard(
        context: Context,
        bundleContent: String,
        label: String = "Gemi Unified Diagnostic Bundle"
    ): Boolean {
        val safePayload = if (bundleContent.length > MAX_CLIPBOARD_SAFE_CHARS) {
            bundleContent.take(MAX_CLIPBOARD_SAFE_CHARS - 120) +
                "\n\n[TRUNCATED AT $MAX_CLIPBOARD_SAFE_CHARS CHARS FOR ANDROID BINDER CLIPBOARD SAFETY — USE SAVE AS / SHARE FOR FULL ARCHIVE]"
        } else {
            bundleContent
        }
        return ClipboardHelper.copyPlainText(context, label, safePayload)
    }

    fun writeAllLogsToUri(
        context: Context,
        uri: Uri,
        bundleContent: String
    ): Boolean {
        return try {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(bundleContent.toByteArray(Charsets.UTF_8))
                out.flush()
            } != null
        } catch (_: Throwable) {
            false
        }
    }

    fun exportAllLogsToCacheFile(
        context: Context,
        format: DiagnosticBundleFormat,
        bundleContent: String,
        nowMs: Long = System.currentTimeMillis()
    ): File {
        val dir = File(context.cacheDir, "exported_diagnostic_bundles").apply { mkdirs() }
        val file = File(dir, buildSuggestedFileName(format, nowMs))
        file.writeText(bundleContent, Charsets.UTF_8)
        return file
    }

    fun shareAllLogsBundle(
        context: Context,
        format: DiagnosticBundleFormat,
        bundleContent: String
    ): File {
        val file = exportAllLogsToCacheFile(context, format, bundleContent)
        runCatching {
            val contentUri = runCatching {
                FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file
                )
            }.getOrNull()

            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = format.mimeType
                putExtra(Intent.EXTRA_SUBJECT, "Gemi All Diagnostic Logs (${file.name})")
                putExtra(
                    Intent.EXTRA_TEXT,
                    bundleContent.take(MAX_CLIPBOARD_SAFE_CHARS)
                )
                if (contentUri != null) {
                    putExtra(Intent.EXTRA_STREAM, contentUri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            val chooser = Intent.createChooser(sendIntent, "Share All Diagnostic Logs (${format.label})").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
        }
        return file
    }

    private fun buildPlainTextBundle(
        context: Context?,
        wakeWordLogs: List<WakeWordLogEntry>,
        srTraceEntries: List<String>,
        voiceHistoryEntries: List<VoiceInteractionLogEntry>,
        extraGeneralReportText: String?,
        nowMs: Long
    ): String {
        val tsFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        val hapticConfig = HapticLightPreferenceRepository.configState.value
        val motorProfile = HapticManager.resolveDeviceMotorProfile(context)
        val hapticTimeline = HapticManager.recentStateTimeline.value
        val waveformRecords = HapticManager.recentTriggerWaveforms.value
        val spotterTelemetry = LocalKeywordSpotterEngine.telemetryState.value
        val nearMisses = WakeNearMissDiagnosticsRegistry.entriesFlow.value
        val batteryState = BatterySaverMonitorWorker.batterySaverUiState.value
        val discipline = AudioStateMediator.disciplineState.value
        val localZipStreams = ZipChatImportPipeline.activeLocalStreams.value
        val cloudZipStreams = ZipChatImportPipeline.activeCloudStreams.value

        return buildString {
            appendLine("======================================================================")
            appendLine("            GEMI UNIFIED ALL-SUBSYSTEM DIAGNOSTIC LOG BUNDLE          ")
            appendLine("======================================================================")
            appendLine("Generated At       : ${tsFmt.format(Date(nowMs))}")
            appendLine("Device Hardware    : ${Build.MANUFACTURER} ${Build.MODEL} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("Motor Capability   : ${motorProfile.displayLabel} (gain=${motorProfile.gainScale}x)")
            val hwFx = AudioStateMediator.hardwareEffectsStatus.value
            appendLine("Voice FSM / Mic    : fsm=${AudioStateMediator.voiceSessionState.value.name} | micOwner=${AudioStateMediator.micOwner.value.label} | focusMutex=${AudioStateMediator.hasPassiveOrActiveAudioFocus.value}")
            appendLine("Hardware AEC / NS  : aec=${hwFx.aecActive}/${hwFx.aecAvailable} | ns=${hwFx.nsActive}/${hwFx.nsAvailable} | sessionId=${hwFx.audioSessionId}")
            appendLine("Service Recognition: phase=${WakeWordVoiceService.serviceRecognitionState.value.phase.name} | listening=${WakeWordVoiceService.serviceRecognitionState.value.isListening} | manualOverride=${WakeWordVoiceService.isManualMicPriorityOverrideActive}")
            appendLine("Conversation VAD   : prefix=\"${spotterTelemetry.customWakeWord}\" | threshold=${(spotterTelemetry.sensitivityThreshold * 100).toInt()}% | vadSilenceMs=${AudioStateMediator.CONVERSATIONAL_VAD_SILENCE_MS} | postTtsMs=${AudioStateMediator.CONVERSATIONAL_POST_TTS_REARM_DEBOUNCE_MS} | rms=${String.format(Locale.US, "%.1f dB", spotterTelemetry.computedRmsDb)}")
            appendLine("Haptic Config      : profile=${hapticConfig.activeProfile.displayName} | wakeHaptic=${hapticConfig.wakeWordDetectedHapticEnabled} | sysErrHaptic=${hapticConfig.systemErrorHapticEnabled} | syncOffset=${hapticConfig.hapticAudioSyncOffsetMs}ms | customPattern=${hapticConfig.useCustomWakeHapticPattern}")
            appendLine("Battery & Saver    : ${batteryState.detailSummary}")
            appendLine("Audio Discipline   : suppressed=${discipline.suppressedAudibleCount} | deferred=${discipline.deferredAudibleCount} | consolidatedChimes=${discipline.consolidatedChimeCount}")

            if (!extraGeneralReportText.isNullOrBlank()) {
                appendLine()
                appendLine("--- [A] SESSION GENERAL DIAGNOSTIC SNAPSHOT ---")
                appendLine(extraGeneralReportText.trim())
            }

            appendLine()
            appendLine("--- [B] LAST 10 DETECTED VOICE COMMANDS & CHAT DESTINATIONS (${voiceHistoryEntries.take(10).size}) ---")
            if (voiceHistoryEntries.isEmpty()) {
                appendLine("(None recorded)")
            } else {
                voiceHistoryEntries.take(10).forEachIndexed { idx, item ->
                    appendLine(
                        "#${idx + 1} [${tsFmt.format(Date(item.timestampEpochMs))}] wake=\"${item.detectedWakePhrase}\" -> chat=\"${item.targetChatTitle ?: "None"}\" (id=${item.targetChatId ?: -1}) | outcome=${item.routingOutcome.name} | conf=${(item.confidenceScore * 100).toInt()}% | transcript=\"${item.rawTranscript}\""
                    )
                }
            }

            appendLine()
            appendLine("--- [C] HAPTIC TIMELINE & WAVEFORM MICRO-STUTTER EVENTS (${hapticTimeline.size}) ---")
            if (hapticTimeline.isEmpty()) {
                appendLine("(No haptic events recorded yet)")
            } else {
                hapticTimeline.take(25).forEach { sample ->
                    appendLine(
                        "[${tsFmt.format(Date(sample.hapticInitiatedAtMs))}] type=${sample.eventType} | state=${sample.stateMachinePhase} | dur=${sample.durationMs}ms | offset=${sample.scheduledSyncOffsetMs}ms | jitter=${sample.actualMicroStutterDeltaMs}ms | amp=${sample.peakAmplitude} | delivered=${sample.hardwareDelivered}${sample.droppedSignalReason?.let { " ($it)" }.orEmpty()}"
                    )
                }
            }
            if (waveformRecords.isNotEmpty()) {
                appendLine("Recent Waveform Trigger Snapshots (${waveformRecords.size}):")
                waveformRecords.take(10).forEach { wf ->
                    appendLine(
                        "  * ${wf.triggerLabel}: audioTs=${wf.audioTriggerTimestampMs} -> hapticTs=${wf.hapticInitiatedTimestampMs} (dur=${wf.hapticDurationMs}ms, microStutter=${wf.microStutterDetected}, dropped=${wf.signalDropped})"
                    )
                }
            }

            appendLine()
            appendLine("--- [D] SPEECH RECOGNITION [SR-Trace] RING BUFFER (${srTraceEntries.size}) ---")
            if (srTraceEntries.isEmpty()) {
                appendLine("(Empty)")
            } else {
                srTraceEntries.forEach { appendLine(it) }
            }

            appendLine()
            appendLine("--- [E] WAKE WORD ENGINE & NEAR-MISS LOGS (triggers=${wakeWordLogs.size}, nearMisses=${nearMisses.size}) ---")
            wakeWordLogs.take(25).forEach { log ->
                appendLine("[${tsFmt.format(Date(log.timestamp))}] Wake=\"${log.wakeWord}\" -> Chat=\"${log.chatTitle}\" (${String.format(Locale.US, "%.1f dB", log.rmsDb)})")
            }
            nearMisses.take(15).forEach { nm ->
                appendLine("[NEAR-MISS] $nm")
            }

            appendLine()
            appendLine("--- [F] DEDICATED ZIP CHAT IMPORT & CLOUD UPLOAD STREAMS ---")
            if (localZipStreams.isEmpty() && cloudZipStreams.isEmpty()) {
                appendLine("(No ZIP import streams run in this session)")
            } else {
                localZipStreams.forEach { ls ->
                    appendLine("[LOCAL ZIP] ${ls.archiveFileName}: msgs=${ls.importedMessages}, chunks=${ls.processedChunks}, pct=${(ls.percentage * 100).toInt()}%, running=${ls.isRunning}, status=${ls.statusMessage}")
                }
                cloudZipStreams.forEach { cs ->
                    appendLine("[CLOUD UPLOAD] chat=${cs.chatTitle} (id=${cs.chatId}): ${cs.uploadedMessages}/${cs.totalMessages} msgs, status=${cs.status.name}, retry=${cs.canRetry}, detail=${cs.statusMessage}")
                }
            }
        }.trimEnd()
    }

    private fun buildMarkdownBundle(
        context: Context?,
        wakeWordLogs: List<WakeWordLogEntry>,
        srTraceEntries: List<String>,
        voiceHistoryEntries: List<VoiceInteractionLogEntry>,
        extraGeneralReportText: String?,
        nowMs: Long
    ): String {
        val plain = buildPlainTextBundle(
            context = context,
            wakeWordLogs = wakeWordLogs,
            srTraceEntries = srTraceEntries,
            voiceHistoryEntries = voiceHistoryEntries,
            extraGeneralReportText = extraGeneralReportText,
            nowMs = nowMs
        )
        return buildString {
            appendLine("# Gemi Unified Diagnostic Log Bundle")
            appendLine()
            appendLine("- **Device**: `${Build.MANUFACTURER} ${Build.MODEL}` (SDK `${Build.VERSION.SDK_INT}`)")
            appendLine("- **Voice FSM**: `${AudioStateMediator.voiceSessionState.value.name}` | **Mic Owner**: `${AudioStateMediator.micOwner.value.label}` | **AEC/NS**: `aec=${AudioStateMediator.hardwareEffectsStatus.value.aecActive} ns=${AudioStateMediator.hardwareEffectsStatus.value.nsActive}`")
            appendLine("- **Haptic Profile**: `${HapticLightPreferenceRepository.configState.value.activeProfile.displayName}` (`${HapticLightPreferenceRepository.configState.value.hapticAudioSyncOffsetMs} ms` sync offset)")
            appendLine()
            appendLine("```text")
            appendLine(plain)
            appendLine("```")
        }.trimEnd()
    }

    private fun buildJsonBundle(
        context: Context?,
        wakeWordLogs: List<WakeWordLogEntry>,
        srTraceEntries: List<String>,
        voiceHistoryEntries: List<VoiceInteractionLogEntry>,
        extraGeneralReportText: String?,
        nowMs: Long
    ): String {
        val hapticConfig = HapticLightPreferenceRepository.configState.value
        val motorProfile = HapticManager.resolveDeviceMotorProfile(context)
        val spotter = LocalKeywordSpotterEngine.telemetryState.value
        val battery = BatterySaverMonitorWorker.batterySaverUiState.value

        val root = JSONObject().apply {
            put("generatedAtEpochMs", nowMs)
            put("deviceManufacturer", Build.MANUFACTURER)
            put("deviceModel", Build.MODEL)
            put("sdkInt", Build.VERSION.SDK_INT)
            put("motorCapabilityProfile", motorProfile.name)
            put("voiceSessionState", AudioStateMediator.voiceSessionState.value.name)
            put("voiceActivityState", AudioStateMediator.voiceActivityState.value.name)
            put("micOwner", AudioStateMediator.micOwner.value.label)
            put("passiveOrActiveAudioFocusHeld", AudioStateMediator.hasPassiveOrActiveAudioFocus.value)
            put("hardwareAudioEffects", JSONObject().apply {
                val hwFx = AudioStateMediator.hardwareEffectsStatus.value
                put("aecAvailable", hwFx.aecAvailable)
                put("aecActive", hwFx.aecActive)
                put("nsAvailable", hwFx.nsAvailable)
                put("nsActive", hwFx.nsActive)
                put("audioSessionId", hwFx.audioSessionId)
            })
            put("spotter", JSONObject().apply {
                put("customWakeWord", spotter.customWakeWord)
                put("sensitivityThreshold", spotter.sensitivityThreshold.toDouble())
                put("combinedSpotterConfidence", spotter.combinedSpotterConfidence.toDouble())
                put("computedRmsDb", spotter.computedRmsDb.toDouble())
            })
            put("hapticConfig", JSONObject().apply {
                put("profile", hapticConfig.activeProfile.id)
                put("wakeWordDetectedHapticEnabled", hapticConfig.wakeWordDetectedHapticEnabled)
                put("systemErrorHapticEnabled", hapticConfig.systemErrorHapticEnabled)
                put("hapticAudioSyncOffsetMs", hapticConfig.hapticAudioSyncOffsetMs)
                put("useCustomWakeHapticPattern", hapticConfig.useCustomWakeHapticPattern)
            })
            put("batterySaver", JSONObject().apply {
                put("batteryPercent", battery.batteryPercent)
                put("isCharging", battery.isCharging)
                put("isWakeBatterySaverActive", battery.isWakeBatterySaverActive)
                put("summary", battery.detailSummary)
            })
            put("lastTenVoiceCommands", JSONArray().apply {
                voiceHistoryEntries.take(10).forEach { entry ->
                    put(JSONObject().apply {
                        put("timestampEpochMs", entry.timestampEpochMs)
                        put("detectedWakePhrase", entry.detectedWakePhrase)
                        put("rawTranscript", entry.rawTranscript)
                        put("confidenceScore", entry.confidenceScore.toDouble())
                        put("routingOutcome", entry.routingOutcome.name)
                        put("targetChatId", entry.targetChatId ?: -1L)
                        put("targetChatTitle", entry.targetChatTitle ?: "")
                    })
                }
            })
            put("hapticTimeline", JSONArray().apply {
                HapticManager.recentStateTimeline.value.take(30).forEach { s ->
                    put(JSONObject().apply {
                        put("audioTriggerAtMs", s.audioTriggerAtMs)
                        put("hapticInitiatedAtMs", s.hapticInitiatedAtMs)
                        put("durationMs", s.durationMs)
                        put("scheduledSyncOffsetMs", s.scheduledSyncOffsetMs)
                        put("actualMicroStutterDeltaMs", s.actualMicroStutterDeltaMs)
                        put("stateMachinePhase", s.stateMachinePhase)
                        put("eventType", s.eventType)
                        put("peakAmplitude", s.peakAmplitude)
                        put("hardwareDelivered", s.hardwareDelivered)
                        put("droppedSignalReason", s.droppedSignalReason ?: "")
                    })
                }
            })
            put("srTraceRingBuffer", JSONArray().apply {
                srTraceEntries.forEach { put(it) }
            })
            put("wakeWordLogs", JSONArray().apply {
                wakeWordLogs.take(30).forEach { w ->
                    put(JSONObject().apply {
                        put("timestamp", w.timestamp)
                        put("wakeWord", w.wakeWord)
                        put("chatTitle", w.chatTitle)
                        put("rmsDb", w.rmsDb.toDouble())
                    })
                }
            })
            put("zipImportStreams", JSONObject().apply {
                put("localStreams", JSONArray().apply {
                    ZipChatImportPipeline.activeLocalStreams.value.forEach { ls ->
                        put(JSONObject().apply {
                            put("streamId", ls.streamId)
                            put("archiveFileName", ls.archiveFileName)
                            put("importedMessages", ls.importedMessages)
                            put("processedChunks", ls.processedChunks)
                            put("percentage", ls.percentage.toDouble())
                            put("isRunning", ls.isRunning)
                            put("statusMessage", ls.statusMessage)
                        })
                    }
                })
                put("cloudStreams", JSONArray().apply {
                    ZipChatImportPipeline.activeCloudStreams.value.forEach { cs ->
                        put(JSONObject().apply {
                            put("streamId", cs.streamId)
                            put("chatId", cs.chatId)
                            put("chatTitle", cs.chatTitle)
                            put("uploadedMessages", cs.uploadedMessages)
                            put("totalMessages", cs.totalMessages)
                            put("status", cs.status.name)
                            put("canRetry", cs.canRetry)
                        })
                    }
                })
            })
            if (!extraGeneralReportText.isNullOrBlank()) {
                put("sessionGeneralSnapshot", extraGeneralReportText)
            }
        }
        return root.toString(2)
    }
}
