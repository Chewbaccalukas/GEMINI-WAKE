package com.example

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.profile.HardwareTargetKey
import com.example.ui.MainViewModel
import com.example.voice.WakeWordManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class V76StartupAndTimeoutOptimizationTest {

    @After
    fun tearDown() {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun version76Identity_andFourTargetHardwareProfileFallbacks() {
        assertEquals(76, BuildConfig.VERSION_CODE)
        assertEquals("76.0", BuildConfig.VERSION_NAME)
        assertEquals("com.aistudio.geminiwake.vztrkq", BuildConfig.APPLICATION_ID)
        assertEquals(300L, WakeWordManager.POST_TTS_SETTLE_BUFFER_MS)

        assertEquals(
            HardwareTargetKey.SAMSUNG_SM_N981U,
            HardwareTargetKey.detectFromBuild(manufacturer = "samsung", model = "SM-N981U", smallestScreenWidthDp = 412)
        )
        assertEquals(
            HardwareTargetKey.LENOVO_TB336FU,
            HardwareTargetKey.detectFromBuild(manufacturer = "Lenovo", model = "TB336FU", smallestScreenWidthDp = 800)
        )
        assertEquals(
            HardwareTargetKey.GENERAL_ANDROID,
            HardwareTargetKey.detectFromBuild(manufacturer = "Amazon", model = "KFTRWI", smallestScreenWidthDp = 800)
        )
        assertEquals(
            HardwareTargetKey.GENERAL_ANDROID,
            HardwareTargetKey.detectFromBuild(manufacturer = "Anbernic", model = "RG353V", smallestScreenWidthDp = 480)
        )
    }

    @Test
    fun mainViewModelInit_defersHeavySubsystemsOffMainThread_forFastColdStart() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val startNanos = System.nanoTime()
        val viewModel = MainViewModel(app)
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L

        try {
            // Room AppDatabase, GeminiService, and FirebaseSync must NEVER block the Main thread during MainViewModel init
            assertFalse(
                "AppDatabase must never initialize synchronously on the Main thread during MainViewModel init",
                viewModel.isDatabaseInitializedOnMainThread
            )
            assertFalse(
                "GeminiService should remain lazy during synchronous MainViewModel init",
                viewModel.isGeminiServiceInitialized
            )
            assertFalse(
                "FirebaseSyncRepository should remain lazy during synchronous MainViewModel init",
                viewModel.isFirebaseSyncInitialized
            )
            assertTrue(
                "MainViewModel synchronous init took ${elapsedMs}ms (expected < 5000ms under Robolectric)",
                elapsedMs < 5000L
            )
        } finally {
            viewModel.tearDownForTest()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
