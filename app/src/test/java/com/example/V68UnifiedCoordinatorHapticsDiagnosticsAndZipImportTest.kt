package com.example

import android.Manifest
import android.app.Application
import android.content.Context
import android.media.AudioManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.ChatSession
import com.example.data.model.TriggerType
import com.example.data.model.WakeWord
import com.example.haptics.DeviceMotorCapabilityProfile
import com.example.haptics.HapticLightPreferenceRepository
import com.example.haptics.HapticManager
import com.example.haptics.HapticProfilePreset
import com.example.haptics.WakeConfidenceHapticTier
import com.example.importer.CloudUploadStreamStatus
import com.example.importer.ZipChatImportPipeline
import com.example.ui.diagnostics.AllDiagnosticLogsAssembler
import com.example.ui.diagnostics.DiagnosticBundleFormat
import com.example.util.AppSettingsManager
import com.example.voice.AudioStateMediator
import com.example.voice.SpeechRecognitionCoordinator
import com.example.voice.VoiceMicOwner
import com.example.voice.WakeBatterySaverUiState
import com.example.voice.WakeWordManager
import com.example.voice.WakeWordVoiceCoordinator
import com.example.voice.WakeWordVoiceService
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Targeted Robolectric verification suite for Build v68.0 covering:
 * 1. [WakeWordVoiceCoordinator]: local keyword-to-chat routing, `manual_mic_priority_override`
 *    ready-state bypass, passive `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` retention + post-UI-dictation
 *    auto-rearm, unified mic-owner sync, unified sensitivity threshold sync, and Battery Saver
 *    polling cadence scaling (`250ms` -> `1200ms` -> `2400ms`).
 * 2. [HapticManager] & [AudioStateMediator]: confidence-tiered haptics (`PARTIAL_MATCH` vs
 *    `CONFIRMED_TRIGGER`), DataStore toggles (`Wake Word Detected` vs `System Error`), Samsung
 *    Galaxy Note 20 5G (`SM-N981U` LRA) vs Lenovo IdeaTab Gen 2 motor scaling, custom tap-and-hold
 *    rhythm waveform builder, and waveform micro-stutter telemetry.
 * 3. [AllDiagnosticLogsAssembler]: unified `TXT`, `MD`, and `JSON` diagnostic bundle export.
 * 4. [ZipChatImportPipeline]: offline-first compressed `.zip` chunked Room ingestion, Zip-Slip
 *    rejection, separate retryable Cloud Firestore upload stream on failure, and clean retry recovery.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class V68UnifiedCoordinatorHapticsDiagnosticsAndZipImportTest {

    private lateinit var app: Application
    private lateinit var context: Context
    private lateinit var inMemoryDb: AppDatabase

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        context = app.applicationContext
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        AppSettingsManager.ensureInitialized(context)
        HapticLightPreferenceRepository.ensureInitialized(context)
        inMemoryDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        ZipChatImportPipeline.resetForTest()
        HapticManager.configureForTest()
        WakeWordVoiceService.setBatterySaverPaused(false)
        WakeWordVoiceService.setManualMicPriorityOverrideActive(false)
        WakeWordVoiceService.setIntentionallyPaused(false)
    }

    @After
    fun tearDown() {
        ZipChatImportPipeline.resetForTest()
        HapticManager.configureForTest()
        WakeWordVoiceService.setManualMicPriorityOverrideActive(false)
        WakeWordVoiceService.setIntentionallyPaused(false)
        WakeWordVoiceService.abandonCompanionPassiveAudioFocusIfAny(context)
        inMemoryDb.close()
    }

    @Test
    fun wakeWordVoiceCoordinator_routesKeywordsToSpecificChatIds_andRetainsPassiveAudioFocusAfterUiMic() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(SupervisorJob() + dispatcher)
        val wakeManager = WakeWordManager(context, inMemoryDb.wakeWordDao())
        val srCoordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = scope,
            mainDispatcher = dispatcher,
            isContinuousModeEnabled = { true },
            isPassiveWakeListeningEnabled = { true },
            hasActiveWindowFocus = { true },
            autoStartOnWindowFocus = false
        )
        val coordinator = WakeWordVoiceCoordinator(
            context = context,
            wakeWordManager = wakeManager,
            speechRecognitionCoordinator = srCoordinator,
            scope = scope,
            isHandsFreeRadarEnabledProvider = { true },
            isSleepingOrBatteryPausedProvider = { false }
        )

        try {
            val chats = listOf(
                ChatSession(id = 10L, title = "Jimmy's Chat", wakeWord = "hey jimmy", isDefaultWakeChat = true),
                ChatSession(id = 22L, title = "Workbench Lab", wakeWord = "open workbench")
            )
            val wakeWords = listOf(
                WakeWord(
                    id = 1L,
                    phrase = "launch diagnostics chat",
                    chatTitle = "Workbench Lab",
                    targetChatId = 22L,
                    triggerType = TriggerType.CHAT,
                    isEnabled = true
                )
            )
            coordinator.syncKeywordRoutingTable(chats, wakeWords)

            // 1. Verify spoken keyword -> specific ChatSession ID routing
            var openedChatId: Long? = null
            var capturedQuery: String? = null
            val decision = coordinator.evaluateSpokenKeywordAndRoute(
                transcript = "open workbench check motor telemetry",
                chats = chats,
                configuredWakeWords = wakeWords,
                onOpenChat = { targetChat, query, _ ->
                    openedChatId = targetChat.id
                    capturedQuery = query
                }
            )
            assertNotNull("Expected keyword routing decision for 'open workbench'", decision)
            assertEquals(22L, decision?.targetChat?.id)
            assertEquals(22L, openedChatId)
            assertTrue(capturedQuery?.contains("check motor telemetry", ignoreCase = true) == true)

            // 2. Verify manual_mic_priority_override NEVER aborts onSpeechRecognizerReady into PAUSED_OR_IDLE
            WakeWordVoiceService.setManualMicPriorityOverrideActive(true)
            val readyAccepted = coordinator.onSpeechRecognizerReady(
                bypassReason = WakeWordVoiceCoordinator.BYPASS_MANUAL_MIC_PRIORITY_OVERRIDE,
                isDictating = true
            )
            assertTrue("onSpeechRecognizerReady must accept manual_mic_priority_override", readyAccepted)
            assertTrue(coordinator.isListening.value)
            assertEquals(VoiceMicOwner.DICTATING, coordinator.micOwner.value)

            // 3. Verify transitionToPassiveListening after UI dictation retains AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
            //    and synchronizes WakeManager.isListening = true without abandoning focus
            assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK, coordinator.passiveAudioFocusGainMode)
            val resumed = coordinator.transitionToPassiveListening(
                reason = WakeWordVoiceCoordinator.REASON_SERVICE_RESUMED_AFTER_UI_MIC,
                rearmCaptureLoop = false
            )
            assertTrue("transitionToPassiveListening must succeed when Hands-Free Radar is active", resumed)
            assertFalse("Manual mic override must clear upon passive resume", WakeWordVoiceService.isManualMicPriorityOverrideActive)
            assertTrue("WakeWordManager.isListening must be true in passive standby", wakeManager.isListening.value)
            assertTrue("Coordinator.isListening must be true in passive standby", coordinator.isListening.value)
            assertEquals(VoiceMicOwner.WAKE_STANDBY, coordinator.micOwner.value)

            // 4. Verify Battery Saver polling interval scaling & unified sensitivity sync
            assertEquals(
                WakeWordVoiceCoordinator.NORMAL_BACKGROUND_POLLING_INTERVAL_MS,
                coordinator.computeEffectivePollingIntervalMs(
                    batteryState = WakeBatterySaverUiState(batteryPercent = 85),
                    screenOffSaverEnabled = false,
                    lowPowerModePreference = false
                )
            )
            assertEquals(
                WakeWordVoiceCoordinator.BATTERY_SAVER_POLLING_INTERVAL_MS,
                coordinator.computeEffectivePollingIntervalMs(
                    batteryState = WakeBatterySaverUiState(batteryPercent = 30, isSmartBatterySaverThrottled = true),
                    screenOffSaverEnabled = true,
                    lowPowerModePreference = false
                )
            )
            assertEquals(
                WakeWordVoiceCoordinator.DEEP_SAVER_POLLING_INTERVAL_MS,
                coordinator.computeEffectivePollingIntervalMs(
                    batteryState = WakeBatterySaverUiState(batteryPercent = 12, isBelowThresholdUnplugged = true, isWakeBatterySaverActive = true),
                    screenOffSaverEnabled = true,
                    lowPowerModePreference = true
                )
            )

            val syncedSens = coordinator.syncUnifiedSensitivityImmediate(0.84f)
            assertEquals(0.84f, syncedSens, 0.001f)
            assertEquals(0.84f, wakeManager.wakeWordSensitivity, 0.001f)
            assertEquals(0.84f, WakeWordVoiceService.customWakeWordSensitivity, 0.001f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun hapticManager_differentiatesConfidenceTiers_scalesNote20VsIdeaTab_andRecordsWaveformTelemetry() {
        var capturedAmplitudes: IntArray? = null
        var vibrateCount = 0
        var simulatedClock = 50_000L

        HapticLightPreferenceRepository.setVibrationEnabled(context, true)
        HapticLightPreferenceRepository.setWakeWordDetectedHapticEnabled(context, true)
        HapticLightPreferenceRepository.setSystemErrorHapticEnabled(context, true)

        // 1. Samsung Galaxy Note 20 5G (SM-N981U LRA) scaling vs Lenovo IdeaTab Gen 2 boosted scaling
        HapticManager.configureForTest(motorProfileOverride = DeviceMotorCapabilityProfile.SAMSUNG_LRA_PRECISION)
        val (note20Timings, note20Amps) = HapticManager.scaleWaveformForDeviceAndProfile(
            context = context,
            baseTimingsMs = longArrayOf(0L, 40L),
            baseAmplitudes = intArrayOf(0, 180),
            userIntensity = 0.80f,
            profile = HapticProfilePreset.SHARP
        )
        HapticManager.configureForTest(motorProfileOverride = DeviceMotorCapabilityProfile.TABLET_OR_ERM_BOOSTED)
        val (_, ideaTabAmps) = HapticManager.scaleWaveformForDeviceAndProfile(
            context = context,
            baseTimingsMs = longArrayOf(0L, 40L),
            baseAmplitudes = intArrayOf(0, 180),
            userIntensity = 0.80f,
            profile = HapticProfilePreset.SHARP
        )
        assertEquals(2, note20Timings.size)
        assertTrue(
            "IdeaTab ERM gain should boost amplitude >= Note 20 precision LRA amplitude",
            ideaTabAmps[1] >= note20Amps[1]
        )

        // 2. Partial Match vs Confirmed Trigger & System Error DataStore toggle gating
        HapticManager.configureForTest(
            clockMs = { simulatedClock },
            motorProfileOverride = DeviceMotorCapabilityProfile.SAMSUNG_LRA_PRECISION,
            onVibrate = { _, amps, _ ->
                vibrateCount++
                capturedAmplitudes = amps
                true
            }
        )
        HapticManager.recordAudioWaveformSample(0.65f)
        HapticManager.recordAudioWaveformSample(0.88f)

        val partialDelivered = HapticManager.triggerWakeWordConfidenceHaptic(
            context = context,
            matchedPhrase = "Hey Gemi",
            confidenceScore = 0.68f,
            threshold = 0.78f,
            audioTriggerTimestampMs = simulatedClock - 12L,
            appliedSyncOffsetMs = 12
        )
        assertTrue("Partial match near threshold should fire subtle pre-tick", partialDelivered)
        val partialPeak = capturedAmplitudes?.maxOrNull() ?: 0

        simulatedClock += 1_000L
        val confirmedDelivered = HapticManager.triggerWakeWordConfidenceHaptic(
            context = context,
            matchedPhrase = "Hey Gemi",
            confidenceScore = 0.94f,
            threshold = 0.78f,
            audioTriggerTimestampMs = simulatedClock - 80L, // simulate >45ms micro-stutter lag
            appliedSyncOffsetMs = 12
        )
        assertTrue("Confirmed trigger above threshold should fire signature waveform", confirmedDelivered)
        val confirmedPeak = capturedAmplitudes?.maxOrNull() ?: 0
        assertTrue("Confirmed trigger peak ($confirmedPeak) must exceed partial tick ($partialPeak)", confirmedPeak > partialPeak)

        val latestWave = HapticManager.recentTriggerWaveforms.value.firstOrNull()
        assertNotNull(latestWave)
        assertTrue("80ms delta with 12ms scheduled offset must flag micro-stutter", latestWave!!.microStutterDetected)
        assertEquals(WakeConfidenceHapticTier.CONFIRMED_TRIGGER, HapticManager.recentStateTimeline.value.first().confidenceTier)

        // Disable System Error haptics via DataStore toggle and confirm suppression
        HapticLightPreferenceRepository.setSystemErrorHapticEnabled(context, false)
        val countBeforeError = vibrateCount
        val errorDeliveredWhenOff = AudioStateMediator.dispatchSystemErrorHaptic(context, "ERROR_NETWORK")
        assertFalse("System Error haptic must be suppressed when DataStore toggle is off", errorDeliveredWhenOff)
        assertEquals(countBeforeError, vibrateCount)

        // 3. Custom Tap-and-Hold Rhythm Pad waveform builder
        val (customTimings, customAmps) = HapticManager.buildCustomWaveformFromTapHolds(
            holdDurationsMs = listOf(45L, 140L, 60L),
            gapDurationsMs = listOf(55L, 70L)
        )
        assertEquals(6, customTimings.size)
        assertEquals(6, customAmps.size)
        assertEquals(0, customAmps[0])
        assertTrue(customAmps[1] > 0 && customAmps[3] > customAmps[1])
    }

    @Test
    fun allDiagnosticLogsAssembler_exportsTxtMdAndJsonUnifiedBundles() {
        val txt = AllDiagnosticLogsAssembler.assembleAllLogsBundle(
            context = context,
            format = DiagnosticBundleFormat.TXT,
            extraGeneralReportText = "Session Uptime: 5m"
        )
        val md = AllDiagnosticLogsAssembler.assembleAllLogsBundle(
            context = context,
            format = DiagnosticBundleFormat.MD,
            extraGeneralReportText = "Session Uptime: 5m"
        )
        val json = AllDiagnosticLogsAssembler.assembleAllLogsBundle(
            context = context,
            format = DiagnosticBundleFormat.JSON,
            extraGeneralReportText = "Session Uptime: 5m"
        )

        assertTrue(txt.contains("GEMI UNIFIED ALL-SUBSYSTEM DIAGNOSTIC LOG BUNDLE"))
        assertTrue(md.startsWith("# Gemi Unified Diagnostic Log Bundle"))
        assertTrue(json.trim().startsWith("{") && json.contains("\"hapticConfig\"") && json.contains("\"hapticTimeline\""))
    }

    @Test
    fun zipChatImportPipeline_streamsOfflineFirstIntoRoom_rejectsZipSlip_andSupportsCloudRetry() = runBlocking {
        // Verify Zip-Slip traversal protection
        assertFalse(ZipChatImportPipeline.isSafeReadableChatEntry("../../etc/passwd", isDirectory = false))
        assertFalse(ZipChatImportPipeline.isSafeReadableChatEntry("/abs/evil.json", isDirectory = false))
        assertTrue(ZipChatImportPipeline.isSafeReadableChatEntry("exports/long_history.txt", isDirectory = false))

        // Build an in-memory .zip archive containing a multi-turn conversation
        val zipBytes = ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(ZipEntry("../traversal_ignored.txt"))
                zos.write("User: malicious".toByteArray(Charsets.UTF_8))
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("takeout/note20_long_session.txt"))
                val transcript = buildString {
                    for (i in 1..65) {
                        append("User: Question number $i about Galaxy Note 20 5G and IdeaTab tuning?\n")
                        append("Model: Detailed engineering answer number $i with acoustic & haptic metrics.\n\n")
                    }
                }
                zos.write(transcript.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            baos.toByteArray()
        }

        // First cloud upload attempt fails (simulating offline / network error), second succeeds on Retry
        var cloudAttempts = 0
        ZipChatImportPipeline.configureForTest { _, messages ->
            cloudAttempts++
            if (cloudAttempts == 1) {
                Result.failure(IllegalStateException("Simulated offline network drop"))
            } else {
                Result.success(messages.size)
            }
        }

        val importedChatId = ZipChatImportPipeline.importZipInputStreamOfflineFirst(
            context = context,
            inputStream = ByteArrayInputStream(zipBytes),
            archiveFileName = "note20_long_session.zip",
            chatDao = inMemoryDb.chatDao(),
            enableBackgroundFirestoreUpload = true,
            launchCloudAsync = false
        )

        assertNotNull("Offline-first ZIP import must succeed locally even when cloud fails", importedChatId)
        val localMessages = inMemoryDb.chatDao().getMessagesForChatSync(importedChatId!!)
        assertTrue("Expected >= 120 chunked messages persisted locally in Room, got ${localMessages.size}", localMessages.size >= 120)

        val failedCloudState = ZipChatImportPipeline.activeCloudStreams.value.firstOrNull { it.chatId == importedChatId }
        assertNotNull("Separate Cloud Firestore stream state must be published", failedCloudState)
        assertEquals(CloudUploadStreamStatus.FAILED_RETRYABLE, failedCloudState!!.status)
        assertTrue("Failed cloud upload must expose canRetry = true", failedCloudState.canRetry)

        // Now invoke retry and verify completion
        val retrySucceeded = ZipChatImportPipeline.startOrRetryCloudUploadForChat(
            context = context,
            chatId = importedChatId,
            chatDao = inMemoryDb.chatDao(),
            existingStreamId = failedCloudState.streamId
        )
        assertTrue("Cloud retry must succeed once connectivity recovers", retrySucceeded)
        val completedCloudState = ZipChatImportPipeline.activeCloudStreams.value.firstOrNull { it.streamId == failedCloudState.streamId }
        assertEquals(CloudUploadStreamStatus.COMPLETED, completedCloudState?.status)
        assertFalse(completedCloudState?.canRetry ?: true)
    }
}
