package com.example

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.coupler.ChromeBridgeSocketManager
import com.example.profile.AcousticRoomNoiseCalibrator
import com.example.profile.BlacklistedDeltaEntry
import com.example.profile.CalibrationStatus
import com.example.profile.DeviceProfileEnvelope
import com.example.profile.DeviceProfileParameters
import com.example.profile.DiagnosticBaselineMetrics
import com.example.profile.HardwareProfileModels
import com.example.profile.HardwareProfileOptimizerAndSyncManager
import com.example.profile.HardwareTargetKey
import com.example.profile.ProfileVerificationState
import com.example.profile.RoomAcousticsIntent
import com.example.profile.SyncCheckupStatus
import com.example.ui.components.DeviceProfileSettingsTabContent
import com.example.ui.components.HardwareProfileProbationAndSyncBanner
import com.example.ui.theme.GeminiWakeTheme
import com.example.util.AppSettingsManager
import com.example.util.WebSocketHealthStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.net.Socket
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class HardwareProfileAndBridgeHardeningV581Test {

    @get:Rule
    val composeTestRule = createEmptyComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AppSettingsManager.ensureInitialized(context)
    }

    @Test
    fun zeroMockDspSubFrames_silencedMic_shortMinValueNoOverflow_barkRejection_andStepClamping() {
        val baseParams = HardwareProfileModels.defaultParametersFor(HardwareTargetKey.SAMSUNG_SM_N981U)

        // 1. All-zeros silenced stream (Samsung Privacy Toggle / muted mic) -> CALIBRATION_ABORTED_MIC_SILENCED
        val zeroFrames = List(30) { ShortArray(800) { 0 } }
        val silencedResult = AcousticRoomNoiseCalibrator.analyzeThirtySubFramesPcm16(
            frames = zeroFrames,
            currentParams = baseParams
        )
        assertEquals(CalibrationStatus.CALIBRATION_ABORTED_MIC_SILENCED, silencedResult.status)
        assertEquals(baseParams, silencedResult.recommendedParameters)

        // 2. Full-scale Short.MIN_VALUE = -32768 widening to Double BEFORE squaring -> finite ~0.0 dBFS, zero overflow/NaN
        val minValFrames = List(30) { ShortArray(800) { Short.MIN_VALUE } }
        val minValResult = AcousticRoomNoiseCalibrator.analyzeThirtySubFramesPcm16(
            frames = minValFrames,
            currentParams = baseParams
        )
        assertTrue("Short.MIN_VALUE dBFS must be finite", minValResult.measuredFloorDbfs.isFinite())
        assertTrue(
            "Short.MIN_VALUE must compute ~0.0 dBFS without integer overflow (${minValResult.measuredFloorDbfs})",
            abs(minValResult.measuredFloorDbfs - 0.0f) < 0.05f
        )

        // 3. Steady moderate fan room floor (~ -34 dBFS, amplitude ~650) -> SUCCESS & clamped within ±4.0 dB and ±300 ms
        val steadyFrames = List(30) { idx ->
            ShortArray(800) { s -> if ((s + idx) % 2 == 0) 650 else -650 }
        }
        val steadyResult = AcousticRoomNoiseCalibrator.analyzeThirtySubFramesPcm16(
            frames = steadyFrames,
            currentParams = baseParams.copy(rmsNoiseGateDb = -48.0f, silenceThresholdMs = 3500L),
            roomIntent = RoomAcousticsIntent.STEADY_FAN_HVAC
        )
        assertEquals(CalibrationStatus.SUCCESS, steadyResult.status)
        val deltaDb = abs(steadyResult.recommendedParameters.rmsNoiseGateDb - (-48.0f))
        val deltaMs = abs(steadyResult.recommendedParameters.silenceThresholdMs - 3500L)
        assertTrue("Single-step RMS delta must be <= 4.0 dB (was $deltaDb)", deltaDb <= 4.001f)
        assertTrue("Single-step silence delta must be <= 300 ms (was $deltaMs)", deltaMs <= 300L)
        assertTrue(steadyResult.recommendedParameters.silenceThresholdMs >= 1500L)

        // 4. Bark / door-slam burst (> 25% of frames = 10 of 30 frames +18 dB above median) -> CALIBRATION_ABORTED_IMPULSE_NOISE
        val barkFrames = List(30) { frameIdx ->
            val amp: Short = if (frameIdx < 10) 4200 else 320 // ~ +22 dB spike on 33% of sub-frames
            ShortArray(800) { idx -> if (idx % 2 == 0) amp else (-amp).toShort() }
        }
        val barkResult = AcousticRoomNoiseCalibrator.analyzeThirtySubFramesPcm16(
            frames = barkFrames,
            currentParams = baseParams
        )
        assertEquals(CalibrationStatus.CALIBRATION_ABORTED_IMPULSE_NOISE, barkResult.status)
        assertEquals(15_000L, barkResult.retryAfterMs)
        assertEquals(baseParams, barkResult.recommendedParameters)
    }

    @Test
    fun corruptJsonSerializationFallback_finiteSanitizer_andAuthSessionStaleVsSyncDegraded() {
        // Precision Fix #2: Corrupt DataStore JSON falls back cleanly to hardware defaults without crashing
        val corruptOutcome = HardwareProfileModels.decodeEnvelopeSafely(
            rawJson = "{corrupt_unterminated_json_payload:[1,2,",
            fallbackKey = HardwareTargetKey.LENOVO_TB336FU
        )
        assertTrue(corruptOutcome.recoveredFromCorruptJson)
        assertEquals(HardwareTargetKey.LENOVO_TB336FU, corruptOutcome.envelope.hardwareKey)
        assertEquals(
            HardwareProfileModels.defaultParametersFor(HardwareTargetKey.LENOVO_TB336FU),
            corruptOutcome.envelope.activeParameters
        )

        // Finite sanitizer strips NaN/Infinity and enforces 22-key Firestore parity
        val dirtyParams = DeviceProfileParameters(
            rmsNoiseGateDb = Float.NaN,
            silenceThresholdMs = 500L,
            wakeSensitivityThreshold = Float.POSITIVE_INFINITY
        ).sanitizeFinite(HardwareTargetKey.SAMSUNG_SM_N981U)
        assertTrue(dirtyParams.rmsNoiseGateDb.isFinite())
        assertEquals(1500L, dirtyParams.silenceThresholdMs)
        assertTrue(dirtyParams.wakeSensitivityThreshold in 0.40f..0.98f)

        val firestoreMap = corruptOutcome.envelope.toFirestoreWriteMap("uid_test_123")
        assertEquals(HardwareProfileModels.FIRESTORE_ALLOWED_KEYS, firestoreMap.keys)

        // Precision Fix #1: AUTH_SESSION_STALE kept strictly distinct from SYNC_DEGRADED
        assertEquals(
            SyncCheckupStatus.AUTH_SESSION_STALE,
            HardwareProfileOptimizerAndSyncManager.classifySyncFailureToStatus(
                RuntimeException("PERMISSION_DENIED: Missing or insufficient permissions")
            )
        )
        assertEquals(
            SyncCheckupStatus.AUTH_SESSION_STALE,
            HardwareProfileOptimizerAndSyncManager.classifySyncFailureToStatus(
                RuntimeException("UNAUTHENTICATED: User token expired")
            )
        )
        assertEquals(
            SyncCheckupStatus.SYNC_DEGRADED,
            HardwareProfileOptimizerAndSyncManager.classifySyncFailureToStatus(
                RuntimeException("UNAVAILABLE: Unable to resolve host firestore.googleapis.com")
            )
        )
    }

    @Test
    fun probationWatchdog_activeWindowDeafness_gracefulTeardownVsColdBootSentinel_andBlacklistCap() = runBlocking {
        val baseEnv = HardwareProfileModels.defaultEnvelopeFor(HardwareTargetKey.SAMSUNG_SM_N981U).copy(
            lkgEpochMs = 1_000L,
            baselineMetrics = DiagnosticBaselineMetrics(
                srClientErrorRate = 0.05f,
                baselineWakeTriggersPerActiveHour = 6.0f
            )
        )
        val tunedCandidate = baseEnv.lkgSnapshot.copy(rmsNoiseGateDb = -38.5f, silenceThresholdMs = 3200L)
        val staged = HardwareProfileOptimizerAndSyncManager.stageProbationCandidate(
            envelope = baseEnv,
            candidate = tunedCandidate,
            summary = "Calibrated steady floor",
            nowElapsedMs = 10_000L,
            nowWallMs = 100_000L
        )
        assertEquals(ProfileVerificationState.PROBATION, staged.status)

        // 1. 31 minutes elapsed with ONLY 1 voice turn must NOT promote to LKG yet (requires >= 3 turns with window)
        val afterOneTurnLongWindow = HardwareProfileOptimizerAndSyncManager.evaluateProbationTurnCompleted(
            envelope = staged,
            nowElapsedMs = 10_000L + 31L * 60_000L,
            nowWallMs = 100_000L + 31L * 60_000L
        )
        assertEquals(ProfileVerificationState.PROBATION, afterOneTurnLongWindow.status)
        assertEquals(1, afterOneTurnLongWindow.probationVoiceTurnsCompleted)

        // Reaching >= 3 clean turns after 30m window promotes to STABLE_LKG
        val t2 = HardwareProfileOptimizerAndSyncManager.evaluateProbationTurnCompleted(
            envelope = afterOneTurnLongWindow,
            nowElapsedMs = 10_000L + 32L * 60_000L,
            nowWallMs = 100_000L + 32L * 60_000L
        )
        val promoted = HardwareProfileOptimizerAndSyncManager.evaluateProbationTurnCompleted(
            envelope = t2,
            nowElapsedMs = 10_000L + 33L * 60_000L,
            nowWallMs = 100_000L + 33L * 60_000L
        )
        assertEquals(ProfileVerificationState.STABLE_LKG, promoted.status)
        assertEquals(tunedCandidate, promoted.lkgSnapshot)

        // 2. Overnight idle sleep (activeWindowMsObserved = 5m < 15m) must NOT falsely trigger deafness rollback
        val idleOvernight = staged.copy(activeWindowMsObserved = 5L * 60_000L, probationWakeTriggerCount = 0)
        val afterIdleCheck = HardwareProfileOptimizerAndSyncManager.evaluateProbationWatchdog(idleOvernight)
        assertEquals(ProfileVerificationState.PROBATION, afterIdleCheck.status)

        // Active 20m window with 0 wake detections triggers automatic LKG rollback + 14-day blacklist
        val deafActiveWindow = staged.copy(activeWindowMsObserved = 20L * 60_000L, probationWakeTriggerCount = 0)
        val rolledBack = HardwareProfileOptimizerAndSyncManager.evaluateProbationWatchdog(
            envelope = deafActiveWindow,
            nowEpochMs = 500_000L
        )
        assertEquals(ProfileVerificationState.STABLE_LKG, rolledBack.status)
        assertEquals(baseEnv.lkgSnapshot, rolledBack.activeParameters)
        assertEquals(1, rolledBack.blacklistedDeltas.size)

        // 3. Precision Fix #3: Cold-boot crash sentinel vs graceful teardown
        val midTurnCrashEnv = staged.copy(activeTurnInFlight = true)
        val (bootRolled, didRollback) = HardwareProfileOptimizerAndSyncManager.evaluateColdBootCrashSentinel(
            loaded = midTurnCrashEnv,
            nowEpochMs = 600_000L
        )
        assertTrue("Unclean crash mid-turn during PROBATION must roll back on cold boot", didRollback)
        assertEquals(ProfileVerificationState.STABLE_LKG, bootRolled.status)

        // Graceful teardown clears activeTurnInFlight = false so closing the app mid-turn does NOT blacklist
        val gracefulCleared = midTurnCrashEnv.copy(activeTurnInFlight = false)
        val (bootAfterGraceful, didFalseRollback) = HardwareProfileOptimizerAndSyncManager.evaluateColdBootCrashSentinel(
            loaded = gracefulCleared,
            nowEpochMs = 600_000L
        )
        assertFalse("Graceful teardown must NOT trigger crash-sentinel rollback", didFalseRollback)
        assertEquals(ProfileVerificationState.PROBATION, bootAfterGraceful.status)

        // 4. Blacklist LRU cap <= 20 entries and 14-day TTL pruning
        val twentyFiveEntries = (1..25).map { idx ->
            BlacklistedDeltaEntry(
                deltaHash = "hash_$idx",
                expiresAtEpochMs = 1_000_000L + idx * 1_000L,
                reason = "test"
            )
        }
        val capped = baseEnv.copy(blacklistedDeltas = twentyFiveEntries).sanitizeForPersistence(nowEpochMs = 1_000_000L)
        assertEquals(20, capped.blacklistedDeltas.size)
        assertEquals("hash_25", capped.blacklistedDeltas.last().deltaHash)
    }

    @Test
    fun monotonicWebSocketWatchdog_evictsDeadChromeTabGracefully_andSilenceFloorEnforces1500ms() {
        var simulatedElapsedMs = 50_000L
        val previousClock = ChromeBridgeSocketManager.elapsedRealtimeClock
        var gracefulCallbackCount = 0
        ChromeBridgeSocketManager.elapsedRealtimeClock = { simulatedElapsedMs }
        ChromeBridgeSocketManager.onBridgeClientDisconnectedGracefully = { gracefulCallbackCount++ }

        try {
            val dummySocket = Socket()
            ChromeBridgeSocketManager.registerConnectedWebSocketClientForTest(dummySocket)
            assertEquals(1, ChromeBridgeSocketManager.bridgeState.value.activeWebSocketClientsCount)
            assertEquals(WebSocketHealthStatus.CONNECTED, ChromeBridgeSocketManager.bridgeState.value.wsHealthStatus)

            // At +9,000ms monotonic elapsed (< 10,000ms PONG timeout), watchdog does not time out
            simulatedElapsedMs += 9_000L
            assertFalse(ChromeBridgeSocketManager.evaluateWebSocketWatchdogTimeout(50_000L, simulatedElapsedMs))

            // At +10,500ms monotonic elapsed (> 10,000ms PONG timeout), watchdog fires graceful eviction
            simulatedElapsedMs += 1_500L
            assertTrue(ChromeBridgeSocketManager.evaluateWebSocketWatchdogTimeout(50_000L, simulatedElapsedMs))

            ChromeBridgeSocketManager.evictDisconnectedWebSocketClientGracefully(
                client = dummySocket,
                context = context,
                reason = "pong_timeout_10s"
            )
            assertEquals(0, ChromeBridgeSocketManager.bridgeState.value.activeWebSocketClientsCount)
            assertEquals(WebSocketHealthStatus.CLIENT_DISCONNECTED, ChromeBridgeSocketManager.bridgeState.value.wsHealthStatus)
            assertEquals(1, gracefulCallbackCount)
            assertTrue(
                ChromeBridgeSocketManager.getBufferedPackets().any {
                    it.type == ChromeBridgeSocketManager.PACKET_TYPE_CLIENT_DISCONNECTED_GRACEFULLY
                }
            )
        } finally {
            ChromeBridgeSocketManager.elapsedRealtimeClock = previousClock
            ChromeBridgeSocketManager.onBridgeClientDisconnectedGracefully = null
        }

        // Dictation silence floor: 0L stays disabled (0L), positive values clamp to >= 1500ms, 1s clamps to 2s
        assertEquals(0L, AppSettingsManager.clampDictationSilenceThresholdMs(0L))
        assertEquals(1500L, AppSettingsManager.clampDictationSilenceThresholdMs(600L))
        assertEquals(2, AppSettingsManager.setDictationSilenceThresholdSec(context, 1))
        assertEquals(0, AppSettingsManager.setDictationSilenceThresholdSec(context, 0))
    }

    @Test
    fun composeBannerAndDeviceProfileTab_enforce48dpTouchTargets_forRollbackAndRefreshSignIn() {
        var rollbackClicked = false
        var refreshSignInClicked = false
        val probationEnvelope = DeviceProfileEnvelope(
            hardwareKey = HardwareTargetKey.SAMSUNG_SM_N981U,
            status = ProfileVerificationState.PROBATION,
            probationVoiceTurnsCompleted = 2,
            lastChangeSummary = "Calibrated steady room floor (-39.5 dB)"
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            // 1. Verify Probation Roll Back button >= 48dp
            activity.setContent {
                GeminiWakeTheme {
                    HardwareProfileProbationAndSyncBanner(
                        envelope = probationEnvelope,
                        syncStatus = SyncCheckupStatus.SYNC_VERIFIED,
                        syncMessage = "Verified",
                        isMicPausedRequiresForeground = false,
                        onRollBackProbation = { rollbackClicked = true },
                        onRefreshSignIn = { refreshSignInClicked = true },
                        onRetrySyncCheckup = {},
                        onResumeMicFromForeground = {}
                    )
                }
            }
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("banner_probation_rollback_button")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            assertTrue(rollbackClicked)

            // 2. Verify AUTH_SESSION_STALE surfaces 1-tap Refresh Sign-In >= 48dp
            activity.setContent {
                GeminiWakeTheme {
                    HardwareProfileProbationAndSyncBanner(
                        envelope = probationEnvelope.copy(status = ProfileVerificationState.STABLE_LKG),
                        syncStatus = SyncCheckupStatus.AUTH_SESSION_STALE,
                        syncMessage = "Session expired",
                        isMicPausedRequiresForeground = false,
                        onRollBackProbation = {},
                        onRefreshSignIn = { refreshSignInClicked = true },
                        onRetrySyncCheckup = {},
                        onResumeMicFromForeground = {}
                    )
                }
            }
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("banner_refresh_sign_in_button")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            assertTrue(refreshSignInClicked)

            // 3. Verify DeviceProfileSettingsTabContent renders >= 48dp controls
            activity.setContent {
                GeminiWakeTheme {
                    DeviceProfileSettingsTabContent()
                }
            }
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("device_profile_run_sync_checkup_button")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
            composeTestRule.onNodeWithTag("device_profile_run_ai_calibration_button")
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
        } finally {
            controller.pause().stop().destroy()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
