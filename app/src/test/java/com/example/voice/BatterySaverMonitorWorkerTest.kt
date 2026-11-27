package com.example.voice

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import android.os.BatteryManager
import android.os.Looper
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BatterySaverMonitorWorkerTest {

    private lateinit var context: Context
    private lateinit var coordinator: SpeechRecognitionCoordinator
    private lateinit var audioRecorder: AudioRecorder
    private var simulatedActiveVoiceUse = false

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        simulatedActiveVoiceUse = false
        BatterySaverMonitorWorker.resetTestingOverrides()
        BatterySaverMonitorWorker.unregisterBackgroundBatteryObserver(context)
        WakeWordVoiceService.setSleepMode(false)
        WakeWordVoiceService.setBatterySaverPaused(false)
        WakeWordVoiceService.setIntentionallyPaused(false)

        coordinator = SpeechRecognitionCoordinator(
            context = context,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            mainDispatcher = Dispatchers.Unconfined
        )
        audioRecorder = AudioRecorder(context)

        BatterySaverMonitorWorker.registerVoiceComponents(
            coordinator = coordinator,
            audioRecorder = audioRecorder,
            activeUseChecker = { simulatedActiveVoiceUse }
        )
    }

    @After
    fun tearDown() {
        BatterySaverMonitorWorker.resetTestingOverrides()
        BatterySaverMonitorWorker.unregisterBackgroundBatteryObserver(context)
        WakeWordVoiceService.setSleepMode(false)
        WakeWordVoiceService.setBatterySaverPaused(false)
        WakeWordVoiceService.setIntentionallyPaused(false)
        coordinator.destroy()
        audioRecorder.release()
    }

    @Test
    fun `worker pauses coordinator and audio recorder when battery saver is active and not in active use`() = runBlocking {
        assertFalse(coordinator.isIntentionallyPaused)
        assertFalse(audioRecorder.isIntentionallyPaused)

        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = true
        simulatedActiveVoiceUse = false

        val worker = TestListenableWorkerBuilder<BatterySaverMonitorWorker>(context).build()
        val result = worker.doWork()

        assertTrue(result is ListenableWorker.Result.Success)
        assertTrue(coordinator.isIntentionallyPaused)
        assertTrue(audioRecorder.isIntentionallyPaused)
        assertTrue(WakeWordVoiceService.isIntentionallyPaused)
        assertTrue(WakeWordVoiceService.isBatterySaverPausedGlobal.value)
    }

    @Test
    fun `worker does not pause coordinator when battery saver is active but voice turn is in active use`() = runBlocking {
        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = true
        simulatedActiveVoiceUse = true

        val worker = TestListenableWorkerBuilder<BatterySaverMonitorWorker>(context).build()
        val result = worker.doWork()

        assertTrue(result is ListenableWorker.Result.Success)
        assertFalse(coordinator.isIntentionallyPaused)
        assertFalse(audioRecorder.isIntentionallyPaused)
        assertFalse(WakeWordVoiceService.isBatterySaverPausedGlobal.value)
    }

    @Test
    fun `worker auto-resumes coordinator and audio recorder when battery saver turns off`() = runBlocking {
        // First: Battery Saver ON -> pauses
        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = true
        simulatedActiveVoiceUse = false
        val workerOn = TestListenableWorkerBuilder<BatterySaverMonitorWorker>(context).build()
        workerOn.doWork()
        assertTrue(coordinator.isIntentionallyPaused)
        assertTrue(audioRecorder.isIntentionallyPaused)
        assertTrue(WakeWordVoiceService.isBatterySaverPausedGlobal.value)

        // Second: Battery Saver OFF -> auto-resumes
        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = false
        val workerOff = TestListenableWorkerBuilder<BatterySaverMonitorWorker>(context).build()
        val result = workerOff.doWork()

        assertTrue(result is ListenableWorker.Result.Success)
        assertFalse(coordinator.isIntentionallyPaused)
        assertFalse(audioRecorder.isIntentionallyPaused)
        assertFalse(WakeWordVoiceService.isIntentionallyPaused)
        assertFalse(WakeWordVoiceService.isBatterySaverPausedGlobal.value)
    }

    @Test
    fun `battery observer pauses wake word below 15 percent unplugged and resumes on charge or recovery`() = runBlocking {
        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = false
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 12
        BatterySaverMonitorWorker.isChargingOverrideForTesting = false

        val stateLow = BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        assertEquals(12, stateLow.batteryPercent)
        assertTrue(stateLow.isBelowThresholdUnplugged)
        assertTrue(stateLow.isWakeBatterySaverActive)
        assertEquals("ACTIVE", stateLow.statusShortBadge)
        assertTrue(stateLow.statusBadgeLabel.contains("ACTIVE"))
        assertTrue(coordinator.isIntentionallyPaused)
        assertTrue(audioRecorder.isIntentionallyPaused)
        assertTrue(WakeWordVoiceService.isBatterySaverPausedGlobal.value)

        // Plugging in at 12% clears low-battery pause and marks status DISABLED
        BatterySaverMonitorWorker.isChargingOverrideForTesting = true
        val stateCharging = BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        assertFalse(stateCharging.isBelowThresholdUnplugged)
        assertFalse(stateCharging.isWakeBatterySaverActive)
        assertEquals("DISABLED", stateCharging.statusShortBadge)
        assertTrue(stateCharging.statusBadgeLabel.contains("DISABLED"))
        assertFalse(coordinator.isIntentionallyPaused)
        assertFalse(audioRecorder.isIntentionallyPaused)
        assertFalse(WakeWordVoiceService.isBatterySaverPausedGlobal.value)

        // Unplugged at exactly 15% stays DISABLED (threshold is strictly < 15%)
        BatterySaverMonitorWorker.batteryPercentOverrideForTesting = 15
        BatterySaverMonitorWorker.isChargingOverrideForTesting = false
        val stateAt15 = BatterySaverMonitorWorker.evaluateAndApplyBatteryState(context)
        assertFalse(stateAt15.isBelowThresholdUnplugged)
        assertFalse(stateAt15.isWakeBatterySaverActive)
        assertEquals("DISABLED", stateAt15.statusShortBadge)
    }

    @Test
    fun `background battery broadcast receiver reacts to live ACTION_BATTERY_CHANGED intents`() {
        BatterySaverMonitorWorker.powerSaveModeOverrideForTesting = false
        BatterySaverMonitorWorker.registerBackgroundBatteryObserver(context)

        val lowIntent = Intent(Intent.ACTION_BATTERY_CHANGED).apply {
            putExtra(BatteryManager.EXTRA_LEVEL, 11)
            putExtra(BatteryManager.EXTRA_SCALE, 100)
            putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_DISCHARGING)
            putExtra(BatteryManager.EXTRA_PLUGGED, 0)
        }
        context.sendBroadcast(lowIntent)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val activeUiState = BatterySaverMonitorWorker.batterySaverUiState.value
        assertEquals(11, activeUiState.batteryPercent)
        assertTrue(activeUiState.isWakeBatterySaverActive)
        assertEquals("ACTIVE", activeUiState.statusShortBadge)
        assertTrue(WakeWordVoiceService.isBatterySaverPausedGlobal.value)

        val healthyIntent = Intent(Intent.ACTION_BATTERY_CHANGED).apply {
            putExtra(BatteryManager.EXTRA_LEVEL, 64)
            putExtra(BatteryManager.EXTRA_SCALE, 100)
            putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_DISCHARGING)
            putExtra(BatteryManager.EXTRA_PLUGGED, 0)
        }
        context.sendBroadcast(healthyIntent)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val disabledUiState = BatterySaverMonitorWorker.batterySaverUiState.value
        assertEquals(64, disabledUiState.batteryPercent)
        assertFalse(disabledUiState.isWakeBatterySaverActive)
        assertEquals("DISABLED", disabledUiState.statusShortBadge)
        assertFalse(WakeWordVoiceService.isBatterySaverPausedGlobal.value)
    }

    @Test
    fun `service audioPipelineBuffer drops oldest beyond capacity 32 and exposes consumeAsFlow`() = runBlocking {
        val controller = Robolectric.buildService(WakeWordVoiceService::class.java, Intent(context, WakeWordVoiceService::class.java))
        val service = controller.create().get()
        try {
            val flow = service.resetAudioPipelineBuffer()
            // Push 40 chunks into 32-capacity ring buffer
            for (i in 1..40) {
                val chunk = byteArrayOf(i.toByte(), 0)
                val sent = service.audioPipelineBuffer.trySend(chunk)
                assertTrue(sent.isSuccess)
            }
            val collected = flow.take(32).toList()
            assertEquals(32, collected.size)
            // First 8 chunks (1..8) dropped; oldest retained is 9
            assertArrayEquals(byteArrayOf(9, 0), collected.first())
            assertArrayEquals(byteArrayOf(40, 0), collected.last())
        } finally {
            controller.destroy()
        }
    }
}
