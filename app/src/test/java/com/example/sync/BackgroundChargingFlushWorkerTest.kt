package com.example.sync

import android.content.Context
import android.content.Intent
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.R
import com.example.data.firebase.FirestoreVoiceSessionSnapshotDoc
import com.example.data.firebase.LocalVoiceSessionSnapshot
import com.example.data.firebase.VoiceSessionSnapshotStore
import com.example.profile.HardwareTargetKey
import com.example.util.AppSettingsManager
import com.example.util.RoomFirestoreSyncHistoryManager
import com.example.util.RoomFirestoreSyncOutcome
import com.example.util.RoomFirestoreSyncState
import com.example.util.RoomFirestoreSyncStatusMonitor
import com.example.util.RoomFirestoreSyncStatusSnapshot
import com.example.voice.BatterySaverMonitorWorker
import com.example.voice.OfflineVoiceBootReceiver
import com.example.widget.BatteryAndSyncWidgetProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class BackgroundChargingFlushWorkerTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        AppSettingsManager.ensureInitialized(context)
        AppSettingsManager.setBackgroundChargingFlushEnabled(context, true)
        AppSettingsManager.setBackgroundChargingFlushWifiOnly(context, false)
        AppSettingsManager.setOfflineQuestQueueingEnabled(context, false)
        AppSettingsManager.setManualLowBatterySyncOverride(context, false)
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 85
        BatterySaverMonitorWorker.isChargingOverrideForTesting = true
        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = false
        BackgroundChargingFlushWorker.resetForTest(context)
        VoiceSessionSnapshotStore.clearForTest(context)
        RoomFirestoreSyncHistoryManager.resetForTesting(context)
        RoomFirestoreSyncStatusMonitor.resetForTest()
    }

    @After
    fun tearDown() {
        BackgroundChargingFlushWorker.resetForTest(context)
        VoiceSessionSnapshotStore.clearForTest(context)
        RoomFirestoreSyncHistoryManager.resetForTesting(context)
        RoomFirestoreSyncStatusMonitor.resetForTest()
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = null
        BatterySaverMonitorWorker.isChargingOverrideForTesting = null
        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = null
    }

    @Test
    fun constraintsAndScheduling_enforceChargingAndRespectWifiOnlyAndDisableToggle() {
        val defaultConstraints = BackgroundChargingFlushWorker.buildConstraints(wifiOnly = false)
        assertTrue(defaultConstraints.requiresCharging())
        assertEquals(NetworkType.CONNECTED, defaultConstraints.requiredNetworkType)

        val wifiConstraints = BackgroundChargingFlushWorker.buildConstraints(wifiOnly = true)
        assertTrue(wifiConstraints.requiresCharging())
        assertEquals(NetworkType.UNMETERED, wifiConstraints.requiredNetworkType)

        // Ensure both immediate one-time and periodic 15m charging jobs are enqueued.
        VoiceSessionSnapshotStore.saveSnapshot(
            context,
            LocalVoiceSessionSnapshot(
                hardwareKey = HardwareTargetKey.SAMSUNG_SM_N981U.name,
                deviceLabel = HardwareTargetKey.SAMSUNG_SM_N981U.displayName,
                pendingCloudFlush = true,
                capturedAtMs = 1_700_000_000_000L
            )
        )
        BackgroundChargingFlushWorker.ensureScheduled(context, triggerImmediateWhenPending = true)

        val wm = WorkManager.getInstance(context)
        val oneTimeInfos = wm.getWorkInfosForUniqueWork(BackgroundChargingFlushWorker.UNIQUE_ONE_TIME_WORK_NAME).get()
        val periodicInfos = wm.getWorkInfosForUniqueWork(BackgroundChargingFlushWorker.UNIQUE_PERIODIC_WORK_NAME).get()
        assertTrue("Immediate charging flush must be enqueued", oneTimeInfos.any { !it.state.isFinished })
        assertTrue("Periodic 15m charging sweep must be enqueued", periodicInfos.any { !it.state.isFinished })
        assertTrue(oneTimeInfos.first().constraints.requiresCharging())
        assertEquals(NetworkType.CONNECTED, oneTimeInfos.first().constraints.requiredNetworkType)
        assertTrue(periodicInfos.first().constraints.requiresCharging())
        assertEquals(NetworkType.CONNECTED, periodicInfos.first().constraints.requiredNetworkType)

        // Toggle Wi-Fi only ON -> both unique jobs reschedule with NetworkType.UNMETERED.
        BackgroundChargingFlushWorker.applyPreferencesAndReschedule(
            context = context,
            enabled = true,
            wifiOnly = true
        )
        val wifiOneTime = wm.getWorkInfosForUniqueWork(BackgroundChargingFlushWorker.UNIQUE_ONE_TIME_WORK_NAME).get()
            .first { !it.state.isFinished }
        val wifiPeriodic = wm.getWorkInfosForUniqueWork(BackgroundChargingFlushWorker.UNIQUE_PERIODIC_WORK_NAME).get()
            .first { !it.state.isFinished }
        assertTrue(wifiOneTime.constraints.requiresCharging())
        assertEquals(NetworkType.UNMETERED, wifiOneTime.constraints.requiredNetworkType)
        assertTrue(wifiPeriodic.constraints.requiresCharging())
        assertEquals(NetworkType.UNMETERED, wifiPeriodic.constraints.requiredNetworkType)

        // Disable feature -> cancels both unique jobs cleanly.
        BackgroundChargingFlushWorker.applyPreferencesAndReschedule(
            context = context,
            enabled = false,
            wifiOnly = true
        )
        val cancelledOneTime = wm.getWorkInfosForUniqueWork(BackgroundChargingFlushWorker.UNIQUE_ONE_TIME_WORK_NAME).get()
        val cancelledPeriodic = wm.getWorkInfosForUniqueWork(BackgroundChargingFlushWorker.UNIQUE_PERIODIC_WORK_NAME).get()
        assertTrue(cancelledOneTime.all { it.state == WorkInfo.State.CANCELLED || it.state.isFinished })
        assertTrue(cancelledPeriodic.all { it.state == WorkInfo.State.CANCELLED || it.state.isFinished })
    }

    @Test
    fun executeFlush_flushesRoomAndVoiceSnapshot_logsSyncHistoryAndUpdatesWidget() = runBlocking {
        VoiceSessionSnapshotStore.saveSnapshot(
            context,
            LocalVoiceSessionSnapshot(
                hardwareKey = HardwareTargetKey.LENOVO_TB336FU.name,
                deviceLabel = HardwareTargetKey.LENOVO_TB336FU.displayName,
                voiceSessionState = "LISTENING",
                voiceActivityState = "LISTENING",
                recoveryPhase = "HEALTHY",
                activeAcousticSlot = "AUTO_QUIET",
                batteryPercent = 85,
                charging = true,
                capturedAtMs = 1_700_000_123_000L,
                pendingCloudFlush = true
            )
        )

        var delegateInvokedUid: String? = null
        BackgroundChargingFlushWorker.currentUserIdOverrideForTest = { "owner_uid_note20_tablet" }
        BackgroundChargingFlushWorker.testDelegateOverride = object : ChargingFlushDelegate {
            override suspend fun flushPendingData(
                context: Context,
                userId: String,
                triggerReason: String
            ): ChargingFlushRoomResult {
                delegateInvokedUid = userId
                val snap = VoiceSessionSnapshotStore.hydrate(context)!!
                VoiceSessionSnapshotStore.markFlushed(context, snap)
                return ChargingFlushRoomResult(
                    flushedChats = 1,
                    flushedMessages = 2,
                    flushedWakeWords = 0,
                    flushedNexusOps = 0,
                    flushedVoiceSnapshot = true,
                    voiceSnapshotDocPath = "users/$userId/voice_session_snapshots/${snap.hardwareKey}"
                )
            }
        }

        val summary = BackgroundChargingFlushWorker.executeFlush(
            context = context,
            triggerReason = "test_plugged_in"
        )

        assertEquals("owner_uid_note20_tablet", delegateInvokedUid)
        assertEquals(ChargingFlushOutcome.FLUSHED, summary.outcome)
        assertEquals(ListenableWorker.Result.success(), summary.workResult)
        assertEquals(3, summary.flushedRoomCount)
        assertTrue(summary.flushedVoiceSnapshot)
        assertFalse("Voice snapshot pending flag must clear after flush", VoiceSessionSnapshotStore.hasPendingSnapshot(context))

        val status = BackgroundChargingFlushWorker.statusState.value
        assertEquals(ChargingFlushOutcome.FLUSHED, status.lastOutcome)
        assertEquals(4, status.lastTotalFlushedCount)

        // Sync History must record the BACKGROUND_CHARGING_FLUSH event with charging telemetry.
        val events = RoomFirestoreSyncHistoryManager.syncEvents.value
        assertTrue(events.isNotEmpty())
        val latest = events.first()
        assertEquals("BACKGROUND_CHARGING_FLUSH", latest.operation)
        assertEquals(RoomFirestoreSyncOutcome.SYNCED, latest.outcome)
        assertTrue(latest.isCharging)
        assertTrue(latest.summary.contains("Auto-flushed on charge"))

        // Home Widget detail text must reflect the flushed count.
        RoomFirestoreSyncStatusMonitor.overrideForTest(
            RoomFirestoreSyncStatusSnapshot(
                syncState = RoomFirestoreSyncState.SYNCED,
                totalPendingCount = 0,
                batteryPercent = 85,
                isBatteryCharging = true
            )
        )
        val views = BatteryAndSyncWidgetProvider.buildRemoteViews(context)
        val inflated = views.apply(context, FrameLayout(context))
        val detailView = inflated.findViewById<TextView>(R.id.widget_sync_detail_text)
        assertNotNull(detailView)
        assertTrue(
            "Expected widget detail to reflect charging flush, got: ${detailView.text}",
            detailView.text.toString().contains("Auto-flushed 4 item(s) on charge")
        )
    }

    @Test
    fun executeFlush_respectsManualOfflineCacheMode_defersWithoutDisablingOfflineMode() = runBlocking {
        AppSettingsManager.setOfflineQuestQueueingEnabled(context, true)
        var delegateCalled = false
        BackgroundChargingFlushWorker.currentUserIdOverrideForTest = { "owner_uid_offline" }
        BackgroundChargingFlushWorker.testDelegateOverride = object : ChargingFlushDelegate {
            override suspend fun flushPendingData(
                context: Context,
                userId: String,
                triggerReason: String
            ): ChargingFlushRoomResult {
                delegateCalled = true
                return ChargingFlushRoomResult(flushedChats = 1)
            }
        }

        val summary = BackgroundChargingFlushWorker.executeFlush(context, triggerReason = "test_offline_mode")

        assertFalse("Delegate must NOT flush while manual Offline Cache Mode is enabled", delegateCalled)
        assertTrue("Manual Offline Cache Mode must remain enabled", AppSettingsManager.isOfflineQuestQueueingEnabled(context))
        assertEquals(ChargingFlushOutcome.DEFERRED_OFFLINE_MODE, summary.outcome)
        assertEquals(ListenableWorker.Result.success(), summary.workResult)

        val latest = RoomFirestoreSyncHistoryManager.syncEvents.value.first()
        assertEquals("CHARGING_FLUSH_DEFERRED_OFFLINE", latest.operation)
        assertEquals(RoomFirestoreSyncOutcome.OFFLINE_QUEUED, latest.outcome)

        RoomFirestoreSyncStatusMonitor.overrideForTest(
            RoomFirestoreSyncStatusSnapshot(
                syncState = RoomFirestoreSyncState.OUT_OF_SYNC,
                totalPendingCount = 2,
                isOfflineCacheMode = true,
                batteryPercent = 85,
                isBatteryCharging = true
            )
        )
        val views = BatteryAndSyncWidgetProvider.buildRemoteViews(context)
        val inflated = views.apply(context, FrameLayout(context))
        val detailText = inflated.findViewById<TextView>(R.id.widget_sync_detail_text).text.toString()
        assertTrue("Expected Offline Mode deferral text on widget, got: $detailText", detailText.contains("deferred (Offline Mode)"))
    }

    @Test
    fun executeFlush_defersCleanlyWhenSignedOut_neverAttemptsUnauthenticatedWrite() = runBlocking {
        var delegateCalled = false
        BackgroundChargingFlushWorker.currentUserIdOverrideForTest = { null }
        BackgroundChargingFlushWorker.testDelegateOverride = object : ChargingFlushDelegate {
            override suspend fun flushPendingData(
                context: Context,
                userId: String,
                triggerReason: String
            ): ChargingFlushRoomResult {
                delegateCalled = true
                return ChargingFlushRoomResult(flushedChats = 1)
            }
        }

        val summary = BackgroundChargingFlushWorker.executeFlush(context, triggerReason = "test_signed_out")

        assertFalse("Delegate must NEVER run when signed out", delegateCalled)
        assertEquals(ChargingFlushOutcome.DEFERRED_SIGNED_OUT, summary.outcome)
        assertEquals(ListenableWorker.Result.success(), summary.workResult)

        val latest = RoomFirestoreSyncHistoryManager.syncEvents.value.first()
        assertEquals("CHARGING_FLUSH_DEFERRED_AUTH", latest.operation)
        assertEquals(RoomFirestoreSyncOutcome.DEFERRED_AUTH, latest.outcome)
    }

    @Test
    fun executeFlush_retriesTransientError_butDoesNotRetryPermissionDenied() = runBlocking {
        BackgroundChargingFlushWorker.currentUserIdOverrideForTest = { "owner_uid_retry" }
        BackgroundChargingFlushWorker.testDelegateOverride = object : ChargingFlushDelegate {
            override suspend fun flushPendingData(
                context: Context,
                userId: String,
                triggerReason: String
            ): ChargingFlushRoomResult = ChargingFlushRoomResult(
                failedCount = 1,
                lastError = "UNAVAILABLE: transient network drop",
                isPermissionDenied = false
            )
        }

        val transientSummary = BackgroundChargingFlushWorker.executeFlush(
            context = context,
            triggerReason = "test_transient",
            runAttemptCount = 0
        )
        assertEquals(ChargingFlushOutcome.RETRY_SCHEDULED, transientSummary.outcome)
        assertEquals(ListenableWorker.Result.retry(), transientSummary.workResult)

        BackgroundChargingFlushWorker.testDelegateOverride = object : ChargingFlushDelegate {
            override suspend fun flushPendingData(
                context: Context,
                userId: String,
                triggerReason: String
            ): ChargingFlushRoomResult = ChargingFlushRoomResult(
                failedCount = 1,
                lastError = "PERMISSION_DENIED",
                isPermissionDenied = true
            )
        }
        val deniedSummary = BackgroundChargingFlushWorker.executeFlush(
            context = context,
            triggerReason = "test_denied",
            runAttemptCount = 0
        )
        assertEquals(ChargingFlushOutcome.ERROR, deniedSummary.outcome)
        assertEquals(ListenableWorker.Result.failure(), deniedSummary.workResult)
    }

    @Test
    fun voiceSessionSnapshotDoc_toWriteMapMatchesExact14FieldFirestoreRulesSchema() {
        val local = LocalVoiceSessionSnapshot(
            hardwareKey = HardwareTargetKey.SAMSUNG_SM_N981U.name,
            deviceLabel = HardwareTargetKey.SAMSUNG_SM_N981U.displayName,
            voiceSessionState = "IDLE",
            voiceActivityState = "IDLE",
            recoveryPhase = "HEALTHY",
            totalAutoResets = 2,
            activeWakeTargetChatId = 42L,
            activeWakePhrase = "Hey Gemi",
            activeAcousticSlot = "AUTO_NOISY",
            batteryPercent = 94,
            charging = true,
            capturedAtMs = 1_700_000_555_000L,
            pendingCloudFlush = true
        )
        val doc = FirestoreVoiceSessionSnapshotDoc.fromLocalSnapshot("uid_note20", local)
        val map = doc.toWriteMap("uid_note20")

        val expectedKeys = setOf(
            "userId",
            "hardwareKey",
            "deviceLabel",
            "voiceSessionState",
            "voiceActivityState",
            "recoveryPhase",
            "totalAutoResets",
            "activeWakeTargetChatId",
            "activeWakePhrase",
            "activeAcousticSlot",
            "batteryPercent",
            "charging",
            "capturedAtMs",
            "updatedAt"
        )
        assertEquals(expectedKeys, map.keys)
        assertFalse("Must NOT use isCharging key", map.containsKey("isCharging"))
        assertEquals(true, map["charging"])
        assertEquals("SAMSUNG_SM_N981U", map["hardwareKey"])
    }

    @Test
    fun bootReceiver_schedulesBackgroundChargingFlushOnBootCompleted() {
        val receiver = OfflineVoiceBootReceiver()
        receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))

        val wm = WorkManager.getInstance(context)
        val periodicInfos = wm.getWorkInfosForUniqueWork(BackgroundChargingFlushWorker.UNIQUE_PERIODIC_WORK_NAME).get()
        assertTrue("Boot receiver must schedule periodic charging flush", periodicInfos.any { !it.state.isFinished })
    }
}
