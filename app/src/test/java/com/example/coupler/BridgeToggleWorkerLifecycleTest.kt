package com.example.coupler

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class BridgeToggleWorkerLifecycleTest {

    @Test
    fun testWorkerClassExists() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertNotNull(context)
        val workerClass = TellinorCouplerWorker::class.java
        assertNotNull(workerClass)
    }
}
